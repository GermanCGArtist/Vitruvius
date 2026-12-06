package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.shape.mc.BlockParsing;
import net.minecraft.SharedConstants;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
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
        array.vector = new Vec3i(0,0,1);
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

    @Test void paneConnectionsFollowArrayAndMergeNeighborsWithoutChangingInputs() {
        var graph = new AssemblyGraph();
        var pane = graph.add(Op.BLOCK,"Pane");
        pane.block = "minecraft:blue_stained_glass_pane[waterlogged=true]";
        var array = graph.add(Op.ARRAY,"Window").wire("geometry",pane);
        array.count = 2;
        array.vector = new Vec3i(1,0,0);
        array.connectPanes = true;
        var wall = graph.add(Op.BLOCK,"Wall");
        wall.block = "minecraft:stone";
        var move = graph.add(Op.TRANSFORM,"Position wall").wire("geometry",wall);
        move.vector = new Vec3i(2,0,0);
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
}
