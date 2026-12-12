package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Vec3i;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import java.util.*;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static dev.vitruvius.editor.workbench.GraphEvaluator.*;
import static org.junit.jupiter.api.Assertions.*;

/** The Transform node's scale and pivot, and the maths its viewport handle uses. */
class TransformScalePivotTest {
    private static final Cell STONE = new Cell("minecraft:stone", null);

    private static AssemblyGraph graph(Node[] transform) {
        var g = new AssemblyGraph();
        var source = g.add(Op.SOURCE, "Source");
        transform[0] = g.add(Op.TRANSFORM, "Xform").wire("geometry", source);
        g.output = g.add(Op.OUTPUT, "Output").wire("geometry", transform[0]).id;
        return g;
    }

    private static Geometry run(AssemblyGraph g, Geometry input) {
        return new GraphEvaluator(g.copy(), path -> input).geometry(g.output);
    }

    private static Geometry blocks(Vec3i... at) {
        var g = new Geometry();
        for (Vec3i p : at) g.put(p, STONE);
        return g;
    }

    @Test void olderFilesKeepScaleOneAndPivotZero() {
        Node[] t = new Node[1];
        var g = graph(t);
        var json = AssemblyGraph.JSON.toJsonTree(g).getAsJsonObject();
        for (var n : json.getAsJsonArray("nodes")) { n.getAsJsonObject().remove("scale"); n.getAsJsonObject().remove("pivot"); }
        var legacy = AssemblyGraph.JSON.fromJson(json, AssemblyGraph.class);
        var xform = legacy.nodes.stream().filter(n -> n.op == Op.TRANSFORM).findFirst().orElseThrow();
        assertEquals(Vec3d.ONE, xform.scale);
        assertEquals(Vec3d.ZERO, xform.pivot);
        assertEquals(Set.of(new Vec3i(2, 0, 0)), run(legacy, blocks(new Vec3i(2, 0, 0))).blocks.keySet());
    }

    @Test void scaleGrowsEachBlockAboutThePivotBlock() {
        Node[] t = new Node[1];
        var g = graph(t);
        t[0].scale = new Vec3d(3, 1, 2);
        var out = run(g, blocks(Vec3i.ZERO, new Vec3i(1, 0, 0)));
        // x: the pivot block 0 becomes -1..1, block 1 becomes 2..4; z: factor 2 starts at the block itself
        Set<Vec3i> expected = new HashSet<>();
        for (int x = -1; x <= 4; x++) for (int z = 0; z <= 1; z++) expected.add(new Vec3i(x, 0, z));
        assertEquals(expected, out.blocks.keySet());
    }

    @Test void scaleMovesCutsGroupsAndRegionsToo() {
        Node[] t = new Node[1];
        var g = graph(t);
        t[0].scale = new Vec3d(2, 2, 2);
        var input = blocks(Vec3i.ZERO);
        input.erase(new Vec3i(5, 0, 0));
        input.groups.put("g", new LinkedHashSet<>(List.of(Vec3i.ZERO)));
        input.regions.add(new Region(new JsonObject(), new Box(Vec3i.ZERO, new Vec3i(2, 1, 1))));
        var out = run(g, input);
        assertEquals(8, out.blocks.size());
        assertTrue(out.cuts.containsAll(List.of(new Vec3i(10, 0, 0), new Vec3i(11, 1, 1))));
        assertEquals(8, out.groups.get("g").size());
        assertEquals(new Box(Vec3i.ZERO, new Vec3i(4, 2, 2)), out.regions.getFirst().box());
    }

    @Test void rotationGoesAboutThePivot() {
        Node[] t = new Node[1];
        var g = graph(t);
        t[0].pivot = new Vec3d(10, 0, 10);
        t[0].turns = 1;                                              // a clockwise quarter turn seen from above
        var out = run(g, blocks(new Vec3i(10, 0, 10), new Vec3i(11, 0, 10)));
        assertEquals(Set.of(new Vec3i(10, 0, 10), new Vec3i(10, 0, 11)), out.blocks.keySet());
    }

