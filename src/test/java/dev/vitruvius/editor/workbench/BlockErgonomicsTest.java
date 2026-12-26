package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.shape.mc.BlockParsing;
import net.minecraft.SharedConstants;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.block.state.properties.StairsShape;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.*;

import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static org.junit.jupiter.api.Assertions.*;

/** Tests for Track A: REPLACE defaults/warnings, completeChests, SET_PROPERTY, and STAIR_FLIGHT. */
class BlockErgonomicsTest {
    @BeforeAll static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static final GraphEvaluator.Sources HEADLESS = path -> { throw new IllegalArgumentException("Missing source " + path); };

    private static GraphEvaluator.Geometry evalMc(AssemblyGraph g) {
        return new GraphEvaluator(g.copy(), new WorkbenchFiles(Path.of("."))).geometry(g.output);
    }

    private static GraphEvaluator.Geometry evalHeadless(AssemblyGraph g) {
        return new GraphEvaluator(g.copy(), HEADLESS).geometry(g.output);
    }

    private static BlockState at(GraphEvaluator.Geometry geo, Vec3i pos) {
        var cell = geo.blocks.get(pos);
        assertNotNull(cell, "Missing block at " + pos);
        return BlockParsing.parse(cell.state());
    }

    // ------------------------------------------------------------------ 1. REPLACE default 100% & keepProperties warning

    @Test void replacePreservesLegacyExplicitPercentInLasmAndRoundTripsScript() throws Exception {
        String legacyLasm = """
                {
                  "format": 2,
                  "name": "LegacyReplace",
                  "nodes": [],
                  "graph": {
                    "version": 1,
                    "output": "out",
                    "nodes": [
                      {"id":"b","op":"BLOCK","name":"B","block":"minecraft:stone_bricks","vector":{"x":0,"y":0,"z":0},"inputs":{},"edits":[]},
                      {"id":"a","op":"ARRAY","name":"Row","block":"minecraft:oak_planks","vector":{"x":1,"y":0,"z":0},"count":100,"inputs":{"geometry":"b"},"edits":[]},
                      {"id":"r","op":"REPLACE","name":"Weather","match":"minecraft:stone_bricks","block":"minecraft:mossy_stone_bricks","value":30,"keepProperties":true,"vector":{"x":0,"y":0,"z":0},"inputs":{"geometry":"a"},"edits":[]},
                      {"id":"out","op":"OUTPUT","name":"Out","block":"minecraft:oak_planks","vector":{"x":0,"y":0,"z":0},"inputs":{"geometry":"r"},"edits":[]}
                    ]
                  }
                }
                """;
        var lasm = AssemblyIo.fromJson(legacyLasm);
        assertEquals(30.0, lasm.graph.find("r").value);
        long mossy = evalMc(lasm.graph).blocks.values().stream()
                .filter(c -> c.state().equals("minecraft:mossy_stone_bricks")).count();
        assertTrue(mossy > 10 && mossy < 55, "explicit 30% preserved: " + mossy);

        var defaultGraph = new AssemblyGraph();
        var b = defaultGraph.add(Op.BLOCK, "B");
        var r = defaultGraph.add(Op.REPLACE, "R").wire("geometry", b);
        defaultGraph.output = defaultGraph.add(Op.OUTPUT, "Out").wire("geometry", r).id;
        String dumpedDefault = GraphScript.dump(defaultGraph);
        assertFalse(dumpedDefault.contains("percent="), "default 100% is omitted from dump:\n" + dumpedDefault);

        String dumped30 = GraphScript.dump(lasm.graph);
        assertTrue(dumped30.contains("percent=30"), dumped30);
    }

    @Test void replaceWithoutBracketsEmitsNoKeepPropertiesWarning() {
        var g = new AssemblyGraph();
        var stair = g.add(Op.BLOCK, "Stair");
        stair.block = "minecraft:oak_stairs[facing=east,half=top]";
        var replace = g.add(Op.REPLACE, "Swap").wire("geometry", stair);
        replace.match = "minecraft:oak_stairs";
        replace.block = "minecraft:spruce_stairs";
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", replace).id;

        var geo = evalMc(g);
        assertTrue(geo.notes.diagnostics.isEmpty());
        BlockState out = at(geo, Vec3i.ZERO);
        assertEquals(Direction.EAST, out.getValue(StairBlock.FACING));
        assertEquals(Half.TOP, out.getValue(StairBlock.HALF));
    }

