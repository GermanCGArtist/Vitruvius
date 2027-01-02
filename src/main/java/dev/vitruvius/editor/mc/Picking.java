package dev.vitruvius.editor.mc;

import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.cam.EditorCamera;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.pick.PickMath;
import dev.vitruvius.editor.pick.ViewMath;
import dev.vitruvius.editor.pick.WorldBoxes;
import dev.vitruvius.scene.LiveScene;
import dev.vitruvius.schematic.BlockPaletteGrid;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.UUID;

/**
 * Picking in the world (EDITOR-2.0 section 6): turns a click on the viewport into the owner it means.
 * <ol>
 *   <li>A ray under the cursor is cast against Litematica's schematic world; the hit block maps to the owners whose
 *       boxes contain it, the one in front (front order) wins.</li>
 *   <li>Without a block hit the nearest owner box along the ray wins.</li>
 *   <li>Alt cycles through every owner along the ray.</li>
 * </ol>
 * Left click selects, Shift toggles, Alt cycles; a double click frames. Clicks over an ImGui window never get here
 * (the input layer checks that). The maths is in {@link PickMath} and {@link ViewMath}.
 */
public final class Picking {
    private static final double MAX_DIST = PickMath.MIN_PICK_DIST;
    private static final double CLICK_MAX_MOVE_PX = 5.0;
    private static final long DOUBLE_CLICK_NANOS = 350_000_000L;

    private static boolean leftDown;
    private static double pressX, pressY;
    private static long lastClickNanos;
    private static UUID lastClickOwner;
    private static UUID hover;

    private Picking() {}

    /** What is under the cursor right now (for the hover outline), or null. */
    public static UUID hover() {
        return hover;
    }

    public static void clearHover() {
        hover = null;
    }

    // ------------------------------------------------------------------ ray

    /** Actual rendered vertical FOV in degrees (includes dynamic/fly/sprint FOV), falling back to the option. */
    public static double fovDegrees(Minecraft mc) {
        if (mc != null && mc.gameRenderer != null && mc.gameRenderer.mainCamera() != null) {
            float actual = mc.gameRenderer.mainCamera().getFov();
            if (Float.isFinite(actual) && actual > 1f && actual < 179f) return actual;
        }
        return mc != null && mc.options != null ? mc.options.fov().get() : 70.0;
    }

    /** The world ray under a window position (screen coordinates): {origin xyz, direction xyz}. */
    public static double[] rayAt(Minecraft mc, double sx, double sy) {
        EditorCamera cam = EditorCamera.get();
        Vec3 p = cam.position();
        ViewMath.Basis b = ViewMath.Basis.of(cam.yaw(), cam.pitch());
        double w = Math.max(1, mc.getWindow().getScreenWidth()), h = Math.max(1, mc.getWindow().getScreenHeight());
        double[] d = ViewMath.ray(b, fovDegrees(mc), w, h, sx, sy);
        double[] o = ViewMath.rayOrigin(b, new double[] {p.x, p.y, p.z}, w, h, sx, sy);
        if (ViewMath.ortho()) {                       // start well behind the view plane, so nothing near it is missed
            o = new double[] {o[0] - d[0] * MAX_DIST * 0.5, o[1] - d[1] * MAX_DIST * 0.5, o[2] - d[2] * MAX_DIST * 0.5};
        }
        return new double[] {o[0], o[1], o[2], d[0], d[1], d[2]};
    }

    /** A composed schematic voxel hit together with the exact owning node UUID of that voxel. */
    public record SurfaceHit(BlockHitResult hit, UUID ownerId) {}

    /**
     * First composed schematic voxel along the ray, returning both the {@link BlockHitResult} and its owning node ID.
     * Placement can query all visible surfaces while selection can disregard voxels belonging to inactive projects.
     */
    public static SurfaceHit schematicSurfaceHit(Vec3 from, Vec3 to, boolean foregroundOnly) {
        return schematicSurfaceHit(from, to, foregroundOnly, null);
    }

    /**
     * First composed schematic voxel along the ray belonging to {@code allowedOwners} (when non-null), so pick-locked
     * or out-of-scope foreground voxels never block clicks on pickable objects behind them.
     */
    public static SurfaceHit schematicSurfaceHit(Vec3 from, Vec3 to, boolean foregroundOnly, java.util.Set<UUID> allowedOwners) {
        LiveScene live = LiveScene.shared();
        if (!live.isRenderingEnabled() || live.populatedSections().isEmpty()) return null;
        return BlockGetter.traverseBlocks(from, to, live, (scene, pos) -> {
            int x = pos.getX(), y = pos.getY(), z = pos.getZ();
            if (foregroundOnly && scene.dimmedAt(x, y, z)) return null;
            if (BlockPaletteGrid.isAir(scene.blockStateAt(x, y, z))) return null;
            UUID ownerId = scene.ownerIdAt(x, y, z);
            if (allowedOwners != null && ownerId != null && !allowedOwners.contains(ownerId)) return null;
            BlockHitResult hit = Shapes.block().clip(from, to, pos);
            if (hit == null) return null;
            return new SurfaceHit(hit, ownerId);
        }, scene -> null);
    }

    /**
     * First composed schematic voxel along the ray. Placement can query all visible surfaces while selection can
     * disregard voxels belonging to inactive projects.
     */
    public static BlockHitResult schematicSurface(Vec3 from, Vec3 to, boolean foregroundOnly) {
        SurfaceHit s = schematicSurfaceHit(from, to, foregroundOnly);
        return s == null ? null : s.hit();
    }

