package dev.vitruvius.build;

import com.mojang.blaze3d.platform.InputConstants;
import dev.liskov.ui.host.LiskovUiHost;
import dev.vitruvius.Compat;
import dev.vitruvius.compat.litematica.LitematicaShortcutBridge;
import dev.vitruvius.editor.EditorMode;
import dev.vitruvius.render.VitruviusLayerState;
import dev.vitruvius.scene.LiveScene;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/**
 * Entrypoint for standalone survival & creative building tools:
 * {@link EasyPlaceHandler}, {@link SchematicPickBlock}, {@link CreativePaste}, and standalone layer hotkeys.
 */
public final class BuildingTools {
    public static final KeyMapping TOGGLE_EASY_PLACE = new KeyMapping(
            "key.vitruvius.toggle_easy_place",
            InputConstants.UNKNOWN.getValue(),
            EditorMode.CATEGORY
    );
    public static final KeyMapping TOGGLE_RENDERING = new KeyMapping(
            "key.vitruvius.toggle_rendering",
            InputConstants.UNKNOWN.getValue(),
            EditorMode.CATEGORY
    );
    public static final KeyMapping LAYER_NEXT = new KeyMapping(
            "key.vitruvius.layer_next",
            InputConstants.KEY_PAGEUP,
            EditorMode.CATEGORY
    );
    public static final KeyMapping LAYER_PREV = new KeyMapping(
            "key.vitruvius.layer_prev",
            InputConstants.KEY_PAGEDOWN,
            EditorMode.CATEGORY
    );
    public static final KeyMapping CREATIVE_PASTE = new KeyMapping(
            "key.vitruvius.creative_paste",
            InputConstants.UNKNOWN.getValue(),
            EditorMode.CATEGORY
    );

    private static volatile boolean initialized;
    private static int nextHoldTicks;
    private static int prevHoldTicks;

    private BuildingTools() {}

    public static void init() {
        if (initialized) return;
        initialized = true;

        KeyMappingHelper.registerKeyMapping(TOGGLE_EASY_PLACE);
        KeyMappingHelper.registerKeyMapping(TOGGLE_RENDERING);
        KeyMappingHelper.registerKeyMapping(LAYER_NEXT);
        KeyMappingHelper.registerKeyMapping(LAYER_PREV);
        KeyMappingHelper.registerKeyMapping(CREATIVE_PASTE);

        EasyPlaceHandler.init();
        SchematicPickBlock.init();
        CreativePaste.init();

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (mc.player == null || Compat.screen() != null) {
                nextHoldTicks = 0;
                prevHoldTicks = 0;
                return;
            }
            while (TOGGLE_EASY_PLACE.consumeClick()) {
                EasyPlaceHandler.toggle();
            }
            while (TOGGLE_RENDERING.consumeClick()) {
                LiveScene s = LiveScene.shared();
                s.setRenderingEnabled(!s.isRenderingEnabled());
            }
            if (!EditorMode.isActive() && !LitematicaShortcutBridge.isActive()) {
                boolean mDown = LiskovUiHost.isKeyDown(GLFW.GLFW_KEY_M);
                nextHoldTicks = handleLayerKey(mc, LAYER_NEXT, 1, mDown, nextHoldTicks);
                prevHoldTicks = handleLayerKey(mc, LAYER_PREV, -1, mDown, prevHoldTicks);
            } else {
                while (LAYER_NEXT.consumeClick()) { /* handled by EditorSession / LitematicaShortcutBridge */ }
                while (LAYER_PREV.consumeClick()) { /* handled by EditorSession / LitematicaShortcutBridge */ }
                nextHoldTicks = 0;
                prevHoldTicks = 0;
            }
            while (CREATIVE_PASTE.consumeClick()) {
                CreativePaste.pasteAll();
            }
        });
    }

    private static int handleLayerKey(Minecraft mc, KeyMapping key, int dir, boolean mDown, int holdTicks) {
        boolean pressed = false;
        while (key.consumeClick()) {
            pressed = true;
            triggerLayerAction(mc, dir, mDown);
            holdTicks = 0;
        }
        if (key.isDown()) {
            if (!pressed && !mDown) {
                holdTicks++;
                if (holdTicks >= 10 && (holdTicks - 10) % 2 == 0) {
                    triggerLayerAction(mc, dir, false);
                }
            }
            return holdTicks;
        }
        return 0;
    }

    private static void triggerLayerAction(Minecraft mc, int dir, boolean cycleMode) {
        VitruviusLayerState state = VitruviusLayerState.shared();
        if (cycleMode) {
            state.cycleMode(dir);
            mc.player.sendOverlayMessage(Component.literal("Layers: " + state.read().mode().label));
        } else {
            state.stepLayer(dir);
            mc.player.sendOverlayMessage(Component.literal("Layers: " + state.read().label()));
        }
    }
}
