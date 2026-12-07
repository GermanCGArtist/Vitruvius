package dev.vitruvius.scene;

import dev.vitruvius.editor.core.Box;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Read-only view of evaluated blocks within a bounding box in {@link LiveScene}.
 */
public interface LiveBlockView {
    String blockStateAt(int x, int y, int z);

    Box bounds();

    long version();

    default void forEachBlock(LiveScene.BlockConsumer consumer) {
        Box b = bounds();
        if (b.volume() == 0) return;
        for (int y = b.min().y(); y < b.maxExclusive().y(); y++) {
            for (int z = b.min().z(); z < b.maxExclusive().z(); z++) {
                for (int x = b.min().x(); x < b.maxExclusive().x(); x++) {
                    String s = blockStateAt(x, y, z);
                    if (s != null && !dev.vitruvius.schematic.BlockPaletteGrid.isAir(s)) {
                        consumer.accept(x, y, z, s);
                    }
                }
            }
        }
    }

    default Map<String, Integer> blockCounts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        forEachBlock((x, y, z, state) -> counts.merge(state, 1, Integer::sum));
        return counts;
    }
}
