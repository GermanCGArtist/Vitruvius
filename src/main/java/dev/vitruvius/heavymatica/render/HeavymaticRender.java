package dev.vitruvius.heavymatica.render;

import dev.vitruvius.heavymatica.core.Box3i;
import dev.vitruvius.heavymatica.core.HeavymaticRegion;
import dev.vitruvius.heavymatica.place.HeavymaticPlacement;
import dev.vitruvius.heavymatica.place.PlacementStore;
import dev.vitruvius.heavymatica.render.cutaway.CutawayMask;
import dev.vitruvius.heavymatica.ui.ProxySync;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Registers terrain cutaway, hazard highlights, export progress HUD, and provides unified wireframe/hazard
 * gizmo emission to {@link dev.vitruvius.render.VitruviusWorldRenderer}.
 */
public final class HeavymaticRender {
    private record Key(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, int argb, boolean fill) {}
    private record Entry(AABB aabb, GizmoStyle style, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {}

    private static volatile boolean stale = true;
    private static volatile boolean showOutlines = true;
    private static final List<Runnable> OUTLINE_LISTENERS = new CopyOnWriteArrayList<>();
    private static Entry[] entries = new Entry[0];
    private static boolean initialized;

    private HeavymaticRender() {}

    public static void init() {
        if (initialized) return;
        initialized = true;
        PlacementStore.addListener(HeavymaticRender::markStale);
        HazardHighlighter.init();
        CutawayMask.init();
        ExportProgressHud.init();
    }

    public static void markStale() {
        stale = true;
    }

    public static boolean showOutlines() {
        return showOutlines;
    }

    public static void setShowOutlines(boolean show) {
        if (showOutlines == show) return;
        showOutlines = show;
        for (Runnable r : OUTLINE_LISTENERS) {
            try {
                r.run();
            } catch (RuntimeException ignored) {
            }
        }
    }

    public static boolean toggleOutlines() {
        boolean next = !showOutlines;
        setShowOutlines(next);
        return next;
    }

    public static void addOutlineListener(Runnable r) {
        if (r != null) OUTLINE_LISTENERS.add(r);
    }

    /** Argb for a region: its own color, or the role default when unset. Always opaque. */
    public static int colorOf(HeavymaticRegion r) {
        int c = r.color() != 0 ? r.color() : r.role().defaultColor();
        return c | 0xFF000000;
    }

    public static boolean hasGizmos() {
        if (showOutlines) {
            if (stale) rebuild();
            if (entries.length > 0) return true;
        }
        return HazardHighlighter.hasBoxes();
    }

    private static void rebuild() {
        stale = false;
        List<Entry> list = new ArrayList<>();
        Set<Key> seen = new HashSet<>();
        Map<Integer, GizmoStyle> styles = new HashMap<>();

        for (HeavymaticPlacement p : PlacementStore.renderables()) {
            if (!p.enabled() || !p.cutaway().showsWireframe()) continue;
            for (HeavymaticRegion r : p.spec().regions()) {
                if (!p.isRegionVisible(r.name())) continue;
                int argb = colorOf(r);
                GizmoStyle style = styles.computeIfAbsent(argb, c -> GizmoStyle.stroke(c, 2.0f));
                for (Box3i b : p.worldBoxes(r.name())) {
                    addBox(list, seen, b, argb, false, style);
                }
            }
        }

        for (ProxySync.WireBox wb : ProxySync.arrayCopyWireframes()) {
            int argb = wb.argb() | 0xFF000000;
            GizmoStyle style = wb.fill()
                    ? styles.computeIfAbsent(argb ^ 0x01000000, c -> GizmoStyle.strokeAndFill(argb, 2.0f, (argb & 0x00FFFFFF) | 0x0F000000))
                    : styles.computeIfAbsent(argb, c -> GizmoStyle.stroke(c, 2.0f));
            addBox(list, seen, wb.box(), argb, wb.fill(), style);
        }

        entries = list.toArray(new Entry[0]);
    }

    private static void addBox(List<Entry> list, Set<Key> seen, Box3i b, int argb, boolean fill, GizmoStyle style) {
        if (!seen.add(new Key(b.minX(), b.minY(), b.minZ(), b.maxX(), b.maxY(), b.maxZ(), argb, fill))) return;
        list.add(new Entry(
                new AABB(b.minX(), b.minY(), b.minZ(), b.maxX() + 1, b.maxY() + 1, b.maxZ() + 1).inflate(0.002),
                style, b.minX(), b.minY(), b.minZ(), b.maxX() + 1, b.maxY() + 1, b.maxZ() + 1));
    }

    /** Emits wireframe and hazard gizmos inside an active {@code collectPerFrameRenderThreadGizmos()} scope. */
    public static void renderGizmos(Vec3 camPos, Frustum frustum, double maxDistSq) {
        if (showOutlines) {
            if (stale) rebuild();
            Entry[] es = entries;
            if (es.length > 0 && camPos != null) {
                double px = camPos.x, py = camPos.y, pz = camPos.z;
                for (Entry e : es) {
                    double dx = px < e.minX ? e.minX - px : Math.max(0, px - e.maxX);
                    double dy = py < e.minY ? e.minY - py : Math.max(0, py - e.maxY);
                    double dz = pz < e.minZ ? e.minZ - pz : Math.max(0, pz - e.maxZ);
                    if (dx * dx + dy * dy + dz * dz > maxDistSq) continue;
                    if (frustum != null && !frustum.isVisible(e.aabb)) continue;
                    Gizmos.cuboid(e.aabb, e.style);
                }
            }
        }
        HazardHighlighter.renderIntoGizmos(frustum);
    }
}
