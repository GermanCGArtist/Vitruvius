package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.shape.mc.BlockParsing;
import net.minecraft.SharedConstants;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoorHingeSide;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.StairsShape;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static org.junit.jupiter.api.Assertions.*;

/** BlockState orientation & mirror verification for pivot Symmetry Array, Mirror, and SymmetryCheck. */
class SymmetryBlockStatesTest {
    @BeforeAll static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static final GraphEvaluator.Sources FILES = new WorkbenchFiles(Path.of("."));

    private static GraphEvaluator.Geometry evaluate(AssemblyGraph g) {
        return new GraphEvaluator(g.copy(), FILES).geometry(g.output);
    }

    private static BlockState at(GraphEvaluator.Geometry geo, Vec3i pos) {
        var cell = geo.blocks.get(pos);
        assertNotNull(cell, "Missing block at " + pos);
        return BlockParsing.parse(cell.state());
    }

    @Test void symmetryArrayRotate4OrientsFacadeStairsAround31And32Pivots() {
        for (int size : new int[]{31, 32}) {
            double p = (size - 1) / 2.0;
            var g = new AssemblyGraph();
            var stair = g.add(Op.BLOCK, "NorthStair");
            stair.block = "minecraft:oak_stairs[facing=north,half=bottom]";
            var move = g.add(Op.TRANSFORM, "PlaceOnNorthEdge").wire("geometry", stair);
            move.vector = new Vec3d(2, 0, 0);
            var sym = g.add(Op.SYMMETRY_ARRAY, "Ring").wire("geometry", move);
            sym.symmetryMode = SymmetryMode.ROTATE_4;
            sym.pivot = new Vec3d(p, 0, p);
            g.output = g.add(Op.OUTPUT, "Out").wire("geometry", sym).id;

            var out = evaluate(g);
            int max = size - 1;
            assertEquals(Direction.NORTH, at(out, new Vec3i(2, 0, 0)).getValue(StairBlock.FACING));
            assertEquals(Direction.EAST, at(out, new Vec3i(max, 0, 2)).getValue(StairBlock.FACING));
            assertEquals(Direction.SOUTH, at(out, new Vec3i(max - 2, 0, max)).getValue(StairBlock.FACING));
            assertEquals(Direction.WEST, at(out, new Vec3i(0, 0, max - 2)).getValue(StairBlock.FACING));

            assertTrue(SymmetryCheck.check(out, SymmetryCheck.Axis.ROTATE_4, new Vec3d(p, 0, p), FILES).symmetric());
        }
    }

    @Test void mirrorXzFlipsDoorHingesAndStairShapesProperly() {
        var g = new AssemblyGraph();
        var stair = g.add(Op.BLOCK, "CornerStair");
        stair.block = "minecraft:stone_brick_stairs[facing=north,half=bottom,shape=outer_left]";
        var door = g.add(Op.BLOCK, "Door");
        door.block = "minecraft:oak_door[facing=north,hinge=left]";
        door.singleDoorHalf = true;
        var moveDoor = g.add(Op.TRANSFORM, "MoveDoor").wire("geometry", door);
        moveDoor.vector = new Vec3d(1, 0, 0);
        var merge = g.add(Op.MERGE, "Quad").wire("lower", stair).wire("upper", moveDoor);
        var sym = g.add(Op.SYMMETRY_ARRAY, "QuadSym").wire("geometry", merge);
        sym.symmetryMode = SymmetryMode.MIRROR_XZ;
        sym.pivot = new Vec3d(15.5, 0, 15.5);
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", sym).id;

        var out = evaluate(g);
        // (0,0,0) -> (31,0,0) [X mirror], (0,0,31) [Z mirror], (31,0,31) [XZ mirror]
        assertEquals(StairsShape.OUTER_LEFT, at(out, new Vec3i(0, 0, 0)).getValue(StairBlock.SHAPE));
        assertEquals(Direction.NORTH, at(out, new Vec3i(31, 0, 0)).getValue(StairBlock.FACING));
        assertEquals(Direction.SOUTH, at(out, new Vec3i(0, 0, 31)).getValue(StairBlock.FACING));
        assertEquals(StairsShape.OUTER_RIGHT, at(out, new Vec3i(0, 0, 31)).getValue(StairBlock.SHAPE));
        assertEquals(Direction.SOUTH, at(out, new Vec3i(31, 0, 31)).getValue(StairBlock.FACING));
        assertEquals(StairsShape.OUTER_RIGHT, at(out, new Vec3i(31, 0, 31)).getValue(StairBlock.SHAPE));

        // Door at (1,0,0) mirrored across X to (30,0,0) flips hinge=left -> hinge=right
        assertEquals(DoorHingeSide.LEFT, at(out, new Vec3i(1, 0, 0)).getValue(DoorBlock.HINGE));
        assertEquals(DoorHingeSide.RIGHT, at(out, new Vec3i(30, 0, 0)).getValue(DoorBlock.HINGE));
        assertEquals(Direction.SOUTH, at(out, new Vec3i(1, 0, 31)).getValue(DoorBlock.FACING));
        assertEquals(DoorHingeSide.RIGHT, at(out, new Vec3i(1, 0, 31)).getValue(DoorBlock.HINGE));
        assertEquals(Direction.SOUTH, at(out, new Vec3i(30, 0, 31)).getValue(DoorBlock.FACING));
        assertEquals(DoorHingeSide.LEFT, at(out, new Vec3i(30, 0, 31)).getValue(DoorBlock.HINGE));

        assertTrue(SymmetryCheck.check(out, SymmetryCheck.Axis.XZ, new Vec3d(15.5, 0, 15.5), FILES).symmetric());

        // East-facing stair across X mirror flips BOTH facing (east -> west) and shape (outer_left -> outer_right)
        var eastStair = new AssemblyGraph();
        var s = eastStair.add(Op.BLOCK, "EastStair");
        s.block = "minecraft:oak_stairs[facing=east,half=bottom,shape=outer_left]";
        var mx = eastStair.add(Op.SYMMETRY_ARRAY, "MirrorX").wire("geometry", s);
        mx.symmetryMode = SymmetryMode.MIRROR_X;
        mx.pivot = new Vec3d(15.5, 0, 0);
        eastStair.output = eastStair.add(Op.OUTPUT, "Out").wire("geometry", mx).id;
        var mxOut = evaluate(eastStair);
        assertEquals(Direction.WEST, at(mxOut, new Vec3i(31, 0, 0)).getValue(StairBlock.FACING));
        assertEquals(StairsShape.OUTER_RIGHT, at(mxOut, new Vec3i(31, 0, 0)).getValue(StairBlock.SHAPE));
    }

