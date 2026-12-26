package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static dev.vitruvius.editor.workbench.GraphEvaluator.*;
import static org.junit.jupiter.api.Assertions.*;

class IncrementalEvaluationTest {
    private static final Sources NO_SOURCES = path -> { throw new IllegalArgumentException("Missing source " + path); };

    /** A cached run, the way the preview runs it: on a fresh copy of the graph each time. */
    private static GraphEvaluator run(AssemblyGraph g, EvaluationCache cache) {
        var evaluator = new GraphEvaluator(g.copy(), NO_SOURCES).cached(cache);
        evaluator.geometry(g.output);
        cache.retain(g);
        return evaluator;
    }
    private static Geometry fresh(AssemblyGraph g) { return new GraphEvaluator(g.copy(), NO_SOURCES).geometry(g.output); }
    private static Geometry cachedResult(AssemblyGraph g, EvaluationCache cache) {
        var result = new GraphEvaluator(g.copy(), NO_SOURCES).cached(cache).geometry(g.output);
        cache.retain(g);
        return result;
    }
    private static Set<String> names(AssemblyGraph g, GraphEvaluator e) {
        Set<String> out = new TreeSet<>();
        for (String id : e.computed) out.add(g.find(id).name);
        return out;
    }
    private static Node named(AssemblyGraph g, String name) {
        return g.nodes.stream().filter(n -> n.name.equals(name)).findFirst().orElseThrow();
    }
    private static void assertSameGeometry(Geometry expected, Geometry actual) {
        assertEquals(expected.blocks, actual.blocks);
        assertEquals(expected.cuts, actual.cuts);
        assertEquals(expected.winners, actual.winners);
        assertEquals(expected.regions, actual.regions);
        assertEquals(expected.overlaps, actual.overlaps);
    }

    /** Two independent branches merged: Stone -> Lift, Wood -> Row, then Merge -> Output. */
    private static AssemblyGraph branches() {
        var g = new AssemblyGraph();
        var stone = g.add(Op.BLOCK, "Stone"); stone.block = "minecraft:stone";
        var lift = g.add(Op.TRANSFORM, "Lift").wire("geometry", stone); lift.vector = new Vec3d(0, 2, 0);
        var wood = g.add(Op.BLOCK, "Wood");
        var row = g.add(Op.ARRAY, "Row").wire("geometry", wood); row.vector = new Vec3d(1, 0, 0); row.count = 4;
        var merge = g.add(Op.MERGE, "Merge").wire("lower", row).wire("upper", lift);
        g.output = g.add(Op.OUTPUT, "Output").wire("geometry", merge).id;
        return g;
    }

    @Test void onlyTheEditedNodeAndWhatIsDownstreamRecompute() {
        var g = branches();
        var cache = new EvaluationCache();
        assertEquals(Set.of("Stone", "Lift", "Wood", "Row", "Merge", "Output"), names(g, run(g, cache)));

        named(g, "Lift").vector = new Vec3d(1, 0, 0);
        assertEquals(Set.of("Lift", "Merge", "Output"), names(g, run(g, cache)));
        assertSameGeometry(fresh(g), cachedResult(g, cache));

        named(g, "Wood").block = "minecraft:spruce_planks";
        assertEquals(Set.of("Wood", "Row", "Merge", "Output"), names(g, run(g, cache)));
        assertSameGeometry(fresh(g), cachedResult(g, cache));

        assertEquals(Set.of(), names(g, run(g, cache)));       // nothing changed: nothing runs
    }

    @Test void unchangedGraphGivesTheSameObjectAndLayoutChangesAreIgnored() {
        var g = branches();
        var cache = new EvaluationCache();
        Geometry first = cachedResult(g, cache);
        for (Node n : g.nodes) { n.canvasX += 40; n.canvasY -= 10; n.collapsed = !n.collapsed; }
        assertSame(first, cachedResult(g, cache));
    }

    @Test void equalValuesStopInvalidation() {
        var g = new AssemblyGraph();
        var a = g.add(Op.NUMBER, "A"); a.value = 2;
        var b = g.add(Op.NUMBER, "B"); b.value = 3;
        var sum = g.add(Op.ADD, "Sum").wire("a", a).wire("b", b);
        var step = g.add(Op.VECTOR, "Step").wire("x", sum);
        var block = g.add(Op.BLOCK, "Block");
        var row = g.add(Op.ARRAY, "Row").wire("geometry", block).wire("step", step);
        g.output = g.add(Op.OUTPUT, "Output").wire("geometry", row).id;
        var cache = new EvaluationCache();
        run(g, cache);
        a.value = 1; b.value = 4;                               // the sum is still 5
        assertEquals(Set.of("A", "B", "Sum"), names(g, run(g, cache)));
        b.value = 5;
        assertEquals(Set.of("B", "Sum", "Step", "Row", "Output"), names(g, run(g, cache)));
        assertSameGeometry(fresh(g), cachedResult(g, cache));
    }

