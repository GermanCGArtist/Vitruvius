package dev.vitruvius.build;

import static org.junit.jupiter.api.Assertions.assertEquals;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.BlockHitResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class EasyPlaceHandlerTest {
    private static final BlockPos TARGET = new BlockPos(-3, 70, 12);

    @BeforeAll
    static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static void check(BlockState expected, Direction seen, Direction face, double y) {
        BlockHitResult hit = EasyPlaceHandler.computePlacementHit(TARGET, seen, expected);
        assertEquals(TARGET, hit.getBlockPos(), "the click is on the target, whatever is next to it");
        assertEquals(face, hit.getDirection());
        assertEquals(TARGET.getY() + y, hit.getLocation().y, 1e-9);
    }

    @Test
    void aPlainBlockIsClickedAtItsOwnPositionFromEverySide() {
        for (Direction d : Direction.values()) check(Blocks.STONE.defaultBlockState(), d, d, 0.5);
    }

    @Test
    void slabsAndStairsGetTheRightHalfFromEverySide() {
        BlockState slab = Blocks.STONE_SLAB.defaultBlockState(), stairs = Blocks.STONE_STAIRS.defaultBlockState();
        for (Direction d : Direction.values()) {
            check(slab.setValue(BlockStateProperties.SLAB_TYPE, SlabType.TOP), d, Direction.DOWN, 0.75);
            check(slab.setValue(BlockStateProperties.SLAB_TYPE, SlabType.BOTTOM), d, Direction.UP, 0.25);
            check(stairs.setValue(BlockStateProperties.HALF, Half.TOP), d, Direction.DOWN, 0.75);
            check(stairs.setValue(BlockStateProperties.HALF, Half.BOTTOM), d, Direction.UP, 0.25);
        }
    }

    @Test
    void aLogFollowsItsAxis() {
        BlockState log = Blocks.OAK_LOG.defaultBlockState();
        check(log.setValue(BlockStateProperties.AXIS, Direction.Axis.X), Direction.UP, Direction.EAST, 0.5);
        check(log.setValue(BlockStateProperties.AXIS, Direction.Axis.Y), Direction.NORTH, Direction.UP, 0.5);
    }
}
