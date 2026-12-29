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
        private final List<Diagnostic> diagnostics;
        private final List<String> affectedControls;

        Blocked(String why) {
            this(why, List.of(), List.of());
        }

        Blocked(String why, List<Diagnostic> diagnostics, List<String> affectedControls) {
            super(why);
            this.diagnostics = List.copyOf(diagnostics);
            this.affectedControls = List.copyOf(affectedControls);
        }

        public List<Diagnostic> diagnostics() { return diagnostics; }
        public List<String> affectedControls() { return affectedControls; }
    }

    /** Stops geometry with blocking validation problems on its way into the world or a file. */
    static void requirePlaceable(GraphEvaluator.Geometry geometry) throws Blocked {
        requirePlaceable(geometry, null);
    }

    static void requirePlaceable(GraphEvaluator.Geometry geometry, AssemblyGraph graph) throws Blocked {
        String why = Diagnostic.blockReason(geometry);
        if (why != null) {
            List<Diagnostic> dedup = EvaluationReport.deduplicate(geometry.notes.diagnostics);
            LinkedHashSet<String> controls = new LinkedHashSet<>();
            for (Diagnostic d : dedup) {
                if (d.blocks()) controls.addAll(EvaluationReport.resolveAffectedControlIds(graph, d));
            }
            throw new Blocked(why, dedup, List.copyOf(controls));
        }
    }

    /**
     * Shared primary component-path assignment so {@link EvaluationReport} and {@link #splitBlocks}
     * never diverge. Hierarchical paths take precedence over flat legacy groups.
     */
    public static Map<dev.vitruvius.editor.core.Vec3i, String> assignPrimaryGroups(GraphEvaluator.Geometry result) {
        var primary = new HashMap<dev.vitruvius.editor.core.Vec3i, String>();
        for (boolean hierarchical : new boolean[]{true, false}) {
            result.groups.forEach((path, members) -> {
                if (path.contains("/") == hierarchical) members.forEach(p -> primary.putIfAbsent(p, path));
            });
        }
        return primary;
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
        requirePlaceable(result, assembly.graph);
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
        var placement=earthworks(node,world);
        PlacementStore.add(placement);
        return placement;
    }

    public static HeavymaticPlacement earthworks(ExternalNode node,Transform world){
        var spec=HeavymaticJson.read(node.data().get("spec").getAsString());
        var placement=HeavymaticPlacement.create(spec,node.name(),0,0,0);
        // Avoid notifying the global change hook for each role and cell during reconciliation.
        return HeavymaticPlacement.restore(placement.id(),node.name(),placement.spec(),
                ProxySync.copyTransform(placement,world),true,
                CutawayMode.valueOf(node.data().get("cutaway").getAsString()),
                placement.regionVisible(),null,0,false);
    }

    public static Result evaluate(Path file,Path base,AssemblyIo.Lasm assembly,Map<String,JsonElement> overrides,
                                  AlignmentChunker.Slice slice) throws IOException {
        try (var files = new OutputFiles()) {
            var result = evaluate(file,base,assembly,overrides,slice,"",files);
            files.publish();
            return result;
        }
    }

    public static Result evaluate(Path file,Path base,AssemblyIo.Lasm assembly,Map<String,JsonElement> overrides,
                                  AlignmentChunker.Slice slice,String slot,OutputFiles files) throws IOException {
        ProceduralAssets.validateSources(assembly, file.getParent());
        var sources = new WorkbenchFiles(file.getParent());
        long start = System.nanoTime();
        var result = new GraphEvaluator(assembly.graph, sources, overrides,slice==null?GraphEvaluator.LIMIT:16_000_000).slice(slice)
                .cancelWhen(Thread.currentThread()::isInterrupted).geometry(assembly.graph.output);
        long evalNanos = System.nanoTime() - start;
        requirePlaceable(result, assembly.graph);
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
            var mode=CutawayMode.WIREFRAME;
            var control=assembly.graph.nodes.stream().filter(n->"Cutaway_Mode".equals(n.name)).findFirst();
            String cutKey=control.map(n->n.id).orElse("Cutaway_Mode");
            var setting=overrides==null?null:overrides.getOrDefault(cutKey,overrides.get("Cutaway_Mode"));
            if(setting!=null || control.isPresent()){
                var value=setting==null?Long.toString(Math.round(control.get().value)):setting.getAsString();
                try { mode=CutawayMode.valueOf(value); }
                catch(IllegalArgumentException ignored){
                    mode=switch(value){case "0" -> CutawayMode.ON; case "1" -> CutawayMode.CUTAWAY_ONLY;
                        case "3" -> CutawayMode.OFF; default -> CutawayMode.WIREFRAME;};
                }
            }
            heavy.data().addProperty("cutaway",mode.name());
            var regionBounds=spec.regions.getFirst().box();
            for(var region:spec.regions) regionBounds=regionBounds.union(region.box());
            heavy.data().addProperty("spec", WorkbenchFiles.regionsJson(spec, assembly.name, regionBounds.min()));
            heavy.setTransform(Transform.IDENTITY.withPos(regionBounds.min()));
            parts.add(heavy);
        }
        parts.addAll(splitBlocks(result,base,assembly.name,scope,slot,files));
        Annotations notes = new Annotations();
        notes.addAll(result.notes, Placement.IDENTITY);
        return new Result(List.copyOf(parts), result.blocks.size(), result.regions.size(),
                evalNanos, notes, result.bounds());
    }

    private static UUID stable(String scope,String group){
        return UUID.nameUUIDFromBytes((scope+"#"+group).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /** Keep the last complete generation intact while a replacement is being evaluated. */
    public static final class OutputFiles implements AutoCloseable {
        private record Output(Path file, Schematic schematic) {}
        private final Map<Path,Output> staged = new LinkedHashMap<>();

        private Path stage(Path output,Schematic schematic) throws IOException {
            var temp = java.nio.file.Files.createTempFile(output.getParent(),"part-", ".tmp");
            staged.put(temp,new Output(output,schematic));
            return temp;
        }

        public void publish() throws IOException {
            for (var entry : staged.entrySet()) {
                var output = entry.getValue().file;
                java.nio.file.Files.move(entry.getKey(),output,java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                dev.vitruvius.schematic.SchematicCache.shared().rememberWritten(output,entry.getValue().schematic);
                dev.vitruvius.editor.mc.SchematicInfo.shared().invalidate(output);
            }
            staged.clear();
        }

        @Override public void close() {
            for (var temp : staged.keySet()) {
                try { java.nio.file.Files.deleteIfExists(temp); }
                catch (IOException ignored) { temp.toFile().deleteOnExit(); }
            }
        }
    }

    /** First group owns overlapping positions. Keep the existing single part for ungrouped graphs. */
    public static List<ObjectNode> splitBlocks(GraphEvaluator.Geometry result,Path base,String name,String scope) throws IOException {
        try (var files = new OutputFiles()) {
            var parts = splitBlocks(result,base,name,scope,"",files);
            files.publish();
            return parts;
        }
    }

    private static List<ObjectNode> splitBlocks(GraphEvaluator.Geometry result,Path base,String name,String scope,
                                                 String slot,OutputFiles files) throws IOException {
        var primary=assignPrimaryGroups(result);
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
            Path output=base.resolve(".cache/assemblies/"+stable(scope+slot,path)+".litematic");
            java.nio.file.Files.createDirectories(output.getParent());
            if(Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
            var schematic=WorkbenchFiles.toSchematic(local,name,"Vitruvius");
            dev.vitruvius.schematic.SchematicIo.writeLitematic(schematic,files.stage(output,schematic));
            var part=new ObjectNode(stable(scope,path),path.isEmpty()?name:name+" "+path);
            if(!path.isEmpty()) part.setComponent(path,geo.blocks.size());
            part.setFile(base.relativize(output).toString().replace('\\','/'));
            part.setTransform(Transform.IDENTITY.withPos(origin));
            parts.add(part);
        }
        return parts;
    }
}
