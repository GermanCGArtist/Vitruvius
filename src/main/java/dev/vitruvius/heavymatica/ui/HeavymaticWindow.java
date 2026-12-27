package dev.vitruvius.heavymatica.ui;

import dev.liskov.ui.host.LiskovUiHost;
import dev.liskov.ui.host.UiLayer;
import dev.liskov.ui.theme.MubTheme;
import dev.vitruvius.compat.litematica.LitematicaSelectionBridge;
import dev.vitruvius.editor.EditorMode;
import dev.vitruvius.editor.cam.EditorCamera;
import dev.vitruvius.editor.view.Ui;
import dev.vitruvius.heavymatica.core.ArrayConfig;
import dev.vitruvius.heavymatica.core.Box3i;
import dev.vitruvius.heavymatica.core.HeavymaticRegion;
import dev.vitruvius.heavymatica.core.HeavymaticSpec;
import dev.vitruvius.heavymatica.core.Mirror;
import dev.vitruvius.heavymatica.core.RegionRole;
import dev.vitruvius.heavymatica.core.Rotation;
import dev.vitruvius.heavymatica.core.Transform;
import dev.vitruvius.heavymatica.export.LlmExport;
import dev.vitruvius.heavymatica.manhattan.ManhattanBridge;
import dev.vitruvius.heavymatica.manhattan.SendFlow;
import dev.vitruvius.heavymatica.place.CutawayMode;
import dev.vitruvius.heavymatica.place.HeavymaticPlacement;
import dev.vitruvius.heavymatica.place.PlacementStore;
import dev.vitruvius.heavymatica.place.PresetLibrary;
import dev.vitruvius.heavymatica.render.HeavymaticRender;
import imgui.ImGui;
import imgui.ImGuiViewport;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImBoolean;
import imgui.type.ImInt;
import imgui.type.ImString;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;

/**
 * Unified Liskov ImGui UI for Heavymatica (replaces malilib GuiPresetBrowser, GuiHeavymaticConfig,
 * NameRoleDialog, ConfirmDelete, and SendFlow confirmation screens).
 */
public final class HeavymaticWindow implements UiLayer {
    private static final int MAX_COPIES = 100;
    private static final int MAX_GAP = 10000;
    private static final String[] AXES = {"X", "Y", "Z"};

    private static final HeavymaticWindow INSTANCE = new HeavymaticWindow();

    private static final class NameRolePrompt {
        final String heading;
        final int boxCount;
        final BiConsumer<String, RegionRole> onOk;
        final ImString name;
        final ImInt roleIdx = new ImInt(RegionRole.DIG.ordinal());
        final Set<String> existingLower = new HashSet<>();

        NameRolePrompt(String heading, String defaultName, int boxCount, BiConsumer<String, RegionRole> onOk) {
            this.heading = heading;
            this.boxCount = boxCount;
            this.onOk = onOk;
            this.name = new ImString(defaultName == null ? "" : defaultName, 64);
            for (String n : PresetLibrary.names()) existingLower.add(n.toLowerCase(Locale.ROOT));
        }
    }

    private static final class ConfirmPrompt {
        final String title;
        final String message;
        final Runnable yes;
        final Runnable no;

        ConfirmPrompt(String title, String message, Runnable yes, Runnable no) {
            this.title = title;
            this.message = message;
            this.yes = yes;
            this.no = no;
        }
    }

    private boolean windowOpen;
    private boolean quick;
    private String selectedPreset;
    private boolean focusPresets;
    private int activeTab; // 0 = Placements, 1 = Presets
    private UUID selectedPlacementId;
    private final ImString presetFilter = new ImString("", 64);
    private final ImString manhattanNameBuf = new ImString("", 64);
    private UUID manhattanNameForId;

    private NameRolePrompt activeNameRole;
    private ConfirmPrompt activeConfirm;
    private boolean wasVisible;

    private HeavymaticWindow() {}

    public static HeavymaticWindow get() {
        return INSTANCE;
    }

    public static boolean isWindowOpen() {
        return INSTANCE.windowOpen;
    }

    public static void toggle() {
        if (INSTANCE.windowOpen) closeWindow();
        else openWindow();
    }

