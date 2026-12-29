package dev.vitruvius.editor.workbench;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import dev.vitruvius.editor.core.AssemblyNode;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.mc.LasmCache;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class ResponsivePreviewTest {
    @TempDir Path temp;

    @Test
    void dirtySubgraphCachingReusesUnchangedBranchesAndMatchesUncachedExactly() throws Exception {
        Path lasmFile = TestFixtures.writeSyntheticHda(temp, "fork.lasm");
        AssemblyIo.Lasm asm = AssemblyIo.read(lasmFile);
        Map<String, String> ids = TestFixtures.mapInputNamesToIds(asm.graph);

        EvaluationCache cache = new EvaluationCache();
        cache.keyedBy(lasmFile.getParent());
        WorkbenchFiles src = new WorkbenchFiles(lasmFile.getParent());

        Map<String, JsonElement> ov1 = new LinkedHashMap<>();
        TestFixtures.putInt(ov1, ids, "Strip_Width", 3);
        TestFixtures.putInt(ov1, ids, "Fork_Offset", 0);
        new GraphEvaluator(asm.graph, src, ov1).cached(cache).geometry(asm.graph.output);

        // Edit Fork_Offset only -> strip_lower must NOT recompute!
        Map<String, JsonElement> ov2 = TestFixtures.copyOverrides(ov1);
        TestFixtures.putInt(ov2, ids, "Fork_Offset", 2);
        GraphEvaluator cachedEval = new GraphEvaluator(asm.graph, src, ov2).cached(cache);
        GraphEvaluator.Geometry cachedGeo = cachedEval.geometry(asm.graph.output);

        assertTrue(cache.hits() > 0, "Expected cache hits on unchanged strip_lower branch");
        assertTrue(asm.graph.nodes.stream()
                .filter(n -> "strip_lower".equals(n.name))
                .noneMatch(n -> cachedEval.computed.contains(n.id)),
                "strip_lower must not recompute when only Fork_Offset changes");

        // Exact equivalence against uncached evaluation
        GraphEvaluator.Geometry uncachedGeo = new GraphEvaluator(asm.graph, src, ov2).geometry(asm.graph.output);
        assertExactEquivalence(uncachedGeo, cachedGeo);
    }

    @Test
    void boundedEvaluationCacheEvictsUnderLimitAndStaysStableAcross100Edits() throws Exception {
        Path lasmFile = TestFixtures.writeSmallArchHda(temp, "arch.lasm");
        AssemblyIo.Lasm asm = AssemblyIo.read(lasmFile);
        Map<String, String> ids = TestFixtures.mapInputNamesToIds(asm.graph);
        EvaluationCache cache = new EvaluationCache(4, 2_000);
        cache.keyedBy(lasmFile.getParent());
        WorkbenchFiles src = new WorkbenchFiles(lasmFile.getParent());

        for (int i = 0; i < 100; i++) {
            Map<String, JsonElement> ov = new LinkedHashMap<>();
            TestFixtures.putInt(ov, ids, "Width", 6 + (i % 12));
            TestFixtures.putInt(ov, ids, "Height", 5 + (i % 6));
            new GraphEvaluator(asm.graph, src, ov).cached(cache).geometry(asm.graph.output);
        }
        assertTrue(cache.size() <= 4, "Cache size must stay bounded: " + cache.size());
        assertTrue(cache.cachedBlocks() <= 2_000 || cache.size() <= 1, "Cached blocks must stay bounded: " + cache.cachedBlocks());
    }

    @Test
    void cancellationLeavesEvaluationCacheValid() throws Exception {
        Path lasmFile = TestFixtures.writeSmallArchHda(temp, "arch_cancel.lasm");
        AssemblyIo.Lasm asm = AssemblyIo.read(lasmFile);
        Map<String, String> ids = TestFixtures.mapInputNamesToIds(asm.graph);
        EvaluationCache cache = new EvaluationCache();
        cache.keyedBy(lasmFile.getParent());
        WorkbenchFiles src = new WorkbenchFiles(lasmFile.getParent());

        Map<String, JsonElement> ov1 = Map.of(ids.get("Width"), new JsonPrimitive(10));
        GraphEvaluator.Geometry expected = new GraphEvaluator(asm.graph, src, ov1).cached(cache).geometry(asm.graph.output);
        int sizeBefore = cache.size();

        Map<String, JsonElement> ov2 = Map.of(ids.get("Width"), new JsonPrimitive(14));
        assertThrows(java.util.concurrent.CancellationException.class, () ->
                new GraphEvaluator(asm.graph, src, ov2).cached(cache).cancelWhen(() -> true).geometry(asm.graph.output));

        // Cache must still yield exact valid result for ov1 and ov2 after cancellation
        GraphEvaluator.Geometry after = new GraphEvaluator(asm.graph, src, ov1).cached(cache).geometry(asm.graph.output);
        assertExactEquivalence(expected, after);
        assertTrue(cache.size() >= sizeBefore);
    }

    @Test
    void unchangedComponentDiskWriteReuseSkipsUnchangedLitematics() throws Exception {
        Path lasmFile = TestFixtures.writeSyntheticHda(temp, "reuse.lasm");
        AssemblyIo.Lasm asm = AssemblyIo.read(lasmFile);
        Map<String, String> ids = TestFixtures.mapInputNamesToIds(asm.graph);
        Path outDir = temp.resolve("out");
        Files.createDirectories(outDir);

        Map<String, String> digests = new LinkedHashMap<>();
        Map<String, JsonElement> ov1 = Map.of(ids.get("Fork_Offset"), new JsonPrimitive(0));
        SceneOutput.Result r1 = SceneOutput.evaluate(lasmFile, outDir, asm, ov1, null, "#inst", new EvaluationCache(), null, digests);
        assertTrue(r1.diskWrites() >= 3, "First run should write all component .litematic files");
        assertEquals(0, r1.reusedParts());

        // Edit Fork_Offset -> Deck/basalt is UNCHANGED and must reuse its .litematic without rewriting!
        Map<String, JsonElement> ov2 = Map.of(ids.get("Fork_Offset"), new JsonPrimitive(2));
        Map<String, String> digests2 = new LinkedHashMap<>();
        SceneOutput.Result r2 = SceneOutput.evaluate(lasmFile, outDir, asm, ov2, null, "#inst", new EvaluationCache(), digests, digests2);
        assertTrue(r2.reusedParts() >= 1, "Unchanged Deck/basalt component should skip disk write & reuse part");
        assertTrue(r2.diskWrites() < r1.diskWrites(), "Expected fewer disk writes on partial edit");
    }

    @Test
    void draftWhileDraggingNeverOverwritesFinalAndRebuildsFullOnRelease() throws Exception {
        Path lasmFile = TestFixtures.writeSyntheticHda(temp, "draft_test.lasm");
        AssemblyIo.Lasm asm = AssemblyIo.read(lasmFile);
        assertEquals("Layout_Only", DraftCapability.detect(asm).map(n -> n.name).orElse(null));

        LasmCache cache = new LasmCache();
        AssemblyNode inst = new AssemblyNode(UUID.randomUUID(), "DraftInst");
        inst.setSource(new AssemblyNode.Link("draft_test.lasm"));
        Path base = temp.resolve("proj");
        Files.createDirectories(base);

        // 1. Initial final build
        var finalParts1 = cache.parts(lasmFile, base, inst);
        assertNotNull(finalParts1);
        int finalBlocks = cache.metadata(lasmFile, inst).blockCount();
        assertNull(cache.exportBlockReason(lasmFile, inst));

        // 2. Enter drag -> draft mode produces fewer blocks (skips Barriers/iron_bars), blocks export, uses separate dir
        cache.setDragging(lasmFile, inst, true);
        Map<String, String> ids = TestFixtures.mapInputNamesToIds(asm.graph);
        inst.setParamOverride(ids.get("Fork_Offset"), new JsonPrimitive(2));
        var draftParts = cache.parts(lasmFile, base, inst);
        assertNotNull(draftParts);
        int draftBlocks = cache.metadata(lasmFile, inst).blockCount();
        assertTrue(draftBlocks < finalBlocks, "Draft mode should produce lighter geometry than full detail");
        assertNotNull(cache.exportBlockReason(lasmFile, inst), "Draft output must NEVER be exportable");
        assertTrue(Files.isDirectory(base.resolve(".cache/assemblies-draft")), "Draft parts must write to separate cache dir");

        // 3. Release drag -> automatically rebuilds full final detail and allows export
        cache.setDragging(lasmFile, inst, false);
        var finalParts2 = cache.parts(lasmFile, base, inst);
        assertNotNull(finalParts2);
        int finalBlocks2 = cache.metadata(lasmFile, inst).blockCount();
        assertEquals(finalBlocks, finalBlocks2, "Release rebuild must restore full detail block count");
        assertNull(cache.exportBlockReason(lasmFile, inst));
    }

    @Test
    void twoInstancesSharingOneSourceAndProjectCloseCleanup() throws Exception {
        Path lasmFile = TestFixtures.writeSyntheticHda(temp, "shared.lasm");
        AssemblyIo.Lasm asm = AssemblyIo.read(lasmFile);
        Map<String, String> ids = TestFixtures.mapInputNamesToIds(asm.graph);
        LasmCache cache = new LasmCache();
        Path projDir = temp.resolve("proj_close");
        Files.createDirectories(projDir);

        AssemblyNode a = new AssemblyNode(UUID.randomUUID(), "A");
        AssemblyNode b = new AssemblyNode(UUID.randomUUID(), "B");
        a.setParamOverride(ids.get("Fork_Offset"), new JsonPrimitive(0));
        b.setParamOverride(ids.get("Fork_Offset"), new JsonPrimitive(3));
        b.setParamOverride(ids.get("Strip_Width"), new JsonPrimitive(5));

        var pA = cache.parts(lasmFile, projDir, a);
        var pB = cache.parts(lasmFile, projDir, b);
        assertNotNull(pA);
        assertNotNull(pB);
        assertNotEquals(cache.metadata(lasmFile, a).blockCount(), cache.metadata(lasmFile, b).blockCount());
        var bridgeA = pA.stream().filter(n -> n.componentPath().equals("Bridge/smooth_stone")).findFirst().orElseThrow();
        var bridgeB = pB.stream().filter(n -> n.componentPath().equals("Bridge/smooth_stone")).findFirst().orElseThrow();
        assertNotEquals(bridgeA.localTransform().pos(), bridgeB.localTransform().pos());

        // Project close clears project-scoped caches cleanly
        cache.cancelForBase(projDir);
        assertNull(cache.metadata(lasmFile, a));
        assertNull(cache.metadata(lasmFile, b));
    }

    @Test
    void switchNodeIsLazyAndSkipsInactiveBranch() throws Exception {
        Path lasmFile = TestFixtures.writeSyntheticHda(temp, "lazy_sw.lasm");
        AssemblyIo.Lasm asm = AssemblyIo.read(lasmFile);
        Map<String, String> ids = TestFixtures.mapInputNamesToIds(asm.graph);
        WorkbenchFiles src = new WorkbenchFiles(lasmFile.getParent());

        Map<String, JsonElement> draftOv = Map.of(ids.get("Layout_Only"), new JsonPrimitive(1));
        GraphEvaluator ev = new GraphEvaluator(asm.graph, src, draftOv);
        ev.geometry(asm.graph.output);

        assertTrue(asm.graph.nodes.stream()
                .filter(n -> "add_detail".equals(n.name))
                .noneMatch(n -> ev.computed.contains(n.id)),
                "Switch must not evaluate inactive add_detail branch when Layout_Only=1");
    }

    private static void assertExactEquivalence(GraphEvaluator.Geometry expected, GraphEvaluator.Geometry actual) {
        assertEquals(expected.blocks.size(), actual.blocks.size(), "block count mismatch");
        TreeMap<String, String> eSorted = new TreeMap<>();
        expected.blocks.forEach((p, c) -> eSorted.put(p.x() + "," + p.y() + "," + p.z(), c.state()));
        TreeMap<String, String> aSorted = new TreeMap<>();
        actual.blocks.forEach((p, c) -> aSorted.put(p.x() + "," + p.y() + "," + p.z(), c.state()));
        assertEquals(eSorted, aSorted, "sorted positions/states mismatch");
        assertEquals(expected.groups.keySet(), actual.groups.keySet(), "group keys mismatch");
        for (String g : expected.groups.keySet()) {
            assertEquals(expected.groups.get(g), actual.groups.get(g), "group members mismatch for " + g);
        }
        assertEquals(expected.bounds(), actual.bounds(), "bounds mismatch");
        assertEquals(EvaluationReport.deduplicate(expected.notes.diagnostics).size(),
                EvaluationReport.deduplicate(actual.notes.diagnostics).size(), "diagnostic count mismatch");
    }
}
