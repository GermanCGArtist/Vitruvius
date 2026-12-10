package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import org.junit.jupiter.api.Test;
import java.util.*;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static org.junit.jupiter.api.Assertions.*;

/** Switch, integer parameters, relative references and curves. */
class NewNodesTest {
    private static GraphEvaluator eval(AssemblyGraph g) {
        return new GraphEvaluator(g, path -> { throw new IllegalArgumentException("Missing source " + path); });
    }
    private static AssemblyGraph roundTrip(AssemblyGraph g) {
        return AssemblyGraph.JSON.fromJson(AssemblyGraph.JSON.toJson(g), AssemblyGraph.class);
    }

    @Test void switchPassesTheSelectedInputAndKeepsItsTypeThroughSaving() {
        var g = new AssemblyGraph();
        var a = g.add(Op.BLOCK, "A"); a.block = "minecraft:stone";
        var b = g.add(Op.BLOCK, "B"); b.block = "minecraft:dirt";
        var sw = g.add(Op.SWITCH, "Switch").wire("in0", a).wire("in1", b);
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", sw).id;
        assertEquals("minecraft:stone", eval(g).geometry(g.output).blocks.get(Vec3i.ZERO).state());
        sw.value = 1;
        assertEquals("minecraft:dirt", eval(roundTrip(g)).geometry(g.output).blocks.get(Vec3i.ZERO).state());
        sw.value = 9;                                                   // clamps to the last input
        assertEquals("minecraft:dirt", eval(g).geometry(g.output).blocks.get(Vec3i.ZERO).state());

        var numbers = new AssemblyGraph();
        var one = numbers.add(Op.NUMBER, "One"); one.value = 1;
        var two = numbers.add(Op.NUMBER, "Two"); two.value = 2;
        var pick = numbers.add(Op.SWITCH, "Pick");
        pick.switchType = Type.NUMBER;
        pick.switchInputs = 3;
        pick.wire("in0", one).wire("in1", two).wire("index", one);
        numbers.output = numbers.add(Op.OUTPUT, "Out").wire("geometry", numbers.add(Op.BLOCK, "B")).id;
        numbers.validate();
        assertEquals(Type.NUMBER, roundTrip(numbers).find(pick.id).type());
        assertEquals(2.0, eval(numbers).evaluate(pick.id));
        pick.value = 2;
        pick.inputs.remove("index");
        assertEquals(0.0, eval(numbers).evaluate(pick.id));            // an empty input gives the type's empty value
    }

    @Test void integerValuesAndInputsRound() {
        var g = new AssemblyGraph();
        var v = g.add(Op.NUMBER, "Count"); v.value = 2.6; v.integer = true;
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", g.add(Op.BLOCK, "B")).id;
        assertEquals(3.0, eval(roundTrip(g)).evaluate(v.id));
        var arr = g.add(Op.ARRAY, "Array");
        var driver = GraphEdits.drive(g, arr, "count");
        assertTrue(driver.integer, "a driver for a whole-number socket is an Integer");
        assertEquals(3.0, driver.value);
    }

    @Test void relativeReferencesFollowParametersAcrossLevelsAndSurviveGroupEdits() {
        var g = new AssemblyGraph();
        var block = g.add(Op.BLOCK, "Block");
        var rows = g.add(Op.ARRAY, "Rows").wire("geometry", block);
        rows.count = 4; rows.vector = new Vec3d(1, 0, 0);
        var cols = g.add(Op.ARRAY, "Cols").wire("geometry", rows);
        cols.vector = new Vec3d(0, 0, 1);
        cols.refs.put("count", NodeRefs.relative(List.of(), List.of(), rows.id, "count"));
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", cols).id;
        assertEquals(16, eval(g).geometry(g.output).blocks.size());
        rows.count = 3;
        assertEquals(9, eval(roundTrip(g)).geometry(g.output).blocks.size());

        // By name works too, as in ch("../Rows/count")
        cols.refs.put("count", "Rows/count");
        assertEquals(9, eval(g).geometry(g.output).blocks.size());
        cols.refs.put("count", NodeRefs.relative(List.of(), List.of(), rows.id, "count"));

        // Group the second array: its reference must now climb out of the group
        var group = GraphEdits.group(g, List.of(cols));
        assertTrue(cols.refs.get("count").startsWith("../"), cols.refs.get("count"));
        assertEquals(9, eval(g.copy()).geometry(g.output).blocks.size());
        rows.count = 2;
        assertEquals(4, eval(g.copy()).geometry(g.output).blocks.size());

        // A Value outside reading a parameter inside the group
        var probe = g.add(Op.NUMBER, "Probe");
        probe.refs.put(NodeRefs.VALUE, group.id + "/" + cols.id + "/step".replace("step", "count"));
        assertEquals(2.0, eval(g.copy()).evaluate(probe.id));

        GraphEdits.ungroup(g, group);
        assertEquals(4, eval(g.copy()).geometry(g.output).blocks.size());
        assertEquals(2.0, eval(g.copy()).evaluate(probe.id));
    }

