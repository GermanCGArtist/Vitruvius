package dev.vitruvius.editor.world;

import com.google.gson.JsonParser;
import dev.vitruvius.editor.core.Mirror;
import dev.vitruvius.editor.core.Rot;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.AssemblyGraph;
import dev.vitruvius.editor.workbench.AssemblyGraph.Node;
import dev.vitruvius.editor.workbench.AssemblyGraph.Op;
import dev.vitruvius.editor.workbench.Curve;
import dev.vitruvius.editor.workbench.GraphEvaluator;
import dev.vitruvius.editor.workbench.ProceduralAssets;
import dev.vitruvius.editor.workbench.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CurveOverrideAndWorldMathTest {
    @Test void curveOverrideRoundTripsAndEvaluatesInGraph() {
        List<Vec3d> pts = List.of(new Vec3d(0, 0, 0), new Vec3d(4, 2, 0), new Vec3d(8, 2, 4));
        var json = Curve.toOverrideJson(pts, true, false);
        var parsed = Curve.parseOverride(json);
        assertEquals(pts, parsed.points());
        assertTrue(parsed.closed());
        assertFalse(parsed.smooth());

        // Bare array format is also accepted
        var bare = Curve.parseOverride(JsonParser.parseString("[[0,0,0],[5,1,0]]"));
        assertEquals(2, bare.points().size());
        assertFalse(bare.closed());

        // Smooth tessellation generates more points
        Curve smoothed = Curve.fromOverrideJson(Curve.toOverrideJson(pts, false, true));
        assertTrue(smoothed.points().size() > pts.size());

        // Exposed CURVE_INPUT is supported by ProceduralAssets and GraphEvaluator overrides
        AssemblyGraph g = new AssemblyGraph();
        Node curveIn = g.add(Op.CURVE_INPUT, "Path");
        assertTrue(ProceduralAssets.supported(curveIn));
        Node blocks = g.add(Op.CURVE_BLOCKS, "Rail").wire("curve", curveIn);
        blocks.block = "minecraft:stone";
        g.output = g.add(Op.OUTPUT, "Assembly Output").wire("geometry", blocks).id;

        GraphEvaluator eval = new GraphEvaluator(g, path -> new GraphEvaluator.Geometry(),
                Map.of(curveIn.id, Curve.toOverrideJson(List.of(new Vec3d(0, 0, 0), new Vec3d(5, 0, 0)), false, false)));
        var geo = eval.geometry(g.output);
        assertEquals(6, geo.blocks.size());
        assertTrue(geo.blocks.containsKey(new Vec3i(0, 0, 0)));
        assertTrue(geo.blocks.containsKey(new Vec3i(5, 0, 0)));
    }

    @Test void localWorldTransformRoundTripsAcrossRotationsAndMirrors() {
        Vec3d local = new Vec3d(3, 5, -7);
        for (Rot rot : Rot.values()) {
            for (Mirror mirror : Mirror.values()) {
                Transform t = new Transform(new Vec3i(10, 64, -20), rot, mirror);
                Vec3d world = WorldCurveEditor.localToWorld(t, local);
                Vec3d back = WorldCurveEditor.worldToLocal(t, world);
                assertEquals(local.x(), back.x(), 1e-9, () -> rot + " " + mirror);
                assertEquals(local.y(), back.y(), 1e-9, () -> rot + " " + mirror);
                assertEquals(local.z(), back.z(), 1e-9, () -> rot + " " + mirror);
            }
        }
    }

    @Test void axisLockPlaneIntersectAndLengthWork() {
        Vec3d anchor = new Vec3d(2, 10, 4);
        Vec3d target = new Vec3d(9, 15, -3);
        assertEquals(new Vec3d(9, 10, 4), WorldCurveEditor.applyAxisLock(anchor, target, 0));
        assertEquals(new Vec3d(2, 15, 4), WorldCurveEditor.applyAxisLock(anchor, target, 1));
        assertEquals(new Vec3d(2, 10, -3), WorldCurveEditor.applyAxisLock(anchor, target, 2));

        Vec3d hit = WorldCurveEditor.intersectPlaneY(new double[]{0, 20, 0}, new double[]{0, -1, 0}, 10);
        assertEquals(new Vec3d(0, 10, 0), hit);
        assertNull(WorldCurveEditor.intersectPlaneY(new double[]{0, 20, 0}, new double[]{1, 0, 0}, 10));

        assertEquals(10.0, WorldCurveEditor.curveLength(List.of(new Vec3d(0, 0, 0), new Vec3d(6, 0, 0), new Vec3d(6, 0, 4)), false), 1e-9);
    }

    @Test void handleEditorExtractsOnlyRootControlIds() {
        assertEquals("abc-123", WorldHandleEditor.extractRootControlId("abc-123/value"));
        assertNull(WorldHandleEditor.extractRootControlId("../abc/value"));
        assertNull(WorldHandleEditor.extractRootControlId("sub/node/value"));
        assertNull(WorldHandleEditor.extractRootControlId("abc-123/offset"));
    }

    @Test void modalAxisAndPlaneMathAndTypedDistanceWork() {
        Vec3d anchor = new Vec3d(10, 64, 20);
        // Closest point on +X line through (10.5, 64.5, 20.5) from ray at x=22.5 pointing -Z
        assertEquals(new Vec3d(22, 64, 20),
                WorldCurveEditor.closestAxisPoint(new double[]{22.5, 64.5, 40.5}, new double[]{0, 0, -1}, anchor, 0));
        // Mid-air +Y line through (10.5, 64.5, 20.5) from ray at y=76.5 pointing -X
        assertEquals(new Vec3d(10, 76, 20),
                WorldCurveEditor.closestAxisPoint(new double[]{30.5, 76.5, 20.5}, new double[]{-1, 0, 0}, anchor, 1));
        // Parallel ray returns anchor safely
        assertEquals(anchor,
                WorldCurveEditor.closestAxisPoint(new double[]{30, 64, 20}, new double[]{1, 0, 0}, anchor, 0));

        // XZ plane (normalAxis=1) keeps anchor.y
        assertEquals(new Vec3d(15, 64, 28),
                WorldCurveEditor.intersectAxisPlane(new double[]{15.5, 80.5, 28.5}, new double[]{0, -1, 0}, anchor, 1));
        // Parallel to plane returns null
        assertNull(WorldCurveEditor.intersectAxisPlane(new double[]{15, 80, 28}, new double[]{1, 0, 0}, anchor, 1));

        assertNull(WorldCurveEditor.parseTypedOffset(""));
        assertNull(WorldCurveEditor.parseTypedOffset("-"));
        assertNull(WorldCurveEditor.parseTypedOffset("."));
        assertEquals(-16.5, WorldCurveEditor.parseTypedOffset("-16.5"), 1e-9);
        assertEquals(new Vec3d(36, 64, 20), WorldCurveEditor.applyTypedDistance(anchor, 0, new Vec3d(0, 0, 1), 26));
        assertEquals(new Vec3d(10, 76, 20), WorldCurveEditor.applyTypedDistance(anchor, 1, new Vec3d(1, 0, 0), 12));
        assertEquals(new Vec3d(10, 64, 4), WorldCurveEditor.applyTypedDistance(anchor, -1, new Vec3d(0, 0, -5), 16));
    }

    @Test void surfaceElevationDragThresholdDeltaAndHandleCenterWork() {
        // Inside (0), On top (+1), Clear floor (+2), Above soffit (+3)
        Vec3i ground = new Vec3i(10, 63, 20);
        Vec3i up = new Vec3i(0, 1, 0);
        Vec3i east = new Vec3i(1, 0, 0);
        assertEquals(new Vec3d(10, 63, 20), WorldCurveEditor.applySurfaceOffset(ground, up, 0));
        assertEquals(new Vec3d(10, 64, 20), WorldCurveEditor.applySurfaceOffset(ground, up, 1));
        assertEquals(new Vec3d(10, 65, 20), WorldCurveEditor.applySurfaceOffset(ground, up, 2));
        // Side face steps +1 out along normal and extra clearance strictly up (+Y)
        assertEquals(new Vec3d(11, 64, 20), WorldCurveEditor.applySurfaceOffset(ground, east, 2));
        assertEquals(new Vec3d(11, 65, 20), WorldCurveEditor.applySurfaceOffset(ground, east, 3));

        // Click-vs-drag threshold and delta-anchored drag
        assertFalse(WorldCurveEditor.dragThresholdExceeded(100, 100, 103, 102, 5.0));
        assertTrue(WorldCurveEditor.dragThresholdExceeded(100, 100, 104, 103, 5.0));
        assertEquals(new Vec3d(15, 65, 18),
                WorldCurveEditor.applyDeltaDrag(new Vec3d(10, 65, 20), new Vec3d(20, 64, 10), new Vec3d(25, 64, 8)));

        // Handle drag anchor uses block center (+0.5)
        assertEquals(new Vec3d(4.5, 12.5, -2.5), WorldHandleEditor.handleAnchorCenter(new Vec3d(4, 12, -3)));
    }

    @Test void segmentProjectionAndSlideMathPreserveSlopes() {
        Vec3d a = new Vec3d(0, 0, 0);
        Vec3d b = new Vec3d(10, 5, 0);
        // Ray straight down at x=4, z=0 should hit segment at t=0.4 -> (4, 2, 0)
        var hit = WorldCurveEditor.closestPointOnSegment(new double[]{4, 20, 0}, new double[]{0, -1, 0}, a, b);
        assertEquals(0.4, hit.t(), 1e-6);
        assertEquals(4.0, hit.point().x(), 1e-6);
        assertEquals(2.0, hit.point().y(), 1e-6);
        assertEquals(0.0, hit.point().z(), 1e-6);

        // Slide math clamps strictly within [0.01, 0.99] along prev/next segments
        Vec3d prev = new Vec3d(0, 0, 0);
        Vec3d curr = new Vec3d(10, 2, 0);
        Vec3d next = new Vec3d(20, 6, 0);
        Vec3d slidFwd = WorldCurveEditor.slidePointByFactor(prev, curr, next, 0.5);
        assertEquals(15.0, slidFwd.x(), 1e-6);
        assertEquals(4.0, slidFwd.y(), 1e-6);
        Vec3d slidBack = WorldCurveEditor.slidePointByFactor(prev, curr, next, -0.5);
        assertEquals(5.0, slidBack.x(), 1e-6);
        assertEquals(1.0, slidBack.y(), 1e-6);
        // Extreme factor is clamped at 0.99 (never overshoots next/prev)
        Vec3d clampedFwd = WorldCurveEditor.slidePointByFactor(prev, curr, next, 5.0);
        assertEquals(19.9, clampedFwd.x(), 1e-6);
        assertEquals(5.96, clampedFwd.y(), 1e-6);
        Vec3d clampedBack = WorldCurveEditor.slidePointByFactor(prev, curr, next, -5.0);
        assertEquals(0.1, clampedBack.x(), 1e-6);
        assertEquals(0.02, clampedBack.y(), 1e-6);
    }

    @Test void closedLoopClearanceSkipsWrapAroundCorner() {
        List<Vec3d> loop = List.of(new Vec3d(0, 5, 0), new Vec3d(20, 5, 0), new Vec3d(20, 5, 20), new Vec3d(0, 5, 20));
        var route = dev.vitruvius.editor.workbench.Route.of(new Curve(loop, true));
        var rules = new dev.vitruvius.editor.workbench.RouteValidator.Rules(
                java.util.EnumSet.of(
                        dev.vitruvius.editor.workbench.RouteValidator.Check.DUPLICATES,
                        dev.vitruvius.editor.workbench.RouteValidator.Check.RETRACE,
                        dev.vitruvius.editor.workbench.RouteValidator.Check.OVERLAP,
                        dev.vitruvius.editor.workbench.RouteValidator.Check.CROSSING,
                        dev.vitruvius.editor.workbench.RouteValidator.Check.CLEARANCE),
                0, 2, dev.vitruvius.editor.workbench.Diagnostic.Severity.ERROR);
        var findings = dev.vitruvius.editor.workbench.RouteValidator.check(route, rules, null);
        assertTrue(findings.isEmpty(), () -> "Expected no wrap-around clearance error, got: " + findings);

        // Genuine narrow pinched loop (1 block between opposite sides) is still flagged
        List<Vec3d> pinch = List.of(new Vec3d(0, 5, 0), new Vec3d(20, 5, 0), new Vec3d(20, 5, 1), new Vec3d(0, 5, 1));
        var pinchFindings = dev.vitruvius.editor.workbench.RouteValidator.check(
                dev.vitruvius.editor.workbench.Route.of(new Curve(pinch, true)), rules, null);
        assertFalse(pinchFindings.isEmpty());
    }

    @Test void gizmoDragDeltaAndNearParallelGuardsPreventJumps() {
        Vec3d anchor = new Vec3d(10, 64, 20);
        // Clicking an arrow tip 5 blocks from the anchor with zero mouse movement must not move the point
        assertEquals(anchor, WorldCurveEditor.applyAxisDragDelta(anchor, 1, 5.2, 5.2));
        assertEquals(new Vec3d(10, 67, 20), WorldCurveEditor.applyAxisDragDelta(anchor, 1, 5.2, 8.1));
        assertEquals(anchor, WorldCurveEditor.applyAxisDragDelta(anchor, 1, Double.NaN, 3.0));

        // Near-parallel ray (dot ~ 0.9999) is rejected instead of launching to +/-512
        double[] almostY = {0.01, 0.99995, 0.0};
        assertTrue(Double.isNaN(WorldCurveEditor.closestAxisParam(new double[]{10.5, 50.0, 20.5}, almostY, anchor, 1)));
        assertEquals(anchor, WorldCurveEditor.closestAxisPoint(new double[]{10.5, 50.0, 20.5}, almostY, anchor, 1));
        assertTrue(Double.isNaN(dev.vitruvius.editor.gizmo.AxisProjection.axisParam(
                new double[]{10.5, 50.0, 20.5}, almostY, new double[]{10.5, 64.5, 20.5}, 1)));

        // Near-horizontal rays grazing a Y plane are rejected cleanly
        double[] almostFlat = {0.999999, -0.0005, 0.0};
        assertNull(WorldCurveEditor.intersectPlaneY(new double[]{0, 20, 0}, almostFlat, 10));
        assertNull(WorldCurveEditor.intersectAxisPlane(new double[]{0, 20, 0}, almostFlat, anchor, 1));
        assertNull(dev.vitruvius.editor.gizmo.AxisProjection.planeHit(
                new double[]{0, 20, 0}, almostFlat, new double[]{10.5, 64.5, 20.5}, 1));
    }
}
