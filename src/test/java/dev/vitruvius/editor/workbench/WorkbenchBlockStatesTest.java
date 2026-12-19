package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.shape.mc.BlockParsing;
import net.minecraft.SharedConstants;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.WallSide;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static dev.vitruvius.editor.workbench.AssemblyGraph.Op;
import static org.junit.jupiter.api.Assertions.*;

class WorkbenchBlockStatesTest {
    @BeforeAll static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static GraphEvaluator.Geometry evaluate(AssemblyGraph graph, AssemblyGraph.Node node) {
        graph.output = graph.add(Op.OUTPUT,"Output").wire("geometry",node).id;
        return new GraphEvaluator(graph.copy(),new WorkbenchFiles(Path.of("."))).geometry(graph.output);
    }

    private static BlockState at(GraphEvaluator.Geometry geometry, Vec3i position) {
        return BlockParsing.parse(geometry.blocks.get(position).state());
    }

    @Test void linkedInstancesEvaluateTheirOwnPickedPoints(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        var definition = new dev.vitruvius.editor.io.AssemblyIo.Lasm("Point marker");
        var graph = definition.graph = new AssemblyGraph();
        var point = graph.add(Op.VECTOR_INPUT, "Position");
        var block = graph.add(Op.BLOCK, "Marker");
        var move = graph.add(Op.TRANSFORM, "Move").wire("geometry", block).wire("offset", point);
        graph.output = graph.add(Op.OUTPUT, "Output").wire("geometry", move).id;
        Path file = dir.resolve("marker.lasm");
        dev.vitruvius.editor.io.AssemblyIo.write(definition, file);

        var cache = new dev.vitruvius.editor.mc.LasmCache();
        var first = new dev.vitruvius.editor.core.AssemblyNode("First");
        var second = new dev.vitruvius.editor.core.AssemblyNode("Second");
        first.setParamOverride(point.id, vector(-4));
        second.setParamOverride(point.id, vector(-9));
        var a = (dev.vitruvius.editor.core.ObjectNode) cache.parts(file, dir, first).getFirst();
        var b = (dev.vitruvius.editor.core.ObjectNode) cache.parts(file, dir, second).getFirst();
        assertNotEquals(a.file(), b.file());
        assertEquals(new Vec3i(-4, 0, 0), a.transform().pos());
        assertEquals(new Vec3i(-9, 0, 0), b.transform().pos());

        first.setParamOverride(point.id, vector(-6));
        assertEquals(new Vec3i(-6, 0, 0), cache.parts(file, dir, first).getFirst().localTransform().pos());
        assertSame(b, cache.parts(file, dir, second).getFirst());
    }

    private static com.google.gson.JsonArray vector(int x) {
        var vector = new com.google.gson.JsonArray();
        vector.add(x);
        vector.add(0);
        vector.add(0);
        return vector;
    }

    @Test void rotationChangesStairFacingFromAnImplicitDefault() {
        var graph = new AssemblyGraph();
        var stair = graph.add(Op.BLOCK,"Stairs");
        stair.block = "minecraft:cobblestone_stairs";
        var turn = graph.add(Op.TRANSFORM,"Turn").wire("geometry",stair);
        turn.turns = 1;
        var rotated = at(evaluate(graph,turn),Vec3i.ZERO);
        var original = BlockParsing.parse(stair.block);
        assertEquals(original.getValue(HorizontalDirectionalBlock.FACING).getClockWise(),
                rotated.getValue(HorizontalDirectionalBlock.FACING));
    }

    @Test void completeBedRotatesBothPartsTogetherBeforeArraying() {
        var graph = new AssemblyGraph();
        var bed = graph.add(Op.BLOCK,"Bed");
        bed.block = "minecraft:red_bed[facing=north,part=foot]";
        var turn = graph.add(Op.TRANSFORM,"Turn").wire("geometry",bed);
        turn.turns = 1;
        var array = graph.add(Op.ARRAY,"Beds").wire("geometry",turn);
        array.count = 2;
        array.vector = new Vec3d(0,0,1);
        var output = evaluate(graph,array);
        assertEquals(4,output.blocks.size());
        for (int z=0;z<2;z++) {
            var foot = at(output,new Vec3i(0,0,z));
            var head = at(output,new Vec3i(1,0,z));
            assertEquals(BedPart.FOOT,foot.getValue(AbstractBedBlock.PART));
            assertEquals(BedPart.HEAD,head.getValue(AbstractBedBlock.PART));
            assertEquals(Direction.EAST,foot.getValue(HorizontalDirectionalBlock.FACING));
            assertEquals(Direction.EAST,head.getValue(HorizontalDirectionalBlock.FACING));
        }
    }

