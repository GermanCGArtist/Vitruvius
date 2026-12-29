package dev.vitruvius.editor.workbench;

import com.google.gson.*;
import dev.vitruvius.editor.core.AssemblyNode;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.mc.LasmCache;
import dev.vitruvius.scene.BuildFiles;
import dev.vitruvius.scene.ExportScene;
import dev.vitruvius.scene.LivePlacement;
import dev.vitruvius.scene.LiveScene;
import dev.vitruvius.schematic.BlockPaletteGrid;
import dev.vitruvius.schematic.Schematic;
import dev.vitruvius.schematic.SchematicRegion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Deterministic regression tests for procedural preview optimizations:
 * exactness vs uncached full eval, 10 CloverFlex material leaves, blocking diagnostics,
 * lazy switch, cache key completeness, cancellation, draft export guards, zero disk writes,
 * visibility toggles, project close cancellation, reload, and bounded memory after 100 edits.
 */
final class PreviewOptimizationRegressionTest {
    private static final Path DISPOSABLE_MUENCHEN = Path.of("tmp", "preview-bench", "fixtures", "Muenchen Flex");

    private static boolean hasCloverFixture() {
        return Files.isRegularFile(DISPOSABLE_MUENCHEN.resolve("CloverFlex.lasm"))
                && Files.isRegularFile(DISPOSABLE_MUENCHEN.resolve("project.vproj"));
    }

