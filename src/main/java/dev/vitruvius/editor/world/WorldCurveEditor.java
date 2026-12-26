package dev.vitruvius.editor.world;

import dev.liskov.ui.host.LiskovUiHost;
import dev.liskov.ui.theme.MubTheme;
import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.cam.EditorCamera;
import dev.vitruvius.editor.core.AssemblyNode;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.mc.Picking;
import dev.vitruvius.editor.mc.TransformMath;
import dev.vitruvius.editor.pick.ViewMath;
import dev.vitruvius.editor.ui.ToastQueue;
import dev.vitruvius.editor.view.Ui;
import dev.vitruvius.editor.workbench.AssemblyGraph;
import dev.vitruvius.editor.workbench.Curve;
import dev.vitruvius.editor.workbench.ProceduralAssets;
import dev.vitruvius.editor.workbench.Vec3d;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiWindowFlags;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Interactive curve drawing and editing directly over Minecraft world geometry and placed schematics
 * in the F6 scene editor. Drives {@code CURVE_INPUT} overrides on placed HDAs, or lets the user draw
 * a curve first and spawn a curve-enabled HDA along it.
 */
public final class WorldCurveEditor {
    public enum Mode { OFF, DRAW, EDIT, CREATE_ASSET }
    public enum Snap {
        WORLD_ONLY("MC world"),
        SURFACE("MC + schematics"),
        LEVEL_XZ("Level XZ");
        public final String label;
        Snap(String label) { this.label = label; }
        public Snap next() { return values()[(ordinal() + 1) % values().length]; }
    }

    private static final int COLOR_LINE = 0x4DF0A0;
    private static final int COLOR_START = 0x5BD66F;
    private static final int COLOR_END = 0xFF9F43;
    private static final int COLOR_POINT = 0x8FC7FF;
    private static final int COLOR_SELECTED = 0xFFE066;
    private static final int COLOR_HOVER = 0x4DE8F0;
    private static final int COLOR_GHOST = 0x7DE8FF;
    private static final float PICK_RADIUS_PX = 16f;

    private Mode mode = Mode.OFF;
    private Snap snap = Snap.WORLD_ONLY;
    private int axisLock = -1; // -1 free, 0 X, 1 Y, 2 Z
    private double planeY = 64.0;
    private boolean surfaceOffset = true; // place on top of hit face (+normal)

    private UUID ownerId;
    private String controlKey;
    private final List<Vec3d> points = new ArrayList<>(); // local coords when ownerId != null; world coords for CREATE_ASSET
    private List<Vec3d> originalPoints = List.of();
    private boolean originalClosed, originalSmooth;
    private boolean closed, smooth;

    private int selectedIdx = -1;
    private int hoverIdx = -1;
    private int hoverMidIdx = -1;
    private boolean dragging;
    private Vec3d hoverWorldPos;

    private boolean openAssetPicker;
    private List<AssetChoice> assetChoices = List.of();
    private record AssetChoice(Path path, String name, String curvePortId, String curvePortName) {}

    public boolean active() { return mode != Mode.OFF; }
    public Mode mode() { return mode; }
    public UUID ownerId() { return ownerId; }
    public String controlKey() { return controlKey; }
    public boolean owningMouse() { return active() && !openAssetPicker; }
    public boolean isEditing(UUID assemblyId, String key) {
        return active() && assemblyId != null && assemblyId.equals(ownerId) && key != null && key.equals(controlKey);
    }

    public void startDraw(EditorSession s, AssemblyNode assembly, String key, Curve.OverrideData initial) {
        begin(s, assembly, key, initial, Mode.DRAW);
        s.toast(ToastQueue.Level.INFO, "Click MC blocks to draw curve points · Enter to finish · RMB/Esc to cancel");
    }

    public void startEdit(EditorSession s, AssemblyNode assembly, String key, Curve.OverrideData initial) {
        begin(s, assembly, key, initial, Mode.EDIT);
        s.toast(ToastQueue.Level.INFO, "Drag points to move · Click midpoints to insert · X deletes · Enter to finish");
    }

