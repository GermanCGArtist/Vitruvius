package dev.vitruvius.editor.world;

import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.core.AssemblyNode;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.mc.TransformMath;
import dev.vitruvius.editor.ui.ToastQueue;
import dev.vitruvius.editor.view.Ui;
import dev.vitruvius.editor.workbench.*;
import dev.vitruvius.editor.workbench.RouteModel.*;
import static dev.vitruvius.editor.workbench.RouteModel.CHANNEL_STRUCTURE_MODE;
import imgui.ImGui;
import imgui.flag.ImGuiWindowFlags;
import net.minecraft.client.Minecraft;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.util.*;

/**
 * Reusable Blender-style 3D Route Paint tool for any procedural assembly declaring routes & channels.
 * Contains zero asset-specific names: routes and typed channels are discovered dynamically from
 * evaluated {@link Annotations}.
 *
 * <p>One drag stroke produces exactly one undo operation via {@code EditAssemblyAsset} + {@code breakMerge()}.
 */
public final class WorldRoutePaintEditor {
    public enum Tool { PAINT, ERASE, SMOOTH, SAMPLE, FILL_BETWEEN }
    public enum TargetScope { SINGLE, BOTH_DIRECTIONS, GROUP, EXPLICIT_SET }

    private static final int[] MODE_COLORS = {
            0xB0B0B0, // AUTO
            0x5BD66F, // AT_GRADE
            0xC48F52, // EMBANKMENT
            0x4DE8F0, // BRIDGE
            0xFF9F43, // TRENCH
            0x9F7AEA, // LOW_TUNNEL
            0xE05288, // DEEP_TUNNEL
            0xFFB84D, // OPEN_CUTTING
            0xFF7043  // RETAINED_TRENCH
    };

    public boolean active;
    public UUID ownerId;
    public Tool tool = Tool.PAINT;
    public TargetScope targetScope = TargetScope.SINGLE;
    public String selectedRouteId = "";
    public String selectedChannelId = CHANNEL_STRUCTURE_MODE;
    public double targetValue = 3.0; // e.g. BRIDGE for enum channels
    public double radius = 16.0;
    public double strength = 1.0;
    public Falloff falloff = Falloff.HARD;
    public final Set<String> explicitRoutes = new LinkedHashSet<>();

    // Exact numeric entry state
    public float exactStartS = 0f;
    public float exactEndS = 32f;

    // Live hover / pick state
    public String hoverRouteId;
    public double hoverS = -1.0;
    public int hoverDeckY = 0;
    public int cycleIndex = 0;
    public final List<PickCandidate> pickCandidates = new ArrayList<>();

    // Active stroke / two-click fill state
    private boolean stroking;
    private String strokeLockedRouteId;
    private double strokeStartS = -1.0;
    private double strokeCurrentS = -1.0;
    private double fillFirstS = -1.0;
    private String fillFirstRouteId;
    private PaintData strokeBaseData;
    private PaintData previewData;

    public record PickCandidate(String routeId, double s, double screenDist, double depth, Vec3d localPos) {}

    public boolean owningMouse() { return active; }

    public void toggle(EditorSession s, AssemblyNode owner) {
        if (active && owner != null && owner.id().equals(ownerId)) {
            exit();
            return;
        }
        if (owner == null || !owner.isLinked()) return;
        active = true;
        ownerId = owner.id();
        stroking = false;
        strokeLockedRouteId = null;
        fillFirstS = -1.0;
        var routes = discoveredRoutes(s, owner);
        if (!routes.isEmpty() && (selectedRouteId.isEmpty() || routes.stream().noneMatch(r -> r.id().equals(selectedRouteId)))) {
            selectedRouteId = routes.getFirst().id();
        }
        var channels = discoveredChannels(s, owner);
        if (!channels.isEmpty() && channels.stream().noneMatch(c -> c.id().equals(selectedChannelId))) {
            selectedChannelId = channels.getFirst().id();
            falloff = channels.getFirst().defaultFalloff();
        }
        s.toast(ToastQueue.Level.INFO, "Route Paint active · Click/drag on route · Tab cycle crossing · Esc exit");
    }

