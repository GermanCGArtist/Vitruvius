package dev.vitruvius.editor.ui;

import java.util.List;

/**
 * The editor's shortcuts as data: one id per binding, with its default key. The ids are registered in Liskov's
 * shortcut registry (Liskov 0.3+), where players rebind them in the Shortcuts window; with an older Liskov the
 * defaults apply. Keys and modifiers are GLFW values. Pure: no Minecraft or Liskov types.
 */
public final class Keymap {
    private Keymap() {}

    public static final int SHIFT = 0x1, CTRL = 0x2, ALT = 0x4;

    // GLFW key codes (stable values from glfw3.h)
    static final int KEY_A = 65, KEY_B = 66, KEY_C = 67, KEY_D = 68, KEY_E = 69, KEY_F = 70, KEY_G = 71, KEY_H = 72, KEY_L = 76, KEY_M = 77,
            KEY_O = 79, KEY_P = 80, KEY_R = 82, KEY_S = 83, KEY_V = 86, KEY_W = 87, KEY_X = 88, KEY_Y = 89, KEY_Z = 90,
            KEY_TAB = 258, KEY_DELETE = 261, KEY_PAGE_UP = 266, KEY_PAGE_DOWN = 267, KEY_F2 = 291,
            KEY_KP_DECIMAL = 330, KEY_KP_DIVIDE = 331, KEY_SLASH = 47, KEY_N = 78, KEY_SPACE = 32, KEY_GRAVE = 96, KEY_HOME = 268,
            KEY_F3 = 292, KEY_KP_0 = 320, KEY_Q = 81, KEY_LEFT_BRACKET = 91, KEY_RIGHT_BRACKET = 93;

    /** One rebindable shortcut. */
    public record Binding(String id, String category, String label, int key, int mods) {}

