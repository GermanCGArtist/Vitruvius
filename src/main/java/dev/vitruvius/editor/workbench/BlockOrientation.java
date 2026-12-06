package dev.vitruvius.editor.workbench;

import com.mojang.math.OctahedralGroup;
import dev.vitruvius.Compat;
import dev.vitruvius.editor.core.Rot;
import dev.vitruvius.editor.core.Vec3i;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.FrontAndTop;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import static net.minecraft.world.level.block.state.properties.BlockStateProperties.*;

/** Resolves a rigid grid rotation to a block state Minecraft can store in a schematic. */
final class BlockOrientation {
    private final OctahedralGroup rotation;
    private final Direction up;
    private final Rot yaw;

    BlockOrientation(GridRotation grid) {
        Direction east = transformed(grid,Direction.EAST);
        Direction top = transformed(grid,Direction.UP);
        Direction south = transformed(grid,Direction.SOUTH);
        rotation = find(east,top,south);
        up = top;
        yaw = up == Direction.UP ? switch (south) {
            case SOUTH -> Rot.NONE;
            case WEST -> Rot.CW_90;
            case NORTH -> Rot.CW_180;
            case EAST -> Rot.CCW_90;
            default -> throw new IllegalStateException("Invalid Y rotation");
        } : null;
    }

    BlockState apply(BlockState state) {
        if (yaw != null) return state.rotate(Compat.blockRotation(yaw));
        if (state.getBlock() instanceof AbstractBedBlock || state.hasProperty(DOUBLE_BLOCK_HALF)
                || state.hasProperty(ROTATION_16)) throw unsupported(state);

        VoxelShape rotated = Shapes.rotate(shape(state),rotation);
        if (state.getBlock() instanceof StairBlock) {
            // Some turns exchange a stair's horizontal facing and its vertical half.
            for (BlockState candidate : state.getBlock().getStateDefinition().getPossibleStates()) {
                if (candidate.getValue(WATERLOGGED).equals(state.getValue(WATERLOGGED))
                        && matches(rotated,candidate)) return candidate;
            }
            throw unsupported(state);
        }

        BlockState result = state;
        for (Property<?> property : state.getProperties()) {
            result = rotateProperty(state, result, property);
        }
        if (!matches(rotated,result)) throw unsupported(state);
        return result;
    }

    private <T extends Comparable<T>> BlockState rotateProperty(BlockState state, BlockState result, Property<T> property) {
        T value = state.getValue(property);
        Object rotated = switch (value) {
            case Direction direction -> rotation.rotate(direction);
            case Direction.Axis axis -> rotation.rotate(Direction.fromAxisAndDirection(axis,Direction.AxisDirection.POSITIVE)).getAxis();
            case FrontAndTop orientation -> rotation.rotate(orientation);
            case Half half -> {
                if (up != Direction.DOWN) throw unsupported(state);
                yield half == Half.TOP ? Half.BOTTOM : Half.TOP;
            }
            case SlabType slab -> {
                if (slab == SlabType.DOUBLE) yield slab;
                if (up != Direction.DOWN) throw unsupported(state);
                yield slab == SlabType.TOP ? SlabType.BOTTOM : SlabType.TOP;
            }
            default -> value;
        };
        T replacement = property.getValueClass().cast(rotated);
        if (!property.getPossibleValues().contains(replacement)) throw unsupported(state);
        if (value instanceof Boolean) {
            for (Direction side : Direction.values()) {
                if (!property.getName().equals(side.getSerializedName())) continue;
                // Read the original side so moving one flag cannot overwrite another.
                Direction from = rotation.inverse().rotate(side);
                var fromProperty = state.getBlock().getStateDefinition().getProperty(from.getSerializedName());
                boolean connected = fromProperty != null && Boolean.TRUE.equals(state.getValue(fromProperty));
                return result.setValue(property,property.getValueClass().cast(connected));
            }
        }
        return result.setValue(property,replacement);
    }

    private static VoxelShape shape(BlockState state) {
        return state.getShape(EmptyBlockGetter.INSTANCE,BlockPos.ZERO);
    }

    private static boolean matches(VoxelShape rotated, BlockState candidate) {
        return !Shapes.joinIsNotEmpty(rotated,shape(candidate),BooleanOp.NOT_SAME);
    }

    private static IllegalArgumentException unsupported(BlockState state) {
        return new IllegalArgumentException("Minecraft has no block state for this rotation of "
                + BlockStateParser.serialize(state));
    }

    private static Direction transformed(GridRotation grid, Direction direction) {
        var step = grid.apply(new Vec3i(direction.getStepX(),direction.getStepY(),direction.getStepZ()));
        for (Direction candidate : Direction.values()) {
            if (candidate.getStepX() == step.x() && candidate.getStepY() == step.y() && candidate.getStepZ() == step.z())
                return candidate;
        }
        throw new IllegalStateException("Invalid grid direction");
    }

    private static OctahedralGroup find(Direction east, Direction up, Direction south) {
        for (OctahedralGroup group : OctahedralGroup.values()) {
            if (group.rotate(Direction.EAST) == east && group.rotate(Direction.UP) == up
                    && group.rotate(Direction.SOUTH) == south) return group;
        }
        throw new IllegalStateException("Invalid grid rotation");
    }
}