    @Test void rotationsAroundHorizontalAxesFlipStairsAndCanExchangeFacingWithHalf() {
        var graph = new AssemblyGraph();
        var stair = graph.add(Op.BLOCK,"Stairs");
        stair.block = "minecraft:cobblestone_stairs[facing=north,waterlogged=true]";
        var turn = graph.add(Op.TRANSFORM,"Turn").wire("geometry",stair);
        turn.turnsZ = 2;
        var upsideDown = at(evaluate(graph,turn),Vec3i.ZERO);
        assertEquals(Half.TOP,upsideDown.getValue(StairBlock.HALF));
        assertEquals(Direction.NORTH,upsideDown.getValue(StairBlock.FACING));

        turn.turnsZ = 0;
        turn.turnsX = 1;
        var quarterTurn = at(evaluate(graph,turn),Vec3i.ZERO);
        assertTrue(quarterTurn.getValue(StairBlock.WATERLOGGED));
        turn.turnsX = 3;
        var inverse = graph.add(Op.TRANSFORM,"Inverse").wire("geometry",turn);
        inverse.turnsX = 1;
        assertSame(BlockParsing.parse(stair.block),at(evaluate(graph,inverse),Vec3i.ZERO));

        stair.block = "minecraft:cobblestone_stairs[facing=east]";
        turn.turnsX = 0;
        turn.turnsZ = 1;
        assertNotNull(at(evaluate(graph,turn),Vec3i.ZERO));
    }

    @Test void rotatesLogAndCoordinateTogetherAndRejectsSidewaysBeds() {
        var graph = new AssemblyGraph();
        var block = graph.add(Op.BLOCK,"Block");
        block.block = "minecraft:oak_log";
        var array = graph.add(Op.ARRAY,"Stack").wire("geometry",block);
        array.count = 2;
        array.vector = new Vec3d(0,1,0);
        var turn = graph.add(Op.TRANSFORM,"Turn").wire("geometry",array);
        var input = graph.add(Op.NUMBER,"Quarter turn");
        input.value = 1;
        turn.wire("turnsZ",input);
        var output = evaluate(graph,turn);
        assertEquals(2,output.blocks.size());
        assertEquals(Direction.Axis.X,at(output,new Vec3i(1,0,0)).getValue(BlockStateProperties.AXIS));

        block.block = "minecraft:red_bed";
        var failure = assertThrows(IllegalArgumentException.class,()->evaluate(graph,turn));
        assertTrue(failure.getMessage().contains("Minecraft has no block state for this rotation of minecraft:red_bed"));
    }

    @Test void paneConnectionsFollowArrayAndMergeNeighborsWithoutChangingInputs() {
        var graph = new AssemblyGraph();
        var pane = graph.add(Op.BLOCK,"Pane");
        pane.block = "minecraft:blue_stained_glass_pane[waterlogged=true]";
        var array = graph.add(Op.ARRAY,"Window").wire("geometry",pane);
        array.count = 2;
        array.vector = new Vec3d(1,0,0);
        array.connectPanes = true;
        var wall = graph.add(Op.BLOCK,"Wall");
        wall.block = "minecraft:stone";
        var move = graph.add(Op.TRANSFORM,"Position wall").wire("geometry",wall);
        move.vector = new Vec3d(2,0,0);
        var merge = graph.add(Op.MERGE,"Merge").wire("lower",array).wire("upper",move);
        merge.connectPanes = true;
        var output = evaluate(graph,merge);
        assertTrue(at(output,Vec3i.ZERO).getValue(CrossCollisionBlock.EAST));
        var end = at(output,new Vec3i(1,0,0));
        assertTrue(end.getValue(CrossCollisionBlock.WEST));
        assertTrue(end.getValue(CrossCollisionBlock.EAST));
        assertTrue(end.getValue(CrossCollisionBlock.WATERLOGGED));
        var unmerged = evaluate(graph,array);
        assertFalse(at(unmerged,new Vec3i(1,0,0)).getValue(CrossCollisionBlock.EAST));
        assertFalse(at(evaluate(graph,pane),Vec3i.ZERO).getValue(CrossCollisionBlock.EAST));
    }