    @Test void evaluatorMatchesTheHandlesMathsForEveryRotationScaleAndPivot() {
        Random random = new Random(7);
        for (int i = 0; i < 200; i++) {
            Node[] t = new Node[1];
            var g = graph(t);
            t[0].turnsX = random.nextInt(4); t[0].turns = random.nextInt(4); t[0].turnsZ = random.nextInt(4);
            t[0].scale = new Vec3d(1 + random.nextInt(3), 1 + random.nextInt(3), 1 + random.nextInt(3));
            t[0].pivot = new Vec3d(random.nextInt(9) - 4, random.nextInt(9) - 4, random.nextInt(9) - 4);
            t[0].vector = new Vec3d(random.nextInt(9) - 4, random.nextInt(9) - 4, random.nextInt(9) - 4);
            Vec3i p = new Vec3i(random.nextInt(9) - 4, random.nextInt(9) - 4, random.nextInt(9) - 4);
            var out = run(g, blocks(p));
            var x = xform(t[0]);
            Box b = out.bounds();
            Vec3i s = x.scale();
            Vec3i size = x.rotation().apply(s);
            assertEquals(new Vec3i(Math.abs(size.x()), Math.abs(size.y()), Math.abs(size.z())), b.size());
            // the block's lowest cell lands on a corner of the scaled box
            assertTrue(out.blocks.containsKey(TransformMath.apply(x, p)));
        }
    }

    @Test void movingThePivotKeepsTheResult() {
        Random random = new Random(11);
        for (int i = 0; i < 200; i++) {
            Node[] t = new Node[1];
            var g = graph(t);
            t[0].turnsX = random.nextInt(4); t[0].turns = random.nextInt(4); t[0].turnsZ = random.nextInt(4);
            t[0].scale = new Vec3d(1 + random.nextInt(3), 1 + random.nextInt(3), 1 + random.nextInt(3));
            t[0].pivot = new Vec3d(random.nextInt(9) - 4, 0, random.nextInt(9) - 4);
            t[0].vector = new Vec3d(random.nextInt(9) - 4, random.nextInt(9) - 4, 0);
            var input = blocks(new Vec3i(0, 0, 0), new Vec3i(3, 1, 0), new Vec3i(1, 2, 5));
            var before = run(g, input).blocks.keySet();
            Vec3i d = new Vec3i(random.nextInt(9) - 4, random.nextInt(9) - 4, random.nextInt(9) - 4);
            var moved = TransformMath.movePivot(xform(t[0]), d);
            t[0].pivot = Vec3d.of(moved.pivot());
            t[0].vector = Vec3d.of(moved.offset());
            assertEquals(before, run(g, input).blocks.keySet());
            assertEquals(xform(t[0]).handle(), moved.handle());
        }
    }

    @Test void centrePivotPutsTheHandleOnTheTargetAtScaleOne() {
        var t = new TransformMath.Xform(new Vec3i(3, 0, -2), new GridRotation(0, 1, 0), new Vec3i(1, 1, 1), Vec3i.ZERO);
        var centred = TransformMath.pivotAt(t, new Vec3i(20, 4, 7));
        assertEquals(new Vec3i(20, 4, 7), centred.handle());
        for (Vec3i p : List.of(Vec3i.ZERO, new Vec3i(5, 1, 2), new Vec3i(-3, 7, 1)))
            assertEquals(TransformMath.apply(t, p), TransformMath.apply(centred, p));
    }

    @Test void worldQuarterTurnsComposeAndInvert() {
        for (int x = 0; x < 4; x++) for (int y = 0; y < 4; y++) for (int z = 0; z < 4; z++) {
            var r = new GridRotation(x, y, z);
            for (Vec3i e : List.of(new Vec3i(1, 0, 0), new Vec3i(0, 1, 0), new Vec3i(0, 0, 1)))
                assertEquals(e, r.inverse().apply(r.apply(e)));
            for (int axis = 0; axis < 3; axis++) {
                var turned = r.thenTurn(axis, 1);
                var back = turned.thenTurn(axis, -1);
                for (Vec3i e : List.of(new Vec3i(1, 0, 0), new Vec3i(0, 1, 0), new Vec3i(0, 0, 1)))
                    assertEquals(r.apply(e), back.apply(e));
                for (Vec3i e : List.of(new Vec3i(1, 0, 0), new Vec3i(0, 1, 0), new Vec3i(0, 0, 1)))
                    if (r.apply(e).get(axis) != 0) assertEquals(r.apply(e), turned.apply(e), "the turn's own axis stays put");
            }
        }
        // a right-handed quarter turn about Y takes +X to -Z (anticlockwise seen from above)
        assertEquals(new Vec3i(0, 0, -1), GridRotation.NONE.thenTurn(1, 1).apply(new Vec3i(1, 0, 0)));
        assertEquals(new GridRotation(0, 2, 0), GridRotation.NONE.thenTurn(1, 2), "the fewest turns");
    }

    private static TransformMath.Xform xform(Node n) {
        return new TransformMath.Xform(n.vector.toVec3i(), new GridRotation(n.turnsX, n.turns, n.turnsZ),
                GraphEvaluator.scaleFactors(n.scale), n.pivot.toVec3i());
    }
}
