package dev.vitruvius.compat.liskov;

import dev.vitruvius.render.VitruviusLayerState;
import dev.vitruvius.scene.LiveScene;
import dev.vitruvius.shape.mc.BlockParsing;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Feeds Vitruvius' placements to the Liskov Extras printer, so it prints without Litematica.
 * Declared as the {@code liskov_printer_schematic} entrypoint in fabric.mod.json; Liskov Extras finds it by that
 * key, so neither mod needs the other at compile time. Answers {@code null} where nothing should be printed:
 * scene rendering off, hidden by the layer view, or air.
 */
public final class LiskovPrinterSchematic implements Function<BlockPos, BlockState> {
    private static final int CACHE_LIMIT = 4096;
    private final Map<String, BlockState> parsed = new ConcurrentHashMap<>();

    @Override
    public BlockState apply(BlockPos pos) {
        LiveScene scene = LiveScene.shared();
        if (pos == null || !scene.isRenderingEnabled()) return null;
        int x = pos.getX(), y = pos.getY(), z = pos.getZ();
        if (!VitruviusLayerState.shared().shows(x, y, z)) return null;
        String state = scene.blockStateAt(x, y, z);
        if (state == null || state.isEmpty()) return null;
        BlockState cached = parsed.get(state);
        if (cached != null) return cached.isAir() ? null : cached;
        BlockState s = BlockParsing.parse(state);
        if (s == null) return null;
        if (parsed.size() >= CACHE_LIMIT) parsed.clear();
        parsed.put(state, s);
        return s.isAir() ? null : s;
    }
}
