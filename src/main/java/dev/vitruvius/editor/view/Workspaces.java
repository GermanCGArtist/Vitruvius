package dev.vitruvius.editor.view;

import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.cam.EditorCamera;
import dev.vitruvius.editor.core.ProjectNode;
import dev.vitruvius.editor.plan.PlanningWindow;
import dev.vitruvius.heavymatica.ui.HeavymaticWindow;
import imgui.ImGui;
import imgui.flag.ImGuiWindowFlags;
import net.minecraft.world.phys.AABB;

import java.util.List;
import java.util.UUID;

/** Workspace UI state. Window IDs scope Liskov's native ImGui layouts without changing other mods' settings. */
public final class Workspaces {
    public enum Kind {
        LAYOUT("Layout"), ASSEMBLY("Assembly"), ASSETS("Assets"), PLANNING("Planning"),
        TERRAIN("Terrain"), VERIFY("Verify");

        final String label;
        Kind(String label) { this.label = label; }
    }

    private record PanelState(boolean outliner, boolean properties, boolean map, boolean shape, boolean chat,
                              boolean assets, boolean hidden, boolean planning, boolean terrain,
                              String search, dev.vitruvius.editor.ui.TreeModel.Chip chip,
                              dev.vitruvius.editor.ui.TreeModel.View view, EditorSession.Tool tool) {}
    private final java.util.EnumMap<Kind, PanelState> panels = new java.util.EnumMap<>(Kind.class);
    private Kind active = Kind.LAYOUT;
    private Kind requested;
    private EditorSession session;
    private boolean confirmReset;
    private long nextSave;
    private UUID inspectedProject;
    private Kind inspectedWorkspace;
    private EditorCamera.View unassignedView;
    private final WorkspaceDocking docking = new WorkspaceDocking();

    public static float height() { return Math.max(ImGui.getFrameHeight() + 8 * Ui.s(), 34 * Ui.s()); }

    public void request(Kind workspace) { requested = workspace; }

    public Kind active() { return active; }

    public void drawDockspace(EditorSession s) {
        docking.draw(s, key(active) + "." + generation(s, active));
    }

    public void beforeDraw(EditorSession s) {
        if (session == null) {
            session = s;
            apply(s, load(s, active, generation(s, active)));
            restoreCamera(s, s.scene().activeProject(), false);
        }
        if (s.workbench.open && active != Kind.ASSEMBLY && requested == null) requested = Kind.ASSEMBLY;
        if (!s.workbench.open && active == Kind.ASSEMBLY && requested == null) requested = Kind.LAYOUT;
        if (requested != null && requested != active) {
            save(s);
            s.gizmo.cancel();
            active = requested;
            if (active != Kind.LAYOUT) s.libraryAssetToPlace = null;
            apply(s, panels.getOrDefault(active, load(s, active, generation(s, active))));
            s.workbench.open = active == Kind.ASSEMBLY;
            restoreCamera(s, s.scene().activeProject(), false);
        }
        requested = null;
        if (active == Kind.PLANNING || active == Kind.VERIFY) {
            ProjectNode project = s.scene().activeProject();
            UUID id = project == null ? null : project.id();
            if (active != inspectedWorkspace || !java.util.Objects.equals(id, inspectedProject)) {
                inspectedWorkspace = active;
                inspectedProject = id;
                boolean visible = PlanningWindow.isOpen();
                if (project != null) PlanningWindow.open(s, List.of(project), active == Kind.VERIFY);
                PlanningWindow.setVisible(visible);
            }
        } else {
            inspectedWorkspace = null;
        }
    }