    /** Every editor shortcut with its default, in the order the Shortcuts window lists them. */
    public static final List<Binding> DEFAULTS = List.of(
            new Binding("undo", "Edit", "Undo", KEY_Z, CTRL),
            new Binding("redo", "Edit", "Redo", KEY_Z, CTRL | SHIFT),
            new Binding("redo.alt", "Edit", "Redo (second key)", KEY_Y, CTRL),
            new Binding("save", "Edit", "Save all projects", KEY_S, CTRL),
            new Binding("filter", "Edit", "Find in Scene window", KEY_F, CTRL),
            new Binding("assembly.create", "Edit", "Create assembly", KEY_G, CTRL),
            new Binding("rename", "Edit", "Rename", KEY_F2, 0),
            new Binding("delete", "Edit", "Delete", KEY_X, 0),
            new Binding("delete.alt", "Edit", "Delete (second key)", KEY_DELETE, 0),
            new Binding("tool.select", "Transform", "Select tool", KEY_W, 0),
            new Binding("tool.move", "Transform", "Move (typed)", KEY_G, 0),
            new Binding("tool.rotate", "Transform", "Rotate (typed)", KEY_R, 0),
            new Binding("t.mirror", "Transform", "Mirror X", KEY_M, CTRL),
            new Binding("t.clear.loc", "Transform", "Clear location (to parent origin)", KEY_G, ALT),
            new Binding("t.clear.rot", "Transform", "Clear rotation", KEY_R, ALT),
            new Binding("duplicate", "Transform", "Duplicate", KEY_D, SHIFT),
            new Binding("dup.linked", "Transform", "Linked duplicate", KEY_D, ALT),
            new Binding("snap.menu", "Transform", "Snap menu (3D cursor)", KEY_S, SHIFT),
            new Binding("lock", "Transform", "Lock move and turn", KEY_L, ALT),
            new Binding("unlock", "Transform", "Unlock", KEY_L, ALT | SHIFT),
            new Binding("parent.set", "Transform", "Parent to active", KEY_P, SHIFT),
            new Binding("parent.clear", "Transform", "Clear parent", KEY_P, ALT),
            new Binding("move.menu", "Select", "Move to folder menu", KEY_M, 0),
            new Binding("select.grouped", "Select", "Select grouped menu", KEY_G, SHIFT),
            new Binding("box", "Select", "Box select", KEY_B, 0),
            new Binding("select.all", "Select", "Select all", KEY_A, 0),
            new Binding("select.none", "Select", "Select none", KEY_A, ALT),
            new Binding("add.menu", "Select", "Add menu", KEY_A, SHIFT),
            new Binding("edit.box", "Select", "Edit mode (box sides)", KEY_E, 0),
            new Binding("hide", "View", "Hide / show selection", KEY_H, 0),
            new Binding("show.hidden", "View", "Show everything hidden", KEY_H, ALT),
            new Binding("frame", "View", "Frame selected", KEY_F, 0),
            new Binding("frame.alt", "View", "Frame selected (second key)", KEY_KP_DECIMAL, 0),
            new Binding("local", "View", "Local view", KEY_KP_DIVIDE, 0),
            new Binding("windows", "View", "Hide / show windows", KEY_TAB, 0),
            new Binding("view.front", "View", "Front view (looking north)", KEY_KP_0 + 1, 0),
            new Binding("view.back", "View", "Back view", KEY_KP_0 + 1, CTRL),
            new Binding("view.right", "View", "Right view (looking west)", KEY_KP_0 + 3, 0),
            new Binding("view.left", "View", "Left view", KEY_KP_0 + 3, CTRL),
            new Binding("view.top", "View", "Top view", KEY_KP_0 + 7, 0),
            new Binding("view.bottom", "View", "Bottom view", KEY_KP_0 + 7, CTRL),
            new Binding("view.flip", "View", "Opposite side", KEY_KP_0 + 9, 0),
            new Binding("view.ortho", "View", "Perspective / orthographic", KEY_KP_0 + 5, 0),
            new Binding("view.orbit.left", "View", "Orbit left", KEY_KP_0 + 4, 0),
            new Binding("view.orbit.right", "View", "Orbit right", KEY_KP_0 + 6, 0),
            new Binding("view.orbit.up", "View", "Orbit up", KEY_KP_0 + 8, 0),
            new Binding("view.orbit.down", "View", "Orbit down", KEY_KP_0 + 2, 0),
            new Binding("view.pie", "View", "View pie menu", KEY_GRAVE, 0),
            new Binding("frame.all", "View", "Frame everything", KEY_HOME, 0),
            new Binding("panel.properties", "View", "Show / hide Properties (sidebar)", KEY_N, 0),
            new Binding("panel.maximize", "View", "Maximise the window under the pointer", KEY_SPACE, CTRL),
            new Binding("search", "View", "Search every command", KEY_F3, 0),
            new Binding("panel.assets", "View", "Show / hide the asset browser", KEY_A, CTRL | SHIFT),
            new Binding("layer.pie", "Layers", "Layer pie (Litematica render layers)", KEY_Q, ALT),
            new Binding("layer.up", "Layers", "Layer / range up", KEY_PAGE_UP, 0),
            new Binding("layer.down", "Layers", "Layer / range down", KEY_PAGE_DOWN, 0),
            new Binding("layer.up.alt", "Layers", "Layer / range up (])", KEY_RIGHT_BRACKET, 0),
            new Binding("layer.down.alt", "Layers", "Layer / range down ([)", KEY_LEFT_BRACKET, 0),
            new Binding("layer.cursor", "Layers", "Layer to the 3D cursor", KEY_RIGHT_BRACKET, SHIFT),
            new Binding("layer.selection", "Layers", "Layer range around the selection", KEY_LEFT_BRACKET, SHIFT),
            new Binding("layer.all", "Layers", "Show all layers", KEY_Q, ALT | SHIFT),
            new Binding("front.forward", "Front order", "Bring forward", KEY_PAGE_UP, CTRL),
            new Binding("front.front", "Front order", "Bring to front", KEY_PAGE_UP, CTRL | SHIFT),
            new Binding("front.backward", "Front order", "Send backward", KEY_PAGE_DOWN, CTRL),
            new Binding("front.back", "Front order", "Send to back", KEY_PAGE_DOWN, CTRL | SHIFT));

