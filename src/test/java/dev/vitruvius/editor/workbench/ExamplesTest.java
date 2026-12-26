package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.AssemblyGraph.*;
import dev.vitruvius.editor.workbench.GraphEvaluator.Geometry;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExamplesTest {
    static Vec3d v(double x, double y, double z) { return new Vec3d(x, y, z); }
    static Geometry eval(AssemblyGraph g) { return HandlesTest.eval(g); }
    static AssemblyGraph pipe(Vec3d... points) {
        var g = Examples.find("ice_pipe").graph();
        if (points.length > 0) SplineData.of(List.of(points)).applyTo(GraphOps.require(g, "Route"));
        return g;
    }
    static List<String> titles(Geometry g) { return g.notes.diagnostics.stream().map(Diagnostic::title).toList(); }
    static Node input(AssemblyGraph g, String name) { return GraphOps.require(GraphOps.require(g, "Ice pipe").assembly, name); }

    @Test void everyExampleBuildsAndItsHandlesWork() {
        for (var e : Examples.ALL) {
            var g = e.graph();
            var out = eval(g);
            assertFalse(out.blocks.isEmpty(), e.id());
            assertNull(Diagnostic.blockReason(out), e.id());
            assertTrue(out.notes.handles.size() >= 4, e.id());
            for (Handle h : out.notes.handles) assertNull(new HandleDrag(g, h).problem(), e.id() + " " + h.id);
            var again = HandlesTest.graph(GraphScript.dump(g));
            assertEquals(out.blocks, eval(again).blocks, e.id() + " as a script");
        }
    }

    @Test void theOverlappingShaftBlocksPlacementAndStaysEditable() {
        var g = pipe(RouteValidatorTest.BROKEN);
        var out = eval(g);
        assertEquals("Point 4 overlaps Point 2", titles(out).getFirst());
        assertNotNull(Diagnostic.blockReason(out));
        assertFalse(out.blocks.isEmpty(), "the rest of the pipe stays visible");
        var h = out.notes.handles.stream().filter(x -> x.kind == Handle.Kind.CURVE).findFirst().orElseThrow();
        Node route = h.curve.find(g);
        var fix = out.notes.diagnostics.getFirst().fixes().getFirst();
        QuickFix.apply(SplineData.of(route), fix).applyTo(route);
        assertEquals(List.of(RouteValidatorTest.FIXED), route.curvePoints);
        assertNull(Diagnostic.blockReason(eval(g)));
    }

    /** Water must reach every block of the channel: from a source at most 7 blocks back, past a sign, or in a column. */
    private static void waterReaches(AssemblyGraph g, boolean reverse) {
        var route = (Curve) new GraphEvaluator(g, p -> null).evaluate(GraphOps.require(g, "Route").id);
        var out = eval(g);
        assertNull(Diagnostic.blockReason(out), titles(out).toString());
        List<Vec3i> cells = new ArrayList<>(route.rasterize(100000));
        if (reverse) Collections.reverse(cells);
        int dry = 0;
        for (Vec3i c : cells) {
            var cell = out.blocks.get(c);
            assertNotNull(cell, "nothing at " + c);
            boolean sign = cell.state().contains("sign");
            assertTrue(sign || cell.state().contains("water") || cell.state().contains("bubble"), cell.state());
            dry = sign ? dry + 1 : 0;
            assertTrue(dry <= 1, "two dry blocks at " + c);
            if (sign) {
                String facing = cell.state().replaceAll(".*facing=(\\w+).*", "$1");
                Vec3d away = HandleDrag.direction(facing);
                var behind = out.blocks.get(c.sub(away.toVec3i()));
                assertTrue(behind != null && behind.state().contains("concrete"), "sign without a wall at " + c);
            }
        }
    }
    @Test void waterMechanics() {
        for (boolean reverse : new boolean[]{false, true}) for (Vec3d[] p : new Vec3d[][]{
                RouteValidatorTest.FIXED, {v(0,0,0), v(40,0,0)}, {v(0,0,0), v(9,0,0), v(9,5,0), v(18,5,0), v(18,1,0), v(18,1,9)},
                {v(0,0,0), v(8,0,0), v(8,0,8), v(16,0,8), v(16,0,17)}, {v(0,0,0), v(12,0,0), v(12,-8,0), v(30,-8,0)}}) {
            var g = pipe(p);
            input(g, "Reverse flow").value = reverse ? 1 : 0;
            waterReaches(g, reverse);
        }
    }
    @Test void lengthInsideAnElevatorSaysHowMuchIsMissing() {
        var g = pipe();
        input(g, "Length").value = 28 + 11 + 6;
        var d = eval(g).notes.diagnostics.getFirst();
        assertEquals("Length ends inside an elevator", d.title());
        assertTrue(d.suggestion().startsWith("Extend Length by 5 blocks"), d.suggestion());
        assertNotNull(Diagnostic.blockReason(eval(g)));
        input(g, "Length").value += 5;
        assertNull(Diagnostic.blockReason(eval(g)));
    }
    @Test void elevatorNeedsRoomForItsSign() {
        var g = pipe(v(0,0,0), v(10,0,0), v(10,0,1), v(10,6,1), v(16,6,1));
        var d = eval(g).notes.diagnostics.stream().filter(x -> x.title().contains("sign")).findFirst().orElseThrow();
        assertEquals("Extend the segment by 1 block.", d.suggestion());
        QuickFix.apply(SplineData.of(GraphOps.require(g, "Route")), d.fixes().getFirst()).applyTo(GraphOps.require(g, "Route"));
        waterReaches(g, false);
    }
    @Test void lengthHandleRunsAlongTheRouteAndHeightKeepsLevels() {
        var g = pipe();
        var h = HandlesTest.handle(g, "length");
        assertEquals(v(28, 10, -5), h.worldPosition());
        var drag = new HandleDrag(g, h);
        drag.drag(-10, false, false);
        assertEquals(55, input(g, "Length").value, "from the end of the route, not from the larger number");
        drag.cancel();
        assertEquals(1024, input(g, "Length").value);
        var lift = eval(g).notes.handles.stream().filter(x -> x.id.startsWith("lift")).findFirst().orElseThrow();
        new HandleDrag(g, lift).drag(4, false, false);
        assertEquals(List.of(v(0,0,0), v(28,0,0), v(28,0,11), v(28,14,11), v(28,14,-5)), GraphOps.require(g, "Route").curvePoints);
        waterReaches(g, false);
        new HandleDrag(g, HandlesTest.handle(g, "direction")).toggle();
        assertEquals(1, input(g, "Reverse flow").value);
        waterReaches(g, true);
    }
    @Test void missingRouteIsReported() {
        var g = pipe();
        GraphOps.require(g, "Ice pipe").inputs.clear();
        assertEquals(List.of("The pipe has no route"), titles(eval(g)));
    }

    @Test void aRetracedRouteIsKeptOutOfTheWorldAndACorrectedOneIsNot() throws Exception {
        var bad = pipe(v(0,0,0), v(28,0,0), v(28,0,11), v(28,10,11), v(28,0,11), v(28,0,-5));
        var out = eval(bad);
        assertFalse(out.blocks.isEmpty(), "the preview stays");
        var blocked = assertThrows(SceneOutput.Blocked.class, () -> SceneOutput.requirePlaceable(out));
        assertFalse(blocked.getMessage().isBlank());
        assertThrows(SceneOutput.Blocked.class, () -> WorkbenchFiles.bake(out, java.nio.file.Path.of("never-written.litematic")));
        SceneOutput.requirePlaceable(eval(pipe(v(0,0,0), v(28,0,0), v(28,0,11), v(28,10,11), v(28,10,-5))));
    }

    @Test void theGuidesPythonExampleRuns() throws Exception {
        String doc = java.nio.file.Files.readString(java.nio.file.Path.of("docs/user-guide/viewport-handles.md")).replace("\r", "");
        String code = doc.substring(doc.indexOf("```python\n") + 10);
        code = code.substring(0, code.indexOf("```"));
        var g = HandlesTest.graph("route = curve curvePoints=[[0,0,0],[28,0,0],[28,0,11]] spline.routing=orthogonal_3d\np = python curve1=route\ncode p <<<\n" + code + ">>>\noutput p");
        var out = eval(g);
        assertEquals(17, out.blocks.size());
        assertEquals(List.of("route", "length"), out.notes.handles.stream().map(h -> h.id).toList());
        assertEquals(1, out.notes.guides.size());
        assertNull(Diagnostic.blockReason(out));
        for (Handle h : out.notes.handles) assertNull(new HandleDrag(g, h).problem(), h.id);
    }
}
