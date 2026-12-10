package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import org.junit.jupiter.api.Test;
import java.util.*;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static org.junit.jupiter.api.Assertions.*;

class SwitchAndExpressionTest {
    private static GraphEvaluator eval(AssemblyGraph g) {
        return new GraphEvaluator(g,path->{throw new IllegalArgumentException("Missing source "+path);});
    }
    private static Set<Vec3i> cells(AssemblyGraph g) { return eval(g).geometry(g.output).blocks.keySet(); }
    private static AssemblyGraph roundTrip(AssemblyGraph g) {
        return AssemblyGraph.JSON.fromJson(AssemblyGraph.JSON.toJson(g),AssemblyGraph.class);
    }

    @Test void geometrySwitchPassesOnTheChosenInputOnly() {
        var g = new AssemblyGraph();
        var block = g.add(Op.BLOCK,"Block");
        var moved = g.add(Op.TRANSFORM,"Moved").wire("geometry",block);
        moved.vector = new Vec3d(5,0,0);
        var broken = g.add(Op.CUT,"Broken").wire("geometry",block);        // "cutter" is missing: evaluating it fails
        var sw = g.add(Op.SWITCH,"Switch");
        sw.switchInputs = 3;
        sw.wire(switchInput(0),block).wire(switchInput(1),moved).wire(switchInput(2),broken);
        g.output = g.add(Op.OUTPUT,"Output").wire("geometry",sw).id;
        assertEquals(List.of("input0","input1","input2","index"),sw.sockets());
        assertEquals(Set.of(Vec3i.ZERO),cells(g));
        sw.value = 1;
        assertEquals(Set.of(new Vec3i(5,0,0)),cells(roundTrip(g)));
        sw.value = 99;                                                      // clamped to the last input
        assertThrows(IllegalArgumentException.class,()->cells(g));
        sw.inputs.remove(switchInput(2));
        assertTrue(cells(g).isEmpty(),"an unconnected geometry input is empty");
        var index = g.add(Op.NUMBER,"Pick"); index.value = 1.2;
        sw.wire("index",index);
        assertEquals(Set.of(new Vec3i(5,0,0)),cells(g));
    }

    @Test void numberSwitchTakesItsTypeFromTheNode() {
        var g = new AssemblyGraph();
        var a = g.add(Op.NUMBER,"A"); a.value = 2;
        var b = g.add(Op.NUMBER,"B"); b.value = 4;
        var sw = g.add(Op.SWITCH,"Switch");
        sw.switchType = Type.NUMBER;
        sw.wire(switchInput(0),a).wire(switchInput(1),b);
        sw.value = 1;
        var block = g.add(Op.BLOCK,"Block");
        var array = g.add(Op.ARRAY,"Array").wire("geometry",block).wire("count",sw);
        array.vector = new Vec3d(1,0,0);
        g.output = g.add(Op.OUTPUT,"Output").wire("geometry",array).id;
        assertEquals(Type.NUMBER,sw.type());
        assertEquals(4,cells(roundTrip(g)).size());
        assertTrue(GraphEdits.accepts(Op.SWITCH,Type.VECTOR));
        sw.switchType = Type.GEOMETRY;                                      // number wires no longer fit
        assertThrows(IllegalArgumentException.class,g::validate);
    }

    @Test void expressionsParseAndCompute() {
        assertEquals(7,Expression.parse("1 + 2 * 3").evaluate(p->0));
        assertEquals(-8,Expression.parse("-2^3").evaluate(p->0));
        assertEquals(1,Expression.parse("-7 % 4 == 1").evaluate(p->0));
        assertEquals(5,Expression.parse("if(ch(\"a\") > 2, max(1, 5, 3), 0)").evaluate(p->3));
        assertEquals(1,Expression.parse("sin(90)").evaluate(p->0),1e-12);
        assertEquals(3,Expression.parse("clamp(round(4.6), 0, 3)").evaluate(p->0));
        var refs = Expression.parse("ch('../Wall/size.y') + chf(\"x\")").references();
        assertEquals(List.of("../Wall/size.y","x"),refs.stream().map(Expression.Reference::path).toList());
        for (String bad : List.of("1 +","foo(1)","ch(x)","(1","1 2","sqrt(1,2)"))
            assertThrows(IllegalArgumentException.class,()->Expression.parse(bad),bad);
        assertThrows(IllegalArgumentException.class,()->Expression.parse("1/0").evaluate(p->0));
    }

