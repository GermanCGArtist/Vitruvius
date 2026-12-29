package dev.vitruvius.editor.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonPrimitive;
import dev.liskov.ui.host.LiskovUiHost;
import dev.liskov.ui.theme.MubTheme;
import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.cam.EditorCamera;
import dev.vitruvius.editor.core.AssemblyNode;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.mc.LasmCache;
import dev.vitruvius.editor.mc.Picking;
import dev.vitruvius.editor.pick.ViewMath;
import dev.vitruvius.editor.workbench.Diagnostic;
import dev.vitruvius.editor.workbench.Guide;
import dev.vitruvius.editor.workbench.Handle;
import dev.vitruvius.editor.workbench.HandleMapping;
import dev.vitruvius.editor.workbench.Vec3d;
import imgui.ImDrawList;
import imgui.ImGui;
import net.minecraft.client.Minecraft;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Renders and drags HDA-declared guides, diagnostic findings, and interactive handles directly
 * inside the F6 Minecraft viewport for the active selected linked {@link AssemblyNode}.
 * Only handles bound directly to exposed root inputs are interactive.
 */
public final class WorldHandleEditor {
    public boolean enabled = true;
    private static UUID overlayOwner;
    private static dev.vitruvius.editor.workbench.InspectionOverlayData overlayData;
    private static boolean showChanged, showBroken, showClearance, showLight;

    public static void setInspectionOverlay(UUID owner, dev.vitruvius.editor.workbench.InspectionOverlayData data,
                                            boolean changed, boolean broken, boolean clearance, boolean light) {
        overlayOwner = owner;
        overlayData = data;
        showChanged = changed;
        showBroken = broken;
        showClearance = clearance;
        showLight = light;
    }

    private record ActiveHandle(Handle handle, String controlId, boolean isVector, Vec3d worldPos, Vec3d worldAxis) {}

    private List<ActiveHandle> visible = List.of();
    private UUID visibleFor;
    private int hoverIndex = -1;
    private int dragIndex = -1;
    private double dragStartValue;
    private Vec3d dragStartWorld;
    private Vec3d dragAnchorWorld;
    private Vec3d dragAxisWorld;
    private String dragText = "";

    public boolean owningMouse() { return dragIndex >= 0; }