    public void draw(EditorSession s) {
        var vp = ImGui.getMainViewport();
        ImGui.setNextWindowPos(vp.getPosX(), vp.getPosY());
        ImGui.setNextWindowSize(vp.getSizeX(), height());
        int flags = ImGuiWindowFlags.NoDocking | ImGuiWindowFlags.NoResize | ImGuiWindowFlags.NoTitleBar
                | ImGuiWindowFlags.NoMove | ImGuiWindowFlags.NoSavedSettings | ImGuiWindowFlags.NoScrollbar
                | ImGuiWindowFlags.NoScrollWithMouse | ImGuiWindowFlags.NoCollapse;
        ImGui.pushStyleVar(imgui.flag.ImGuiStyleVar.WindowPadding, 8 * Ui.s(), 4 * Ui.s());
        if (ImGui.begin("##vitruvius-workspaces", flags)) {
            float width = 0;
            for (Kind kind : Kind.values()) width += ImGui.calcTextSizeX(kind.label) + 24 * Ui.s();
            if (ImGui.getContentRegionAvailX() >= width) {
                for (Kind kind : Kind.values()) {
                    if (kind != Kind.LAYOUT) ImGui.sameLine();
                    if (Ui.button(kind.label, active == kind, true, 0, null)) request(kind);
                    dev.vitruvius.editor.EditorUiTest.item(dev.vitruvius.editor.EditorUiTest.Target.valueOf("WORKSPACE_" + kind.name()));
                }
            } else {
                ImGui.setNextItemWidth(Math.min(ImGui.getContentRegionAvailX(), 180 * Ui.s()));
                if (ImGui.beginCombo("##workspace", active.label)) {
                    for (Kind kind : Kind.values()) if (ImGui.selectable(kind.label, active == kind)) request(kind);
                    ImGui.endCombo();
                }
            }
            if (active == Kind.ASSEMBLY) {
                ImGui.sameLine();
                if (ImGui.button("Windows")) ImGui.openPopup("##assemblyWindows");
                if (ImGui.beginPopup("##assemblyWindows")) {
                    EditorChrome.windowItems(s);
                    ImGui.endPopup();
                }
            }
            if (confirmReset) {
                ImGui.openPopup("Reset all workspaces?");
                confirmReset = false;
            }
            if (ImGui.beginPopupModal("Reset all workspaces?", ImGuiWindowFlags.AlwaysAutoResize)) {
                ImGui.text("Restore the default layout in all six workspaces?");
                if (ImGui.button("Reset all")) {
                    for (Kind kind : Kind.values()) reset(s, kind);
                    ImGui.closeCurrentPopup();
                }
                ImGui.sameLine();
                if (ImGui.button("Cancel")) ImGui.closeCurrentPopup();
                ImGui.endPopup();
            }
        }
        ImGui.end();
        ImGui.popStyleVar();
        long now = System.nanoTime();
        if (now >= nextSave) {
            nextSave = now + 2_000_000_000L;
            savePanels(s);
            s.rememberActiveProjectSelection();
        }
    }

    public void layoutMenu(EditorSession s) {
        if (ImGui.menuItem("Reset current workspace")) reset(s, active);
        dev.vitruvius.editor.EditorUiTest.item(dev.vitruvius.editor.EditorUiTest.Target.RESET_LAYOUT);
        String previous = s.uiSetting(key(active) + ".previous", active == Kind.LAYOUT ? "classic" : "");
        if (!previous.isEmpty()) {
            if (ImGui.menuItem("Restore previous layout")) setGeneration(s, active, previous);
            dev.vitruvius.editor.EditorUiTest.item(dev.vitruvius.editor.EditorUiTest.Target.RESTORE_LAYOUT);
        }
        if (active == Kind.LAYOUT && ImGui.menuItem("Classic layout")) setGeneration(s, active, "classic");
        if (ImGui.menuItem("Reset all workspaces…")) confirmReset = true;
    }

    private void reset(EditorSession s, Kind kind) {
        s.setUiSetting(key(kind) + ".previous", generation(s, kind));
        setGeneration(s, kind, UUID.randomUUID().toString());
    }

    private void setGeneration(EditorSession s, Kind kind, String generation) {
        if (kind == active) savePanels(s);
        s.setUiSetting(key(kind) + ".layout", generation);
        panels.remove(kind);
        if (kind == active) apply(s, load(s, kind, generation));
    }

    public String layoutKey(EditorSession s) { return key(active) + "." + generation(s, active); }

    public boolean classic(EditorSession s) { return generation(s, active).equals("classic"); }

    public String window(EditorSession s, String title, String id) {
        String name = classic(s) && active == Kind.LAYOUT ? title + "###" + id
                : title + "###vitruvius-" + active.name() + "-" + generation(s, active) + "-" + id;
        docking.window(name, id);
        return name;
    }

    private static String key(Kind kind) { return "workspace." + kind.name(); }
    private static String generation(EditorSession s, Kind kind) {
        return s.uiSetting(key(kind) + ".layout", "default");
    }

