package dev.vitruvius.editor.workbench;

import com.google.gson.JsonElement;
import dev.vitruvius.editor.core.ExternalNode;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.ObjectNode;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.schematic.Schematic;

import dev.vitruvius.heavymatica.place.*;
import dev.vitruvius.heavymatica.core.HeavymaticJson;
import dev.vitruvius.heavymatica.ui.ProxySync;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;

/**
 * Evaluates procedural {@code .lasm} assemblies and materializes their linked scene parts.
 */
public final class SceneOutput {
    private SceneOutput() {}

    /** The assembly evaluates, but its own checks say it must not be placed. */
    public static final class Blocked extends IOException {
        Blocked(String why) { super(why); }
    }
    /** Stops geometry with blocking validation problems on its way into the world or a file. */
    static void requirePlaceable(GraphEvaluator.Geometry geometry) throws Blocked {
        String why = Diagnostic.blockReason(geometry);
        if (why != null) throw new Blocked(why);
    }

    /**
     * Evaluates a procedural assembly graph in memory with optional per-instance parameter overrides.
     */
    public static Schematic evaluateToSchematic(
            Path file,
            AssemblyIo.Lasm assembly,
            Map<String, JsonElement> paramOverrides) throws IOException {
        Path baseDir = file != null ? file.getParent() : null;
        if (baseDir != null) ProceduralAssets.validateSources(assembly, baseDir);
        GraphEvaluator.Sources sources = baseDir != null ? new WorkbenchFiles(baseDir) : path -> {
            throw new IllegalArgumentException("No base directory for source: " + path);
        };
        GraphEvaluator.Geometry result = new GraphEvaluator(assembly.graph, sources, paramOverrides)
                .geometry(assembly.graph.output);
        requirePlaceable(result);
        if (result.blocks.isEmpty()) return null;
        return WorkbenchFiles.toSchematic(result, assembly.name, "Vitruvius");
    }

    /** Evaluated scene parts along with annotations and lightweight summary metadata. */
    public record Result(
            List<Node> parts,
            int blockCount,
            int regionCount,
            long evalNanos,
            Annotations notes,
            dev.vitruvius.editor.core.Box bounds
    ) {}

    public static List<Node> parts(Path file, Path base, AssemblyIo.Lasm assembly,
                                   Map<String, JsonElement> overrides) throws IOException {
        return evaluate(file, base, assembly, overrides).parts();
    }

    public static Result evaluate(Path file, Path base, AssemblyIo.Lasm assembly,
                                  Map<String, JsonElement> overrides) throws IOException {
        return evaluate(file,base,assembly,overrides,null);
    }

    public static HeavymaticPlacement promoteEarthworks(ExternalNode node,Transform world){
        var spec=HeavymaticJson.read(node.data().get("spec").getAsString());
        var placement=HeavymaticPlacement.create(spec,node.name(),0,0,0);
        placement.setTransform(ProxySync.copyTransform(placement,world));
        placement.setCutaway(CutawayMode.valueOf(node.data().get("cutaway").getAsString()));
        PlacementStore.add(placement);
        return placement;
    }