    public void renderGizmos(EditorSession s, Minecraft mc) {
        if (!enabled || s.curveEdit.active() || s.boxEdit.active() || s.gizmo.owningMouse()) {
            visible = List.of();
            visibleFor = null;
            return;
        }
        UUID active = s.selection.active();
        if (active == null || !(s.scene().byId(active) instanceof AssemblyNode a) || !a.isLinked()) {
            visible = List.of();
            visibleFor = null;
            return;
        }
        for (dev.vitruvius.editor.core.Node n=a; n!=null; n=n.parent()) {
            if (n.hidden()) {
                visible = List.of();
                visibleFor = null;
                return;
            }
        }
        var camera = mc.gameRenderer.mainCamera().position();
        LasmCache.Metadata meta = s.linkedMetadata(a);
        if (meta == null || meta.notes() == null || meta.notes().isEmpty()) {
            visible = List.of();
            visibleFor = null;
            return;
        }
        Transform world = s.scene().worldTransform(a);

        // Guides
        for (Guide g : meta.notes().guides) {
            if (g.points().isEmpty()) continue;
            int col = argb(g.color(), (float) Math.clamp(g.opacity(), 0.2, 1.0));
            if (g.points().size() >= 2 && (g.kind() == Guide.Kind.LINE || g.kind() == Guide.Kind.ARROW || g.kind() == Guide.Kind.DIMENSION)) {
                int segs = g.closed() && g.points().size() > 2 ? g.points().size() : g.points().size() - 1;
                float width = (float) Math.clamp(g.width(), 1.0, 4.0);
                for (int i = 0; i < segs; i++) {
                    Vec3d p0 = WorldCurveEditor.localToWorld(world, g.frame().point(g.points().get(i)));
                    Vec3d p1 = WorldCurveEditor.localToWorld(world, g.frame().point(g.points().get((i + 1) % g.points().size())));
                    Vec3 fromPoint = center(p0), b = center(p1);
                    Gizmos.line(fromPoint, b, col, width).setAlwaysOnTop();
                    if (g.kind() == Guide.Kind.ARROW) {
                        double len = fromPoint.distanceTo(b);
                        if (len >= 0.75 && (i == segs - 1 || (g.size() > 0 && i % Math.max(1, (int) Math.round(g.size())) == 0))) {
                            Vec3 dir = b.subtract(fromPoint).scale(1.0 / len);
                            Vec3 ref = Math.abs(dir.y) > 0.9 ? new Vec3(1, 0, 0) : new Vec3(0, 1, 0);
                            Vec3 side = dir.cross(ref).normalize().scale(0.32);
                            Vec3 back = b.subtract(dir.scale(0.45));
                            Gizmos.line(b, back.add(side), col, width).setAlwaysOnTop();
                            Gizmos.line(b, back.subtract(side), col, width).setAlwaysOnTop();
                        }
                    }
                }
            } else if (g.kind() == Guide.Kind.BOX && g.points().size() >= 2) {
                Vec3d p0 = WorldCurveEditor.localToWorld(world, g.frame().point(g.points().get(0)));
                Vec3d p1 = WorldCurveEditor.localToWorld(world, g.frame().point(g.points().get(1)));
                AABB box = new AABB(
                        Math.min(p0.x(), p1.x()), Math.min(p0.y(), p1.y()), Math.min(p0.z(), p1.z()),
                        Math.max(p0.x(), p1.x()) + 1, Math.max(p0.y(), p1.y()) + 1, Math.max(p0.z(), p1.z()) + 1);
                Gizmos.cuboid(box, GizmoStyle.stroke(col, (float) Math.clamp(g.width(), 1.0, 4.0))).setAlwaysOnTop();
            } else {
                Vec3d p0 = WorldCurveEditor.localToWorld(world, g.frame().point(g.points().getFirst()));
                Vec3 c = center(p0);
                if (camera.distanceToSqr(c)>48*48) continue;
                double r = Math.max(0.2, g.size() * 0.5);
                Gizmos.cuboid(new AABB(c.x - r, c.y - r, c.z - r, c.x + r, c.y + r, c.z + r),
                        GizmoStyle.stroke(col, 1.5f)).setAlwaysOnTop();
            }
        }

        // Diagnostics (warnings/errors)
        for (Diagnostic d : meta.notes().diagnostics) {
            if (d.positions().isEmpty()) continue;
            int rgb = switch (d.severity()) {
                case ERROR -> 0xF04E4E;
                case WARNING -> 0xFFB020;
                case INFO -> 0x7DE8FF;
            };
            int col = argb(rgb, 0.9f);
            for (var p : d.positions()) {
                Vec3d wp = WorldCurveEditor.localToWorld(world, p);
                if (camera.distanceToSqr(center(wp))>48*48) continue;
                AABB b = new AABB(wp.x(), wp.y(), wp.z(), wp.x() + 1, wp.y() + 1, wp.z() + 1);
                Gizmos.cuboid(b, GizmoStyle.stroke(col, 2f)).setAlwaysOnTop();
            }
        }

        // Optional inspection overlay cells
        if (overlayData != null && a.id().equals(overlayOwner)) {
            if (showChanged) drawCellSet(overlayData.changedAdded(), world, camera, 0x4DF0A0);
            if (showChanged) drawCellSet(overlayData.changedModified(), world, camera, 0xFFE066);
            if (showBroken) drawCellSet(overlayData.brokenBoundaries(), world, camera, 0xF04E4E);
            if (showClearance) drawCellSet(overlayData.clearanceViolations(), world, camera, 0xFF9F43);
            if (showLight) drawCellSet(overlayData.darkCells(), world, camera, 0x9F7AEA);
        }

        // Interactive handles bound to root controls
        List<ActiveHandle> list = new ArrayList<>();
        for (Handle h : meta.notes().handles) {
            if (!h.visible || !h.enabled || h.bindings.isEmpty()) continue;
            if (h.kind != Handle.Kind.AXIS && h.kind != Handle.Kind.POSITION
                    && h.kind != Handle.Kind.RADIUS && h.kind != Handle.Kind.TOGGLE) continue;
            Handle.Binding primary = h.bindings.getFirst();
            String controlId = extractRootControlId(primary.path());
            if (controlId == null) continue;
            Vec3d wp = WorldCurveEditor.localToWorld(world, h.worldPosition());
            if (dragIndex<0 && camera.distanceToSqr(center(wp))>48*48) continue;
            Vec3d rawAxis = rotateDir(world, h.worldAxis());
            Vec3d wa = rawAxis.length() > 1e-6 ? rawAxis.normalize() : new Vec3d(1, 0, 0);
            list.add(new ActiveHandle(h, controlId, h.kind == Handle.Kind.POSITION, wp, wa));
        }
        visible = list;
        visibleFor = a.id();
        if (dragIndex < 0) updateHover(mc);
        else updateDrag(s, mc, a, world);

        for (int i = 0; i < visible.size(); i++) {
            ActiveHandle ah = visible.get(i);
            Handle h = ah.handle();
            int rgb = i == dragIndex ? h.activeColor : i == hoverIndex ? h.hoverColor : h.color;
            int col = argb(rgb, (float) Math.clamp(h.opacity, 0.25, 1.0));
            Vec3 c = center(ah.worldPos());
            if (h.kind == Handle.Kind.AXIS || h.kind == Handle.Kind.RADIUS) {
                Vec3 tip = c.add(ah.worldAxis().x() * 1.4, ah.worldAxis().y() * 1.4, ah.worldAxis().z() * 1.4);
                Gizmos.line(c, tip, col, i == dragIndex || i == hoverIndex ? 3f : 2f).setAlwaysOnTop();
                Gizmos.cuboid(new AABB(tip.x - 0.2, tip.y - 0.2, tip.z - 0.2, tip.x + 0.2, tip.y + 0.2, tip.z + 0.2),
                        GizmoStyle.strokeAndFill(col, 2f, argb(rgb, 0.45f))).setAlwaysOnTop();
            } else {
                double r = i == dragIndex || i == hoverIndex ? 0.34 : 0.26;
                Gizmos.cuboid(new AABB(c.x - r, c.y - r, c.z - r, c.x + r, c.y + r, c.z + r),
                        GizmoStyle.strokeAndFill(col, 2f, argb(rgb, 0.35f))).setAlwaysOnTop();
            }
        }
    }