    public static void toggleQuick() {
        if (INSTANCE.windowOpen) closeWindow();
        else {
            openWindow();
            INSTANCE.quick = true;
        }
    }

    public static void openWindow() {
        INSTANCE.quick = false;
        INSTANCE.windowOpen = true;
        INSTANCE.syncCursorState();
    }

    public static void closeWindow() {
        INSTANCE.windowOpen = false;
        INSTANCE.syncCursorState();
    }

    public static void openConfig(HeavymaticPlacement p) {
        if (p == null) return;
        INSTANCE.selectedPlacementId = p.id();
        INSTANCE.activeTab = 0;
        INSTANCE.windowOpen = true;
        INSTANCE.manhattanNameForId = null;
        INSTANCE.syncCursorState();
    }

    public static void openNameRoleDialog(String heading, String defaultName, int boxCount,
                                          BiConsumer<String, RegionRole> onOk) {
        INSTANCE.activeNameRole = new NameRolePrompt(heading, defaultName, boxCount, onOk);
        INSTANCE.syncCursorState();
    }

    public static void openConfirm(String title, String message, Runnable yes, Runnable no) {
        INSTANCE.activeConfirm = new ConfirmPrompt(title, message, yes, no);
        INSTANCE.syncCursorState();
    }

    private static void confirmDeleteOrRun(String title, String message, Runnable action) {
        if (isShiftDown()) {
            action.run();
            return;
        }
        openConfirm(title, message, action, () -> {});
    }

    private void syncCursorState() {
        boolean now = visible();
        if (now && !wasVisible) {
            wasVisible = true;
            if (!EditorMode.isActive()) LiskovUiHost.releaseMouseIfGrabbed();
        } else if (!now && wasVisible) {
            wasVisible = false;
            if (!EditorMode.isActive()) LiskovUiHost.regrabMouseIfFree();
        }
    }

    // ------------------------------------------------------------------ UiLayer

    @Override public String id() { return "vitruvius.heavymatica"; }
    @Override public int order() { return 112; }

