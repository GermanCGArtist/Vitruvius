package dev.vitruvius.editor.mc;

import dev.vitruvius.scene.LiveScene;

/** Lets tests of other packages run the rule pass of the {@link Reconciler}. */
public final class RulesAccess {
    private RulesAccess() {}

    public static void sync(LiveScene live, ReconcileCore core) {
        Reconciler.syncRules(live, core.cellRefs(), core.wireRefs());
    }
}