    @Test void doorPreviewIncludesMatchingTopAndBottom() {
        var graph = new AssemblyGraph();
        var door = graph.add(Op.BLOCK,"Door");
        door.block = "minecraft:acacia_door[facing=east,open=true,hinge=right]";
        var result = evaluate(graph,door);
        assertEquals(2,result.blocks.size());
        var lower = at(result,Vec3i.ZERO);
        var upper = at(result,new Vec3i(0,1,0));
        assertEquals(DoubleBlockHalf.LOWER,lower.getValue(DoorBlock.HALF));
        assertSame(lower.setValue(DoorBlock.HALF,DoubleBlockHalf.UPPER),upper);

        door.singleDoorHalf = true;
        assertEquals(1,evaluate(graph,door).blocks.size());
    }

    @Test void arrayConnectsTouchingFencesAndLeavesGaps() {
        var graph = new AssemblyGraph();
        var fence = graph.add(Op.BLOCK,"Fence");
        fence.block = "minecraft:cherry_fence[waterlogged=true]";
        var array = graph.add(Op.ARRAY,"Row").wire("geometry",fence);
        array.connectPanes = true;
        array.vector = new Vec3d(1,0,0);
        var result = evaluate(graph,array);
        var first = at(result,Vec3i.ZERO);
        var middle = at(result,new Vec3i(1,0,0));
        assertFalse(first.getValue(CrossCollisionBlock.WEST));
        assertTrue(first.getValue(CrossCollisionBlock.EAST));
        assertTrue(middle.getValue(CrossCollisionBlock.WEST));
        assertTrue(middle.getValue(CrossCollisionBlock.EAST));
        assertTrue(middle.getValue(CrossCollisionBlock.WATERLOGGED));

        array.vector = new Vec3d(2,0,0);
        assertFalse(at(evaluate(graph,array),Vec3i.ZERO).getValue(CrossCollisionBlock.EAST));
    }

    @Test void arrayConnectsWallsAndKeepsPostsOnlyAtTheEnds() {
        var graph = new AssemblyGraph();
        var wall = graph.add(Op.BLOCK,"Wall");
        wall.block = "minecraft:stone_brick_wall[waterlogged=true]";
        var array = graph.add(Op.ARRAY,"Row").wire("geometry",wall);
        array.count = 8;
        array.vector = new Vec3d(0,0,1);
        array.connectPanes = true;

        var result = evaluate(graph,array);
        for (int z=0;z<8;z++) {
            var state = at(result,new Vec3i(0,0,z));
            assertEquals(z==0?WallSide.NONE:WallSide.LOW,state.getValue(WallBlock.NORTH));
            assertEquals(z==7?WallSide.NONE:WallSide.LOW,state.getValue(WallBlock.SOUTH));
            assertEquals(z==0 || z==7,state.getValue(WallBlock.UP));
            assertTrue(state.getValue(WallBlock.WATERLOGGED));
        }

        array.connectPanes = false;
        assertEquals(WallSide.NONE,at(evaluate(graph,array),new Vec3i(0,0,1)).getValue(WallBlock.SOUTH));
    }

    @Test void mergedWallsConnectToOtherMaterialsAndBecomeTallUnderACap() {
        var graph = new AssemblyGraph();
        var wall = graph.add(Op.BLOCK,"Wall");
        wall.block = "minecraft:stone_brick_wall";
        var differentWall = graph.add(Op.BLOCK,"Other wall");
        differentWall.block = "minecraft:cobblestone_wall";
        var end = graph.add(Op.TRANSFORM,"End").wire("geometry",differentWall);
        end.vector = new Vec3d(0,0,1);
        var row = graph.add(Op.MERGE,"Row").wire("lower",wall).wire("upper",end);
        var cap = graph.add(Op.BLOCK,"Cap");
        cap.block = "minecraft:stone";
        var above = graph.add(Op.TRANSFORM,"Above").wire("geometry",cap);
        above.vector = new Vec3d(0,1,0);
        var merge = graph.add(Op.MERGE,"Capped row").wire("lower",row).wire("upper",above);
        merge.connectPanes = true;

        var result = evaluate(graph,merge);
        assertEquals(WallSide.TALL,at(result,Vec3i.ZERO).getValue(WallBlock.SOUTH));
        assertEquals(WallSide.LOW,at(result,new Vec3i(0,0,1)).getValue(WallBlock.NORTH));
        assertEquals(WallSide.NONE,at(evaluate(graph,wall),Vec3i.ZERO).getValue(WallBlock.SOUTH));
    }
}