    public void startCreateAsset(EditorSession s) {
        mode = Mode.CREATE_ASSET;
        ownerId = null;
        controlKey = null;
        points.clear();
        originalPoints = List.of();
        closed = false;
        smooth = false;
        selectedIdx = -1;
        hoverIdx = -1;
        hoverMidIdx = -1;
        dragging = false;
        axisLock = -1;
        openAssetPicker = false;
        planeY = Math.floor(EditorCamera.get().target().y);
        s.toast(ToastQueue.Level.INFO, "Click MC blocks to draw a path · Enter to choose an HDA asset");
    }

    private void begin(EditorSession s, AssemblyNode assembly, String key, Curve.OverrideData initial, Mode target) {
        mode = target;
        ownerId = assembly.id();
        controlKey = key;
        points.clear();
        if (initial != null) {
            points.addAll(initial.points());
            closed = initial.closed();
            smooth = initial.smooth();
        } else {
            closed = false;
            smooth = false;
        }
        originalPoints = List.copyOf(points);
        originalClosed = closed;
        originalSmooth = smooth;
        selectedIdx = points.isEmpty() ? -1 : points.size() - 1;
        hoverIdx = -1;
        hoverMidIdx = -1;
        dragging = false;
        axisLock = -1;
        openAssetPicker = false;
        Transform w = s.scene().worldTransform(assembly);
        planeY = points.isEmpty() ? w.pos().y() : localToWorld(w, points.getLast()).y();
    }

    public void finish(EditorSession s) {
        if (mode == Mode.CREATE_ASSET) {
            if (points.size() < 2) {
                s.toast(ToastQueue.Level.WARN, "Place at least 2 points first");
                exit();
                return;
            }
            loadCurveAssetChoices(s);
            openAssetPicker = true;
            return;
        }
        commit(s, false);
        exit();
    }

    public void cancel(EditorSession s) {
        if (ownerId != null && s.scene().byId(ownerId) instanceof AssemblyNode assembly && assembly.isLinked()) {
            points.clear();
            points.addAll(originalPoints);
            closed = originalClosed;
            smooth = originalSmooth;
            commit(s, true);
        }
        exit();
    }

    public void exit() {
        mode = Mode.OFF;
        ownerId = null;
        controlKey = null;
        points.clear();
        dragging = false;
        openAssetPicker = false;
        hoverIdx = -1;
        hoverMidIdx = -1;
        hoverWorldPos = null;
        axisLock = -1;
    }

    // ------------------------------------------------------------------ pure math (unit tested)

    public static Vec3d localToWorld(Transform world, Vec3d local) {
        double rx = local.x(), ry = local.y(), rz = local.z();
        if (world.mirror() == dev.vitruvius.editor.core.Mirror.FRONT_BACK) rx = -rx;
        else if (world.mirror() == dev.vitruvius.editor.core.Mirror.LEFT_RIGHT) rz = -rz;
        double x = rx, z = rz;
        switch (world.rot()) {
            case CW_90 -> { x = -rz; z = rx; }
            case CW_180 -> { x = -rx; z = -rz; }
            case CCW_90 -> { x = rz; z = -rx; }
            default -> {}
        }
        return new Vec3d(x + world.pos().x(), ry + world.pos().y(), z + world.pos().z());
    }

    public static Vec3d worldToLocal(Transform world, Vec3d wp) {
        double x = wp.x() - world.pos().x();
        double y = wp.y() - world.pos().y();
        double z = wp.z() - world.pos().z();
        double rx = x, rz = z;
        switch (world.rot()) {
            case CW_90 -> { rx = z; rz = -x; }
            case CW_180 -> { rx = -x; rz = -z; }
            case CCW_90 -> { rx = -z; rz = x; }
            default -> {}
        }
        if (world.mirror() == dev.vitruvius.editor.core.Mirror.FRONT_BACK) rx = -rx;
        else if (world.mirror() == dev.vitruvius.editor.core.Mirror.LEFT_RIGHT) rz = -rz;
        return new Vec3d(rx, y, rz);
    }

