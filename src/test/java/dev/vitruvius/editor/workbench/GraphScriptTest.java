package dev.vitruvius.editor.workbench;

import org.junit.jupiter.api.Test;

import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static org.junit.jupiter.api.Assertions.*;

class GraphScriptTest {
    private static AssemblyGraph graph() {
        AssemblyGraph g = new AssemblyGraph();
        Node shape = g.add(Op.SHAPE, "Shape Generator");
        g.output = g.add(Op.OUTPUT, "Assembly Output").wire("geometry", shape).id;
        return g;
    }

    @Test void makesWiresAndSetsValues() {
        AssemblyGraph g = graph();
        var out = GraphScript.run(g, """
                # towers
                tower = shape shape=cylinder size=[7,12,7] block=minecraft:stone_bricks
                hollow = shell geometry=tower thickness=1
                row = array geometry=hollow step=[10,0,0] count=4; output row
                set @"Shape Generator" name="Unused"
                """);
        assertEquals(3, out.variables().size());
        Node tower = g.find(out.variables().get("tower"));
        assertEquals(dev.vitruvius.shape.ShapeType.CYLINDER, tower.shape);
        assertEquals(new Vec3d(7, 12, 7), tower.vector);
        assertEquals("minecraft:stone_bricks", tower.block);
        Node row = g.find(out.variables().get("row"));
        assertEquals(out.variables().get("hollow"), row.inputs.get("geometry"));
        assertEquals(row.id, g.find(g.output).inputs.get("geometry"));
        assertNotNull(GraphOps.find(g, "Unused"));
        assertEquals("Tower", tower.name);
        g.validate();
        for (Node n : g.nodes) assertFalse(Float.isNaN(n.canvasX), n.name + " placed");
    }

    @Test void separateOutputsAndSocketLabels() {
        AssemblyGraph g = graph();
        var out = GraphScript.run(g, """
                v = combine_xyz x=2 y=3 z=4
                parts = separate_xyz vector=v
                block = block
                row = array geometry=block count=parts#1
                connect parts#2 -> row.Count
                disconnect row.count
                delete parts
                arrange
                """);
        assertTrue(out.arrange());
        assertNull(GraphOps.find(g, "Parts"));
    }

    @Test void referencesAndExpressions() {
        AssemblyGraph g = graph();
        GraphScript.run(g, """
                n = value value=5 integer=true
                row = array geometry=@"Shape Generator" ref.count="N/value"
                """);
        assertEquals("N/value", GraphOps.require(g, "Row").refs.get("count"));
    }

    @Test void errorsNameTheLine() {
        var e = assertThrows(IllegalArgumentException.class, () -> GraphScript.run(graph(), "a = block\nb = nosuchnode"));
        assertTrue(e.getMessage().startsWith("Line 2"), e.getMessage());
        var cycle = assertThrows(IllegalArgumentException.class, () -> GraphScript.run(graph(), "a = transform\nb = transform geometry=a\nconnect b -> a.geometry"));
        assertTrue(cycle.getMessage().contains("cycle"), cycle.getMessage());
    }
}
