package dev.vitruvius.build;

import dev.vitruvius.render.VitruviusLayerState;
import dev.vitruvius.render.VitruviusWorldRenderer;
import dev.vitruvius.scene.LiveScene;
import dev.vitruvius.shape.mc.BlockParsing;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Survival Easy Place mode: intercepts block use when targeting a missing schematic block in {@link LiveScene},
 * selects/swaps the matching item from inventory, computes the directional/slab/stair {@link BlockHitResult},
 * and triggers vanilla placement.
 */
public final class EasyPlaceHandler {
    private static volatile boolean enabled = false;
    private static volatile boolean initialized = false;
    private static boolean placing = false;

    private EasyPlaceHandler() {}

    public static void init() {
        if (initialized) return;
        initialized = true;

        UseBlockCallback.EVENT.register((player, level, hand, hitResult) -> {
            if (!enabled || placing || !level.isClientSide() || hand != InteractionHand.MAIN_HAND) {
                return InteractionResult.PASS;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != player || !(player instanceof LocalPlayer localPlayer)) {
                return InteractionResult.PASS;
            }
            if (!LiveScene.shared().isRenderingEnabled()) {
                return InteractionResult.PASS;
            }

            return tryEasyPlace(mc, localPlayer, level, hitResult);
        });
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static void setEnabled(boolean enable) {
        enabled = enable;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.sendOverlayMessage(
                    Component.literal("[Vitruvius] Easy Place: " + (enable ? "ON" : "OFF"))
            );
        }
    }

    public static void toggle() {
        setEnabled(!enabled);
    }

    private static InteractionResult tryEasyPlace(
            Minecraft mc,
            LocalPlayer player,
            Level level,
            BlockHitResult worldHit
    ) {
        double reach = player.blockInteractionRange();
        SchematicRaycast.Hit schemHit = SchematicRaycast.raycastPlayerLook(player, reach);

        BlockPos targetPos = null;
        BlockState expected = null;
        Direction hitFace = Direction.UP;

        if (schemHit != null && canPlaceAt(level, schemHit.pos())) {
            targetPos = schemHit.pos();
            expected = schemHit.state();
            hitFace = schemHit.face();
        } else if (worldHit != null) {
            BlockPos adjacent = worldHit.getBlockPos().relative(worldHit.getDirection());
            if (VitruviusLayerState.shared().shows(adjacent.getX(), adjacent.getY(), adjacent.getZ())) {
                String stateStr = LiveScene.shared().blockStateAt(adjacent.getX(), adjacent.getY(), adjacent.getZ());
                BlockState parsed = stateStr != null ? BlockParsing.parse(stateStr) : null;
                if (parsed != null && !parsed.isAir() && canPlaceAt(level, adjacent)) {
                    targetPos = adjacent;
                    expected = parsed;
                    hitFace = worldHit.getDirection().getOpposite();
                }
            }
        }

        if (targetPos == null || expected == null) {
            return InteractionResult.PASS;
        }

        if (!SchematicRaycast.selectOrSwapItem(mc, player, expected)) {
            return InteractionResult.PASS;
        }

        BlockHitResult placementHit = computePlacementHit(targetPos, hitFace, expected);
        if (mc.gameMode == null) return InteractionResult.PASS;
        // e.g. a pile of snow layers only gives way to more snow: the block would go next to it
        BlockPlaceContext context = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, player.getMainHandItem(), placementHit);
        if (!context.getClickedPos().equals(targetPos)) return InteractionResult.FAIL;

        placing = true;
        try {
            InteractionResult res = mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, placementHit);
            if (res.consumesAction()) {
                VitruviusWorldRenderer.invalidateDiffAt(targetPos);
                return InteractionResult.SUCCESS;
            }
            return InteractionResult.PASS;
        } finally {
            placing = false;
        }
    }

    private static boolean canPlaceAt(Level level, BlockPos pos) {
        BlockState current = level.getBlockState(pos);
        return current.isAir() || current.canBeReplaced();
    }

    /**
     * Computes a {@link BlockHitResult} on {@code targetPos} itself, with the face and sub-block coordinates adjusted
     * for slabs ({@code TOP}/{@code BOTTOM}) and stairs/trapdoors ({@code Half}). The target is empty or replaceable, and
     * vanilla puts a block into a replaceable block that is clicked. Clicking the neighbour instead only works while that
     * one is solid: with air there, the block went into the neighbour's position.
     */
    static BlockHitResult computePlacementHit(BlockPos targetPos, Direction preferredFace, BlockState expected) {
        Direction placeAgainstFace = preferredFace;
        double hitX = targetPos.getX() + 0.5;
        double hitY = targetPos.getY() + 0.5;
        double hitZ = targetPos.getZ() + 0.5;

        if (expected.hasProperty(BlockStateProperties.SLAB_TYPE)) {
            SlabType slab = expected.getValue(BlockStateProperties.SLAB_TYPE);
            if (slab == SlabType.TOP) {
                hitY = targetPos.getY() + 0.75;
                placeAgainstFace = Direction.DOWN;
            } else if (slab == SlabType.BOTTOM) {
                hitY = targetPos.getY() + 0.25;
                placeAgainstFace = Direction.UP;
            }
        } else if (expected.hasProperty(BlockStateProperties.HALF)) {
            Half half = expected.getValue(BlockStateProperties.HALF);
            if (half == Half.TOP) {
                hitY = targetPos.getY() + 0.75;
                placeAgainstFace = Direction.DOWN;
            } else {
                hitY = targetPos.getY() + 0.25;
                placeAgainstFace = Direction.UP;
            }
        }

        if (expected.hasProperty(BlockStateProperties.AXIS)) {
            Direction.Axis axis = expected.getValue(BlockStateProperties.AXIS);
            placeAgainstFace = switch (axis) {
                case X -> Direction.EAST;
                case Y -> Direction.UP;
                case Z -> Direction.SOUTH;
            };
        } else if (expected.hasProperty(BlockStateProperties.FACING)) {
            placeAgainstFace = expected.getValue(BlockStateProperties.FACING);
        }

        Vec3 hitVec = new Vec3(hitX, hitY, hitZ);
        return new BlockHitResult(hitVec, placeAgainstFace, targetPos, false);
    }
}