    // ------------------------------------------------------------------ 2. completeChests

    @Test void completeChestsDefaultsFalseForBackwardsCompatibility() {
        var g = new AssemblyGraph();
        var chest = g.add(Op.BLOCK, "Chest");
        chest.block = "minecraft:chest[facing=north]";
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", chest).id;

        assertFalse(chest.completeChests);
        var geo = evalMc(g);
        assertEquals(1, geo.blocks.size());
        assertEquals(ChestType.SINGLE, at(geo, Vec3i.ZERO).getValue(ChestBlock.TYPE));

        // BlockParts.companion must return null for SINGLE so BlockModelIcon keeps single-chest previews.
        assertNull(BlockParts.companion(BlockParsing.parse("minecraft:chest")));
    }

    @Test void completeChestsPairsAllFourFacingsAndTrappedAndCopperChests() {
        Map<Direction, Vec3i> leftCompanionOffsets = Map.of(
                Direction.NORTH, new Vec3i(1, 0, 0),
                Direction.EAST, new Vec3i(0, 0, 1),
                Direction.SOUTH, new Vec3i(-1, 0, 0),
                Direction.WEST, new Vec3i(0, 0, -1)
        );
        for (String id : List.of("minecraft:chest", "minecraft:trapped_chest", "minecraft:copper_chest")) {
            for (var entry : leftCompanionOffsets.entrySet()) {
                Direction dir = entry.getKey();
                Vec3i expectedOffset = entry.getValue();

                var g = new AssemblyGraph();
                var chest = g.add(Op.BLOCK, "Chest");
                chest.block = id + "[facing=" + dir.getSerializedName() + ",waterlogged=true]";
                chest.completeChests = true;
                g.output = g.add(Op.OUTPUT, "Out").wire("geometry", chest).id;

                var geo = evalMc(g);
                assertEquals(2, geo.blocks.size(), id + " facing " + dir);

                BlockState origin = at(geo, Vec3i.ZERO);
                BlockState partner = at(geo, expectedOffset);
                assertEquals(dir, origin.getValue(ChestBlock.FACING));
                assertEquals(dir, partner.getValue(ChestBlock.FACING));
                assertEquals(ChestType.LEFT, origin.getValue(ChestBlock.TYPE));
                assertEquals(ChestType.RIGHT, partner.getValue(ChestBlock.TYPE));
                assertTrue(origin.getValue(ChestBlock.WATERLOGGED));
                assertTrue(partner.getValue(ChestBlock.WATERLOGGED));
                assertEquals(expectedOffset, BlockParts.companion(origin).offset());
            }
        }

        // Explicit type=right places the LEFT partner in the counter-clockwise direction (WEST for NORTH).
        var rightGraph = new AssemblyGraph();
        var rightChest = rightGraph.add(Op.BLOCK, "Right");
        rightChest.block = "minecraft:chest[facing=north,type=right]";
        rightChest.completeChests = true;
        rightGraph.output = rightGraph.add(Op.OUTPUT, "Out").wire("geometry", rightChest).id;
        var rightGeo = evalMc(rightGraph);
        assertEquals(2, rightGeo.blocks.size());
        assertEquals(ChestType.RIGHT, at(rightGeo, Vec3i.ZERO).getValue(ChestBlock.TYPE));
        assertEquals(ChestType.LEFT, at(rightGeo, new Vec3i(-1, 0, 0)).getValue(ChestBlock.TYPE));
    }

    @Test void completeChestRotatesCleanlyUnderTransform() {
        var g = new AssemblyGraph();
        var chest = g.add(Op.BLOCK, "Chest");
        chest.block = "minecraft:chest[facing=north]";
        chest.completeChests = true;
        var turn = g.add(Op.TRANSFORM, "Turn").wire("geometry", chest);
        turn.turns = 1;
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", turn).id;

        var geo = evalMc(g);
        assertEquals(2, geo.blocks.size());
        BlockState origin = at(geo, Vec3i.ZERO);
        BlockState partner = at(geo, new Vec3i(0, 0, 1));
        assertEquals(Direction.EAST, origin.getValue(ChestBlock.FACING));
        assertEquals(ChestType.LEFT, origin.getValue(ChestBlock.TYPE));
        assertEquals(Direction.EAST, partner.getValue(ChestBlock.FACING));
        assertEquals(ChestType.RIGHT, partner.getValue(ChestBlock.TYPE));
    }

