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

    /** Assigns every block to exactly one component path according to the requested grouping mode. */
    public static Map<dev.vitruvius.editor.core.Vec3i, String> assignGroups(
            GraphEvaluator.Geometry result,
            dev.vitruvius.editor.core.ComponentGroups.GroupingMode mode) {
        if (mode == null || mode == dev.vitruvius.editor.core.ComponentGroups.GroupingMode.AUTHORED) {
            return assignPrimaryGroups(result);
        }
        var out = new HashMap<dev.vitruvius.editor.core.Vec3i, String>(result.blocks.size() * 2);
        for (var e : result.blocks.entrySet()) {
            String state = e.getValue().state();
            if (mode == dev.vitruvius.editor.core.ComponentGroups.GroupingMode.BLOCK_ID) {
                int br = state.indexOf('[');
                String id = br >= 0 ? state.substring(0, br) : state;
                int colon = id.indexOf(':');
                String shortId = colon >= 0 ? id.substring(colon + 1) : id;
                out.put(e.getKey(), "Blocks/" + shortId);
            } else {
                int colon = state.indexOf(':');
                String shortState = colon >= 0 ? state.substring(colon + 1) : state;
                out.put(e.getKey(), "States/" + shortState);
            }
        }
        return out;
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
            dev.vitruvius.editor.core.Box bounds,
            int diskWrites,
            int reusedParts
    ) {
        public Result(List<Node> parts, int blockCount, int regionCount, long evalNanos,
                      Annotations notes, dev.vitruvius.editor.core.Box bounds) {
            this(parts, blockCount, regionCount, evalNanos, notes, bounds, 0, 0);
        }
    }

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
        return evaluate(file, base, assembly, overrides, slice, slot, files, null, null, null, false);
    }

    public static Result evaluate(Path file, Path base, AssemblyIo.Lasm assembly, Map<String, JsonElement> overrides,
                                  AlignmentChunker.Slice slice, String slot, EvaluationCache evalCache,
                                  Map<String, String> prevDigests, Map<String, String> outDigests) throws IOException {
        try (var files = new OutputFiles()) {
            var r = evaluate(file, base, assembly, overrides, slice, slot, files, evalCache, prevDigests, outDigests, false);
            files.publish();
            return r;
        }
    }

    public static Result evaluate(Path file, Path base, AssemblyIo.Lasm assembly, Map<String, JsonElement> overrides,
                                  AlignmentChunker.Slice slice, String slot, OutputFiles files,
                                  EvaluationCache evalCache, Map<String, String> prevDigests,
                                  Map<String, String> outDigests, boolean draft) throws IOException {
        return evaluate(file, base, assembly, overrides, slice, slot, files, evalCache, prevDigests, outDigests, draft,
                dev.vitruvius.editor.core.ComponentGroups.GroupingMode.AUTHORED);
    }

    public static Result evaluate(Path file, Path base, AssemblyIo.Lasm assembly, Map<String, JsonElement> overrides,
                                  AlignmentChunker.Slice slice, String slot, OutputFiles files,
                                  EvaluationCache evalCache, Map<String, String> prevDigests,
                                  Map<String, String> outDigests, boolean draft,
                                  dev.vitruvius.editor.core.ComponentGroups.GroupingMode groupingMode) throws IOException {
        ProceduralAssets.validateSources(assembly, file.getParent());
        var sources = new WorkbenchFiles(file.getParent());
        long start = System.nanoTime();
        var evaluator = new GraphEvaluator(assembly.graph, sources, overrides, slice == null ? GraphEvaluator.LIMIT : 16_000_000)
                .slice(slice)
                .cancelWhen(Thread.currentThread()::isInterrupted);
        if (evalCache != null) {
            evalCache.keyedBy(file.getParent());
            evaluator.cached(evalCache);
        }
        var result = evaluator.geometry(assembly.graph.output);
        long evalNanos = System.nanoTime() - start;
        requirePlaceable(result, assembly.graph);
        String scope = file.toAbsolutePath() + "#" + (slice == null ? "full" : slice.index());
        List<Node> parts = new ArrayList<>();
        var roles = new TreeMap<String, List<GraphEvaluator.Region>>();
        for (var region : result.regions) {
            var role = region.metadata().get("role");
            roles.computeIfAbsent(role == null ? "CUSTOM" : role.getAsString(), k -> new ArrayList<>()).add(region);
        }
        for (var entry : roles.entrySet()) {
            var path = "Earthworks/" + entry.getKey();
            var heavy = new ExternalNode(stable(scope, path), assembly.name + " " + path, "heavymatica:heavymatic");
            var spec = new GraphEvaluator.Geometry();
            spec.regions.addAll(entry.getValue());
            heavy.setComponent(path, spec.regions.size());
            var mode = CutawayMode.WIREFRAME;
            var control = assembly.graph.nodes.stream().filter(n -> "Cutaway_Mode".equals(n.name)).findFirst();
            String cutKey = control.map(n -> n.id).orElse("Cutaway_Mode");
            var setting = overrides == null ? null : overrides.getOrDefault(cutKey, overrides.get("Cutaway_Mode"));
            if (setting != null || control.isPresent()) {
                var value = setting == null ? Long.toString(Math.round(control.get().value)) : setting.getAsString();
                try { mode = CutawayMode.valueOf(value); }
                catch (IllegalArgumentException ignored) {
                    mode = switch (value) {
                        case "0" -> CutawayMode.ON;
                        case "1" -> CutawayMode.CUTAWAY_ONLY;
                        case "3" -> CutawayMode.OFF;
                        default -> CutawayMode.WIREFRAME;
                    };
                }
            }
            heavy.data().addProperty("cutaway", mode.name());
            var regionBounds = spec.regions.getFirst().box();
            for (var region : spec.regions) regionBounds = regionBounds.union(region.box());
            heavy.data().addProperty("spec", WorkbenchFiles.regionsJson(spec, assembly.name, regionBounds.min()));
            heavy.setTransform(Transform.IDENTITY.withPos(regionBounds.min()));
            parts.add(heavy);
        }
        int[] ioStats = new int[2]; // [diskWrites, reusedParts]
        parts.addAll(splitBlocks(result, base, assembly.name, scope, slot, files, prevDigests, outDigests, draft, groupingMode, ioStats));
        Annotations notes = new Annotations();
        notes.addAll(result.notes, Placement.IDENTITY);
        return new Result(List.copyOf(parts), result.blocks.size(), result.regions.size(),
                evalNanos, notes, result.bounds(), ioStats[0], ioStats[1]);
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
            var parts = splitBlocks(result,base,name,scope,"",files,null,null,false,
                    dev.vitruvius.editor.core.ComponentGroups.GroupingMode.AUTHORED,new int[2]);
            files.publish();
            return parts;
        }
    }

    private static List<ObjectNode> splitBlocks(GraphEvaluator.Geometry result, Path base, String name, String scope,
                                                String slot, OutputFiles files,
                                                Map<String, String> prevDigests, Map<String, String> outDigests,
                                                boolean draft,
                                                dev.vitruvius.editor.core.ComponentGroups.GroupingMode groupingMode,
                                                int[] ioStats) throws IOException {
        var primary = assignGroups(result, groupingMode);
        var groups = new TreeMap<String, GraphEvaluator.Geometry>();
        result.blocks.forEach((p, cell) -> groups.computeIfAbsent(primary.getOrDefault(p, primary.isEmpty() ? "" : "Other"),
                k -> new GraphEvaluator.Geometry()).blocks.put(p, cell));
        String cacheSubdir = draft ? ".cache/assemblies-draft/" : ".cache/assemblies/";
        var parts = new ArrayList<ObjectNode>();
        for (var entry : groups.entrySet()) {
            var path = entry.getKey();
            var geo = entry.getValue();
            var origin = geo.bounds().min();
            Path output = base.resolve(cacheSubdir + stable(scope + slot, path) + ".litematic");
            String digest = computeGroupDigest(origin, geo);
            if (outDigests != null) outDigests.put(path, digest);
            boolean canReuse = prevDigests != null && digest.equals(prevDigests.get(path)) && java.nio.file.Files.isRegularFile(output);
            if (canReuse) {
                ioStats[1]++;
            } else {
                var local = new GraphEvaluator.Geometry();
                geo.blocks.forEach((p, b) -> local.blocks.put(p.sub(origin), b));
                java.nio.file.Files.createDirectories(output.getParent());
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
                var schematic = WorkbenchFiles.toSchematic(local, name, "Vitruvius");
                dev.vitruvius.schematic.SchematicIo.writeLitematic(schematic, files.stage(output, schematic));
                ioStats[0]++;
            }
            var part = new ObjectNode(stable(scope, path), path.isEmpty() ? name : name + " " + path);
            if (!path.isEmpty()) part.setComponent(path, geo.blocks.size());
            part.setFile(base.relativize(output).toString().replace('\\', '/'));
            part.setTransform(Transform.IDENTITY.withPos(origin));
            parts.add(part);
        }
        return parts;
    }

    /** Order-independent fast 64-bit content digest for unchanged-component reuse. */
    private static String computeGroupDigest(dev.vitruvius.editor.core.Vec3i origin, GraphEvaluator.Geometry geo) {
        long xor = 0L;
        long sum = 0L;
        for (var e : geo.blocks.entrySet()) {
            var p = e.getKey();
            long h = p.x() * 0x9E3779B97F4A7C15L ^ p.y() * 0xBF58476D1CE4E5B9L ^ p.z() * 0x94D049BB133111EBL;
            long sh = e.getValue().state().hashCode() & 0xFFFFFFFFL;
            long mix = h ^ Long.rotateLeft(sh, 17);
            mix = (mix ^ (mix >>> 30)) * 0xBF58476D1CE4E5B9L;
            xor ^= mix;
            sum += mix;
        }
        return origin.x() + "," + origin.y() + "," + origin.z() + ":" + geo.blocks.size() + ":"
                + Long.toHexString(xor) + ":" + Long.toHexString(sum);
    }
}
