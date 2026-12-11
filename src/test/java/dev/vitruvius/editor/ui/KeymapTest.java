package dev.vitruvius.editor.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class KeymapTest {
    /** Ids the session handles itself rather than through {@link EditorActions#run}. */
    private static final Set<String> SESSION_IDS = Set.of("undo", "redo", "redo.alt", "save", "filter", "tool.select", "tool.move",
            "tool.rotate", "box", "edit.box", "add.menu", "snap.menu", "duplicate", "dup.linked", "delete", "delete.alt", "parent.set",
            "parent.clear", "lock", "unlock", "windows", "local", "frame", "frame.alt", "view.front", "view.back", "view.right", "view.left",
            "view.top", "view.bottom", "view.flip", "view.ortho", "view.orbit.left", "view.orbit.right", "view.orbit.up", "view.orbit.down",
            "view.pie", "panel.properties", "panel.maximize", "search", "move.menu", "select.grouped", "layer.pie", "layer.up", "layer.down",
            "layer.up.alt", "layer.down.alt", "layer.cursor", "layer.selection", "layer.all", "panel.assets");

    @Test
    void idsAreUniqueAndNoTwoDefaultsShareAKey() {
        Set<String> ids = new HashSet<>(), keys = new HashSet<>();
        for (Keymap.Binding b : Keymap.DEFAULTS) {
            assertTrue(ids.add(b.id()), "id twice: " + b.id());
            assertTrue(keys.add(b.key() + "/" + b.mods()), "two shortcuts on " + Keymap.text(b.key(), b.mods()) + ": " + b.id());
        }
    }

    @Test
    void nodeEditorKeysAreUniqueAndOnlyFoundThroughTheirIds() {
        Set<String> ids = new HashSet<>(), keys = new HashSet<>();
        for (Keymap.Binding b : Keymap.DEFAULTS) ids.add(b.id());
        for (Keymap.Binding b : Keymap.NODE_DEFAULTS) {
            assertTrue(ids.add(b.id()), "id twice: " + b.id());
            assertTrue(keys.add(b.key() + "/" + b.mods()), "two node shortcuts on " + Keymap.text(b.key(), b.mods()));
            assertTrue(Keymap.DEFAULT_LOOKUP.matches(b.id(), b.key(), b.mods()));
        }
        assertEquals("frame", Keymap.find(Keymap.DEFAULT_LOOKUP, Keymap.KEY_F, 0), "the scene editor keeps F");
        assertNull(Keymap.find(Keymap.DEFAULT_LOOKUP, Keymap.KEY_X, Keymap.CTRL), "node keys never reach the scene editor");
    }

    @Test
    void viewportHandleKeysAreUniqueAndHoudinis() {
        Set<String> ids = new HashSet<>(), keys = new HashSet<>();
        for (Keymap.Binding b : Keymap.DEFAULTS) ids.add(b.id());
        for (Keymap.Binding b : Keymap.NODE_DEFAULTS) ids.add(b.id());
        for (Keymap.Binding b : Keymap.VIEWPORT_DEFAULTS) {
            assertTrue(ids.add(b.id()), "id twice: " + b.id());
            assertTrue(keys.add(b.key() + "/" + b.mods()), "two viewport shortcuts on " + Keymap.text(b.key(), b.mods()));
            assertTrue(Keymap.DEFAULT_LOOKUP.matches(b.id(), b.key(), b.mods()));
        }
        assertEquals("T", Keymap.textOf("handle.move"));
        assertEquals("Insert", Keymap.textOf("handle.pivot"));
    }

    @Test
    void everyIdHasAHandler() {
        for (Keymap.Binding b : Keymap.DEFAULTS) {
            assertTrue(SESSION_IDS.contains(b.id()) || EditorActions.handles(b.id()), "nothing runs " + b.id());
        }
    }

    @Test
    void modifiersMustMatchExactly() {
        assertEquals("tool.move", Keymap.find(Keymap.DEFAULT_LOOKUP, Keymap.KEY_G, 0));
        assertEquals("t.clear.loc", Keymap.find(Keymap.DEFAULT_LOOKUP, Keymap.KEY_G, Keymap.ALT));
        assertEquals("assembly.create", Keymap.find(Keymap.DEFAULT_LOOKUP, Keymap.KEY_G, Keymap.CTRL));
        assertNull(Keymap.find(Keymap.DEFAULT_LOOKUP, Keymap.KEY_G, Keymap.CTRL | Keymap.ALT));
        assertEquals("unlock", Keymap.find(Keymap.DEFAULT_LOOKUP, Keymap.KEY_L, Keymap.ALT | Keymap.SHIFT));
    }

    @Test
    void superCountsAsCtrlAndCapsLockIsIgnored() {
        assertEquals("undo", Keymap.find(Keymap.DEFAULT_LOOKUP, Keymap.KEY_Z, 0x8));
        assertEquals("redo", Keymap.find(Keymap.DEFAULT_LOOKUP, Keymap.KEY_Z, 0x8 | Keymap.SHIFT));
        assertEquals("undo", Keymap.find(Keymap.DEFAULT_LOOKUP, Keymap.KEY_Z, Keymap.CTRL | 0x10));
    }

    @Test
    void ctrlPStaysFreeForLiskovsCommandPalette() {
        assertNull(Keymap.find(Keymap.DEFAULT_LOOKUP, Keymap.KEY_P, Keymap.CTRL));
    }

    @Test
    void blenderKeysForViewsMirrorAndSearch() {
        assertEquals("view.front", Keymap.find(Keymap.DEFAULT_LOOKUP, Keymap.KEY_KP_0 + 1, 0));
        assertEquals("view.back", Keymap.find(Keymap.DEFAULT_LOOKUP, Keymap.KEY_KP_0 + 1, Keymap.CTRL));
        assertEquals("view.ortho", Keymap.find(Keymap.DEFAULT_LOOKUP, Keymap.KEY_KP_0 + 5, 0));
        assertEquals("t.mirror", Keymap.find(Keymap.DEFAULT_LOOKUP, Keymap.KEY_M, Keymap.CTRL));
        assertEquals("move.menu", Keymap.find(Keymap.DEFAULT_LOOKUP, Keymap.KEY_M, 0));
        assertEquals("search", Keymap.find(Keymap.DEFAULT_LOOKUP, Keymap.KEY_F3, 0));
        assertEquals("Ctrl Space", Keymap.textOf("panel.maximize"));
        assertEquals("Num 7", Keymap.textOf("view.top"));
        assertEquals("layer.up", Keymap.find(Keymap.DEFAULT_LOOKUP, Keymap.KEY_PAGE_UP, 0));
        assertEquals("layer.down", Keymap.find(Keymap.DEFAULT_LOOKUP, Keymap.KEY_PAGE_DOWN, 0));
    }

    @Test
    void textReadsLikeTheMenus() {
        assertEquals("Shift Alt L", Keymap.text(Keymap.KEY_L, Keymap.ALT | Keymap.SHIFT));
        assertEquals("Num /", Keymap.text(Keymap.KEY_KP_DIVIDE, 0));
    }
}
