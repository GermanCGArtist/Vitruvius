package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.GraphEvaluator.Cell;
import dev.vitruvius.editor.workbench.GraphEvaluator.Geometry;
import dev.vitruvius.shape.mc.BlockParsing;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.StairsShape;
import net.minecraft.world.level.block.state.properties.WallSide;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * Shared neighbor-connection pass for {@link WallBlock}, {@link IronBarsBlock} (including glass panes),
 * {@link FenceBlock}, and optionally {@link StairBlock} corner shapes.
 */
public final class NeighborConnections {
    private NeighborConnections() {}

    /** Recomputes wall, iron bar/pane, and fence connections in place, overwriting existing side properties. */
    public static void connect(Geometry geometry) {
        connect(geometry, false, false);
    }

    /**
     * Recomputes neighbor connections in place on a mutable {@link Geometry}.
     *
     * @param preserveExplicit when true, leaves blocks whose connection properties are already non-default untouched
     * @param connectStairs    when true, computes {@link StairBlock#SHAPE} corner shapes from neighboring stairs
     */
    public static void connect(Geometry geometry, boolean preserveExplicit, boolean connectStairs) {
        if (geometry == null || geometry.blocks.isEmpty()) return;
        Map<Vec3i, Cell> updates = computeUpdates(geometry.blocks, preserveExplicit, connectStairs);
        if (updates.isEmpty()) return;
        for (var entry : updates.entrySet()) {
            geometry.blocks.put(entry.getKey(), entry.getValue());
        }
    }

    /**
     * Returns a geometry with neighbor connections applied, preserving explicitly authored non-default states.
     * Safe for immutable cached {@link Geometry} instances: returns {@code geometry} unchanged if no blocks need updates,
     * otherwise returns a mutable shallow copy with updated block states.
     */
    public static Geometry connected(Geometry geometry) {
        return connected(geometry, true, false);
    }

    /**
     * Returns a geometry with neighbor connections applied.
     * Safe for immutable cached {@link Geometry} instances: returns {@code geometry} unchanged if no blocks need updates,
     * otherwise returns a mutable shallow copy with updated block states.
     */
    public static Geometry connected(Geometry geometry, boolean preserveExplicit, boolean connectStairs) {
        if (geometry == null || geometry.blocks.isEmpty()) return geometry;
        Map<Vec3i, Cell> updates = computeUpdates(geometry.blocks, preserveExplicit, connectStairs);
        if (updates.isEmpty()) return geometry;
        if (!geometry.isImmutable()) {
            geometry.blocks.putAll(updates);
            return geometry;
        }
        Geometry copy = new Geometry();
        copy.blocks.putAll(geometry.blocks);
        copy.blocks.putAll(updates);
        copy.cuts.addAll(geometry.cuts);
        copy.winners.putAll(geometry.winners);
        copy.regions.addAll(geometry.regions);
        copy.curves.addAll(geometry.curves);
        copy.field = geometry.field;
        copy.fieldRelief = geometry.fieldRelief;
        copy.notes.addAll(geometry.notes, Placement.IDENTITY);
        copy.overlaps = geometry.overlaps;
        copy.overlapPositions.addAll(geometry.overlapPositions);
        copy.overlapNodes.putAll(geometry.overlapNodes);
        copy.groups.putAll(geometry.groups);
        copy.markDraft(geometry.isDraft());
        return copy;
    }

    private static Map<Vec3i, Cell> computeUpdates(
            Map<Vec3i, Cell> blocks,
            boolean preserveExplicit,
            boolean connectStairs) {
        Map<String, Optional<BlockState>> palette = new HashMap<>();
        Map<BlockState, String> serialized = new HashMap<>();
        Map<Vec3i, Cell> updates = new HashMap<>();
        List<Map.Entry<Vec3i, Cell>> walls = null;

        for (var entry : blocks.entrySet()) {
            Cell cell = entry.getValue();
            BlockState original = parsed(cell, palette);
            if (original == null) continue;
            var block = original.getBlock();
            if (block instanceof WallBlock) {
                if (preserveExplicit && hasExplicitWallState(original)) continue;
                if (walls == null) walls = new ArrayList<>();
                walls.add(entry);
            } else if (block instanceof IronBarsBlock || block instanceof FenceBlock) {
                if (preserveExplicit && hasExplicitCrossState(original)) continue;
                BlockState connected = connectCross(original, entry.getKey(), blocks, palette);
                if (connected != original) {
                    updates.put(entry.getKey(), new Cell(serialized.computeIfAbsent(connected, BlockStateParser::serialize), cell.blockEntity()));
                }
            } else if (connectStairs && block instanceof StairBlock) {
                if (preserveExplicit && original.getValue(StairBlock.SHAPE) != StairsShape.STRAIGHT) continue;
                StairsShape shape = stairShape(original, pos(entry.getKey()), p ->
                        parsed(blocks.get(new Vec3i(p.getX(), p.getY(), p.getZ())), palette));
                if (shape != original.getValue(StairBlock.SHAPE)) {
                    BlockState connected = original.setValue(StairBlock.SHAPE, shape);
                    updates.put(entry.getKey(), new Cell(serialized.computeIfAbsent(connected, BlockStateParser::serialize), cell.blockEntity()));
                }
            }
        }

        if (walls != null) {
            // A lower wall can inherit its post from the wall above it.
            walls.sort(Comparator.comparingInt((Map.Entry<Vec3i, Cell> entry) -> entry.getKey().y()).reversed());
            Function<BlockPos, BlockState> stateAt = p -> {
                Vec3i key = new Vec3i(p.getX(), p.getY(), p.getZ());
                Cell updated = updates.get(key);
                return parsed(updated != null ? updated : blocks.get(key), palette);
            };
            for (var entry : walls) {
                Cell cell = entry.getValue();
                BlockState original = parsed(cell, palette);
                BlockState connected = WallConnections.connect(original, pos(entry.getKey()), stateAt);
                if (connected != original) {
                    updates.put(entry.getKey(), new Cell(serialized.computeIfAbsent(connected, BlockStateParser::serialize), cell.blockEntity()));
                }
            }
        }

        return updates;
    }