    // ------------------------------------------------------------------ 3. SET_PROPERTY & BlockPropertyOps

    @Test void setPropertyUpdatesPropertiesWithoutChangingMaterial() {
        var g = new AssemblyGraph();
        var stair = g.add(Op.BLOCK, "Stair");
        stair.block = "minecraft:oak_stairs[facing=east,half=bottom,shape=inner_left,waterlogged=false]";
        var set = g.add(Op.SET_PROPERTY, "SetProp").wire("geometry", stair);
        set.properties = "half=top,waterlogged=true";
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", set).id;

        var geo = evalMc(g);
        BlockState out = at(geo, Vec3i.ZERO);
        assertEquals("minecraft:oak_stairs", BlockPropertyOps.blockId(geo.blocks.get(Vec3i.ZERO).state()));
        assertEquals(Direction.EAST, out.getValue(StairBlock.FACING));
        assertEquals(Half.TOP, out.getValue(StairBlock.HALF));
        assertEquals(StairsShape.INNER_LEFT, out.getValue(StairBlock.SHAPE));
        assertTrue(out.getValue(StairBlock.WATERLOGGED));

        // Headless Sources fallback also updates properties cleanly without dummy sentinel blocks.
        var headless = evalHeadless(g);
        String hs = headless.blocks.get(Vec3i.ZERO).state();
        assertTrue(hs.startsWith("minecraft:oak_stairs["), hs);
        assertTrue(hs.contains("facing=east"), hs);
        assertTrue(hs.contains("half=top"), hs);
        assertTrue(hs.contains("shape=inner_left"), hs);
        assertTrue(hs.contains("waterlogged=true"), hs);
    }

    @Test void setPropertySwapsMaterialPreservingCompatiblePropertiesAndDropsIncompatible() {
        var g = new AssemblyGraph();
        var stair = g.add(Op.BLOCK, "Stair");
        stair.block = "minecraft:oak_stairs[facing=south,half=top,shape=outer_right,waterlogged=true]";
        var swap = g.add(Op.SET_PROPERTY, "Swap").wire("geometry", stair);
        swap.block = "minecraft:spruce_stairs";
        swap.properties = "half=bottom";
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", swap).id;

        BlockState spruce = at(evalMc(g), Vec3i.ZERO);
        assertEquals("minecraft:spruce_stairs", BlockPropertyOps.blockId(BlockParsing.format(spruce)));
        assertEquals(Direction.SOUTH, spruce.getValue(StairBlock.FACING));
        assertEquals(Half.BOTTOM, spruce.getValue(StairBlock.HALF));
        assertEquals(StairsShape.OUTER_RIGHT, spruce.getValue(StairBlock.SHAPE));
        assertTrue(spruce.getValue(StairBlock.WATERLOGGED));

        // Swap stairs -> slab: drops facing/half/shape, preserves waterlogged, applies type=top.
        swap.block = "minecraft:stone_brick_slab";
        swap.properties = "type=top";
        BlockState slab = at(evalMc(g), Vec3i.ZERO);
        assertEquals(SlabType.TOP, slab.getValue(SlabBlock.TYPE));
        assertTrue(slab.getValue(SlabBlock.WATERLOGGED));

        // keepProperties=false resets inherited properties (waterlogged reverts to false).
        swap.keepProperties = false;
        BlockState resetSlab = at(evalMc(g), Vec3i.ZERO);
        assertEquals(SlabType.TOP, resetSlab.getValue(SlabBlock.TYPE));
        assertFalse(resetSlab.getValue(SlabBlock.WATERLOGGED));
    }

    @Test void setPropertyRespectsMatchGroupAndValidatesPropertySyntax() {
        var g = new AssemblyGraph();
        var stair = g.add(Op.BLOCK, "Stair");
        stair.block = "minecraft:oak_stairs[facing=north,half=bottom]";
        var stone = g.add(Op.BLOCK, "Stone");
        stone.block = "minecraft:stone";
        var moveStone = g.add(Op.TRANSFORM, "Move").wire("geometry", stone);
        moveStone.vector = new Vec3d(1, 0, 0);
        var merge = g.add(Op.MERGE, "Merge").wire("lower", stair).wire("upper", moveStone);
        var group = g.add(Op.GROUP, "OnlyStairs").wire("geometry", merge);
        group.group = "stairs";
        group.match = "oak_stairs";
        var set = g.add(Op.SET_PROPERTY, "Set").wire("geometry", group);
        set.group = "stairs";
        set.properties = "half=top";
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", set).id;

        var geo = evalMc(g);
        assertEquals(Half.TOP, at(geo, Vec3i.ZERO).getValue(StairBlock.HALF));
        assertEquals("minecraft:stone", geo.blocks.get(new Vec3i(1, 0, 0)).state());
        assertEquals(Set.of(Vec3i.ZERO), geo.groups.get("stairs"));

        set.properties = "malformed_no_equals";
        assertThrows(GraphEvaluator.NodeError.class, () -> evalMc(g));
    }