    public void exit() {
        active = false;
        stroking = false;
        strokeLockedRouteId = null;
        strokeStartS = -1.0;
        strokeCurrentS = -1.0;
        fillFirstS = -1.0;
        fillFirstRouteId = null;
        strokeBaseData = null;
        previewData = null;
    }

    public List<RouteDef> discoveredRoutes(EditorSession s, AssemblyNode owner) {
        var meta = s.linkedMetadata(owner);
        if (meta == null || meta.notes() == null) return List.of();
        return meta.notes().routes;
    }

    public List<ChannelSpec> discoveredChannels(EditorSession s, AssemblyNode owner) {
        var meta = s.linkedMetadata(owner);
        if (meta == null || meta.notes() == null) return List.of();
        return meta.notes().paintChannels;
    }

    public ChannelSpec currentChannel(EditorSession s, AssemblyNode owner) {
        for (var c : discoveredChannels(s, owner)) {
            if (c.id().equals(selectedChannelId)) return c;
        }
        return null;
    }

    public RouteDef findRoute(EditorSession s, AssemblyNode owner, String id) {
        for (var r : discoveredRoutes(s, owner)) {
            if (r.id().equals(id)) return r;
        }
        return null;
    }

    public List<String> resolvedTargetRoutes(EditorSession s, AssemblyNode owner, String primaryId) {
        if (primaryId == null || primaryId.isEmpty()) return List.of();
        var primary = findRoute(s, owner, primaryId);
        if (primary == null) return List.of(primaryId);
        return switch (targetScope) {
            case SINGLE -> List.of(primaryId);
            case BOTH_DIRECTIONS -> {
                var out = new ArrayList<String>();
                out.add(primaryId);
                if (!primary.pairedRouteId().isEmpty()) out.add(primary.pairedRouteId());
                yield out;
            }
            case GROUP -> {
                if (primary.group().isEmpty()) yield List.of(primaryId);
                var out = new ArrayList<String>();
                for (var r : discoveredRoutes(s, owner)) {
                    if (primary.group().equals(r.group())) out.add(r.id());
                }
                yield out;
            }
            case EXPLICIT_SET -> explicitRoutes.isEmpty() ? List.of(primaryId) : List.copyOf(explicitRoutes);
        };
    }

    /** Cycles through overlapping routes at a stacked crossing. */
    public void cycleRouteAtCursor() {
        if (pickCandidates.isEmpty()) return;
        cycleIndex = (cycleIndex + 1) % pickCandidates.size();
        var pick = pickCandidates.get(cycleIndex);
        hoverRouteId = pick.routeId();
        hoverS = pick.s();
        hoverDeckY = (int) Math.round(pick.localPos().y());
        selectedRouteId = pick.routeId();
    }

    /** Applies an exact interval paint edit as a single undoable operation. */
    public void applyExactInterval(EditorSession s, AssemblyNode owner) {
        var route = findRoute(s, owner, selectedRouteId);
        if (route == null) return;
        double lo = Math.min(exactStartS, exactEndS), hi = Math.max(exactStartS, exactEndS);
        var data = RouteModel.fromOverrides(owner.paramOverrides());
        var ch = currentChannel(s, owner);
        var targets = resolvedTargetRoutes(s, owner, selectedRouteId);
        for (var tid : targets) {
            var tr = findRoute(s, owner, tid);
            if (tr == null || data.isLocked(tid)) continue;
            if (tool == Tool.ERASE) {
                data = data.eraseInterval(tr, selectedChannelId, lo, hi);
            } else {
                var a0 = tr.nearestAnchor(lo);
                var a1 = tr.nearestAnchor(hi);
                double val = ch != null ? ch.clamp(targetValue) : targetValue;
                var sp = new PaintSpan(tid, selectedChannelId,
                        a0 == null ? "" : a0.id(), a0 == null ? lo : lo - a0.s(),
                        a1 == null ? "" : a1.id(), a1 == null ? hi : hi - a1.s(),
                        val, strength, ch != null ? ch.defaultFalloff() : falloff);
                data = data.withSpan(sp, lo, hi);
            }
        }
        commitData(s, owner, data);
    }

