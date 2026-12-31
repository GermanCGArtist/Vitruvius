package dev.vitruvius.editor.pick;

import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.FrontOrder;
import dev.vitruvius.editor.core.Vec3i;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Picking rules (EDITOR-2.0 section 6) without Minecraft: which owner a click means. A hit block of the schematic
 * world maps to the owners whose boxes contain it, the one in front wins; without a block hit the nearest box along
 * the ray wins. Alt cycles through every owner along the ray.
 */
public final class PickMath {
    /** Minimum dynamic pick distance (blocks). Scales up further for large scenes or distant cameras. */
    public static final double MIN_PICK_DIST = 2048.0;

    private PickMath() {}

    /** Something that can be picked: an owner (object or top-level assembly) with its front number and world boxes. */
    public record Candidate(UUID id, int front, List<Box> boxes) {
        public Candidate {
            boxes = List.copyOf(boxes);
        }
    }

    /**
     * Dynamic maximum pick distance based on the union bounds of {@code candidates} and the camera {@code origin}.
     * Guarantees large infrastructure assets and far-away camera orbits remain pickable.
     */
    public static double maxPickDistance(List<Candidate> candidates, double[] origin) {
        if (candidates == null || candidates.isEmpty()) return MIN_PICK_DIST;
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        for (Candidate c : candidates) {
            for (Box b : c.boxes()) {
                minX = Math.min(minX, b.min().x());
                minY = Math.min(minY, b.min().y());
                minZ = Math.min(minZ, b.min().z());
                maxX = Math.max(maxX, b.maxExclusive().x());
                maxY = Math.max(maxY, b.maxExclusive().y());
                maxZ = Math.max(maxZ, b.maxExclusive().z());
            }
        }
        if (minX > maxX) return MIN_PICK_DIST;
        double dx = maxX - minX, dy = maxY - minY, dz = maxZ - minZ;
        double sceneRadius = 0.5 * Math.sqrt(dx * dx + dy * dy + dz * dz);
        double dist = Math.max(MIN_PICK_DIST, sceneRadius * 4.0);
        if (origin != null && origin.length >= 3) {
            double cx = (minX + maxX) * 0.5, cy = (minY + maxY) * 0.5, cz = (minZ + maxZ) * 0.5;
            double ox = origin[0] - cx, oy = origin[1] - cy, oz = origin[2] - cz;
            double camDist = Math.sqrt(ox * ox + oy * oy + oz * oz);
            dist = Math.max(dist, camDist + sceneRadius * 2.0);
        }
        return dist;
    }

    /**
     * Entry and exit distances {@code {tmin, tmax}} along the ray for {@code b} clamped to {@code [0, maxDist]},
     * or {@code null} when the ray misses. {@code tmin == 0} indicates the ray origin starts inside {@code b}.
     */
    public static double[] rayBoxInterval(double[] o, double[] d, Box b, double maxDist) {
        double tmin = 0, tmax = maxDist;
        double[] lo = {b.min().x(), b.min().y(), b.min().z()};
        double[] hi = {b.maxExclusive().x(), b.maxExclusive().y(), b.maxExclusive().z()};
        for (int a = 0; a < 3; a++) {
            if (Math.abs(d[a]) < 1e-12) {
                if (o[a] < lo[a] || o[a] > hi[a]) return null;
            } else {
                double t1 = (lo[a] - o[a]) / d[a], t2 = (hi[a] - o[a]) / d[a];
                if (t1 > t2) {
                    double t = t1;
                    t1 = t2;
                    t2 = t;
                }
                tmin = Math.max(tmin, t1);
                tmax = Math.min(tmax, t2);
                if (tmin > tmax) return null;
            }
        }
        return new double[] {tmin, tmax};
    }

    /**
     * Combined {@code {minEntry, maxExit}} distance interval across all candidate boxes intersected by the ray
     * within {@code [0, maxDist]}, or {@code null} when the ray misses every candidate box.
     */
    public static double[] raySpan(List<Candidate> all, double[] o, double[] d, double maxDist) {
        double minT = Double.POSITIVE_INFINITY, maxT = Double.NEGATIVE_INFINITY;
        for (Candidate c : all) {
            for (Box b : c.boxes()) {
                double[] iv = rayBoxInterval(o, d, b, maxDist);
                if (iv == null) continue;
                minT = Math.min(minT, iv[0]);
                maxT = Math.max(maxT, iv[1]);
            }
        }
        return minT <= maxT ? new double[] {minT, maxT} : null;
    }