    // ------------------------------------------------------------------ 4. STAIR_FLIGHT

    @Test void stairFlightFullBlockSolidAndOpenModes() {
        var g = new AssemblyGraph();
        var flight = g.add(Op.STAIR_FLIGHT, "Flight");
        flight.stairSteps = 4;
        flight.stairWidth = 2;
        flight.stairFacing = "east";
        flight.stairSolid = true;
        flight.block = "minecraft:stone";
        flight.fill = "minecraft:cobblestone";
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", flight).id;

        var solidGeo = evalHeadless(g);
        // 4 steps * (4+1)/2 * 2 width = 20 blocks
        assertEquals(20, solidGeo.blocks.size());
        for (int i = 0; i < 4; i++) {
            for (int z = 0; z < 2; z++) {
                assertEquals("minecraft:stone", solidGeo.blocks.get(new Vec3i(i, i, z)).state());
                for (int y = 0; y < i; y++) {
                    assertEquals("minecraft:cobblestone", solidGeo.blocks.get(new Vec3i(i, y, z)).state());
                }
            }
        }

        flight.stairSolid = false;
        var openGeo = evalHeadless(g);
        assertEquals(8, openGeo.blocks.size());
        for (int i = 0; i < 4; i++) {
            assertEquals("minecraft:stone", openGeo.blocks.get(new Vec3i(i, i, 0)).state());
            assertEquals("minecraft:stone", openGeo.blocks.get(new Vec3i(i, i, 1)).state());
        }
    }

    @Test void stairFlightStairBlocksOrientForAllFourFacingsAndSupportLandings() {
        Map<String, Direction> expectedFacing = Map.of(
                "east", Direction.EAST,
                "south", Direction.SOUTH,
                "west", Direction.WEST,
                "north", Direction.NORTH
        );
        for (var entry : expectedFacing.entrySet()) {
            var g = new AssemblyGraph();
            var flight = g.add(Op.STAIR_FLIGHT, "Flight");
            flight.stairSteps = 3;
            flight.stairWidth = 2;
            flight.stairFacing = entry.getKey();
            flight.stairSolid = true;
            flight.stairLandingStart = 1;
            flight.stairLandingEnd = 2;
            flight.block = "minecraft:stone_brick_stairs";
            flight.fill = "minecraft:stone_bricks";
            g.output = g.add(Op.OUTPUT, "Out").wire("geometry", flight).id;

            var geo = evalMc(g);
            // Per width slice: start landing (1) + steps (1+2+3=6 + 3*1 base = 9) + end landing (2 * 4 = 8) = 18 per slice -> 36 total
            assertEquals(36, geo.blocks.size(), entry.getKey());
            Direction dir = entry.getValue();
            int fx = dir.getStepX(), fz = dir.getStepZ();
            // Check step treads sit at u = 1, 2, 3 and y = 1, 2, 3 with matching facing & half=bottom
            for (int i = 0; i < 3; i++) {
                Vec3i pos = new Vec3i(fx * (1 + i), 1 + i, fz * (1 + i));
                BlockState tread = at(geo, pos);
                assertEquals(dir, tread.getValue(StairBlock.FACING));
                assertEquals(Half.BOTTOM, tread.getValue(StairBlock.HALF));
            }
            // Start landing at u=0, y=0 and end landing at u=4..5, y=3 are stone_bricks
            assertEquals("minecraft:stone_bricks", geo.blocks.get(Vec3i.ZERO).state());
            assertEquals("minecraft:stone_bricks", geo.blocks.get(new Vec3i(fx * 5, 3, fz * 5)).state());
        }
    }

