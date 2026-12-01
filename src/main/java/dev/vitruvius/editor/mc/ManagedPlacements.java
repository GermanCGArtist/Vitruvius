package dev.vitruvius.editor.mc;

import fi.dy.masa.litematica.render.OverlayRenderer;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacement;

import java.util.Set;

/**
 * The Litematica placements Vitruvius made (objects, array copies, instance and linked parts), so Litematica's own
 * placement boxes can leave them out: Litematica draws a box outline for every enabled placement every frame, one
 * draw call each, which made 1200 objects cost about 120 ms a frame. Vitruvius draws its own outlines (the selection
 * and what is under the pointer). Placements of other mods and the player's own are not touched. A setting
 * ({@link #setHideBoxes}) brings the boxes back.
 */
public final class ManagedPlacements {
    private ManagedPlacements() {}

    private static volatile Set<String> ids = Set.of();
    private static volatile boolean hideBoxes = true;

    /** After each reconcile pass: the placement ids now in use. Refreshes Litematica's box list when they changed. */
    public static void publish(Set<String> now) {
        if (now.equals(ids)) return;
        ids = Set.copyOf(now);
        if (hideBoxes) refresh();
    }

    public static boolean hideBoxes() {
        return hideBoxes;
    }

    public static void setHideBoxes(boolean on) {
        if (hideBoxes == on) return;
        hideBoxes = on;
        refresh();
    }

    /** Whether Litematica should leave out this placement's boxes. */
    public static boolean hides(SchematicPlacement p) {
        return hideBoxes && p != null && ids.contains(p.getHashId().toString());
    }

    public static int count() {
        return ids.size();
    }

    private static void refresh() {
        try {
            OverlayRenderer.getInstance().updatePlacementCache();
        } catch (RuntimeException | LinkageError ignored) {
            // Litematica not ready yet: its next update applies the filter
        }
    }
}