    public static Vec3d applyAxisLock(Vec3d anchor, Vec3d target, int axisLock) {
        if (anchor == null || axisLock < 0 || axisLock > 2) return target;
        return new Vec3d(
                axisLock == 0 ? target.x() : anchor.x(),
                axisLock == 1 ? target.y() : anchor.y(),
                axisLock == 2 ? target.z() : anchor.z()
        );
    }

    public static Vec3d intersectPlaneY(double[] origin, double[] dir, double planeY) {
        if (Math.abs(dir[1]) < 1e-6) return null;
        double t = (planeY - origin[1]) / dir[1];
        if (t <= 0 || t > 512) return null;
        return new Vec3d(Math.floor(origin[0] + dir[0] * t), Math.floor(planeY), Math.floor(origin[2] + dir[2] * t));
    }

    public static double curveLength(List<Vec3d> pts, boolean closed) {
        if (pts.size() < 2) return 0;
        double total = 0;
        int segs = closed && pts.size() > 2 ? pts.size() : pts.size() - 1;
        for (int i = 0; i < segs; i++) total += pts.get(i).distance(pts.get((i + 1) % pts.size()));
        return total;
    }

    // ------------------------------------------------------------------ input

    public boolean onMouseButton(EditorSession s, Minecraft mc, int button, int action) {
        if (!active() || openAssetPicker) return false;
        if (action == GLFW.GLFW_RELEASE && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            if (dragging) {
                dragging = false;
                s.undoStack().breakMerge();
            }
            return true;
        }
        if (action != GLFW.GLFW_PRESS) return false;
        if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            if (dragging) {
                dragging = false;
                return true;
            }
            finish(s);
            return true;
        }
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return false;

