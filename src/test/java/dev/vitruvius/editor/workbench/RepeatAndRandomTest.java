package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.stream.Collectors;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static org.junit.jupiter.api.Assertions.*;

class RepeatAndRandomTest {
    private static GraphEvaluator eval(AssemblyGraph g) {
        return new GraphEvaluator(g,path->{throw new IllegalArgumentException("Missing source "+path);});
    }
    private static Node named(AssemblyGraph g,String name) {
        return g.nodes.stream().filter(n->n.name.equals(name)).findFirst().orElseThrow();
    }
    private static AssemblyGraph repeatOf(int count) {
        var g = new AssemblyGraph();
        var block = g.add(Op.BLOCK,"Block");
        var repeat = g.add(Op.REPEAT,"Repeat").wire(socketNamed(g.nodes.getLast(),"Geometry"),block);
        repeat.count = count;
        g.output = g.add(Op.OUTPUT,"Output").wire("geometry",repeat).id;
        return g;
    }
    private static String socketNamed(Node n,String name) {
        return n.sockets().stream().filter(s->n.socketLabel(s).equals(name)).findFirst().orElseThrow();
    }

    @Test void defaultRepeatBodyStepsEachIterationAlongX() {
        var g = repeatOf(4);
        var repeat = named(g,"Repeat");
        assertEquals("count",repeat.sockets().getFirst());
        assertEquals(2,repeat.sockets().size(),"count plus the geometry input; the index stays inside");
        var cells = eval(g).geometry(g.output).blocks.keySet();
        assertEquals(Set.of(new Vec3i(0,0,0),new Vec3i(1,0,0),new Vec3i(2,0,0),new Vec3i(3,0,0)),cells);
    }

    @Test void repeatSurvivesSaveAndCopyAndCountCanBeWired() {
        var g = repeatOf(1);
        var count = g.add(Op.NUMBER,"Count"); count.value = 3;
        named(g,"Repeat").wire("count",count);
        var saved = AssemblyGraph.JSON.fromJson(AssemblyGraph.JSON.toJson(g),AssemblyGraph.class);
        assertEquals(3,eval(saved).geometry(g.output).blocks.size());
        assertEquals(3,eval(g.copy()).geometry(g.output).blocks.size());
    }

    @Test void zeroIterationsMakeNothingAndHugeCountsAreRefused() {
        var empty = repeatOf(0);
        assertTrue(eval(empty).geometry(empty.output).blocks.isEmpty());
        var huge = repeatOf(GraphEvaluator.MAX_ITERATIONS + 1);
        var e = assertThrows(IllegalArgumentException.class,()->eval(huge).geometry(huge.output));
        assertTrue(e.getMessage().contains("Repeat count"),e.getMessage());
    }

    @Test void feedbackPassesEachResultIntoTheNextIteration() {
        var g = repeatOf(3);
        var repeat = named(g,"Repeat");
        repeat.feedback = true;
        // Body: merge the incoming geometry with a copy moved one block up -> a column that doubles each pass.
        var body = repeat.assembly;
        var input = body.nodes.stream().filter(n->n.op==Op.GEOMETRY_INPUT).findFirst().orElseThrow();
        var up = body.add(Op.TRANSFORM,"Up").wire("geometry",input);
        var height = body.add(Op.BOUNDS,"Size").wire("geometry",input);
        var h = body.add(Op.COMPONENT,"Height").wire("vector",height);
        var offset = body.add(Op.VECTOR,"Offset").wire("y",h); offset.vector = Vec3d.ZERO;
        up.wire("offset",offset);
        var merge = body.add(Op.MERGE,"Stack").wire("upper",up).wire("lower",input);
        body.find(body.output).wire("geometry",merge);
        assertEquals(8,eval(g).geometry(g.output).blocks.size(),"1 -> 2 -> 4 -> 8");
        repeat.count = 0;
        assertEquals(1,eval(g).geometry(g.output).blocks.size(),"no iterations pass the input through");
    }

