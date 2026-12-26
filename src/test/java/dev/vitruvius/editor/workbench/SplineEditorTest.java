package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.AssemblyGraph.*;
import dev.vitruvius.editor.workbench.SplineEditor.*;
import dev.vitruvius.editor.workbench.SplineOptions.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SplineEditorTest {
    static Vec3d v(double x, double y, double z) { return new Vec3d(x, y, z); }
    static SplineOptions options(Routing r, Diagonal d) {
        return new SplineOptions(r, d, 1, SplineOptions.DEFAULT_TARGETS, SplineOptions.ALL_ALLOWED, SplineOptions.DEFAULT_SHOWN, true, null);
    }
    static final SplineOptions ORTHO = options(Routing.ORTHOGONAL_3D, Diagonal.PRESERVE);
    static SplineEditor editor(SplineOptions o, Vec3d... p) { return new SplineEditor(SplineData.of(List.of(p)), o); }

    /** "E X 28 Enter" as key presses. */
    static void keys(SplineEditor e, String keys) {
        for (String k : keys.split(" ")) switch (k) {
            case "E" -> assertTrue(e.begin(Tool.EXTRUDE), e.note());
            case "G" -> assertTrue(e.begin(Tool.GRAB), e.note());
            case "X" -> e.constrain(0, false);
            case "Y" -> e.constrain(1, false);
            case "Z" -> e.constrain(2, false);
            case "Enter" -> e.confirm();
            case "Esc" -> e.cancel();
            default -> { for (char c : k.toCharArray()) assertTrue(e.type(c)); }
        }
    }

    @Test void buildsAWholeRouteFromTheKeyboard() {
        var e = editor(ORTHO, v(0, 0, 0));
        keys(e, "E X 28 Enter E Z 11 Enter E Y 10 Enter E Z -16 Enter E X -8 Enter E Y -5 Enter");
        assertEquals(List.of(v(0,0,0), v(28,0,0), v(28,0,11), v(28,10,11), v(28,10,-5), v(20,10,-5), v(20,5,-5)), e.base().points());
        assertEquals(List.of(0, 1, 2, 3, 4, 5, 6), e.base().ids());
        assertEquals(6, e.active());
    }

    @Test void extrudedPointStartsOnTheEndAndCancelLeavesNoTrace() {
        var e = editor(ORTHO, v(0, 0, 0), v(28, 10, 11));
        e.click(1, false);
        var before = e.base();
        assertTrue(e.begin(Tool.EXTRUDE));
        assertEquals(v(28, 10, 11), e.data().points().getLast());
        e.constrain(1, false); e.type('4');
        assertEquals(v(28, 14, 11), e.data().points().getLast());
        assertSame(before, e.base());
        e.cancel();
        assertEquals(before, e.data());
        assertEquals(Set.of(1), e.vertices());
        assertEquals(1, e.active());
    }

    @Test void confirmingAnUnmovedExtrusionAddsNothing() {
        var e = editor(ORTHO, v(0, 0, 0), v(5, 0, 0));
        e.click(1, false);
        e.begin(Tool.EXTRUDE);
        assertFalse(e.confirm());
        assertEquals(2, e.base().size());
    }

    @Test void firstPointPrependsLastAppendsInteriorIsRefused() {
        var e = editor(ORTHO, v(0, 0, 0), v(5, 0, 0), v(5, 0, 5));
        e.click(0, false);
        keys(e, "E Z -3 Enter");
        assertEquals(v(0, 0, -3), e.base().points().getFirst());
        assertEquals(3, e.base().ids().getFirst());
        e.click(1, false);
        assertFalse(e.begin(Tool.EXTRUDE));
        assertTrue(e.note().contains("one path"), e.note());
        assertEquals(4, e.data().size());
    }

    @Test void typedDistanceWithoutAnAxisContinuesTheRoute() {
        var e = editor(ORTHO, v(0, 0, 0), v(0, 0, -5));
        e.click(1, false);
        keys(e, "E 4 Enter");
        assertEquals(v(0, 0, -9), e.base().points().getLast());
    }

    @Test void numericInputEditsLikeText() {
        var e = editor(options(Routing.FREE, Diagonal.WARN), v(0, 0, 0), v(5, 0, 0));
        e.click(1, false);
        e.begin(Tool.GRAB);
        e.constrain(1, false);
        for (char c : "4.55".toCharArray()) e.type(c);
        e.backspace();
        assertEquals(4.5, e.data().point(1).y());
        e.type('-');
        assertEquals(-4.5, e.data().point(1).y());
        e.type('-');
        e.type('=');
        assertTrue(e.absolute());
        assertEquals(4.5, e.data().point(1).y());
        assertTrue(e.hud().contains("Axis: Y"));
        assertFalse(e.type('q'));
    }

    @Test void gridAnnouncesASnappedValue() {
        var e = editor(ORTHO, v(0, 0, 0), v(5, 0, 0));
        e.click(1, false);
        e.begin(Tool.EXTRUDE);
        e.constrain(1, false);
        for (char c : "4.6".toCharArray()) e.type(c);
        assertEquals(5, e.data().points().getLast().y());
        assertTrue(e.note().contains("off the grid"), e.note());
    }

    @Test void planeLockMovesOnTheOtherTwoAxes() {
        var e = editor(options(Routing.GRID, Diagonal.WARN), v(0, 0, 0), v(5, 0, 0));
        e.click(1, false);
        e.begin(Tool.GRAB);
        e.constrain(1, true);
        e.drag(v(2.2, 7, -3.4), false, false);
        assertEquals(v(7, 0, -3), e.data().point(1));
        e.constrain(1, true);
        assertEquals(v(7, 7, -3), e.data().point(1), "the same key again frees the axis");
    }

    @Test void gizmoAndKeyboardGiveTheSameResult() {
        var a = editor(ORTHO, v(0, 0, 0), v(28, 0, 0), v(28, 0, 11));
        var b = editor(ORTHO, v(0, 0, 0), v(28, 0, 0), v(28, 0, 11));
        a.click(1, false); b.click(1, false);
        keys(a, "G X 4 Enter");
        b.begin(Tool.GRAB); b.axes(1); b.drag(v(4.3, 0, 0), false, false); b.confirm();
        assertEquals(a.base(), b.base());
        assertEquals(List.of(v(0,0,0), v(32,0,0), v(32,0,11)), a.base().points(), "the neighbour keeps the right angle");
    }

    @Test void diagonalModes() {
        Vec3d[] p = {v(0,0,0), v(10,0,0), v(10,0,10)};
        var strict = editor(options(Routing.ORTHOGONAL_3D, Diagonal.STRICT), p);
        strict.click(0, false); strict.begin(Tool.GRAB); strict.drag(v(0, 5, 0), false, false);
        assertEquals(strict.base(), strict.data());
        assertTrue(strict.note().contains("diagonal"));
        var bend = editor(options(Routing.ORTHOGONAL_3D, Diagonal.BEND), p);
        bend.click(0, false); bend.begin(Tool.GRAB); bend.drag(v(0, 5, 0), false, false);
        assertEquals(4, bend.data().size());
        for (int s = 0; s < bend.data().spans(); s++) assertFalse(SplineRouting.diagonal(bend.data().points().get(s), bend.data().points().get(s + 1)));
        var warn = editor(options(Routing.ORTHOGONAL_3D, Diagonal.WARN), p);
        warn.click(0, false); warn.begin(Tool.GRAB); warn.drag(v(0, 5, 0), false, false);
        assertEquals(List.of(v(0,5,0), v(10,0,0), v(10,0,10)), warn.data().points());
        var keep = editor(ORTHO, p);
        keep.click(0, false); keep.begin(Tool.GRAB); keep.drag(v(0, 5, 0), false, false);
        assertEquals(List.of(v(0,5,0), v(10,5,0), v(10,5,10)), keep.data().points());
    }

    @Test void levelRoutesKeepTheirHeight() {
        var e = editor(options(Routing.HORIZONTAL, Diagonal.WARN), v(0, 3, 0), v(5, 3, 0));
        e.click(1, false);
        e.begin(Tool.GRAB);
        e.drag(v(2, 9, 1), false, false);
        assertEquals(v(7, 3, 1), e.data().point(1));
        e.constrain(1, false);
        assertEquals(v(5, 3, 0), e.data().point(1));
        assertTrue(e.note().contains("Y is locked"));
    }

    @Test void segmentMoveCarriesItsNeighbours() {
        var e = editor(ORTHO, v(0,0,0), v(10,0,0), v(10,0,10), v(20,0,10));
        e.clickSpan(1, false);
        assertEquals(Set.of(1, 2), e.vertices());
        keys(e, "G X 3 Enter");
        assertEquals(List.of(v(0,0,0), v(13,0,0), v(13,0,10), v(20,0,10)), e.base().points());
        assertTrue(e.length(0, 20));
        assertEquals(List.of(v(0,0,0), v(20,0,0), v(20,0,10), v(27,0,10)), e.base().points());
    }

    @Test void newPointsInheritCoordinates() {
        var e = editor(ORTHO, v(0,0,0), v(28,0,0), v(28,0,11), v(28,10,11));
        assertTrue(e.insertAfter(3, Insert.INHERIT, null));
        assertEquals(v(28, 10, 11), e.base().points().getLast());
        assertEquals(4, e.active());
        var mid = editor(ORTHO, v(0,0,0), v(10,0,0));
        mid.insertAfter(0, Insert.MIDPOINT, null);
        assertEquals(v(5, 0, 0), mid.base().points().get(1));
        mid.insertAfter(2 - 1, Insert.CONTINUE, null);
        assertEquals(v(15, 0, 0), mid.base().points().getLast());
    }

    @Test void selectionModes() {
        var e = editor(ORTHO, v(0,0,0), v(10,0,0), v(10,0,10));
        e.click(0, false); e.click(2, true);
        assertEquals(Set.of(0, 2), e.vertices());
        assertEquals(2, e.active());
        e.click(2, true);
        assertEquals(0, e.active());
        e.selectAll(); assertEquals(3, e.vertices().size());
        e.selectNone(); assertTrue(e.vertices().isEmpty()); assertNull(e.active());
        e.mode(Mode.SPLINE); assertEquals(3, e.vertices().size());
    }

    @Test void deleteKeepsTwoPointsAndIdsAreNotReused() {
        var e = editor(ORTHO, v(0,0,0), v(10,0,0), v(20,0,0));
        assertTrue(e.dissolve());
        assertEquals(List.of(0, 2), e.base().ids());
        e.click(2, false);
        assertFalse(e.delete());
        keys(e, "E X 5 Enter");
        assertEquals(List.of(0, 2, 3), e.base().ids());
    }

    @Test void rotateScaleReverseAlign() {
        var e = editor(options(Routing.GRID, Diagonal.WARN), v(0,0,0), v(10,0,0));
        e.click(0, false); e.click(1, true); e.click(0, true); e.click(0, true);
        e.pivot = Pivot.ACTIVE;
        assertEquals(0, e.active());
        e.begin(Tool.ROTATE); e.turn(88, false, false); e.confirm();
        assertEquals(v(0, 0, -10), e.base().point(1));
        e.begin(Tool.SCALE); e.type('2'); e.confirm();
        assertEquals(v(0, 0, -20), e.base().point(1));
        assertTrue(e.reverse());
        assertEquals(List.of(1, 0), e.base().ids());
        assertTrue(e.align(2));
        assertEquals(0, e.base().point(1).z());
    }

    @Test void drawingFollowsTheRouting() {
        var e = editor(ORTHO);
        assertTrue(e.begin(Tool.DRAW));
        assertTrue(e.place(e.drawn(v(.3, 0, .2), false)));
        assertTrue(e.place(e.drawn(v(9.2, 0, 2.1), false)));
        assertFalse(e.place(e.drawn(v(9.2, 0, 0), false)));
        assertTrue(e.place(e.drawn(v(10, 0, 7), false)));
        e.unplace();
        assertTrue(e.confirm());
        assertEquals(List.of(v(0,0,0), v(9,0,0)), e.base().points());
    }

    @Test void refusesWhatTheAssetForbids() {
        var o = new SplineOptions(Routing.GRID, Diagonal.WARN, 1, SplineOptions.DEFAULT_TARGETS, Allow.MOVE.bit(), SplineOptions.DEFAULT_SHOWN, true, null);
        var e = editor(o, v(0,0,0), v(5,0,0), v(9,0,0));
        e.click(2, false);
        assertFalse(e.begin(Tool.EXTRUDE));
        assertFalse(e.delete());
        assertFalse(e.insertMidpoint(0));
        assertTrue(e.begin(Tool.GRAB));
    }

    @Test void idsTangentsAndSettingsSurviveSaving() {
        var g = new AssemblyGraph();
        Node c = g.add(Op.CURVE, "Curve");
        g.output = g.add(Op.OUTPUT, "Out").id;
        var data = SplineData.of(c).inserted(1, v(4, 0, 0));
        data = SplineEditor.tangent(data.withTangent(1, new SplineData.Tangent(SplineData.TangentType.ALIGNED, v(-2,0,0), v(2,0,0))), 1, true, v(0, 0, 3));
        assertEquals(v(0, 0, -2), data.tangents().get(1).in());
        data.applyTo(c);
        SplineSpec.type(c, SplineType.BEZIER);
        var back = AssemblyGraph.JSON.fromJson(AssemblyGraph.JSON.toJson(g), AssemblyGraph.class);
        back.validate();
        Node d = back.find(c.id);
        assertEquals(data, SplineData.of(d));
        assertEquals(List.of(0, 4, 1, 2, 3), SplineData.of(d).ids());
        assertEquals(SplineType.BEZIER, SplineSpec.type(d));
        var curve = (Curve) new GraphEvaluator(back, p -> null).evaluate(c.id);
        assertEquals(new Origin(List.of(), c.id), curve.control().source());
        assertEquals(41, curve.points().size());
        // an old file has no settings: it keeps its free shape and gets IDs
        var old = AssemblyGraph.JSON.toJsonTree(g).getAsJsonObject();
        old.getAsJsonArray("nodes").get(0).getAsJsonObject().remove("spline");
        var legacy = AssemblyGraph.JSON.fromJson(old, AssemblyGraph.class);
        legacy.validate();
        assertEquals(Routing.FREE, legacy.find(c.id).spline.routing);
        assertEquals(List.of(0, 1, 2, 3, 4), SplineData.of(legacy.find(c.id)).ids());
    }

    @Test void routeKeepsOrderAndRepeats() {
        var r = Route.of(new Curve(List.of(v(0,0,0), v(3,0,0), v(0,0,0)), false));
        assertEquals(7, r.visits.size());
        assertEquals(4, r.cells().size());
        assertEquals(List.of(1, 5), r.visits(new Vec3i(1, 0, 0)));
        assertEquals(3, r.segments.get(1).distance());
    }
}