    private static BlockState connectCross(
            BlockState original,
            Vec3i key,
            Map<Vec3i, Cell> blocks,
            Map<String, Optional<BlockState>> palette) {
        BlockState connected = original;
        for (var side : CrossCollisionBlock.PROPERTY_BY_DIRECTION.entrySet()) {
            Direction direction = side.getKey();
            Vec3i neighborPos = offset(key, direction);
            BlockState neighbor = parsed(blocks.get(neighborPos), palette);
            boolean attaches = false;
            if (neighbor != null) {
                Direction face = direction.getOpposite();
                boolean sturdy = neighbor.isFaceSturdy(EmptyBlockGetter.INSTANCE, pos(neighborPos), face);
                attaches = original.getBlock() instanceof FenceBlock fence
                        ? neighbor.is(fence) || fence.connectsTo(neighbor, sturdy, face)
                        : ((IronBarsBlock) original.getBlock()).attachsTo(neighbor, sturdy);
            }
            connected = connected.setValue(side.getValue(), attaches);
        }
        return connected;
    }

    private static boolean hasExplicitCrossState(BlockState state) {
        for (var property : CrossCollisionBlock.PROPERTY_BY_DIRECTION.values()) {
            if (state.getValue(property)) return true;
        }
        return false;
    }

    private static boolean hasExplicitWallState(BlockState state) {
        for (var property : WallBlock.PROPERTY_BY_DIRECTION.values()) {
            if (state.getValue(property) != WallSide.NONE) return true;
        }
        return !state.getValue(WallBlock.UP);
    }

    private static StairsShape stairShape(BlockState state, BlockPos pos, Function<BlockPos, BlockState> stateAt) {
        Direction facing = state.getValue(StairBlock.FACING);
        Half half = state.getValue(StairBlock.HALF);
        BlockState front = stateAt.apply(pos.relative(facing));
        if (isStairs(front) && half == front.getValue(StairBlock.HALF)) {
            Direction frontFacing = front.getValue(StairBlock.FACING);
            if (frontFacing.getAxis() != facing.getAxis() && canTakeShape(state, pos, frontFacing.getOpposite(), stateAt)) {
                return frontFacing == facing.getCounterClockWise() ? StairsShape.OUTER_LEFT : StairsShape.OUTER_RIGHT;
            }
        }
        BlockState back = stateAt.apply(pos.relative(facing.getOpposite()));
        if (isStairs(back) && half == back.getValue(StairBlock.HALF)) {
            Direction backFacing = back.getValue(StairBlock.FACING);
            if (backFacing.getAxis() != facing.getAxis() && canTakeShape(state, pos, backFacing, stateAt)) {
                return backFacing == facing.getCounterClockWise() ? StairsShape.INNER_LEFT : StairsShape.INNER_RIGHT;
            }
        }
        return StairsShape.STRAIGHT;
    }

    private static boolean canTakeShape(BlockState state, BlockPos pos, Direction dir, Function<BlockPos, BlockState> stateAt) {
        BlockState other = stateAt.apply(pos.relative(dir));
        return other == null || !isStairs(other)
                || other.getValue(StairBlock.FACING) != state.getValue(StairBlock.FACING)
                || other.getValue(StairBlock.HALF) != state.getValue(StairBlock.HALF);
    }

    private static boolean isStairs(BlockState state) {
        return state != null && state.getBlock() instanceof StairBlock;
    }

    private static BlockState parsed(Cell cell, Map<String, Optional<BlockState>> palette) {
        return cell == null ? null : palette.computeIfAbsent(cell.state(),
                id -> Optional.ofNullable(BlockParsing.parse(id))).orElse(null);
    }

    private static Vec3i offset(Vec3i position, Direction direction) {
        return position.add(new Vec3i(direction.getStepX(), direction.getStepY(), direction.getStepZ()));
    }

    private static BlockPos pos(Vec3i p) {
        return new BlockPos(p.x(), p.y(), p.z());
    }
}
