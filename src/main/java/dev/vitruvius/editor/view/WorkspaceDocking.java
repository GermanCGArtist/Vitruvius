package dev.vitruvius.editor.view;

import com.google.gson.Gson;
import dev.vitruvius.editor.EditorSession;
import imgui.ImGui;
import imgui.ImGuiWindowClass;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiDir;
import imgui.flag.ImGuiDockNodeFlags;
import imgui.internal.ImGuiDockNode;
import imgui.type.ImInt;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.CRC32;

/** Stores only this editor's dock tree and panels. Liskov 0.4.4 disables the shared ImGui INI file. */
final class WorkspaceDocking {
    private static final Gson JSON = new Gson();
    private static final int DOCK_SPACE = 1 << 10; // ImGuiDockNodeFlags_DockSpace in imgui 1.90
    private static final int FLAGS = ImGuiDockNodeFlags.PassthruCentralNode | ImGuiDockNodeFlags.NoDockingOverCentralNode;
    private static final int CLASS_ID = 0x56495445;

    private record Split(int id, int axis, float fraction, Boolean centralFirst, Split first, Split second) {}
    private record Panel(float x, float y, float width, float height, int dock) {}
    private record Layout(Split root, Map<String, Panel> panels) {}

    private static WorkspaceDocking current;
    private final Map<String, String> windows = new LinkedHashMap<>();
    private final Map<String, Panel> restored = new LinkedHashMap<>();
    private final Map<Integer, Integer> rebuilt = new LinkedHashMap<>();
    private final java.util.Set<String> initialized = new java.util.HashSet<>();
    private ImGuiWindowClass windowClass;
    private int dockId;
    private String prefix;

    void draw(EditorSession session, String key) {
        current = this;
        if (windowClass == null) {
            windowClass = new ImGuiWindowClass();
            windowClass.setClassId(CLASS_ID);
            windowClass.setDockingAllowUnclassed(false);
        }
        var viewport = ImGui.getMainViewport();
        if (!key.equals(prefix)) {
            prefix = key;
            CRC32 hash = new CRC32();
            hash.update(("vitruvius:" + key).getBytes(StandardCharsets.UTF_8));
            dockId = (int) hash.getValue() | 1;
            initialized.clear();
            windows.clear();
            restored.clear();
            rebuilt.clear();

            Layout layout = load(session, key);
            if (layout != null && layout.panels() != null) restored.putAll(layout.panels());
            if (!valid(imgui.internal.ImGui.dockBuilderGetNode(dockId)) && layout != null && layout.root() != null) {
                imgui.internal.ImGui.dockBuilderAddNode(dockId, DOCK_SPACE | FLAGS);
                imgui.internal.ImGui.dockBuilderSetNodeSize(dockId, viewport.getSizeX(), viewport.getSizeY());
                rebuild(layout.root(), dockId, 0);
                imgui.internal.ImGui.dockBuilderFinish(dockId);
            }
        }
        ImGui.dockSpaceOverViewport(dockId, viewport, FLAGS, windowClass);
    }

    private static Layout load(EditorSession session, String key) {
        String saved = session.uiSetting(key + ".dock", "");
        try {
            return saved.isEmpty() ? null : JSON.fromJson(saved, Layout.class);
        } catch (com.google.gson.JsonParseException ignored) {
            return null;
        }
    }

    void window(String name, String id) {
        if (windowClass == null) return;
        ImGui.setNextWindowClass(windowClass);
        windows.put(name, id);
        if (!initialized.add(id)) return;
        Panel panel = restored.get(id);
        if (panel == null) return;
        int target = rebuilt.getOrDefault(panel.dock(), panel.dock());
        if (target != 0 && valid(imgui.internal.ImGui.dockBuilderGetNode(target))) {
            imgui.internal.ImGui.dockBuilderDockWindow(name, target);
            ImGui.setNextWindowDockID(target, ImGuiCond.Always);
            return;
        }
        var viewport = ImGui.getMainViewport();
        float width = Math.min(panel.width(), viewport.getSizeX());
        float height = Math.min(panel.height(), viewport.getSizeY());
        if (width <= 0 || height <= 0) return;
        ImGui.setNextWindowPos(viewport.getPosX() + Math.clamp(panel.x(), 0, viewport.getSizeX() - width),
                viewport.getPosY() + Math.clamp(panel.y(), 0, viewport.getSizeY() - height), ImGuiCond.Appearing);
        ImGui.setNextWindowSize(width, height, ImGuiCond.Appearing);
    }

    static void recordWindow(String name) {
        if (current == null) return;
        String id = current.windows.get(name);
        if (id == null) return;
        var viewport = ImGui.getMainViewport();
        current.restored.put(id, new Panel(ImGui.getWindowPosX() - viewport.getPosX(),
                ImGui.getWindowPosY() - viewport.getPosY(), ImGui.getWindowWidth(), ImGui.getWindowHeight(),
                ImGui.getWindowDockID()));
    }

    void save(EditorSession session, String key) {
        if (!key.equals(prefix)) return;
        Layout layout = new Layout(capture(imgui.internal.ImGui.dockBuilderGetNode(dockId)), restored);
        session.setUiSetting(key + ".dock", JSON.toJson(layout));
    }

    private static boolean valid(ImGuiDockNode node) { return node != null && node.ptr != 0; }

    private static Split capture(ImGuiDockNode node) {
        if (!valid(node)) return null;
        if (!node.isSplitNode()) return new Split(node.getID(), -1, 0, null, null, null);
        var first = node.getChildNodeFirst();
        var second = node.getChildNodeSecond();
        if (!valid(first) || !valid(second)) return null;
        int axis = node.getSplitAxis();
        float a = axis == 0 ? first.getSizeRefX() : first.getSizeRefY();
        float b = axis == 0 ? second.getSizeRefX() : second.getSizeRefY();
        return new Split(node.getID(), axis, a + b > 0 ? a / (a + b) : .5f,
                first.isCentralNode() || first.getHasCentralNodeChild(), capture(first), capture(second));
    }

    private void rebuild(Split split, int node, int depth) {
        rebuilt.put(split.id(), node);
        if (depth >= 12 || split.first() == null || split.second() == null) return;
        var first = new ImInt();
        var second = new ImInt();
        float fraction = Math.clamp(split.fraction(), .05f, .95f);
        boolean centralFirst = !Boolean.FALSE.equals(split.centralFirst());
        if (centralFirst) {
            imgui.internal.ImGui.dockBuilderSplitNode(node, split.axis() == 0 ? ImGuiDir.Right : ImGuiDir.Down,
                    1 - fraction, second, first);
        } else {
            imgui.internal.ImGui.dockBuilderSplitNode(node, split.axis() == 0 ? ImGuiDir.Left : ImGuiDir.Up,
                    fraction, first, second);
        }
        if (first.get() != 0 && second.get() != 0) {
            rebuild(split.first(), first.get(), depth + 1);
            rebuild(split.second(), second.get(), depth + 1);
        }
    }
}
