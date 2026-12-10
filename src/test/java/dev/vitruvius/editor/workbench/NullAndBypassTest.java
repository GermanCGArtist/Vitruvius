package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import org.junit.jupiter.api.Test;
import java.util.*;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static org.junit.jupiter.api.Assertions.*;

class NullAndBypassTest {
    private static final GraphEvaluator.Sources NO_SOURCES = path -> { throw new IllegalArgumentException("Missing source " + path); };
    private static GraphEvaluator eval(AssemblyGraph g) { return new GraphEvaluator(g, NO_SOURCES); }

    /** Block -> Move up 2 -> Output. */
    private static AssemblyGraph moved() {
        var g = new AssemblyGraph();
        var block = g.add(Op.BLOCK, "Block");
        var move = g.add(Op.TRANSFORM, "Move").wire("geometry", block);
        move.vector = new Vec3d(0, 2, 0);
        g.output = g.add(Op.OUTPUT, "Output").wire("geometry", move).id;
        return g;
    }
    private static Node named(AssemblyGraph g, String name) {
        return g.nodes.stream().filter(n -> n.name.equals(name)).findFirst().orElseThrow();
    }

    @Test void nullPassesGeometryThroughAndEmptyWhenUnwired() {
        var g = moved();
        var nul = g.add(Op.NULL, "OUT_shelf").wire("input", named(g, "Move"));
        g.find(g.output).wire("geometry", nul);
        assertEquals(Set.of(new Vec3i(0, 2, 0)), eval(g).geometry(g.output).blocks.keySet());
        nul.inputs.clear();
        assertTrue(eval(g).geometry(g.output).blocks.isEmpty());
    }

    @Test void nullTakesTheTypeItIsSetToAndSurvivesSave() {
        var g = moved();
        var n = g.add(Op.NUMBER, "N"); n.value = 7;
        var nul = g.add(Op.NULL, "Null"); nul.switchType = Type.NUMBER;
        nul.wire("input", n);
        assertEquals(Type.NUMBER, nul.type());
        assertEquals(Type.NUMBER, nul.inputType("input"));
        named(g, "Move").wire("turns", nul);
        var saved = AssemblyGraph.JSON.fromJson(AssemblyGraph.JSON.toJson(g), AssemblyGraph.class);
        saved.validate();
        assertEquals(7.0, ((Number) eval(saved).evaluate(nul.id)).doubleValue());
    }

    @Test void bypassedNodePassesItsFirstInputOfItsType() {
        var g = moved();
        named(g, "Move").bypassed = true;
        assertEquals(Set.of(new Vec3i(0, 0, 0)), eval(g).geometry(g.output).blocks.keySet());
        var copy = AssemblyGraph.JSON.fromJson(AssemblyGraph.JSON.toJson(g), AssemblyGraph.class);
        assertTrue(copy.find(named(g, "Move").id).bypassed, "the flag is saved");
        named(g, "Move").bypassed = false;
        assertEquals(Set.of(new Vec3i(0, 2, 0)), eval(g).geometry(g.output).blocks.keySet());
    }

    @Test void bypassedGeneratorGivesNothingAndBypassedMathGivesA() {
        var g = moved();
        named(g, "Block").bypassed = true;
        assertTrue(eval(g).geometry(g.output).blocks.isEmpty());

        var a = g.add(Op.NUMBER, "A"); a.value = 3;
        var b = g.add(Op.NUMBER, "B"); b.value = 4;
        var add = g.add(Op.ADD, "Add").wire("a", a).wire("b", b);
        assertEquals(7.0, ((Number) eval(g).evaluate(add.id)).doubleValue());
        add.bypassed = true;
        assertEquals(3.0, ((Number) eval(g).evaluate(add.id)).doubleValue());
    }

    @Test void bypassedSwitchIgnoresItsIndex() {
        var g = new AssemblyGraph();
        var i = g.add(Op.NUMBER, "I"); i.value = 1;
        var x = g.add(Op.NUMBER, "X"); x.value = 10;
        var y = g.add(Op.NUMBER, "Y"); y.value = 20;
        var sw = g.add(Op.SWITCH, "Switch"); sw.switchType = Type.NUMBER;
        sw.wire("index", i).wire("in0", x).wire("in1", y);
        g.output = g.add(Op.OUTPUT, "Output").id;
        assertEquals(20.0, ((Number) eval(g).evaluate(sw.id)).doubleValue());
        sw.bypassed = true;
        assertEquals(10.0, ((Number) eval(g).evaluate(sw.id)).doubleValue());
    }

    @Test void bypassChangesTheCacheSignature() {
        var g = moved();
        var cache = new EvaluationCache();
        assertEquals(1, new GraphEvaluator(g.copy(), NO_SOURCES).cached(cache).geometry(g.output).blocks.size());
        cache.retain(g);
        named(g, "Move").bypassed = true;
        assertEquals(Set.of(new Vec3i(0, 0, 0)),
                new GraphEvaluator(g.copy(), NO_SOURCES).cached(cache).geometry(g.output).blocks.keySet());
    }

    @Test void outputAndInputPortsCannotBeBypassed() {
        var g = moved();
        var out = g.find(g.output);
        out.bypassed = true;
        g.validate();
        assertFalse(out.bypassed);
        assertFalse(new Node(Op.GEOMETRY_INPUT, "In").bypassable());
    }
}
