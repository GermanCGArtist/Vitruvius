package dev.vitruvius.editor.workbench;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.WallSide;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.Map;
import java.util.function.Function;

/** Rebuilds vanilla wall arms and posts against the evaluated assembly. */
final class WallConnections {
    private static final VoxelShape POST_FOOTPRINT = Block.column(2, 0, 16);
    private static final Map<Direction, VoxelShape> ARM_FOOTPRINTS =
            Shapes.rotateHorizontal(Block.boxZ(2, 16, 0, 9));

    private WallConnections() {}

    static BlockState connect(BlockState wall, BlockPos pos, Function<BlockPos, BlockState> stateAt) {
        BlockPos abovePos = pos.above();
        BlockState above = stateAt.apply(abovePos);
        VoxelShape cover = above == null ? Shapes.empty()
                : above.getCollisionShape(EmptyBlockGetter.INSTANCE, abovePos).getFaceShape(Direction.DOWN);
        for (var entry : WallBlock.PROPERTY_BY_DIRECTION.entrySet()) {
            Direction direction = entry.getKey();
            BlockPos neighborPos = pos.relative(direction);
            BlockState neighbor = stateAt.apply(neighborPos);
            WallSide side = WallSide.NONE;
            if (neighbor != null && attaches(neighbor, neighborPos, direction.getOpposite())) {
                side = covers(cover, ARM_FOOTPRINTS.get(direction)) ? WallSide.TALL : WallSide.LOW;
            }
            wall = wall.setValue(entry.getValue(), side);
        }
        return wall.setValue(WallBlock.UP, raisesPost(wall, above, cover));
    }

    private static boolean attaches(BlockState neighbor, BlockPos pos, Direction face) {
        return neighbor.getBlock() instanceof WallBlock || neighbor.is(BlockTags.WALLS)
                || neighbor.getBlock() instanceof IronBarsBlock
                || neighbor.getBlock() instanceof FenceGateBlock && FenceGateBlock.connectsToDirection(neighbor, face)
                || !Block.isExceptionForConnection(neighbor) && neighbor.isFaceSturdy(EmptyBlockGetter.INSTANCE, pos, face);
    }

    private static boolean raisesPost(BlockState wall, BlockState above, VoxelShape cover) {
        if (above != null && above.getBlock() instanceof WallBlock && above.getValue(WallBlock.UP)) return true;
        WallSide north = wall.getValue(WallBlock.NORTH), south = wall.getValue(WallBlock.SOUTH);
        WallSide east = wall.getValue(WallBlock.EAST), west = wall.getValue(WallBlock.WEST);
        boolean alongZ = north != WallSide.NONE && south != WallSide.NONE && east == WallSide.NONE && west == WallSide.NONE;
        boolean alongX = east != WallSide.NONE && west != WallSide.NONE && north == WallSide.NONE && south == WallSide.NONE;
        boolean fourWay = north != WallSide.NONE && south != WallSide.NONE && east != WallSide.NONE && west != WallSide.NONE;
        if (!alongX && !alongZ && !fourWay) return true;
        if (north == WallSide.TALL && south == WallSide.TALL || east == WallSide.TALL && west == WallSide.TALL) return false;
        return above != null && (above.is(BlockTags.WALL_POST_OVERRIDE) || covers(cover, POST_FOOTPRINT));
    }

    private static boolean covers(VoxelShape cover, VoxelShape footprint) {
        return !Shapes.joinIsNotEmpty(footprint, cover, BooleanOp.ONLY_FIRST);
    }
}