    @Test void loopsShareTheEvaluationBudget() {
        var g = new AssemblyGraph();
        var shape = g.add(Op.SHAPE,"Big"); shape.vector = new Vec3d(64,64,64);
        var repeat = g.add(Op.REPEAT,"Repeat");
        repeat.wire(socketNamed(repeat,"Geometry"),shape);
        repeat.count = 200;
        g.output = g.add(Op.OUTPUT,"Output").wire("geometry",repeat).id;
        var e = assertThrows(IllegalArgumentException.class,()->eval(g).geometry(g.output));
        assertTrue(e.getMessage().contains("budget"),e.getMessage());
    }

    @Test void cancelledEvaluationStops() {
        var g = repeatOf(50);
        var evaluator = eval(g);
        evaluator.cancelWhen(()->true);
        assertThrows(CancellationException.class,()->evaluator.geometry(g.output));
    }

    @Test void repeatIsNotUngroupedAndLosingTheIndexPortKeepsTheGraphValid() {
        var g = repeatOf(2);
        var repeat = named(g,"Repeat");
        assertThrows(IllegalArgumentException.class,()->GraphEdits.ungroup(g,repeat));
        repeat.assembly.nodes.removeIf(n->n.id.equals(repeat.loopIndex));
        repeat.assembly.nodes.forEach(n->n.inputs.values().removeIf(w->repeat.assembly.nodes.stream().noneMatch(o->o.id.equals(sourceId(w)))));
        g.validate();
        assertNull(repeat.loopIndex);
        assertEquals(1,eval(g).geometry(g.output).blocks.size(),"both passes land on the same cell");
    }

    @Test void randomIsDeterministicInRangeAndVariesBySeed() {
        var g = new AssemblyGraph();
        var r = g.add(Op.RANDOM,"Random"); r.mathA = 2; r.value = 5;
        g.output = g.add(Op.OUTPUT,"Output").wire("geometry",g.add(Op.BLOCK,"Block")).id;
        Set<Double> seen = new HashSet<>();
        for (int seed = 0; seed < 200; seed++) {
            r.seed = seed;
            double a = (Double)eval(g).evaluate(r.id), b = (Double)eval(g).evaluate(r.id);
            assertEquals(a,b);
            assertTrue(a >= 2 && a < 5,"in range: "+a);
            seen.add(a);
        }
        assertTrue(seen.size() > 190,"seeds give different values");
        r.randomInteger = true;
        Set<Double> ints = new TreeSet<>();
        for (int seed = 0; seed < 200; seed++) { r.seed = seed; ints.add((Double)eval(g).evaluate(r.id)); }
        assertEquals(Set.of(2.0,3.0,4.0,5.0),ints,"whole numbers, both ends included");
    }

    @Test void randomSeededByIndexScattersRepeatIterations() {
        var g = repeatOf(6);
        var body = named(g,"Repeat").assembly;
        var index = body.find(named(g,"Repeat").loopIndex);
        var random = body.add(Op.RANDOM,"Height").wire("seed",index); random.mathA = 0; random.value = 10; random.randomInteger = true;
        var lift = body.add(Op.VECTOR,"Lift").wire("y",random).wire("x",index);
        var move = named(body,"Move").wire("offset",lift);
        assertNotNull(move);
        var cells = eval(g).geometry(g.output).blocks.keySet();
        assertEquals(6,cells.size());
        assertEquals(Set.of(0,1,2,3,4,5),cells.stream().map(Vec3i::x).collect(Collectors.toSet()));
        assertTrue(cells.stream().map(Vec3i::y).distinct().count() > 1,"heights differ per iteration");
        g.validate();
    }

    @Test void randomDriverPicksUpTheNodesDefaults() {
        var g = new AssemblyGraph();
        var r = g.add(Op.RANDOM,"Random"); r.mathA = -3; r.value = 7; r.seed = 11;
        assertEquals(-3,GraphEdits.drive(g,r,"min").value);
        assertEquals(7,GraphEdits.drive(g,r,"max").value);
        assertEquals(11,GraphEdits.drive(g,r,"seed").value);
        var repeat = g.add(Op.REPEAT,"Repeat"); repeat.count = 5;
        assertEquals(5,GraphEdits.drive(g,repeat,"count").value);
    }
}
