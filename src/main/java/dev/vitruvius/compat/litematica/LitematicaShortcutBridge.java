package dev.vitruvius.compat.litematica;

import dev.vitruvius.Compat;
import dev.vitruvius.build.CreativePaste;
import dev.vitruvius.build.EasyPlaceHandler;
import dev.vitruvius.build.SchematicPickBlock;
import dev.vitruvius.editor.ui.LayerView;
import dev.vitruvius.render.VitruviusLayerState;
import dev.vitruvius.render.VitruviusWorldRenderer;
import dev.vitruvius.scene.LiveScene;
import fi.dy.masa.litematica.config.Hotkeys;
import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.malilib.config.options.ConfigHotkey;
import fi.dy.masa.malilib.hotkeys.IKeybind;
import fi.dy.masa.malilib.util.LayerMode;
import fi.dy.masa.malilib.util.position.LayerRange;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Direction;

import java.util.ArrayList;
import java.util.List;

/**
 * Optional Litematica / malilib shortcut bridge.
 * Only loads Litematica/malilib classes when both mods are installed, mirroring the player's
 * configured hotkeys to Vitruvius's standalone renderer, layers, and building tools.
 */
public final class LitematicaShortcutBridge {
    private static volatile boolean initialized;
    private static volatile boolean active;

    private LitematicaShortcutBridge() {}

    public static boolean isActive() {
        return active;
    }

    public static void init() {
        if (initialized) return;
        initialized = true;
        FabricLoader loader = FabricLoader.getInstance();
        if (!loader.isModLoaded("litematica") || !loader.isModLoaded("malilib")) {
            return;
        }
        active = true;
        BridgeImpl.register();
    }

    /** Isolated inner class so {@code fi.dy.masa.*} is never resolved when Litematica is absent. */
    private static final class BridgeImpl {
        private record Binding(ConfigHotkey hotkey, Runnable action) {}

        private static final List<Binding> BINDINGS = new ArrayList<>();
        private static boolean[] prevPressed;

        static void register() {
            BINDINGS.add(new Binding(Hotkeys.TOGGLE_ALL_RENDERING, () -> {
                LiveScene s = LiveScene.shared();
                s.setRenderingEnabled(!s.isRenderingEnabled());
            }));
            BINDINGS.add(new Binding(Hotkeys.TOGGLE_SCHEMATIC_RENDERING, () -> {
                LiveScene s = LiveScene.shared();
                s.setRenderingEnabled(!s.isRenderingEnabled());
            }));
            BINDINGS.add(new Binding(Hotkeys.LAYER_MODE_NEXT, () -> VitruviusLayerState.shared().cycleMode()));
            BINDINGS.add(new Binding(Hotkeys.LAYER_MODE_PREVIOUS, () -> {
                VitruviusLayerState state = VitruviusLayerState.shared();
                LayerView now = state.read();
                LayerView.Mode[] modes = LayerView.Mode.values();
                int idx = (now.mode().ordinal() - 1 + modes.length) % modes.length;
                state.write(now.withMode(modes[idx]));
            }));
            BINDINGS.add(new Binding(Hotkeys.LAYER_NEXT, () -> VitruviusLayerState.shared().stepLayer(1)));
            BINDINGS.add(new Binding(Hotkeys.LAYER_PREVIOUS, () -> VitruviusLayerState.shared().stepLayer(-1)));
            BINDINGS.add(new Binding(Hotkeys.LAYER_SET_HERE, () -> {
                Minecraft mc = Minecraft.getInstance();
                if (mc.player == null) return;
                VitruviusLayerState state = VitruviusLayerState.shared();
                LayerView now = state.read();
                int coord = switch (now.axis()) {
                    case 0 -> mc.player.getBlockX();
                    case 2 -> mc.player.getBlockZ();
                    default -> mc.player.getBlockY();
                };
                state.write(now.at(coord));
            }));
            BINDINGS.add(new Binding(Hotkeys.EASY_PLACE_TOGGLE, EasyPlaceHandler::toggle));
            BINDINGS.add(new Binding(Hotkeys.PICK_BLOCK_FIRST, SchematicPickBlock::pickFromCrosshair));
            BINDINGS.add(new Binding(Hotkeys.PICK_BLOCK_LAST, SchematicPickBlock::pickFromCrosshair));
            BINDINGS.add(new Binding(Hotkeys.RERENDER_SCHEMATIC, VitruviusWorldRenderer::invalidateAll));
            BINDINGS.add(new Binding(Hotkeys.EXECUTE_OPERATION, () -> {
                Minecraft mc = Minecraft.getInstance();
                if (mc.player != null && mc.player.isCreative()) {
                    CreativePaste.pasteAll();
                }
            }));

            prevPressed = new boolean[BINDINGS.size()];

            ClientTickEvents.END_CLIENT_TICK.register(mc -> {
                if (mc.player == null || Compat.screen() != null) return;
                for (int i = 0; i < BINDINGS.size(); i++) {
                    Binding b = BINDINGS.get(i);
                    IKeybind kb = b.hotkey().getKeybind();
                    boolean down = kb != null && kb.isPressed();
                    if (down && !prevPressed[i]) {
                        try {
                            b.action().run();
                        } catch (Throwable t) {
                            System.out.println("[Vitruvius] Litematica shortcut failed: " + t);
                        }
                    }
                    prevPressed[i] = down;
                }
                syncFromLitematicaLayerRange();
            });
        }

        private static LayerView lastSyncedFromLitematica;

        private static void syncFromLitematicaLayerRange() {
            try {
                LayerRange r = DataManager.getRenderLayerRange();
                if (r == null) return;
                LayerView.Mode mode = switch (r.getLayerMode()) {
                    case SINGLE_LAYER -> LayerView.Mode.SINGLE;
                    case LAYER_RANGE -> LayerView.Mode.RANGE;
                    case ALL_BELOW -> LayerView.Mode.BELOW;
                    case ALL_ABOVE -> LayerView.Mode.ABOVE;
                    default -> LayerView.Mode.ALL;
                };
                int axis = switch (r.getAxis()) {
                    case X -> 0;
                    case Z -> 2;
                    default -> 1;
                };
                LayerView view = new LayerView(mode, axis, r.getLayerSingle(), r.getLayerAbove(), r.getLayerBelow(), r.getLayerRangeMin(), r.getLayerRangeMax());
                if (!view.equals(lastSyncedFromLitematica)) {
                    lastSyncedFromLitematica = view;
                    VitruviusLayerState.shared().write(view);
                }
            } catch (Throwable ignored) {
            }
        }
    }
}