    @Test void renamingTheUpperInputOfAMergeUpdatesItsWinners() {
        var g = new AssemblyGraph();
        var lower = g.add(Op.BLOCK, "Floor");
        var upper = g.add(Op.BLOCK, "Lamp"); upper.block = "minecraft:glowstone";
        var merge = g.add(Op.MERGE, "Merge").wire("lower", lower).wire("upper", upper);
        g.output = g.add(Op.OUTPUT, "Output").wire("geometry", merge).id;
        var cache = new EvaluationCache();
        assertEquals("Lamp", cachedResult(g, cache).winners.get(Vec3i.ZERO));
        upper.name = "Torch";
        assertEquals("Torch", cachedResult(g, cache).winners.get(Vec3i.ZERO));
    }

    @Test void rewiringAndDeletingNodesInvalidateAndForget() {
        var g = branches();
        var cache = new EvaluationCache();
        run(g, cache);
        named(g, "Merge").wire("upper", named(g, "Stone"));
        assertEquals(Set.of("Merge", "Output"), names(g, run(g, cache)));
        assertSameGeometry(fresh(g), cachedResult(g, cache));
        GraphEdits.remove(g, List.of(named(g, "Lift")));
        run(g, cache);
        assertEquals(g.nodes.size(), cache.size());
    }

    @Test void groupsRecomputeOnlyWhenTheirInputsOrContentsChange() {
        var g = AssemblyGraph.shelf();
        var cache = new EvaluationCache();
        run(g, cache);

        named(g, "Paint").edits.add(new Stroke(new Vec3i(0, 9, 0), "minecraft:stone"));
        assertEquals(Set.of("Paint", "Assembly Output"), names(g, run(g, cache)));

        named(g, "Payload").block = "minecraft:chest";
        var changed = run(g, cache);
        assertTrue(names(g, changed).containsAll(Set.of("Payload", "Shelf Row", "Rows")));
        assertSameGeometry(fresh(g), cachedResult(g, cache));

        named(named(g, "Shelf Row").assembly, "Shelf").count = 7;
        assertTrue(names(g, run(g, cache)).contains("Shelf Row"));
        assertSameGeometry(fresh(g), cachedResult(g, cache));
    }

    @Test void reusedResultsStillCountAgainstTheBudget() {
        var g = AssemblyGraph.shelf();
        var plain = new GraphEvaluator(g.copy(), NO_SOURCES);
        plain.geometry(g.output);
        var cache = new EvaluationCache();
        assertEquals(plain.work(), run(g, cache).work());
        named(g, "Paint").edits.add(new Stroke(new Vec3i(0, 9, 0), "minecraft:stone"));
        var edited = new GraphEvaluator(g.copy(), NO_SOURCES);
        edited.geometry(g.output);
        assertEquals(edited.work(), run(g, cache).work());
    }

    @Test void sourcesAreReusedOnlyWhileTheirStampHolds() {
        var g = new AssemblyGraph();
        var source = g.add(Op.SOURCE, "Tower"); source.path = "tower.litematic";
        var move = g.add(Op.TRANSFORM, "Move").wire("geometry", source);
        g.output = g.add(Op.OUTPUT, "Output").wire("geometry", move).id;
        AtomicInteger loads = new AtomicInteger();
        String[] stamp = {"v1"};
        Sources sources = new Sources() {
            @Override public Geometry load(String path) {
                loads.incrementAndGet();
                var geometry = new Geometry();
                geometry.put(Vec3i.ZERO, new Cell("minecraft:" + stamp[0], null));
                return geometry;
            }
            @Override public Object stamp(String path) { return stamp[0]; }
        };
        var cache = new EvaluationCache();
        new GraphEvaluator(g.copy(), sources).cached(cache).geometry(g.output);
        new GraphEvaluator(g.copy(), sources).cached(cache).geometry(g.output);
        assertEquals(1, loads.get());
        stamp[0] = "v2";
        var result = new GraphEvaluator(g.copy(), sources).cached(cache).geometry(g.output);
        assertEquals(2, loads.get());
        assertEquals("minecraft:v2", result.blocks.get(Vec3i.ZERO).state());
    }

