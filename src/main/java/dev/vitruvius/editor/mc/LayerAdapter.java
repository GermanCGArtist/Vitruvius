package dev.vitruvius.editor.mc;

import dev.vitruvius.editor.ui.LayerView;
import dev.vitruvius.render.VitruviusLayerState;

/**
 * Delegates render-layer state to the standalone {@link VitruviusLayerState}.
 */
public final class LayerAdapter {
    private LayerAdapter() {}

    public static LayerView read() {
        return VitruviusLayerState.shared().read();
    }

    public static void write(LayerView v) {
        if (v != null) {
            VitruviusLayerState.shared().write(v);
        }
    }

    public static boolean shows(int x, int y, int z) {
        return VitruviusLayerState.shared().shows(x, y, z);
    }
}
