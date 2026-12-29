package dev.vitruvius.editor.view;

import dev.liskov.ui.theme.MubTheme;
import dev.liskov.ui.host.LiskovUiHost;
import dev.vitruvius.editor.EditorMode;
import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.EditorSession.Tool;
import dev.vitruvius.editor.cam.EditorCamera;
import dev.vitruvius.editor.cam.SpectatorFollow;
import dev.vitruvius.editor.core.ArrayCells;
import dev.vitruvius.editor.core.ArrayModifier;
import dev.vitruvius.editor.core.AssemblyNode;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Modifier;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.ObjectNode;
import dev.vitruvius.editor.core.ProjectNode;
import dev.vitruvius.editor.gizmo.Pivots;
import dev.vitruvius.editor.ui.MenuModel;
import dev.vitruvius.editor.world.Gizmo;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.ImGuiViewport;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiStyleVar;
import imgui.flag.ImGuiWindowFlags;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * The editor chrome (DESIGN 5 and 6): the toolbar at the top (mode chip, Add, tools, Mirror, Snap/Pivot/Local view,
 * Undo/Redo, Windows, Push, quick guide) that narrows in three steps (labels, key caps, overflow menu), the status
 * bar with hints per mode and the selection summary, and the fly HUD. Without Litematica (no session) only the mode
 * chip and the navigation hints show.
 */
public final class EditorChrome {
    private static final int FIXED = ImGuiWindowFlags.NoDocking | ImGuiWindowFlags.NoMove | ImGuiWindowFlags.NoResize
            | ImGuiWindowFlags.NoTitleBar | ImGuiWindowFlags.NoSavedSettings | ImGuiWindowFlags.NoScrollbar
            | ImGuiWindowFlags.NoScrollWithMouse | ImGuiWindowFlags.NoCollapse;

    private record Hint(String[] caps, String verb) {
        static Hint of(String verb, String... caps) { return new Hint(caps, verb); }
    }

    private static final List<Hint> HINTS_IDLE = List.of(
            Hint.of("select", "LMB"),
            Hint.of("orbit", "MMB"),
            Hint.of("pan", "Shift", "MMB"),
            Hint.of("zoom", "Wheel"),
            Hint.of("fly", "hold RMB"),
            Hint.of("menu", "RMB"),
            Hint.of("add", "Shift", "A"),
            Hint.of("leave", "F6"));

    private static final List<Hint> HINTS_SELECTED = List.of(
            Hint.of("move", "G"),
            Hint.of("rotate", "R"),
            Hint.of("mirror", "Ctrl M"),
            Hint.of("duplicate", "Shift", "D"),
            Hint.of("hide", "H"),
            Hint.of("delete", "X"),
            Hint.of("frame", "F"),
            Hint.of("menu", "RMB"));

    private static final List<Hint> HINTS_FLY = List.of(
            Hint.of("move", "W", "A", "S", "D"),
            Hint.of("down/up", "Q", "E"),
            Hint.of("fast", "Shift"),
            Hint.of("speed", "Wheel"),
            Hint.of("stop", "release RMB"));

    private static final List<Hint> HINTS_RENAME = List.of(Hint.of("rename", "Enter"), Hint.of("cancel", "Esc"));

    private static final List<Hint> HINTS_TREE_DRAG = List.of(
            Hint.of("reorder: drop between rows", "drag"),
            Hint.of("move in: drop on a folder, project or local assembly", "drag"),
            Hint.of("cancel", "Esc"));

    private static boolean guideRequest;
    private static float lastLayerBarH;

    private EditorChrome() {}

    /** Draws toolbar, status bar and the fly HUD. {@code s} is null without Litematica. */
    public static void draw(EditorSession s) {
        float sc = LiskovUiHost.scale();
        ImGuiViewport vp = ImGui.getMainViewport();
        float toolbarBottom = drawToolbar(s, vp, sc);
        if (s != null) toolbarBottom = drawLayerBar(s, vp, sc, toolbarBottom);
        bottom = toolbarBottom;
        if (s != null && !s.workspaces.classic(s) && !s.windowsHidden) drawTools(s, vp, sc, toolbarBottom);
        drawStatusBar(s, vp, sc);
        drawFlyHud(vp, sc, toolbarBottom);
    }

    private static float bottom = -1;

    /** The lower edge of the top bars (toolbar and layer bar) as last drawn; -1 before the first frame. */
    public static float topBarsBottom() { return bottom; }

    // ------------------------------------------------------------------ toolbar

    /** One toolbar button's content. */
    private record Btn(String id, String icon, String label, String cap, boolean active, boolean enabled, String tip, String pill, int pillRgb, int pillText) {
        Btn(String id, String icon, String label, String cap, boolean active, boolean enabled, String tip) {
            this(id, icon, label, cap, active, enabled, tip, null, 0, 0);
        }
    }

    private static float pillWidth(String text, float sc) {
        return Math.max(17 * sc, ImGui.calcTextSizeX(text) * 0.85f + 10 * sc);
    }

    private static float btnWidth(Btn b, boolean labels, boolean caps, float sc) {
        float w = 16 * sc + 15 * sc;
        if (labels && b.label() != null) w += 6 * sc + ImGui.calcTextSizeX(b.label());
        if (caps && b.cap() != null) w += 6 * sc + Ui.capWidth(b.cap());
        if (b.pill() != null) w += 6 * sc + pillWidth(b.pill(), sc);
        return w;
    }

