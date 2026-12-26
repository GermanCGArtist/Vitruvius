package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;

/** A companion cell relative to the selected part at the origin. */
record BlockParts(Vec3i offset, BlockState state) {
    static BlockParts companion(BlockState anchor) {
        if (anchor.getBlock() instanceof AbstractBedBlock) {
            var direction = AbstractBedBlock.getConnectedDirection(anchor);
            var part = anchor.getValue(AbstractBedBlock.PART);
            return new BlockParts(new Vec3i(direction.getStepX(),direction.getStepY(),direction.getStepZ()),
                    anchor.setValue(AbstractBedBlock.PART,part == BedPart.FOOT ? BedPart.HEAD : BedPart.FOOT));
        }
        if (anchor.getBlock() instanceof DoorBlock) {
            boolean lower = anchor.getValue(DoorBlock.HALF) == DoubleBlockHalf.LOWER;
            return new BlockParts(new Vec3i(0,lower ? 1 : -1,0),
                    anchor.setValue(DoorBlock.HALF,lower ? DoubleBlockHalf.UPPER : DoubleBlockHalf.LOWER));
        }
        if (anchor.getBlock() instanceof ChestBlock) {
            ChestType type = anchor.getValue(ChestBlock.TYPE);
            if (type == ChestType.SINGLE) return null;
            Direction direction = ChestBlock.getConnectedDirection(anchor);
            return new BlockParts(new Vec3i(direction.getStepX(), direction.getStepY(), direction.getStepZ()),
                    anchor.setValue(ChestBlock.TYPE, type.getOpposite()));
        }
        return null;
    }
}
