package dev.vitruvius.compat.litematica;

import dev.vitruvius.heavymatica.core.Box3i;
import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.selection.AreaSelection;
import fi.dy.masa.litematica.selection.Box;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.List;

/**
 * Optional Litematica area selection bridge for creating Heavymatic presets.
 * Only resolves {@code fi.dy.masa.*} classes when Litematica is loaded at runtime.
 */
public final class LitematicaSelectionBridge {
    private LitematicaSelectionBridge() {}

    public static boolean available() {
        return FabricLoader.getInstance().isModLoaded("litematica");
    }

    public static List<Box3i> selectionBoxes() {
        if (!available()) return List.of();
        try {
            return Impl.selectionBoxes();
        } catch (RuntimeException | LinkageError e) {
            return List.of();
        }
    }

    /** Isolated inner class so {@code fi.dy.masa.*} is never resolved when Litematica is absent. */
    private static final class Impl {
        static List<Box3i> selectionBoxes() {
            List<Box3i> out = new ArrayList<>();
            AreaSelection sel = DataManager.getSelectionManager().getCurrentSelection();
            if (sel == null) return out;
            for (Box b : sel.getAllSubRegionBoxes()) {
                BlockPos p1 = b.getPos1(), p2 = b.getPos2();
                if (p1 == null || p2 == null) continue;
                out.add(Box3i.of(p1.getX(), p1.getY(), p1.getZ(), p2.getX(), p2.getY(), p2.getZ()));
            }
            return out;
        }
    }
}