    @Override
    public boolean visible() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) {
            if (windowOpen || activeNameRole != null || activeConfirm != null) {
                windowOpen = false;
                activeNameRole = null;
                activeConfirm = null;
                wasVisible = false;
            }
            return false;
        }
        return windowOpen || activeNameRole != null || activeConfirm != null;
    }

    @Override public boolean blocksMouseGrab() { return visible(); }
    @Override public boolean wantsMouse() { return visible(); }

    @Override
    public boolean wantsKey(int key, int scancode, int action, int mods) {
        if (!visible()) return false;
        if (LiskovUiHost.imguiWantsTextInput()) return true;
        // Pass function keys (F1..F12) so F6 editor toggle and screenshots still work
        return key < GLFW.GLFW_KEY_F1 || key > GLFW.GLFW_KEY_F12;
    }

    @Override
    public void onKey(int key, int scancode, int action, int mods) {
        if (!visible() || action != GLFW.GLFW_PRESS) return;
        if (key == GLFW.GLFW_KEY_ESCAPE && !LiskovUiHost.imguiWantsTextInput()) {
            if (activeConfirm != null) {
                ConfirmPrompt c = activeConfirm;
                activeConfirm = null;
                if (c.no != null) c.no.run();
            } else if (activeNameRole != null) {
                activeNameRole = null;
            } else if (windowOpen) {
                windowOpen = false;
            }
            syncCursorState();
        }
    }

    @Override
    public void draw() {
        if (!visible()) {
            syncCursorState();
            return;
        }
        if (windowOpen) {
            if (quick) drawQuick();
            else drawMainWindow();
        }
        if (activeNameRole != null) drawNameRoleModal();
        if (activeConfirm != null) drawConfirmModal();
        syncCursorState();
    }

    // ------------------------------------------------------------------ main window

    private void drawQuick() {
        ImBoolean open = new ImBoolean(true);
        ImGui.setNextWindowSize(370 * Ui.s(), 340 * Ui.s(), ImGuiCond.FirstUseEver);
        if (Ui.beginWindow("Terrain###vitruvius_terrain_quick", open, ImGuiWindowFlags.NoDocking, 0.96f)) {
            if (ImGui.button(HeavymaticRender.showOutlines() ? "Hide outlines" : "Show outlines")) {
                HeavymaticRender.toggleOutlines();
            }
            ImGui.sameLine();
            if (ImGui.button("Open Terrain workspace")) {
                Minecraft mc = Minecraft.getInstance();
                dev.vitruvius.editor.EditorMode.enter(mc);
                var session = dev.vitruvius.editor.EditorSession.get();
                if (session != null) {
                    session.workspaces.request(dev.vitruvius.editor.view.Workspaces.Kind.TERRAIN);
                    quick = false;
                    focusPresets = selectedPreset != null;
                }
            }
            ImGui.separator();
            drawPresetsTab(Ui.s());
        }
        Ui.endWindow();
        if (!open.get()) windowOpen = false;
    }

    private void drawMainWindow() {
        float sc = Ui.s();
        ImGuiViewport vp = ImGui.getMainViewport();
        float w = Math.min(860 * sc, vp.getSizeX() - 40 * sc);
        var session = EditorMode.isActive() ? dev.vitruvius.editor.EditorSession.get() : null;
        float top = session == null ? 28 * sc : 112 * sc;
        float h = Math.min(580 * sc, vp.getSizeY() - top - 40 * sc);
        ImGui.setNextWindowPos(vp.getPosX() + (vp.getSizeX() - w) * 0.5f,
                vp.getPosY() + Math.max(top, (vp.getSizeY() - h) * 0.5f), ImGuiCond.FirstUseEver);
        ImGui.setNextWindowSize(w, h, ImGuiCond.FirstUseEver);

        ImBoolean open = new ImBoolean(true);
        String title = session == null ? "Heavymatica###vitruvius_heavymatica"
                : session.workspaces.window(session, "Terrain", "Heavymatica");
        if (Ui.beginWindow(title, open, session == null ? ImGuiWindowFlags.NoDocking : 0, 0.96f)) {
            boolean outlinesOn = HeavymaticRender.showOutlines();
            if (ImGui.smallButton("Outlines: " + (outlinesOn ? "ON" : "OFF"))) {
                HeavymaticRender.toggleOutlines();
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip("Show or hide all Heavymatic wireframe outlines in the world (cuts stay active).");
            }
            ImGui.sameLine();
            Ui.smallDim("Per-placement Slice mode can also hide outlines (CUT ONLY).");
            ImGui.separator();
            if (ImGui.beginTabBar("##hm_tabs")) {
                if (ImGui.beginTabItem("Placements (" + (PlacementStore.all().size() + PlacementStore.linked().size()) + ")")) {
                    activeTab = 0;
                    drawPlacementsTab(sc);
                    ImGui.endTabItem();
                }
                int tabFlags = focusPresets ? imgui.flag.ImGuiTabItemFlags.SetSelected : 0;
                if (ImGui.beginTabItem("Presets (" + PresetLibrary.names().size() + ")", null, tabFlags)) {
                    focusPresets = false;
                    activeTab = 1;
                    drawPresetsTab(sc);
                    ImGui.endTabItem();
                }
                ImGui.endTabBar();
            }
        }
        Ui.endWindow();
        if (!open.get()) {
            windowOpen = false;
        }
    }

    private void drawPlacementsTab(float sc) {
        List<HeavymaticPlacement> all = PlacementStore.all();
        for (var link : PlacementStore.linked())
            ImGui.textUnformatted("Linked · " + link.presetName() + " · " + link.cutaway());
        if (!PlacementStore.linked().isEmpty()) {
            Ui.smallDim("Edit linked Earthworks in assembly properties.");
            if (all.isEmpty()) return;
        }
        if (all.isEmpty()) {
            ImGui.dummy(0, 8 * sc);
            Ui.smallDim("No heavymatic placements in this world yet.");
            Ui.smallDim("Place a preset from the Presets tab, use Add > Heavymatic in the editor, or generate one in Shape Generator.");
            return;
        }

        HeavymaticPlacement selected = selectedPlacement(all);
        float leftW = Math.max(260 * sc, ImGui.getContentRegionAvailX() * 0.48f);

        if (ImGui.beginChild("##hm_pl_list", leftW, -1, true)) {
            for (HeavymaticPlacement p : all) {
                drawPlacementRow(p, selected != null && selected.id().equals(p.id()), sc);
            }
        }
        ImGui.endChild();

        ImGui.sameLine();
        if (ImGui.beginChild("##hm_pl_cfg", 0, -1, true)) {
            if (selected != null) drawConfigPane(selected, sc);
            else Ui.smallDim("Select a placement to configure.");
        }
        ImGui.endChild();
    }

    private HeavymaticPlacement selectedPlacement(List<HeavymaticPlacement> all) {
        if (selectedPlacementId != null) {
            for (HeavymaticPlacement p : all) {
                if (p.id().equals(selectedPlacementId)) return p;
            }
        }
        HeavymaticPlacement first = all.get(0);
        selectedPlacementId = first.id();
        return first;
    }

    private void drawPlacementRow(HeavymaticPlacement p, boolean isSelected, float sc) {
        ImGui.pushID(p.id().toString());
        String title = p.presetName() + (!p.manhattanName().equals(p.presetName()) ? " (" + p.manhattanName() + ")" : "");
        int nameCol = p.enabled() ? MubTheme.FG : MubTheme.GUTTER;
        ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(nameCol));
        if (ImGui.selectable(title + "##row_" + p.id(), isSelected)) {
            selectedPlacementId = p.id();
        }
        ImGui.popStyleColor();

        String counts = regionBoxSummary(p);
        String syncTag = p.outOfSync() ? " [out of sync]" : p.lastSentHash() != 0 ? " [sent]" : "";
        int subCol = p.outOfSync() ? MubTheme.WARN : p.lastSentHash() != 0 ? MubTheme.OK : MubTheme.DIM;
        Ui.colored(subCol, "  " + counts + syncTag);

        if (ImGui.smallButton(p.enabled() ? "Shown" : "Hidden")) p.setEnabled(!p.enabled());
        ImGui.sameLine();
        if (ImGui.smallButton("Cut: " + p.cutaway().label())) p.setCutaway(p.cutaway().next());
        ImGui.sameLine();
        float prog = LlmExport.progress(p);
        if (ImGui.smallButton(prog >= 0 ? "Export " + Math.round(prog * 100) + "%" : "Export")) LlmExport.start(p);
        if (ManhattanBridge.available()) {
            ImGui.sameLine();
            if (ImGui.smallButton("Send")) SendFlow.send(p);
        }
        ImGui.sameLine();
        if (ImGui.smallButton("Remove")) {
            confirmDeleteOrRun("Remove heavymatic",
                    "Remove placement " + p.presetName() + "? The areas already sent stay in Manhattan.",
                    () -> PlacementStore.remove(p));
        }
        ImGui.dummy(0, 2 * sc);
        ImGui.separator();
        ImGui.popID();
    }

    private void drawConfigPane(HeavymaticPlacement p, float sc) {
        Ui.label("Configure: " + p.presetName());
        ImGui.dummy(0, 4 * sc);
        Transform t = p.transform();

        // Origin X Y Z
        int[] origin = {t.originX(), t.originY(), t.originZ()};
        for (int i = 0; i < 3; i++) {
            final int axis = i;
            if (intStepper("Origin " + AXES[i], "##orig" + i, origin[i], v -> setOrigin(p, axis, v), sc)) {
                // handled inside intStepper
            }
        }
        if (ImGui.button("Move to player")) {
            var player = Minecraft.getInstance().player;
            if (player != null) {
                BlockPos pos = player.blockPosition();
                p.setOrigin(pos.getX(), pos.getY(), pos.getZ());
            }
        }
        ImGui.sameLine();
        if (ImGui.button("Rotate: " + degrees(t.rotation()))) {
            applyTransform(p, nextRotation(t.rotation()), t.mirror(), t.array());
        }
        ImGui.sameLine();
        if (ImGui.button("Mirror: " + t.mirror().name())) {
            applyTransform(p, t.rotation(), nextMirror(t.mirror()), t.array());
        }

        Ui.section("Array");
        ArrayConfig a = t.array();
        int[] copies = {a.copiesX(), a.copiesY(), a.copiesZ()};
        int[] gaps = {a.gapX(), a.gapY(), a.gapZ()};
        for (int i = 0; i < 3; i++) {
            final int axis = i;
            intStepper("Copies " + AXES[i], "##copy" + i, copies[i], v -> setCopies(p, axis, v), sc);
        }
        for (int i = 0; i < 3; i++) {
            final int axis = i;
            intStepper("Gap " + AXES[i], "##gap" + i, gaps[i], v -> setGap(p, axis, v), sc);
        }
        int[] size = transformedSize(p, t.rotation(), t.mirror());
        Ui.smallDim("Size " + size[0] + " x " + size[1] + " x " + size[2] + ". Copy step = size + gap, at least 1.");

        Ui.section("Manhattan & Cutaway");
        if (!p.id().equals(manhattanNameForId)) {
            manhattanNameForId = p.id();
            manhattanNameBuf.set(p.manhattanName());
        } else if (!manhattanNameBuf.get().equals(p.manhattanName()) && !ImGui.isAnyItemActive()) {
            manhattanNameBuf.set(p.manhattanName());
        }
        ImGui.setNextItemWidth(180 * sc);
        if (ImGui.inputText("Area name##mhname", manhattanNameBuf)) {
            String n = manhattanNameBuf.get().trim();
            if (!n.isEmpty() && !n.equals(p.manhattanName())) p.setManhattanName(n);
        }
        if (ImGui.button("Cutaway: " + p.cutaway().label())) {
            p.setCutaway(p.cutaway().next());
        }
        ImGui.sameLine();
        if (ImGui.button(p.enabled() ? "Shown in world" : "Hidden in world")) {
            p.setEnabled(!p.enabled());
        }

        // Total boxes readout
        int total = 0;
        boolean invalidArray = false;
        try {
            for (var l : p.worldBoxesByRegion().values()) total += l.size();
        } catch (RuntimeException e) {
            invalidArray = true;
        }
        if (invalidArray) {
            Ui.colored(MubTheme.ERR, "Invalid array settings");
        } else {
            int col = total > CreateFromSelection.MAX_BOXES ? MubTheme.ERR
                    : total > CreateFromSelection.WARN_BOXES ? MubTheme.WARN : MubTheme.FG;
            String text = "Total boxes: " + total;
            if (total > CreateFromSelection.MAX_BOXES) text += " (too many for Manhattan)";
            else if (total > CreateFromSelection.WARN_BOXES) text += " (many)";
            Ui.colored(col, text);
        }

        if (ManhattanBridge.available()) {
            if (ImGui.button("Send to Manhattan")) SendFlow.send(p);
            ImGui.sameLine();
        }
        float prog = LlmExport.progress(p);
        if (ImGui.button(prog >= 0 ? "Export " + Math.round(prog * 100) + "%" : "Export (Manhattan / LLM)")) {
            LlmExport.start(p);
        }

        Ui.section("Regions");
        for (HeavymaticRegion r : p.spec().regions()) {
            ImGui.pushID("reg_" + r.name());
            int rgb = (r.color() != 0 ? r.color() : r.role().defaultColor()) & 0xFFFFFF;
            Ui.colored(rgb, r.name());
            ImGui.sameLine();
            Ui.smallDim(r.role().name() + " · " + r.boxes().size() + (r.boxes().size() == 1 ? " box" : " boxes"));
            ImGui.sameLine();
            boolean vis = p.isRegionVisible(r.name());
            if (ImGui.smallButton(vis ? "Visible" : "Hidden")) {
                p.setRegionVisible(r.name(), !vis);
            }
            ImGui.popID();
        }
    }

    private boolean intStepper(String label, String id, int value, java.util.function.IntConsumer setter, float sc) {
        ImInt v = new ImInt(value);
        ImGui.setNextItemWidth(100 * sc);
        boolean edited = ImGui.inputInt(id, v, 0, 0);
        if (edited) setter.accept(v.get());
        int step = (isShiftDown() ? 8 : 1) * (isAltDown() ? 4 : 1);
        ImGui.sameLine();
        if (ImGui.smallButton("-" + id)) {
            setter.accept(value - step);
            edited = true;
        }
        if (ImGui.isItemHovered()) ImGui.setTooltip("-" + step + " (Shift x8, Alt x4)");
        ImGui.sameLine();
        if (ImGui.smallButton("+" + id)) {
            setter.accept(value + step);
            edited = true;
        }
        if (ImGui.isItemHovered()) ImGui.setTooltip("+" + step + " (Shift x8, Alt x4)");
        ImGui.sameLine();
        ImGui.text(label);
        return edited;
    }

    private void drawPresetsTab(float sc) {
        boolean mhAvail = ManhattanBridge.available();
        List<Box3i> mhBoxes = mhAvail ? CreateFromSelection.manhattanBoxes() : List.of();
        if (!mhAvail) ImGui.beginDisabled();
        if (ImGui.button("New from Manhattan selection")) {
            CreateFromSelection.ask("New heavymatic from Manhattan selection", "selection", mhBoxes);
        }
        if (!mhAvail) {
            ImGui.endDisabled();
            if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) ImGui.setTooltip("Manhattan is not installed.");
        } else if (mhBoxes.isEmpty()) {
            if (ImGui.isItemHovered()) ImGui.setTooltip("Nothing is selected in Manhattan.");
        }

        if (LitematicaSelectionBridge.available()) {
            if (ImGui.getContentRegionAvailX() > 560 * sc) ImGui.sameLine();
            List<Box3i> lmBoxes = CreateFromSelection.litematicaBoxes();
            boolean hasLm = !lmBoxes.isEmpty();
            if (!hasLm) ImGui.beginDisabled();
            if (ImGui.button("New from Litematica selection")) {
                CreateFromSelection.ask("New heavymatic from Litematica selection", "selection", lmBoxes);
            }
            if (!hasLm) {
                ImGui.endDisabled();
                if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) ImGui.setTooltip("No active Litematica area selection.");
            }
        }

        ImGui.dummy(0, 4 * sc);
        ImGui.setNextItemWidth(Math.min(260 * sc, ImGui.getContentRegionAvailX()));
        ImGui.inputTextWithHint("##preset_filter", "Filter presets...", presetFilter);

        List<String> names = PresetLibrary.names();
        String q = presetFilter.get().trim().toLowerCase(Locale.ROOT);
        ImGui.separator();

        if (ImGui.beginChild("##hm_preset_list", 0, -1, false)) {
            int shown = 0;
            for (String name : names) {
                if (!q.isEmpty() && !name.toLowerCase(Locale.ROOT).contains(q)) continue;
                shown++;
                HeavymaticSpec spec = PresetLibrary.load(name).orElse(null);
                String info = spec == null ? "unreadable" : spec.regions().size() + " regions, " + spec.boxCount() + " boxes";
                ImGui.pushID("preset_" + name);
                if (spec == null) ImGui.beginDisabled();
                if (ImGui.smallButton("Place")) placePreset(name, spec);
                if (spec == null) ImGui.endDisabled();
                if (!quick) {
                    ImGui.sameLine();
                    if (ImGui.smallButton("Delete")) {
                        confirmDeleteOrRun("Delete preset",
                                "Delete preset " + name + "? Placements already in the world stay.",
                                () -> PresetLibrary.delete(name));
                    }
                }
                ImGui.sameLine();
                if (ImGui.selectable(name + " · " + info, name.equals(selectedPreset))) selectedPreset = name;
                ImGui.popID();
            }
            if (shown == 0) {
                Ui.smallDim(names.isEmpty() ? "No presets saved yet." : "No presets match the filter.");
            }
        }
        ImGui.endChild();
    }

    private void placePreset(String name, HeavymaticSpec spec) {
        if (spec == null) return;
        BlockPos pos = suggestPlacePos();
        if (pos == null) return;
        HeavymaticPlacement p = HeavymaticPlacement.create(spec, name, pos.getX(), pos.getY(), pos.getZ());
        PlacementStore.add(p);
        selectedPlacementId = p.id();
        selectedPreset = name;
        CreateFromSelection.say("Placed '" + name + "' at " + pos.getX() + " " + pos.getY() + " " + pos.getZ() + ".");
        windowOpen = false;
    }

    private static BlockPos suggestPlacePos() {
        Minecraft mc = Minecraft.getInstance();
        if (EditorMode.isActive()) {
            var t = EditorCamera.get().target();
            return new BlockPos((int) Math.floor(t.x), (int) Math.floor(t.y), (int) Math.floor(t.z));
        }
        return mc.player != null ? mc.player.blockPosition() : null;
    }

    // ------------------------------------------------------------------ modals

    private void drawNameRoleModal() {
        NameRolePrompt p = activeNameRole;
        if (p == null) return;
        float sc = Ui.s();
        ImGuiViewport vp = ImGui.getMainViewport();
        float w = 420 * sc, h = 210 * sc;
        ImGui.setNextWindowPos(vp.getPosX() + (vp.getSizeX() - w) * 0.5f, vp.getPosY() + (vp.getSizeY() - h) * 0.5f, ImGuiCond.Appearing);
        ImGui.setNextWindowSize(w, h, ImGuiCond.Appearing);

        ImBoolean open = new ImBoolean(true);
        if (Ui.beginWindow(p.heading + "###vitruvius_hm_namerole", open, ImGuiWindowFlags.NoDocking, 0.98f)) {
            ImGui.setNextItemWidth(-1);
            ImGui.inputText("Name##nr_name", p.name);
            RegionRole[] roles = RegionRole.values();
            String[] roleNames = new String[roles.length];
            for (int i = 0; i < roles.length; i++) roleNames[i] = roles[i].name();
            ImGui.setNextItemWidth(180 * sc);
            ImGui.combo("Role##nr_role", p.roleIdx, roleNames);

            boolean tooMany = p.boxCount > CreateFromSelection.MAX_BOXES;
            int col = tooMany ? MubTheme.ERR : p.boxCount > CreateFromSelection.WARN_BOXES ? MubTheme.WARN : MubTheme.FG;
            String boxInfo = p.boxCount + (p.boxCount == 1 ? " box" : " boxes");
            if (tooMany) boxInfo += ": too many, Manhattan accepts at most " + CreateFromSelection.MAX_BOXES + " per area.";
            else if (p.boxCount > CreateFromSelection.WARN_BOXES) boxInfo += ": many boxes, Manhattan will ask before taking this.";
            Ui.colored(col, boxInfo);

            String n = p.name.get().trim();
            if (n.isEmpty()) Ui.colored(MubTheme.WARN, "Enter a name.");
            else if (p.existingLower.contains(n.toLowerCase(Locale.ROOT))) {
                Ui.colored(MubTheme.WARN, "A preset with this name exists and will be replaced.");
            }

            ImGui.dummy(0, 6 * sc);
            boolean canSave = !n.isEmpty() && !tooMany;
            if (!canSave) ImGui.beginDisabled();
            if (ImGui.button("Save")) {
                activeNameRole = null;
                RegionRole chosen = roles[Math.max(0, Math.min(roles.length - 1, p.roleIdx.get()))];
                p.onOk.accept(n, chosen);
            }
            if (!canSave) ImGui.endDisabled();
            ImGui.sameLine();
            if (ImGui.button("Cancel")) {
                activeNameRole = null;
            }
        }
        Ui.endWindow();
        if (!open.get()) activeNameRole = null;
    }

    private void drawConfirmModal() {
        ConfirmPrompt c = activeConfirm;
        if (c == null) return;
        float sc = Ui.s();
        ImGuiViewport vp = ImGui.getMainViewport();
        float w = 440 * sc, h = 155 * sc;
        ImGui.setNextWindowPos(vp.getPosX() + (vp.getSizeX() - w) * 0.5f, vp.getPosY() + (vp.getSizeY() - h) * 0.5f, ImGuiCond.Appearing);
        ImGui.setNextWindowSize(w, h, ImGuiCond.Appearing);

        ImBoolean open = new ImBoolean(true);
        if (Ui.beginWindow(c.title + "###vitruvius_hm_confirm", open, ImGuiWindowFlags.NoDocking, 0.98f)) {
            ImGui.textWrapped(c.message);
            ImGui.dummy(0, 10 * sc);
            if (ImGui.button("Confirm")) {
                activeConfirm = null;
                if (c.yes != null) c.yes.run();
            }
            ImGui.sameLine();
            if (ImGui.button("Cancel")) {
                activeConfirm = null;
                if (c.no != null) c.no.run();
            }
        }
        Ui.endWindow();
        if (!open.get()) {
            activeConfirm = null;
            if (c.no != null) c.no.run();
        }
    }

    // ------------------------------------------------------------------ transform helpers

    private static void setOrigin(HeavymaticPlacement p, int axis, int v) {
        Transform t = p.transform();
        int[] o = {t.originX(), t.originY(), t.originZ()};
        o[axis] = v;
        p.setOrigin(o[0], o[1], o[2]);
    }

    private static void setCopies(HeavymaticPlacement p, int axis, int v) {
        ArrayConfig a = p.transform().array();
        int[] c = {a.copiesX(), a.copiesY(), a.copiesZ()};
        c[axis] = v;
        applyTransform(p, p.transform().rotation(), p.transform().mirror(),
                new ArrayConfig(c[0], c[1], c[2], a.gapX(), a.gapY(), a.gapZ()));
    }

    private static void setGap(HeavymaticPlacement p, int axis, int v) {
        ArrayConfig a = p.transform().array();
        int[] g = {a.gapX(), a.gapY(), a.gapZ()};
        g[axis] = v;
        applyTransform(p, p.transform().rotation(), p.transform().mirror(),
                new ArrayConfig(a.copiesX(), a.copiesY(), a.copiesZ(), g[0], g[1], g[2]));
    }

    private static void applyTransform(HeavymaticPlacement p, Rotation r, Mirror m, ArrayConfig a) {
        int[] size = transformedSize(p, r, m);
        int[] c = {a.copiesX(), a.copiesY(), a.copiesZ()};
        int[] g = {a.gapX(), a.gapY(), a.gapZ()};
        for (int i = 0; i < 3; i++) {
            c[i] = Math.max(1, Math.min(MAX_COPIES, c[i]));
            g[i] = Math.max(1 - size[i], Math.min(MAX_GAP, g[i]));
        }
        Transform t = p.transform();
        p.setTransform(new Transform(t.originX(), t.originY(), t.originZ(), r, m,
                new ArrayConfig(c[0], c[1], c[2], g[0], g[1], g[2])));
    }

    private static int[] transformedSize(HeavymaticPlacement p, Rotation r, Mirror m) {
        List<Box3i> all = new ArrayList<>();
        for (HeavymaticRegion region : p.spec().regions()) all.addAll(region.boxes());
        Transform plain = new Transform(0, 0, 0, r, m, ArrayConfig.NONE);
        Box3i b = null;
        for (Box3i box : plain.apply(all)) b = b == null ? box : b.union(box);
        if (b == null) return new int[] {1, 1, 1};
        return new int[] {b.maxX() - b.minX() + 1, b.maxY() - b.minY() + 1, b.maxZ() - b.minZ() + 1};
    }

    private static Rotation nextRotation(Rotation r) {
        return switch (r) {
            case NONE -> Rotation.CLOCKWISE_90;
            case CLOCKWISE_90 -> Rotation.CLOCKWISE_180;
            case CLOCKWISE_180 -> Rotation.COUNTERCLOCKWISE_90;
            case COUNTERCLOCKWISE_90 -> Rotation.NONE;
        };
    }

    private static Mirror nextMirror(Mirror m) {
        return switch (m) {
            case NONE -> Mirror.FRONT_BACK;
            case FRONT_BACK -> Mirror.LEFT_RIGHT;
            case LEFT_RIGHT -> Mirror.NONE;
        };
    }

    private static String degrees(Rotation r) {
        return switch (r) {
            case NONE -> "0";
            case CLOCKWISE_90 -> "90";
            case CLOCKWISE_180 -> "180";
            case COUNTERCLOCKWISE_90 -> "270";
        };
    }

    private static String regionBoxSummary(HeavymaticPlacement p) {
        try {
            int boxes = 0;
            for (var l : p.worldBoxesByRegion().values()) boxes += l.size();
            int regions = p.spec().regions().size();
            return regions + (regions == 1 ? " region, " : " regions, ") + boxes + (boxes == 1 ? " box" : " boxes");
        } catch (RuntimeException e) {
            return "invalid array settings";
        }
    }

    private static boolean isShiftDown() {
        return LiskovUiHost.isKeyDown(GLFW.GLFW_KEY_LEFT_SHIFT) || LiskovUiHost.isKeyDown(GLFW.GLFW_KEY_RIGHT_SHIFT);
    }

    private static boolean isAltDown() {
        return LiskovUiHost.isKeyDown(GLFW.GLFW_KEY_LEFT_ALT) || LiskovUiHost.isKeyDown(GLFW.GLFW_KEY_RIGHT_ALT);
    }
}