        Transform world = currentWorldTransform(s);
        updateHover(mc, world);
        if (mode == Mode.DRAW || mode == Mode.CREATE_ASSET) {
            if (hoverWorldPos != null) {
                Vec3d next = axisLock >= 0 && !points.isEmpty()
                        ? applyAxisLock(worldPt(world, points.getLast()), hoverWorldPos, axisLock)
                        : hoverWorldPos;
                Vec3d stored = mode == Mode.CREATE_ASSET ? next : worldToLocal(world, next);
                points.add(stored);
                selectedIdx = points.size() - 1;
                planeY = next.y();
                if (mode != Mode.CREATE_ASSET) commit(s, false);
            }
            return true;
        }
        // EDIT mode
        if (hoverIdx >= 0) {
            selectedIdx = hoverIdx;
            dragging = true;
            planeY = worldPt(world, points.get(selectedIdx)).y();
            return true;
        }
        if (hoverMidIdx >= 0) {
            int seg = hoverMidIdx;
            int next = (seg + 1) % points.size();
            Vec3d mid = points.get(seg).add(points.get(next)).scale(0.5);
            Vec3d rounded = new Vec3d(Math.round(mid.x()), Math.round(mid.y()), Math.round(mid.z()));
            points.add(seg + 1, rounded);
            selectedIdx = seg + 1;
            dragging = true;
            commit(s, false);
            return true;
        }
        return true;
    }

    public boolean onKey(EditorSession s, int key) {
        if (!active() || openAssetPicker) return false;
        switch (key) {
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> { finish(s); return true; }
            case GLFW.GLFW_KEY_ESCAPE -> { cancel(s); return true; }
            case GLFW.GLFW_KEY_P -> { snap = snap.next(); return true; }
            case GLFW.GLFW_KEY_X -> {
                if (mode == Mode.EDIT && selectedIdx >= 0 && points.size() > 1 && !dragging) {
                    points.remove(selectedIdx);
                    selectedIdx = Math.min(selectedIdx, points.size() - 1);
                    commit(s, false);
                } else {
                    axisLock = axisLock == 0 ? -1 : 0;
                }
                return true;
            }
            case GLFW.GLFW_KEY_Y -> { axisLock = axisLock == 1 ? -1 : 1; return true; }
            case GLFW.GLFW_KEY_Z -> { axisLock = axisLock == 2 ? -1 : 2; return true; }
            case GLFW.GLFW_KEY_DELETE -> {
                if (selectedIdx >= 0 && points.size() > 1) {
                    points.remove(selectedIdx);
                    selectedIdx = Math.min(selectedIdx, points.size() - 1);
                    if (mode != Mode.CREATE_ASSET) commit(s, false);
                }
                return true;
            }
            case GLFW.GLFW_KEY_BACKSPACE -> {
                if (!points.isEmpty()) {
                    points.removeLast();
                    selectedIdx = points.size() - 1;
                    if (mode != Mode.CREATE_ASSET) commit(s, false);
                }
                return true;
            }
            case GLFW.GLFW_KEY_C -> {
                closed = !closed;
                if (mode != Mode.CREATE_ASSET) commit(s, false);
                return true;
            }
            case GLFW.GLFW_KEY_M -> {
                smooth = !smooth;
                if (mode != Mode.CREATE_ASSET) commit(s, false);
                return true;
            }
            case GLFW.GLFW_KEY_R -> {
                Collections.reverse(points);
                if (mode != Mode.CREATE_ASSET) commit(s, false);
                return true;
            }
            case GLFW.GLFW_KEY_F -> { conformToTerrain(s); return true; }
            default -> { return false; }
        }
    }

    public void conformToTerrain(EditorSession s) {
        Minecraft mc = Minecraft.getInstance();
        Level level = mc == null ? null : mc.level;
        if (level == null || points.isEmpty()) return;
        Transform world = currentWorldTransform(s);
        int minY = level.getMinY(), maxY = level.getMaxY();
        int moved = 0;
        for (int i = 0; i < points.size(); i++) {
            Vec3d wp = mode == Mode.CREATE_ASSET ? points.get(i) : localToWorld(world, points.get(i));
            int bx = (int) Math.floor(wp.x()), bz = (int) Math.floor(wp.z());
            int startY = Math.clamp((int) Math.floor(wp.y()) + 24, minY, maxY - 1);
            BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos(bx, startY, bz);
            for (int y = startY; y >= minY; y--) {
                mpos.setY(y);
                if (!level.getBlockState(mpos).isAir()) {
                    int ny = surfaceOffset ? y + 1 : y;
                    Vec3d targetW = new Vec3d(bx, ny, bz);
                    points.set(i, mode == Mode.CREATE_ASSET ? targetW : worldToLocal(world, targetW));
                    moved++;
                    break;
                }
            }
        }
        if (moved > 0 && mode != Mode.CREATE_ASSET) commit(s, false);
        s.toast(ToastQueue.Level.INFO, "Conformed " + moved + " / " + points.size() + " points to terrain");
    }

    // ------------------------------------------------------------------ rendering & HUD

    public void renderGizmos(EditorSession s, Minecraft mc) {
        if (!active() || mc.level == null) return;
        Transform world = currentWorldTransform(s);
        updateHover(mc, world);
        if (dragging && mode == Mode.EDIT && selectedIdx >= 0 && selectedIdx < points.size() && hoverWorldPos != null) {
            Vec3d anchor = worldPt(world, points.get(selectedIdx));
            Vec3d nextW = axisLock >= 0 ? applyAxisLock(anchor, hoverWorldPos, axisLock) : hoverWorldPos;
            Vec3d nextL = worldToLocal(world, nextW);
            if (!nextL.equals(points.get(selectedIdx))) {
                points.set(selectedIdx, nextL);
                commit(s, false);
            }
        }

        List<Vec3d> worldPts = new ArrayList<>(points.size());
        for (Vec3d p : points) worldPts.add(worldPt(world, p));

        // Tessellated curve preview
        if (worldPts.size() >= 2) {
            List<Vec3d> path = smooth && worldPts.size() >= 3
                    ? Curve.smooth(worldPts, closed).points()
                    : worldPts;
            int segs = smooth && worldPts.size() >= 3
                    ? (closed ? path.size() : path.size() - 1)
                    : (closed && worldPts.size() > 2 ? worldPts.size() : worldPts.size() - 1);
            int col = argb(COLOR_LINE, 0.95f);
            for (int i = 0; i < segs; i++) {
                Vec3d a = path.get(i), b = path.get((i + 1) % path.size());
                Gizmos.line(center(a), center(b), col, 2.5f).setAlwaysOnTop();
            }
        }

        // Control points
        for (int i = 0; i < worldPts.size(); i++) {
            Vec3d p = worldPts.get(i);
            int rgb = i == selectedIdx ? COLOR_SELECTED
                    : i == hoverIdx ? COLOR_HOVER
                    : i == 0 ? COLOR_START
                    : i == worldPts.size() - 1 ? COLOR_END
                    : COLOR_POINT;
            double r = i == selectedIdx || i == hoverIdx ? 0.36 : 0.25;
            Vec3 c = center(p);
            AABB box = new AABB(c.x - r, c.y - r, c.z - r, c.x + r, c.y + r, c.z + r);
            Gizmos.cuboid(box, GizmoStyle.strokeAndFill(argb(rgb, 1f), 2f, argb(rgb, 0.35f))).setAlwaysOnTop();
        }

        // Midpoint insert ticks in EDIT mode
        if (mode == Mode.EDIT && worldPts.size() >= 2) {
            int segs = closed && worldPts.size() > 2 ? worldPts.size() : worldPts.size() - 1;
            for (int i = 0; i < segs; i++) {
                Vec3 mid = center(worldPts.get(i).add(worldPts.get((i + 1) % worldPts.size())).scale(0.5));
                boolean hot = i == hoverMidIdx;
                double r = hot ? 0.22 : 0.14;
                int rgb = hot ? COLOR_HOVER : COLOR_LINE;
                Gizmos.cuboid(new AABB(mid.x - r, mid.y - r, mid.z - r, mid.x + r, mid.y + r, mid.z + r),
                        GizmoStyle.stroke(argb(rgb, hot ? 1f : 0.55f), hot ? 2f : 1f)).setAlwaysOnTop();
            }
        }

        // Live cursor rubber-band
        if (hoverWorldPos != null && !dragging && (mode == Mode.DRAW || mode == Mode.CREATE_ASSET)) {
            Vec3d preview = axisLock >= 0 && !worldPts.isEmpty()
                    ? applyAxisLock(worldPts.getLast(), hoverWorldPos, axisLock) : hoverWorldPos;
            AABB block = new AABB(preview.x(), preview.y(), preview.z(), preview.x() + 1, preview.y() + 1, preview.z() + 1);
            Gizmos.cuboid(block, GizmoStyle.stroke(argb(COLOR_GHOST, 0.9f), 2f)).setAlwaysOnTop();
            if (!worldPts.isEmpty()) {
                Gizmos.line(center(worldPts.getLast()), center(preview), argb(COLOR_GHOST, 0.75f), 1.5f).setAlwaysOnTop();
            }
        }
    }

    public void drawHud(EditorSession s) {
        if (!active()) return;
        drawPointLabels(s);
        drawTopToolbar(s);
        if (openAssetPicker) drawAssetPickerModal(s);
    }

    private void drawPointLabels(EditorSession s) {
        Minecraft mc = Minecraft.getInstance();
        EditorCamera cam = EditorCamera.get();
        if (mc == null || cam.isNavigating()) return;
        Transform world = currentWorldTransform(s);
        double w = Math.max(1, mc.getWindow().getScreenWidth()), h = Math.max(1, mc.getWindow().getScreenHeight());
        ViewMath.Basis basis = ViewMath.Basis.of(cam.yaw(), cam.pitch());
        Vec3 cp = cam.position();
        double[] c = {cp.x, cp.y, cp.z};
        double fov = mc.options.fov().get();
        float sc = LiskovUiHost.scale();
        ImDrawList dl = ImGui.getBackgroundDrawList();
        MubTheme.push(MubTheme.monoS());
        for (int i = 0; i < points.size(); i++) {
            Vec3d wp = worldPt(world, points.get(i));
            double[] proj = ViewMath.project(basis, c, fov, w, h, wp.x() + 0.5, wp.y() + 1.0, wp.z() + 0.5);
            if (proj == null) continue;
            String label = String.valueOf(i);
            float tw = ImGui.calcTextSizeX(label) + 8 * sc;
            float th = ImGui.getFontSize() + 4 * sc;
            float px = (float) proj[0] - tw * 0.5f, py = (float) proj[1] - th;
            int rgb = i == selectedIdx ? COLOR_SELECTED : i == 0 ? COLOR_START : i == points.size() - 1 ? COLOR_END : COLOR_POINT;
            dl.addRectFilled(px, py, px + tw, py + th, MubTheme.u32(0x14161a, 0.85f), 2 * sc);
            dl.addText(px + 4 * sc, py + 2 * sc, MubTheme.u32(rgb), label);
        }
        ImGui.popFont();
    }

    private void drawTopToolbar(EditorSession s) {
        float sc = Ui.s();
        var vp = ImGui.getMainViewport();
        ImGui.setNextWindowPos(vp.getPosX() + vp.getSizeX() * 0.5f, vp.getPosY() + 62 * sc, imgui.flag.ImGuiCond.Always, 0.5f, 0f);
        int flags = ImGuiWindowFlags.NoTitleBar | ImGuiWindowFlags.NoResize | ImGuiWindowFlags.NoMove
                | ImGuiWindowFlags.AlwaysAutoResize | ImGuiWindowFlags.NoSavedSettings;
        ImGui.pushStyleColor(ImGuiCol.WindowBg, Ui.c(MubTheme.PANEL, 0.94f));
        ImGui.pushStyleColor(ImGuiCol.Border, Ui.c(MubTheme.ACCENT));
        if (ImGui.begin("##world_curve_hud", flags)) {
            String title = mode == Mode.CREATE_ASSET ? "CURVE ASSET"
                    : mode == Mode.DRAW ? "DRAW CURVE" : "EDIT CURVE";
            ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(MubTheme.ACCENT));
            ImGui.text(title);
            ImGui.popStyleColor();
            ImGui.sameLine();
            ImGui.textDisabled(String.format(Locale.ROOT, "%d pts · %.1f blocks", points.size(), curveLength(points, closed)));
            ImGui.sameLine();
            if (ImGui.smallButton("Snap: " + snap.label + " (P)")) snap = snap.next();
            ImGui.sameLine();
            if (ImGui.smallButton(surfaceOffset ? "On top" : "Inside")) surfaceOffset = !surfaceOffset;
            Ui.tooltip("Place point in the air block on top of the clicked face, or inside the clicked block.");
            ImGui.sameLine();
            String axisText = axisLock < 0 ? "Axis: Free" : "Axis: " + "XYZ".charAt(axisLock);
            if (ImGui.smallButton(axisText)) axisLock = axisLock >= 2 ? -1 : axisLock + 1;
            ImGui.sameLine();
            if (ImGui.smallButton(smooth ? "Smooth ✓" : "Smooth")) {
                smooth = !smooth;
                if (mode != Mode.CREATE_ASSET) commit(s, false);
            }
            ImGui.sameLine();
            if (ImGui.smallButton(closed ? "Closed ✓" : "Closed")) {
                closed = !closed;
                if (mode != Mode.CREATE_ASSET) commit(s, false);
            }
            ImGui.sameLine();
            if (ImGui.smallButton("Drop to Terrain (F)")) conformToTerrain(s);
            if (mode == Mode.DRAW || mode == Mode.EDIT) {
                ImGui.sameLine();
                if (ImGui.smallButton(mode == Mode.DRAW ? "Edit Pts" : "Draw More")) {
                    mode = mode == Mode.DRAW ? Mode.EDIT : Mode.DRAW;
                }
            }
            ImGui.sameLine();
            if (ImGui.smallButton("Done (Enter)")) finish(s);
            ImGui.sameLine();
            if (ImGui.smallButton("Cancel (Esc)")) cancel(s);
        }
        ImGui.end();
        ImGui.popStyleColor(2);
    }

    private void drawAssetPickerModal(EditorSession s) {
        ImGui.openPopup("Attach Curve to Asset");
        if (!ImGui.beginPopupModal("Attach Curve to Asset", ImGuiWindowFlags.AlwaysAutoResize)) return;
        ImGui.text("Choose a curve-capable HDA to place along your " + points.size() + "-point path:");
        ImGui.separator();
        if (assetChoices.isEmpty()) {
            ImGui.textWrapped("No saved library assets expose a Curve Input yet.\n"
                    + "In the Assembly Workbench, add a Curve Input node and save the asset to the library.");
        } else {
            for (AssetChoice choice : assetChoices) {
                if (ImGui.button(choice.name() + "  (" + choice.curvePortName() + ")")) {
                    spawnCurveAsset(s, choice);
                    ImGui.closeCurrentPopup();
                    exit();
                    ImGui.endPopup();
                    return;
                }
            }
        }
        ImGui.separator();
        if (ImGui.button("Copy curve JSON")) {
            ImGui.setClipboardText(Curve.toOverrideJson(points, closed, smooth).toString());
            s.toast(ToastQueue.Level.INFO, "Copied curve JSON to clipboard");
        }
        ImGui.sameLine();
        if (ImGui.button("Keep drawing")) {
            openAssetPicker = false;
            ImGui.closeCurrentPopup();
        }
        ImGui.sameLine();
        if (ImGui.button("Cancel")) {
            ImGui.closeCurrentPopup();
            exit();
        }
        ImGui.endPopup();
    }

    private void spawnCurveAsset(EditorSession s, AssetChoice choice) {
        Vec3d originD = points.getFirst();
        Vec3i origin = originD.toVec3i();
        List<Vec3d> localPts = new ArrayList<>(points.size());
        for (Vec3d p : points) localPts.add(new Vec3d(p.x() - origin.x(), p.y() - origin.y(), p.z() - origin.z()));
        if (!s.placeAsset(choice.path(), origin)) return;
        if (s.scene().byId(s.selection.active()) instanceof AssemblyNode placed && placed.isLinked()) {
            s.setAssetControl(placed, choice.curvePortId(), Curve.toOverrideJson(localPts, closed, smooth));
            s.toast(ToastQueue.Level.INFO, "Placed \"" + choice.name() + "\" along curve");
        }
    }

    private void loadCurveAssetChoices(EditorSession s) {
        List<AssetChoice> out = new ArrayList<>();
        for (boolean server : new boolean[]{false, true}) {
            try {
                for (Path p : ProceduralAssets.list(s, server)) {
                    var lasm = AssemblyIo.read(p);
                    if (lasm.graph == null) continue;
                    for (var gn : lasm.graph.nodes) {
                        if (gn.op == AssemblyGraph.Op.CURVE_INPUT && ProceduralAssets.exposed(lasm, gn.id)) {
                            out.add(new AssetChoice(p, lasm.name, gn.id, gn.name == null || gn.name.isBlank() ? gn.id : gn.name));
                            break;
                        }
                    }
                }
            } catch (Exception ignored) { }
        }
        assetChoices = out;
    }

    // ------------------------------------------------------------------ internals

    private void commit(EditorSession s, boolean silent) {
        if (ownerId == null || controlKey == null) return;
        if (s.scene().byId(ownerId) instanceof AssemblyNode assembly && assembly.isLinked()) {
            s.setAssetControl(assembly, controlKey, Curve.toOverrideJson(points, closed, smooth));
        } else if (!silent) {
            exit();
        }
    }

    private Transform currentWorldTransform(EditorSession s) {
        if (mode == Mode.CREATE_ASSET || ownerId == null) return Transform.IDENTITY;
        if (s.scene().byId(ownerId) instanceof AssemblyNode assembly) {
            return s.scene().worldTransform(assembly);
        }
        return Transform.IDENTITY;
    }

    private Vec3d worldPt(Transform world, Vec3d pt) {
        return mode == Mode.CREATE_ASSET ? pt : localToWorld(world, pt);
    }

    private static Vec3 center(Vec3d p) {
        return new Vec3(p.x() + 0.5, p.y() + 0.5, p.z() + 0.5);
    }

    private void updateHover(Minecraft mc, Transform world) {
        if (mc == null || mc.level == null) {
            hoverWorldPos = null;
            hoverIdx = -1;
            hoverMidIdx = -1;
            return;
        }
        double cx = LiskovUiHost.cursorX(), cy = LiskovUiHost.cursorY();
        EditorCamera cam = EditorCamera.get();
        double w = Math.max(1, mc.getWindow().getScreenWidth()), h = Math.max(1, mc.getWindow().getScreenHeight());
        ViewMath.Basis basis = ViewMath.Basis.of(cam.yaw(), cam.pitch());
        Vec3 cp = cam.position();
        double[] c = {cp.x, cp.y, cp.z};
        double fov = mc.options.fov().get();

        // Screen-space point & midpoint hit test for EDIT mode
        hoverIdx = -1;
        hoverMidIdx = -1;
        if (mode == Mode.EDIT && !dragging) {
            float best = PICK_RADIUS_PX;
            for (int i = 0; i < points.size(); i++) {
                Vec3d wp = worldPt(world, points.get(i));
                double[] p = ViewMath.project(basis, c, fov, w, h, wp.x() + 0.5, wp.y() + 0.5, wp.z() + 0.5);
                if (p == null) continue;
                float d = (float) Math.hypot(p[0] - cx, p[1] - cy);
                if (d < best) { best = d; hoverIdx = i; }
            }
            if (hoverIdx < 0 && points.size() >= 2) {
                int segs = closed && points.size() > 2 ? points.size() : points.size() - 1;
                best = PICK_RADIUS_PX;
                for (int i = 0; i < segs; i++) {
                    Vec3d a = worldPt(world, points.get(i));
                    Vec3d b = worldPt(world, points.get((i + 1) % points.size()));
                    Vec3d mid = a.add(b).scale(0.5);
                    double[] p = ViewMath.project(basis, c, fov, w, h, mid.x() + 0.5, mid.y() + 0.5, mid.z() + 0.5);
                    if (p == null) continue;
                    float d = (float) Math.hypot(p[0] - cx, p[1] - cy);
                    if (d < best) { best = d; hoverMidIdx = i; }
                }
            }
        }

        // World snap position under cursor
        double[] ray = Picking.rayAt(mc, cx, cy);
        if (snap == Snap.LEVEL_XZ) {
            hoverWorldPos = intersectPlaneY(new double[]{ray[0], ray[1], ray[2]}, new double[]{ray[3], ray[4], ray[5]}, planeY);
            return;
        }
        var hit = EditorSession.get().raycastBlockAt(cx, cy, snap == Snap.SURFACE);
        if (hit != null) {
            Vec3i pos = surfaceOffset ? hit.pos().add(hit.normal()) : hit.pos();
            hoverWorldPos = Vec3d.of(pos);
        } else {
            hoverWorldPos = intersectPlaneY(new double[]{ray[0], ray[1], ray[2]}, new double[]{ray[3], ray[4], ray[5]}, planeY);
        }
    }

    private static int argb(int rgb, float alpha) {
        return (Math.round(alpha * 255f) << 24) | (rgb & 0xFFFFFF);
    }
}
