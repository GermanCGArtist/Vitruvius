package dev.vitruvius.editor.world;

import com.google.gson.JsonObject;
import dev.vitruvius.editor.workbench.AssemblyGraph;
import dev.vitruvius.editor.workbench.Curve;
import dev.vitruvius.editor.workbench.Curve.BranchData;
import dev.vitruvius.editor.workbench.Curve.HandleData;
import dev.vitruvius.editor.workbench.Curve.HandleType;
import dev.vitruvius.editor.workbench.Curve.OverrideData;
import dev.vitruvius.editor.workbench.GraphEvaluator;
import dev.vitruvius.editor.workbench.PythonNode;
import dev.vitruvius.editor.workbench.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CurveBranchingAndFilletTest {
    @Test void fillet90DegAndNon90DegAnd3DSlopedCorners() {
        // 90° flat corner
        List<Vec3d> c90 = List.of(new Vec3d(0, 0, 0), new Vec3d(20, 0, 0), new Vec3d(20, 0, 20));
        Curve f90 = Curve.applyFillets(c90, false, List.of(0.0, 5.0, 0.0));
        assertTrue(f90.points().size() > 3);
        assertEquals(new Vec3d(0, 0, 0), f90.points().getFirst());
        assertEquals(new Vec3d(20, 0, 20), f90.points().getLast());
        // Corner apex (20,0,0) should be cut off smoothly
        for (Vec3d p : f90.points()) {
            assertTrue(p.distance(new Vec3d(20, 0, 0)) > 1.0);
        }

        // 45° acute turn
        List<Vec3d> c45 = List.of(new Vec3d(0, 0, 0), new Vec3d(20, 0, 0), new Vec3d(5, 0, 15));
        Curve f45 = Curve.applyFillets(c45, false, List.of(0.0, 4.0, 0.0));
        assertTrue(f45.points().size() > 3);

        // 120° obtuse turn
        List<Vec3d> c120 = List.of(new Vec3d(0, 0, 0), new Vec3d(20, 0, 0), new Vec3d(30, 0, 17.32));
        Curve f120 = Curve.applyFillets(c120, false, List.of(0.0, 6.0, 0.0));
        assertTrue(f120.points().size() > 3);

        // 3D sloped corner
        List<Vec3d> c3d = List.of(new Vec3d(0, 0, 0), new Vec3d(20, 4, 0), new Vec3d(20, 10, 20));
        Curve f3d = Curve.applyFillets(c3d, false, List.of(0.0, 5.0, 0.0));
        assertTrue(f3d.points().size() > 3);
        // Elevations along the arc stay bounded strictly between endpoints
        for (Vec3d p : f3d.points()) {
            assertTrue(p.y() >= -1e-6 && p.y() <= 10.0 + 1e-6);
        }

        // Huge radius is clamped to 49% of shorter adjacent segment so it never overshoots
        List<Vec3d> shortSeg = List.of(new Vec3d(0, 0, 0), new Vec3d(10, 0, 0), new Vec3d(10, 0, 20));
        Curve clamped = Curve.applyFillets(shortSeg, false, List.of(0.0, 999.0, 0.0));
        assertTrue(clamped.points().get(1).x() >= 5.0, "Tangent point must not pass 49% of segment length 10");

        // Zero radius keeps sharp corner untouched
        Curve sharp = Curve.applyFillets(c90, false, List.of(0.0, 0.0, 0.0));
        assertEquals(c90, sharp.points());
    }

    @Test void bezierHandlesRoundTripJsonAndTessellate() {
        List<Vec3d> pts = List.of(new Vec3d(0, 0, 0), new Vec3d(10, 2, 0), new Vec3d(20, 0, 10));
        List<HandleData> handles = List.of(
                HandleData.VECTOR,
                new HandleData(HandleType.AUTO, Vec3d.ZERO, Vec3d.ZERO),
                new HandleData(HandleType.FREE, new Vec3d(-3, 0, -2), new Vec3d(4, 1, 0))
        );
        OverrideData data = new OverrideData(pts, false, false, null, null, List.of(0.0, 0.0, 0.0), handles, List.of());
        JsonObject json = Curve.toOverrideJson(data);
        assertTrue(json.has("handles"));
        assertFalse(json.has("fillets"), "All-zero fillets should be omitted for compactness");
        assertFalse(json.has("branches"), "Single-branch curve should omit branches key");

        OverrideData parsed = Curve.parseOverride(json);
        assertEquals(3, parsed.handles().size());
        assertEquals(HandleType.VECTOR, parsed.handles().get(0).type());
        assertEquals(HandleType.AUTO, parsed.handles().get(1).type());
        assertEquals(HandleType.FREE, parsed.handles().get(2).type());
        assertEquals(-3.0, parsed.handles().get(2).in().x(), 1e-9);
        assertEquals(4.0, parsed.handles().get(2).out().x(), 1e-9);

        Curve tess = Curve.fromOverrideJson(json);
        assertTrue(tess.points().size() > pts.size(), "Non-VECTOR handles must tessellate smoothly via cubic Bezier");
    }

    @Test void legacyJsonRemainsCompactAndCompatible() {
        List<Vec3d> pts = List.of(new Vec3d(0, 0, 0), new Vec3d(10, 0, 0));
        JsonObject json = Curve.toOverrideJson(new OverrideData(pts, false, false));
        assertFalse(json.has("fillets"));
        assertFalse(json.has("handles"));
        assertFalse(json.has("branches"));
        OverrideData parsed = Curve.parseOverride(json);
        assertEquals(pts, parsed.points());
        assertEquals(1, parsed.allBranches().size());
    }

    @Test void multiBranchCurveRoundTripsAndExposesPythonBranchesAndJunctions() {
        List<Vec3d> main = List.of(new Vec3d(0, 0, 0), new Vec3d(20, 0, 0), new Vec3d(40, 0, 0));
        List<Vec3d> spur = List.of(new Vec3d(20, 0, 0), new Vec3d(20, 2, 20));
        OverrideData data = new OverrideData(
                main, false, false, null, null, List.of(), List.of(),
                List.of(new BranchData(main, false, false), new BranchData(spur, false, false))
        );
        JsonObject json = Curve.toOverrideJson(data);
        assertTrue(json.has("branches"));
        assertEquals(2, json.getAsJsonArray("branches").size());

        Curve curve = Curve.fromOverrideJson(json);
        assertEquals(2, curve.allBranches().size());
        var junctions = curve.junctions(1e-4);
        assertEquals(1, junctions.size());
        assertEquals(new Vec3d(20, 0, 0), junctions.getFirst().position());
        assertEquals(List.of(0, 1), junctions.getFirst().branchIndices());

        // Evaluate inside Python SOP via GraphEvaluator and verify curve1.branches and curve1.junctions
        String code = """
                bs = curve1.branches
                js = curve1.junctions
                assert len(bs) == 2
                assert len(bs[0]) == 3
                assert len(bs[1]) == 2
                assert len(js) == 1
                assert js[0][0] == 20 and js[0][1] == 0 and js[0][2] == 0
                assert list(js[0][3]) == [0, 1]
                geo.set(0, 0, 0, "minecraft:stone")
                """;
        AssemblyGraph g = new AssemblyGraph();
        var ci = g.add(AssemblyGraph.Op.CURVE_INPUT, "Road_Curve");
        var py = g.add(AssemblyGraph.Op.PYTHON, "Test");
        py.code = code;
        py.wire("curve1", ci);
        g.output = g.add(AssemblyGraph.Op.OUTPUT, "Assembly Output").wire("geometry", py).id;

        var eval = new GraphEvaluator(g, path -> new GraphEvaluator.Geometry(), Map.of(ci.id, json));
        var geo = eval.geometry(g.output);
        assertTrue(geo.blocks.containsKey(new dev.vitruvius.editor.core.Vec3i(0, 0, 0)));

        // Non-branching curve exposes curve1.branches == [curve1.points] and curve1.junctions == []
        String singleCode = """
                assert len(curve1.branches) == 1
                assert len(curve1.branches[0]) == len(curve1.points)
                assert len(curve1.junctions) == 0
                geo.set(1, 0, 0, "minecraft:dirt")
                """;
        AssemblyGraph g2 = new AssemblyGraph();
        var ci2 = g2.add(AssemblyGraph.Op.CURVE_INPUT, "Road_Curve");
        var py2 = g2.add(AssemblyGraph.Op.PYTHON, "TestSingle");
        py2.code = singleCode;
        py2.wire("curve1", ci2);
        g2.output = g2.add(AssemblyGraph.Op.OUTPUT, "Assembly Output").wire("geometry", py2).id;

        var eval2 = new GraphEvaluator(g2, path -> new GraphEvaluator.Geometry(),
                Map.of(ci2.id, Curve.toOverrideJson(main, false, false)));
        var geo2 = eval2.geometry(g2.output);
        assertTrue(geo2.blocks.containsKey(new dev.vitruvius.editor.core.Vec3i(1, 0, 0)));
    }
}