    @Test void symmetryArrayConnectsFencesAcrossSeamWhenEnabled() {
        var g = new AssemblyGraph();
        var fence = g.add(Op.BLOCK, "Fence");
        fence.block = "minecraft:oak_fence";
        var sym = g.add(Op.SYMMETRY_ARRAY, "Pair").wire("geometry", fence);
        sym.symmetryMode = SymmetryMode.MIRROR_X;
        sym.pivot = new Vec3d(0.5, 0, 0); // maps x=0 to x=1 (adjacent)
        sym.connectPanes = true;
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", sym).id;

        var out = evaluate(g);
        assertTrue(at(out, new Vec3i(0, 0, 0)).getValue(CrossCollisionBlock.EAST));
        assertTrue(at(out, new Vec3i(1, 0, 0)).getValue(CrossCollisionBlock.WEST));
    }

    @Test void symmetryCheckWithFilesCatchesWronglyOrientedBlockAndCenterBlockAsymmetry() {
        var geo = new GraphEvaluator.Geometry();
        // Symmetric positions (0,0,0) and (2,0,0) around x=1, both facing NORTH? Wait: facing EAST vs EAST fails X-mirror!
        geo.put(new Vec3i(0, 0, 0), new GraphEvaluator.Cell("minecraft:oak_stairs[facing=east,half=bottom]", null));
        geo.put(new Vec3i(2, 0, 0), new GraphEvaluator.Cell("minecraft:oak_stairs[facing=east,half=bottom]", null));
        var resX = SymmetryCheck.check(geo, SymmetryCheck.Axis.X, new Vec3d(1, 0, 0), FILES);
        assertFalse(resX.symmetric());
        assertEquals(1, resX.totalMismatches());

        // Fix partner to WEST -> symmetric!
        geo.put(new Vec3i(2, 0, 0), new GraphEvaluator.Cell("minecraft:oak_stairs[facing=west,half=bottom]", null));
        assertTrue(SymmetryCheck.check(geo, SymmetryCheck.Axis.X, new Vec3d(1, 0, 0), FILES).symmetric());

        // Center-line block facing EAST is asymmetric across X!
        geo.put(new Vec3i(1, 0, 0), new GraphEvaluator.Cell("minecraft:oak_stairs[facing=east,half=bottom]", null));
        var centerFail = SymmetryCheck.check(geo, SymmetryCheck.Axis.X, new Vec3d(1, 0, 0), FILES);
        assertFalse(centerFail.symmetric());
        assertEquals(new Vec3i(1, 0, 0), centerFail.mismatches().getFirst().position());

        // Y-mirror catches bottom vs bottom stair
        var yGeo = new GraphEvaluator.Geometry();
        yGeo.put(new Vec3i(0, 0, 0), new GraphEvaluator.Cell("minecraft:oak_stairs[facing=north,half=bottom]", null));
        yGeo.put(new Vec3i(0, 2, 0), new GraphEvaluator.Cell("minecraft:oak_stairs[facing=north,half=bottom]", null));
        assertFalse(SymmetryCheck.check(yGeo, SymmetryCheck.Axis.Y, new Vec3d(0, 1, 0), FILES).symmetric());
        yGeo.put(new Vec3i(0, 2, 0), new GraphEvaluator.Cell("minecraft:oak_stairs[facing=north,half=top]", null));
        assertTrue(SymmetryCheck.check(yGeo, SymmetryCheck.Axis.Y, new Vec3d(0, 1, 0), FILES).symmetric());
    }
}