    /** Draws one button at the cursor; returns true when clicked. */
    private static boolean btn(Btn b, boolean labels, boolean caps, float sc, float h) {
        ImDrawList dl = ImGui.getWindowDrawList();
        float w = btnWidth(b, labels, caps, sc);
        float x = ImGui.getCursorScreenPosX(), y = ImGui.getCursorScreenPosY();
        boolean hit = ImGui.invisibleButton("##tb_" + b.id(), w, h);
        boolean hot = ImGui.isItemHovered() && b.enabled();
        if (b.active()) {
            dl.addRectFilled(x, y, x + w, y + h, Ui.c(MubTheme.SEL), 0f);
            dl.addRect(x, y, x + w, y + h, Ui.c(MubTheme.ACCENT), 0f);
        } else if (hot) {
            dl.addRectFilled(x, y, x + w, y + h, Ui.c(MubTheme.HOVER), 0f);
            dl.addRect(x, y, x + w, y + h, Ui.c(MubTheme.BORDER_HI), 0f);
        }
        int rgb = !b.enabled() ? MubTheme.GUTTER : b.active() ? MubTheme.ACCENT : hot ? MubTheme.FG : MubTheme.DIM;
        float cx = x + 8 * sc;
        EditorIcons.draw(dl, b.icon(), cx + 7.5f * sc, y + h * 0.5f, 7.5f * sc, Ui.c(rgb));
        cx += 15 * sc;
        if (labels && b.label() != null) {
            cx += 6 * sc;
            dl.addText(cx, y + (h - ImGui.getFontSize()) * 0.5f, Ui.c(b.enabled() ? (b.active() ? MubTheme.ACCENT : hot ? MubTheme.FG : MubTheme.DIM) : MubTheme.GUTTER), b.label());
            cx += ImGui.calcTextSizeX(b.label());
        }
        if (caps && b.cap() != null) {
            cx += 6 * sc;
            Ui.keyCap(dl, cx, y + (h - 17 * sc) * 0.5f, b.cap(), b.enabled() ? MubTheme.DIM : MubTheme.GUTTER);
        }
        if (b.pill() != null) {
            cx += 6 * sc;
            float pw = pillWidth(b.pill(), sc), ph = 17 * sc, py = y + (h - ph) * 0.5f;
            dl.addRectFilled(cx, py, cx + pw, py + ph, Ui.c(b.pillRgb()), 0f);
            MubTheme.push(MubTheme.small());
            dl.addText(cx + (pw - ImGui.calcTextSizeX(b.pill())) * 0.5f, py + (ph - ImGui.getFontSize()) * 0.5f, Ui.c(b.pillText()), b.pill());
            ImGui.popFont();
        }
        if (b.tip() != null && !b.tip().isEmpty()) Ui.tooltip(b.tip());
        return hit && b.enabled();
    }

    private static boolean neurathChecked;
    private static Object neurathController;
    private static java.lang.reflect.Method neurathIsSpectating;