    @Test void referenceLoopsAndTypeMismatchesAreErrors() {
        var g = new AssemblyGraph();
        var a = g.add(Op.NUMBER, "A");
        var b = g.add(Op.NUMBER, "B");
        a.refs.put(NodeRefs.VALUE, b.id + "/value");
        b.refs.put(NodeRefs.VALUE, a.id + "/value");
        var v = g.add(Op.VECTOR_INPUT, "V");
        var c = g.add(Op.NUMBER, "C");
        c.refs.put(NodeRefs.VALUE, v.id + "/value");
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", g.add(Op.BLOCK, "B")).id;
        assertThrows(IllegalArgumentException.class, () -> eval(g).evaluate(a.id));
        var e = assertThrows(IllegalArgumentException.class, () -> eval(g).evaluate(c.id));
        assertTrue(e.getMessage().contains("vector"), e.getMessage());
    }

    @Test void subnetDefaultCanReferenceTheParentLevel() {
        var g = new AssemblyGraph();
        var size = g.add(Op.NUMBER, "Size"); size.value = 5; size.integer = true;
        var group = g.add(Op.ASSEMBLY, "Group");
        var sub = group.assembly;
        var count = sub.add(Op.NUMBER_INPUT, "Count");
        count.refs.put(NodeRefs.VALUE, "../" + size.id + "/value");
        var arr = sub.add(Op.ARRAY, "Arr").wire("geometry", sub.add(Op.BLOCK, "B")).wire("count", count);
        arr.vector = new Vec3d(1, 0, 0);
        sub.find(sub.output).wire("geometry", arr);
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", group).id;
        assertEquals(5, eval(roundTrip(g)).geometry(g.output).blocks.size());
    }

    @Test void curvesResampleRasterizeAndInstanceAlongTheirLength() {
        var line = new Curve(List.of(Vec3d.ZERO, new Vec3d(10, 0, 0)), false);
        assertEquals(10, line.length(), 1e-9);
        assertEquals(6, line.resample(2, 0, 1000).size());
        assertEquals(new Vec3d(4, 0, 0), line.resample(2, 0, 1000).get(2).position());
        assertEquals(11, line.rasterize(1000).size());
        var circle = Curve.circle(Vec3d.ZERO, 8, 1, 360);
        assertTrue(circle.closed());
        assertEquals(2 * Math.PI * 8, circle.length(), 1.0);
        assertEquals(Curve.smooth(List.of(Vec3d.ZERO, new Vec3d(4, 0, 0), new Vec3d(4, 0, 4)), false).points().getLast(),
                new Vec3d(4, 0, 4));

        var g = new AssemblyGraph();
        var asset = g.add(Op.BLOCK, "Post");
        var path = g.add(Op.CURVE, "Path");
        path.curvePoints = new ArrayList<>(List.of(Vec3d.ZERO, new Vec3d(8, 0, 0), new Vec3d(8, 0, 8)));
        var inst = g.add(Op.CURVE_INSTANCE, "Posts").wire("asset", asset).wire("curve", path);
        inst.value = 4;
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", inst).id;
        var out = eval(roundTrip(g)).geometry(g.output);
        assertEquals(Set.of(new Vec3i(0, 0, 0), new Vec3i(4, 0, 0), new Vec3i(8, 0, 0), new Vec3i(8, 0, 4), new Vec3i(8, 0, 8)),
                out.blocks.keySet());
        assertEquals(1, out.curves.size());

        var rail = g.add(Op.CURVE_BLOCKS, "Rail").wire("curve", path);
        assertEquals(17, eval(g).geometry(rail.id).blocks.size());
        var pts = g.add(Op.CURVE_POINTS, "Pts").wire("curve", path);
        var scatter = g.add(Op.INSTANCE, "Copy").wire("asset", asset).wire("points", pts);
        assertEquals(9, eval(g).geometry(scatter.id).blocks.size());
    }

    @Test void instancesTurnToFollowTheCurve() {
        assertEquals(0, new Curve.Sample(Vec3d.ZERO, new Vec3d(1, 0, 0)).yTurns());
        assertEquals(1, new Curve.Sample(Vec3d.ZERO, new Vec3d(0, 0, 1)).yTurns());
        assertEquals(2, new Curve.Sample(Vec3d.ZERO, new Vec3d(-1, 0, 0)).yTurns());
        assertEquals(new Vec3i(0, 0, 1), new GridRotation(0, 1, 0).apply(new Vec3i(1, 0, 0)));
    }
}