    /**
     * The assembly workbench's node graph keys (Blender's node editor) that the scene editor has no use for. They are a
     * list of their own because they share keys with scene shortcuts (F, H, Tab): the graph has the pointer then. The
     * graph also uses these shared ids: add.menu, delete, delete.alt, duplicate, tool.move, select.all, select.none, box,
     * rename, assembly.create (group), frame.all, frame.alt, panel.properties, undo, redo, save and the numpad views.
     */
    public static final List<Binding> NODE_DEFAULTS = List.of(
            new Binding("node.save.as", "File", "Save assembly as", KEY_S, CTRL | SHIFT),
            new Binding("node.copy", "Node editor", "Copy selected nodes", KEY_C, CTRL),
            new Binding("node.paste", "Node editor", "Paste nodes", KEY_V, CTRL),
            new Binding("node.preview", "Node editor", "Set display flag", KEY_R, 0),
            new Binding("node.knife", "Node editor", "Arm wire cutting", KEY_Y, 0),
            new Binding("node.arrange", "Node editor", "Arrange selected nodes", KEY_L, 0),
            new Binding("node.netbox", "Node editor", "Create network box", KEY_O, SHIFT),
            new Binding("node.parameters", "Node editor", "Toggle parameters", KEY_P, 0),
            new Binding("node.link", "Node editor", "Make links between selected nodes", KEY_F, 0),
            new Binding("node.dissolve", "Node editor", "Dissolve (delete and reconnect)", KEY_X, CTRL),
            new Binding("node.collapse", "Node editor", "Collapse / expand nodes", KEY_H, 0),
            new Binding("node.bypass", "Node editor", "Bypass / enable nodes", KEY_Q, 0),
            new Binding("node.ungroup", "Node editor", "Ungroup assembly node", KEY_G, CTRL | ALT),
            new Binding("node.group.edit", "Node editor", "Enter / leave assembly node", KEY_TAB, 0),
            new Binding("node.group.exit", "Node editor", "Leave assembly node", KEY_TAB, CTRL));

    /** Keys of spline edit mode. They apply only while the pointer is over the workbench viewport and that mode is on. */
    public static final List<Binding> SPLINE_DEFAULTS = List.of(
            new Binding("spline.edit", "Spline", "Enter / leave spline edit mode", KEY_TAB, 0),
            new Binding("spline.move", "Spline", "Move", KEY_G, 0),
            new Binding("spline.extrude", "Spline", "Extrude", KEY_E, 0),
            new Binding("spline.duplicate", "Spline", "Duplicate points", KEY_D, SHIFT),
            new Binding("spline.rotate", "Spline", "Rotate", KEY_R, 0),
            new Binding("spline.scale", "Spline", "Scale", KEY_S, 0),
            new Binding("spline.draw", "Spline", "Draw more points", KEY_D, 0),
            new Binding("spline.insert", "Spline", "Insert a point after the active one", KEY_W, 0),
            new Binding("spline.delete", "Spline", "Delete points", KEY_X, 0),
            new Binding("spline.delete.alt", "Spline", "Delete points (second key)", KEY_DELETE, 0),
            new Binding("spline.dissolve", "Spline", "Dissolve redundant points", KEY_X, CTRL),
            new Binding("spline.all", "Spline", "Select all", KEY_A, 0),
            new Binding("spline.none", "Spline", "Select none", KEY_A, ALT),
            new Binding("spline.box", "Spline", "Box select", KEY_B, 0),
            new Binding("spline.mode", "Spline", "Points / segments / whole spline", KEY_M, 0),
            new Binding("spline.close", "Spline", "Close / open the spline", KEY_C, ALT),
            new Binding("spline.reverse", "Spline", "Reverse direction", KEY_R, SHIFT),
            new Binding("spline.xray", "Spline", "See points through blocks", KEY_Z, ALT),
            new Binding("spline.focus", "Spline", "Look at the active point", KEY_F, 0),
            new Binding("spline.axis.x", "Spline", "During an operation: X axis (Shift: lock X)", KEY_X, 0),
            new Binding("spline.axis.y", "Spline", "During an operation: Y axis (Shift: lock Y)", KEY_Y, 0),
            new Binding("spline.axis.z", "Spline", "During an operation: Z axis (Shift: lock Z)", KEY_Z, 0),
            new Binding("spline.plane", "Spline", "While drawing: next construction plane", KEY_P, 0));

