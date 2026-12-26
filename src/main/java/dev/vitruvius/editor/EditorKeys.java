package dev.vitruvius.editor;

import dev.vitruvius.editor.ui.Keymap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Puts the editor shortcuts ({@link Keymap#DEFAULTS}) into Liskov's shortcut registry, so they show and can be
 * rebound in Liskov's Shortcuts window under "Vitruvius", and asks the registry which shortcut a key is. Liskov
 * before 0.3 has no registry: then the defaults apply.
 */
final class EditorKeys {
    private static final Logger LOG = LoggerFactory.getLogger("vitruvius-editor");
    static final String PREFIX = "vitruvius.editor.";

    private static Keymap.Lookup lookup;

    private EditorKeys() {}

    static Keymap.Lookup lookup() {
        Keymap.Lookup l = lookup;
        if (l != null) return l;
        try {
            l = register();
        } catch (LinkageError e) {
            LOG.info("[vitruvius] Liskov has no shortcut registry (before 0.3): editor keys use their defaults");
            l = Keymap.DEFAULT_LOOKUP;
        }
        lookup = l;
        return l;
    }

    private static Keymap.Lookup register() {
        var reg = dev.liskov.ui.shortcut.ShortcutRegistry.get();
        reg.init();
        for (Keymap.Binding b : Keymap.DEFAULTS) {
            reg.register(new dev.liskov.ui.shortcut.ShortcutRegistry.ShortcutSpec(PREFIX + b.id(), "vitruvius", "Vitruvius",
                    "Editor · " + b.category(), b.label(), "In the Vitruvius editor (F6): " + b.label(), b.key(), b.mods(), true, null));
        }
        for (Keymap.Binding b : Keymap.NODE_DEFAULTS) {
            reg.register(new dev.liskov.ui.shortcut.ShortcutRegistry.ShortcutSpec(PREFIX + b.id(), "vitruvius", "Vitruvius",
                    "Assembly workbench · " + b.category(), b.label(), "In the assembly workbench's node graph: " + b.label(), b.key(), b.mods(), true, null));
        }
        for (Keymap.Binding b : Keymap.SPLINE_DEFAULTS) {
            reg.register(new dev.liskov.ui.shortcut.ShortcutRegistry.ShortcutSpec(PREFIX + b.id(), "vitruvius", "Vitruvius",
                    "Assembly workbench · " + b.category(), b.label(), "In spline edit mode, over the workbench viewport: " + b.label(), b.key(), b.mods(), true, null));
        }
        return (id, key, mods) -> reg.matches(PREFIX + id, key, Keymap.normalize(mods));
    }
}
