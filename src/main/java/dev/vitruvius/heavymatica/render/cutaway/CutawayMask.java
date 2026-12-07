package dev.vitruvius.heavymatica.render.cutaway;

import dev.vitruvius.heavymatica.Heavymatica;
import dev.vitruvius.heavymatica.core.Box3i;
import dev.vitruvius.heavymatica.core.HeavymaticRegion;
import dev.vitruvius.heavymatica.place.CutawayMode;
import dev.vitruvius.heavymatica.place.HeavymaticPlacement;
import dev.vitruvius.heavymatica.place.PlacementStore;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

import java.util.ArrayList;
import java.util.List;

/**
 * The terrain cutaway mask. Only the chunk-section MESHER consults it (CutawayRegionMixin, or SodiumCutawayMixin with Sodium); the world data
 * (ClientLevel / Level#getBlockState) is never touched.
 */
public final class CutawayMask {
    public static final int CUTAWAY_SKY_LIGHT = 15;
    public static final int CUTAWAY_BLOCK_LIGHT = 12;

    private static volatile CutawayIndex current = CutawayIndex.EMPTY;
    private static boolean pending;
    private static Object lastLevel;
    private static boolean arrayCutsEnabled = true;
    private static List<Box3i> lastArrayCuts = List.of();
    private static int tickCount;

    private CutawayMask() {}

    /** Called from the mesher threads. */
    public static boolean cut(int x, int y, int z) {
        return current.cut(x, y, z);
    }

    /** What the mesher sees at a cut position: the block's fluid alone (air, water or lava). Mesher threads. */
    public static BlockState fluidOnly(BlockState real) {
        if (real == null) return Blocks.AIR.defaultBlockState();
        FluidState f = real.getFluidState();
        return f.isEmpty() ? Blocks.AIR.defaultBlockState() : f.createLegacyBlock();
    }

    /** Boosted light level inside a cutaway cavity so exposed underground walls stay readable without Fullbright. */
    public static int cutawayLight(LightLayer layer, int real) {
        return Math.max(real, layer == LightLayer.SKY ? CUTAWAY_SKY_LIGHT : CUTAWAY_BLOCK_LIGHT);
    }

    /** Boosted raw brightness inside a cutaway cavity (accounts for skyDarken at night or in caves). */
    public static int cutawayRawLight(int real, int skyDarken) {
        return Math.max(real, Math.max(CUTAWAY_SKY_LIGHT - skyDarken, CUTAWAY_BLOCK_LIGHT));
    }

    public static void init() {
        PlacementStore.addListener(() -> pending = true);
        ClientTickEvents.END_CLIENT_TICK.register(CutawayMask::tick);
    }

    private static List<Box3i> arrayCuts() {
        if (!arrayCutsEnabled) return List.of();
        try {
            return dev.vitruvius.heavymatica.ui.ProxySync.arrayCutBoxes();
        } catch (Throwable t) {
            arrayCutsEnabled = false;
            Heavymatica.LOGGER.warn("Editor arrayed heavymatics left out of the cutaway: {}", t.toString());
            return List.of();
        }
    }

    private static void tick(Minecraft mc) {
        if (arrayCutsEnabled && ++tickCount % 10 == 0 && !pending && !arrayCuts().equals(lastArrayCuts)) pending = true;
        if (mc.level != lastLevel) {
            lastLevel = mc.level;
            if (mc.level != null) pending = true;   // new world: remesh whatever the mask now covers
        }
        if (!pending) return;
        pending = false;
        rebuild(mc);
    }

    private static void rebuild(Minecraft mc) {
        List<Box3i> cuts = new ArrayList<>();
        for (HeavymaticPlacement p : PlacementStore.renderables()) {
            if (!p.enabled() || !p.cutaway().cutsTerrain()) continue;
            for (HeavymaticRegion r : p.spec().regions()) {
                if (!r.role().cutsTerrain() || !p.isRegionVisible(r.name())) continue;
                cuts.addAll(p.worldBoxes(r.name()));
            }
        }
        List<Box3i> extra = arrayCuts();
        cuts.addAll(extra);
        lastArrayCuts = extra;
        CutawayIndex old = current;
        CutawayIndex next;
        try {
            next = CutawayIndex.of(cuts);
        } catch (IllegalArgumentException e) {
            Heavymatica.LOGGER.warn("Cutaway skipped: {}", e.getMessage());
            next = CutawayIndex.EMPTY;
        }
        current = next;   // publish before marking dirty so re-meshing sees the new mask
        if (mc.levelRenderer == null || mc.level == null) return;
        long[] dirty = CutawayIndex.withNeighbors(CutawayIndex.dirtyUnion(old, next));
        for (long k : dirty) {
            int sx = CutawayIndex.keyX(k), sy = CutawayIndex.keyY(k), sz = CutawayIndex.keyZ(k);
            mc.level.setSectionRangeDirty(sx, sy, sz, sx, sy, sz);
        }
    }
}