    /** The distance along the ray at which it enters {@code b}, or NaN when it misses (0 when it starts inside). */
    public static double rayBox(double[] o, double[] d, Box b, double maxDist) {
        double[] iv = rayBoxInterval(o, d, b, maxDist);
        return iv == null ? Double.NaN : iv[0];
    }

    private record Hit(Candidate c, double t, boolean inside) {}

    private static Hit nearestHit(double[] o, double[] d, Candidate c, double maxDist) {
        double bestExt = Double.NaN;
        boolean inside = false;
        for (Box b : c.boxes()) {
            double t = rayBox(o, d, b, maxDist);
            if (Double.isNaN(t)) continue;
            if (t == 0.0) {
                inside = true;
            } else if (Double.isNaN(bestExt) || t < bestExt) {
                bestExt = t;
            }
        }
        if (!Double.isNaN(bestExt)) return new Hit(c, bestExt, false);
        return inside ? new Hit(c, 0.0, true) : null;
    }

    /**
     * The owner a click means, or null. {@code hitBlock} is the block the ray hit in the schematic world (null when
     * it hit nothing or there is no schematic world).
     */
    public static UUID choose(List<Candidate> all, Vec3i hitBlock, double[] origin, double[] dir, double maxDist) {
        return choose(all, hitBlock, null, origin, dir, maxDist);
    }

    /**
     * The owner a click means, or null. When {@code hitOwner} is non-null and present in {@code all}, that exact
     * owning node wins regardless of overlapping AABBs or front order. Otherwise falls back to AABB containment for
     * {@code hitBlock} (when {@code hitOwner} is null), and finally to the nearest exterior box along the ray
     * (ignoring boxes the camera is already inside unless no closer surface is hit).
     */
    public static UUID choose(List<Candidate> all, Vec3i hitBlock, UUID hitOwner, double[] origin, double[] dir, double maxDist) {
        if (hitOwner != null) {
            for (Candidate c : all) {
                if (c.id().equals(hitOwner)) return hitOwner;
            }
        }
        if (hitBlock != null && hitOwner == null) {
            Candidate best = null;
            for (Candidate c : all) {
                boolean in = false;
                for (Box b : c.boxes()) if (b.contains(hitBlock)) in = true;
                if (in && (best == null || FrontOrder.compare(c.front(), c.id(), best.front(), best.id()) < 0)) best = c;
            }
            if (best != null) return best.id();
        }
        List<UUID> along = along(all, origin, dir, maxDist);
        return along.isEmpty() ? null : along.get(0);
    }

    /**
     * Every owner whose box the ray crosses: exterior hits nearest-first, then boxes containing the camera origin
     * (ties: front order).
     */
    public static List<UUID> along(List<Candidate> all, double[] origin, double[] dir, double maxDist) {
        List<Hit> hits = new ArrayList<>();
        for (Candidate c : all) {
            Hit h = nearestHit(origin, dir, c, maxDist);
            if (h != null) hits.add(h);
        }
        hits.sort(Comparator.comparing(Hit::inside)
                .thenComparingDouble(Hit::t)
                .thenComparing((a, b) -> FrontOrder.compare(a.c().front(), a.c().id(), b.c().front(), b.c().id())));
        List<UUID> out = new ArrayList<>();
        for (Hit h : hits) out.add(h.c().id());
        return out;
    }

    /** The cycle order for Alt: the primary pick first, then the rest along the ray. */
    public static List<UUID> cycleOrder(UUID primary, List<UUID> along) {
        List<UUID> out = new ArrayList<>();
        if (primary != null) out.add(primary);
        for (UUID id : along) if (!id.equals(primary)) out.add(id);
        return out;
    }

    /** The next owner after {@code current} in {@code order} (wraps); the first when current is not in it. */
    public static UUID cycle(List<UUID> order, UUID current) {
        if (order.isEmpty()) return null;
        int i = current == null ? -1 : order.indexOf(current);
        return order.get((i + 1) % order.size());
    }
}