    @Test void cancellingStopsTheRunAndKeepsWhatFinished() {
        var g = branches();
        var cache = new EvaluationCache();
        String lift = named(g, "Lift").id;
        // Cancel once the stone branch has finished, as an edit arriving mid run would.
        var first = new GraphEvaluator(g.copy(), NO_SOURCES).cached(cache).cancelWhen(() -> cache.entries.containsKey(lift));
        assertThrows(CancellationException.class, () -> first.geometry(g.output));
        assertFalse(cache.entries.containsKey(g.output));
        assertTrue(cache.entries.containsKey(named(g, "Stone").id));

        var second = run(g, cache);
        assertFalse(names(g, second).contains("Stone"));
        assertTrue(names(g, second).contains("Output"));
        assertSameGeometry(fresh(g), cachedResult(g, cache));
    }

    @Test void cancellingStopsALargeShapePartWay() {
        var g = new AssemblyGraph();
        var shape = g.add(Op.SHAPE, "Big"); shape.vector = new Vec3d(90, 90, 90);
        g.output = g.add(Op.OUTPUT, "Output").wire("geometry", shape).id;
        AtomicInteger checks = new AtomicInteger();
        var evaluator = new GraphEvaluator(g, NO_SOURCES).cancelWhen(() -> checks.incrementAndGet() > 3);
        assertThrows(CancellationException.class, () -> evaluator.geometry(g.output));
        assertThrows(CancellationException.class,
                () -> new GraphEvaluator(g, NO_SOURCES).cancelWhen(() -> true).geometry(g.output));
    }

    @Test void errorsAreNotCachedAndRecoverOnceFixed() {
        var g = new AssemblyGraph();
        var zero = g.add(Op.NUMBER, "Zero"); zero.value = 0;
        var divide = g.add(Op.DIVIDE, "Divide").wire("b", zero);
        var step = g.add(Op.VECTOR, "Step").wire("x", divide);
        var row = g.add(Op.ARRAY, "Row").wire("geometry", g.add(Op.BLOCK, "Block")).wire("step", step);
        g.output = g.add(Op.OUTPUT, "Output").wire("geometry", row).id;
        var cache = new EvaluationCache();
        assertThrows(IllegalArgumentException.class, () -> new GraphEvaluator(g.copy(), NO_SOURCES).cached(cache).geometry(g.output));
        zero.value = 2;
        assertSameGeometry(fresh(g), cachedResult(g, cache));
    }

    @Test void followedReferencesInvalidateTheirHolder() {
        var g = new AssemblyGraph();
        var rows = g.add(Op.ARRAY, "Rows").wire("geometry", g.add(Op.BLOCK, "Block"));
        rows.count = 4; rows.vector = new Vec3d(1, 0, 0);
        var cols = g.add(Op.ARRAY, "Cols").wire("geometry", g.add(Op.BLOCK, "Post"));
        cols.vector = new Vec3d(0, 0, 1);
        cols.refs.put("count", NodeRefs.relative(List.of(), List.of(), rows.id, "count"));
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", cols).id;
        var cache = new EvaluationCache();
        assertEquals(4, cachedResult(g, cache).blocks.size());
        rows.count = 3;                                         // Cols reads this setting by reference only
        assertEquals(3, cachedResult(g, cache).blocks.size());

        // Grouped, the reference climbs out of the group: the group must not reuse its old result
        GraphEdits.group(g, List.of(cols));
        assertTrue(cols.refs.get("count").startsWith("../"), cols.refs.get("count"));
        assertEquals(3, cachedResult(g, cache).blocks.size());
        rows.count = 2;
        assertSameGeometry(fresh(g), cachedResult(g, cache));
        assertEquals(2, cachedResult(g, cache).blocks.size());
    }

    @Test void groupInputsReferencingTheParentFollowIt() {
        var g = new AssemblyGraph();
        var size = g.add(Op.NUMBER, "Size"); size.value = 5;
        var group = g.add(Op.ASSEMBLY, "Group");
        var sub = group.assembly;
        var count = sub.add(Op.NUMBER_INPUT, "Count");
        count.refs.put(NodeRefs.VALUE, "../" + size.id + "/value");
        var arr = sub.add(Op.ARRAY, "Arr").wire("geometry", sub.add(Op.BLOCK, "B")).wire("count", count);
        arr.vector = new Vec3d(1, 0, 0);
        sub.find(sub.output).wire("geometry", arr);
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", group).id;
        var cache = new EvaluationCache();
        assertEquals(5, cachedResult(g, cache).blocks.size());
        size.value = 7;
        assertEquals(7, cachedResult(g, cache).blocks.size());
    }