    public boolean onMouseButton(EditorSession s, Minecraft mc, int button, int action) {
        if (!enabled || visible.isEmpty() || visibleFor == null) return false;
        if (action == GLFW.GLFW_RELEASE && button == GLFW.GLFW_MOUSE_BUTTON_LEFT && dragIndex >= 0) {
            dragIndex = -1;
            dragText = "";
            if (s.scene().byId(visibleFor) instanceof AssemblyNode released && released.isLinked()) {
                java.nio.file.Path target = s.linkTarget(released, null);
                if (target != null) LasmCache.shared().setDragging(target, released, false);
            }
            s.undoStack().breakMerge();
            return true;
        }
        if (action != GLFW.GLFW_PRESS || button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return false;
        updateHover(mc);
        if (hoverIndex < 0 || hoverIndex >= visible.size()) return false;
        if (!(s.scene().byId(visibleFor) instanceof AssemblyNode a) || !a.isLinked()) return false;

        ActiveHandle ah = visible.get(hoverIndex);
        if (ah.handle().kind == Handle.Kind.TOGGLE) {
            var cur = a.paramOverrides().get(ah.controlId());
            double val = cur != null && cur.isJsonPrimitive() && cur.getAsJsonPrimitive().isNumber() ? cur.getAsDouble() : 0;
            s.setAssetControl(a, ah.controlId(), new JsonPrimitive(val == 0 ? 1 : 0));
            return true;
        }
        dragIndex = hoverIndex;
        java.nio.file.Path target = s.linkTarget(a, null);
        if (target != null) LasmCache.shared().setDragging(target, a, true);
        dragAnchorWorld = ah.worldPos();
        dragAxisWorld = ah.worldAxis();
        var cur = a.paramOverrides().get(ah.controlId());
        if (ah.isVector()) {
            dragStartWorld = ah.worldPos();
        } else {
            dragStartValue = cur != null && cur.isJsonPrimitive() && cur.getAsJsonPrimitive().isNumber() ? cur.getAsDouble() : 0;
        }
        return true;
    }

    public void drawLabels() {
        if (!enabled || visible.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        EditorCamera cam = EditorCamera.get();
        if (mc == null || cam.isNavigating()) return;
        int idx = dragIndex >= 0 ? dragIndex : hoverIndex;
        if (idx < 0 || idx >= visible.size()) return;
        ActiveHandle ah = visible.get(idx);
        double w = Math.max(1, mc.getWindow().getScreenWidth()), h = Math.max(1, mc.getWindow().getScreenHeight());
        ViewMath.Basis basis = ViewMath.Basis.of(cam.yaw(), cam.pitch());
        Vec3 cp = cam.position();
        double[] p = ViewMath.project(basis, new double[]{cp.x, cp.y, cp.z}, mc.options.fov().get(), w, h,
                ah.worldPos().x() + 0.5, ah.worldPos().y() + 1.0, ah.worldPos().z() + 0.5);
        if (p == null) return;
        String text = (ah.handle().label.isBlank() ? ah.handle().id : ah.handle().label)
                + (dragIndex >= 0 && !dragText.isEmpty() ? ": " + dragText : "");
        float sc = LiskovUiHost.scale();
        ImDrawList dl = ImGui.getBackgroundDrawList();
        MubTheme.push(MubTheme.monoS());
        float tw = ImGui.calcTextSizeX(text) + 12 * sc, th = ImGui.getFontSize() + 6 * sc;
        float x = (float) p[0] - tw * 0.5f, y = (float) p[1] - th - 6 * sc;
        dl.addRectFilled(x, y, x + tw, y + th, MubTheme.u32(0x14161a, 0.9f), 2 * sc);
        dl.addText(x + 6 * sc, y + 3 * sc, MubTheme.u32(dragIndex >= 0 ? ah.handle().activeColor : ah.handle().hoverColor), text);
        ImGui.popFont();
    }

    private void updateHover(Minecraft mc) {
        hoverIndex = -1;
        if (visible.isEmpty()) return;
        double cx = LiskovUiHost.cursorX(), cy = LiskovUiHost.cursorY();
        EditorCamera cam = EditorCamera.get();
        double w = Math.max(1, mc.getWindow().getScreenWidth()), h = Math.max(1, mc.getWindow().getScreenHeight());
        ViewMath.Basis basis = ViewMath.Basis.of(cam.yaw(), cam.pitch());
        Vec3 cp = cam.position();
        double[] c = {cp.x, cp.y, cp.z};
        double fov = mc.options.fov().get();
        float best = 20f * LiskovUiHost.scale();
        for (int i = 0; i < visible.size(); i++) {
            ActiveHandle ah = visible.get(i);
            Vec3d target = ah.handle().kind == Handle.Kind.AXIS || ah.handle().kind == Handle.Kind.RADIUS
                    ? ah.worldPos().add(ah.worldAxis().scale(1.4)) : ah.worldPos();
            double[] proj = ViewMath.project(basis, c, fov, w, h, target.x() + 0.5, target.y() + 0.5, target.z() + 0.5);
            if (proj == null) continue;
            float d = (float) Math.hypot(proj[0] - cx, proj[1] - cy);
            if (d < best) { best = d; hoverIndex = i; }
        }
    }

    private void updateDrag(EditorSession s, Minecraft mc, AssemblyNode a, Transform world) {
        if (dragIndex < 0 || dragIndex >= visible.size()) { dragIndex = -1; return; }
        ActiveHandle ah = visible.get(dragIndex);
        Handle h = ah.handle();
        double[] ray = Picking.rayAt(mc, LiskovUiHost.cursorX(), LiskovUiHost.cursorY());
        Vec3d ro = new Vec3d(ray[0], ray[1], ray[2]);
        Vec3d rd = new Vec3d(ray[3], ray[4], ray[5]).normalize();
        if (ah.isVector()) {
            var hit = s.raycastBlockAtCursor(false);
            if (hit != null) {
                Vec3d local = WorldCurveEditor.worldToLocal(world, Vec3d.of(hit.pos().add(hit.normal())));
                JsonArray arr = new JsonArray();
                arr.add(local.x()); arr.add(local.y()); arr.add(local.z());
                s.setAssetControl(a, ah.controlId(), arr);
                dragText = String.format(Locale.ROOT, "%.0f, %.0f, %.0f", local.x(), local.y(), local.z());
            }
            return;
        }
        // Closest point on handle axis ray through block center to mouse ray
        Vec3d w0 = ro.sub(handleAnchorCenter(dragAnchorWorld));
        double b = rd.dot(dragAxisWorld);
        double denom = 1 - b * b;
        if (Math.abs(denom) < 1e-6) return;
        double d = rd.dot(w0), e = dragAxisWorld.dot(w0);
        double t = (e - b * d) / denom;
        double snap = h.snap > 0 ? h.snap : 1;
        HandleMapping mapping = h.bindings.getFirst().mapping();
        double next = mapping.apply(dragStartValue, t * h.sensitivity, snap);
        if (h.minimum != null) next = Math.max(h.minimum, next);
        if (h.maximum != null) next = Math.min(h.maximum, next);
        dragText = String.format(Locale.ROOT, "%.2f", next);
        s.setAssetControl(a, ah.controlId(), new JsonPrimitive(next));
    }

    /** Extracts a root-level input node ID from a handle binding path like {@code <uuid>/value}. */
    static String extractRootControlId(String path) {
        if (path == null || path.isBlank() || path.startsWith("..")) return null;
        String[] parts = path.split("/");
        if (parts.length != 2) return null;
        return parts[1].equals("value") ? parts[0] : null;
    }

    private static Vec3d rotateDir(Transform world, Vec3d d) {
        double rx = d.x(), rz = d.z();
        if (world.mirror() == dev.vitruvius.editor.core.Mirror.FRONT_BACK) rx = -rx;
        else if (world.mirror() == dev.vitruvius.editor.core.Mirror.LEFT_RIGHT) rz = -rz;
        return switch (world.rot()) {
            case CW_90 -> new Vec3d(-rz, d.y(), rx);
            case CW_180 -> new Vec3d(-rx, d.y(), -rz);
            case CCW_90 -> new Vec3d(rz, d.y(), -rx);
            default -> new Vec3d(rx, d.y(), rz);
        };
    }

    /** Center of the handle block where axis handles are rendered and dragged. */
    static Vec3d handleAnchorCenter(Vec3d blockPos) {
        return new Vec3d(blockPos.x() + 0.5, blockPos.y() + 0.5, blockPos.z() + 0.5);
    }

    private static void drawCellSet(java.util.Set<dev.vitruvius.editor.core.Vec3i> cells, Transform world, Vec3 camera, int rgb) {
        int col = argb(rgb, 0.75f);
        int drawn = 0;
        for (var cell : cells) {
            if (++drawn > 512) break;
            Vec3d wp = WorldCurveEditor.localToWorld(world, Vec3d.of(cell));
            if (camera.distanceToSqr(center(wp)) > 64 * 64) continue;
            AABB b = new AABB(wp.x(), wp.y(), wp.z(), wp.x() + 1, wp.y() + 1, wp.z() + 1);
            Gizmos.cuboid(b, GizmoStyle.stroke(col, 1.5f)).setAlwaysOnTop();
        }
    }

    private static Vec3 center(Vec3d p) { return new Vec3(p.x() + 0.5, p.y() + 0.5, p.z() + 0.5); }
    private static int argb(int rgb, float alpha) { return (Math.round(alpha * 255f) << 24) | (rgb & 0xFFFFFF); }
}