    private static Map<String, JsonElement> loadSeededOverrides(Path vproj) throws IOException {
        JsonObject root = JsonParser.parseString(Files.readString(vproj, StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject raw = root.getAsJsonArray("nodes").get(0).getAsJsonObject().getAsJsonObject("paramOverrides");
        Map<String, JsonElement> out = new LinkedHashMap<>();
        for (var e : raw.entrySet()) out.put(e.getKey(), e.getValue().deepCopy());
        return out;
    }

    private static Map<String, String> nameToId(AssemblyGraph graph) {
        Map<String, String> map = new LinkedHashMap<>();
        for (var n : graph.nodes) if (n.parameter() && n.name != null) map.put(n.name, n.id);
        return map;
    }

    private static void putInt(Map<String, JsonElement> ov, Map<String, String> ids, String name, int v) {
        ov.put(ids.getOrDefault(name, name), new JsonPrimitive(v));
    }

    private static Map<String, JsonElement> copyOv(Map<String, JsonElement> src) {
        Map<String, JsonElement> out = new LinkedHashMap<>();
        for (var e : src.entrySet()) out.put(e.getKey(), e.getValue().deepCopy());
        return out;
    }

    private static void assertGeometryExact(GraphEvaluator.Geometry expected, GraphEvaluator.Geometry actual, String ctx) {
        assertEquals(expected.blocks.size(), actual.blocks.size(), ctx + " block count");
        assertEquals(expected.bounds(), actual.bounds(), ctx + " bounds");

        // Compare sorted positions and exact block states
        Comparator<Vec3i> posOrder = Comparator.comparingInt(Vec3i::y).thenComparingInt(Vec3i::z).thenComparingInt(Vec3i::x);
        List<Vec3i> expPos = new ArrayList<>(expected.blocks.keySet());
        List<Vec3i> actPos = new ArrayList<>(actual.blocks.keySet());
        expPos.sort(posOrder);
        actPos.sort(posOrder);
        assertEquals(expPos, actPos, ctx + " sorted positions");
        for (Vec3i p : expPos) {
            assertEquals(expected.blocks.get(p).state(), actual.blocks.get(p).state(), ctx + " state at " + p);
        }

        // Compare component paths and exact memberships
        assertEquals(new TreeSet<>(expected.groups.keySet()), new TreeSet<>(actual.groups.keySet()), ctx + " component paths");
        for (String group : expected.groups.keySet()) {
            assertEquals(expected.groups.get(group), actual.groups.get(group), ctx + " group members for " + group);
        }

        // Compare diagnostics (and fail on any blocking ERROR diagnostic)
        assertEquals(expected.notes.diagnostics.size(), actual.notes.diagnostics.size(), ctx + " diagnostics count");
        for (Diagnostic d : actual.notes.diagnostics) {
            assertNotEquals(Diagnostic.Severity.ERROR, d.severity(), ctx + " blocking diagnostic: " + d.title() + " - " + d.message());
        }
    }

    private static GraphEvaluator.Geometry eval(Path file, AssemblyIo.Lasm lasm, Map<String, JsonElement> ov,
                                                EvaluationCache cache, EvaluationTelemetry telemetry) {
        GraphEvaluator e = new GraphEvaluator(lasm.graph, new WorkbenchFiles(file.getParent()), ov);
        if (cache != null) e.cached(cache);
        if (telemetry != null) e.telemetry(telemetry);
        return e.geometry(lasm.graph.output);
    }

    @Test void cloverFlexMatchesUncachedAcrossConfigsAndMaterialLeavesAreDisjointExhaustive() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(hasCloverFixture(), "Muenchen Flex fixture not present");
        Path file = DISPOSABLE_MUENCHEN.resolve("CloverFlex.lasm");
        AssemblyIo.Lasm lasm = AssemblyIo.read(file);
        Map<String, JsonElement> base = loadSeededOverrides(DISPOSABLE_MUENCHEN.resolve("project.vproj"));
        Map<String, String> ids = nameToId(lasm.graph);
        putInt(base, ids, "A94_Lanes", 3);
        putInt(base, ids, "A99_Lanes", 2);
        putInt(base, ids, "Layout_Only", 0);

        EvaluationCache cache = new EvaluationCache();
        cache.keyedBy(file.getParent());

        // Base 3/2 cached vs uncached + 10 material leaves check
        GraphEvaluator.Geometry exp32 = eval(file, lasm, base, null, null);
        GraphEvaluator.Geometry act32 = eval(file, lasm, base, cache, new EvaluationTelemetry());
        assertGeometryExact(exp32, act32, "clover_3_2");

        // All 10 CloverFlex material leaves must be disjoint and exhaustive
        assertEquals(10, act32.groups.size(), "Expected exactly 10 CloverFlex material leaves");
        Set<Vec3i> covered = new HashSet<>();
        for (var entry : act32.groups.entrySet()) {
            for (Vec3i p : entry.getValue()) {
                assertTrue(act32.blocks.containsKey(p), "Ghost member in group " + entry.getKey() + " at " + p);
                assertTrue(covered.add(p), "Overlapping group membership at " + p + " in " + entry.getKey());
            }
        }
        assertEquals(act32.blocks.size(), covered.size(), "Material leaves must cover 100% of blocks");

        // Lane configs: 4/2, 4/4, 2/2
        for (int[] lanes : new int[][]{{4, 2}, {4, 4}, {2, 2}}) {
            Map<String, JsonElement> ov = copyOv(base);
            putInt(ov, ids, "A94_Lanes", lanes[0]);
            putInt(ov, ids, "A99_Lanes", lanes[1]);
            assertGeometryExact(
                    eval(file, lasm, ov, null, null),
                    eval(file, lasm, ov, cache, new EvaluationTelemetry()),
                    "lanes_" + lanes[0] + "_" + lanes[1]);
        }

        // NW edit sequence: merge +11, split -10, loop split -8, merge +6, reset, undo, redo
        Map<String, JsonElement> cur = copyOv(base);
        putInt(cur, ids, "Direct_NW_A94_Merge", 11);
        assertGeometryExact(eval(file, lasm, cur, null, null), eval(file, lasm, cur, cache, null), "nw_merge_p11");
        putInt(cur, ids, "Direct_NW_A99_Split", -10);
        assertGeometryExact(eval(file, lasm, cur, null, null), eval(file, lasm, cur, cache, null), "nw_split_m10");
        putInt(cur, ids, "Loop_NW_A94_Split", -8);
        assertGeometryExact(eval(file, lasm, cur, null, null), eval(file, lasm, cur, cache, null), "nw_loop_split_m8");
        putInt(cur, ids, "Loop_NW_A99_Merge", 6);
        Map<String, JsonElement> allNw = copyOv(cur);
        assertGeometryExact(eval(file, lasm, cur, null, null), eval(file, lasm, cur, cache, null), "nw_loop_merge_p6");
        // Reset
        assertGeometryExact(exp32, eval(file, lasm, base, cache, null), "nw_reset");
        // Undo (back to allNw)
        assertGeometryExact(eval(file, lasm, allNw, null, null), eval(file, lasm, allNw, cache, null), "nw_undo");
        // Redo (back to base)
        assertGeometryExact(exp32, eval(file, lasm, base, cache, null), "nw_redo");

        // Layout_Only=1 vs 0
        Map<String, JsonElement> layout = copyOv(base);
        putInt(layout, ids, "Layout_Only", 1);
        assertGeometryExact(eval(file, lasm, layout, null, null), eval(file, lasm, layout, cache, null), "layout_only");

        // Two instances sharing one source cache with distinct overrides
        Map<String, JsonElement> instB = copyOv(base);
        putInt(instB, ids, "Direct_SE_A94_Merge", 4);
        EvaluationTelemetry telB = new EvaluationTelemetry();
        assertGeometryExact(
                eval(file, lasm, instB, null, null),
                eval(file, lasm, instB, cache, telB),
                "two_instances_instB");
        assertTrue(telB.cacheHits() > 0, "Second instance must reuse unchanged upstream nodes from shared cache");
    }

    @Test void switchEvaluatesLazilyAndRecordsSkippedBranches() {
        AssemblyGraph g = new AssemblyGraph();
        var sw = g.add(AssemblyGraph.Op.SWITCH, "Choose");
        sw.switchInputs = 2;
        var a = g.add(AssemblyGraph.Op.PYTHON, "Active");
        a.code = "geo.set(0, 0, 0, \"minecraft:stone\")";
        var b = g.add(AssemblyGraph.Op.PYTHON, "Unused");
        b.code = "raise ValueError(\"unused branch must not run\")";
        sw.inputs.put("in0", a.id);
        sw.inputs.put("in1", b.id);
        sw.value = 0;
        var out = g.add(AssemblyGraph.Op.OUTPUT, "Out");
        out.inputs.put("geometry", sw.id);
        g.output = out.id;

        EvaluationTelemetry tel = new EvaluationTelemetry();
        GraphEvaluator eval = new GraphEvaluator(g, p -> new GraphEvaluator.Geometry()).telemetry(tel);
        var geo = eval.geometry(g.output);
        assertEquals(1, geo.blocks.size());
        assertFalse(eval.stats().containsKey(b.id), "Unused switch branch must never be evaluated");
        assertTrue(tel.skippedBranches() >= 1, "Telemetry must record skipped switch branch");
    }

    @Test void draftModeHardBlockedFromAllExportPaths() throws Exception {
        AssemblyGraph g = new AssemblyGraph();
        var box = g.add(AssemblyGraph.Op.SHAPE, "Box");
        box.vector = new Vec3d(2, 2, 2);
        box.block = "minecraft:stone";
        var out = g.add(AssemblyGraph.Op.OUTPUT, "Out");
        out.inputs.put("geometry", box.id);
        g.output = out.id;

        var geo = new GraphEvaluator(g, p -> new GraphEvaluator.Geometry()).draft(true).geometry(g.output);
        assertTrue(geo.isDraft());
        assertThrows(SceneOutput.Blocked.class, () -> SceneOutput.requirePlaceable(geo));

        // SceneOutput.requireExportable guard on DetailedResult
        var draftDetailed = new SceneOutput.DetailedResult(
                new SceneOutput.Result(List.of(), 0, 0, 0L, new Annotations(), Box.ofSize(Vec3i.ZERO)),
                1L, true, Map.of(), Map.of(), new EvaluationTelemetry(1L, true).snapshot());
        assertFalse(draftDetailed.isExportable());
        assertThrows(SceneOutput.Blocked.class, () -> SceneOutput.requireExportable(draftDetailed));

        // LivePlacement & ExportScene / BuildFiles draft guard
        var builder = BlockPaletteGrid.builder(1, 1, 1);
        builder.set(0, 0, 0, "minecraft:stone");
        var grid = builder.build();
        var schem = new Schematic("draft", "test", "", 0, 0, 1, 1, 1,
                Map.of("Main", new SchematicRegion("Main", 0, 0, 0, grid, List.of(), List.of())));
        var draftPlacement = new LivePlacement("p1", "DraftPart", null, schem,
                Transform.IDENTITY, true, true, 0, UUID.randomUUID(), List.of(), Set.of(), true, "fp1");
        assertTrue(draftPlacement.isDraft());
        assertThrows(IllegalStateException.class, () -> ExportScene.requireNotDraft(draftPlacement));
        LiveScene scene = new LiveScene();
        scene.putPlacement(draftPlacement);
        assertThrows(IllegalStateException.class, () -> BuildFiles.fileFor(scene, draftPlacement, Path.of("tmp")));
    }

    @Test void writeDiskFalseProducesZeroFilesAndPreviousFingerprintsSkipRewrite(@TempDir Path dir) throws Exception {
        Path lasmFile = dir.resolve("box.lasm");
        var lasm = new AssemblyIo.Lasm("Box");
        lasm.graph = new AssemblyGraph();
        lasm.graph.output = lasm.graph.add(AssemblyGraph.Op.OUTPUT, "Out").id;
        GraphScript.run(lasm.graph, """
                b = shape shape=box size=[3,2,3] block=minecraft:stone_bricks
                g = python name="tag" geometry=b
                code tag <<<
                for x, y, z, m in geo.blocks():
                    geo.add_to_group("Wall/stone_bricks", x, y, z)
                >>>
                output g
                arrange
                """);
        AssemblyIo.write(lasm, lasmFile);

        // 1. writeDisk = false -> zero files written, in-memory schematic returned, inMemory extra set
        Path inMemBase = dir.resolve("inmem");
        Files.createDirectories(inMemBase);
        EvaluationTelemetry t1 = new EvaluationTelemetry(1L, false);
        SceneOutput.DetailedResult r1;
        try (var files = new SceneOutput.OutputFiles()) {
            var opts = EvaluationOptions.preview(1L, () -> false, null, false, false, Map.of(), t1);
            r1 = SceneOutput.evaluateDetailed(lasmFile, inMemBase, lasm, Map.of(), null, "", files, opts);
            files.publish();
        }
        assertEquals(0L, t1.diskWrites());
        assertFalse(Files.exists(inMemBase.resolve(".cache")), "writeDisk=false must not create .cache files");
        assertTrue(r1.componentSchematics().containsKey("Wall/stone_bricks"));
        assertTrue(r1.componentFingerprints().containsKey("Wall/stone_bricks"));

        // 2. writeDisk = true first time -> writes 1 file; second time with previousFingerprints -> skips write
        Path diskBase = dir.resolve("disk");
        Files.createDirectories(diskBase);
        EvaluationTelemetry t2 = new EvaluationTelemetry(2L, false);
        SceneOutput.DetailedResult r2;
        try (var files = new SceneOutput.OutputFiles()) {
            var opts = EvaluationOptions.preview(2L, () -> false, null, false, true, Map.of(), t2);
            r2 = SceneOutput.evaluateDetailed(lasmFile, diskBase, lasm, Map.of(), null, "", files, opts);
            files.publish();
        }
        assertEquals(1L, t2.diskWrites());

        EvaluationTelemetry t3 = new EvaluationTelemetry(3L, false);
        try (var files = new SceneOutput.OutputFiles()) {
            var opts = EvaluationOptions.preview(3L, () -> false, null, false, true, r2.componentFingerprints(), t3);
            SceneOutput.evaluateDetailed(lasmFile, diskBase, lasm, Map.of(), null, "", files, opts);
            files.publish();
        }
        assertEquals(0L, t3.diskWrites(), "Unchanged fingerprint must skip disk write");
        assertTrue(t3.skippedDiskWrites() >= 1L);
    }

    @Test void cancellationStopsPythonAndLeavesCacheValid() {
        AssemblyGraph g = new AssemblyGraph();
        var py = g.add(AssemblyGraph.Op.PYTHON, "Loop");
        py.code = """
                total = 0
                for i in range(50000):
                    total = total + i
                geo.set(0, 0, 0, "minecraft:stone")
                """;
        var out = g.add(AssemblyGraph.Op.OUTPUT, "Out");
        out.inputs.put("geometry", py.id);
        g.output = out.id;

        EvaluationCache cache = new EvaluationCache();
        AtomicBoolean cancel = new AtomicBoolean(false);
        int[] checks = {0};
        EvaluationTelemetry tCancel = new EvaluationTelemetry();
        assertThrows(CancellationException.class, () ->
                new GraphEvaluator(g, p -> new GraphEvaluator.Geometry())
                        .cached(cache)
                        .telemetry(tCancel)
                        .cancelWhen(() -> ++checks[0] >= 5 || cancel.get())
                        .geometry(g.output));

        // Cache must still yield an exact valid evaluation afterwards
        var geo = new GraphEvaluator(g, p -> new GraphEvaluator.Geometry()).cached(cache).geometry(g.output);
        assertEquals(1, geo.blocks.size());
    }

    @Test void invalidCurveDiagnosticDetectedAsBlocking() {
        AssemblyGraph g = new AssemblyGraph();
        var py = g.add(AssemblyGraph.Op.PYTHON, "ValidateCurve");
        py.code = """
                validation.error("bad_curve", "Invalid curve", "Duplicate control points")
                geo.set(0, 0, 0, "minecraft:stone")
                """;
        var out = g.add(AssemblyGraph.Op.OUTPUT, "Out");
        out.inputs.put("geometry", py.id);
        g.output = out.id;

        var geo = new GraphEvaluator(g, p -> new GraphEvaluator.Geometry()).geometry(g.output);
        assertThrows(SceneOutput.Blocked.class, () -> SceneOutput.requirePlaceable(geo));
        assertTrue(geo.notes.diagnostics.stream().anyMatch(d -> d.severity() == Diagnostic.Severity.ERROR));
    }

    @Test void cacheKeysIncludeParamsSeedAndBlockState() {
        AssemblyGraph g = new AssemblyGraph();
        var inSeed = g.add(AssemblyGraph.Op.NUMBER_INPUT, "Seed");
        inSeed.value = 1;
        var inBlock = g.add(AssemblyGraph.Op.BLOCK_STATE_INPUT, "Block");
        inBlock.block = "minecraft:stone";
        var py = g.add(AssemblyGraph.Op.PYTHON, "Make");
        py.code = """
                # @param block block "Block" "minecraft:stone"
                geo.set(seed % 5, 0, 0, block)
                """;
        py.inputs.put("seed", inSeed.id);
        py.inputs.put("block", inBlock.id);
        var out = g.add(AssemblyGraph.Op.OUTPUT, "Out");
        out.inputs.put("geometry", py.id);
        g.output = out.id;

        EvaluationCache cache = new EvaluationCache();
        var g1 = new GraphEvaluator(g, p -> new GraphEvaluator.Geometry(), Map.of(inSeed.id, new JsonPrimitive(1), inBlock.id, new JsonPrimitive("minecraft:stone"))).cached(cache).geometry(g.output);
        var g2 = new GraphEvaluator(g, p -> new GraphEvaluator.Geometry(), Map.of(inSeed.id, new JsonPrimitive(2), inBlock.id, new JsonPrimitive("minecraft:stone"))).cached(cache).geometry(g.output);
        var g3 = new GraphEvaluator(g, p -> new GraphEvaluator.Geometry(), Map.of(inSeed.id, new JsonPrimitive(2), inBlock.id, new JsonPrimitive("minecraft:oak_planks"))).cached(cache).geometry(g.output);

        assertTrue(g1.blocks.containsKey(new Vec3i(1, 0, 0)));
        assertTrue(g2.blocks.containsKey(new Vec3i(2, 0, 0)));
        assertEquals("minecraft:oak_planks", g3.blocks.get(new Vec3i(2, 0, 0)).state());
    }

    @Test void boundedCacheAndMemoryStayBoundedAfter100Edits() {
        AssemblyGraph g = new AssemblyGraph();
        var inX = g.add(AssemblyGraph.Op.NUMBER_INPUT, "X");
        var py = g.add(AssemblyGraph.Op.PYTHON, "Strip");
        py.code = """
                for x in range(10):
                    for z in range(10):
                        geo.set(x + int(a), 0, z, "minecraft:stone")
                """;
        py.inputs.put("a", inX.id);
        var out = g.add(AssemblyGraph.Op.OUTPUT, "Out");
        out.inputs.put("geometry", py.id);
        g.output = out.id;

        EvaluationCache cache = new EvaluationCache(8, 500);
        for (int i = 0; i < 100; i++) {
            var ov = Map.<String, JsonElement>of(inX.id, new JsonPrimitive(i));
            var geo = new GraphEvaluator(g, p -> new GraphEvaluator.Geometry(), ov).cached(cache).geometry(g.output);
            assertEquals(100, geo.blocks.size());
        }
        EvaluationCache.Stats stats = cache.stats();
        assertTrue(stats.entries() <= 8, "Entries exceeded cap: " + stats.entries());
        assertTrue(stats.blocks() <= 500, "Block weight exceeded cap: " + stats.blocks());
        assertTrue(stats.evictions() > 0, "Expected LRU evictions over 100 distinct edits");
    }

    @Test void liveSceneVisibilityToggleAndLasmCacheCancelReload(@TempDir Path dir) throws Exception {
        // Visibility toggle on LiveScene
        var builder = BlockPaletteGrid.builder(1, 1, 1);
        builder.set(0, 0, 0, "minecraft:stone");
        var grid = builder.build();
        var schem = new Schematic("part", "test", "", 0, 0, 1, 1, 1,
                Map.of("Main", new SchematicRegion("Main", 0, 0, 0, grid, List.of(), List.of())));
        LiveScene scene = new LiveScene();
        scene.component("c1", true);
        scene.putPlacement(new LivePlacement("c1", "c1", null, schem, Transform.IDENTITY, true, true, 0, null, List.of(), Set.of()));
        assertEquals("minecraft:stone", scene.blockStateAt(0, 0, 0));
        long v1 = scene.visibilityVersion();
        scene.component("c1", false);
        assertTrue(scene.visibilityVersion() > v1);
        assertEquals(BlockPaletteGrid.AIR, scene.blockStateAt(0, 0, 0));
        scene.component("c1", true);
        assertEquals("minecraft:stone", scene.blockStateAt(0, 0, 0));

        // LasmCache reload & cancelInstance (project close)
        Path lasmFile = dir.resolve("reload.lasm");
        var lasm = new AssemblyIo.Lasm("Reload");
        lasm.graph = new AssemblyGraph();
        lasm.graph.output = lasm.graph.add(AssemblyGraph.Op.OUTPUT, "Out").id;
        GraphScript.run(lasm.graph, """
                b = shape shape=box size=[2,2,2] block=minecraft:stone
                output b
                """);
        AssemblyIo.write(lasm, lasmFile);

        LasmCache cache = new LasmCache();
        UUID id = UUID.randomUUID();
        AssemblyNode inst = new AssemblyNode(id, "Inst");
        assertNotNull(cache.parts(lasmFile, dir, inst));
        cache.cancelInstance(id);
        cache.invalidate(lasmFile);
        assertNotNull(cache.parts(lasmFile, dir, inst));
    }
}