    public static Result evaluate(Path file,Path base,AssemblyIo.Lasm assembly,Map<String,JsonElement> overrides,
                                  AlignmentChunker.Slice slice) throws IOException {
        ProceduralAssets.validateSources(assembly, file.getParent());
        var sources = new WorkbenchFiles(file.getParent());
        long start = System.nanoTime();
        var result = new GraphEvaluator(assembly.graph, sources, overrides,slice==null?GraphEvaluator.LIMIT:16_000_000).slice(slice).geometry(assembly.graph.output);
        long evalNanos = System.nanoTime() - start;
        requirePlaceable(result);
        String scope=file.toAbsolutePath()+"#"+(slice==null?"full":slice.index());
        List<Node> parts = new ArrayList<>();
        var roles=new TreeMap<String,List<GraphEvaluator.Region>>();
        for(var region:result.regions){
            var role=region.metadata().get("role");
            roles.computeIfAbsent(role==null?"CUSTOM":role.getAsString(),k->new ArrayList<>()).add(region);
        }
        for(var entry:roles.entrySet()){
            var path="Earthworks/"+entry.getKey();
            var heavy = new ExternalNode(stable(scope,path), assembly.name + " "+path, "heavymatica:heavymatic");
            var spec = new GraphEvaluator.Geometry();
            spec.regions.addAll(entry.getValue());
            heavy.setComponent(path,spec.regions.size());
            heavy.data().addProperty("spec", WorkbenchFiles.regionsJson(spec, assembly.name));
            var mode=CutawayMode.WIREFRAME;
            String cutKey=assembly.graph.nodes.stream().filter(n->"Cutaway_Mode".equals(n.name)).map(n->n.id).findFirst().orElse("Cutaway_Mode");
            if(overrides!=null && (overrides.containsKey(cutKey)||overrides.containsKey("Cutaway_Mode"))){
                var value=overrides.getOrDefault(cutKey,overrides.get("Cutaway_Mode")).getAsString();
                try { mode=CutawayMode.valueOf(value); }
                catch(IllegalArgumentException ignored){
                    mode=switch(value){case "0" -> CutawayMode.ON; case "1" -> CutawayMode.CUTAWAY_ONLY;
                        case "3" -> CutawayMode.OFF; default -> CutawayMode.WIREFRAME;};
                }
            }
            heavy.data().addProperty("cutaway",mode.name());
            var regionBounds=spec.regions.getFirst().box();
            for(var region:spec.regions) regionBounds=regionBounds.union(region.box());
            heavy.setTransform(Transform.IDENTITY.withPos(regionBounds.min()));
            parts.add(heavy);
        }
        parts.addAll(splitBlocks(result,base,assembly.name,scope));
        Annotations notes = new Annotations();
        notes.addAll(result.notes, Placement.IDENTITY);
        return new Result(List.copyOf(parts), result.blocks.size(), result.regions.size(),
                evalNanos, notes, result.bounds());
    }

    private static UUID stable(String scope,String group){
        return UUID.nameUUIDFromBytes((scope+"#"+group).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /** First group owns overlapping positions. Keep the existing single part for ungrouped graphs. */
    public static List<ObjectNode> splitBlocks(GraphEvaluator.Geometry result,Path base,String name,String scope) throws IOException {
        var primary=new HashMap<dev.vitruvius.editor.core.Vec3i,String>();
        // Prefer hierarchical component tags over legacy selection/weathering groups.
        for(boolean hierarchical:new boolean[]{true,false})
            result.groups.forEach((path,members)->{
                if(path.contains("/")==hierarchical) members.forEach(p->primary.putIfAbsent(p,path));
            });
        var groups=new TreeMap<String,GraphEvaluator.Geometry>();
        result.blocks.forEach((p,cell)->groups.computeIfAbsent(primary.getOrDefault(p,primary.isEmpty()?"":"Other"),
            k->new GraphEvaluator.Geometry()).blocks.put(p,cell));
        var parts=new ArrayList<ObjectNode>();
        for(var entry:groups.entrySet()){
            var path=entry.getKey();
            var geo=entry.getValue();
            var origin=geo.bounds().min();
            var local=new GraphEvaluator.Geometry();
            geo.blocks.forEach((p,b)->local.blocks.put(p.sub(origin),b));
            Path output=base.resolve(".cache/assemblies/"+UUID.randomUUID()+".litematic");
            java.nio.file.Files.createDirectories(output.getParent());
            output.toFile().deleteOnExit();
            var schematic=WorkbenchFiles.toSchematic(local,name,"Vitruvius");
            dev.vitruvius.schematic.SchematicIo.writeLitematic(schematic,output);
            var part=new ObjectNode(stable(scope,path),path.isEmpty()?name:name+" "+path);
            if(!path.isEmpty()) part.setComponent(path,geo.blocks.size());
            part.setFile(base.relativize(output).toString().replace('\\','/'));
            part.setTransform(Transform.IDENTITY.withPos(origin));
            parts.add(part);
        }
        return parts;
    }
}