    @Test void variadicMergeInvalidatesOnlyAffectedBranchesAndPrecedenceChanges() {
        var g = new AssemblyGraph();
        var a = g.add(Op.BLOCK, "Layer A"); a.block = "minecraft:stone";
        var b = g.add(Op.BLOCK, "Layer B"); b.block = "minecraft:oak_planks";
        var c = g.add(Op.BLOCK, "Layer C"); c.block = "minecraft:gold_block";
        var d = g.add(Op.BLOCK, "Layer D"); d.block = "minecraft:glass";
        var liftD = g.add(Op.TRANSFORM, "Lift D").wire("geometry", d); liftD.vector = new Vec3d(1, 0, 0);
        var merge = g.add(Op.MERGE, "Merge");
        GraphOps.wire(g, a, 0, merge, "in0");
        GraphOps.wire(g, b, 0, merge, "in1");
        GraphOps.wire(g, c, 0, merge, "in2");
        GraphOps.wire(g, liftD, 0, merge, "in3");
        g.output = g.add(Op.OUTPUT, "Output").wire("geometry", merge).id;

        var cache = new EvaluationCache();
        assertEquals(Set.of("Layer A", "Layer B", "Layer C", "Layer D", "Lift D", "Merge", "Output"), names(g, run(g, cache)));
        assertEquals(Set.of(), names(g, run(g, cache)));
        assertSameGeometry(fresh(g), cachedResult(g, cache));

        // Edit one branch: only that branch + Merge + Output recompute
        b.block = "minecraft:spruce_planks";
        assertEquals(Set.of("Layer B", "Merge", "Output"), names(g, run(g, cache)));
        assertSameGeometry(fresh(g), cachedResult(g, cache));

        // Reorder in1 <-> in2: upstream branches stay cached, Merge + Output recompute with new precedence
        assertTrue(MergeInputs.moveInput(merge, 1, 1));
        assertEquals(Set.of("Merge", "Output"), names(g, run(g, cache)));
        var reordered = cachedResult(g, cache);
        assertSameGeometry(fresh(g), reordered);
        assertEquals("minecraft:spruce_planks", reordered.blocks.get(Vec3i.ZERO).state());
        assertEquals("Layer B", reordered.winners.get(Vec3i.ZERO));

        // Add a 5th input at higher precedence: only new branch + Merge + Output recompute
        var e = g.add(Op.BLOCK, "Layer E"); e.block = "minecraft:diamond_block";
        GraphOps.wire(g, e, 0, merge, null);
        assertEquals(5, merge.mergeInputs);
        assertEquals(Set.of("Layer E", "Merge", "Output"), names(g, run(g, cache)));
        var withE = cachedResult(g, cache);
        assertSameGeometry(fresh(g), withE);
        assertEquals("minecraft:diamond_block", withE.blocks.get(Vec3i.ZERO).state());
        assertEquals("Layer E", withE.winners.get(Vec3i.ZERO));

        // Rename an input branch: winner updates cleanly
        e.name = "Top Cap";
        assertEquals(Set.of("Top Cap", "Merge", "Output"), names(g, run(g, cache)));
        assertEquals("Top Cap", cachedResult(g, cache).winners.get(Vec3i.ZERO));

        // Remove last input and delete E: Merge + Output recompute and cache drops E
        assertTrue(MergeInputs.removeLastInput(merge));
        GraphEdits.remove(g, List.of(e));
        assertEquals(Set.of("Merge", "Output"), names(g, run(g, cache)));
        assertSameGeometry(fresh(g), cachedResult(g, cache));
        assertEquals(g.nodes.size(), cache.size());

        // Wire mask + toggle invertMask
        var mask = g.add(Op.BLOCK, "Mask");
        GraphOps.wire(g, mask, 0, merge, "mask");
        assertEquals(Set.of("Mask", "Merge", "Output"), names(g, run(g, cache)));
        assertSameGeometry(fresh(g), cachedResult(g, cache));
        merge.invertMask = true;
        assertEquals(Set.of("Merge", "Output"), names(g, run(g, cache)));
        assertSameGeometry(fresh(g), cachedResult(g, cache));
    }
}