    public boolean onKey(EditorSession s, int key, int mods) {
        if (!active) return false;
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            if (stroking) {
                // Cancel active stroke without committing
                stroking = false;
                strokeLockedRouteId = null;
                previewData = null;
                return true;
            }
            if (fillFirstS >= 0) {
                fillFirstS = -1.0;
                fillFirstRouteId = null;
                return true;
            }
            exit();
            return true;
        }
        if (key == GLFW.GLFW_KEY_TAB) {
            cycleRouteAtCursor();
            return true;
        }
        if (key == GLFW.GLFW_KEY_LEFT_BRACKET) {
            radius = Math.max(1.0, radius - 2.0);
            return true;
        }
        if (key == GLFW.GLFW_KEY_RIGHT_BRACKET) {
            radius = Math.min(128.0, radius + 2.0);
            return true;
        }
        return false;
    }

    public boolean onMouseButton(EditorSession s, Minecraft mc, int button, int action) {
        if (!active || ownerId == null) return false;
        if (!(s.scene().byId(ownerId) instanceof AssemblyNode owner)) {
            exit();
            return false;
        }
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return false;

        updatePick(s, owner, mc);
        if (action == GLFW.GLFW_PRESS) {
            if (hoverRouteId == null || hoverS < 0) return false;
            var data = RouteModel.fromOverrides(owner.paramOverrides());
            if (data.isLocked(hoverRouteId)) {
                s.toast(ToastQueue.Level.WARN, "Route " + hoverRouteId + " is locked");
                return true;
            }
            if (tool == Tool.SAMPLE) {
                var ch = currentChannel(s, owner);
                var r = findRoute(s, owner, hoverRouteId);
                if (r != null) {
                    targetValue = RouteProfileSolver.sampleChannel(r, ch, data, hoverS, ch != null ? ch.defaultValue() : 0.0);
                    selectedRouteId = hoverRouteId;
                    s.toast(ToastQueue.Level.INFO, String.format(Locale.ROOT, "Sampled %s = %.2f on %s", selectedChannelId, targetValue, hoverRouteId));
                }
                return true;
            }
            if (tool == Tool.FILL_BETWEEN) {
                if (fillFirstS < 0 || !hoverRouteId.equals(fillFirstRouteId)) {
                    fillFirstRouteId = hoverRouteId;
                    fillFirstS = hoverS;
                    selectedRouteId = hoverRouteId;
                    s.toast(ToastQueue.Level.INFO, String.format(Locale.ROOT, "Fill start set at s=%.0f on %s; click end point", fillFirstS, hoverRouteId));
                } else {
                    exactStartS = (float) Math.min(fillFirstS, hoverS);
                    exactEndS = (float) Math.max(fillFirstS, hoverS);
                    selectedRouteId = hoverRouteId;
                    applyExactInterval(s, owner);
                    fillFirstS = -1.0;
                    fillFirstRouteId = null;
                }
                return true;
            }
            // Start locked stroke (one stroke = one undo entry)
            stroking = true;
            strokeLockedRouteId = hoverRouteId;
            selectedRouteId = hoverRouteId;
            strokeStartS = hoverS;
            strokeCurrentS = hoverS;
            strokeBaseData = data;
            previewData = buildStrokeData(s, owner, strokeBaseData, strokeLockedRouteId, strokeStartS, strokeCurrentS);
            return true;
        }
        if (action == GLFW.GLFW_RELEASE && stroking) {
            if (previewData != null && strokeLockedRouteId != null) {
                commitData(s, owner, previewData);
            }
            stroking = false;
            strokeLockedRouteId = null;
            strokeBaseData = null;
            previewData = null;
            return true;
        }
        return false;
    }

    public void tickDrag(EditorSession s, Minecraft mc) {
        if (!active || ownerId == null) return;
        if (!(s.scene().byId(ownerId) instanceof AssemblyNode owner)) return;
        updatePick(s, owner, mc);
        if (stroking && strokeLockedRouteId != null && hoverS >= 0) {
            strokeCurrentS = hoverS;
            previewData = buildStrokeData(s, owner, strokeBaseData, strokeLockedRouteId, strokeStartS, strokeCurrentS);
        }
    }

    private PaintData buildStrokeData(EditorSession s, AssemblyNode owner, PaintData base, String primaryId, double s0, double s1) {
        double lo = Math.max(0.0, Math.min(s0, s1) - radius * 0.5);
        double hi = Math.max(s0, s1) + radius * 0.5;
        var ch = currentChannel(s, owner);
        var data = base;
        for (var tid : resolvedTargetRoutes(s, owner, primaryId)) {
            var route = findRoute(s, owner, tid);
            if (route == null || data.isLocked(tid)) continue;
            double chi = Math.min(route.length(), hi);
            if (tool == Tool.ERASE) {
                data = data.eraseInterval(route, selectedChannelId, lo, chi);
            } else {
                var a0 = route.nearestAnchor(lo);
                var a1 = route.nearestAnchor(chi);
                double val = ch != null ? ch.clamp(targetValue) : targetValue;
                if (tool == Tool.SMOOTH) {
                    double cur = RouteProfileSolver.sampleChannel(route, ch, data, (lo + chi) * 0.5, val);
                    val = cur * 0.5 + (ch != null ? ch.defaultValue() : 0.0) * 0.5;
                }
                Falloff f = ch != null && ch.kind() == ChannelKind.ENUM ? Falloff.HARD : falloff;
                double feather = f == Falloff.HARD ? 0.0 : Math.min(radius * 0.5, (chi - lo) * 0.4);
                var sp = new PaintSpan(UUID.randomUUID().toString(), tid, selectedChannelId,
                        a0 == null ? "" : a0.id(), a0 == null ? lo : lo - a0.s(),
                        a1 == null ? "" : a1.id(), a1 == null ? chi : chi - a1.s(),
                        val, strength, f, feather, feather, 0, "");
                data = data.withSpan(sp, lo, chi);
            }
        }
        return data;
    }

    private void commitData(EditorSession s, AssemblyNode owner, PaintData data) {
        s.undoStack().breakMerge();
        s.setAssetControl(owner, RouteModel.OVERRIDE_KEY, RouteModel.toJson(data));
        s.undoStack().breakMerge();
    }

    private void updatePick(EditorSession s, AssemblyNode owner, Minecraft mc) {
        pickCandidates.clear();
        var hitBlock = s.raycastBlockAtCursor(true);
        if (hitBlock == null) {
            hoverRouteId = null;
            hoverS = -1.0;
            return;
        }
        Transform w = s.scene().worldTransform(owner);
        Vec3i localHit = TransformMath.inverse(w).apply(hitBlock.pos());
        double lx = localHit.x(), ly = localHit.y(), lz = localHit.z();
        var paint = RouteModel.fromOverrides(owner.paramOverrides());

        for (var r : discoveredRoutes(s, owner)) {
            if (!paint.isVisible(r.id())) continue;
            if (r.polyline().size() < 2) continue;
            double bestDist2 = Double.MAX_VALUE;
            double bestS = 0.0;
            Vec3d bestPt = r.polyline().getFirst();
            double run = 0.0;
            for (int i = 1; i < r.polyline().size(); i++) {
                Vec3d a = r.polyline().get(i - 1), b = r.polyline().get(i);
                double segLen = a.distance(b);
                if (segLen < 1e-6) continue;
                Vec3d ab = b.sub(a);
                double t = Math.clamp(((lx - a.x()) * ab.x() + (ly - a.y()) * ab.y() + (lz - a.z()) * ab.z()) / (segLen * segLen), 0.0, 1.0);
                Vec3d p = a.add(ab.scale(t));
                double d2 = (lx - p.x()) * (lx - p.x()) + (ly - p.y()) * (ly - p.y()) + (lz - p.z()) * (lz - p.z());
                if (d2 < bestDist2) {
                    bestDist2 = d2;
                    bestS = run + t * segLen;
                    bestPt = p;
                }
                run += segLen;
            }
            if (bestDist2 <= 28.0 * 28.0) {
                pickCandidates.add(new PickCandidate(r.id(), bestS, Math.sqrt(bestDist2), Math.abs(ly - bestPt.y()), bestPt));
            }
        }
        pickCandidates.sort(Comparator.comparingDouble(PickCandidate::screenDist).thenComparingDouble(PickCandidate::depth));
        if (pickCandidates.isEmpty()) {
            hoverRouteId = null;
            hoverS = -1.0;
            return;
        }
        if (stroking && strokeLockedRouteId != null) {
            for (var c : pickCandidates) {
                if (c.routeId().equals(strokeLockedRouteId)) {
                    hoverRouteId = c.routeId();
                    hoverS = c.s();
                    hoverDeckY = (int) Math.round(c.localPos().y());
                    return;
                }
            }
        }
        int idx = Math.clamp(cycleIndex, 0, pickCandidates.size() - 1);
        var chosen = pickCandidates.get(idx);
        hoverRouteId = chosen.routeId();
        hoverS = chosen.s();
        hoverDeckY = (int) Math.round(chosen.localPos().y());
    }

    public void renderGizmos(EditorSession s, Minecraft mc) {
        if (!active || ownerId == null) return;
        if (!(s.scene().byId(ownerId) instanceof AssemblyNode owner)) return;
        Transform w = s.scene().worldTransform(owner);
        var paint = previewData != null ? previewData : RouteModel.fromOverrides(owner.paramOverrides());
        var routes = discoveredRoutes(s, owner);

        for (var r : routes) {
            if (!paint.isVisible(r.id())) continue;
            boolean sel = r.id().equals(selectedRouteId);
            int baseRgb = sel ? 0xFFE066 : (r.id().equals(hoverRouteId) ? 0x4DE8F0 : 0x8FC7FF);
            var poly = r.polyline();
            for (int i = 1; i < poly.size(); i++) {
                Vec3i a = w.apply(poly.get(i - 1).toVec3i());
                Vec3i b = w.apply(poly.get(i).toVec3i());
                Gizmos.line(new Vec3(a.x() + 0.5, a.y() + 1.2, a.z() + 0.5),
                        new Vec3(b.x() + 0.5, b.y() + 1.2, b.z() + 0.5),
                        (0xCC << 24) | baseRgb, sel ? 2.5f : 1.5f).setAlwaysOnTop();
            }
            // Draw painted spans on this route for selected channel
            for (var sp : paint.spans(r.id(), selectedChannelId)) {
                double lo = r.resolveDistance(sp.startAnchor(), sp.startOffset());
                double hi = r.resolveDistance(sp.endAnchor(), sp.endOffset());
                if (lo > hi) { double t = lo; lo = hi; hi = t; }
                int cIdx = Math.clamp((int) Math.rint(sp.value()), 0, MODE_COLORS.length - 1);
                int rgb = selectedChannelId.equals(CHANNEL_STRUCTURE_MODE) ? MODE_COLORS[cIdx] : 0x5BD66F;
                Vec3i p0 = w.apply(r.positionAt(lo).toVec3i());
                Vec3i p1 = w.apply(r.positionAt(hi).toVec3i());
                Gizmos.line(new Vec3(p0.x() + 0.5, p0.y() + 1.8, p0.z() + 0.5),
                        new Vec3(p1.x() + 0.5, p1.y() + 1.8, p1.z() + 0.5),
                        (0xEE << 24) | rgb, 4.0f).setAlwaysOnTop();
            }
        }

        // Draw snapped brush interval preview at cursor
        if (hoverRouteId != null && hoverS >= 0) {
            var r = findRoute(s, owner, stroking && strokeLockedRouteId != null ? strokeLockedRouteId : hoverRouteId);
            if (r != null) {
                double lo = stroking ? Math.max(0, Math.min(strokeStartS, strokeCurrentS) - radius * 0.5) : Math.max(0, hoverS - radius * 0.5);
                double hi = stroking ? Math.min(r.length(), Math.max(strokeStartS, strokeCurrentS) + radius * 0.5) : Math.min(r.length(), hoverS + radius * 0.5);
                Vec3i p0 = w.apply(r.positionAt(lo).toVec3i());
                Vec3i p1 = w.apply(r.positionAt(hi).toVec3i());
                int rgb = tool == Tool.ERASE ? 0xFF5555 : 0xFFE066;
                Gizmos.cuboid(new AABB(
                        Math.min(p0.x(), p1.x()), Math.min(p0.y(), p1.y()), Math.min(p0.z(), p1.z()),
                        Math.max(p0.x(), p1.x()) + 1, Math.max(p0.y(), p1.y()) + 3, Math.max(p0.z(), p1.z()) + 1
                ).inflate(0.25), GizmoStyle.strokeAndFill((0xFF << 24) | rgb, 2.5f, (0x33 << 24) | rgb)).setAlwaysOnTop();
            }
        }
    }

    public void drawHud(EditorSession s) {
        if (!active || ownerId == null) return;
        if (!(s.scene().byId(ownerId) instanceof AssemblyNode owner)) return;
        int flags = ImGuiWindowFlags.AlwaysAutoResize | ImGuiWindowFlags.NoFocusOnAppearing;
        ImGui.setNextWindowPos(16, 80, imgui.flag.ImGuiCond.FirstUseEver);
        if (!ImGui.begin("Route Paint##vit_rp", flags)) {
            ImGui.end();
            return;
        }
        var routes = discoveredRoutes(s, owner);
        var channels = discoveredChannels(s, owner);
        var data = RouteModel.fromOverrides(owner.paramOverrides());

        // Tool buttons
        for (var t : Tool.values()) {
            boolean sel = tool == t;
            if (sel) ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, Ui.c(0x4DE8F0));
            if (ImGui.smallButton(t.name())) tool = t;
            if (sel) ImGui.popStyleColor();
            if (t != Tool.FILL_BETWEEN) ImGui.sameLine();
        }
        ImGui.separator();

        // Route & scope
        if (ImGui.beginCombo("Route", selectedRouteId.isEmpty() ? "(none)" : selectedRouteId)) {
            for (var r : routes) {
                String tag = (data.isLocked(r.id()) ? " [L]" : "") + (data.isHidden(r.id()) ? " [H]" : "");
                if (ImGui.selectable(r.label() + tag, r.id().equals(selectedRouteId))) selectedRouteId = r.id();
            }
            ImGui.endCombo();
        }
        if (ImGui.beginCombo("Target", targetScope.name())) {
            for (var sc : TargetScope.values()) {
                if (ImGui.selectable(sc.name(), sc == targetScope)) targetScope = sc;
            }
            ImGui.endCombo();
        }
        // Lock / Hide / Isolate / Invert / Clear
        boolean locked = data.isLocked(selectedRouteId);
        if (ImGui.smallButton(locked ? "Unlock" : "Lock")) commitData(s, owner, data.withLock(selectedRouteId, !locked));
        ImGui.sameLine();
        boolean hidden = data.isHidden(selectedRouteId);
        if (ImGui.smallButton(hidden ? "Show" : "Hide")) commitData(s, owner, data.withHidden(selectedRouteId, !hidden));
        ImGui.sameLine();
        boolean iso = selectedRouteId.equals(data.isolatedRoute());
        if (ImGui.smallButton(iso ? "Unisolate" : "Isolate")) commitData(s, owner, data.withIsolated(iso ? null : selectedRouteId));
        ImGui.sameLine();
        if (ImGui.smallButton("Clear Ch")) commitData(s, owner, data.clearChannel(selectedRouteId, selectedChannelId));
        var curCh = currentChannel(s, owner);
        if (curCh != null && curCh.kind() == ChannelKind.MASK) {
            ImGui.sameLine();
            if (ImGui.smallButton("Invert")) {
                var r = findRoute(s, owner, selectedRouteId);
                if (r != null) commitData(s, owner, data.invertMask(r, selectedChannelId));
            }
        }

        // Channel selector & brush values
        if (ImGui.beginCombo("Channel", curCh != null ? curCh.name() : selectedChannelId)) {
            for (var c : channels) {
                if (ImGui.selectable(c.name() + " (" + c.kind() + ")", c.id().equals(selectedChannelId))) {
                    selectedChannelId = c.id();
                    falloff = c.defaultFalloff();
                    targetValue = c.defaultValue();
                }
            }
            ImGui.endCombo();
        }
        if (curCh != null && curCh.kind() == ChannelKind.ENUM && !curCh.enumValues().isEmpty()) {
            int idx = Math.clamp((int) Math.rint(targetValue), 0, curCh.enumValues().size() - 1);
            if (ImGui.beginCombo("Value", curCh.enumValues().get(idx))) {
                for (int i = 0; i < curCh.enumValues().size(); i++) {
                    if (ImGui.selectable(curCh.enumValues().get(i), i == idx)) targetValue = i;
                }
                ImGui.endCombo();
            }
        } else {
            float[] vb = {(float) targetValue};
            float lo = curCh != null ? (float) curCh.min() : -16f;
            float hi = curCh != null ? (float) curCh.max() : 16f;
            if (ImGui.sliderFloat("Value", vb, lo, hi)) targetValue = vb[0];
        }
        float[] rb = {(float) radius};
        if (ImGui.sliderFloat("Radius (m)", rb, 1f, 128f)) radius = rb[0];
        float[] sb = {(float) strength};
        if (ImGui.sliderFloat("Strength", sb, 0.05f, 1f)) strength = sb[0];
        if (ImGui.beginCombo("Falloff", falloff.name())) {
            for (var f : Falloff.values()) if (ImGui.selectable(f.name(), f == falloff)) falloff = f;
            ImGui.endCombo();
        }

        // Exact numeric interval input
        ImGui.separator();
        float[] se = {exactStartS, exactEndS};
        if (ImGui.dragFloat2("Start/End (s)", se, 1f, 0f, 1000f)) {
            exactStartS = se[0];
            exactEndS = se[1];
        }
        if (ImGui.smallButton("Apply Interval")) applyExactInterval(s, owner);
        ImGui.sameLine();
        if (ImGui.smallButton("Cycle Crossing (Tab)")) cycleRouteAtCursor();

        // Hover readout
        ImGui.separator();
        if (hoverRouteId != null && hoverS >= 0) {
            int wy = s.scene().worldTransform(owner).pos().y() + hoverDeckY;
            ImGui.text(String.format(Locale.ROOT, "%s @ s=%.1f · local Y=%d (world Y=%d)", hoverRouteId, hoverS, hoverDeckY, wy));
            if (data.useWorldFallback() && data.fallbackWorldY() != null) {
                int localFb = TerrainProfile.worldToLocalY(data.fallbackWorldY(), s.scene().worldTransform(owner).pos().y());
                ImGui.textDisabled(String.format(Locale.ROOT, "Fallback surface: world Y%d (local %d) · cover=%d",
                        data.fallbackWorldY(), localFb, localFb - hoverDeckY));
            }
            if (!pickCandidates.isEmpty() && pickCandidates.size() > 1) {
                ImGui.textDisabled(pickCandidates.size() + " overlapping routes (Tab to cycle)");
            }
        } else {
            ImGui.textDisabled("Hover a route centerline to inspect");
        }
        if (!data.topologyWarnings().isEmpty()) {
            Ui.colored(0xFF9F43, data.topologyWarnings().size() + " topology warning(s) — reassign manually");
        }
        if (ImGui.smallButton("Exit Paint (Esc)")) exit();
        ImGui.end();
    }
}
