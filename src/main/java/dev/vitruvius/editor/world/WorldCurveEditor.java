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

    private enum Modal { NONE, EXTRUDE, MOVE, SLIDE, FILLET }

    private static final class BranchState {
        final List<Vec3d> points = new ArrayList<>();
        final List<Double> fillets = new ArrayList<>();
        final List<Curve.HandleData> handles = new ArrayList<>();
        boolean closed, smooth;

        BranchState() {}
        BranchState(Curve.BranchData src) {
            points.addAll(src.points());
            closed = src.closed();
            smooth = src.smooth();
            for (int i = 0; i < points.size(); i++) {
                fillets.add(i < src.fillets().size() && src.fillets().get(i) != null ? src.fillets().get(i) : 0.0);
                handles.add(i < src.handles().size() && src.handles().get(i) != null ? src.handles().get(i) : Curve.HandleData.VECTOR);
            }
        }
        void syncSizes() {
            while (fillets.size() < points.size()) fillets.add(0.0);
            while (fillets.size() > points.size()) fillets.removeLast();
            while (handles.size() < points.size()) handles.add(Curve.HandleData.VECTOR);
            while (handles.size() > points.size()) handles.removeLast();
        }
        Curve.BranchData toData() {
            syncSizes();
            return new Curve.BranchData(points, closed, smooth, fillets, handles);
        }
    }

    private final List<BranchState> branches = new ArrayList<>();
    private int activeBranch = 0;
    private List<Curve.BranchData> originalBranches = List.of();
    private int modalBranch = -1;
    private boolean modalForkedBranch;
    private double modalOriginalFillet;
    private int filletSteps = 0; // 0 = adaptive
    private double modalSlideFactor;
    private Vec3d modalSlidePrev;
    private Vec3d modalSlideNext;

    private int hoverSegBranch = -1;
    private int hoverSegIdx = -1;
    private double hoverSegT = 0.5;
    private Vec3d hoverSegWorld;

    private int hoverHandleBranch = -1;
    private int hoverHandleIdx = -1;
    private int hoverHandleSide = -1; // 0 = in, 1 = out
    private int dragHandleBranch = -1;
    private int dragHandleIdx = -1;
    private int dragHandleSide = -1;
    private boolean dragHandleMoved;
    private Vec3d dragHandleStartTargetW;
    private Vec3d dragHandleStartRel;

    private Vec3d dragOriginalLocal;
    private List<int[]> sharedDragRefs = List.of();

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
    private Vec3d modalMoveStartHoverW;
    private double modalMoveStartAxisT = Double.NaN;
    private Vec3d modalMoveStartPlaneW;
    private final StringBuilder typed = new StringBuilder();

    private UUID ownerId;
    private String controlKey;
    private List<Vec3d> points = new ArrayList<>(); // points at activeBranch's list
    private List<Vec3d> originalPoints = List.of();
    private boolean originalClosed, originalSmooth;
    private boolean closed, smooth;

    private int selectedIdx = -1;
    private int hoverIdx = -1;
    private int hoverBranch = -1;
    private int hoverMidIdx = -1;
    private boolean dragging;
    private int pendingDragIdx = -1;
    private double pressCursorX, pressCursorY;
    private Vec3d dragAnchorWorld = Vec3d.ZERO;
    private Vec3d dragStartHoverWorld;
    private int hoverGizmoAxis = -1; // -1 none, 0 X, 1 Y, 2 Z, 3 XZ plane
    private int gizmoDragAxis = -1;  // -1 none, 0 X, 1 Y, 2 Z, 3 XZ plane
    private boolean gizmoDragMoved;
    private double gizmoDragStartT;
    private Vec3d gizmoDragStartPlane;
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

    private void syncActiveBranchRef() {
        if (branches.isEmpty()) {
            BranchState b0 = new BranchState();
            branches.add(b0);
            activeBranch = 0;
        }
        activeBranch = Math.clamp(activeBranch, 0, branches.size() - 1);
        BranchState cur = branches.get(activeBranch);
        cur.syncSizes();
        points = cur.points;
        closed = cur.closed;
        smooth = cur.smooth;
    }

    private void saveActiveBranchFlags() {
        if (activeBranch >= 0 && activeBranch < branches.size()) {
            BranchState cur = branches.get(activeBranch);
            cur.closed = closed;
            cur.smooth = smooth;
            cur.syncSizes();
        }
    }

    private List<int[]> collectSharedVertexRefs(Vec3d pos) {
        List<int[]> refs = new ArrayList<>();
        double tol2 = 1e-8;
        for (int bi = 0; bi < branches.size(); bi++) {
            List<Vec3d> bp = branches.get(bi).points;
            for (int vi = 0; vi < bp.size(); vi++) {
                Vec3d p = bp.get(vi);
                double dx = p.x() - pos.x(), dy = p.y() - pos.y(), dz = p.z() - pos.z();
                if (dx * dx + dy * dy + dz * dz <= tol2) {
                    refs.add(new int[]{bi, vi});
                }
            }
        }
        return refs;
    }

    private int vertexDegree(int bi, int vi) {
        if (bi < 0 || bi >= branches.size() || vi < 0 || vi >= branches.get(bi).points.size()) return 0;
        Vec3d pos = branches.get(bi).points.get(vi);
        List<int[]> shared = collectSharedVertexRefs(pos);
        int deg = 0;
        for (int[] ref : shared) {
            BranchState b = branches.get(ref[0]);
            int idx = ref[1];
            if (b.closed && b.points.size() > 2) deg += 2;
            else if (b.points.size() == 1) deg += 0;
            else if (idx == 0 || idx == b.points.size() - 1) deg += 1;
            else deg += 2;
        }
        return deg;
    }

    private void moveVertexAndShared(List<int[]> refs, Vec3d newPos) {
        for (int[] ref : refs) {
            int bi = ref[0], vi = ref[1];
            if (bi >= 0 && bi < branches.size() && vi >= 0 && vi < branches.get(bi).points.size()) {
                branches.get(bi).points.set(vi, newPos);
            }
        }
    }

    private Curve.OverrideData buildOverrideData() {
        saveActiveBranchFlags();
        BranchState b0 = branches.getFirst();
        b0.syncSizes();
        List<Curve.BranchData> bdata = new ArrayList<>(branches.size());
        for (BranchState b : branches) bdata.add(b.toData());
        return new Curve.OverrideData(
                b0.points, b0.closed, !orthogonal && b0.smooth,
                initialRoute == null ? null : initialRoute.terrain(),
                highway && (initialRoute == null || initialRoute.alignment() == null)
                        ? new dev.vitruvius.editor.workbench.AlignmentData.Settings()
                        : (initialRoute == null ? null : initialRoute.alignment()),
                b0.fillets, b0.handles,
                branches.size() > 1 ? bdata : List.of()
        );
    }

    public void startDraw(EditorSession s, AssemblyNode assembly, String key, Curve.OverrideData initial) {
        begin(s, assembly, key, initial, Mode.DRAW);
        s.toast(ToastQueue.Level.INFO, "Click blocks · E extrude · G move · GG slide · I insert · Ctrl+B fillet · V handles · Tab mode · Enter done");
    }

    public void startEdit(EditorSession s, AssemblyNode assembly, String key, Curve.OverrideData initial) {
        begin(s, assembly, key, initial, Mode.EDIT);
        s.toast(ToastQueue.Level.INFO, "Drag/G move · GG slide · E extrude/fork · I/Ctrl+Click insert · Ctrl+B fillet · V handles · Tab mode · Enter done");
    }

    public void startCreateAsset(EditorSession s) {
        mode = Mode.CREATE_ASSET;
        highway = orthogonal = false;
        initialRoute = null;
        ownerId = null;
        controlKey = null;
        branches.clear();
        branches.add(new BranchState());
        activeBranch = 0;
        syncActiveBranchRef();
        originalBranches = List.of();
        originalPoints = List.of();
        closed = false;
        smooth = false;
        selectedIdx = -1;
        hoverIdx = -1;
        hoverBranch = -1;
        hoverMidIdx = -1;
        hoverSegBranch = -1;
        hoverSegIdx = -1;
        hoverSegWorld = null;
        hoverHandleBranch = -1;
        hoverHandleIdx = -1;
        hoverHandleSide = -1;
        dragHandleBranch = -1;
        dragHandleIdx = -1;
        dragHandleSide = -1;
        dragHandleMoved = false;
        dragHandleStartTargetW = null;
        dragHandleStartRel = null;
        dragging = false;
        pendingDragIdx = -1;
        hoverGizmoAxis = -1;
        gizmoDragAxis = -1;
        gizmoDragMoved = false;
        gizmoDragStartT = Double.NaN;
        gizmoDragStartPlane = null;
        dragStartHoverWorld = null;
        axisLock = -1;
        modal = Modal.NONE;
        modalIdx = -1;
        modalBranch = -1;
        modalForkedBranch = false;
        modalPlaneLock = false;
        modalMoveStartHoverW = null;
        modalMoveStartAxisT = Double.NaN;
        modalMoveStartPlaneW = null;
        filletSteps = 0;
        typed.setLength(0);
        if (!surfaceOffsetCustom) surfaceOffset = 1;
        openAssetPicker = false;
        planeY = Math.floor(EditorCamera.get().target().y);
        s.toast(ToastQueue.Level.INFO, "Click blocks or E extrude (X/Y/Z + digits) · Enter to choose an HDA asset · RMB+WASD fly");
    }

    private void begin(EditorSession s, AssemblyNode assembly, String key, Curve.OverrideData initial, Mode target) {
        mode = target;
        initialRoute = initial;
        highway = "Highway_Route".equals(key) || initial != null && initial.alignment() != null;
        orthogonal = highway;
        ownerId = assembly.id();
        controlKey = key;
        branches.clear();
        if (initial != null) {
            for (Curve.BranchData bd : initial.allBranches()) {
                branches.add(new BranchState(bd));
            }
        }
        if (branches.isEmpty()) branches.add(new BranchState());
        activeBranch = 0;
        syncActiveBranchRef();
        originalBranches = new ArrayList<>();
        for (BranchState b : branches) originalBranches.add(b.toData());
        originalPoints = List.copyOf(points);
        originalClosed = closed;
        originalSmooth = smooth;
        selectedIdx = points.isEmpty() ? -1 : points.size() - 1;
        hoverIdx = -1;
        hoverBranch = -1;
        hoverMidIdx = -1;
        hoverSegBranch = -1;
        hoverSegIdx = -1;
        hoverSegWorld = null;
        hoverHandleBranch = -1;
        hoverHandleIdx = -1;
        hoverHandleSide = -1;
        dragHandleBranch = -1;
        dragHandleIdx = -1;
        dragHandleSide = -1;
        dragHandleMoved = false;
        dragHandleStartTargetW = null;
        dragHandleStartRel = null;
        dragging = false;
        pendingDragIdx = -1;
        hoverGizmoAxis = -1;
        gizmoDragAxis = -1;
        gizmoDragMoved = false;
        gizmoDragStartT = Double.NaN;
        gizmoDragStartPlane = null;
        dragStartHoverWorld = null;
        axisLock = -1;
        modal = Modal.NONE;
        modalIdx = -1;
        modalBranch = -1;
        modalForkedBranch = false;
        modalPlaneLock = false;
        modalMoveStartHoverW = null;
        modalMoveStartAxisT = Double.NaN;
        modalMoveStartPlaneW = null;
        filletSteps = 0;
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
            branches.clear();
            for (Curve.BranchData bd : originalBranches) branches.add(new BranchState(bd));
            if (branches.isEmpty()) branches.add(new BranchState());
            activeBranch = 0;
            syncActiveBranchRef();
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
        branches.clear();
        activeBranch = 0;
        points = new ArrayList<>();
        dragging = false;
        pendingDragIdx = -1;
        hoverGizmoAxis = -1;
        gizmoDragAxis = -1;
        gizmoDragMoved = false;
        gizmoDragStartT = Double.NaN;
        gizmoDragStartPlane = null;
        dragHandleBranch = -1;
        dragHandleIdx = -1;
        dragHandleSide = -1;
        dragHandleMoved = false;
        dragHandleStartTargetW = null;
        dragHandleStartRel = null;
        dragStartHoverWorld = null;
        openAssetPicker = false;
        hoverIdx = -1;
        hoverBranch = -1;
        hoverMidIdx = -1;
        hoverSegBranch = -1;
        hoverSegIdx = -1;
        hoverSegWorld = null;
        hoverHandleBranch = -1;
        hoverHandleIdx = -1;
        hoverHandleSide = -1;
        hoverWorldPos = null;
        axisLock = -1;
        modal = Modal.NONE;
        modalIdx = -1;
        modalBranch = -1;
        modalForkedBranch = false;
        modalPlaneLock = false;
        modalMoveStartHoverW = null;
        modalMoveStartAxisT = Double.NaN;
        modalMoveStartPlaneW = null;
        filletSteps = 0;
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
        if (Math.abs(dir[1]) < 1e-3) return null;
        double t = (planeY - origin[1]) / dir[1];
        if (t <= 0 || t > 256) return null;
        return new Vec3d(Math.floor(origin[0] + dir[0] * t), Math.floor(planeY), Math.floor(origin[2] + dir[2] * t));
    }

    /** Signed parameter along the world axis line through {@code anchor} closest to the ray, or NaN when nearly parallel. */
    public static double closestAxisParam(double[] rayOrigin, double[] rayDir, Vec3d anchor, int axis) {
        double ux = axis == 0 ? 1.0 : 0.0;
        double uy = axis == 1 ? 1.0 : 0.0;
        double uz = axis == 2 ? 1.0 : 0.0;
        double wx = rayOrigin[0] - (anchor.x() + 0.5);
        double wy = rayOrigin[1] - (anchor.y() + 0.5);
        double wz = rayOrigin[2] - (anchor.z() + 0.5);
        double b = rayDir[0] * ux + rayDir[1] * uy + rayDir[2] * uz;
        double denom = 1.0 - b * b;
        if (denom < 1e-3) return Double.NaN;
        double d = rayDir[0] * wx + rayDir[1] * wy + rayDir[2] * wz;
        double e = ux * wx + uy * wy + uz * wz;
        return (e - b * d) / denom;
    }

    /** Closest whole-block point on the world axis line through {@code anchor} to the given ray. */
    public static Vec3d closestAxisPoint(double[] rayOrigin, double[] rayDir, Vec3d anchor, int axis) {
        double sRaw = closestAxisParam(rayOrigin, rayDir, anchor, axis);
        if (Double.isNaN(sRaw)) return anchor;
        double ux = axis == 0 ? 1.0 : 0.0;
        double uy = axis == 1 ? 1.0 : 0.0;
        double uz = axis == 2 ? 1.0 : 0.0;
        double s = Math.clamp(sRaw, -256.0, 256.0);
        double rs = Math.rint(s);
        return new Vec3d(anchor.x() + rs * ux, anchor.y() + rs * uy, anchor.z() + rs * uz);
    }

    /** Moves {@code anchor} along {@code axis} by the rounded delta {@code currentT - startT}. */
    public static Vec3d applyAxisDragDelta(Vec3d anchor, int axis, double startT, double currentT) {
        if (anchor == null || Double.isNaN(startT) || Double.isNaN(currentT)) return anchor;
        double rs = Math.rint(Math.clamp(currentT - startT, -256.0, 256.0));
        return new Vec3d(
                anchor.x() + (axis == 0 ? rs : 0.0),
                anchor.y() + (axis == 1 ? rs : 0.0),
                anchor.z() + (axis == 2 ? rs : 0.0)
        );
    }

    /** Intersects the given ray with the plane through {@code anchor} perpendicular to {@code normalAxis}. */
    public static Vec3d intersectAxisPlane(double[] rayOrigin, double[] rayDir, Vec3d anchor, int normalAxis) {
        double denom = rayDir[normalAxis];
        if (Math.abs(denom) < 1e-3) return null;
        double ax = anchor.x() + 0.5, ay = anchor.y() + 0.5, az = anchor.z() + 0.5;
        double planeCoord = normalAxis == 0 ? ax : normalAxis == 1 ? ay : az;
        double t = (planeCoord - rayOrigin[normalAxis]) / denom;
        if (t <= 0 || t > 256) return null;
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

    /** Result of projecting a cursor ray onto a 3D line segment. */
    public record SegmentHit(double t, Vec3d point, double distToRay) {}

    /**
     * Finds the closest point on 3D segment {@code (a, b)} (interpolating X, Y, Z including slopes)
     * to the given ray {@code (rayOrigin, rayDir)}.
     */
    public static SegmentHit closestPointOnSegment(double[] rayOrigin, double[] rayDir, Vec3d a, Vec3d b) {
        Vec3d ab = b.sub(a);
        double len2 = ab.x() * ab.x() + ab.y() * ab.y() + ab.z() * ab.z();
        if (len2 < 1e-12) return new SegmentHit(0.0, a, Double.POSITIVE_INFINITY);
        double dx = rayDir[0], dy = rayDir[1], dz = rayDir[2];
        double rd2 = dx * dx + dy * dy + dz * dz;
        if (rd2 < 1e-12) return new SegmentHit(0.5, a.add(b).scale(0.5), Double.POSITIVE_INFINITY);
        double w0x = a.x() - rayOrigin[0], w0y = a.y() - rayOrigin[1], w0z = a.z() - rayOrigin[2];
        double bDot = ab.x() * dx + ab.y() * dy + ab.z() * dz;
        double dDot = ab.x() * w0x + ab.y() * w0y + ab.z() * w0z;
        double eDot = dx * w0x + dy * w0y + dz * w0z;
        double denom = len2 * rd2 - bDot * bDot;
        double s = denom < 1e-9 ? 0.5 : Math.clamp((bDot * eDot - rd2 * dDot) / denom, 0.0, 1.0);
        Vec3d pt = new Vec3d(a.x() + ab.x() * s, a.y() + ab.y() * s, a.z() + ab.z() * s);
        double tRay = Math.max(0.0, (pt.x() - rayOrigin[0]) * dx + (pt.y() - rayOrigin[1]) * dy + (pt.z() - rayOrigin[2]) * dz) / rd2;
        double rx = rayOrigin[0] + dx * tRay - pt.x();
        double ry = rayOrigin[1] + dy * tRay - pt.y();
        double rz = rayOrigin[2] + dz * tRay - pt.z();
        return new SegmentHit(s, pt, Math.sqrt(rx * rx + ry * ry + rz * rz));
    }

    /**
     * Slides a control point along {@code (prev -> curr)} for {@code factor < 0} or {@code (curr -> next)}
     * for {@code factor > 0}, clamped within {@code [0.01, 0.99]} of each adjacent segment (preserving slopes).
     */
    public static Vec3d slidePointByFactor(Vec3d prev, Vec3d curr, Vec3d next, double factor) {
        double f = Math.clamp(factor, -0.99, 0.99);
        if (f < 0 && prev != null) {
            double t = Math.clamp(-f, 0.01, 0.99);
            return curr.add(prev.sub(curr).scale(t));
        }
        if (f > 0 && next != null) {
            double t = Math.clamp(f, 0.01, 0.99);
            return curr.add(next.sub(curr).scale(t));
        }
        return curr;
    }

    /** Slides a control point along the best adjacent segment based on cursor ray projection. */
    public static double slideFactorFromRay(Vec3d prev, Vec3d curr, Vec3d next, double[] rayOrigin, double[] rayDir) {
        SegmentHit hPrev = prev == null ? null : closestPointOnSegment(rayOrigin, rayDir, curr, prev);
        SegmentHit hNext = next == null ? null : closestPointOnSegment(rayOrigin, rayDir, curr, next);
        if (hPrev == null && hNext == null) return 0.0;
        if (hPrev != null && (hNext == null || hPrev.distToRay() < hNext.distToRay())) {
            return -Math.clamp(hPrev.t(), 0.0, 0.99);
        }
        return Math.clamp(hNext.t(), 0.0, 0.99);
    }

    /** Scroll handler used during {@code Modal.FILLET} to adjust arc tessellation steps. */
    public boolean onScroll(double dy) {
        if (!active() || modal != Modal.FILLET || dy == 0) return false;
        int cur = filletSteps <= 0 ? 8 : filletSteps;
        filletSteps = Math.clamp(cur + (dy > 0 ? 1 : -1), 2, 64);
        return true;
    }

    // ------------------------------------------------------------------ input

    public boolean onMouseButton(EditorSession s, Minecraft mc, int button, int action) {
        if (!active() || openAssetPicker) return false;
        // MMB always passes through to EditorCamera (orbit / Shift+MMB pan)
        if (button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE) return false;
        if (action == GLFW.GLFW_RELEASE && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            if (dragHandleBranch >= 0) {
                boolean hadHandleDrag = dragHandleMoved;
                dragHandleBranch = -1;
                dragHandleIdx = -1;
                dragHandleSide = -1;
                dragHandleMoved = false;
                dragHandleStartTargetW = null;
                dragHandleStartRel = null;
                if (hadHandleDrag) {
                    if (ownerId != null) dev.vitruvius.editor.mc.LasmCache.shared().endInteractive(ownerId);
                    s.undoStack().breakMerge();
                }
                return true;
            }
            if (gizmoDragAxis >= 0 && gizmoDragMoved && selectedIdx >= 0 && selectedIdx < points.size()) {
                planeY = worldPt(currentWorldTransform(s), points.get(selectedIdx)).y();
            }
            boolean hadDrag = dragging || (gizmoDragAxis >= 0 && gizmoDragMoved);
            dragging = false;
            pendingDragIdx = -1;
            gizmoDragAxis = -1;
            gizmoDragMoved = false;
            gizmoDragStartT = Double.NaN;
            gizmoDragStartPlane = null;
            sharedDragRefs = List.of();
            dragOriginalLocal = null;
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
            // Cancel active drag/handle drag and revert; otherwise pass through to EditorCamera for RMB fly/look!
            if (dragHandleBranch >= 0) {
                if (dragHandleMoved && dragHandleStartRel != null && dragHandleBranch < branches.size()) {
                    BranchState hb = branches.get(dragHandleBranch);
                    if (dragHandleIdx >= 0 && dragHandleIdx < hb.handles.size()) {
                        Curve.HandleData hd = hb.handles.get(dragHandleIdx);
                        hb.handles.set(dragHandleIdx, dragHandleSide == 0
                                ? new Curve.HandleData(hd.type(), dragHandleStartRel, hd.out())
                                : new Curve.HandleData(hd.type(), hd.in(), dragHandleStartRel));
                        if (mode != Mode.CREATE_ASSET) commit(s, true);
                    }
                }
                dragHandleBranch = -1;
                dragHandleIdx = -1;
                dragHandleSide = -1;
                dragHandleMoved = false;
                dragHandleStartTargetW = null;
                dragHandleStartRel = null;
                if (ownerId != null) dev.vitruvius.editor.mc.LasmCache.shared().endInteractive(ownerId);
                return true;
            }
            if (dragging || pendingDragIdx >= 0 || gizmoDragAxis >= 0) {
                if (dragOriginalLocal != null && !sharedDragRefs.isEmpty()) {
                    moveVertexAndShared(sharedDragRefs, dragOriginalLocal);
                    if (mode != Mode.CREATE_ASSET) commit(s, true);
                }
                dragging = false;
                pendingDragIdx = -1;
                gizmoDragAxis = -1;
                gizmoDragMoved = false;
                gizmoDragStartT = Double.NaN;
                gizmoDragStartPlane = null;
                sharedDragRefs = List.of();
                dragOriginalLocal = null;
                dragStartHoverWorld = null;
                if (ownerId != null) dev.vitruvius.editor.mc.LasmCache.shared().endInteractive(ownerId);
                return true;
            }
            return false;
        }
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return false;

        boolean ctrl = LiskovUiHost.isKeyDown(GLFW.GLFW_KEY_LEFT_CONTROL) || LiskovUiHost.isKeyDown(GLFW.GLFW_KEY_RIGHT_CONTROL);
        Transform world = currentWorldTransform(s);
        updateHover(mc, world);

        // Ctrl+Left-Click anywhere along a segment inserts a point at the exact 3D projected location
        if (ctrl && hoverSegBranch >= 0 && hoverSegIdx >= 0 && hoverSegWorld != null) {
            insertOnHoveredSegment(s, world);
            return true;
        }
        // Bezier handle tip drag
        if (hoverHandleBranch >= 0 && hoverHandleIdx >= 0 && hoverHandleSide >= 0) {
            dragHandleBranch = hoverHandleBranch;
            dragHandleIdx = hoverHandleIdx;
            dragHandleSide = hoverHandleSide;
            dragHandleMoved = false;
            pressCursorX = LiskovUiHost.cursorX();
            pressCursorY = LiskovUiHost.cursorY();
            BranchState hb = branches.get(dragHandleBranch);
            hb.syncSizes();
            Curve.HandleData hd = hb.handles.get(dragHandleIdx);
            dragHandleStartRel = dragHandleSide == 0 ? hd.in() : hd.out();
            Vec3d anchorW = worldPt(world, hb.points.get(dragHandleIdx));
            double[] hRay = Picking.rayAt(mc, pressCursorX, pressCursorY);
            dragHandleStartTargetW = axisLock >= 0
                    ? closestAxisPoint(new double[]{hRay[0], hRay[1], hRay[2]}, new double[]{hRay[3], hRay[4], hRay[5]}, anchorW, axisLock)
                    : (hoverWorldPos != null ? hoverWorldPos : intersectAxisPlane(new double[]{hRay[0], hRay[1], hRay[2]}, new double[]{hRay[3], hRay[4], hRay[5]}, anchorW, 1));
            return true;
        }
        // Selected-point 3-axis gizmo takes priority in both DRAW and EDIT modes
        if (hoverGizmoAxis >= 0 && selectedIdx >= 0 && selectedIdx < points.size()) {
            pressCursorX = LiskovUiHost.cursorX();
            pressCursorY = LiskovUiHost.cursorY();
            Vec3d anchorW = worldPt(world, points.get(selectedIdx));
            double[] gRay = Picking.rayAt(mc, pressCursorX, pressCursorY);
            double[] ro = {gRay[0], gRay[1], gRay[2]};
            double[] rd = {gRay[3], gRay[4], gRay[5]};
            if (hoverGizmoAxis == 3) {
                gizmoDragStartPlane = intersectAxisPlane(ro, rd, anchorW, 1);
                if (gizmoDragStartPlane == null) return true;
                gizmoDragStartT = Double.NaN;
            } else {
                gizmoDragStartT = closestAxisParam(ro, rd, anchorW, hoverGizmoAxis);
                if (Double.isNaN(gizmoDragStartT)) return true;
                gizmoDragStartPlane = null;
            }
            gizmoDragAxis = hoverGizmoAxis;
            gizmoDragMoved = false;
            dragOriginalLocal = points.get(selectedIdx);
            sharedDragRefs = collectSharedVertexRefs(dragOriginalLocal);
            dragAnchorWorld = anchorW;
            dragStartHoverWorld = hoverWorldPos;
            planeY = dragAnchorWorld.y();
            return true;
        }
        if (mode == Mode.DRAW || mode == Mode.CREATE_ASSET) {
            if (hoverWorldPos != null) {
                Vec3d next = axisLock >= 0 && !points.isEmpty()
                        ? applyAxisLock(worldPt(world, points.getLast()), hoverWorldPos, axisLock)
                        : hoverWorldPos;
                Vec3d stored = mode == Mode.CREATE_ASSET ? next : worldToLocal(world, next);
                points.add(orthogonal && !points.isEmpty() ? Curve.snapOrthogonal(points.getLast(), stored, snapStep) : stored);
                branches.get(activeBranch).syncSizes();
                selectedIdx = points.size() - 1;
                planeY = next.y();
                if (mode != Mode.CREATE_ASSET) commit(s, false);
            }
            return true;
        }
        // EDIT mode: clicking selects only (and switches active branch); dragging requires passing the pixel threshold
        if (hoverIdx >= 0) {
            if (hoverBranch >= 0 && hoverBranch != activeBranch && hoverBranch < branches.size()) {
                activeBranch = hoverBranch;
                syncActiveBranchRef();
            }
            selectedIdx = Math.min(hoverIdx, Math.max(0, points.size() - 1));
            pendingDragIdx = selectedIdx;
            pressCursorX = LiskovUiHost.cursorX();
            pressCursorY = LiskovUiHost.cursorY();
            dragOriginalLocal = points.get(selectedIdx);
            sharedDragRefs = collectSharedVertexRefs(dragOriginalLocal);
            dragAnchorWorld = worldPt(world, dragOriginalLocal);
            dragStartHoverWorld = hoverWorldPos;
            planeY = dragAnchorWorld.y();
            return true;
        }
        if (hoverSegBranch >= 0 && hoverSegIdx >= 0 && hoverSegWorld != null) {
            insertOnHoveredSegment(s, world);
            return true;
        }
        if (hoverMidIdx >= 0) {
            int seg = hoverMidIdx;
            int next = (seg + 1) % points.size();
            Vec3d mid = points.get(seg).add(points.get(next)).scale(0.5);
            Vec3d rounded = new Vec3d(Math.round(mid.x()), Math.round(mid.y()), Math.round(mid.z()));
            points.add(seg + 1, rounded);
            branches.get(activeBranch).fillets.add(seg + 1, 0.0);
            branches.get(activeBranch).handles.add(seg + 1, Curve.HandleData.VECTOR);
            selectedIdx = seg + 1;
            planeY = worldPt(world, rounded).y();
            pendingDragIdx = selectedIdx;
            pressCursorX = LiskovUiHost.cursorX();
            pressCursorY = LiskovUiHost.cursorY();
            dragOriginalLocal = rounded;
            sharedDragRefs = collectSharedVertexRefs(rounded);
            dragAnchorWorld = worldPt(world, rounded);
            dragStartHoverWorld = hoverWorldPos;
            commit(s, false);
            s.undoStack().breakMerge();
            return true;
        }
        return true;
    }

    private void insertOnHoveredSegment(EditorSession s, Transform world) {
        activeBranch = Math.clamp(hoverSegBranch, 0, branches.size() - 1);
        syncActiveBranchRef();
        int seg = Math.clamp(hoverSegIdx, 0, Math.max(0, points.size() - 1));
        Vec3d insertedLocal = mode == Mode.CREATE_ASSET ? hoverSegWorld : worldToLocal(world, hoverSegWorld);
        int insertAt = Math.min(seg + 1, points.size());
        points.add(insertAt, insertedLocal);
        branches.get(activeBranch).fillets.add(insertAt, 0.0);
        branches.get(activeBranch).handles.add(insertAt, Curve.HandleData.VECTOR);
        selectedIdx = insertAt;
        planeY = hoverSegWorld.y();
        pendingDragIdx = selectedIdx;
        pressCursorX = LiskovUiHost.cursorX();
        pressCursorY = LiskovUiHost.cursorY();
        dragOriginalLocal = insertedLocal;
        sharedDragRefs = collectSharedVertexRefs(insertedLocal);
        dragAnchorWorld = hoverSegWorld;
        dragStartHoverWorld = hoverSegWorld;
        if (mode != Mode.CREATE_ASSET) { commit(s, false); s.undoStack().breakMerge(); }
    }

    public boolean onKey(EditorSession s, int key) {
        return onKey(s, key, 0);
    }

    public boolean onKey(EditorSession s, int key, int mods) {
        if (!active() || openAssetPicker) return false;
        // Always yield keyboard to EditorCamera navigation (RMB+WASD/Q/E fly, MMB orbit/pan)
        if (EditorCamera.get().isNavigating()) return false;
        boolean shift = (mods & GLFW.GLFW_MOD_SHIFT) != 0;
        boolean ctrl = (mods & GLFW.GLFW_MOD_CONTROL) != 0;
        if (modal != Modal.NONE) {
            return onModalKey(s, key, shift);
        }
        if (ctrl && key == GLFW.GLFW_KEY_B) {
            startFillet(s);
            return true;
        }
        switch (key) {
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> { finish(s); return true; }
            case GLFW.GLFW_KEY_ESCAPE -> { cancel(s); return true; }
            case GLFW.GLFW_KEY_E -> { startExtrude(s); return true; }
            case GLFW.GLFW_KEY_G -> { startMove(s); return true; }
            case GLFW.GLFW_KEY_I -> {
                if (hoverSegBranch >= 0 && hoverSegIdx >= 0 && hoverSegWorld != null) {
                    insertOnHoveredSegment(s, currentWorldTransform(s));
                } else {
                    insertAfterSelected(s);
                }
                return true;
            }
            case GLFW.GLFW_KEY_V -> { cycleHandleType(s); return true; }
            case GLFW.GLFW_KEY_TAB -> {
                if (mode == Mode.DRAW || mode == Mode.EDIT) {
                    mode = mode == Mode.DRAW ? Mode.EDIT : Mode.DRAW;
                    dragging = false;
                    pendingDragIdx = -1;
                    gizmoDragAxis = -1;
                    dragStartHoverWorld = null;
                    s.toast(ToastQueue.Level.INFO, mode == Mode.DRAW ? "Mode: DRAW" : "Mode: EDIT");
                }
                return true;
            }
            // W/A/S/D/Q intentionally NOT consumed so camera flight works seamlessly!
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
                    removeSelectedPoint(s);
                } else {
                    axisLock = axisLock == 0 ? -1 : 0;
                    modalPlaneLock = false;
                }
                return true;
            }
            case GLFW.GLFW_KEY_Y -> { axisLock = axisLock == 1 ? -1 : 1; modalPlaneLock = false; return true; }
            case GLFW.GLFW_KEY_Z -> { axisLock = axisLock == 2 ? -1 : 2; modalPlaneLock = false; return true; }
            case GLFW.GLFW_KEY_DELETE -> {
                if (selectedIdx >= 0 && points.size() > 1) removeSelectedPoint(s);
                return true;
            }
            case GLFW.GLFW_KEY_BACKSPACE -> {
                if (mode == Mode.EDIT && selectedIdx >= 0 && points.size() > 1) {
                    removeSelectedPoint(s);
                } else if (mode != Mode.EDIT && !points.isEmpty()) {
                    points.removeLast();
                    branches.get(activeBranch).syncSizes();
                    selectedIdx = points.size() - 1;
                    if (mode != Mode.CREATE_ASSET) commit(s, false);
                }
                return true;
            }
            case GLFW.GLFW_KEY_C -> {
                closed = !closed;
                saveActiveBranchFlags();
                if (mode != Mode.CREATE_ASSET) commit(s, false);
                return true;
            }
            case GLFW.GLFW_KEY_M -> {
                smooth = !smooth;
                saveActiveBranchFlags();
                if (mode != Mode.CREATE_ASSET) commit(s, false);
                return true;
            }
            case GLFW.GLFW_KEY_R -> {
                BranchState cur = branches.get(activeBranch);
                Collections.reverse(cur.points);
                Collections.reverse(cur.fillets);
                Collections.reverse(cur.handles);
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

    private void removeSelectedPoint(EditorSession s) {
        BranchState cur = branches.get(activeBranch);
        cur.syncSizes();
        if (selectedIdx < 0 || selectedIdx >= cur.points.size() || cur.points.size() <= 1) return;
        cur.points.remove(selectedIdx);
        cur.fillets.remove(selectedIdx);
        cur.handles.remove(selectedIdx);
        selectedIdx = Math.min(selectedIdx, cur.points.size() - 1);
        planeY = worldPt(currentWorldTransform(s), cur.points.get(selectedIdx)).y();
        if (mode != Mode.CREATE_ASSET) { commit(s, false); s.undoStack().breakMerge(); }
    }

    private void cycleHandleType(EditorSession s) {
        if (points.isEmpty() || selectedIdx < 0 || selectedIdx >= points.size()) return;
        BranchState cur = branches.get(activeBranch);
        cur.syncSizes();
        Curve.HandleData prev = cur.handles.get(selectedIdx);
        Curve.HandleType[] types = Curve.HandleType.values();
        Curve.HandleType next = types[(prev.type().ordinal() + 1) % types.length];
        Vec3d inV = prev.in(), outV = prev.out();
        if (next == Curve.HandleType.VECTOR) {
            inV = Vec3d.ZERO;
            outV = Vec3d.ZERO;
        } else if (next == Curve.HandleType.ALIGNED || next == Curve.HandleType.FREE) {
            if (inV.length() < 1e-6 && outV.length() < 1e-6) {
                var resolved = Curve.resolveHandles(cur.points, cur.closed, List.of(new Curve.HandleData(Curve.HandleType.AUTO, Vec3d.ZERO, Vec3d.ZERO)));
                // Compute local Catmull-Rom tangent for selected vertex
                int n = cur.points.size();
                Vec3d pCurr = cur.points.get(selectedIdx);
                Vec3d pPrev = (cur.closed || selectedIdx > 0) ? cur.points.get(Math.floorMod(selectedIdx - 1, n)) : null;
                Vec3d pNext = (cur.closed || selectedIdx < n - 1) ? cur.points.get(Math.floorMod(selectedIdx + 1, n)) : null;
                if (pPrev != null && pNext != null) {
                    Vec3d t = pNext.sub(pPrev).scale(1.0 / 6.0);
                    inV = t.scale(-1.0);
                    outV = t;
                } else if (pNext != null) {
                    outV = pNext.sub(pCurr).scale(1.0 / 3.0);
                    inV = outV.scale(-1.0);
                } else if (pPrev != null) {
                    inV = pPrev.sub(pCurr).scale(1.0 / 3.0);
                    outV = inV.scale(-1.0);
                } else {
                    inV = new Vec3d(-2, 0, 0);
                    outV = new Vec3d(2, 0, 0);
                }
            }
        }
        cur.handles.set(selectedIdx, new Curve.HandleData(next, inV, outV));
        s.toast(ToastQueue.Level.INFO, "Handle type: " + next.name());
        if (mode != Mode.CREATE_ASSET) { commit(s, false); s.undoStack().breakMerge(); }
    }

    private boolean onModalKey(EditorSession s, int key, boolean shift) {
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) { confirmModal(s); return true; }
        if (key == GLFW.GLFW_KEY_ESCAPE) { cancelModal(s); return true; }
        // Double-tap G while in Modal.MOVE switches to Modal.SLIDE (Blender GG vertex slide)
        if (key == GLFW.GLFW_KEY_G && modal == Modal.MOVE) {
            enterSlideFromMove(s);
            return true;
        }
        if (modal == Modal.FILLET && (key == GLFW.GLFW_KEY_EQUAL || key == GLFW.GLFW_KEY_KP_ADD)) {
            int cur = filletSteps <= 0 ? 8 : filletSteps;
            filletSteps = Math.clamp(cur + 1, 2, 64);
            return true;
        }
        if (modal == Modal.FILLET && (key == GLFW.GLFW_KEY_MINUS || key == GLFW.GLFW_KEY_KP_SUBTRACT) && typed.length() == 0) {
            int cur = filletSteps <= 0 ? 8 : filletSteps;
            filletSteps = Math.clamp(cur - 1, 2, 64);
            return true;
        }
        if (modal != Modal.SLIDE && modal != Modal.FILLET && (key == GLFW.GLFW_KEY_X || key == GLFW.GLFW_KEY_Y || key == GLFW.GLFW_KEY_Z)) {
            int ax = key == GLFW.GLFW_KEY_X ? 0 : key == GLFW.GLFW_KEY_Y ? 1 : 2;
            if (axisLock == ax && modalPlaneLock == shift) {
                axisLock = -1;
                modalPlaneLock = false;
            } else {
                axisLock = ax;
                modalPlaneLock = shift;
            }
            modalMoveStartHoverW = null;
            modalMoveStartAxisT = Double.NaN;
            modalMoveStartPlaneW = null;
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
        boolean isOpenEndpoint = !closed && (baseIdx == 0 || baseIdx == points.size() - 1) && vertexDegree(activeBranch, baseIdx) <= 1;

        if (!isOpenEndpoint && points.size() >= 2) {
            // Fork a new branch from this interior/junction vertex!
            BranchState newBranch = new BranchState();
            newBranch.points.add(anchorL);
            newBranch.points.add(anchorL);
            newBranch.syncSizes();
            branches.add(newBranch);
            activeBranch = branches.size() - 1;
            syncActiveBranchRef();
            modalBranch = activeBranch;
            modalForkedBranch = true;
            modalIdx = 1;
            selectedIdx = 1;
            Vec3d dw = new Vec3d(0, 0, 1);
            modalLastDirWorld = dw;
            modalAnchorWorld = worldPt(world, anchorL);
            modalOriginalLocal = anchorL;
            modal = Modal.EXTRUDE;
            axisLock = -1;
            modalPlaneLock = false;
            typed.setLength(0);
            sharedDragRefs = List.of();
            if (ownerId != null && mode != Mode.CREATE_ASSET) dev.vitruvius.editor.mc.LasmCache.shared().beginInteractive(ownerId);
            s.toast(ToastQueue.Level.INFO, "Forked branch " + activeBranch + " from junction vertex");
            return;
        }

        Vec3d prevDirL = new Vec3d(1, 0, 0);
        if (points.size() >= 2) {
            if (!closed && baseIdx == 0) prevDirL = points.get(0).sub(points.get(1));
            else if (baseIdx > 0) prevDirL = points.get(baseIdx).sub(points.get(baseIdx - 1));
        }
        Vec3d dw = localToWorld(world, prevDirL).sub(localToWorld(world, Vec3d.ZERO));
        modalLastDirWorld = dw.length() > 1e-6 ? dw : new Vec3d(1, 0, 0);

        BranchState cur = branches.get(activeBranch);
        if (!closed && points.size() >= 2 && baseIdx == 0) {
            cur.points.add(0, anchorL);
            cur.fillets.add(0, 0.0);
            cur.handles.add(0, Curve.HandleData.VECTOR);
            modalIdx = 0;
        } else {
            modalIdx = baseIdx + 1;
            cur.points.add(modalIdx, anchorL);
            cur.fillets.add(modalIdx, 0.0);
            cur.handles.add(modalIdx, Curve.HandleData.VECTOR);
        }
        selectedIdx = modalIdx;
        modalBranch = activeBranch;
        modalForkedBranch = false;
        modalAnchorWorld = worldPt(world, anchorL);
        modalOriginalLocal = anchorL;
        modal = Modal.EXTRUDE;
        axisLock = -1;
        modalPlaneLock = false;
        typed.setLength(0);
        sharedDragRefs = List.of();
        if (ownerId != null && mode != Mode.CREATE_ASSET) dev.vitruvius.editor.mc.LasmCache.shared().beginInteractive(ownerId);
    }

    private void startMove(EditorSession s) {
        if (points.isEmpty()) return;
        if (selectedIdx < 0 || selectedIdx >= points.size()) selectedIdx = points.size() - 1;
        Transform world = currentWorldTransform(s);
        modalOriginalSelected = selectedIdx;
        modalBranch = activeBranch;
        modalForkedBranch = false;
        modalIdx = selectedIdx;
        modalOriginalLocal = points.get(modalIdx);
        sharedDragRefs = collectSharedVertexRefs(modalOriginalLocal);
        modalAnchorWorld = worldPt(world, modalOriginalLocal);
        modalLastDirWorld = new Vec3d(1, 0, 0);
        modal = Modal.MOVE;
        axisLock = -1;
        modalPlaneLock = false;
        modalMoveStartHoverW = hoverWorldPos;
        modalMoveStartAxisT = Double.NaN;
        modalMoveStartPlaneW = null;
        typed.setLength(0);
        if (ownerId != null && mode != Mode.CREATE_ASSET) dev.vitruvius.editor.mc.LasmCache.shared().beginInteractive(ownerId);
    }

    private void enterSlideFromMove(EditorSession s) {
        if (points.size() < 2 || modalIdx < 0 || modalIdx >= points.size()) return;
        int n = points.size();
        modalSlidePrev = (closed || modalIdx > 0) ? points.get(Math.floorMod(modalIdx - 1, n)) : null;
        modalSlideNext = (closed || modalIdx < n - 1) ? points.get(Math.floorMod(modalIdx + 1, n)) : null;
        modalSlideFactor = 0.0;
        modal = Modal.SLIDE;
        axisLock = -1;
        modalPlaneLock = false;
        typed.setLength(0);
        moveVertexAndShared(sharedDragRefs, modalOriginalLocal);
        s.toast(ToastQueue.Level.INFO, "Slide mode · move cursor or type offset · Enter/LMB apply · Esc/RMB cancel");
    }

    private void startFillet(EditorSession s) {
        if (points.size() < 3) {
            s.toast(ToastQueue.Level.WARN, "Need at least 3 points to fillet a corner");
            return;
        }
        if (selectedIdx < 0 || selectedIdx >= points.size()) selectedIdx = 1;
        boolean interior = closed || (selectedIdx > 0 && selectedIdx < points.size() - 1);
        if (!interior) {
            s.toast(ToastQueue.Level.WARN, "Select an interior vertex to fillet (Ctrl+B)");
            return;
        }
        BranchState cur = branches.get(activeBranch);
        cur.syncSizes();
        modalBranch = activeBranch;
        modalForkedBranch = false;
        modalIdx = selectedIdx;
        modalOriginalSelected = selectedIdx;
        modalOriginalFillet = cur.fillets.get(modalIdx);
        modalAnchorWorld = worldPt(currentWorldTransform(s), cur.points.get(modalIdx));
        modal = Modal.FILLET;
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
        BranchState cur = branches.get(activeBranch);
        cur.syncSizes();
        cur.points.add(idx + 1, inserted);
        cur.fillets.add(idx + 1, 0.0);
        cur.handles.add(idx + 1, Curve.HandleData.VECTOR);
        selectedIdx = idx + 1;
        planeY = worldPt(currentWorldTransform(s), inserted).y();
        if (mode != Mode.CREATE_ASSET) { commit(s, false); s.undoStack().breakMerge(); }
    }

    private void applyTypedToModal(EditorSession s) {
        if (modal == Modal.NONE || modalIdx < 0 || modalIdx >= points.size()) return;
        Double val = parseTypedOffset(typed.toString());
        if (modal == Modal.FILLET) {
            BranchState cur = branches.get(activeBranch);
            cur.syncSizes();
            double r = val == null ? modalOriginalFillet : Math.max(0.0, val);
            cur.fillets.set(modalIdx, r);
            if (mode != Mode.CREATE_ASSET) commit(s, false);
            return;
        }
        if (modal == Modal.SLIDE) {
            if (val == null) {
                modalSlideFactor = 0.0;
                moveVertexAndShared(sharedDragRefs, modalOriginalLocal);
            } else {
                // Numeric distance in blocks along adjacent segment (negative -> prev, positive -> next)
                Vec3d target = val < 0 ? modalSlidePrev : modalSlideNext;
                if (target != null) {
                    double segLen = modalOriginalLocal.distance(target);
                    if (segLen > 1e-6) {
                        double t = Math.clamp(Math.abs(val) / segLen, 0.01, 0.99);
                        modalSlideFactor = val < 0 ? -t : t;
                        moveVertexAndShared(sharedDragRefs, slidePointByFactor(modalSlidePrev, modalOriginalLocal, modalSlideNext, modalSlideFactor));
                    }
                }
            }
            if (mode != Mode.CREATE_ASSET) commit(s, false);
            return;
        }
        Vec3d targetW = val == null ? modalAnchorWorld : applyTypedDistance(modalAnchorWorld, axisLock, modalLastDirWorld, val);
        Transform world = currentWorldTransform(s);
        Vec3d stored = mode == Mode.CREATE_ASSET ? targetW : worldToLocal(world, targetW);
        Vec3d constrained = constrain(modalIdx, stored);
        if (!constrained.equals(points.get(modalIdx))) {
            if (modal == Modal.MOVE && !sharedDragRefs.isEmpty()) moveVertexAndShared(sharedDragRefs, constrained);
            else points.set(modalIdx, constrained);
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
        modalBranch = -1;
        modalForkedBranch = false;
        axisLock = -1;
        modalPlaneLock = false;
        modalMoveStartHoverW = null;
        modalMoveStartAxisT = Double.NaN;
        modalMoveStartPlaneW = null;
        sharedDragRefs = List.of();
        typed.setLength(0);
        if (ownerId != null) dev.vitruvius.editor.mc.LasmCache.shared().endInteractive(ownerId);
        if (mode != Mode.CREATE_ASSET) { commit(s, false); s.undoStack().breakMerge(); }
    }

    private void cancelModal(EditorSession s) {
        if (ownerId != null) dev.vitruvius.editor.mc.LasmCache.shared().endInteractive(ownerId);
        if (modal == Modal.EXTRUDE) {
            if (modalForkedBranch && modalBranch >= 1 && modalBranch < branches.size()) {
                branches.remove(modalBranch);
                activeBranch = 0;
                syncActiveBranchRef();
                selectedIdx = points.isEmpty() ? -1 : Math.clamp(modalOriginalSelected, 0, points.size() - 1);
            } else if (modalIdx >= 0 && modalIdx < points.size()) {
                BranchState cur = branches.get(activeBranch);
                cur.syncSizes();
                cur.points.remove(modalIdx);
                cur.fillets.remove(modalIdx);
                cur.handles.remove(modalIdx);
                selectedIdx = points.isEmpty() ? -1 : Math.clamp(modalOriginalSelected, 0, points.size() - 1);
            }
            if (mode != Mode.CREATE_ASSET) { commit(s, true); s.undoStack().breakMerge(); }
        } else if (modal == Modal.MOVE || modal == Modal.SLIDE) {
            if (!sharedDragRefs.isEmpty()) moveVertexAndShared(sharedDragRefs, modalOriginalLocal);
            else if (modalIdx >= 0 && modalIdx < points.size()) points.set(modalIdx, modalOriginalLocal);
            if (mode != Mode.CREATE_ASSET) { commit(s, true); s.undoStack().breakMerge(); }
        } else if (modal == Modal.FILLET) {
            BranchState cur = branches.get(activeBranch);
            cur.syncSizes();
            if (modalIdx >= 0 && modalIdx < cur.fillets.size()) cur.fillets.set(modalIdx, modalOriginalFillet);
            if (mode != Mode.CREATE_ASSET) { commit(s, true); s.undoStack().breakMerge(); }
        }
        modal = Modal.NONE;
        modalIdx = -1;
        modalBranch = -1;
        modalForkedBranch = false;
        axisLock = -1;
        modalPlaneLock = false;
        modalMoveStartHoverW = null;
        modalMoveStartAxisT = Double.NaN;
        modalMoveStartPlaneW = null;
        sharedDragRefs = List.of();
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
                if (modal == Modal.SLIDE) {
                    Vec3d prevW = modalSlidePrev == null ? null : worldPt(world, modalSlidePrev);
                    Vec3d currW = modalAnchorWorld;
                    Vec3d nextW = modalSlideNext == null ? null : worldPt(world, modalSlideNext);
                    double f = slideFactorFromRay(prevW, currW, nextW, ro, rd);
                    modalSlideFactor = f;
                    Vec3d slidLocal = slidePointByFactor(modalSlidePrev, modalOriginalLocal, modalSlideNext, f);
                    if (!slidLocal.equals(points.get(modalIdx))) {
                        moveVertexAndShared(sharedDragRefs, slidLocal);
                        if (mode != Mode.CREATE_ASSET) commit(s, false);
                    }
                } else if (modal == Modal.FILLET) {
                    Vec3d hitW = intersectAxisPlane(ro, rd, modalAnchorWorld, 1);
                    if (hitW == null) hitW = hoverWorldPos;
                    if (hitW != null) {
                        double r = Math.rint(Math.max(0.0, hitW.distance(modalAnchorWorld)));
                        BranchState cur = branches.get(activeBranch);
                        cur.syncSizes();
                        if (Math.abs(cur.fillets.get(modalIdx) - r) > 1e-6) {
                            cur.fillets.set(modalIdx, r);
                            if (mode != Mode.CREATE_ASSET) commit(s, false);
                        }
                    }
                } else {
                    Vec3d nextW = null;
                    if (modal == Modal.MOVE) {
                        if (axisLock >= 0 && !modalPlaneLock) {
                            double curT = closestAxisParam(ro, rd, modalAnchorWorld, axisLock);
                            if (!Double.isNaN(curT)) {
                                if (Double.isNaN(modalMoveStartAxisT)) modalMoveStartAxisT = curT;
                                nextW = applyAxisDragDelta(modalAnchorWorld, axisLock, modalMoveStartAxisT, curT);
                            }
                        } else if (axisLock >= 0) {
                            Vec3d curPlane = intersectAxisPlane(ro, rd, modalAnchorWorld, axisLock);
                            if (curPlane != null) {
                                if (modalMoveStartPlaneW == null) modalMoveStartPlaneW = curPlane;
                                nextW = applyDeltaDrag(modalAnchorWorld, modalMoveStartPlaneW, curPlane);
                            }
                        } else if (hoverWorldPos != null) {
                            if (modalMoveStartHoverW == null) modalMoveStartHoverW = hoverWorldPos;
                            nextW = applyDeltaDrag(modalAnchorWorld, modalMoveStartHoverW, hoverWorldPos);
                        }
                    } else {
                        if (axisLock >= 0 && !modalPlaneLock) {
                            nextW = closestAxisPoint(ro, rd, modalAnchorWorld, axisLock);
                        } else if (axisLock >= 0) {
                            nextW = intersectAxisPlane(ro, rd, modalAnchorWorld, axisLock);
                        } else {
                            nextW = hoverWorldPos;
                        }
                    }
                    if (nextW != null) {
                        Vec3d delta = nextW.sub(modalAnchorWorld);
                        if (delta.length() > 1e-6) modalLastDirWorld = delta;
                        Vec3d stored = mode == Mode.CREATE_ASSET ? nextW : worldToLocal(world, nextW);
                        Vec3d constrained = constrain(modalIdx, stored);
                        if (!constrained.equals(points.get(modalIdx))) {
                            if (modal == Modal.MOVE && !sharedDragRefs.isEmpty()) moveVertexAndShared(sharedDragRefs, constrained);
                            else points.set(modalIdx, constrained);
                            if (mode != Mode.CREATE_ASSET) commit(s, false);
                        }
                    }
                }
            }
        } else if (dragHandleBranch >= 0 && dragHandleIdx >= 0) {
            double cx = LiskovUiHost.cursorX(), cy = LiskovUiHost.cursorY();
            if (!dragHandleMoved) {
                double sc = LiskovUiHost.scale();
                if (dragThresholdExceeded(pressCursorX, pressCursorY, cx, cy, DRAG_THRESHOLD_PX * sc)) {
                    dragHandleMoved = true;
                    if (ownerId != null && mode != Mode.CREATE_ASSET) dev.vitruvius.editor.mc.LasmCache.shared().beginInteractive(ownerId);
                }
            }
            if (dragHandleMoved) {
                BranchState hb = branches.get(dragHandleBranch);
                hb.syncSizes();
                Vec3d anchorW = worldPt(world, hb.points.get(dragHandleIdx));
                double[] ray = Picking.rayAt(mc, cx, cy);
                Vec3d targetW = axisLock >= 0
                        ? closestAxisPoint(new double[]{ray[0], ray[1], ray[2]}, new double[]{ray[3], ray[4], ray[5]}, anchorW, axisLock)
                        : (hoverWorldPos != null ? hoverWorldPos : intersectAxisPlane(new double[]{ray[0], ray[1], ray[2]}, new double[]{ray[3], ray[4], ray[5]}, anchorW, 1));
                if (targetW != null) {
                    Vec3d deltaW = dragHandleStartTargetW != null ? targetW.sub(dragHandleStartTargetW) : Vec3d.ZERO;
                    Vec3d startTipW = worldPt(world, hb.points.get(dragHandleIdx).add(dragHandleStartRel == null ? Vec3d.ZERO : dragHandleStartRel));
                    Vec3d newTipW = dragHandleStartTargetW != null ? startTipW.add(deltaW) : targetW;
                    Vec3d targetL = mode == Mode.CREATE_ASSET ? newTipW : worldToLocal(world, newTipW);
                    Vec3d rel = targetL.sub(hb.points.get(dragHandleIdx));
                    Curve.HandleData hd = hb.handles.get(dragHandleIdx);
                    Vec3d inV = hd.in(), outV = hd.out();
                    if (dragHandleSide == 0) {
                        inV = rel;
                        if (hd.type() == Curve.HandleType.ALIGNED && rel.length() > 1e-6) {
                            double oppLen = outV.length() > 1e-6 ? outV.length() : rel.length();
                            outV = rel.scale(-oppLen / rel.length());
                        }
                    } else {
                        outV = rel;
                        if (hd.type() == Curve.HandleType.ALIGNED && rel.length() > 1e-6) {
                            double oppLen = inV.length() > 1e-6 ? inV.length() : rel.length();
                            inV = rel.scale(-oppLen / rel.length());
                        }
                    }
                    hb.handles.set(dragHandleIdx, new Curve.HandleData(hd.type(), inV, outV));
                    if (mode != Mode.CREATE_ASSET) commit(s, false);
                }
            }
        } else if (gizmoDragAxis >= 0 && selectedIdx >= 0 && selectedIdx < points.size()) {
            double cx = LiskovUiHost.cursorX(), cy = LiskovUiHost.cursorY();
            if (!gizmoDragMoved) {
                double sc = LiskovUiHost.scale();
                if (dragThresholdExceeded(pressCursorX, pressCursorY, cx, cy, DRAG_THRESHOLD_PX * sc)) {
                    gizmoDragMoved = true;
                    if (ownerId != null && mode != Mode.CREATE_ASSET) dev.vitruvius.editor.mc.LasmCache.shared().beginInteractive(ownerId);
                }
            }
            if (gizmoDragMoved) {
                double[] ray = Picking.rayAt(mc, cx, cy);
                double[] ro = {ray[0], ray[1], ray[2]};
                double[] rd = {ray[3], ray[4], ray[5]};
                Vec3d nextW = null;
                if (gizmoDragAxis == 3) {
                    Vec3d curPlane = intersectAxisPlane(ro, rd, dragAnchorWorld, 1);
                    if (curPlane != null && gizmoDragStartPlane != null) {
                        nextW = applyDeltaDrag(dragAnchorWorld, gizmoDragStartPlane, curPlane);
                    }
                } else {
                    double curT = closestAxisParam(ro, rd, dragAnchorWorld, gizmoDragAxis);
                    if (!Double.isNaN(curT) && !Double.isNaN(gizmoDragStartT)) {
                        nextW = applyAxisDragDelta(dragAnchorWorld, gizmoDragAxis, gizmoDragStartT, curT);
                    }
                }
                if (nextW != null) {
                    Vec3d stored = constrain(selectedIdx, mode == Mode.CREATE_ASSET ? nextW : worldToLocal(world, nextW));
                    if (!stored.equals(points.get(selectedIdx))) {
                        if (!sharedDragRefs.isEmpty()) moveVertexAndShared(sharedDragRefs, stored);
                        else points.set(selectedIdx, stored);
                        planeY = nextW.y();
                        if (mode != Mode.CREATE_ASSET) commit(s, false);
                    }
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
                    Vec3d nextL = constrain(selectedIdx, worldToLocal(world, nextW));
                    if (!nextL.equals(points.get(selectedIdx))) {
                        if (!sharedDragRefs.isEmpty()) moveVertexAndShared(sharedDragRefs, nextL);
                        else points.set(selectedIdx, nextL);
                        planeY = nextW.y();
                        commit(s, false);
                    }
                }
            }
        }

        List<Vec3d> worldPts = new ArrayList<>(points.size());
        for (Vec3d p : points) worldPts.add(worldPt(world, p));

        // Render all branches (tessellating fillets/handles/smooth); dim inactive branches slightly
        for (int bi = 0; bi < branches.size(); bi++) {
            BranchState b = branches.get(bi);
            if (b.points.size() < 2) continue;
            Curve tess = Curve.tessellateBranch(b.toData(), 10);
            List<Vec3d> path = tess.points();
            int segs = tess.closed() && path.size() > 2 ? path.size() : path.size() - 1;
            int col = bi == activeBranch ? argb(COLOR_LINE, 0.95f) : argb(0x7DE8FF, 0.65f);
            float lw = bi == activeBranch ? 2.5f : 1.75f;
            for (int i = 0; i < segs; i++) {
                Vec3d a = worldPt(world, path.get(i)), c = worldPt(world, path.get((i + 1) % path.size()));
                Gizmos.line(center(a), center(c), col, lw).setAlwaysOnTop();
            }
            // Control points for inactive branches
            if (bi != activeBranch) {
                for (Vec3d p : b.points) {
                    Vec3 c = center(worldPt(world, p));
                    double r = 0.2;
                    Gizmos.cuboid(new AABB(c.x - r, c.y - r, c.z - r, c.x + r, c.y + r, c.z + r),
                            GizmoStyle.stroke(argb(0x7DE8FF, 0.7f), 1.5f)).setAlwaysOnTop();
                }
            }
        }

        // Slide rail highlight during Modal.SLIDE
        if (modal == Modal.SLIDE) {
            Vec3 cw = center(modalAnchorWorld);
            int railCol = argb(COLOR_SELECTED, 0.95f);
            if (modalSlidePrev != null) Gizmos.line(center(worldPt(world, modalSlidePrev)), cw, railCol, 4f).setAlwaysOnTop();
            if (modalSlideNext != null) Gizmos.line(cw, center(worldPt(world, modalSlideNext)), railCol, 4f).setAlwaysOnTop();
        }

        // Bezier handle arms & tips for non-VECTOR vertices
        for (int bi = 0; bi < branches.size(); bi++) {
            BranchState b = branches.get(bi);
            b.syncSizes();
            List<Curve.HandleData> resolved = Curve.resolveHandles(b.points, b.closed, b.handles);
            for (int i = 0; i < b.points.size(); i++) {
                Curve.HandleData hd = b.handles.get(i);
                if (hd.type() == Curve.HandleType.VECTOR) continue;
                Curve.HandleData rhd = resolved.get(i);
                Vec3 vW = center(worldPt(world, b.points.get(i)));
                int armCol = hd.type() == Curve.HandleType.FREE ? 0xFF7777 : hd.type() == Curve.HandleType.AUTO ? 0x88FF88 : 0xFF9F43;
                for (int side = 0; side < 2; side++) {
                    Vec3d rel = side == 0 ? rhd.in() : rhd.out();
                    if (rel.length() < 1e-6) continue;
                    Vec3 tipW = center(worldPt(world, b.points.get(i).add(rel)));
                    boolean hot = (bi == hoverHandleBranch && i == hoverHandleIdx && side == hoverHandleSide)
                            || (bi == dragHandleBranch && i == dragHandleIdx && side == dragHandleSide);
                    int col = argb(hot ? COLOR_SELECTED : armCol, 0.95f);
                    Gizmos.line(vW, tipW, col, hot ? 2.5f : 1.5f).setAlwaysOnTop();
                    double hr = hot ? 0.2 : 0.14;
                    Gizmos.cuboid(new AABB(tipW.x - hr, tipW.y - hr, tipW.z - hr, tipW.x + hr, tipW.y + hr, tipW.z + hr),
                            GizmoStyle.strokeAndFill(col, 1.5f, argb(hot ? COLOR_SELECTED : armCol, 0.45f))).setAlwaysOnTop();
                }
            }
        }

        // Live projected segment insert preview marker
        if (modal == Modal.NONE && hoverIdx < 0 && hoverGizmoAxis < 0 && hoverHandleBranch < 0 && hoverSegWorld != null) {
            Vec3 sc = center(hoverSegWorld);
            double r = 0.2;
            Gizmos.cuboid(new AABB(sc.x - r, sc.y - r, sc.z - r, sc.x + r, sc.y + r, sc.z + r),
                    GizmoStyle.strokeAndFill(argb(COLOR_HOVER, 1f), 2f, argb(COLOR_HOVER, 0.4f))).setAlwaysOnTop();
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

    private static double[] displaySize(Minecraft mc) {
        double sw = Math.max(1, mc.getWindow().getScreenWidth());
        double sh = Math.max(1, mc.getWindow().getScreenHeight());
        if (LiskovUiHost.isInitialized()) {
            float dw = ImGui.getIO().getDisplaySizeX();
            float dh = ImGui.getIO().getDisplaySizeY();
            if (dw > 1f && dh > 1f) return new double[]{dw, dh};
        }
        return new double[]{sw, sh};
    }

    private void drawPointLabels(EditorSession s) {
        Minecraft mc = Minecraft.getInstance();
        EditorCamera cam = EditorCamera.get();
        if (mc == null || cam.isNavigating()) return;
        Transform world = currentWorldTransform(s);
        double[] disp = displaySize(mc);
        double w = disp[0], h = disp[1];
        ViewMath.Basis basis = ViewMath.Basis.of(cam.yaw(), cam.pitch());
        Vec3 cp = cam.position();
        double[] c = {cp.x, cp.y, cp.z};
        double fov = Picking.fovDegrees(mc);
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
        double fov = Picking.fovDegrees(mc);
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
        return dev.vitruvius.editor.gizmo.GizmoLayout.of(basis, new double[]{cp.x, cp.y, cp.z}, Picking.fovDegrees(mc), w, h,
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
            String title = modal == Modal.EXTRUDE ? (modalForkedBranch ? "FORK BRANCH" : "EXTRUDE")
                    : modal == Modal.MOVE ? "MOVE"
                    : modal == Modal.SLIDE ? "SLIDE"
                    : modal == Modal.FILLET ? "FILLET"
                    : mode == Mode.CREATE_ASSET ? "CURVE ASSET"
                    : mode == Mode.DRAW ? "DRAW CURVE" : "EDIT CURVE";
            ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(MubTheme.ACCENT));
            ImGui.text(title);
            ImGui.popStyleColor();
            if (modal == Modal.SLIDE && modalIdx >= 0 && modalIdx < points.size()) {
                ImGui.sameLine();
                String readout = typed.length() > 0
                        ? String.format(Locale.ROOT, "Offset %s (Enter/LMB apply · Esc/RMB cancel)", typed)
                        : String.format(Locale.ROOT, "Factor %.2f (type dist · Enter/LMB apply · Esc/RMB cancel)", modalSlideFactor);
                ImGui.text(readout);
                ImGui.end();
                ImGui.popStyleColor(2);
                return;
            }
            if (modal == Modal.FILLET && modalIdx >= 0 && modalIdx < points.size()) {
                BranchState cur = branches.get(activeBranch);
                cur.syncSizes();
                double r = cur.fillets.get(modalIdx);
                ImGui.sameLine();
                String stepsStr = filletSteps <= 0 ? "auto" : String.valueOf(filletSteps);
                String readout = typed.length() > 0
                        ? String.format(Locale.ROOT, "Radius %s · Segs %s (+/- or wheel · Enter/LMB apply · Esc/RMB cancel)", typed, stepsStr)
                        : String.format(Locale.ROOT, "Radius %.1f · Segs %s (type radius · +/- or wheel · Enter)", r, stepsStr);
                ImGui.text(readout);
                ImGui.end();
                ImGui.popStyleColor(2);
                return;
            }
            if (modal != Modal.NONE && modalIdx >= 0 && modalIdx < points.size()) {
                Vec3d curW = worldPt(currentWorldTransform(s), points.get(modalIdx));
                Vec3d d = curW.sub(modalAnchorWorld);
                String lockLabel = axisLock < 0 ? "Free"
                        : modalPlaneLock ? ("Plane " + (axisLock == 0 ? "YZ" : axisLock == 1 ? "XZ" : "XY"))
                        : ("Axis " + "XYZ".charAt(axisLock));
                ImGui.sameLine();
                String readout = typed.length() > 0
                        ? String.format(Locale.ROOT, "%s · %s (Enter/LMB apply · Esc/RMB cancel)", lockLabel, typed)
                        : String.format(Locale.ROOT, "%s · Δ(%.0f, %.0f, %.0f) (GG slide · Shift+XYZ plane · Enter)", lockLabel, d.x(), d.y(), d.z());
                ImGui.text(readout);
                ImGui.end();
                ImGui.popStyleColor(2);
                return;
            }
            ImGui.sameLine();
            String branchInfo = branches.size() > 1 ? String.format(Locale.ROOT, "B%d/%d · ", activeBranch + 1, branches.size()) : "";
            ImGui.textDisabled(String.format(Locale.ROOT, "%s%d pts · %.1f blocks", branchInfo, points.size(), curveLength(points, closed)));
            ImGui.sameLine();
            if (ImGui.smallButton("Extrude (E)")) startExtrude(s);
            ImGui.sameLine();
            if (ImGui.smallButton("Move (G)")) startMove(s);
            ImGui.sameLine();
            if (ImGui.smallButton("Insert (I)")) insertAfterSelected(s);
            ImGui.sameLine();
            if (ImGui.smallButton("Fillet (Ctrl+B)")) startFillet(s);
            ImGui.sameLine();
            if (ImGui.smallButton("Handle (V)")) cycleHandleType(s);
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
                if (ImGui.smallButton(mode == Mode.DRAW ? "Edit Pts (Tab)" : "Draw More (Tab)")) {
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
            s.setAssetControl(assembly, controlKey, Curve.toOverrideJson(buildOverrideData()));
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
        double fov = Picking.fovDegrees(mc);

        // Screen-space gizmo, handle, point & segment hit tests
        hoverIdx = -1;
        hoverBranch = -1;
        hoverMidIdx = -1;
        hoverGizmoAxis = -1;
        hoverSegBranch = -1;
        hoverSegIdx = -1;
        hoverSegWorld = null;
        hoverHandleBranch = -1;
        hoverHandleIdx = -1;
        hoverHandleSide = -1;
        double[] ray = Picking.rayAt(mc, cx, cy);
        double[] ro = {ray[0], ray[1], ray[2]};
        double[] rd = {ray[3], ray[4], ray[5]};
        if (modal == Modal.NONE && !dragging && gizmoDragAxis < 0 && dragHandleBranch < 0 && selectedIdx >= 0 && selectedIdx < points.size()) {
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
        // Bezier handle tip picking
        if (hoverGizmoAxis < 0 && modal == Modal.NONE && !dragging && gizmoDragAxis < 0 && dragHandleBranch < 0) {
            float best = PICK_RADIUS_PX * LiskovUiHost.scale();
            for (int bi = 0; bi < branches.size(); bi++) {
                BranchState b = branches.get(bi);
                b.syncSizes();
                List<Curve.HandleData> resolved = Curve.resolveHandles(b.points, b.closed, b.handles);
                for (int i = 0; i < b.points.size(); i++) {
                    if (b.handles.get(i).type() == Curve.HandleType.VECTOR) continue;
                    Curve.HandleData rhd = resolved.get(i);
                    for (int side = 0; side < 2; side++) {
                        Vec3d rel = side == 0 ? rhd.in() : rhd.out();
                        if (rel.length() < 1e-6) continue;
                        Vec3d tipW = worldPt(world, b.points.get(i).add(rel));
                        double[] p = ViewMath.project(basis, c, fov, w, h, tipW.x() + 0.5, tipW.y() + 0.5, tipW.z() + 0.5);
                        if (p == null) continue;
                        float d = (float) Math.hypot(p[0] - cx, p[1] - cy);
                        if (d < best) {
                            best = d;
                            hoverHandleBranch = bi;
                            hoverHandleIdx = i;
                            hoverHandleSide = side;
                        }
                    }
                }
            }
        }
        if (hoverGizmoAxis < 0 && hoverHandleBranch < 0 && mode == Mode.EDIT && !dragging && gizmoDragAxis < 0) {
            float best = PICK_RADIUS_PX * LiskovUiHost.scale();
            for (int bi = 0; bi < branches.size(); bi++) {
                BranchState b = branches.get(bi);
                for (int i = 0; i < b.points.size(); i++) {
                    Vec3d wp = worldPt(world, b.points.get(i));
                    double[] p = ViewMath.project(basis, c, fov, w, h, wp.x() + 0.5, wp.y() + 0.5, wp.z() + 0.5);
                    if (p == null) continue;
                    float d = (float) Math.hypot(p[0] - cx, p[1] - cy);
                    if (d < best) {
                        best = d;
                        hoverIdx = i;
                        hoverBranch = bi;
                    }
                }
            }
            if (hoverIdx < 0) {
                float bestSeg = PICK_RADIUS_PX * LiskovUiHost.scale();
                for (int bi = 0; bi < branches.size(); bi++) {
                    BranchState b = branches.get(bi);
                    if (b.points.size() < 2) continue;
                    int segs = b.closed && b.points.size() > 2 ? b.points.size() : b.points.size() - 1;
                    for (int i = 0; i < segs; i++) {
                        Vec3d a = worldPt(world, b.points.get(i));
                        Vec3d end = worldPt(world, b.points.get((i + 1) % b.points.size()));
                        SegmentHit hit = closestPointOnSegment(ro, rd, a, end);
                        double[] p = ViewMath.project(basis, c, fov, w, h, hit.point().x() + 0.5, hit.point().y() + 0.5, hit.point().z() + 0.5);
                        if (p == null) continue;
                        float d = (float) Math.hypot(p[0] - cx, p[1] - cy);
                        if (d < bestSeg && hit.t() > 0.03 && hit.t() < 0.97) {
                            bestSeg = d;
                            hoverSegBranch = bi;
                            hoverSegIdx = i;
                            hoverSegT = hit.t();
                            hoverSegWorld = hit.point();
                            hoverMidIdx = i;
                        }
                    }
                }
            }
        }

        // World snap position under cursor
        if (snap == Snap.LEVEL_XZ) {
            hoverWorldPos = intersectPlaneY(ro, rd, planeY);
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
