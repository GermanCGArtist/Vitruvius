package dev.vitruvius.build;

import dev.vitruvius.render.VitruviusLayerState;
import dev.vitruvius.scene.LiveScene;
import dev.vitruvius.shape.mc.BlockParsing;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Shared raycast and inventory-selection helpers for {@link EasyPlaceHandler} and {@link SchematicPickBlock}.
 */
public final class SchematicRaycast {
    private SchematicRaycast() {}

    public record Hit(BlockPos pos, Direction face, Vec3 location, BlockState state, String stateString) {}

    /**
     * 3D DDA voxel traversal along the player's look vector against {@link LiveScene}
     * (filtered by {@link VitruviusLayerState}).
     */
    public static Hit raycastPlayerLook(LocalPlayer player, double maxDistance) {
        if (player == null) return null;
        LiveScene scene = LiveScene.shared();
        if (!scene.isRenderingEnabled()) return null;

        Vec3 eye = player.getEyePosition(1.0f);
        Vec3 dir = player.getViewVector(1.0f);
        return raycast(eye, dir, maxDistance, scene, VitruviusLayerState.shared());
    }

    public static Hit raycast(Vec3 origin, Vec3 dir, double maxDistance, LiveScene scene, VitruviusLayerState layers) {
        double len = dir.length();
        if (len < 1e-6) return null;
        double dx = dir.x / len;
        double dy = dir.y / len;
        double dz = dir.z / len;

        int x = (int) Math.floor(origin.x);
        int y = (int) Math.floor(origin.y);
        int z = (int) Math.floor(origin.z);

        int stepX = dx > 0 ? 1 : (dx < 0 ? -1 : 0);
        int stepY = dy > 0 ? 1 : (dy < 0 ? -1 : 0);
        int stepZ = dz > 0 ? 1 : (dz < 0 ? -1 : 0);

        double tDeltaX = stepX != 0 ? Math.abs(1.0 / dx) : Double.POSITIVE_INFINITY;
        double tDeltaY = stepY != 0 ? Math.abs(1.0 / dy) : Double.POSITIVE_INFINITY;
        double tDeltaZ = stepZ != 0 ? Math.abs(1.0 / dz) : Double.POSITIVE_INFINITY;

        double tMaxX = stepX > 0 ? (x + 1.0 - origin.x) * tDeltaX : (stepX < 0 ? (origin.x - x) * tDeltaX : Double.POSITIVE_INFINITY);
        double tMaxY = stepY > 0 ? (y + 1.0 - origin.y) * tDeltaY : (stepY < 0 ? (origin.y - y) * tDeltaY : Double.POSITIVE_INFINITY);
        double tMaxZ = stepZ > 0 ? (z + 1.0 - origin.z) * tDeltaZ : (stepZ < 0 ? (origin.z - z) * tDeltaZ : Double.POSITIVE_INFINITY);

        double t = 0.0;
        Direction hitFace = Direction.UP;

        while (t <= maxDistance) {
            if (layers.shows(x, y, z)) {
                String stateStr = scene.blockStateAt(x, y, z);
                if (stateStr != null) {
                    BlockState state = BlockParsing.parse(stateStr);
                    if (state != null && !state.isAir()) {
                        Vec3 hitPos = origin.add(dx * t, dy * t, dz * t);
                        return new Hit(new BlockPos(x, y, z), hitFace, hitPos, state, stateStr);
                    }
                }
            }

            if (tMaxX < tMaxY && tMaxX < tMaxZ) {
                t = tMaxX;
                tMaxX += tDeltaX;
                x += stepX;
                hitFace = stepX > 0 ? Direction.WEST : Direction.EAST;
            } else if (tMaxY < tMaxZ) {
                t = tMaxY;
                tMaxY += tDeltaY;
                y += stepY;
                hitFace = stepY > 0 ? Direction.DOWN : Direction.UP;
            } else {
                t = tMaxZ;
                tMaxZ += tDeltaZ;
                z += stepZ;
                hitFace = stepZ > 0 ? Direction.NORTH : Direction.SOUTH;
            }
        }
        return null;
    }

    /**
     * Selects or swaps the matching item for {@code state} into the player's active hotbar slot.
     * In creative mode, gives the item if not already in inventory.
     *
     * @return {@code true} if the player now holds the matching item in their main hand
     */
    public static boolean selectOrSwapItem(Minecraft mc, LocalPlayer player, BlockState state) {
        if (mc.gameMode == null || player == null || state == null) return false;
        ItemStack target = new ItemStack(state.getBlock().asItem());
        if (target.isEmpty()) return false;

        Inventory inv = player.getInventory();
        if (ItemStack.isSameItem(player.getMainHandItem(), target)) {
            return true;
        }

        int slot = inv.findSlotMatchingItem(target);
        if (slot >= 0) {
            if (Inventory.isHotbarSlot(slot)) {
                inv.setSelectedSlot(slot);
                return true;
            }
            int hotbarSlot = inv.getSelectedSlot();
            mc.gameMode.handleContainerInput(
                    player.inventoryMenu.containerId,
                    slot,
                    hotbarSlot,
                    ContainerInput.SWAP,
                    player
            );
            return true;
        }

        if (player.isCreative()) {
            int hotbarSlot = inv.getSelectedSlot();
            inv.setItem(hotbarSlot, target.copy());
            mc.gameMode.handleCreativeModeItemAdd(target.copy(), 36 + hotbarSlot);
            return true;
        }

        return false;
    }
}
