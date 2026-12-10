package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.GraphEvaluator.Cell;
import dev.vitruvius.editor.workbench.GraphEvaluator.Geometry;
import org.junit.jupiter.api.Test;
import java.util.*;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static org.junit.jupiter.api.Assertions.*;

/** Mask node (pick faces by block and orientation) and Scatter's minimum spacing. */
class BlockMaskTest {
    private static List<Vec3i> points(Object locations) { return ((GraphEvaluator.Locations) locations).points(); }

    @Test void patternsMatchIdsWildcardsAndStateProperties() {
        var mask = BlockMask.parse("dirt, *_log[axis=y]  minecraft:oak_stairs[facing=north, half=top]");
        assertTrue(mask.matches("minecraft:dirt"));
        assertFalse(mask.matches("minecraft:coarse_dirt"));
        assertTrue(mask.matches("minecraft:spruce_log[axis=y]"));
        assertFalse(mask.matches("minecraft:spruce_log[axis=x]"));
        assertFalse(mask.matches("minecraft:spruce_log"));
        assertTrue(mask.matches("minecraft:oak_stairs[facing=north,half=top,shape=straight,waterlogged=false]"));
        assertFalse(mask.matches("minecraft:oak_stairs[facing=north,half=bottom,shape=straight,waterlogged=false]"));
        assertTrue(BlockMask.parse("").matches("minecraft:stone"));
        assertTrue(BlockMask.parse("*dirt").matches("minecraft:coarse_dirt"));
        assertTrue(BlockMask.air("minecraft:cave_air"));
    }

    /** A 5x5 dirt floor with a stone pillar on one corner and a dirt block hanging 3 above another. */
    private static AssemblyGraph field(Geometry[] holder) {
        var g = new AssemblyGraph();
        var ground = new Geometry();
        for (int x = 0; x < 5; x++) for (int z = 0; z < 5; z++) ground.put(new Vec3i(x,0,z), new Cell("minecraft:dirt", null));
        ground.put(new Vec3i(0,0,0), new Cell("minecraft:grass_block[snowy=false]", null));
        ground.put(new Vec3i(4,1,4), new Cell("minecraft:stone", null));
        ground.put(new Vec3i(2,4,2), new Cell("minecraft:dirt", null));
        ground.put(new Vec3i(1,1,1), new Cell("minecraft:air", null));       // air never blocks a face
        holder[0] = ground;
        var source = g.add(Op.SOURCE, "Ground"); source.path = "ground";
        var mask = g.add(Op.MASK, "Mask").wire("geometry", source);
        mask.pattern = "dirt";
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", source).id;
        return g;
    }

    @Test void maskPicksExposedFacesOfMatchingBlocksWithClearance() {
        Geometry[] ground = new Geometry[1];
        var g = field(ground);
        var mask = g.nodes.stream().filter(n -> n.op == Op.MASK).findFirst().orElseThrow();
        GraphEvaluator.Sources sources = path -> ground[0];

        // Clearance 1: every dirt top that is uncovered. 25 floor cells - grass corner - stone-covered corner + the hanging block.
        var up = points(new GraphEvaluator(g, sources).evaluate(mask.id));
        assertEquals(24, up.size());
        assertTrue(up.contains(new Vec3i(2,1,2)));                       // under the hanging block, but one cell is free
        assertFalse(up.contains(new Vec3i(0,1,0)));                      // grass, not dirt
        assertFalse(up.contains(new Vec3i(4,1,4)));                      // stone sits there
        assertTrue(up.contains(new Vec3i(1,1,1)));                       // air sits there: still free
        assertTrue(up.contains(new Vec3i(2,5,2)));

        // Clearance 4: the floor cell under the hanging block (3 free cells, then dirt) drops out.
        mask.value = 4;
        var tall = points(new GraphEvaluator(g, sources).evaluate(mask.id));
        assertEquals(23, tall.size());
        assertFalse(tall.contains(new Vec3i(2,1,2)));

        // Orientation: downward faces of dirt are only the hanging block's underside (the floor sits on nothing in this geometry, so it counts too).
        mask.value = 1;
        mask.faces = BlockMask.Face.DOWN.bit();
        var down = points(new GraphEvaluator(g, sources).evaluate(mask.id));
        assertTrue(down.contains(new Vec3i(2,3,2)));
        assertTrue(down.stream().allMatch(p -> p.y() == -1 || p.equals(new Vec3i(2,3,2))));

        // Exclude: every block but dirt (grass and stone) facing up.
        mask.faces = BlockMask.Face.UP.bit();
        mask.invertMask = true;
        var others = points(new GraphEvaluator(g, sources).evaluate(mask.id));
        assertEquals(Set.of(new Vec3i(0,1,0), new Vec3i(4,2,4)), new HashSet<>(others));
    }

    @Test void scatterKeepsPointsApartAndRoundTrips() {
        var g = new AssemblyGraph();
        var floor = g.add(Op.SHAPE, "Floor");
        floor.vector = new Vec3d(40, 1, 40);
        floor.block = "minecraft:dirt"; floor.fill = "minecraft:dirt";
        var mask = g.add(Op.MASK, "Mask").wire("geometry", floor);
        mask.pattern = "dirt";
        var scatter = g.add(Op.SCATTER, "Saplings").wire("surface", mask);
        scatter.count = 1000; scatter.seed = 7; scatter.value = 8;
        var sapling = g.add(Op.BLOCK, "Sapling"); sapling.block = "minecraft:oak_sapling";
        var placed = g.add(Op.INSTANCE, "Place").wire("asset", sapling).wire("points", scatter);
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", placed).id;
        var loaded = AssemblyGraph.JSON.fromJson(AssemblyGraph.JSON.toJson(g), AssemblyGraph.class);
        List<Vec3i> picked = points(new GraphEvaluator(loaded, path -> null).evaluate(scatter.id));
        assertTrue(picked.size() > 10 && picked.size() < 40, "a 40x40 floor fits a few dozen points 8 apart: " + picked.size());
        for (Vec3i a : picked) for (Vec3i b : picked) if (a != b) {
            double dx = a.x() - b.x(), dz = a.z() - b.z();
            assertTrue(dx * dx + dz * dz >= 64, a + " and " + b + " are too close");
        }
        assertTrue(picked.stream().allMatch(p -> p.y() == 1));
        assertEquals(picked.size(), new GraphEvaluator(loaded, path -> null).geometry(placed.id).blocks.size());

        scatter.value = 1;                                              // old files: no spacing, plain count
        scatter.count = 5;
        assertEquals(5, points(new GraphEvaluator(g, path -> null).evaluate(scatter.id)).size());
    }
}