    /** True while Neurath's top-center SPECTATING HUD pill is visible, so we shift our toolbar below it. */
    private static boolean neurathSpectating() {
        if (!neurathChecked) {
            neurathChecked = true;
            if (net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("neurath")) {
                try {
                    Class<?> cls = Class.forName("dev.neurath.client.spectate.ClientSpectateController");
                    neurathController = cls.getMethod("get").invoke(null);
                    neurathIsSpectating = cls.getMethod("isSpectating");
                } catch (Throwable ignored) {
                    neurathController = null;
                    neurathIsSpectating = null;
                }
            }
        }
        if (neurathController == null || neurathIsSpectating == null) return false;
        try {
            return Boolean.TRUE.equals(neurathIsSpectating.invoke(neurathController));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void drawTools(EditorSession s, ImGuiViewport vp, float sc, float top) {
        float pad = 4 * sc, h = 27 * sc;
        ImGui.setNextWindowPos(vp.getPosX() + 10 * sc, top + 8 * sc);
        ImGui.setNextWindowSize(31 * sc + pad * 2, h * 4 + pad * 5);
        ImGui.pushStyleVar(ImGuiStyleVar.WindowPadding, pad, pad);
        ImGui.pushStyleVar(ImGuiStyleVar.ItemSpacing, pad, pad);
        if (ImGui.begin("##vitruvius-viewport-tools", FIXED | ImGuiWindowFlags.NoFocusOnAppearing)) {
            if (btn(new Btn("sel", "cursor", null, null, s.tool() == Tool.SELECT, true, "Select (W)"), false, false, sc, h)) s.setTool(Tool.SELECT);
            if (btn(new Btn("mov", "move", null, null, s.tool() == Tool.MOVE, true, "Move (G)"), false, false, sc, h)) s.setTool(Tool.MOVE);
            if (btn(new Btn("rot", "rotate", null, null, s.tool() == Tool.ROTATE, true, "Rotate (R)"), false, false, sc, h)) s.setTool(Tool.ROTATE);
            if (btn(new Btn("box", "box", null, null, s.gizmo.hint() == Gizmo.Hint.BOX, true, "Box select (B)"), false, false, sc, h)) s.gizmo.armBox();
        }
        ImGui.end();
        ImGui.popStyleVar(2);
    }

    private static float drawToolbar(EditorSession s, ImGuiViewport vp, float sc) {
        float pad = 4 * sc, h = 28 * sc, barH = h + 2 * pad;
        float topOffset = Workspaces.height() + 8 * sc;
        if (neurathSpectating()) {
            MubTheme.push(MubTheme.small());
            float pillBottom = 12f + ImGui.getFontSize() + 12f;
            ImGui.popFont();
            topOffset = Math.max(topOffset, pillBottom + 6 * sc);
        }
        float top = vp.getPosY() + topOffset;
        MubTheme.push(MubTheme.small());
        String label = "EDITOR";
        float labelW = ImGui.calcTextSizeX(label);
        ImGui.popFont();
        float chipW = 8 * sc + labelW + 6 * sc + Ui.capWidth("F6") + 8 * sc;

        Btn add = new Btn("add", "plus", "Add", "Shift A", false, s != null, "Add (Shift A)");
        Btn sel = new Btn("sel", "cursor", "Select", "W", s != null && s.tool() == Tool.SELECT, s != null, "Select tool");
        Btn mov = new Btn("mov", "move", "Move", "G", s != null && s.tool() == Tool.MOVE, s != null, "Move tool: drag the gizmo, or press G and type an amount");
        Btn rot = new Btn("rot", "rotate", "Rotate", "R", s != null && s.tool() == Tool.ROTATE, s != null, "Rotate tool: click or drag the ring, or press R and type degrees");
        Btn box = new Btn("box", "box", "Box", "B", s != null && s.gizmo.modal() && s.gizmo.hint() == Gizmo.Hint.BOX, s != null, "Box select: drag a rectangle (Shift adds, Ctrl subtracts)");
        boolean classicTools = s != null && s.workspaces.classic(s);
        boolean hasSel = s != null && !s.selection.isEmpty();
        boolean canMirror = hasSel && !s.selectionLocked();
        Btn mir = new Btn("mir", "mirror", null, "Ctrl M", false, canMirror, canMirror ? "Mirror X (Ctrl M)" : hasSel ? "Mirror X: the selection is locked" : "Mirror X: nothing selected");
        Btn snap = new Btn("snap", "magnet", "Snap", null, s != null && s.snap, s != null, "Snap faces to other objects while dragging (hold Ctrl to invert)");
        Btn local = new Btn("local", "local", null, "/", s != null && s.localView, s != null, s != null && s.localView ? "Leave local view (/)" : "Local view: only the selection (/)");
        var undo = s == null ? null : s.undoStack();
        boolean canUndo = undo != null && undo.canUndo(), canRedo = undo != null && undo.canRedo();
        Btn und = new Btn("undo", "undo", null, null, false, canUndo, canUndo ? "Undo " + undo.undoLabel().orElse("") + " (Ctrl Z)" : "Nothing to undo");
        Btn red = new Btn("redo", "redo", null, null, false, canRedo, canRedo ? "Redo " + undo.redoLabel().orElse("") + " (Ctrl Shift Z)" : "Nothing to redo");
        Btn win = new Btn("win", "layout", null, null, false, s != null, "Windows");
        Btn topv = new Btn("topv", "map", null, null, s != null && s.showTopView, s != null, s != null && s.showTopView ? "Hide the top view" : "Show the top view");
        var sync = dev.vitruvius.editor.sync.LiskovShare.get();
        boolean showPush = s != null && sync.sharedProjects() > 0;          // only with a project shared on a Liskov server drive
        var syncStatus = sync.status();
        boolean pushing = syncStatus.state() == dev.vitruvius.editor.sync.LiskovShare.State.PUSHING;
        boolean syncFailed = syncStatus.state() == dev.vitruvius.editor.sync.LiskovShare.State.FAILED;
        int pend = sync.pending();
        boolean canPush = showPush && sync.usable() && sync.sharedProjects() > 0 && sync.connected() && !pushing;
        String pushTip = !showPush ? "" : !sync.usable() ? sync.reason()
                : sync.sharedProjects() == 0 ? "No project is shared. Share one from its right-click menu (on a server with Liskov)."
                : !sync.connected() ? "Not connected to the server the project is shared on"
                : pushing ? "Pushing to the server…"
                : syncFailed ? syncStatus.message() + " (click to retry)"
                : pend == 0 ? "Everything is pushed" : pend + " change" + (pend == 1 ? "" : "s") + " in shared projects aren't pushed yet";
        String pushLabel = pushing ? "Pushing…" : "Push";
        String pill = !showPush || sync.sharedProjects() == 0 || pushing ? null : syncFailed ? "!" : String.valueOf(pend);
        int pillRgb = syncFailed ? MubTheme.ERR : pend > 0 ? MubTheme.WARN : MubTheme.CHIP;
        int pillText = syncFailed || pend > 0 ? 0x2a1a02 : MubTheme.DIM;
        Btn push = new Btn("push", "sync", pushLabel, null, false, canPush, pushTip, pill, pillRgb, pillText);
        Btn help = new Btn("help", "help", null, null, false, true, "Quick guide");
        float comboW = 128 * sc, sep = 1 * sc + 8 * sc;

        MubTheme.push(MubTheme.ui());
        float avail = vp.getSizeX() - 24 * sc;
        int stage = 0;
        float need = 0;
        for (; stage <= 3; stage++) {
            boolean labels = stage == 0, caps = stage <= 1;
            need = 2 * pad + chipW;
            if (s != null) {
                need += sep + btnWidth(add, labels, caps, sc) + sep;
                if (classicTools) for (Btn b : new Btn[] {sel, mov, rot, box}) need += btnWidth(b, labels, caps, sc) + 4 * sc;
                need += sep + btnWidth(mir, labels, caps, sc);
                if (stage < 3) {
                    need += sep + btnWidth(snap, labels, caps, sc) + 4 * sc + comboW + 4 * sc + btnWidth(local, labels, caps, sc);
                    need += sep + btnWidth(und, false, false, sc) + 4 * sc + btnWidth(red, false, false, sc);
                    need += sep + btnWidth(win, false, false, sc) + 4 * sc + btnWidth(topv, false, false, sc);
                }
                if (showPush) need += sep + btnWidth(push, labels, false, sc);
                need += sep + btnWidth(help, false, false, sc);
            }
            if (need <= avail) break;
        }
        stage = Math.min(stage, 3);
        boolean labels = stage == 0, caps = stage <= 1, overflow = stage == 3;
        float w = Math.min(need, avail);

        ImGui.setNextWindowPos(vp.getPosX() + (vp.getSizeX() - w) * 0.5f, top);
        ImGui.setNextWindowSize(w, barH);
        ImGui.pushStyleVar(ImGuiStyleVar.WindowPadding, pad, pad);
        ImGui.pushStyleVar(ImGuiStyleVar.WindowRounding, 0f);
        ImGui.pushStyleVar(ImGuiStyleVar.WindowBorderSize, 1f);
        ImGui.pushStyleVar(ImGuiStyleVar.ItemSpacing, 4 * sc, 0);
        ImGui.pushStyleVar(ImGuiStyleVar.FramePadding, 8 * sc, 4.5f * sc);
        ImGui.pushStyleColor(ImGuiCol.WindowBg, Ui.c(MubTheme.PANEL, 0.95f));
        ImGui.pushStyleColor(ImGuiCol.Border, MubTheme.u32(MubTheme.BORDER_HI));
        if (ImGui.begin("##la_toolbar", FIXED | ImGuiWindowFlags.NoFocusOnAppearing | ImGuiWindowFlags.NoNav)) {
            ImDrawList dl = ImGui.getWindowDrawList();
            float x = ImGui.getCursorScreenPosX(), y = ImGui.getCursorScreenPosY();
            // 1. mode chip
            boolean clicked = ImGui.invisibleButton("##chip", chipW, h);
            boolean hot = ImGui.isItemHovered();
            dl.addRectFilled(x, y, x + chipW, y + h, MubTheme.u32(MubTheme.SEL, hot ? 1f : 0.92f), 0f);
            dl.addRect(x, y, x + chipW, y + h, MubTheme.u32(MubTheme.ACCENT), 0f);
            MubTheme.push(MubTheme.small());
            dl.addText(x + 8 * sc, y + (h - ImGui.getFontSize()) * 0.5f, MubTheme.u32(MubTheme.ACCENT), label);
            ImGui.popFont();
            Ui.keyCap(dl, x + 8 * sc + labelW + 6 * sc, y + (h - 17 * sc) * 0.5f, "F6", MubTheme.ACCENT);
            if (hot) ImGui.setTooltip("Leave the editor (F6)");
            if (clicked) EditorMode.exit(Minecraft.getInstance(), true);

            if (s != null) {
                ImGui.sameLine(0, sep);
                // 2. Add
                if (btn(add, labels, caps, sc, h)) {
                    ContextMenus.anchor(ImGui.getItemRectMinX(), ImGui.getItemRectMaxY() + 4 * sc);
                    ContextMenus.openAdd(s);
                }
                if (classicTools) {
                    ImGui.sameLine(0, sep);
                    if (btn(sel, labels, caps, sc, h)) s.setTool(Tool.SELECT);
                    ImGui.sameLine();
                    if (btn(mov, labels, caps, sc, h)) s.setTool(Tool.MOVE);
                    ImGui.sameLine();
                    if (btn(rot, labels, caps, sc, h)) s.setTool(Tool.ROTATE);
                    ImGui.sameLine();
                    if (btn(box, labels, caps, sc, h)) s.gizmo.armBox();
                }
                // 4. mirror
                ImGui.sameLine(0, sep);
                if (btn(mir, labels, caps, sc, h)) s.actions.run("t.mirror");
                if (!overflow) {
                    // 5. snap, pivot, local view
                    ImGui.sameLine(0, sep);
                    if (btn(snap, labels, caps, sc, h)) {
                        s.snap = !s.snap;
                        s.saveToolbarState();
                    }
                    ImGui.sameLine();
                    ImGui.setNextItemWidth(comboW);
                    if (ImGui.beginCombo("##pivot", s.pivotMode.label)) {
                        for (Pivots.Mode m : Pivots.Mode.values()) {
                            if (ImGui.selectable(m.label, m == s.pivotMode)) {
                                s.pivotMode = m;
                                s.saveToolbarState();
                            }
                        }
                        ImGui.endCombo();
                    }
                    Ui.tooltip("Pivot: where the gizmo sits and what rotate and mirror turn about");
                    ImGui.sameLine();
                    if (btn(local, labels, caps, sc, h)) s.toggleLocalView();
                    // 6. undo / redo
                    ImGui.sameLine(0, sep);
                    if (btn(und, false, false, sc, h)) s.actions.undo();
                    ImGui.sameLine();
                    if (btn(red, false, false, sc, h)) s.actions.redo();
                    // 7. windows
                    ImGui.sameLine(0, sep);
                    if (btn(win, false, false, sc, h)) ImGui.openPopup("##winmenu");
                    dev.vitruvius.editor.EditorUiTest.item(dev.vitruvius.editor.EditorUiTest.Target.WINDOWS);
                    drawWindowsMenu(s);
                    ImGui.sameLine();
                    if (btn(topv, false, false, sc, h)) s.showTopView = !s.showTopView;
                }
                // 8. push
                if (showPush) {
                    ImGui.sameLine(0, sep);
                    if (btn(push, labels, false, sc, h)) sync.pushAll(s.scene());
                }
                // 9. help, or the overflow button
                ImGui.sameLine(0, sep);
                if (overflow) {
                    if (btn(new Btn("more", "kebab", null, null, false, true, "More"), false, false, sc, h)) ImGui.openPopup("##overflow");
                    drawOverflow(s);
                } else if (btn(help, false, false, sc, h)) {
                    guideRequest = true;
                }
                drawGuide(sc);
            }
        }
        ImGui.end();
        ImGui.popStyleColor(2);
        ImGui.popStyleVar(5);
        ImGui.popFont();
        return top + barH;
    }

    private static void drawWindowsMenu(EditorSession s) {
        float sc = Ui.s();
        ImGui.setNextWindowPos(ImGui.getItemRectMinX(), ImGui.getItemRectMaxY() + 4 * sc, imgui.flag.ImGuiCond.Appearing);
        if (ImGui.beginPopup("##winmenu")) {
            s.popupOpen = true;
            windowItems(s);
            ImGui.endPopup();
        }
    }

    static void windowItems(EditorSession s) {
        if (ImGui.menuItem("New project...")) {
            s.showScene = true;
            s.windowsHidden = false;
            s.newProjectRequest = true;
        }
        if (ImGui.menuItem("Outliner", "", s.showScene)) s.showScene = !s.showScene;
        if (ImGui.menuItem("Properties", "", s.showProperties)) s.showProperties = !s.showProperties;
        if (ImGui.menuItem("Top view", "", s.showTopView)) s.showTopView = !s.showTopView;
        if (ImGui.menuItem("Assembly workbench")) s.workspaces.request(Workspaces.Kind.ASSEMBLY);
        boolean mcp = dev.vitruvius.mcp.McpBridge.running();
        if (ImGui.menuItem("MCP server (AI clients)", "", mcp)) dev.vitruvius.mcp.McpBridge.setEnabled(!mcp);
        Ui.tooltip("Lets an AI client such as Claude Code build node setups in the Assembly Workbench.\n"
                + "Server: " + dev.vitruvius.mcp.McpBridge.status() + "\n"
                + "Claude Code: claude mcp add --transport http vitruvius " + (dev.vitruvius.mcp.McpBridge.url() != null ? dev.vitruvius.mcp.McpBridge.url() : "http://127.0.0.1:" + dev.vitruvius.mcp.McpBridge.DEFAULT_PORT + "/mcp"));
        if (ImGui.menuItem("Asset browser", "Ctrl Shift A", s.showAssets)) s.showAssets = !s.showAssets;
        if (ImGui.menuItem("Planning", "", dev.vitruvius.editor.plan.PlanningWindow.isOpen())) {
            if (dev.vitruvius.editor.plan.PlanningWindow.isOpen()) dev.vitruvius.editor.plan.PlanningWindow.setVisible(false);
            else {
                var project = s.scene().activeProject();
                if (project != null) dev.vitruvius.editor.plan.PlanningWindow.open(s, List.of(project));
            }
        }
        if (ImGui.menuItem("Heavymatica", "", dev.vitruvius.heavymatica.ui.HeavymaticWindow.isWindowOpen())) {
            dev.vitruvius.heavymatica.ui.HeavymaticWindow.toggle();
        }
        if (ImGui.menuItem("Heavymatic outlines", "", dev.vitruvius.heavymatica.render.HeavymaticRender.showOutlines())) {
            dev.vitruvius.heavymatica.render.HeavymaticRender.toggleOutlines();
        }
        if (ImGui.menuItem("Performance monitor", "", dev.vitruvius.perf.PerfMonitorWindow.isOpen())) {
            dev.vitruvius.perf.PerfMonitorWindow.toggle();
        }
        boolean solid = s.solidPreview();
        if (ImGui.menuItem("Solid project rendering", "", solid)) s.setSolidPreview(!solid);
        Ui.tooltip("On: projects render solid, like real blocks.\nOff: see-through with a blue tint, so you can see the world behind them.");
        ImGui.separator();
        boolean boxes = !dev.vitruvius.editor.mc.ManagedPlacements.hideBoxes();
        if (ImGui.menuItem("Litematica boxes for project objects", "", boxes)) s.setHideLitematicaBoxes(boxes);
        Ui.tooltip("Off (faster): Litematica draws no box outline for the objects of projects; the editor shows its own for the selection.\nOn: a box for every placement, which slows the game down with many objects.");
        if (ImGui.menuItem("Chat", "T", s.showChat)) {
            if (s.showChat) s.showChat = false;
            else ChatWindow.open(s, false);
        }
        ImGui.separator();
        if (ImGui.beginMenu("Theme")) {
            MubTheme.Preset current = LiskovUiHost.themePreset();
            for (MubTheme.Preset p : MubTheme.Preset.values()) {
                if (ImGui.menuItem(p.displayName + "  (" + p.subtitle + ")", "", p == current)) {
                    s.setThemePreset(p);
                }
            }
            ImGui.endMenu();
        }
        ImGui.separator();
        if (ImGui.menuItem("Hide all windows", "Tab")) s.windowsHidden = !s.windowsHidden;
        ImGui.separator();
        s.workspaces.layoutMenu(s);
    }

    private static void drawOverflow(EditorSession s) {
        float sc = Ui.s();
        ImGui.setNextWindowPos(ImGui.getItemRectMinX(), ImGui.getItemRectMaxY() + 4 * sc, imgui.flag.ImGuiCond.Appearing);
        if (ImGui.beginPopup("##overflow")) {
            s.popupOpen = true;
            var undo = s.undoStack();
            if (ImGui.menuItem("Snap", "", s.snap)) {
                s.snap = !s.snap;
                s.saveToolbarState();
            }
            if (ImGui.beginMenu("Pivot")) {
                for (Pivots.Mode m : Pivots.Mode.values()) {
                    if (ImGui.menuItem(m.label, "", m == s.pivotMode)) {
                        s.pivotMode = m;
                        s.saveToolbarState();
                    }
                }
                ImGui.endMenu();
            }
            if (ImGui.menuItem("Local view", "/", s.localView)) s.toggleLocalView();
            ImGui.separator();
            if (ImGui.menuItem("Undo", "Ctrl Z", false, undo.canUndo())) s.actions.undo();
            if (ImGui.menuItem("Redo", "Ctrl Shift Z", false, undo.canRedo())) s.actions.redo();
            ImGui.separator();
            if (ImGui.beginMenu("Windows")) {
                windowItems(s);
                ImGui.endMenu();
            }
            if (ImGui.menuItem("Quick guide")) guideRequest = true;
            ImGui.endPopup();
        }
    }

    private static void drawGuide(float sc) {
        if (guideRequest) {
            guideRequest = false;
            ImGui.openPopup("##guide");
        }
        ImGui.setNextWindowSizeConstraints(380 * sc, 0, 460 * sc, 700 * sc);
        if (ImGui.beginPopup("##guide")) {
            Ui.label("Quick guide");
            ImGui.textWrapped("Navigate: hold the middle mouse button to orbit, Shift + middle to pan, the wheel zooms toward the cursor. "
                    + "Hold the right mouse button and use W A S D, Q and E to fly; a short right click opens the menu.");
            Ui.section("Keys");
            String[][] keys = {{"W G R", "select / move / rotate tool"}, {"G / R, X Y Z, digits", "typed move / rotate, Enter"},
                    {"B", "box select (Shift adds)"}, {"Num /", "local view"}, {"Ctrl M", "mirror X"}, {"M", "move to folder"}, {"F3", "search commands"}, {"`", "view pie"}, {"Num 1 3 7 5", "views, ortho"}, {"Shift D / Alt D", "duplicate / linked duplicate"},
                    {"Ctrl G", "create assembly"}, {"H / Alt H", "hide / show all"}, {"A / Alt A", "select all / none"},
                    {"F", "frame selection"}, {"F2", "rename"}, {"X / Delete", "delete"}, {"PgUp PgDn", "front order"},
                    {"Ctrl Z / Ctrl Shift Z", "undo / redo"}, {"Ctrl S", "save all projects"}, {"Tab", "hide windows"}};
            for (String[] k : keys) {
                ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(MubTheme.ACCENT));
                ImGui.text(k[0]);
                ImGui.popStyleColor();
                ImGui.sameLine(190 * sc);
                ImGui.text(k[1]);
            }
            Ui.section("Non-destructive and baked");
            ImGui.textWrapped("Arrays and Booleans stay editable modifiers. Apply, Realise and Bake turn them into real objects or files "
                    + "(each can be undone with Ctrl Z).");
            ImGui.endPopup();
        }
    }

    // ------------------------------------------------------------------ status bar

    private static void drawStatusBar(EditorSession s, ImGuiViewport vp, float sc) {
        float h = 24 * sc;
        ImGui.setNextWindowPos(vp.getPosX(), vp.getPosY() + vp.getSizeY() - h);
        ImGui.setNextWindowSize(vp.getSizeX(), h);
        ImGui.pushStyleVar(ImGuiStyleVar.WindowPadding, 10 * sc, 0f);
        ImGui.pushStyleVar(ImGuiStyleVar.WindowRounding, 0f);
        ImGui.pushStyleVar(ImGuiStyleVar.WindowBorderSize, 0f);
        ImGui.pushStyleColor(ImGuiCol.WindowBg, Ui.c(MubTheme.BG));
        if (ImGui.begin("##la_status", FIXED | ImGuiWindowFlags.NoBringToFrontOnFocus | ImGuiWindowFlags.NoFocusOnAppearing
                | ImGuiWindowFlags.NoNav | ImGuiWindowFlags.NoInputs)) {
            ImDrawList dl = ImGui.getWindowDrawList();
            float x0 = ImGui.getWindowPosX(), y0 = ImGui.getWindowPosY(), w = ImGui.getWindowWidth();
            dl.addLine(x0, y0 + 0.5f, x0 + w, y0 + 0.5f, MubTheme.u32(MubTheme.BORDER_HI), 1f);

            MubTheme.push(MubTheme.small());
            String summary = summary(s);
            float fh = ImGui.getFontSize();
            float sumW = Math.min(ImGui.calcTextSizeX(summary), w * 0.45f);
            String shown = ImGui.calcTextSizeX(summary) > sumW ? Ui.fitEnd(summary, sumW) : summary;
            dl.addText(x0 + w - 10 * sc - ImGui.calcTextSizeX(shown), y0 + (h - fh) * 0.5f, MubTheme.u32(MubTheme.FG), shown);

            float limit = x0 + w - 10 * sc - sumW - 14 * sc;
            var derived = dev.vitruvius.editor.mc.DerivedFiles.shared();
            int work = derived.working(), bad = derived.failed();
            if (work > 0 || bad > 0) {
                String dt = bad > 0 ? bad + " derived file" + (bad == 1 ? "" : "s") + " failed (Retry in the Boolean card)"
                        : "Rebuilding " + work + " derived file" + (work == 1 ? "" : "s") + "…";
                float tw = ImGui.calcTextSizeX(dt);
                float dx = limit - tw - 14 * sc;
                int col = bad > 0 ? MubTheme.ERR : MubTheme.WARN;
                if (dx > x0 + 220 * sc) {
                    dl.addRectFilled(dx, y0 + h * 0.5f - 3 * sc, dx + 6 * sc, y0 + h * 0.5f + 3 * sc, MubTheme.u32(col), 0f);
                    dl.addText(dx + 11 * sc, y0 + (h - fh) * 0.5f, MubTheme.u32(col), dt);
                    limit = dx - 10 * sc;
                }
            }
            // derived files over the cap (some copies keep the original file), then sharing
            List<String[]> notes = new ArrayList<>();
            String capWarn = derived.capWarning();
            if (capWarn != null) notes.add(new String[] {capWarn, String.valueOf(MubTheme.WARN)});
            var sync = dev.vitruvius.editor.sync.LiskovShare.get();
            if (sync.installed() && sync.sharedProjects() > 0) {
                int pend = sync.pending();
                notes.add(pend == 0 ? new String[] {"Shared projects up to date", String.valueOf(MubTheme.OK)}
                        : new String[] {pend + " change" + (pend == 1 ? "" : "s") + " not pushed", String.valueOf(MubTheme.WARN)});
            }
            for (String[] note : notes) {
                float tw = ImGui.calcTextSizeX(note[0]);
                float dx = limit - tw - 14 * sc;
                int col = Integer.parseInt(note[1]);
                if (dx > x0 + 220 * sc) {
                    dl.addRectFilled(dx, y0 + h * 0.5f - 3 * sc, dx + 6 * sc, y0 + h * 0.5f + 3 * sc, MubTheme.u32(col), 0f);
                    dl.addText(dx + 11 * sc, y0 + (h - fh) * 0.5f, MubTheme.u32(col), note[0]);
                    limit = dx - 10 * sc;
                }
            }
            List<Hint> hints = hintsFor(s);
            float x = x0 + 10 * sc;
            for (Hint hint : hints) {
                float need = hintWidth(hint, sc);
                if (x + need > limit) break;
                x = drawHint(dl, hint, x, y0, h, sc) + 10 * sc;
            }
            ImGui.popFont();
        }
        ImGui.end();
        ImGui.popStyleColor();
        ImGui.popStyleVar(3);
    }

    private static final List<Hint> HINTS_HOVER_AXIS = List.of(Hint.of("move along the axis", "drag"), Hint.of("turn snapping off", "Ctrl"));
    private static final List<Hint> HINTS_HOVER_RING = List.of(Hint.of("+90°", "click"), Hint.of("-90°", "Shift", "click"), Hint.of("rotate in 90° steps", "drag"));
    private static final List<Hint> HINTS_DRAG_MOVE = List.of(Hint.of("snap off", "Ctrl"), Hint.of("cancel", "RMB", "Esc"), Hint.of("place", "release"));
    private static final List<Hint> HINTS_DRAG_RING = List.of(Hint.of("cancel", "RMB", "Esc"), Hint.of("apply", "release"));
    private static final List<Hint> HINTS_TYPED = List.of(Hint.of("number", "0-9"), Hint.of("axis", "X", "Y", "Z"), Hint.of("negate", "-"),
            Hint.of("edit", "Backspace"), Hint.of("confirm", "Enter"), Hint.of("cancel", "Esc"));
    private static final List<Hint> HINTS_BOX = List.of(Hint.of("select", "drag"), Hint.of("add", "Shift"), Hint.of("subtract", "Ctrl"), Hint.of("cancel", "Esc"));

    private static List<Hint> hintsFor(EditorSession s) {
        if (s != null && s.hasActivePlacement()) return List.of(
                Hint.of("place", (dev.vitruvius.editor.assets.AssetBrowserWindow.isDragging()
                        || dev.vitruvius.editor.workbench.AssetLibraryPanel.isDragging()) ? "release" : "click"),
                Hint.of("rotate", "R"), Hint.of("mirror", "M"), Hint.of("cancel", "Esc"));
        if (s != null && s.eyedropping()) return List.of(Hint.of("pick the cutter", "click"), Hint.of("cancel", "Esc"));
        if (EditorCamera.get().isFlying()) return HINTS_FLY;
        if (SceneWindow.isRenaming()) return HINTS_RENAME;
        if (SceneWindow.isDragging()) return HINTS_TREE_DRAG;
        List<Hint> base = s != null && !s.selection.isEmpty() ? HINTS_SELECTED : HINTS_IDLE;
        if (s != null) {
            base = switch (s.gizmo.hint()) {
                case HOVER_AXIS -> HINTS_HOVER_AXIS;
                case HOVER_RING -> HINTS_HOVER_RING;
                case DRAG_MOVE -> HINTS_DRAG_MOVE;
                case DRAG_RING -> HINTS_DRAG_RING;
                case TYPED -> HINTS_TYPED;
                case BOX -> HINTS_BOX;
                default -> base;
            };
            if (s.localView) {                                       // the "Local view" chip comes first
                List<Hint> withChip = new ArrayList<>();
                withChip.add(Hint.of("Local view: leave", "/"));
                withChip.addAll(base);
                return withChip;
            }
        }
        return base;
    }

    /** "Nothing selected" / "tunnel_segment · 8×6×7 at 12, 64, -3 · array ×6" / "3 objects · 40×16×22". */
    private static String summary(EditorSession s) {
        if (s == null || s.selection.isEmpty()) {
            var target = EditorCamera.get().target();
            return "View · " + (int) Math.floor(target.x) + ", " + (int) Math.floor(target.y) + ", " + (int) Math.floor(target.z);
        }
        List<UUID> ids = s.selection.ids();
        Box b = s.boxes().unionOf(s.scene(), ids);
        String size = b == null ? "" : " · " + b.size().x() + "×" + b.size().y() + "×" + b.size().z();
        if (ids.size() > 1) {
            long projects = ids.stream().map(s.scene()::byId).filter(java.util.Objects::nonNull)
                    .map(s.scene()::projectOf).distinct().count();
            long editLocked = ids.stream().map(s.scene()::byId).filter(java.util.Objects::nonNull).filter(Node::editLocked).count();
            String selected = editLocked == 0 ? ids.size() + " objects" : (ids.size() - editLocked) + " editable · " + editLocked + " locked";
            return selected + size + (projects > 1 ? " · " + projects + " projects" : "");
        }
        Node n = s.scene().byId(ids.get(0));
        if (n == null) return "Nothing selected";
        if (n instanceof ProjectNode) return n.name() + " · project";
        StringBuilder sb = new StringBuilder(n.name());
        if (b != null) sb.append(" · ").append(b.size().x()).append('×').append(b.size().y()).append('×').append(b.size().z())
                .append(" at ").append(b.min().x()).append(", ").append(b.min().y()).append(", ").append(b.min().z());
        List<Modifier> mods = n instanceof ObjectNode o ? o.mods() : n instanceof AssemblyNode a ? a.mods() : List.of();
        List<ArrayModifier> arrays = new ArrayList<>();
        for (Modifier m : mods) if (m instanceof ArrayModifier am && am.enabled) arrays.add(am);
        if (!arrays.isEmpty()) sb.append(String.format(Locale.ROOT, " · array ×%d", ArrayCells.copyCountOf(arrays) + 1));
        return sb.toString();
    }

    /** Width of a hint; the small font must be current. */
    private static float hintWidth(Hint hint, float s) {
        float w = 0;
        for (String cap : hint.caps()) w += Ui.capWidth(cap) + 3 * s;
        return w + 3 * s + ImGui.calcTextSizeX(hint.verb());
    }

    /** Draws caps + verb, small font current; returns the right edge. */
    private static float drawHint(ImDrawList dl, Hint hint, float x, float y0, float h, float s) {
        float capH = 18 * s;
        for (String cap : hint.caps()) {
            x = Ui.keyCap(dl, x, y0 + (h - capH) * 0.5f, cap, MubTheme.DIM) + 3 * s;
        }
        x += 3 * s;
        float fh = ImGui.getFontSize();
        dl.addText(x, y0 + (h - fh) * 0.5f, MubTheme.u32(MubTheme.DIM), hint.verb());
        return x + ImGui.calcTextSizeX(hint.verb());
    }

    // ------------------------------------------------------------------ fly HUD

    /** Fly pill under the toolbar: a speed bar (log scale 0.2x to 8x) and the multiplier. Never takes input. */
    // ------------------------------------------------------------------ Litematica layers

    /**
     * A slim bar under the toolbar for Litematica's render layers: the mode, and for the other modes the axis, the
     * layer value (or the range), and buttons to put the layers on the 3D cursor or around the selection. Changes go
     * straight to Litematica, so its own screen and hotkeys stay in step. Returns the bar's bottom edge.
     */
    private static float drawLayerBar(EditorSession s, ImGuiViewport vp, float sc, float top) {
        dev.vitruvius.editor.ui.LayerView v;
        try {
            v = s.layers();
        } catch (RuntimeException | LinkageError e) {
            return top;                                         // Litematica not ready (no world): no bar
        }
        boolean all = v.mode() == dev.vitruvius.editor.ui.LayerView.Mode.ALL;
        boolean range = v.mode() == dev.vitruvius.editor.ui.LayerView.Mode.RANGE;
        float pad = 3 * sc, spacing = 4 * sc;
        float y = top + 4 * sc;
        ImGui.pushStyleVar(ImGuiStyleVar.WindowPadding, pad, pad);
        ImGui.pushStyleVar(ImGuiStyleVar.WindowRounding, 0f);
        ImGui.pushStyleVar(ImGuiStyleVar.ItemSpacing, spacing, 0);
        ImGui.pushStyleVar(ImGuiStyleVar.FramePadding, 6 * sc, 4 * sc);
        ImGui.pushStyleColor(ImGuiCol.WindowBg, MubTheme.u32(MubTheme.PANEL, all ? 0.75f : 0.95f));
        ImGui.pushStyleColor(ImGuiCol.Border, MubTheme.u32(all ? MubTheme.BORDER_HI : MubTheme.ACCENT));
        MubTheme.push(MubTheme.ui());

        float modeW = all ? 148 * sc : 126 * sc;
        ImGui.setNextWindowPos(vp.getPosX() + vp.getSizeX() * 0.5f, y, imgui.flag.ImGuiCond.Always, 0.5f, 0.0f);
        if (ImGui.begin("##la_layers", FIXED | ImGuiWindowFlags.AlwaysAutoResize | ImGuiWindowFlags.NoFocusOnAppearing | ImGuiWindowFlags.NoNav)) {
            dev.vitruvius.editor.ui.LayerView next = v;
            ImGui.setNextItemWidth(modeW);
            if (ImGui.beginCombo("##lmode", "Layers: " + v.mode().label)) {
                for (var m : dev.vitruvius.editor.ui.LayerView.Mode.values()) {
                    if (ImGui.selectable(m.label, m == v.mode())) next = all && m != v.mode() ? v.withMode(m).at(startLayer(s, v)) : v.withMode(m);
                }
                ImGui.endCombo();
            }
            Ui.tooltip("Render layers (Page Up / Page Down, M + Page Up/Down, Alt Q pie, [ / ] or Ctrl + wheel)");
            if (!all) {
                ImGui.sameLine();
                int hit = Ui.segmented("##laxis", dev.vitruvius.editor.ui.LayerView.AXES, v.axis(), 66 * sc, true);
                if (hit >= 0 && hit != v.axis()) next = next.withAxis(hit);
                ImGui.sameLine();
                if (range) {
                    int[] lo = {v.min()}, hi = {v.max()};
                    ImGui.setNextItemWidth(64 * sc);
                    if (ImGui.dragInt("##lmin", lo, 0.2f)) next = next.withRange(lo[0], v.max());
                    ImGui.sameLine();
                    ImGui.alignTextToFramePadding();
                    ImGui.text("to");
                    ImGui.sameLine();
                    ImGui.setNextItemWidth(64 * sc);
                    if (ImGui.dragInt("##lmax", hi, 0.2f)) next = next.withRange(v.min(), hi[0]);
                } else {
                    int[] val = {v.value()};
                    ImGui.setNextItemWidth(74 * sc);
                    if (ImGui.dragInt("##lval", val, 0.2f)) next = next.at(val[0]);
                }
                ImGui.sameLine();
                if (ImGui.button("−##ldn")) next = next.stepped(-1);
                ImGui.sameLine();
                if (ImGui.button("+##lup")) next = next.stepped(1);
                ImGui.sameLine();
                if (Ui.button("Cursor", false, s.cursor3d != null, 0, "Set the 3D cursor first (Shift + right click)")) s.layersToCursor();
                ImGui.sameLine();
                if (Ui.button("Selection", false, !s.selection.isEmpty(), 0, "Nothing selected")) s.layersToSelection();
            }
            if (!next.equals(v)) s.setLayers(next);
            lastLayerBarH = ImGui.getWindowHeight();
        }
        ImGui.end();
        float usedH = lastLayerBarH > 0 ? lastLayerBarH : ImGui.getFrameHeight() + 2 * pad;
        ImGui.popFont();
        ImGui.popStyleColor(2);
        ImGui.popStyleVar(4);
        return y + usedH;
    }

    /** Where a mode chosen from "All" starts: the 3D cursor, else the block the camera orbits. */
    private static int startLayer(EditorSession s, dev.vitruvius.editor.ui.LayerView v) {
        var t = EditorCamera.get().target();
        int[] c = s.cursor3d != null ? new int[] {s.cursor3d.x(), s.cursor3d.y(), s.cursor3d.z()}
                : new int[] {(int) Math.floor(t.x), (int) Math.floor(t.y), (int) Math.floor(t.z)};
        return c[v.axis()];
    }

    private static void drawFlyHud(ImGuiViewport vp, float s, float toolbarBottom) {
        EditorCamera cam = EditorCamera.get();
        if (!cam.isFlying()) return;
        Minecraft mc = Minecraft.getInstance();
        boolean loading = SpectatorFollow.chunksLoading(mc, cam);
        String speed = String.format(Locale.ROOT, "%.1f×", cam.speed());
        String tail = loading ? "loading chunks…" : SpectatorFollow.catchingUp(mc, cam) ? "player catching up…" : null;

        MubTheme.push(MubTheme.mono());
        float fh = ImGui.getFontSize();
        float flyW = ImGui.calcTextSizeX("Fly"), speedW = ImGui.calcTextSizeX(speed);
        float tailW = tail == null ? 0 : ImGui.calcTextSizeX(tail) + 10 * s;
        float barW = 60 * s, barH = 5 * s, gap = 10 * s, padX = 14 * s, h = 30 * s;
        float w = padX + flyW + gap + barW + gap + speedW + tailW + padX;
        float x = vp.getPosX() + (vp.getSizeX() - w) * 0.5f, y = toolbarBottom + 10 * s;

        ImDrawList dl = ImGui.getForegroundDrawList();
        dl.addRectFilled(x, y, x + w, y + h, MubTheme.u32(MubTheme.BG, 0.94f), 0f);
        dl.addRect(x, y, x + w, y + h, MubTheme.u32(MubTheme.BORDER_HI), 0f);
        float tx = x + padX, ty = y + (h - fh) * 0.5f;
        dl.addText(tx, ty, MubTheme.u32(MubTheme.FG), "FLY");
        tx += flyW + gap;
        float by = y + (h - 8 * s) * 0.5f;
        double t = Math.log(cam.speed() / EditorCamera.SPEED_MIN) / Math.log(EditorCamera.SPEED_MAX / EditorCamera.SPEED_MIN);
        int segs = 10;
        int filled = Math.max(1, Math.min(segs, (int) Math.round(Math.max(0.0, Math.min(1.0, t)) * segs)));
        float segGap = 2 * s, segW = (barW - segGap * (segs - 1)) / segs;
        for (int i = 0; i < segs; i++) {
            float sx0 = tx + i * (segW + segGap);
            dl.addRectFilled(sx0, by, sx0 + segW, by + 8 * s, MubTheme.u32(i < filled ? MubTheme.ACCENT : MubTheme.LINE), 0f);
        }
        tx += barW + gap;
        dl.addText(tx, ty, MubTheme.u32(MubTheme.ACCENT), speed);
        if (tail != null) dl.addText(tx + speedW + 10 * s, ty, MubTheme.u32(MubTheme.DIM), tail);
        ImGui.popFont();
    }
}