    @Test void stairFlightWithStoneAndStairsRotatesProperlyUnderTransformTurns123() {
        Direction[] expected = {Direction.EAST, Direction.SOUTH, Direction.WEST, Direction.NORTH};
        for (int turns = 1; turns <= 3; turns++) {
            // 1) Full block tread (minecraft:stone)
            var stoneGraph = new AssemblyGraph();
            var stoneFlight = stoneGraph.add(Op.STAIR_FLIGHT, "StoneFlight");
            stoneFlight.stairSteps = 3;
            stoneFlight.stairWidth = 2;
            stoneFlight.stairFacing = "east";
            stoneFlight.stairSolid = false;
            stoneFlight.block = "minecraft:stone";
            var stoneTurn = stoneGraph.add(Op.TRANSFORM, "Turn").wire("geometry", stoneFlight);
            stoneTurn.turns = turns;
            stoneGraph.output = stoneGraph.add(Op.OUTPUT, "Out").wire("geometry", stoneTurn).id;

            var stoneGeo = evalMc(stoneGraph);
            assertEquals(6, stoneGeo.blocks.size());
            GridRotation rot = new GridRotation(0, turns, 0);
            for (int i = 0; i < 3; i++) {
                Vec3i expectedPos = rot.apply(new Vec3i(i, i, 0));
                assertEquals("minecraft:stone", stoneGeo.blocks.get(expectedPos).state());
            }

            // 2) Directional stairs (minecraft:stone_brick_stairs)
            var stairGraph = new AssemblyGraph();
            var stairFlight = stairGraph.add(Op.STAIR_FLIGHT, "StairFlight");
            stairFlight.stairSteps = 3;
            stairFlight.stairWidth = 2;
            stairFlight.stairFacing = "east";
            stairFlight.stairSolid = true;
            stairFlight.block = "minecraft:stone_brick_stairs";
            stairFlight.fill = "minecraft:stone_bricks";
            var stairTurn = stairGraph.add(Op.TRANSFORM, "Turn").wire("geometry", stairFlight);
            stairTurn.turns = turns;
            stairGraph.output = stairGraph.add(Op.OUTPUT, "Out").wire("geometry", stairTurn).id;

            var stairGeo = evalMc(stairGraph);
            assertEquals(12, stairGeo.blocks.size());
            for (int i = 0; i < 3; i++) {
                Vec3i expectedPos = rot.apply(new Vec3i(i, i, 0));
                BlockState tread = at(stairGeo, expectedPos);
                assertEquals(expected[turns], tread.getValue(StairBlock.FACING), "turns=" + turns);
                assertEquals(Half.BOTTOM, tread.getValue(StairBlock.HALF));
            }
        }
    }

    @Test void stairFlightAndSetPropertyRoundTripThroughGraphScript() {
        var g = new AssemblyGraph();
        var steps = g.add(Op.NUMBER, "Steps");
        steps.value = 5;
        steps.integer = true;
        var flight = g.add(Op.STAIR_FLIGHT, "Stairs").wire("steps", steps);
        flight.stairWidth = 2;
        flight.stairFacing = "north";
        flight.stairSolid = false;
        var set = g.add(Op.SET_PROPERTY, "Waterlog").wire("geometry", flight);
        set.properties = "waterlogged=true";
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", set).id;

        String dumped = GraphScript.dump(g);
        var rebuilt = new AssemblyGraph();
        rebuilt.output = rebuilt.add(Op.OUTPUT, "Out").id;
        GraphScript.run(rebuilt, dumped);
        rebuilt.validate();

        var expected = evalMc(g);
        var actual = evalMc(rebuilt);
        assertEquals(expected.blocks, actual.blocks, "Dumped script:\n" + dumped);
        assertEquals(10, actual.blocks.size());
        for (Vec3i p : actual.blocks.keySet()) {
            BlockState st = at(actual, p);
            assertEquals(Direction.NORTH, st.getValue(StairBlock.FACING));
            assertTrue(st.getValue(StairBlock.WATERLOGGED));
        }

        // Whole-number driver check for steps and width
        var driver = GraphEdits.drive(g, flight, "width");
        assertTrue(driver.integer);
        assertEquals(2.0, driver.value);

        // EvaluationCache invalidates cleanly on StairFlight & SetProperty edits
        var cache = new EvaluationCache();
        var sources = new WorkbenchFiles(Path.of("."));
        var firstRun = new GraphEvaluator(g.copy(), sources).cached(cache).geometry(g.output);
        cache.retain(g);
        assertEquals(10, firstRun.blocks.size());
        flight.stairSolid = true;
        var secondRun = new GraphEvaluator(g.copy(), sources).cached(cache).geometry(g.output);
        assertEquals(30, secondRun.blocks.size());
    }
}
