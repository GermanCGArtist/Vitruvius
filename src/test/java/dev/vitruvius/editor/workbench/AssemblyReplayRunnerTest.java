package dev.vitruvius.editor.workbench;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.vitruvius.editor.io.AssemblyIo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.*;

import static dev.vitruvius.editor.workbench.AssemblyReplayRunner.*;
import static org.junit.jupiter.api.Assertions.*;

class AssemblyReplayRunnerTest {
    @TempDir Path temp;

    @Test
    void replaysEditsUndoRedoResetReloadAndUpgradeOnSyntheticHda() throws Exception {
        Path v1 = TestFixtures.writeSyntheticHda(temp.resolve("v1"), "fork.lasm");
        Path v2 = TestFixtures.writeSyntheticHda(temp.resolve("v2"), "fork.lasm");
        AssemblyIo.Lasm asm = AssemblyIo.read(v1);
        Map<String, String> ids = TestFixtures.mapInputNamesToIds(asm.graph);

        Map<String, JsonElement> initial = new LinkedHashMap<>();
        initial.put(ids.get("Branch_Curve"), TestFixtures.syntheticCurveOverride());

        GraphEvaluator.Geometry baseline = new GraphEvaluator(asm.graph, new WorkbenchFiles(v1.getParent()), initial)
                .geometry(asm.graph.output);

        List<Step> steps = List.of(
                new SetInt("Strip_Width", 4),
                new SetInt("Fork_Offset", 3),
                new MoveCurvePoint("Branch_Curve", 1, 2, 0, 0),
                new ReverseCurve("Branch_Curve"),
                new Undo(),
                new Redo(),
                new ResetControl("Fork_Offset"),
                new ResetControl("Strip_Width"),
                new ResetControl("Branch_Curve"),
                new SetCurve("Branch_Curve", TestFixtures.syntheticCurveOverride()),
                new Reload(),
                new UpgradeSource(v2)
        );

        ReplayResult res = replay(temp.resolve("run"), v1, initial, steps, List.of(noBlockingDiagnostics()));
        assertTrue(res.passed(), "Failed at step " + res.failedStepIndex() + " (" + res.failedStep() + "): " + res.reason());
        assertTrue(sameBlocks(baseline, res.finalGeometry()), "After resetting edits and upgrading, geometry must match baseline");
    }

    @Test
    void minimizesFailingSequenceAndLogsSmallestSubsequence() throws Exception {
        Path lasm = TestFixtures.writeSyntheticHda(temp.resolve("min_src"), "fork.lasm");
        List<Step> steps = List.of(
                new SetInt("Strip_Width", 4),
                new SetInt("Fork_Offset", 2),
                new SetInt("Fork_Offset", 9), // causes blocking error
                new SetInt("Strip_Width", 3)
        );
        ReplayResult initial = replay(temp.resolve("min_init"), lasm, Map.of(), steps, List.of(noBlockingDiagnostics()));
        assertFalse(initial.passed());

        List<Step> minimal = minimizeFailingSequence(temp.resolve("min_dbg"), lasm, Map.of(), steps, List.of(noBlockingDiagnostics()));
        assertEquals(1, minimal.size(), "Expected smallest failing subsequence of size 1, got: " + minimal);
        assertEquals(new SetInt("Fork_Offset", 9), minimal.getFirst());
    }

    @Test
    void detectsDoubleWidthOffsetDefectGenerically() throws Exception {
        Path mutant = TestFixtures.writeDoubleOffsetMutantHda(temp.resolve("mutant"), "mutant.lasm");
        JsonObject curve = new JsonObject();
        com.google.gson.JsonArray pts = new com.google.gson.JsonArray();
        for (int[] p : new int[][]{{0, 0, 0}, {4, 0, 0}, {8, 0, 0}}) {
            com.google.gson.JsonArray a = new com.google.gson.JsonArray();
            a.add(p[0]); a.add(p[1]); a.add(p[2]);
            pts.add(a);
        }
        curve.add("points", pts);
        curve.addProperty("closed", false);
        curve.addProperty("smooth", false);

        String violation = checkSingleOffsetInvariant(temp.resolve("off"), mutant,
                "Width", 2, 3, "Path_Curve", curve, 0, 4.0, 0.5);
        assertNotNull(violation, "Double-offset mutant must be flagged");
        assertTrue(violation.contains("expected shift 4.0"), violation);
        assertTrue(violation.contains("got 8.0"), violation);
    }

    @Test
    void replaysCloverFlexWorkflowMatrixIfAvailable() throws Exception {
        Optional<TestFixtures.CloverFixture> opt = TestFixtures.copyCloverFlex(temp.resolve("clover_src"));
        if (opt.isEmpty()) return;
        TestFixtures.CloverFixture cf = opt.get();

        // NW direct A94 merge +11, A99 split -10, loop A94 split -8, A99 merge +6, reset, undo, redo, reload
        List<Step> steps = List.of(
                new SetInt("Direct_NW_A94_Merge", 11),
                new SetInt("Direct_NW_A99_Split", -10),
                new SetInt("Loop_NW_A94_Split", -8),
                new SetInt("Loop_NW_A99_Merge", 6),
                new SetInt("A94_Lanes", 4),
                new SetInt("A99_Lanes", 4),
                new ResetControl("A94_Lanes"),
                new ResetControl("A99_Lanes"),
                new Undo(),
                new Redo(),
                new ResetControl("Direct_NW_A94_Merge"),
                new ResetControl("Direct_NW_A99_Split"),
                new ResetControl("Loop_NW_A94_Split"),
                new ResetControl("Loop_NW_A99_Merge"),
                new Reload()
        );
        ReplayResult res = replay(temp.resolve("clover_run"), cf.lasmFile(), cf.overrides(), steps,
                List.of(noBlockingDiagnostics()));
        assertTrue(res.passed(), "CloverFlex replay failed at " + res.failedStepIndex() + ": " + res.reason());
    }
}
