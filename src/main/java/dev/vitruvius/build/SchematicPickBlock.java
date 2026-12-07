package dev.vitruvius.build;

import dev.vitruvius.Compat;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.HitResult;

/**
 * Middle-click Pick Block against {@link dev.vitruvius.scene.LiveScene}:
 * selects the matching block item from survival inventory or gives it in creative mode.
 */
public final class SchematicPickBlock {
    private static volatile boolean initialized;
    private static boolean prevPickDown;

    private SchematicPickBlock() {}

    public static void init() {
        if (initialized) return;
        initialized = true;

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (mc.player == null || mc.level == null || Compat.screen() != null) {
                prevPickDown = false;
                return;
            }
            boolean down = mc.options.keyPickItem.isDown();
            if (down && !prevPickDown) {
                // Only intercept when not aiming directly at a solid world block closer than the schematic
                if (mc.hitResult == null || mc.hitResult.getType() == HitResult.Type.MISS) {
                    pickFromCrosshair();
                }
            }
            prevPickDown = down;
        });
    }

    /** Picks the schematic block currently under the player's crosshair. */
    public static boolean pickFromCrosshair() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return false;
        SchematicRaycast.Hit hit = SchematicRaycast.raycastPlayerLook(mc.player, 64.0);
        if (hit == null) return false;
        return SchematicRaycast.selectOrSwapItem(mc, mc.player, hit.state());
    }
}
