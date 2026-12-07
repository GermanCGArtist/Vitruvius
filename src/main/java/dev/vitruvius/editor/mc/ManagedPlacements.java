package dev.vitruvius.editor.mc;

import java.util.Set;

/**
 * Tracks the placement IDs currently managed by the editor reconciler.
 */
public final class ManagedPlacements {
    private ManagedPlacements() {}

    private static volatile Set<String> ids = Set.of();
    private static volatile boolean hideBoxes = true;

    public static void publish(Set<String> now) {
        if (now == null || now.equals(ids)) return;
        ids = Set.copyOf(now);
    }

    public static boolean hideBoxes() {
        return hideBoxes;
    }

    public static void setHideBoxes(boolean on) {
        hideBoxes = on;
    }

    public static int count() {
        return ids.size();
    }
}
