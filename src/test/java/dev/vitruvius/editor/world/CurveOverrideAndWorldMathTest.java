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
}
