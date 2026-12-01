package dev.vitruvius.editor.mc;

import dev.vitruvius.editor.ui.LayerView;
import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.malilib.util.LayerMode;
import fi.dy.masa.malilib.util.position.LayerRange;
import net.minecraft.core.Direction;

/**
 * The only place that touches Litematica's render layers ({@code DataManager.getRenderLayerRange()}): reads them as a
 * {@link LayerView} and writes one back through the same setters Litematica's own Render Layers screen uses, so its
 * renderer, its hotkeys and its saved settings all see the change.
 */
public final class LayerAdapter {
    private LayerAdapter() {}

    private static LayerRange range() {
        return DataManager.getRenderLayerRange();
    }

    public static LayerView read() {
        LayerRange r = range();
        if (r == null) return LayerView.all();
        LayerView.Mode m = switch (r.getLayerMode()) {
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
        return new LayerView(m, axis, r.getLayerSingle(), r.getLayerAbove(), r.getLayerBelow(), r.getLayerRangeMin(), r.getLayerRangeMax());
    }

    /** Writes every field that differs; Litematica redraws the changed layers itself. */
    public static void write(LayerView v) {
        LayerRange r = range();
        if (r == null) return;
        LayerView now = read();
        if (now.axis() != v.axis()) r.setAxis(v.axis() == 0 ? Direction.Axis.X : v.axis() == 2 ? Direction.Axis.Z : Direction.Axis.Y);
        if (now.single() != v.single()) r.setLayerSingle(v.single());
        if (now.above() != v.above()) r.setLayerAbove(v.above());
        if (now.below() != v.below()) r.setLayerBelow(v.below());
        if (now.min() != v.min() || now.max() != v.max()) {
            // widen first so min never passes max on the way
            if (v.max() >= now.max()) {
                r.setLayerRangeMax(v.max());
                r.setLayerRangeMin(v.min());
            } else {
                r.setLayerRangeMin(v.min());
                r.setLayerRangeMax(v.max());
            }
        }
        if (now.mode() != v.mode()) {
            r.setLayerMode(switch (v.mode()) {
                case SINGLE -> LayerMode.SINGLE_LAYER;
                case RANGE -> LayerMode.LAYER_RANGE;
                case BELOW -> LayerMode.ALL_BELOW;
                case ABOVE -> LayerMode.ALL_ABOVE;
                case ALL -> LayerMode.ALL;
            });
        }
    }

    /** Whether Litematica shows a block with the current layers. */
    public static boolean shows(int x, int y, int z) {
        LayerRange r = range();
        return r == null || r.isPositionWithinRange(x, y, z);
    }
}