    @Test void relativeReferencesFollowHoudiniPaths() {
        var g = new AssemblyGraph();
        var wall = g.add(Op.SHAPE,"Wall"); wall.vector = new Vec3d(4,6,2);
        var block = g.add(Op.BLOCK,"Block");
        var array = g.add(Op.ARRAY,"Posts").wire("geometry",block);
        array.vector = new Vec3d(0,1,0);
        array.expressions.put("count","ch(\"../Wall/size.y\") / 2 + 1");    // 6 / 2 + 1 = 4
        array.expressions.put("step.x","ch(\"count\") - 2");                 // own parameter: 2
        g.output = g.add(Op.OUTPUT,"Output").wire("geometry",array).id;
        assertEquals(Set.of(Vec3i.ZERO,new Vec3i(2,1,0),new Vec3i(4,2,0),new Vec3i(6,3,0)),cells(roundTrip(g)));
        array.expressions.put("count","ch(\"Wall/size.y\") / 2 + 1");       // sibling shorthand
        assertEquals(4,cells(g).size());
        assertEquals(3,array.count,"the document keeps its typed value");

        var driver = g.add(Op.NUMBER,"Driver"); driver.value = 2;
        wall.wire("size",g.add(Op.VECTOR,"Size").wire("y",driver));           // a wired socket wins over the field
        assertEquals(2,cells(g).size());

        array.expressions.put("count","ch(\"../Nope/value\")");
        var error = assertThrows(IllegalArgumentException.class,()->cells(g));
        assertTrue(error.getMessage().contains("no node named Nope"),error.getMessage());
        array.expressions.put("count","ch(\"../Wall/size\")");
        assertTrue(assertThrows(IllegalArgumentException.class,()->cells(g)).getMessage().contains("vector"));
        array.expressions.put("count","ch(\"step.x\")");
        array.expressions.put("step.x","ch(\"count\")");
        assertTrue(assertThrows(IllegalArgumentException.class,()->cells(g)).getMessage().contains("cycle"));
    }

    @Test void referencesReachIntoAndOutOfAssemblies() {
        var g = new AssemblyGraph();
        var gap = g.add(Op.NUMBER,"Gap"); gap.value = 3;
        var group = g.add(Op.ASSEMBLY,"Group");
        var inner = group.assembly;
        var block = inner.add(Op.BLOCK,"Block");
        var row = inner.add(Op.ARRAY,"Row").wire("geometry",block);
        row.vector = new Vec3d(1,0,0);
        row.expressions.put("count","ch(\"../../Gap/value\")");
        inner.find(inner.output).wire("geometry",row);
        var outer = g.add(Op.ARRAY,"Rows").wire("geometry",group);
        outer.vector = new Vec3d(0,0,1);
        outer.expressions.put("count","ch(\"../Group/Row/count\") - 1");
        g.output = g.add(Op.OUTPUT,"Output").wire("geometry",outer).id;
        assertEquals(6,cells(roundTrip(g)).size());
        outer.expressions.put("count","ch(\"/Gap/value\") - 2");
        assertEquals(3,cells(g).size());

        var from = ParamPaths.locate(g,outer).orElseThrow();
        var to = ParamPaths.locate(g,row).orElseThrow();
        assertEquals("../Group/Row/count",ParamPaths.relative(from,to,"count"));
        assertEquals("../../Gap/value",ParamPaths.relative(to,ParamPaths.locate(g,gap).orElseThrow(),"value"));
        assertEquals("count",ParamPaths.relative(to,to,"count"));
    }

    @Test void renamingANodeRewritesItsReferences() {
        var g = new AssemblyGraph();
        var gap = g.add(Op.NUMBER,"Gap");
        var group = g.add(Op.ASSEMBLY,"Group");
        var row = group.assembly.add(Op.ARRAY,"Row");
        row.expressions.put("count","ch(\"../../Gap/value\") + ch('/Gap/value') + ch(\"../../Other/value\")");
        var outer = g.add(Op.NUMBER,"Uses");
        outer.expressions.put("value","ch(\"../Group/Row/count\")");
        assertEquals(1,ParamPaths.rename(g,gap,"Spacing"));
        assertEquals("ch(\"../../Spacing/value\") + ch('/Spacing/value') + ch(\"../../Other/value\")",row.expressions.get("count"));
        assertEquals(1,ParamPaths.rename(g,group,"Bay"));
        assertEquals("ch(\"../Bay/Row/count\")",outer.expressions.get("value"));
    }

    @Test void expressionsSurviveCopiesAndDescribeThemselves() {
        var g = new AssemblyGraph();
        var n = g.add(Op.NUMBER,"N");
        n.expressions.put("value","2 * pi");
        var copy = g.copy();
        copy.find(n.id).expressions.put("value","1");
        assertEquals("2 * pi",n.expressions.get("value"));
        g.output = g.add(Op.OUTPUT,"Output").wire("geometry",g.add(Op.BLOCK,"B")).id;
        var described = eval(g).describeExpressions(n);
        assertEquals("6.283",described.get("value"));
        n.expressions.put("value","ch(\"../X/value\")");
        assertTrue(eval(g).describeExpressions(n).get("value").startsWith("error:"));
    }
}
