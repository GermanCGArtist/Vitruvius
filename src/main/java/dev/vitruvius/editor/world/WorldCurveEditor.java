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
    private static final int COLOR_AXIS_X = 0xFF5555;
    private static final int COLOR_AXIS_Y = 0x55FF55;
    private static final int COLOR_AXIS_Z = 0x5599FF;
    private static final int COLOR_PLANE_XZ = 0xFFE066;
    private static final float PICK_RADIUS_PX = 16f;
    private static final float DRAG_THRESHOLD_PX = 5f;

    private enum Modal { NONE, EXTRUDE, MOVE }

    private Mode mode = Mode.OFF;
    private Snap snap = Snap.WORLD_ONLY;
    private int axisLock = -1; // -1 free, 0 X, 1 Y, 2 Z
    private boolean modalPlaneLock; // true => Shift+X/Y/Z plane perpendicular to axisLock
    private double planeY = 64.0;
    private int surfaceOffset = 1; // 0 inside hit block, 1 on top (+normal), >=2 elevates extra blocks along +Y
    private boolean surfaceOffsetCustom;

    private Modal modal = Modal.NONE;
    private int modalIdx = -1;
    private int modalOriginalSelected = -1;
    private Vec3d modalAnchorWorld = Vec3d.ZERO;
    private Vec3d modalOriginalLocal = Vec3d.ZERO;
    private Vec3d modalLastDirWorld = new Vec3d(1, 0, 0);
    private final StringBuilder typed = new StringBuilder();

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
    private int pendingDragIdx = -1;
    private double pressCursorX, pressCursorY;
    private Vec3d dragAnchorWorld = Vec3d.ZERO;
    private Vec3d dragStartHoverWorld;
    private int hoverGizmoAxis = -1; // -1 none, 0 X, 1 Y, 2 Z, 3 XZ plane
    private int gizmoDragAxis = -1;  // -1 none, 0 X, 1 Y, 2 Z, 3 XZ plane
    private Vec3d hoverWorldPos;
    private boolean orthogonal;
    private int snapStep=1;
    private Curve.OverrideData initialRoute;
    private boolean highway;
    private static final int[] BANDS={0xffffff,0x5BD66F,0xC48F52,0x4DE8F0,0xFF9F43,0x9F7AEA,0xE05288};

    private Vec3d constrain(int index,Vec3d p){
        if(!orthogonal || points.size()<2) return p;
        int other=index>0?index-1:1;
        return Curve.snapOrthogonal(points.get(other),p,snapStep);
    }

    private boolean openAssetPicker;
    private List<AssetChoice> assetChoices = List.of();
    private record AssetChoice(Path path, String name, String curvePortId, String curvePortName) {}

    public boolean active() { return mode != Mode.OFF; }
    public Mode mode() { return mode; }
    public UUID ownerId() { return ownerId; }
    public String controlKey() { return controlKey; }
    public boolean owningMouse() { return active() && !openAssetPicker; }
    public boolean typedActive() { return active() && modal != Modal.NONE; }
    public boolean isEditing(UUID assemblyId, String key) {
        return active() && assemblyId != null && assemblyId.equals(ownerId) && key != null && key.equals(controlKey);
    }

    public void startDraw(EditorSession s, AssemblyNode assembly, String key, Curve.OverrideData initial) {
        begin(s, assembly, key, initial, Mode.DRAW);
        s.toast(ToastQueue.Level.INFO, "Click blocks · E extrude · G move · W insert · X/Y/Z + digits · Enter done");
    }

    public void startEdit(EditorSession s, AssemblyNode assembly, String key, Curve.OverrideData initial) {
        begin(s, assembly, key, initial, Mode.EDIT);
        s.toast(ToastQueue.Level.INFO, "Drag or G move · E extrude · W insert · [ ] select · X delete · Enter done");
    }

    public void startCreateAsset(EditorSession s) {
        mode = Mode.CREATE_ASSET;
        highway=orthogonal=false;
        initialRoute=null;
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
        pendingDragIdx = -1;
        hoverGizmoAxis = -1;
        gizmoDragAxis = -1;
        dragStartHoverWorld = null;
        axisLock = -1;
        modal = Modal.NONE;
        modalIdx = -1;
        modalPlaneLock = false;
        typed.setLength(0);
        if (!surfaceOffsetCustom) surfaceOffset = 1;
        openAssetPicker = false;
        planeY = Math.floor(EditorCamera.get().target().y);
        s.toast(ToastQueue.Level.INFO, "Click blocks or E extrude (X/Y/Z + digits) · Enter to choose an HDA asset");
    }

    private void begin(EditorSession s, AssemblyNode assembly, String key, Curve.OverrideData initial, Mode target) {
        mode = target;
        initialRoute=initial;
        highway="Highway_Route".equals(key) || initial!=null && initial.alignment()!=null;
        orthogonal=highway;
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
        pendingDragIdx = -1;
        hoverGizmoAxis = -1;
        gizmoDragAxis = -1;
        dragStartHoverWorld = null;
        axisLock = -1;
        modal = Modal.NONE;
        modalIdx = -1;
        modalPlaneLock = false;
        typed.setLength(0);
        if (!surfaceOffsetCustom) surfaceOffset = defaultElevationFor(s, assembly);
        openAssetPicker = false;
        Transform w = s.scene().worldTransform(assembly);
        planeY = points.isEmpty() ? w.pos().y() : localToWorld(w, points.getLast()).y();
    }

    private int defaultElevationFor(EditorSession s, AssemblyNode assembly) {
        if (highway) return 1;
        var linked = s.linkedParts(assembly, null);
        if (linked != null) {
            for (var part : linked.parts()) {
                if (part instanceof dev.vitruvius.editor.core.ObjectNode ob && "ice".equals(ob.componentPath())) {
                    return 2; // clear y-1 blue_ice floor above terrain surface
                }
            }
        }
        return 1;
    }

    public int surfaceOffset() { return surfaceOffset; }
    public void setSurfaceOffset(int blocks) {
        surfaceOffset = Math.clamp(blocks, 0, 16);
        surfaceOffsetCustom = true;
    }

    /** Shifts every control point vertically by {@code dy} blocks. */
    public void shiftAllY(EditorSession s, int dy) {
        if (points.isEmpty() || dy == 0) return;
        for (int i = 0; i < points.size(); i++) {
            Vec3d p = points.get(i);
            points.set(i, new Vec3d(p.x(), p.y() + dy, p.z()));
        }
        planeY += dy;
        if (mode != Mode.CREATE_ASSET) {
            commit(s, false);
            s.undoStack().breakMerge();
        }
    }

    public void finish(EditorSession s) {
        if (modal != Modal.NONE) confirmModal(s);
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
        if(highway && !new Curve(points,closed).isOrthogonal()){
            s.toast(ToastQueue.Level.WARN,"Align every span to X or Z first");
            return;
        }
        if(highway && Minecraft.getInstance().level!=null && points.size()>1){
            var terrain=WorldTerrainSampler.sample(Minecraft.getInstance().level,currentWorldTransform(s),new Curve(points,closed),48,null);
            initialRoute=new Curve.OverrideData(points,closed,false,terrain,initialRoute==null?null:initialRoute.alignment());
        }
        commit(s, false);
        exit();
    }

    public void cancel(EditorSession s) {
        if (modal != Modal.NONE) {
            cancelModal(s);
            return;
        }
        if (ownerId != null && s.scene().byId(ownerId) instanceof AssemblyNode assembly && assembly.isLinked()) {
            points.clear();
            points.addAll(originalPoints);
            closed = originalClosed;
            smooth = originalSmooth;
            dev.vitruvius.editor.mc.LasmCache.shared().endInteractive(ownerId);
            commit(s, true);
        }
        exit();
    }

    public void exit() {
        if (ownerId != null) dev.vitruvius.editor.mc.LasmCache.shared().endInteractive(ownerId);
        mode = Mode.OFF;
        ownerId = null;
        controlKey = null;
        points.clear();
        dragging = false;
        pendingDragIdx = -1;
        hoverGizmoAxis = -1;
        gizmoDragAxis = -1;
        dragStartHoverWorld = null;
        openAssetPicker = false;
        hoverIdx = -1;
        hoverMidIdx = -1;
        hoverWorldPos = null;
        axisLock = -1;
        modal = Modal.NONE;
        modalIdx = -1;
        modalPlaneLock = false;
        typed.setLength(0);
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

    /** Closest whole-block point on the world axis line through {@code anchor} to the given ray. */
    public static Vec3d closestAxisPoint(double[] rayOrigin, double[] rayDir, Vec3d anchor, int axis) {
        double ux = axis == 0 ? 1.0 : 0.0;
        double uy = axis == 1 ? 1.0 : 0.0;
        double uz = axis == 2 ? 1.0 : 0.0;
        double wx = rayOrigin[0] - (anchor.x() + 0.5);
        double wy = rayOrigin[1] - (anchor.y() + 0.5);
        double wz = rayOrigin[2] - (anchor.z() + 0.5);
        double b = rayDir[0] * ux + rayDir[1] * uy + rayDir[2] * uz;
        double denom = 1.0 - b * b;
        if (denom < 1e-6) return anchor;
        double d = rayDir[0] * wx + rayDir[1] * wy + rayDir[2] * wz;
        double e = ux * wx + uy * wy + uz * wz;
        double s = Math.clamp((e - b * d) / denom, -512.0, 512.0);
        double rs = Math.rint(s);
        return new Vec3d(anchor.x() + rs * ux, anchor.y() + rs * uy, anchor.z() + rs * uz);
    }

    /** Intersects the given ray with the plane through {@code anchor} perpendicular to {@code normalAxis}. */
    public static Vec3d intersectAxisPlane(double[] rayOrigin, double[] rayDir, Vec3d anchor, int normalAxis) {
        double denom = rayDir[normalAxis];
        if (Math.abs(denom) < 1e-6) return null;
        double ax = anchor.x() + 0.5, ay = anchor.y() + 0.5, az = anchor.z() + 0.5;
        double planeCoord = normalAxis == 0 ? ax : normalAxis == 1 ? ay : az;
        double t = (planeCoord - rayOrigin[normalAxis]) / denom;
        if (t <= 0 || t > 512) return null;
        double hx = rayOrigin[0] + rayDir[0] * t - 0.5;
        double hy = rayOrigin[1] + rayDir[1] * t - 0.5;
        double hz = rayOrigin[2] + rayDir[2] * t - 0.5;
        return new Vec3d(
                normalAxis == 0 ? anchor.x() : Math.rint(hx),
                normalAxis == 1 ? anchor.y() : Math.rint(hy),
                normalAxis == 2 ? anchor.z() : Math.rint(hz)
        );
    }

    /** Parses a modal numeric input string, returning {@code null} for incomplete values such as {@code "-"} or {@code "."}. */
    public static Double parseTypedOffset(String text) {
        if (text == null || text.isEmpty() || text.equals("-") || text.equals(".") || text.equals("-.")) return null;
        try {
            double v = Double.parseDouble(text);
            return Double.isFinite(v) ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Applies a scalar signed distance from {@code anchor} along {@code axis} (or {@code fallbackDir} when unlocked). */
    public static Vec3d applyTypedDistance(Vec3d anchor, int axis, Vec3d fallbackDir, double dist) {
        double dx, dy, dz;
        if (axis >= 0 && axis <= 2) {
            dx = axis == 0 ? dist : 0;
            dy = axis == 1 ? dist : 0;
            dz = axis == 2 ? dist : 0;
        } else {
            double len = Math.sqrt(fallbackDir.x() * fallbackDir.x() + fallbackDir.y() * fallbackDir.y() + fallbackDir.z() * fallbackDir.z());
            if (len < 1e-6) { dx = dist; dy = 0; dz = 0; }
            else { dx = fallbackDir.x() / len * dist; dy = fallbackDir.y() / len * dist; dz = fallbackDir.z() / len * dist; }
        }
        return new Vec3d(Math.rint(anchor.x() + dx), Math.rint(anchor.y() + dy), Math.rint(anchor.z() + dz));
    }

    /** Computes the placed block position from a block hit and {@code offset} (0 inside, 1 on face, >1 extra blocks up +Y). */
    public static Vec3d applySurfaceOffset(Vec3i hitPos, Vec3i hitNormal, int offset) {
        if (offset <= 0) return Vec3d.of(hitPos);
        Vec3i base = hitPos.add(hitNormal);
        if (offset == 1) return Vec3d.of(base);
        return new Vec3d(base.x(), base.y() + (offset - 1), base.z());
    }

    /** True once pointer movement crosses the click-vs-drag threshold in screen pixels. */
    public static boolean dragThresholdExceeded(double startX, double startY, double curX, double curY, double thresholdPx) {
        return Math.hypot(curX - startX, curY - startY) >= thresholdPx;
    }

    /** Moves {@code anchor} by the cursor delta from {@code startHit} to {@code curHit} (rounded to whole blocks). */
    public static Vec3d applyDeltaDrag(Vec3d anchor, Vec3d startHit, Vec3d curHit) {
        if (startHit == null || curHit == null) return anchor;
        return new Vec3d(
                Math.rint(anchor.x() + (curHit.x() - startHit.x())),
                Math.rint(anchor.y() + (curHit.y() - startHit.y())),
                Math.rint(anchor.z() + (curHit.z() - startHit.z()))
        );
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
            if (gizmoDragAxis >= 0 && selectedIdx >= 0 && selectedIdx < points.size()) {
                planeY = worldPt(currentWorldTransform(s), points.get(selectedIdx)).y();
            }
            boolean hadDrag = dragging || gizmoDragAxis >= 0;
            dragging = false;
            pendingDragIdx = -1;
            gizmoDragAxis = -1;
            dragStartHoverWorld = null;
            if (hadDrag) {
                if (ownerId != null) dev.vitruvius.editor.mc.LasmCache.shared().endInteractive(ownerId);
                s.undoStack().breakMerge();
            }
            return true;
        }
        if (action != GLFW.GLFW_PRESS) return false;
        if (modal != Modal.NONE) {
            if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) { cancelModal(s); return true; }
            if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) { confirmModal(s); return true; }
            return true;
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            if (dragging || pendingDragIdx >= 0 || gizmoDragAxis >= 0) {
                dragging = false;
                pendingDragIdx = -1;
                gizmoDragAxis = -1;
                dragStartHoverWorld = null;
                return true;
            }
            finish(s);
            return true;
        }
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return false;

        Transform world = currentWorldTransform(s);
        updateHover(mc, world);
        // Selected-point 3-axis gizmo takes priority in both DRAW and EDIT modes
        if (hoverGizmoAxis >= 0 && selectedIdx >= 0 && selectedIdx < points.size()) {
            gizmoDragAxis = hoverGizmoAxis;
            dragAnchorWorld = worldPt(world, points.get(selectedIdx));
            dragStartHoverWorld = hoverWorldPos;
            planeY = dragAnchorWorld.y();
            if (ownerId != null && mode != Mode.CREATE_ASSET) dev.vitruvius.editor.mc.LasmCache.shared().beginInteractive(ownerId);
            return true;
        }
        if (mode == Mode.DRAW || mode == Mode.CREATE_ASSET) {
            if (hoverWorldPos != null) {
                Vec3d next = axisLock >= 0 && !points.isEmpty()
                        ? applyAxisLock(worldPt(world, points.getLast()), hoverWorldPos, axisLock)
                        : hoverWorldPos;
                Vec3d stored = mode == Mode.CREATE_ASSET ? next : worldToLocal(world, next);
                points.add(orthogonal && !points.isEmpty()?Curve.snapOrthogonal(points.getLast(),stored,snapStep):stored);
                selectedIdx = points.size() - 1;
                planeY = next.y();
                if (mode != Mode.CREATE_ASSET) commit(s, false);
            }
            return true;
        }
        // EDIT mode: clicking selects only; dragging requires passing the pixel threshold
        if (hoverIdx >= 0) {
            selectedIdx = hoverIdx;
            pendingDragIdx = hoverIdx;
            pressCursorX = LiskovUiHost.cursorX();
            pressCursorY = LiskovUiHost.cursorY();
            dragAnchorWorld = worldPt(world, points.get(selectedIdx));
            dragStartHoverWorld = hoverWorldPos;
            planeY = dragAnchorWorld.y();
            return true;
        }
        if (hoverMidIdx >= 0) {
            int seg = hoverMidIdx;
            int next = (seg + 1) % points.size();
            Vec3d mid = points.get(seg).add(points.get(next)).scale(0.5);
            Vec3d rounded = new Vec3d(Math.round(mid.x()), Math.round(mid.y()), Math.round(mid.z()));
            points.add(seg + 1, rounded);
            selectedIdx = seg + 1;
            planeY = worldPt(world, rounded).y();
            pendingDragIdx = selectedIdx;
            pressCursorX = LiskovUiHost.cursorX();
            pressCursorY = LiskovUiHost.cursorY();
            dragAnchorWorld = worldPt(world, rounded);
            dragStartHoverWorld = hoverWorldPos;
            commit(s, false);
            s.undoStack().breakMerge();
            return true;
        }
        return true;
    }

    public boolean onKey(EditorSession s, int key) {
        return onKey(s, key, 0);
    }

    public boolean onKey(EditorSession s, int key, int mods) {
        if (!active() || openAssetPicker) return false;
        boolean shift = (mods & GLFW.GLFW_MOD_SHIFT) != 0;
        if (modal != Modal.NONE) {
            return onModalKey(s, key, shift);
        }
        switch (key) {
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> { finish(s); return true; }
            case GLFW.GLFW_KEY_ESCAPE -> { cancel(s); return true; }
            case GLFW.GLFW_KEY_E -> { startExtrude(s); return true; }
            case GLFW.GLFW_KEY_G -> { startMove(s); return true; }
            case GLFW.GLFW_KEY_W -> { insertAfterSelected(s); return true; }
            case GLFW.GLFW_KEY_D -> {
                if (mode == Mode.DRAW || mode == Mode.EDIT) {
                    mode = mode == Mode.DRAW ? Mode.EDIT : Mode.DRAW;
                    dragging = false;
                    pendingDragIdx = -1;
                    gizmoDragAxis = -1;
                    dragStartHoverWorld = null;
                }
                return true;
            }
            case GLFW.GLFW_KEY_LEFT_BRACKET, GLFW.GLFW_KEY_LEFT -> {
                if (!points.isEmpty()) {
                    selectedIdx = selectedIdx <= 0 ? points.size() - 1 : selectedIdx - 1;
                    planeY = worldPt(currentWorldTransform(s), points.get(selectedIdx)).y();
                }
                return true;
            }
            case GLFW.GLFW_KEY_RIGHT_BRACKET, GLFW.GLFW_KEY_RIGHT -> {
                if (!points.isEmpty()) {
                    selectedIdx = selectedIdx < 0 || selectedIdx >= points.size() - 1 ? 0 : selectedIdx + 1;
                    planeY = worldPt(currentWorldTransform(s), points.get(selectedIdx)).y();
                }
                return true;
            }
            case GLFW.GLFW_KEY_P -> { snap = snap.next(); return true; }
            case GLFW.GLFW_KEY_X -> {
                if (mode == Mode.EDIT && selectedIdx >= 0 && points.size() > 1 && !dragging) {
                    points.remove(selectedIdx);
                    selectedIdx = Math.min(selectedIdx, points.size() - 1);
                    commit(s, false);
                } else {
                    axisLock = axisLock == 0 ? -1 : 0;
                    modalPlaneLock = false;
                }
                return true;
            }
            case GLFW.GLFW_KEY_Y -> { axisLock = axisLock == 1 ? -1 : 1; modalPlaneLock = false; return true; }
            case GLFW.GLFW_KEY_Z -> { axisLock = axisLock == 2 ? -1 : 2; modalPlaneLock = false; return true; }
            case GLFW.GLFW_KEY_DELETE -> {
                if (selectedIdx >= 0 && points.size() > 1) {
                    points.remove(selectedIdx);
                    selectedIdx = Math.min(selectedIdx, points.size() - 1);
                    if (mode != Mode.CREATE_ASSET) commit(s, false);
                }
                return true;
            }
            case GLFW.GLFW_KEY_BACKSPACE -> {
                if (mode == Mode.EDIT && selectedIdx >= 0 && points.size() > 1) {
                    points.remove(selectedIdx);
                    selectedIdx = Math.min(selectedIdx, points.size() - 1);
                    planeY = worldPt(currentWorldTransform(s), points.get(selectedIdx)).y();
                    commit(s, false);
                } else if (mode != Mode.EDIT && !points.isEmpty()) {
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
                if (selectedIdx >= 0 && !points.isEmpty()) {
                    selectedIdx = points.size() - 1 - selectedIdx;
                    planeY = worldPt(currentWorldTransform(s), points.get(selectedIdx)).y();
                }
                if (mode != Mode.CREATE_ASSET) commit(s, false);
                return true;
            }
            case GLFW.GLFW_KEY_F -> { conformToTerrain(s); return true; }
            default -> { return false; }
        }
    }

    private boolean onModalKey(EditorSession s, int key, boolean shift) {
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) { confirmModal(s); return true; }
        if (key == GLFW.GLFW_KEY_ESCAPE) { cancelModal(s); return true; }
        if (key == GLFW.GLFW_KEY_X || key == GLFW.GLFW_KEY_Y || key == GLFW.GLFW_KEY_Z) {
            int ax = key == GLFW.GLFW_KEY_X ? 0 : key == GLFW.GLFW_KEY_Y ? 1 : 2;
            if (axisLock == ax && modalPlaneLock == shift) {
                axisLock = -1;
                modalPlaneLock = false;
            } else {
                axisLock = ax;
                modalPlaneLock = shift;
            }
            applyTypedToModal(s);
            return true;
        }
        int digit = -1;
        if (key >= GLFW.GLFW_KEY_0 && key <= GLFW.GLFW_KEY_9) digit = key - GLFW.GLFW_KEY_0;
        else if (key >= GLFW.GLFW_KEY_KP_0 && key <= GLFW.GLFW_KEY_KP_9) digit = key - GLFW.GLFW_KEY_KP_0;
        if (digit >= 0) {
            typed.append(digit);
            applyTypedToModal(s);
            return true;
        }
        if (key == GLFW.GLFW_KEY_PERIOD || key == GLFW.GLFW_KEY_KP_DECIMAL) {
            if (typed.indexOf(".") < 0) typed.append('.');
            return true;
        }
        if (key == GLFW.GLFW_KEY_MINUS || key == GLFW.GLFW_KEY_KP_SUBTRACT) {
            if (typed.length() > 0 && typed.charAt(0) == '-') typed.deleteCharAt(0);
            else typed.insert(0, '-');
            applyTypedToModal(s);
            return true;
        }
        if (key == GLFW.GLFW_KEY_BACKSPACE) {
            if (typed.length() > 0) {
                typed.deleteCharAt(typed.length() - 1);
                applyTypedToModal(s);
            }
            return true;
        }
        return true;
    }

    private void startExtrude(EditorSession s) {
        if (points.isEmpty()) {
            s.toast(ToastQueue.Level.INFO, "Click a block to place the first point before pressing E");
            return;
        }
        Transform world = currentWorldTransform(s);
        modalOriginalSelected = selectedIdx;
        int baseIdx = selectedIdx >= 0 && selectedIdx < points.size() ? selectedIdx : points.size() - 1;
        Vec3d anchorL = points.get(baseIdx);
        Vec3d prevDirL = new Vec3d(1, 0, 0);
        if (points.size() >= 2) {
            if (!closed && baseIdx == 0) prevDirL = points.get(0).sub(points.get(1));
            else if (baseIdx > 0) prevDirL = points.get(baseIdx).sub(points.get(baseIdx - 1));
        }
        Vec3d dw = localToWorld(world, prevDirL).sub(localToWorld(world, Vec3d.ZERO));
        modalLastDirWorld = dw.length() > 1e-6 ? dw : new Vec3d(1, 0, 0);

        if (!closed && points.size() >= 2 && baseIdx == 0) {
            points.add(0, anchorL);
            modalIdx = 0;
        } else {
            modalIdx = baseIdx + 1;
            points.add(modalIdx, anchorL);
        }
        selectedIdx = modalIdx;
        modalAnchorWorld = worldPt(world, anchorL);
        modalOriginalLocal = anchorL;
        modal = Modal.EXTRUDE;
        axisLock = -1;
        modalPlaneLock = false;
        typed.setLength(0);
        if (ownerId != null && mode != Mode.CREATE_ASSET) dev.vitruvius.editor.mc.LasmCache.shared().beginInteractive(ownerId);
    }

    private void startMove(EditorSession s) {
        if (points.isEmpty()) return;
        if (selectedIdx < 0 || selectedIdx >= points.size()) selectedIdx = points.size() - 1;
        Transform world = currentWorldTransform(s);
        modalOriginalSelected = selectedIdx;
        modalIdx = selectedIdx;
        modalOriginalLocal = points.get(modalIdx);
        modalAnchorWorld = worldPt(world, modalOriginalLocal);
        modalLastDirWorld = new Vec3d(1, 0, 0);
        modal = Modal.MOVE;
        axisLock = -1;
        modalPlaneLock = false;
        typed.setLength(0);
        if (ownerId != null && mode != Mode.CREATE_ASSET) dev.vitruvius.editor.mc.LasmCache.shared().beginInteractive(ownerId);
    }

    private void insertAfterSelected(EditorSession s) {
        if (points.isEmpty()) return;
        int idx = selectedIdx >= 0 && selectedIdx < points.size() ? selectedIdx : points.size() - 1;
        Vec3d a = points.get(idx);
        Vec3d inserted;
        if (idx < points.size() - 1 || (closed && points.size() > 2)) {
            Vec3d b = points.get((idx + 1) % points.size());
            Vec3d mid = a.add(b).scale(0.5);
            inserted = new Vec3d(Math.round(mid.x()), Math.round(mid.y()), Math.round(mid.z()));
        } else {
            Vec3d step = idx > 0 ? a.sub(points.get(idx - 1)) : new Vec3d(1, 0, 0);
            double len = step.length();
            if (len < 1e-6) step = new Vec3d(1, 0, 0);
            else step = new Vec3d(Math.round(step.x() / len), Math.round(step.y() / len), Math.round(step.z() / len));
            inserted = a.add(step);
        }
        points.add(idx + 1, inserted);
        selectedIdx = idx + 1;
        planeY = worldPt(currentWorldTransform(s), inserted).y();
        if (mode != Mode.CREATE_ASSET) { commit(s, false); s.undoStack().breakMerge(); }
    }

    private void applyTypedToModal(EditorSession s) {
        if (modal == Modal.NONE || modalIdx < 0 || modalIdx >= points.size()) return;
        Double dist = parseTypedOffset(typed.toString());
        Vec3d targetW = dist == null ? modalAnchorWorld : applyTypedDistance(modalAnchorWorld, axisLock, modalLastDirWorld, dist);
        Transform world = currentWorldTransform(s);
        Vec3d stored = mode == Mode.CREATE_ASSET ? targetW : worldToLocal(world, targetW);
        if (!stored.equals(points.get(modalIdx))) {
            points.set(modalIdx, constrain(modalIdx,stored));
            if (mode != Mode.CREATE_ASSET) commit(s, false);
        }
    }

    private void confirmModal(EditorSession s) {
        if (modal == Modal.NONE) return;
        if (modalIdx >= 0 && modalIdx < points.size()) {
            planeY = worldPt(currentWorldTransform(s), points.get(modalIdx)).y();
        }
        modal = Modal.NONE;
        modalIdx = -1;
        axisLock = -1;
        modalPlaneLock = false;
        typed.setLength(0);
        if (ownerId != null) dev.vitruvius.editor.mc.LasmCache.shared().endInteractive(ownerId);
        if (mode != Mode.CREATE_ASSET) { commit(s, false); s.undoStack().breakMerge(); }
    }

    private void cancelModal(EditorSession s) {
        if (ownerId != null) dev.vitruvius.editor.mc.LasmCache.shared().endInteractive(ownerId);
        if (modal == Modal.EXTRUDE) {
            if (modalIdx >= 0 && modalIdx < points.size()) points.remove(modalIdx);
            selectedIdx = points.isEmpty() ? -1 : Math.clamp(modalOriginalSelected, 0, points.size() - 1);
            if (mode != Mode.CREATE_ASSET) { commit(s, true); s.undoStack().breakMerge(); }
        } else if (modal == Modal.MOVE) {
            if (modalIdx >= 0 && modalIdx < points.size()) points.set(modalIdx, modalOriginalLocal);
            if (mode != Mode.CREATE_ASSET) { commit(s, true); s.undoStack().breakMerge(); }
        }
        modal = Modal.NONE;
        modalIdx = -1;
        axisLock = -1;
        modalPlaneLock = false;
        typed.setLength(0);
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
                    int ny = y + surfaceOffset;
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
        if (modal != Modal.NONE && modalIdx >= 0 && modalIdx < points.size()) {
            if (typed.length() == 0) {
                double cx = LiskovUiHost.cursorX(), cy = LiskovUiHost.cursorY();
                double[] ray = Picking.rayAt(mc, cx, cy);
                double[] ro = {ray[0], ray[1], ray[2]};
                double[] rd = {ray[3], ray[4], ray[5]};
                Vec3d nextW = null;
                if (axisLock >= 0 && !modalPlaneLock) {
                    nextW = closestAxisPoint(ro, rd, modalAnchorWorld, axisLock);
                } else if (axisLock >= 0) {
                    nextW = intersectAxisPlane(ro, rd, modalAnchorWorld, axisLock);
                } else {
                    nextW = hoverWorldPos;
                }
                if (nextW != null) {
                    Vec3d delta = nextW.sub(modalAnchorWorld);
                    if (delta.length() > 1e-6) modalLastDirWorld = delta;
                    Vec3d stored = mode == Mode.CREATE_ASSET ? nextW : worldToLocal(world, nextW);
                    if (!stored.equals(points.get(modalIdx))) {
                        points.set(modalIdx, constrain(modalIdx,stored));
                        if (mode != Mode.CREATE_ASSET) commit(s, false);
                    }
                }
            }
        } else if (gizmoDragAxis >= 0 && selectedIdx >= 0 && selectedIdx < points.size()) {
            double cx = LiskovUiHost.cursorX(), cy = LiskovUiHost.cursorY();
            double[] ray = Picking.rayAt(mc, cx, cy);
            double[] ro = {ray[0], ray[1], ray[2]};
            double[] rd = {ray[3], ray[4], ray[5]};
            Vec3d nextW = gizmoDragAxis == 3
                    ? intersectAxisPlane(ro, rd, dragAnchorWorld, 1)
                    : closestAxisPoint(ro, rd, dragAnchorWorld, gizmoDragAxis);
            if (nextW != null) {
                Vec3d stored = mode == Mode.CREATE_ASSET ? nextW : worldToLocal(world, nextW);
                if (!stored.equals(points.get(selectedIdx))) {
                    points.set(selectedIdx, constrain(selectedIdx, stored));
                    planeY = nextW.y();
                    if (mode != Mode.CREATE_ASSET) commit(s, false);
                }
            }
        } else {
            if (!dragging && pendingDragIdx >= 0 && mode == Mode.EDIT) {
                double sc = LiskovUiHost.scale();
                if (dragThresholdExceeded(pressCursorX, pressCursorY, LiskovUiHost.cursorX(), LiskovUiHost.cursorY(), DRAG_THRESHOLD_PX * sc)) {
                    dragging = true;
                    selectedIdx = pendingDragIdx;
                    pendingDragIdx = -1;
                    if (ownerId != null) dev.vitruvius.editor.mc.LasmCache.shared().beginInteractive(ownerId);
                }
            }
            if (dragging && mode == Mode.EDIT && selectedIdx >= 0 && selectedIdx < points.size()) {
                Vec3d nextW = null;
                if (axisLock >= 0) {
                    double[] ray = Picking.rayAt(mc, LiskovUiHost.cursorX(), LiskovUiHost.cursorY());
                    nextW = closestAxisPoint(new double[]{ray[0], ray[1], ray[2]}, new double[]{ray[3], ray[4], ray[5]}, dragAnchorWorld, axisLock);
                } else if (hoverWorldPos != null) {
                    nextW = dragStartHoverWorld != null
                            ? applyDeltaDrag(dragAnchorWorld, dragStartHoverWorld, hoverWorldPos)
                            : hoverWorldPos;
                }
                if (nextW != null) {
                    Vec3d nextL = worldToLocal(world, nextW);
                    if (!nextL.equals(points.get(selectedIdx))) {
                        points.set(selectedIdx, constrain(selectedIdx, nextL));
                        planeY = nextW.y();
                        commit(s, false);
                    }
                }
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

        if(highway && new Curve(points,closed).isOrthogonal()){
            var cfg=initialRoute==null?null:initialRoute.alignment();
            var samples=dev.vitruvius.editor.workbench.AlignmentData.stations(new Curve(points,closed),
                initialRoute==null?null:initialRoute.terrain(),cfg==null?new dev.vitruvius.editor.workbench.AlignmentData.Settings():cfg);
            for(var st:samples){
                var p=center(worldPt(world,new Vec3d(st.x(),st.deckY(),st.z())));
                var q=center(worldPt(world,new Vec3d(st.x()+st.dx(),st.deckY(),st.z()+st.dz())));
                int color=argb(BANDS[st.mode().ordinal()],1);
                Gizmos.line(p,q,color,4).setAlwaysOnTop();
                if(st.manual()) Gizmos.line(p.add(0,0.3,0),q.add(0,0.3,0),color,2).setAlwaysOnTop();
                if(st.index()%8==0) Gizmos.line(p,p.add(0,0.6,0),color,2).setAlwaysOnTop();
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

        // Live axis / plane lock guide lines during modal E/G or gizmo drags
        if (modal != Modal.NONE && axisLock >= 0) {
            int[] cols = {COLOR_AXIS_X, COLOR_AXIS_Y, COLOR_AXIS_Z};
            Vec3 ac = center(modalAnchorWorld);
            for (int a = 0; a < 3; a++) {
                boolean show = modalPlaneLock ? (a != axisLock) : (a == axisLock);
                if (!show) continue;
                double ex = a == 0 ? 64 : 0, ey = a == 1 ? 64 : 0, ez = a == 2 ? 64 : 0;
                Gizmos.line(new Vec3(ac.x - ex, ac.y - ey, ac.z - ez), new Vec3(ac.x + ex, ac.y + ey, ac.z + ez),
                        argb(cols[a], 0.9f), 2f).setAlwaysOnTop();
            }
        } else if (gizmoDragAxis >= 0) {
            int[] cols = {COLOR_AXIS_X, COLOR_AXIS_Y, COLOR_AXIS_Z};
            Vec3 ac = center(dragAnchorWorld);
            for (int a = 0; a < 3; a++) {
                boolean show = gizmoDragAxis == 3 ? (a != 1) : (a == gizmoDragAxis);
                if (!show) continue;
                double ex = a == 0 ? 64 : 0, ey = a == 1 ? 64 : 0, ez = a == 2 ? 64 : 0;
                Gizmos.line(new Vec3(ac.x - ex, ac.y - ey, ac.z - ez), new Vec3(ac.x + ex, ac.y + ey, ac.z + ez),
                        argb(cols[a], 0.9f), 2f).setAlwaysOnTop();
            }
        }

        // Interactive 3-axis move gizmo on the selected point
        if (modal == Modal.NONE && selectedIdx >= 0 && selectedIdx < worldPts.size()) {
            drawPointGizmo(mc, worldPts.get(selectedIdx));
        }

        // Live cursor rubber-band
        if (modal == Modal.NONE && gizmoDragAxis < 0 && hoverGizmoAxis < 0 && hoverWorldPos != null && !dragging && (mode == Mode.DRAW || mode == Mode.CREATE_ASSET)) {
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
        // Axis tip letters on the selected-point move gizmo
        if (modal == Modal.NONE && selectedIdx >= 0 && selectedIdx < points.size()) {
            Vec3d pivot = worldPt(world, points.get(selectedIdx));
            var layout = dev.vitruvius.editor.gizmo.GizmoLayout.of(basis, c, fov, w, h,
                    new double[]{pivot.x() + 0.5, pivot.y() + 0.5, pivot.z() + 0.5}, sc);
            if (layout != null) {
                int[] cols = {COLOR_AXIS_X, COLOR_AXIS_Y, COLOR_AXIS_Z};
                String[] names = {"X", "Y", "Z"};
                for (int a = 0; a < 3; a++) {
                    if (!layout.arrow(a).usable()) continue;
                    double[] lp = layout.along(a, dev.vitruvius.editor.gizmo.GizmoLayout.SHAFT_TO + dev.vitruvius.editor.gizmo.GizmoLayout.LETTER_GAP);
                    int activeAxis = gizmoDragAxis >= 0 ? gizmoDragAxis : hoverGizmoAxis;
                    int col = activeAxis == a ? COLOR_SELECTED : cols[a];
                    float lw = ImGui.calcTextSizeX(names[a]);
                    float lh = ImGui.getFontSize();
                    dl.addText((float) lp[0] - lw * 0.5f, (float) lp[1] - lh * 0.5f, MubTheme.u32(col), names[a]);
                }
            }
        }
        ImGui.popFont();
    }

    private void drawPointGizmo(Minecraft mc, Vec3d pt) {
        var layout = pointGizmoLayout(mc, pt);
        if (layout == null) return;
        double h = Math.max(1, mc.getWindow().getScreenHeight());
        double fov = mc.options.fov().get();
        double shaftStart = dev.vitruvius.editor.gizmo.GizmoLayout.worldLen(dev.vitruvius.editor.gizmo.GizmoLayout.SHAFT_FROM, layout.dist, fov, h);
        double shaftEnd = dev.vitruvius.editor.gizmo.GizmoLayout.worldLen(dev.vitruvius.editor.gizmo.GizmoLayout.SHAFT_TO, layout.dist, fov, h);
        double headLen = dev.vitruvius.editor.gizmo.GizmoLayout.worldLen(dev.vitruvius.editor.gizmo.GizmoLayout.HEAD_LEN, layout.dist, fov, h);
        double headHalf = dev.vitruvius.editor.gizmo.GizmoLayout.worldLen(dev.vitruvius.editor.gizmo.GizmoLayout.HEAD_WIDTH * 0.5, layout.dist, fov, h);
        Vec3 c = center(pt);
        int active = gizmoDragAxis >= 0 ? gizmoDragAxis : hoverGizmoAxis;
        int[] cols = {COLOR_AXIS_X, COLOR_AXIS_Y, COLOR_AXIS_Z};
        for (int a = 0; a < 3; a++) {
            boolean usable = layout.arrow(a).usable();
            boolean hot = active == a;
            int rgb = hot ? COLOR_SELECTED : cols[a];
            float alpha = usable ? (hot ? 1f : 0.9f) : 0.35f;
            double dx = a == 0 ? 1 : 0, dy = a == 1 ? 1 : 0, dz = a == 2 ? 1 : 0;
            Vec3 p0 = new Vec3(c.x + dx * shaftStart, c.y + dy * shaftStart, c.z + dz * shaftStart);
            Vec3 p1 = new Vec3(c.x + dx * (shaftEnd - headLen), c.y + dy * (shaftEnd - headLen), c.z + dz * (shaftEnd - headLen));
            Vec3 tip = new Vec3(c.x + dx * shaftEnd, c.y + dy * shaftEnd, c.z + dz * shaftEnd);
            Gizmos.line(p0, tip, argb(rgb, alpha), hot ? 3.5f : 2.5f).setAlwaysOnTop();
            // 4-fin arrowhead
            int u = (a + 1) % 3, v = (a + 2) % 3;
            for (int side = -1; side <= 1; side += 2) {
                Vec3 wu = new Vec3(p1.x + (u == 0 ? side * headHalf : 0), p1.y + (u == 1 ? side * headHalf : 0), p1.z + (u == 2 ? side * headHalf : 0));
                Vec3 wv = new Vec3(p1.x + (v == 0 ? side * headHalf : 0), p1.y + (v == 1 ? side * headHalf : 0), p1.z + (v == 2 ? side * headHalf : 0));
                Gizmos.line(tip, wu, argb(rgb, alpha), hot ? 2.5f : 2f).setAlwaysOnTop();
                Gizmos.line(tip, wv, argb(rgb, alpha), hot ? 2.5f : 2f).setAlwaysOnTop();
            }
        }
        if (layout.planeVisible()) {
            double f = dev.vitruvius.editor.gizmo.GizmoLayout.worldLen(dev.vitruvius.editor.gizmo.GizmoLayout.PLANE_FROM, layout.dist, fov, h);
            double t = dev.vitruvius.editor.gizmo.GizmoLayout.worldLen(dev.vitruvius.editor.gizmo.GizmoLayout.PLANE_TO, layout.dist, fov, h);
            boolean hot = active == 3;
            int rgb = hot ? COLOR_SELECTED : COLOR_PLANE_XZ;
            Gizmos.rect(new Vec3(c.x + f, c.y, c.z + f), new Vec3(c.x + t, c.y, c.z + f),
                    new Vec3(c.x + t, c.y, c.z + t), new Vec3(c.x + f, c.y, c.z + t),
                    GizmoStyle.strokeAndFill(argb(rgb, hot ? 1f : 0.75f), hot ? 2f : 1.5f, argb(rgb, hot ? 0.35f : 0.18f))).setAlwaysOnTop();
        }
    }

    private dev.vitruvius.editor.gizmo.GizmoLayout pointGizmoLayout(Minecraft mc, Vec3d pt) {
        if (mc == null) return null;
        EditorCamera cam = EditorCamera.get();
        double w = Math.max(1, mc.getWindow().getScreenWidth()), h = Math.max(1, mc.getWindow().getScreenHeight());
        ViewMath.Basis basis = ViewMath.Basis.of(cam.yaw(), cam.pitch());
        Vec3 cp = cam.position();
        return dev.vitruvius.editor.gizmo.GizmoLayout.of(basis, new double[]{cp.x, cp.y, cp.z}, mc.options.fov().get(), w, h,
                new double[]{pt.x() + 0.5, pt.y() + 0.5, pt.z() + 0.5}, LiskovUiHost.scale());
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
            String title = modal == Modal.EXTRUDE ? "EXTRUDE"
                    : modal == Modal.MOVE ? "MOVE"
                    : mode == Mode.CREATE_ASSET ? "CURVE ASSET"
                    : mode == Mode.DRAW ? "DRAW CURVE" : "EDIT CURVE";
            ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(MubTheme.ACCENT));
            ImGui.text(title);
            ImGui.popStyleColor();
            if (modal != Modal.NONE && modalIdx >= 0 && modalIdx < points.size()) {
                Vec3d curW = worldPt(currentWorldTransform(s), points.get(modalIdx));
                Vec3d d = curW.sub(modalAnchorWorld);
                String lockLabel = axisLock < 0 ? "Free"
                        : modalPlaneLock ? ("Plane " + (axisLock == 0 ? "YZ" : axisLock == 1 ? "XZ" : "XY"))
                        : ("Axis " + "XYZ".charAt(axisLock));
                ImGui.sameLine();
                String readout = typed.length() > 0
                        ? String.format(Locale.ROOT, "%s · %s (Enter/LMB apply · Esc/RMB cancel)", lockLabel, typed)
                        : String.format(Locale.ROOT, "%s · Δ(%.0f, %.0f, %.0f) (type dist · Shift+XYZ plane · Enter)", lockLabel, d.x(), d.y(), d.z());
                ImGui.text(readout);
                ImGui.end();
                ImGui.popStyleColor(2);
                return;
            }
            ImGui.sameLine();
            ImGui.textDisabled(String.format(Locale.ROOT, "%d pts · %.1f blocks", points.size(), curveLength(points, closed)));
            ImGui.sameLine();
            if (ImGui.smallButton("Extrude (E)")) startExtrude(s);
            ImGui.sameLine();
            if (ImGui.smallButton("Move (G)")) startMove(s);
            ImGui.sameLine();
            if (ImGui.smallButton("Insert (W)")) insertAfterSelected(s);
            ImGui.sameLine();
            if(ImGui.checkbox("Orthogonal",orthogonal)){
                orthogonal=!orthogonal;
                if(orthogonal && smooth){
                    smooth=false;
                    if(mode != Mode.CREATE_ASSET) commit(s, false);
                }
            }
            if(orthogonal){
                ImGui.sameLine();
                if(ImGui.smallButton("Step "+snapStep)) snapStep=snapStep==1?8:snapStep==8?16:1;
            }
            ImGui.sameLine();
            if (ImGui.smallButton("Snap: " + snap.label + " (P)")) snap = snap.next();
            ImGui.sameLine();
            if (ImGui.smallButton("-##elev_dn")) setSurfaceOffset(surfaceOffset - 1);
            ImGui.sameLine();
            String elevLabel = surfaceOffset == 0 ? "Elev: Inside" : "Elev: +" + surfaceOffset;
            if (ImGui.smallButton(elevLabel)) setSurfaceOffset(surfaceOffset >= 3 ? 0 : surfaceOffset + 1);
            Ui.tooltip("Vertical placement offset above clicked terrain:\n0 = Inside block\n+1 = On surface\n+2 = Clears y-1 ice/floor\n+3 = Clears y-2 soffit/ribs");
            ImGui.sameLine();
            if (ImGui.smallButton("+##elev_up")) setSurfaceOffset(surfaceOffset + 1);
            ImGui.sameLine();
            if (ImGui.smallButton("↑Y")) shiftAllY(s, 1);
            Ui.tooltip("Raise the entire curve by 1 block.");
            ImGui.sameLine();
            if (ImGui.smallButton("↓Y")) shiftAllY(s, -1);
            Ui.tooltip("Lower the entire curve by 1 block.");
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
                    dragging = false;
                    pendingDragIdx = -1;
                    gizmoDragAxis = -1;
                    dragStartHoverWorld = null;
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
        boolean isRoad="Highway_Route".equals(choice.curvePortName());
        var route=new Curve(localPts,closed);
        if(isRoad && !route.isOrthogonal()){
            s.toast(ToastQueue.Level.WARN,"Align every span to X or Z first");
            return;
        }
        if (!s.placeAsset(choice.path(), origin)) return;
        if (s.scene().byId(s.selection.active()) instanceof AssemblyNode placed && placed.isLinked()) {
            var level=Minecraft.getInstance().level;
            var terrain=isRoad && level!=null?WorldTerrainSampler.sample(level,s.scene().worldTransform(placed),route,48,null):null;
            s.setAssetControl(placed,choice.curvePortId(),Curve.toOverrideJson(new Curve.OverrideData(localPts,closed,
                !isRoad && smooth,terrain,isRoad?new dev.vitruvius.editor.workbench.AlignmentData.Settings():null)));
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
            var cfg=initialRoute==null?null:initialRoute.alignment();
            if(highway && cfg==null) cfg=new dev.vitruvius.editor.workbench.AlignmentData.Settings();
            var data=new Curve.OverrideData(points,closed,!orthogonal && smooth,initialRoute==null?null:initialRoute.terrain(),cfg);
            s.setAssetControl(assembly,controlKey,Curve.toOverrideJson(data));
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

        // Screen-space gizmo, point & midpoint hit tests
        hoverIdx = -1;
        hoverMidIdx = -1;
        hoverGizmoAxis = -1;
        if (modal == Modal.NONE && !dragging && gizmoDragAxis < 0 && selectedIdx >= 0 && selectedIdx < points.size()) {
            var layout = pointGizmoLayout(mc, worldPt(world, points.get(selectedIdx)));
            if (layout != null) {
                hoverGizmoAxis = switch (layout.hit(cx, cy, true)) {
                    case X -> 0;
                    case Y -> 1;
                    case Z -> 2;
                    case PLANE -> 3;
                    case NONE -> -1;
                };
            }
        }
        if (hoverGizmoAxis < 0 && mode == Mode.EDIT && !dragging && gizmoDragAxis < 0) {
            float best = PICK_RADIUS_PX * LiskovUiHost.scale();
            for (int i = 0; i < points.size(); i++) {
                Vec3d wp = worldPt(world, points.get(i));
                double[] p = ViewMath.project(basis, c, fov, w, h, wp.x() + 0.5, wp.y() + 0.5, wp.z() + 0.5);
                if (p == null) continue;
                float d = (float) Math.hypot(p[0] - cx, p[1] - cy);
                if (d < best) { best = d; hoverIdx = i; }
            }
            if (hoverIdx < 0 && points.size() >= 2) {
                int segs = closed && points.size() > 2 ? points.size() : points.size() - 1;
                best = PICK_RADIUS_PX * LiskovUiHost.scale();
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
            hoverWorldPos = applySurfaceOffset(hit.pos(), hit.normal(), surfaceOffset);
        } else {
            hoverWorldPos = intersectPlaneY(new double[]{ray[0], ray[1], ray[2]}, new double[]{ray[3], ray[4], ray[5]}, planeY);
        }
    }

    private static int argb(int rgb, float alpha) {
        return (Math.round(alpha * 255f) << 24) | (rgb & 0xFFFFFF);
    }
}
