package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.AssemblyGraph.*;
import dev.vitruvius.editor.workbench.GraphEvaluator.Geometry;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HandlesTest {
    static Vec3d v(double x, double y, double z) { return new Vec3d(x, y, z); }
    static AssemblyGraph graph(String script) {
        var g = new AssemblyGraph();
        g.output = g.add(Op.OUTPUT, "Assembly Output").id;
        GraphScript.run(g, script);
        g.validate();
        return g;
    }
    static Geometry eval(AssemblyGraph g) { return new GraphEvaluator(g, p -> { throw new IllegalArgumentException(p); }).geometry(g.output); }
    static Handle handle(AssemblyGraph g, String id) {
        return eval(g).notes.handles.stream().filter(h -> h.id.equals(id)).findFirst().orElseThrow(() -> new AssertionError("no handle " + id));
    }
    static Node node(AssemblyGraph g, String name) { return GraphOps.require(g, name); }

    static final String PIPE = """
            length = number value=12
            dir = vector ref.x="=ch('Length/value')"
            bar = array geometry=stone step=[1,0,0] count=length
            """.replace("bar", "stone = block block=minecraft:stone\nbar") + """
            grip = handle geometry=bar handle.handleId=len position=dir bind=Length/value handle.minimum=4 handle.maximum=256
            output grip
            """;

    @Test void nativeAxisHandleEditsItsNumber() {
        var g = graph(PIPE);
        var h = handle(g, "len");
        assertEquals(v(12, 0, 0), h.worldPosition());
        var drag = new HandleDrag(g, h);
        assertNull(drag.problem());
        assertTrue(drag.drag(3.4, false, false));
        assertEquals(15, node(g, "Length").value);
        assertEquals(v(15, 0, 0), handle(g, "len").worldPosition(), "the handle follows the result");
        drag.drag(3.44, true, false);
        assertEquals(15.4, node(g, "Length").value, 1e-9, "Shift divides the step");
        drag.drag(-100, false, false);
        assertEquals(4, node(g, "Length").value);
        drag.cancel();
        assertEquals(12, node(g, "Length").value);
        assertEquals(12, eval(g).blocks.size());
    }

    @Test void aBindingFollowsRenamesGroupsAndScripts() {
        var g = graph(PIPE.replace("ref.x=\"=ch('Length/value')\"", "x=length"));
        var length = node(g, "Length");
        node(g, "Grip").handle.binds.set(0, new Handle.Binding("value", length.id + "/value", null));
        length.name = "Reach";
        assertNull(new HandleDrag(g, handle(g, "len")).problem());
        var group = GraphEdits.group(g, List.of(node(g, "Grip")));
        g.validate();
        var h = handle(g, "len");
        assertEquals(List.of(group.id), h.source.path());
        var drag = new HandleDrag(g, h);
        assertNull(drag.problem(), drag.problem());
        drag.drag(2, false, false);
        assertEquals(14, length.value);
        GraphEdits.ungroup(g, group);
        g.validate();
        drag = new HandleDrag(g, handle(g, "len"));
        assertNull(drag.problem(), drag.problem());
        var again = graph(GraphScript.dump(g));
        assertNull(new HandleDrag(again, handle(again, "len")).problem());
        assertEquals(GraphScript.dump(g), GraphScript.dump(again));
    }

    static final String NESTED = """
            part = assembly
            enter part fresh
              reach = number_input value=5 integer=true
              rod = python
            code rod <<<
            # @param size int "Size" 3 1 20
            for x in range(size):
                geo.set(x, 0, 0, "stone")
            handles.axis("size", (size, 0, 0), "x", "size")
            >>>
              set rod size=reach
              output rod
            leave
            """;

    @Test void nestedAssemblyHandleEditsTheInstance() {
        var g = graph(NESTED + "other = number value=9\noutput part");
        var a = node(g, "Part");
        var copy = GraphEdits.duplicate(g, List.of(a)).getFirst();
        copy.name = "Copy";
        Node move = g.add(Op.TRANSFORM, "Move").wire("geometry", copy);
        move.vector = v(0, 0, 10);
        move.turns = 1;
        Node both = g.add(Op.MERGE, "Both").wire("upper", move).wire("lower", a);
        g.find(g.output).wire("geometry", both);
        var handles = eval(g).notes.handles;
        assertEquals(2, handles.size(), "one per instance");
        Handle turned = handles.stream().filter(h -> h.source.path().equals(List.of(copy.id))).findFirst().orElseThrow();
        assertEquals(1, turned.worldAxis().z(), 1e-9, "turned with its geometry");
        assertEquals(v(0, 0, 15), turned.worldPosition());
        var drag = new HandleDrag(g, turned);
        drag.drag(4, false, false);
        assertEquals(9, copy.assembly.nodes.stream().filter(n -> n.name.equals("Reach")).findFirst().orElseThrow().value);
        assertEquals(5, a.assembly.nodes.stream().filter(n -> n.name.equals("Reach")).findFirst().orElseThrow().value, "the other instance keeps its value");
        // a wire from outside: the outer number is the value to edit
        a.wire(a.sockets().getFirst(), node(g, "Other"));
        Handle outer = eval(g).notes.handles.stream().filter(h -> h.source.path().equals(List.of(a.id))).findFirst().orElseThrow();
        new HandleDrag(g, outer).drag(2, false, false);
        assertEquals(11, node(g, "Other").value);
        // limits of the script's own control hold
        new HandleDrag(g, outer).drag(100, false, false);
        assertEquals(20, node(g, "Other").value);
    }

    @Test void aDrivenParameterSaysWhy() {
        var g = graph(PIPE + "twice = multiply a=length b=2\nset grip bind=Bar/count\nset bar count=twice");
        var drag = new HandleDrag(g, handle(g, "len"));
        assertTrue(drag.problem().contains("worked out by Twice"), drag.problem());
        assertFalse(drag.drag(5, false, false));
        g = graph(PIPE + "set bar ref.count=\"=ch('Length/value') * 2\"\ndisconnect bar.count\nset grip bind=Bar/count");
        assertTrue(new HandleDrag(g, handle(g, "len")).problem().contains("expression"));
        g = graph(PIPE + "set grip bind=Gone/value");
        assertTrue(new HandleDrag(g, handle(g, "len")).problem().contains("gone"));
    }

    @Test void vectorsComponentsTogglesAndChoices() {
        var g = graph("""
                at = vector vector=[1,2,3]
                spot = transform geometry=stone offset=at
                all = handle geometry=spot handle.kind=position handle.handleId=p bind=At/vector
                """.replaceFirst("at =", "stone = block\nat =") + "output all");
        var drag = new HandleDrag(g, handle(g, "p"));
        assertTrue(drag.problem() != null, "vector of a Combine XYZ is not one of its sockets");
        GraphScript.run(g, "set all bind.x=At/x bind.z=At/z bind=\"\"");
        drag = new HandleDrag(g, handle(g, "p"));
        assertNull(drag.problem(), drag.problem());
        drag.drag(v(2.2, 9, -4), false, false);
        assertEquals(v(3, 2, -1), node(g, "At").vector);
        assertEquals("X 3, Z -1", drag.value());
        GraphScript.run(g, "set all bind.x=\"\" bind.z=\"\" bind=Spot/offset\n");
        drag = new HandleDrag(g, handle(g, "p"));
        drag.drag(v(0, 5, 0), false, false);
        assertEquals(v(3, 7, -1), node(g, "At").vector, "the whole vector follows the wire to Combine XYZ");

        g = graph("""
                p = python
                code p <<<
                # @param open bool "Open" false
                # @param style choice "Style" Oak Pine Willow
                # @param speed float "Speed" 1 0 8
                geo.set(0, 0, 0, "stone")
                handles.toggle("t", (0, 0, 0), "open")
                handles.choice("c", (0, 1, 0), "style")
                handles.direction("d", (0, 2, 0), "style", ["north", "up", "south"])
                handles.rotation("r", (0, 0, 0), "y", "speed", scale=1/90, snap_degrees=0)
                >>>
                output p
                """);
        new HandleDrag(g, handle(g, "t")).toggle();
        assertEquals("true", node(g, "P").pyParams.get("open"));
        var c = new HandleDrag(g, handle(g, "c"));
        assertEquals(List.of("Oak", "Pine", "Willow"), c.options());
        c.choose(2);
        assertEquals("Willow", c.value());
        assertEquals(2, new HandleDrag(g, handle(g, "d")).selected());
        var r = new HandleDrag(g, handle(g, "r"));
        r.drag(180, false, false);
        assertEquals(3, Double.parseDouble(node(g, "P").pyParams.get("speed")), 1e-9);
        assertTrue(r.enter(5, -1));
        assertEquals("5", r.value().replace("°", ""));
    }

    @Test void mappings() {
        var m = new HandleMapping(.5, 0, true, 0.0, 10.0, 0, false, false, null, null, null);
        assertEquals(6, m.apply(8, 4, 0));
        assertEquals(8, m.apply(8, 0, 5), "no drag, no jump, even off the step");
        assertEquals(0, m.apply(8, 99, 0));
        assertEquals(16, new HandleMapping(1, 0, false, null, null, 0, false, true, null, null, null).apply(8, 8, 0));
        assertEquals(30, new HandleMapping(1, 0, false, null, null, 0, false, false, List.of(0.0, 10.0), List.of(0.0, 100.0), null).apply(10, 2, 0));
        var e = new HandleMapping(1, 3, false, null, null, 0, false, false, null, null, "ch(\"value\") * ch(\"value\")");
        assertEquals(5, e.apply(5, 0, 0));
        assertEquals(5 + 25 - 9, e.apply(5, 2, 0), "the change of the expression, added to the start");
        assertEquals(7, new HandleMapping(1, 0, false, 1.0, null, 3, false, false, null, null, null).apply(1, 5.2, -1), "steps count from the minimum");
    }

    @Test void oneDragMayMoveSeveralParameters() {
        var g = graph("""
                p = python
                code p <<<
                # @param width int "Width" 10
                # @param depth int "Depth" 6
                handles.axis("w", (width, 0, 0), "x", "width", also=[{"parameter": "depth", "scale": 0.5}])
                >>>
                output p
                """);
        var drag = new HandleDrag(g, handle(g, "w"));
        drag.drag(4, false, false);
        assertEquals("14", node(g, "P").pyParams.get("width"));
        assertEquals("8", node(g, "P").pyParams.get("depth"));
        drag.enter(20, -1);
        assertEquals("11", node(g, "P").pyParams.get("depth"));
        drag.cancel();
        assertEquals("Width 10, Depth 6", drag.value());
    }

    @Test void annotationsAreNotBlocksAndSurviveNodes() {
        var g = graph("""
                a = block block=minecraft:stone
                line = guide geometry=a guide.kind=arrow end=[5,0,0]
                warn = validate geometry=line check.kind=report_error check.title="Stop here"
                copies = array geometry=warn step=[2,0,0] count=3
                gate = validation_gate geometry=copies
                output gate
                """);
        var out = eval(g);
        assertEquals(3, out.blocks.size());
        assertEquals(3, out.notes.guides.size());
        assertEquals(v(4, 0, 0), out.notes.guides.get(2).frame().origin());
        assertEquals(1, out.notes.diagnostics.size());
        assertTrue(Diagnostic.blockReason(out).contains("Stop here"));
        GraphScript.run(g, "set gate check.gate=never");
        assertNull(Diagnostic.blockReason(eval(g)));
        GraphScript.run(g, "set gate check.gate=errors\nset warn condition=0");
        assertNull(Diagnostic.blockReason(eval(g)));
        var linked = eval(graph("s = block\nh = handle geometry=s\nr = validate geometry=h check.kind=report_error\noutput r"));
        var link = graph("s = source path=x.lasm\noutput s");
        var from = new GraphEvaluator(link, p -> linked).geometry(link.output);
        assertEquals(0, from.notes.handles.size(), "the parameters are in another file");
        assertEquals(node(link, "S").id, from.notes.diagnostics.getFirst().source().node());
    }

    @Test void validationNodes() {
        String two = "low = block\nhigh = transform geometry=low offset=[3,4,0]\nboth = merge upper=high lower=low\n";
        var found = eval(graph(two + "c = validate geometry=both check.kind=block_support\noutput c")).notes.diagnostics;
        assertEquals("A piece floats", found.getFirst().title());
        assertEquals(v(3, 4, 0), found.getFirst().positions().getFirst());
        found = eval(graph(two + "c = validate geometry=both check.kind=bounds position=[0,0,0] end=[2,9,9]\noutput c")).notes.diagnostics;
        assertTrue(found.getFirst().message().contains("1 block towards +X"), found.getFirst().message());
        found = eval(graph("s = block\nk = curve curvePoints=[[0,0,0],[5,0,5]]\nc = validate geometry=s curve=k check.kind=orthogonal check.severity=warning\noutput c")).notes.diagnostics;
        assertEquals(Diagnostic.Severity.WARNING, found.getFirst().severity());
        assertFalse(found.getFirst().blocks());
        var m = graph("k = curve curvePoints=[[0,0,0],[5,0,0],[5,0,5]]\nt = curve_trim curve=k distance=7\nl = curve_measure curve=t\ne = curve_sample curve=t measure=end\noutput b".replace("output b", "b = block\noutput b"));
        assertEquals(7.0, new GraphEvaluator(m, p -> null).evaluate(node(m, "L").id));
        assertEquals(v(5, 0, 2), new GraphEvaluator(m, p -> null).evaluate(node(m, "E").id));
    }

    @Test void scriptsCannotMisspellOrRepeat() {
        for (String line : List.of("handles.axis('a', (0,0,0), 'x', 'n', colour='red')", "handles.axis('a', (0,0,0), 'x')\nhandles.axis('a', (0,0,0), 'x')",
                "validation.error('a', 'b', points=[9])", "guides.wave((0,0,0))", "validation.error('a','b',fix='run_code')")) {
            var g = graph("p = python\ncode p <<<\n" + line + "\n>>>\noutput p");
            assertThrows(IllegalArgumentException.class, () -> eval(g), line);
        }
        var g = graph("p = python\ncode p <<<\n# @param guides int \"Guides\" 3\ngeo.set(guides, 0, 0, 'stone')\n>>>\noutput p");
        assertTrue(eval(g).blocks.containsKey(new Vec3i(3, 0, 0)), "a control named like the API still works");
    }

    @Test void pointerMath() {
        var ray = new HandleMath.Ray(v(3, 10, 0), v(0, -1, 0));
        assertEquals(3, HandleMath.alongAxis(ray, v(0, 0, 0), v(1, 0, 0)), 1e-9);
        assertTrue(Double.isNaN(HandleMath.alongAxis(ray, v(0, 0, 0), v(0, 1, 0))), "looking along the axis");
        assertEquals(v(3, 2, 0), HandleMath.onPlane(ray, v(0, 2, 0), Vec3d.UP, true));
        assertNull(HandleMath.onPlane(ray, v(0, 12, 0), Vec3d.UP, true), "behind the eye");
        assertEquals(90, HandleMath.angle(v(0, 0, 1), v(1, 0, 0), Vec3d.UP), 1e-9);
        assertEquals(190, HandleMath.unwind(170, -170), 1e-9);
        var from = new HandleMath.Ray(v(0, 10, 0), v(0, -1, 0)); var to = new HandleMath.Ray(v(4, 10, 5), v(0, -1, 0));
        assertEquals(v(4, 0, 0), HandleMath.drag(from, to, Vec3d.ZERO, 1, true, v(0, -1, 0), false));
        assertEquals(v(4, 0, 5), HandleMath.drag(from, to, Vec3d.ZERO, 5, true, v(0, -1, 0), false));
    }
}
