package dev.vitruvius.editor.workbench;

import org.junit.jupiter.api.Test;
import java.util.*;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static org.junit.jupiter.api.Assertions.*;

/** Expressions over relative references: {@code =ch("Rows/count") * 2 + 1}. */
class ExpressionRefsTest {
    private static GraphEvaluator eval(AssemblyGraph g) {
        return new GraphEvaluator(g, path -> { throw new IllegalArgumentException("Missing source " + path); });
    }
    private static AssemblyGraph roundTrip(AssemblyGraph g) {
        return AssemblyGraph.JSON.fromJson(AssemblyGraph.JSON.toJson(g), AssemblyGraph.class);
    }
    private static int cells(AssemblyGraph g) { return eval(g.copy()).geometry(g.output).blocks.size(); }

    @Test void expressionGrammar() {
        assertEquals(7, Expression.parse("1 + 2 * 3").evaluate(p -> 0));
        assertEquals(-8, Expression.parse("-2^3").evaluate(p -> 0));
        assertEquals(1, Expression.parse("-7 % 4 == 1").evaluate(p -> 0));
        assertEquals(5, Expression.parse("if(ch(\"a\") > 2, max(1, 5, 3), 0)").evaluate(p -> 3));
        assertEquals(1, Expression.parse("sin(90)").evaluate(p -> 0), 1e-12);
        assertEquals(3, Expression.parse("clamp(round(4.6), 0, 3)").evaluate(p -> 0));
        var refs = Expression.parse("ch('../Wall/size.y') + chf(\"x\")").references();
        assertEquals(List.of("../Wall/size.y", "x"), refs.stream().map(Expression.Reference::path).toList());
        for (String bad : List.of("1 +", "foo(1)", "ch(x)", "(1", "1 2", "sqrt(1,2)"))
            assertThrows(IllegalArgumentException.class, () -> Expression.parse(bad), bad);
        assertThrows(IllegalArgumentException.class, () -> Expression.parse("1/0").evaluate(p -> 0));
    }

    @Test void expressionsDoMathOnReferencedParameters() {
        var g = new AssemblyGraph();
        var block = g.add(Op.BLOCK, "Block");
        var rows = g.add(Op.ARRAY, "Rows").wire("geometry", block);
        rows.count = 3; rows.vector = new Vec3d(1, 0, 0);
        var cols = g.add(Op.ARRAY, "Cols").wire("geometry", rows);
        cols.vector = new Vec3d(0, 0, 1);
        cols.refs.put("count", "=ch(\"" + rows.id + "/count\") * 2 - 1");     // 5
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", cols).id;
        assertEquals(15, cells(roundTrip(g)));

        cols.refs.put("count", "=ch(\"Rows/step.x\") + max(ch('Rows/count'), 4)");   // names work too: 1 + 4
        assertEquals(15, cells(g));
        cols.refs.put("count", "=ch(\"step.z\") * 3");                         // a one-step path is the node's own parameter
        assertEquals(9, cells(g));

        cols.refs.put("count", "=ch(\"Rows/step\")");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> cells(g)).getMessage().contains(".x, .y or .z"));
        cols.refs.put("count", "=ch(\"Rows/nope\")");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> cells(g)).getMessage().contains("no parameter nope"));
        cols.refs.put("count", "=ch(\"count\") + 1");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> cells(g)).getMessage().contains("loop"));

        cols.refs.remove("count");
        rows.refs.put("step", "=1");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> cells(g)).getMessage().contains("only number"));
    }

    @Test void expressionsFollowValuesAcrossLevelsAndSurviveGroupEdits() {
        var g = new AssemblyGraph();
        var gap = g.add(Op.NUMBER, "Gap"); gap.value = 3;
        var block = g.add(Op.BLOCK, "Block");
        var rows = g.add(Op.ARRAY, "Rows").wire("geometry", block);
        rows.vector = new Vec3d(1, 0, 0);
        rows.refs.put("count", "=ch(\"" + gap.id + "/value\") + ch(\"" + gap.id + "/value\") - 2");   // 4
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", rows).id;
        assertEquals(4, cells(g));

        var group = GraphEdits.group(g, List.of(rows));
        String ref = rows.refs.get("count");
        assertEquals(2, ref.split("\\.\\./", -1).length - 1, ref);              // both ch() paths now climb out
        assertEquals(4, cells(g));
        gap.value = 4;
        assertEquals(6, cells(roundTrip(g)));

        var probe = g.add(Op.NUMBER, "Probe");
        probe.refs.put(NodeRefs.VALUE, "=ch(\"" + group.id + "/" + rows.id + "/count\") * 10");
        assertEquals(60.0, eval(g.copy()).evaluate(probe.id));

        GraphEdits.ungroup(g, group);
        assertEquals(6, cells(g));
        assertEquals(60.0, eval(g.copy()).evaluate(probe.id));
    }

    @Test void pathsAreStoredByIdAndShownByName() {
        var g = new AssemblyGraph();
        var group = g.add(Op.ASSEMBLY, "Group");
        var inner = group.assembly.add(Op.ARRAY, "Row");
        var wall = g.add(Op.SHAPE, "Wall");
        var holder = g.add(Op.NUMBER, "Holder");
        var levels = List.of(g);
        assertEquals(group.id + "/" + inner.id + "/count", NodeRefs.canonical(levels, holder, "Group/Row/count"));
        assertEquals(wall.id + "/size.y", NodeRefs.canonical(levels, holder, "Wall/size.y"));
        assertNull(NodeRefs.canonical(levels, holder, "Wall/size"), "a vector needs a component");
        assertNull(NodeRefs.canonical(levels, holder, "Nope/count"));
        assertEquals("value", NodeRefs.canonical(levels, holder, "value"));
        assertEquals("Group/Row/count", NodeRefs.named(levels, group.id + "/" + inner.id + "/count"));
        assertEquals("ch(\"Wall/size.y\") * 2", NodeRefs.rewritePaths("ch(\"" + wall.id + "/size.y\") * 2", p -> NodeRefs.named(levels, p)));
        assertEquals(List.of(wall.id + "/size.y"), NodeRefs.paths("=ch(\"" + wall.id + "/size.y\") * 2"));
        assertTrue(NodeRefs.looksLikeExpression("ch(\"a/b\") + 1"));
        assertFalse(NodeRefs.looksLikeExpression("../Rows/count"));
    }
}
