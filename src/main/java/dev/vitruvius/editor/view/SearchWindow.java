package dev.vitruvius.editor.view;

import dev.liskov.ui.theme.MubTheme;
import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.ui.CommandSearch;
import dev.vitruvius.editor.ui.EditorActions;
import dev.vitruvius.editor.ui.Keymap;
import dev.vitruvius.editor.ui.MenuModel;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiKey;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImString;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * F3: search every command, as in Blender. Lists the editor shortcuts and the entries of the menus that fit the
 * current selection; type to filter, Up/Down to choose, Enter or a click to run, Esc or a click outside to close.
 */
public final class SearchWindow {
    private SearchWindow() {}

    private static final ImString QUERY = new ImString(128);
    private static List<CommandSearch.Entry> entries;
    private static int sel, frames;

    public static void draw(EditorSession s) {
        if (entries == null) {
            entries = collect(s);
            QUERY.set("");
            sel = 0;
            frames = 0;
        }
        float sc = Ui.s();
        var vp = ImGui.getMainViewport();
        ImGui.setNextWindowPos(vp.getPosX() + vp.getSizeX() * 0.5f, vp.getPosY() + 90 * sc, ImGuiCond.Always, 0.5f, 0f);
        ImGui.setNextWindowSize(520 * sc, 0);
        ImGui.pushStyleColor(ImGuiCol.WindowBg, Ui.c(MubTheme.PANEL, 0.98f));
        ImGui.pushStyleColor(ImGuiCol.Border, Ui.c(MubTheme.ACCENT));
        boolean close = false;
        if (ImGui.begin("##vit_search", ImGuiWindowFlags.NoTitleBar | ImGuiWindowFlags.NoResize | ImGuiWindowFlags.NoMove
                | ImGuiWindowFlags.NoSavedSettings | ImGuiWindowFlags.AlwaysAutoResize | ImGuiWindowFlags.NoDocking)) {
            if (frames++ == 0) ImGui.setKeyboardFocusHere();
            ImGui.setNextItemWidth(-1);
            ImGui.inputTextWithHint("##q", "Search commands…", QUERY);
            List<CommandSearch.Entry> hits = CommandSearch.rank(QUERY.get(), entries, 14);
            if (sel >= hits.size()) sel = Math.max(0, hits.size() - 1);
            if (ImGui.isKeyPressed(ImGuiKey.DownArrow)) sel = Math.min(hits.size() - 1, sel + 1);
            if (ImGui.isKeyPressed(ImGuiKey.UpArrow)) sel = Math.max(0, sel - 1);
            CommandSearch.Entry run = null;
            if ((ImGui.isKeyPressed(ImGuiKey.Enter) || ImGui.isKeyPressed(ImGuiKey.KeypadEnter)) && !hits.isEmpty()) run = hits.get(sel);
            if (ImGui.isKeyPressed(ImGuiKey.Escape)) close = true;
            for (int i = 0; i < hits.size(); i++) {
                CommandSearch.Entry e = hits.get(i);
                ImGui.pushID(i);
                if (ImGui.selectable(e.label() + "##e", i == sel)) run = e;
                if (ImGui.isItemHovered() && ImGui.getIO().getMouseDelta().x != 0) sel = i;
                float right = ImGui.getWindowContentRegionMaxX() + ImGui.getWindowPosX();
                String tail = (e.where().isEmpty() ? "" : e.where()) + (e.shortcut().isEmpty() ? "" : "   " + e.shortcut());
                ImGui.sameLine(0, 0);
                float tw = ImGui.calcTextSizeX(tail);
                ImGui.setCursorScreenPos(right - tw, ImGui.getCursorScreenPosY());
                ImGui.textColored(Ui.c(MubTheme.DIM), tail);
                ImGui.popID();
            }
            if (hits.isEmpty()) ImGui.textColored(Ui.c(MubTheme.DIM), "No command matches");
            if (frames > 2 && !ImGui.isWindowFocused(imgui.flag.ImGuiFocusedFlags.RootAndChildWindows)) close = true;
            if (run != null) {
                close = true;
                CommandSearch.Entry r = run;
                s.searchOpen = false;
                entries = null;
                ImGui.end();
                ImGui.popStyleColor(2);
                r.run().run();
                return;
            }
        }
        ImGui.end();
        ImGui.popStyleColor(2);
        if (close) {
            s.searchOpen = false;
            entries = null;
        }
    }

    /** The commands on offer now: every shortcut, then the menu entries for the selection (one entry per id). */
    public static List<CommandSearch.Entry> collect(EditorSession s) {
        List<CommandSearch.Entry> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Keymap.Binding b : Keymap.DEFAULTS) {
            if (b.id().equals("search") || b.id().endsWith(".alt")) continue;
            seen.add(b.id());
            out.add(new CommandSearch.Entry(b.label(), b.category(), Keymap.text(b.key(), b.mods()), () -> s.runShortcut(b.id())));
        }
        List<Node> nodes = new ArrayList<>();
        for (var id : s.selection.ids()) {
            Node n = s.scene().byId(id);
            if (n != null) nodes.add(n);
        }
        boolean hasHidden = false;
        for (Node n : s.scene().allNodes()) if (n.hidden()) hasHidden = true;
        var undo = s.undoStack();
        MenuModel.Ctx ctx = new MenuModel.Ctx(s.scene(), nodes, undo.undoLabel().orElse(null), undo.redoLabel().orElse(null), hasHidden, s.localView);
        List<MenuModel.Item> menu = new ArrayList<>(nodes.isEmpty() ? MenuModel.viewport(ctx) : MenuModel.forSelection(ctx));
        menu.addAll(MenuModel.addItems(true, ""));
        for (MenuModel.Item i : MenuModel.flatten(menu)) {
            if (!i.enabled() || i.submenu() || i.separator() || i.header() || !EditorActions.handles(i.id()) || !seen.add(i.id())) continue;
            String where = i.id().startsWith("add.") ? "Add" : "Menu";
            out.add(new CommandSearch.Entry(i.label().strip(), where, i.shortcut() == null ? "" : i.shortcut(), () -> s.actions.run(i.id())));
        }
        return out;
    }
}