    public void save(EditorSession s) {
        if (session == null) return;
        savePanels(s);
        s.rememberActiveProjectSelection();
        ProjectNode project = s.scene().activeProject();
        if (project != null) leaveProject(project.id());
    }

    private void savePanels(EditorSession s) {
        PanelState state = new PanelState(s.showScene, s.showProperties, s.showTopView, s.showShape, s.showChat,
                s.showAssets, s.windowsHidden, PlanningWindow.isOpen(), HeavymaticWindow.isWindowOpen(),
                s.tree.search(), s.tree.chip(), s.tree.view(), s.tool());
        panels.put(active, state);
        String prefix = key(active) + "." + generation(s, active);
        docking.save(s, prefix);
        s.setUiSetting(prefix + ".panels", (state.outliner ? "1" : "0") + (state.properties ? "1" : "0")
                + (state.map ? "1" : "0") + (state.shape ? "1" : "0") + (state.chat ? "1" : "0")
                + (state.assets ? "1" : "0") + (state.hidden ? "1" : "0") + (state.planning ? "1" : "0")
                + (state.terrain ? "1" : "0"));
    }

    private PanelState load(EditorSession s, Kind kind, String generation) {
        String fallback = switch (kind) {
            case LAYOUT -> generation.equals("classic") ? "111000000" : "110000000";
            case ASSETS -> "000001000";
            case TERRAIN -> "000000001";
            case PLANNING, VERIFY -> "000000010";
            default -> "000000000";
        };
        String flags = s.uiSetting(key(kind) + "." + generation + ".panels", fallback);
        if (flags.length() != 9) flags = fallback;
        return new PanelState(flags.charAt(0) == '1', flags.charAt(1) == '1', flags.charAt(2) == '1',
                flags.charAt(3) == '1', flags.charAt(4) == '1', flags.charAt(5) == '1', flags.charAt(6) == '1',
                flags.charAt(7) == '1', flags.charAt(8) == '1', "", s.tree.chip(), s.tree.view(), EditorSession.Tool.SELECT);
    }

    private void apply(EditorSession s, PanelState state) {
        s.showScene = state.outliner;
        s.showProperties = state.properties;
        s.showTopView = state.map;
        s.showShape = state.shape;
        s.showChat = state.chat;
        s.showAssets = state.assets;
        s.windowsHidden = state.hidden;
        s.soloWindow = null;
        s.tree.setSearch(state.search);
        s.tree.setChip(state.chip);
        s.tree.setView(state.view);
        s.setTool(state.tool);
        PlanningWindow.setVisible(state.planning);
        if (state.terrain) HeavymaticWindow.openWindow();
        else HeavymaticWindow.closeWindow();
    }

    private String cameraKey(UUID project) { return key(active) + ".camera." + project; }

    public void leaveProject(UUID id) {
        if (session == null || id == null) return;
        EditorCamera.View v = EditorCamera.get().view();
        if (v.equals(unassignedView)) return;
        session.setUiSetting(cameraKey(id), v.x() + "," + v.y() + "," + v.z() + "," + v.distance()
                + "," + v.yaw() + "," + v.pitch() + "," + v.ortho());
        unassignedView = v;
    }

    public void restoreProjectView(EditorSession s, ProjectNode project) {
        restoreCamera(s, project, true);
    }

    private void restoreCamera(EditorSession s, ProjectNode project, boolean frame) {
        if (project == null) return;
        String[] parts = s.uiSetting(cameraKey(project.id()), "").split(",");
        if (parts.length == 7) {
            try {
                EditorCamera.get().restore(new EditorCamera.View(Double.parseDouble(parts[0]), Double.parseDouble(parts[1]),
                        Double.parseDouble(parts[2]), Float.parseFloat(parts[3]), Float.parseFloat(parts[4]),
                        Float.parseFloat(parts[5]), Boolean.parseBoolean(parts[6])));
                unassignedView = null;
                return;
            } catch (NumberFormatException ignored) {
                // Older or damaged settings can fall back to framing the project.
            }
        }
        if (frame) {
            var box = s.boxes().unionOf(s.scene(), List.of(project.id()));
            if (box != null) {
                EditorCamera.get().frame(new AABB(box.min().x(), box.min().y(), box.min().z(),
                        box.maxExclusive().x(), box.maxExclusive().y(), box.maxExclusive().z()));
            }
        }
        unassignedView = null;
    }
}
