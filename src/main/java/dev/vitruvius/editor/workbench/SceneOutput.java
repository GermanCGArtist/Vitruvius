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
    /** Stops geometry with blocking validation problems or draft previews on its way into the world or a file. */
    static void requirePlaceable(GraphEvaluator.Geometry geometry) throws Blocked {
        requirePlaceable(geometry, null);
    }

    static void requirePlaceable(GraphEvaluator.Geometry geometry, AssemblyGraph graph) throws Blocked {
        if (geometry != null && geometry.isDraft()) {
            throw new Blocked("Draft preview geometry cannot be exported or saved as final");
        }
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

    /** Hard guard ensuring a detailed evaluation result is full-detail and free of blocking diagnostics before export/save. */
    public static void requireExportable(DetailedResult detailed) throws Blocked {
        if (detailed == null) throw new Blocked("No evaluation result");
        if (detailed.draft()) {
            throw new Blocked("Draft preview geometry cannot be exported or saved as final");
        }
        if (detailed.result() != null && detailed.result().notes() != null) {
            var dedup = EvaluationReport.deduplicate(detailed.result().notes().diagnostics);
            var blocking = dedup.stream().filter(Diagnostic::blocks).toList();
            if (!blocking.isEmpty()) {
                throw new Blocked((blocking.size() == 1 ? "1 blocking problem: " : blocking.size() + " blocking problems, first: ")
                        + blocking.getFirst().text(), dedup, List.of());
            }
        }
    }

    /** Assigns every block to at most one authored component path (hierarchical paths win over flat groups). */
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
        return evaluateToSchematic(file, assembly, paramOverrides, true);
    }

    /**
     * Evaluates a procedural assembly graph in memory with optional per-instance parameter overrides.
     */
    public static Schematic evaluateToSchematic(
            Path file,
            AssemblyIo.Lasm assembly,
            Map<String, JsonElement> paramOverrides,
            boolean connectNeighbors) throws IOException {
        Path baseDir = file != null ? file.getParent() : null;
        if (baseDir != null) ProceduralAssets.validateSources(assembly, baseDir);
        GraphEvaluator.Sources sources = baseDir != null ? new WorkbenchFiles(baseDir) : path -> {
            throw new IllegalArgumentException("No base directory for source: " + path);
        };
        GraphEvaluator.Geometry result = new GraphEvaluator(assembly.graph, sources, paramOverrides)
                .geometry(assembly.graph.output);
        requirePlaceable(result);
        if (result.blocks.isEmpty()) return null;
        if (connectNeighbors) {
            result = NeighborConnections.connected(result, true, false);
        }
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

    /** Extended evaluation result carrying generation, draft flag, component fingerprints, in-memory schematics, and telemetry. */
    public record DetailedResult(
            Result result,
            long generation,
            boolean draft,
            Map<String, String> componentFingerprints,
            Map<String, Schematic> componentSchematics,
            EvaluationTelemetry.Snapshot telemetry
    ) {
        public DetailedResult {
            componentFingerprints = componentFingerprints == null || componentFingerprints.isEmpty()
                    ? Map.of() : Map.copyOf(componentFingerprints);
            componentSchematics = componentSchematics == null || componentSchematics.isEmpty()
                    ? Map.of() : Map.copyOf(componentSchematics);
        }

        public boolean isExportable() {
            if (draft) return false;
            if (result == null || result.notes() == null) return true;
            return result.notes().diagnostics.stream().noneMatch(Diagnostic::blocks);
        }
    }

    /** Result of splitting evaluated geometry into per-component scene parts with content fingerprints. */
    public record SplitResult(
            List<ObjectNode> parts,
            Map<String, String> fingerprints,
            Map<String, Schematic> schematics,
            int diskWrites,
            int skippedDiskWrites
    ) {
        public SplitResult {
            parts = List.copyOf(parts);
            fingerprints = fingerprints == null || fingerprints.isEmpty() ? Map.of() : Map.copyOf(fingerprints);
            schematics = schematics == null || schematics.isEmpty() ? Map.of() : Map.copyOf(schematics);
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
        return evaluateDetailed(file, base, assembly, overrides, slice, slot, files, EvaluationOptions.defaults()).result();
    }

    /** Convenience overload exposing disk-write/reuse telemetry for unchanged-component caching tests. */
    public static Result evaluate(Path file, Path base, AssemblyIo.Lasm assembly, Map<String, JsonElement> overrides,
                                  AlignmentChunker.Slice slice, String slot, EvaluationCache evalCache,
                                  Map<String, String> prevDigests, Map<String, String> outDigests) throws IOException {
        EvaluationOptions opts = EvaluationOptions.preview(
                0L, () -> false, evalCache, false, true,
                prevDigests == null ? Map.of() : prevDigests, null);
        try (var files = new OutputFiles()) {
            DetailedResult detailed = evaluateDetailed(file, base, assembly, overrides, slice, slot, files, opts);
            files.publish();
            if (outDigests != null) outDigests.putAll(detailed.componentFingerprints());
            return detailed.result();
        }
    }

    /**
     * Evaluates an assembly using {@link EvaluationOptions} (generation ID, cancellation token, bounded cache,
     * lightweight non-exportable draft mode, optional zero-disk in-memory schematics, fingerprint reuse, telemetry).
     */
    public static DetailedResult evaluateDetailed(
            Path file,
            Path base,
            AssemblyIo.Lasm assembly,
            Map<String, JsonElement> overrides,
            AlignmentChunker.Slice slice,
            String slot,
            OutputFiles files,
            EvaluationOptions options) throws IOException {
        return evaluateDetailed(file, base, assembly, overrides, slice, slot, files, options,
                dev.vitruvius.editor.core.ComponentGroups.GroupingMode.AUTHORED);
    }

    public static DetailedResult evaluateDetailed(
            Path file,
            Path base,
            AssemblyIo.Lasm assembly,
            Map<String, JsonElement> overrides,
            AlignmentChunker.Slice slice,
            String slot,
            OutputFiles files,
            EvaluationOptions options,
            dev.vitruvius.editor.core.ComponentGroups.GroupingMode groupingMode) throws IOException {
        EvaluationOptions opts = options == null ? EvaluationOptions.defaults() : options;
        if (opts.isCancelled()) {
            if (opts.telemetry() != null) opts.telemetry().recordCancellation();
            throw new java.util.concurrent.CancellationException("Evaluation cancelled");
        }
        EvaluationOptions effectiveOpts = opts.withCancelled(() -> opts.isCancelled() || Thread.currentThread().isInterrupted());
        Path fileParent = file != null ? file.getParent() : null;
        if (fileParent != null) ProceduralAssets.validateSources(assembly, fileParent);
        GraphEvaluator.Sources sources = fileParent != null ? new WorkbenchFiles(fileParent) : path -> {
            throw new IllegalArgumentException("No base directory for source: " + path);
        };
        long start = System.nanoTime();
        var result = new GraphEvaluator(assembly.graph, sources, overrides, slice == null ? GraphEvaluator.LIMIT : 16_000_000)
                .slice(slice)
                .options(effectiveOpts)
                .geometry(assembly.graph.output);
        long evalNanos = System.nanoTime() - start;
        if (effectiveOpts.telemetry() != null && effectiveOpts.telemetry().evalNanos() == 0L) {
            effectiveOpts.telemetry().addEvalNanos(evalNanos);
        }
        boolean isDraft = effectiveOpts.draft() || result.isDraft();
        if (!isDraft) requirePlaceable(result, assembly.graph);
        if (!isDraft && effectiveOpts.connectNeighbors() && !result.blocks.isEmpty()) {
            result = NeighborConnections.connected(result, true, false);
        }
        String scope = (file != null ? file.toAbsolutePath() : assembly.name) + "#" + (slice == null ? "full" : slice.index());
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
            if (isDraft) heavy.extra().addProperty("draft", true);
            var regionBounds = spec.regions.getFirst().box();
            for (var region : spec.regions) regionBounds = regionBounds.union(region.box());
            heavy.data().addProperty("spec", WorkbenchFiles.regionsJson(spec, assembly.name, regionBounds.min()));
            heavy.setTransform(Transform.IDENTITY.withPos(regionBounds.min()));
            parts.add(heavy);
        }
        SplitResult split = splitBlocks(result, base, assembly.name, scope, slot, files, effectiveOpts.withDraft(isDraft), groupingMode);
        parts.addAll(split.parts());
        Annotations notes = new Annotations();
        notes.addAll(result.notes, Placement.IDENTITY);
        Result summary = new Result(List.copyOf(parts), result.blocks.size(), result.regions.size(),
                evalNanos, notes, result.bounds(), split.diskWrites(), split.skippedDiskWrites());
        EvaluationTelemetry.Snapshot snap = effectiveOpts.telemetry() != null ? effectiveOpts.telemetry().snapshot() : null;
        return new DetailedResult(summary, effectiveOpts.generation(), isDraft, split.fingerprints(), split.schematics(), snap);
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
            var split = splitBlocks(result,base,name,scope,"",files,EvaluationOptions.defaults());
            files.publish();
            return split.parts();
        }
    }

    private record GroupMeta(String path, dev.vitruvius.editor.core.Box bounds, String fingerprint, int blockCount) {}
    /** Lightweight metadata memo keyed weakly by immutable Geometry identity (auto-freed on cache eviction). */
    private static final Map<GraphEvaluator.Geometry, List<GroupMeta>> SPLIT_META_MEMO =
            Collections.synchronizedMap(new WeakHashMap<>());

    public static SplitResult splitBlocks(
            GraphEvaluator.Geometry result,
            Path base,
            String name,
            String scope,
            String slot,
            OutputFiles files,
            EvaluationOptions options) throws IOException {
        return splitBlocks(result, base, name, scope, slot, files, options,
                dev.vitruvius.editor.core.ComponentGroups.GroupingMode.AUTHORED);
    }

    public static SplitResult splitBlocks(
            GraphEvaluator.Geometry result,
            Path base,
            String name,
            String scope,
            String slot,
            OutputFiles files,
            EvaluationOptions options,
            dev.vitruvius.editor.core.ComponentGroups.GroupingMode groupingMode) throws IOException {
        var mode = groupingMode == null ? dev.vitruvius.editor.core.ComponentGroups.GroupingMode.AUTHORED : groupingMode;
        boolean isAuthored = mode == dev.vitruvius.editor.core.ComponentGroups.GroupingMode.AUTHORED;
        EvaluationOptions opts = options == null ? EvaluationOptions.defaults() : options;
        long splitStart = System.nanoTime();
        var cancel = opts.cancelled();
        var telemetry = opts.telemetry();
        boolean isDraft = opts.draft() || result.isDraft();
        boolean writeDisk = opts.writeDisk() && base != null;
        String cacheSubdir = isDraft ? ".cache/assemblies-draft/" : ".cache/assemblies/";
        if (cancel.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            if (telemetry != null) telemetry.recordCancellation();
            throw new java.util.concurrent.CancellationException("Split cancelled");
        }
        var prevFingerprints = opts.previousFingerprints();
        if (isAuthored && result.isImmutable() && !prevFingerprints.isEmpty()) {
            List<GroupMeta> cachedMeta = SPLIT_META_MEMO.get(result);
            if (cachedMeta != null) {
                boolean allUnchanged = true;
                for (GroupMeta m : cachedMeta) {
                    String prevFp = prevFingerprints.get(m.path());
                    if (!m.fingerprint().equals(prevFp)) { allUnchanged = false; break; }
                    if (writeDisk) {
                        Path out = base.resolve(cacheSubdir + stable(scope + slot, m.path()) + ".litematic");
                        if (!java.nio.file.Files.isRegularFile(out)) { allUnchanged = false; break; }
                    }
                }
                if (allUnchanged) {
                    var parts = new ArrayList<ObjectNode>(cachedMeta.size());
                    var fingerprints = new LinkedHashMap<String, String>(cachedMeta.size());
                    for (GroupMeta m : cachedMeta) {
                        fingerprints.put(m.path(), m.fingerprint());
                        Path output = base != null ? base.resolve(cacheSubdir + stable(scope + slot, m.path()) + ".litematic") : null;
                        var part = new ObjectNode(stable(scope, m.path()), m.path().isEmpty() ? name : name + " " + m.path());
                        if (!m.path().isEmpty()) part.setComponent(m.path(), m.blockCount());
                        if (output != null && base != null) part.setFile(base.relativize(output).toString().replace('\\', '/'));
                        part.setTransform(Transform.IDENTITY.withPos(m.bounds().min()));
                        part.setEmbeddedSize(m.bounds().size());
                        part.extra().addProperty("fingerprint", m.fingerprint());
                        if (isDraft) part.extra().addProperty("draft", true);
                        if (!writeDisk) part.extra().addProperty("inMemory", true);
                        if (telemetry != null) telemetry.recordSkippedDiskWrite();
                        parts.add(part);
                    }
                    if (telemetry != null) telemetry.addSplitNanos(System.nanoTime() - splitStart);
                    return new SplitResult(parts, fingerprints, Map.of(), 0, cachedMeta.size());
                }
            }
        }
        var primary = assignGroups(result, mode);
        int visited = 0;
        var groups = new TreeMap<String, GraphEvaluator.Geometry>();
        for (var entry : result.blocks.entrySet()) {
            if ((visited++ & 4095) == 0 && (cancel.getAsBoolean() || Thread.currentThread().isInterrupted())) {
                if (telemetry != null) telemetry.recordCancellation();
                throw new java.util.concurrent.CancellationException("Split cancelled");
            }
            var p = entry.getKey();
            var key = primary.getOrDefault(p, primary.isEmpty() ? "" : "Other");
            groups.computeIfAbsent(key, k -> new GraphEvaluator.Geometry()).blocks.put(p, entry.getValue());
        }
        var parts = new ArrayList<ObjectNode>(groups.size());
        var fingerprints = new LinkedHashMap<String, String>(groups.size());
        var schematics = new LinkedHashMap<String, Schematic>(groups.size());
        var metaList = (isAuthored && result.isImmutable()) ? new ArrayList<GroupMeta>(groups.size()) : null;
        int diskWrites = 0;
        int skippedDiskWrites = 0;
        for (var entry : groups.entrySet()) {
            if (cancel.getAsBoolean() || Thread.currentThread().isInterrupted()) {
                if (telemetry != null) telemetry.recordCancellation();
                throw new java.util.concurrent.CancellationException("Split cancelled");
            }
            var path = entry.getKey();
            var geo = entry.getValue();
            var fpInfo = fingerprintAndBounds(path, geo, cancel, telemetry);
            var bounds = fpInfo.bounds();
            var origin = bounds.min();
            var fp = fpInfo.fingerprint();
            fingerprints.put(path, fp);
            if (metaList != null) metaList.add(new GroupMeta(path, bounds, fp, geo.blocks.size()));

            Path output = base != null ? base.resolve(cacheSubdir + stable(scope + slot, path) + ".litematic") : null;
            String prevFp = prevFingerprints.get(path);
            boolean unchanged = fp.equals(prevFp) && (!writeDisk || (output != null && java.nio.file.Files.isRegularFile(output)));

            var part = new ObjectNode(stable(scope, path), path.isEmpty() ? name : name + " " + path);
            if (!path.isEmpty()) part.setComponent(path, geo.blocks.size());
            if (output != null && base != null) part.setFile(base.relativize(output).toString().replace('\\', '/'));
            part.setTransform(Transform.IDENTITY.withPos(origin));
            part.setEmbeddedSize(bounds.size());
            part.extra().addProperty("fingerprint", fp);
            if (isDraft) part.extra().addProperty("draft", true);
            if (!writeDisk) part.extra().addProperty("inMemory", true);

            if (unchanged) {
                skippedDiskWrites++;
                if (telemetry != null) telemetry.recordSkippedDiskWrite();
            } else {
                var schematic = WorkbenchFiles.toSchematic(geo, name, "Vitruvius", origin, bounds,
                        () -> cancel.getAsBoolean() || Thread.currentThread().isInterrupted());
                schematics.put(path, schematic);
                if (writeDisk && output != null && files != null) {
                    long writeStart = System.nanoTime();
                    java.nio.file.Files.createDirectories(output.getParent());
                    if (cancel.getAsBoolean() || Thread.currentThread().isInterrupted()) {
                        if (telemetry != null) telemetry.recordCancellation();
                        throw new java.util.concurrent.CancellationException("Split cancelled");
                    }
                    dev.vitruvius.schematic.SchematicIo.writeLitematic(schematic, files.stage(output, schematic));
                    diskWrites++;
                    if (telemetry != null) {
                        telemetry.recordDiskWrite();
                        telemetry.addWriteNanos(System.nanoTime() - writeStart);
                    }
                } else {
                    skippedDiskWrites++;
                    if (telemetry != null) telemetry.recordSkippedDiskWrite();
                }
            }
            parts.add(part);
        }
        if (metaList != null) SPLIT_META_MEMO.put(result, List.copyOf(metaList));
        if (telemetry != null) telemetry.addSplitNanos(System.nanoTime() - splitStart);
        return new SplitResult(parts, fingerprints, schematics, diskWrites, skippedDiskWrites);
    }

    private record FingerprintInfo(String fingerprint, dev.vitruvius.editor.core.Box bounds) {}

    /** Order-independent 128-bit content fingerprint computed in a single pass alongside component bounds. */
    private static FingerprintInfo fingerprintAndBounds(
            String path,
            GraphEvaluator.Geometry geo,
            java.util.function.BooleanSupplier cancel,
            EvaluationTelemetry telemetry) {
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        long xorA = 0L, xorB = 0L, sumA = 0L, sumB = 0L, mix = 0L;
        Map<String, long[]> stateHashes = new HashMap<>(64);
        int visited = 0;
        for (var entry : geo.blocks.entrySet()) {
            if ((visited++ & 4095) == 0 && (cancel.getAsBoolean() || Thread.currentThread().isInterrupted())) {
                if (telemetry != null) telemetry.recordCancellation();
                throw new java.util.concurrent.CancellationException("Fingerprint cancelled");
            }
            var p = entry.getKey();
            int x = p.x(), y = p.y(), z = p.z();
            if (x < minX) minX = x;
            if (y < minY) minY = y;
            if (z < minZ) minZ = z;
            if (x > maxX) maxX = x;
            if (y > maxY) maxY = y;
            if (z > maxZ) maxZ = z;
            var cell = entry.getValue();
            String state = cell.state() == null ? "" : cell.state();
            long[] sh = stateHashes.computeIfAbsent(state, SceneOutput::hashString128);
            long beHash = cell.blockEntity() == null ? 0L : hashString128(cell.blockEntity().toString())[0];
            long posHash = mix64(x * 0x9E3779B97F4A7C15L ^ y * 0xBF58476D1CE4E5B9L ^ z * 0x94D049BB133111EBL);
            long h1 = mix64(posHash ^ sh[0] ^ beHash);
            long h2 = mix64(Long.rotateLeft(posHash, 21) ^ sh[1] ^ Long.rotateLeft(beHash, 37));
            xorA ^= h1;
            xorB ^= h2;
            sumA += h1;
            sumB += h2;
            mix += Long.rotateLeft(h1 ^ h2, (int) (h1 & 63L));
        }
        var bounds = geo.blocks.isEmpty()
                ? dev.vitruvius.editor.core.Box.ofSize(dev.vitruvius.editor.core.Vec3i.ZERO)
                : new dev.vitruvius.editor.core.Box(
                        new dev.vitruvius.editor.core.Vec3i(minX, minY, minZ),
                        new dev.vitruvius.editor.core.Vec3i(maxX + 1, maxY + 1, maxZ + 1));
        long[] pathHash = hashString128(path);
        long hi = mix64(pathHash[0] ^ xorA ^ sumB ^ (long) geo.blocks.size() * 0x9E3779B97F4A7C15L
                ^ mix64(minX * 31L + minY) ^ mix64(minZ * 31L + maxX));
        long lo = mix64(pathHash[1] ^ xorB ^ sumA ^ mix
                ^ mix64(maxY * 31L + maxZ) ^ Long.rotateLeft(xorA, 17));
        return new FingerprintInfo(String.format(Locale.ROOT, "%016x%016x", hi, lo), bounds);
    }

    private static long[] hashString128(String s) {
        long h1 = 0xCBF29CE484222325L;
        long h2 = 0x84222325CBF29CE4L;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            h1 ^= c;
            h1 *= 0x100000001B3L;
            h2 ^= c + (long) i * 31L;
            h2 *= 0x9E3779B97F4A7C15L;
        }
        return new long[]{mix64(h1 ^ s.length()), mix64(h2 ^ ((long) s.length() << 16))};
    }

    private static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }
}
