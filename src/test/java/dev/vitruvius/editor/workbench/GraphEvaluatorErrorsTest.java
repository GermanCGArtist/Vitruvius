package dev.vitruvius.editor.workbench;

import org.junit.jupiter.api.Test;
import java.util.List;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static org.junit.jupiter.api.Assertions.*;

/** Evaluation failures name the node (and input) the node editor should badge. */
class GraphEvaluatorErrorsTest {
    private static GraphEvaluator.NodeError fail(AssemblyGraph g) {
        return assertThrows(GraphEvaluator.NodeError.class,
                () -> new GraphEvaluator(g, path -> { throw new IllegalArgumentException("Missing source " + path); }).geometry(g.output));
    }

    @Test void missingInputBlamesTheNodeAndSocket() {
        var g = new AssemblyGraph();
        var move = g.add(Op.TRANSFORM, "Move");
        g.output = g.add(Op.OUTPUT, "Output").wire("geometry", move).id;
        var e = fail(g);
        assertSame(g, e.graph);
        assertEquals(move.id, e.nodeId);
        assertEquals("geometry", e.socket);
        assertTrue(e.getMessage().startsWith("Move: Connect"), e.getMessage());
    }

    @Test void divisionByZeroBlamesTheDivisor() {
        var g = new AssemblyGraph();
        var divide = g.add(Op.DIVIDE, "Divide"); divide.value = 0;
        var offset = g.add(Op.VECTOR, "Offset").wire("x", divide);
        var move = g.add(Op.TRANSFORM, "Move").wire("geometry", g.add(Op.BLOCK, "Block")).wire("offset", offset);
        g.output = g.add(Op.OUTPUT, "Output").wire("geometry", move).id;
        var e = fail(g);
        assertEquals(divide.id, e.nodeId);
        assertEquals("b", e.socket);
        assertEquals("Divide: Division by zero", e.getMessage());
    }

    @Test void budgetFailureBlamesTheNodeThatOverran() {
        var g = new AssemblyGraph();
        var array = g.add(Op.ARRAY, "Rows").wire("geometry", g.add(Op.BLOCK, "Block"));
        array.count = GraphEvaluator.LIMIT;
        var copies = g.add(Op.ARRAY, "Copies").wire("geometry", array); copies.count = 2;
        g.output = g.add(Op.OUTPUT, "Output").wire("geometry", copies).id;
        var e = fail(g);
        assertNull(e.socket);
        assertTrue(e.reason.contains("budget"), e.reason);
        assertTrue(e.nodeId.equals(array.id) || e.nodeId.equals(copies.id), e.getMessage());
    }

    @Test void failureInsideAnAssemblyBlamesTheAssemblyNode() {
        var g = new AssemblyGraph();
        var divide = g.add(Op.DIVIDE, "Divide"); divide.value = 0;
        var offset = g.add(Op.VECTOR, "Offset").wire("x", divide);
        var block = g.add(Op.BLOCK, "Block");
        var move = g.add(Op.TRANSFORM, "Move").wire("geometry", block).wire("offset", offset);
        g.output = g.add(Op.OUTPUT, "Output").wire("geometry", move).id;
        var group = GraphEdits.group(g, List.of(divide, offset, block, move));
        var e = fail(g);
        assertSame(g, e.graph);
        assertEquals(group.id, e.nodeId);
        assertNull(e.socket);
        assertTrue(e.getMessage().contains("Divide: Division by zero"), e.getMessage());
    }
}