    /** Whether a key with modifiers is bound to an id (Liskov's registry, or the defaults). */
    public interface Lookup {
        boolean matches(String id, int key, int mods);
    }

    /** The defaults only. */
    public static final Lookup DEFAULT_LOOKUP = (id, key, mods) -> {
        for (Binding b : DEFAULTS) if (b.id().equals(id) && b.key() == key && b.mods() == normalize(mods)) return true;
        for (Binding b : NODE_DEFAULTS) if (b.id().equals(id) && b.key() == key && b.mods() == normalize(mods)) return true;
        for (Binding b : SPLINE_DEFAULTS) if (b.id().equals(id) && b.key() == key && b.mods() == normalize(mods)) return true;
        return false;
    };

    /** Shift, Ctrl and Alt only; Super (Cmd) counts as Ctrl. */
    public static int normalize(int glfwMods) {
        int m = glfwMods & (SHIFT | CTRL | ALT);
        if ((glfwMods & 0x8) != 0) m |= CTRL;
        return m;
    }

    /** The id the key runs, or null. The first binding in {@link #DEFAULTS} order wins on a clash. */
    public static String find(Lookup lookup, int key, int mods) {
        for (Binding b : DEFAULTS) if (lookup.matches(b.id(), key, mods)) return b.id();
        return null;
    }

    /** The default key of an id as menu text ("Ctrl Z"), or "" when there is none. */
    public static String textOf(String id) {
        for (Binding b : DEFAULTS) if (b.id().equals(id)) return text(b.key(), b.mods());
        return "";
    }

    /** "Shift+Alt+L" style text of a binding, for menus. */
    public static String text(int key, int mods) {
        StringBuilder sb = new StringBuilder();
        if ((mods & CTRL) != 0) sb.append("Ctrl ");
        if ((mods & SHIFT) != 0) sb.append("Shift ");
        if ((mods & ALT) != 0) sb.append("Alt ");
        sb.append(keyName(key));
        return sb.toString();
    }

    static String keyName(int key) {
        if (key >= 65 && key <= 90) return String.valueOf((char) key);
        if (key >= 48 && key <= 57) return String.valueOf((char) key);
        if (key >= KEY_KP_0 && key <= KEY_KP_0 + 9) return "Num " + (key - KEY_KP_0);
        return switch (key) {
            case KEY_TAB -> "Tab";
            case KEY_DELETE -> "Delete";
            case KEY_PAGE_UP -> "PgUp";
            case KEY_PAGE_DOWN -> "PgDn";
            case KEY_F2 -> "F2";
            case KEY_KP_DECIMAL -> "Num .";
            case KEY_KP_DIVIDE -> "Num /";
            case KEY_SLASH -> "/";
            case KEY_N -> "N";
            case KEY_SPACE -> "Space";
            case KEY_GRAVE -> "`";
            case KEY_HOME -> "Home";
            case KEY_F3 -> "F3";
            case KEY_LEFT_BRACKET -> "[";
            case KEY_RIGHT_BRACKET -> "]";
            default -> "#" + key;
        };
    }
}
