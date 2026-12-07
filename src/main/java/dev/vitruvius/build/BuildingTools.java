package dev.vitruvius.build;

import com.mojang.blaze3d.platform.InputConstants;
import dev.vitruvius.Compat;
import dev.vitruvius.editor.EditorMode;
import dev.vitruvius.render.VitruviusLayerState;
import dev.vitruvius.scene.LiveScene;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;

/**
 * Entrypoint for standalone survival & creative building tools:
 * {@link EasyPlaceHandler}, {@link SchematicPickBlock}, and {@link CreativePaste}.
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
            InputConstants.UNKNOWN.getValue(),
            EditorMode.CATEGORY
    );
    public static final KeyMapping LAYER_PREV = new KeyMapping(
            "key.vitruvius.layer_prev",
            InputConstants.UNKNOWN.getValue(),
            EditorMode.CATEGORY
    );
    public static final KeyMapping CREATIVE_PASTE = new KeyMapping(
            "key.vitruvius.creative_paste",
            InputConstants.UNKNOWN.getValue(),
            EditorMode.CATEGORY
    );

    private static volatile boolean initialized;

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
            if (mc.player == null || Compat.screen() != null) return;
            while (TOGGLE_EASY_PLACE.consumeClick()) {
                EasyPlaceHandler.toggle();
            }
            while (TOGGLE_RENDERING.consumeClick()) {
                LiveScene s = LiveScene.shared();
                s.setRenderingEnabled(!s.isRenderingEnabled());
            }
            while (LAYER_NEXT.consumeClick()) {
                VitruviusLayerState.shared().stepLayer(1);
            }
            while (LAYER_PREV.consumeClick()) {
                VitruviusLayerState.shared().stepLayer(-1);
            }
            while (CREATIVE_PASTE.consumeClick()) {
                CreativePaste.pasteAll();
            }
        });
    }
}
