package dev.vitruvius.editor.workbench;

import com.google.gson.JsonPrimitive;
import dev.vitruvius.editor.core.Vec3i;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class InspectionOverlayAndPosesTest {
    @Test
    void computesChangedBrokenClearanceAndSimulatedLightWithExplicitLabel() {
        GraphEvaluator.Geometry before = new GraphEvaluator.Geometry();
        for (int x = 0; x < 10; x++) {
            before.put(new Vec3i(x, 0, 0), new GraphEvaluator.Cell("minecraft:smooth_stone", null));
        }
        before.put(new Vec3i(0, 1, 0), new GraphEvaluator.Cell("minecraft:iron_bars[east=true]", null));
        before.put(new Vec3i(3, 1, 0), new GraphEvaluator.Cell("minecraft:iron_bars[west=true]", null)); // gap -> broken

        GraphEvaluator.Geometry after = new GraphEvaluator.Geometry();
        for (var e : before.blocks.entrySet()) after.put(e.getKey(), e.getValue());
        after.put(new Vec3i(5, 0, 0), new GraphEvaluator.Cell("minecraft:basalt[axis=y]", null)); // changed
        after.put(new Vec3i(8, 2, 0), new GraphEvaluator.Cell("minecraft:stone", null)); // clearance < 3
        after.put(new Vec3i(0, 1, 1), new GraphEvaluator.Cell("minecraft:torch", null)); // light source

        InspectionOverlayData data = InspectionOverlayData.compute(after, before, 3, 7);
        assertTrue(data.changedModified().contains(new Vec3i(5, 0, 0)));
        assertFalse(data.brokenBoundaries().isEmpty(), "Expected broken barrier boundary");
        assertTrue(data.clearanceViolations().contains(new Vec3i(8, 0, 0)));
        assertFalse(data.darkCells().isEmpty(), "Cells far from torch should be flagged dark");
        assertTrue(InspectionOverlayData.LIGHT_ESTIMATE_LABEL.toLowerCase().contains("simulated"));

        // Saved poses round-trip + before/after summary
        var pose = new InspectionOverlayData.SavedPose("NW_Test", Map.of("Fork_Offset", new JsonPrimitive(3)));
        var roundTrip = InspectionOverlayData.SavedPose.fromJson(pose.toJson());
        assertEquals(pose.name(), roundTrip.name());
        assertEquals(3, roundTrip.overrides().get("Fork_Offset").getAsInt());

        String summary = data.comparisonSummary();
        assertTrue(summary.contains("~1"), summary);
    }
}