    /** The owner under a window position, plus the cycle order for Alt. {@code null} when nothing is there. */
    public record Result(UUID owner, List<UUID> cycle) {}

    public static Result pickAt(EditorSession s, Minecraft mc, double sx, double sy) {
        WorldBoxes wb = s.boxes();
        List<PickMath.Candidate> all = wb.candidates().stream().filter(c -> s.inViewportScope(c.id())).toList();
        if (all.isEmpty()) return new Result(null, List.of());
        double[] ray = rayAt(mc, sx, sy);
        double[] o = {ray[0], ray[1], ray[2]}, d = {ray[3], ray[4], ray[5]};
        double maxDist = PickMath.maxPickDistance(all, o);
        double[] span = PickMath.raySpan(all, o, d, maxDist);
        if (span == null) return new Result(null, List.of());
        java.util.Set<UUID> allowed = new java.util.HashSet<>(all.size() * 2);
        for (PickMath.Candidate c : all) allowed.add(c.id());
        // Traverse voxels only within the entry/exit interval of candidate boxes so long rays stay fast.
        double t0 = Math.max(0.0, span[0] - 0.5);
        double t1 = Math.min(maxDist, span[1] + 0.5);
        Vec3 from = new Vec3(o[0] + d[0] * t0, o[1] + d[1] * t0, o[2] + d[2] * t0);
        Vec3 to = new Vec3(o[0] + d[0] * t1, o[1] + d[1] * t1, o[2] + d[2] * t1);
        SurfaceHit surface = schematicSurfaceHit(from, to, true, allowed);
        var hit = surface == null ? null : surface.hit().getBlockPos();
        Vec3i block = hit == null ? null : new Vec3i(hit.getX(), hit.getY(), hit.getZ());
        UUID owner = surface == null ? null : surface.ownerId();
        UUID primary = PickMath.choose(all, block, owner, o, d, maxDist);
        if (primary == null) return new Result(null, List.of());
        return new Result(primary, PickMath.cycleOrder(primary, PickMath.along(all, o, d, maxDist)));
    }

    // ------------------------------------------------------------------ events (from EditorInputLayer)

    private static double[] cursor(Minecraft mc) {
        return new double[] {dev.liskov.ui.host.LiskovUiHost.cursorX(), dev.liskov.ui.host.LiskovUiHost.cursorY()};
    }

    /** A left press on the viewport (not on an ImGui window). */
    public static void onLeftPress(Minecraft mc) {
        double[] c = cursor(mc);
        pressX = c[0];
        pressY = c[1];
        leftDown = true;
    }

    /** Forgets a press that another tool took over (a box select that grew out of it). */
    public static void cancelPress() {
        leftDown = false;
    }

    /** The left button went up: a click (little movement) selects. {@code mods}: GLFW modifier bits. */
    public static void onLeftRelease(Minecraft mc, int mods) {
        if (!leftDown) return;
        leftDown = false;
        double[] c = cursor(mc);
        if (Math.hypot(c[0] - pressX, c[1] - pressY) >= CLICK_MAX_MOVE_PX) return;     // a drag: box select comes later
        EditorSession s = EditorSession.get();
        if (s == null) return;
        boolean shift = (mods & GLFW.GLFW_MOD_SHIFT) != 0, alt = (mods & GLFW.GLFW_MOD_ALT) != 0;
        Result r = pickAt(s, mc, c[0], c[1]);
        if (r.owner() == null) {
            if (!shift) s.selection.clear();
            return;
        }
        UUID target = r.owner();
        if (alt) {
            Node active = s.selection.active() == null ? null : s.scene().byId(s.selection.active());
            UUID current = active == null ? null : s.scene().ownerOf(active).id();
            target = PickMath.cycle(r.cycle(), current);
        }
        long now = System.nanoTime();
        boolean doubleClick = target.equals(lastClickOwner) && now - lastClickNanos < DOUBLE_CLICK_NANOS && !shift && !alt;
        lastClickOwner = target;
        lastClickNanos = now;
        if (shift) s.selection.toggle(target);
        else s.selection.set(target);
        Node n = s.scene().byId(target);
        if (n != null && s.selection.isSelected(target)) {
            s.tree.reveal(n);
            s.scrollToRow = target;
        }
        if (doubleClick) s.actions.run("frame");
    }

    /** A right click (from {@link EditorCamera#consumeRightClick()}): selects what is under it. Returns true on an object. */
    public static boolean onRightClick(Minecraft mc, double sx, double sy) {
        EditorSession s = EditorSession.get();
        if (s == null) return false;
        Result r = pickAt(s, mc, sx, sy);
        if (r.owner() == null) return false;
        if (!s.selection.isSelected(r.owner())) {
            s.selection.set(r.owner());
            Node n = s.scene().byId(r.owner());
            if (n != null) s.tree.reveal(n);
            s.scrollToRow = r.owner();
        }
        return true;
    }

    /** Updates the hover outline from the cursor (call every few frames while no gesture runs). */
    public static void updateHover(Minecraft mc, boolean overUi) {
        EditorSession s = EditorSession.get();
        EditorCamera cam = EditorCamera.get();
        if (s == null || overUi || cam.isNavigating() || leftDown) {
            hover = null;
            return;
        }
        double[] c = cursor(mc);
        hover = pickAt(s, mc, c[0], c[1]).owner();
    }
}
