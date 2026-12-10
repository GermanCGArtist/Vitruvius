package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Vec3i;
import org.junit.jupiter.api.Test;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static org.junit.jupiter.api.Assertions.*;

class GraphEvaluatorStatsTest {
    private static GraphEvaluator eval(AssemblyGraph g) {
        return new GraphEvaluator(g,path->{throw new IllegalArgumentException("Missing source "+path);});
    }

    @Test void recordsCountsAndBoundsForEachEvaluatedNode() {
        var g = new AssemblyGraph();
        var block = g.add(Op.BLOCK,"Block");
        var row = g.add(Op.ARRAY,"Row").wire("geometry",block);
        row.count = 4; row.vector = new Vec3d(2,0,0);
        var unused = g.add(Op.BLOCK,"Unused");
        g.output = g.add(Op.OUTPUT,"Output").wire("geometry",row).id;
        var evaluator = eval(g);
        evaluator.geometry(g.output);
        var stats = evaluator.stats();
        assertEquals(1,stats.get(block.id).blocks());
        var r = stats.get(row.id);
        assertEquals(4,r.blocks());
        assertEquals(new Box(new Vec3i(0,0,0),new Vec3i(7,1,1)),r.bounds());
        assertFalse(r.failed());
        assertTrue(r.nanos() >= 0);
        assertEquals(4,stats.get(g.output).blocks());
        assertFalse(stats.containsKey(unused.id),"nodes the output does not pull are not evaluated");
    }

    @Test void valuesHaveNoBlockCount() {
        var g = new AssemblyGraph();
        var number = g.add(Op.NUMBER,"Count"); number.value = 3;
        var block = g.add(Op.BLOCK,"Block");
        var row = g.add(Op.ARRAY,"Row").wire("geometry",block).wire("count",number);
        row.vector = new Vec3d(1,0,0);
        g.output = g.add(Op.OUTPUT,"Output").wire("geometry",row).id;
        var evaluator = eval(g);
        evaluator.geometry(g.output);
        var n = evaluator.stats().get(number.id);
        assertFalse(n.geometry());
        assertNull(n.bounds());
        assertEquals(3,evaluator.stats().get(row.id).blocks());
    }

    @Test void errorIsPinnedOnTheNodeWhereItStarted() {
        var g = new AssemblyGraph();
        var zero = g.add(Op.NUMBER,"Zero"); zero.value = 0;
        var divide = g.add(Op.DIVIDE,"Divide").wire("b",zero);
        var block = g.add(Op.BLOCK,"Block");
        var row = g.add(Op.ARRAY,"Row").wire("geometry",block).wire("count",divide);
        g.output = g.add(Op.OUTPUT,"Output").wire("geometry",row).id;
        var evaluator = eval(g);
        var e = assertThrows(IllegalArgumentException.class,()->evaluator.geometry(g.output));
        assertTrue(e.getMessage().contains("Division by zero"),e.getMessage());
        var stats = evaluator.stats();
        assertEquals("Division by zero",stats.get(divide.id).error());
        assertFalse(stats.containsKey(row.id),"downstream nodes are not blamed");
        assertFalse(stats.containsKey(g.output));
        assertFalse(stats.get(zero.id).failed());
    }
}
