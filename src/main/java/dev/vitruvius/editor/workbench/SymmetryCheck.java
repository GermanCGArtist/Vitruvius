package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Vec3i;
import java.util.*;
import java.util.function.UnaryOperator;

/**
 * Pure symmetry verifier for evaluated {@link GraphEvaluator.Geometry}: computes the bounding-box center in
 * block-index space and checks mirror or 4-way rotational symmetry across a plane or pivot.
 */
public final class SymmetryCheck {
    public static final int MAX_MISMATCHES = 256;

    public enum Axis {
        X("X"),
        Y("Y"),
        Z("Z"),
        XZ("XZ"),
        ROTATE_4("4-way");

        public final String label;

        Axis(String label) {
            this.label = label;
        }
    }

    public record Mismatch(Vec3i position, Vec3i mirrorPosition, String actualState, String expectedState) {}

    public record Result(Axis axis, Vec3d pivot, List<Mismatch> mismatches, int totalMismatches, int checkedBlocks) {
        public boolean symmetric() {
            return totalMismatches == 0;
        }
    }

    private SymmetryCheck() {}

    /**
     * Bounding-box center in block-index coordinates: {@code (min + maxExclusive - 1) / 2.0}.
     * Odd widths (e.g. {@code 0..30}) produce integers ({@code 15.0}); even widths ({@code 0..31})
     * produce half-integers ({@code 15.5}).
     */
    public static Vec3d boundsCenter(GraphEvaluator.Geometry g) {
        if (g == null || (g.blocks.isEmpty() && g.regions.isEmpty())) return Vec3d.ZERO;
        Box b = g.bounds();
        return new Vec3d(
                (b.min().x() + b.maxExclusive().x() - 1) * 0.5,
                (b.min().y() + b.maxExclusive().y() - 1) * 0.5,
                (b.min().z() + b.maxExclusive().z() - 1) * 0.5);
    }

    public static Result check(GraphEvaluator.Geometry g, Axis axis) {
        return check(g, axis, boundsCenter(g), null);
    }

    public static Result check(GraphEvaluator.Geometry g, Axis axis, Vec3d pivot) {
        return check(g, axis, pivot, null);
    }

    public static Result check(GraphEvaluator.Geometry g, Axis axis, Vec3d pivot, GraphEvaluator.Sources sources) {
        Objects.requireNonNull(axis, "axis");
        Vec3d piv = pivot != null ? pivot : boundsCenter(g);
        if (g == null || g.blocks.isEmpty()) return new Result(axis, piv, List.of(), 0, 0);

        List<Vec3i> sorted = new ArrayList<>(g.blocks.keySet());
        sorted.sort(Comparator.comparingInt(Vec3i::y).thenComparingInt(Vec3i::z).thenComparingInt(Vec3i::x));

        List<Mismatch> mismatches = new ArrayList<>();
        int[] total = {0};

        switch (axis) {
            case X, Y, Z -> checkPlane(g, sorted, axis == Axis.X ? 0 : axis == Axis.Y ? 1 : 2, piv, sources, mismatches, total);
            case XZ -> checkMirrorXZ(g, sorted, piv, sources, mismatches, total);
            case ROTATE_4 -> checkRotate4(g, sorted, piv, sources, mismatches, total);
        }

        return new Result(axis, piv, List.copyOf(mismatches), total[0], g.blocks.size());
    }

    private static void checkPlane(GraphEvaluator.Geometry g, List<Vec3i> sorted, int ax, Vec3d piv,
                                   GraphEvaluator.Sources sources, List<Mismatch> out, int[] total) {
        long twice = Math.round(2.0 * piv.get(ax));
        UnaryOperator<String> canon = canonicalizer(sources);
        UnaryOperator<String> mirror = sources == null ? UnaryOperator.identity() : safeTransform(sources.blockMirror(ax), canon);
        Map<String, String> canonCache = new HashMap<>();
        Map<String, String> stateCache = new HashMap<>();

        for (Vec3i p : sorted) {
            Vec3i q = p.with(ax, (int) (twice - p.get(ax)));
            String stateP = g.blocks.get(p).state();
            GraphEvaluator.Cell partner = g.blocks.get(q);
            if (partner == null) {
                record(out, total, new Mismatch(p, q, stateP, null));
                continue;
            }
            if (p.get(ax) > q.get(ax)) continue;
            String expectedQ = stateCache.computeIfAbsent(stateP, mirror);
            String actualQ = canonCache.computeIfAbsent(partner.state(), canon);
            if (!Objects.equals(expectedQ, actualQ)) {
                record(out, total, new Mismatch(q, p, actualQ, expectedQ));
            }
        }
    }

    private static void checkMirrorXZ(GraphEvaluator.Geometry g, List<Vec3i> sorted, Vec3d piv,
                                      GraphEvaluator.Sources sources, List<Mismatch> out, int[] total) {
        long tx = Math.round(2.0 * piv.x());
        long tz = Math.round(2.0 * piv.z());
        UnaryOperator<String> canon = canonicalizer(sources);
        UnaryOperator<String> mx = sources == null ? UnaryOperator.identity() : safeTransform(sources.blockMirror(0), canon);
        UnaryOperator<String> mz = sources == null ? UnaryOperator.identity() : safeTransform(sources.blockMirror(2), canon);
        UnaryOperator<String> mxz = sources == null ? UnaryOperator.identity() : s -> mz.apply(mx.apply(s));
        @SuppressWarnings("unchecked")
        UnaryOperator<String>[] fwd = new UnaryOperator[]{canon, mx, mz, mxz};
        List<Map<String, String>> caches = List.of(new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>());

        Set<Vec3i> visited = new HashSet<>();
        for (Vec3i p : sorted) {
            if (!visited.add(p)) continue;
            Vec3i[] slots = {
                    p,
                    p.with(0, (int) (tx - p.x())),
                    p.with(2, (int) (tz - p.z())),
                    new Vec3i((int) (tx - p.x()), p.y(), (int) (tz - p.z()))
            };
            for (Vec3i s : slots) visited.add(s);

            if (p.x() == tx - p.x() && p.z() == tz - p.z()) {
                String raw = g.blocks.get(p).state();
                String actual = caches.get(0).computeIfAbsent(raw, fwd[0]);
                String expX = caches.get(1).computeIfAbsent(raw, fwd[1]);
                String expZ = caches.get(2).computeIfAbsent(raw, fwd[2]);
                if (!Objects.equals(actual, expX)) record(out, total, new Mismatch(p, p, actual, expX));
                else if (!Objects.equals(actual, expZ)) record(out, total, new Mismatch(p, p, actual, expZ));
                continue;
            }

            // Collect distinct orbit slots preserving the first transform reaching each coordinate.
            List<Integer> uniqueIdx = new ArrayList<>(4);
            List<Vec3i> uniquePos = new ArrayList<>(4);
            for (int k = 0; k < 4; k++) {
                if (!uniquePos.contains(slots[k])) {
                    uniqueIdx.add(k);
                    uniquePos.add(slots[k]);
                }
            }
            checkOrbit(g, uniquePos, uniqueIdx, fwd, fwd, caches, caches, out, total);

            // Blocks on the X or Z mirror line also must be self-symmetric across that axis.
            boolean onX = p.x() == tx - p.x();
            boolean onZ = p.z() == tz - p.z();
            if (onX || onZ) {
                int selfAxis = onX ? 1 : 2;
                for (Vec3i up : uniquePos) {
                    GraphEvaluator.Cell c = g.blocks.get(up);
                    if (c == null) continue;
                    String actualSelf = caches.get(0).computeIfAbsent(c.state(), fwd[0]);
                    String expectedSelf = caches.get(selfAxis).computeIfAbsent(c.state(), fwd[selfAxis]);
                    if (!Objects.equals(actualSelf, expectedSelf)) {
                        record(out, total, new Mismatch(up, up, actualSelf, expectedSelf));
                    }
                }
            }
        }
    }

    private static void checkRotate4(GraphEvaluator.Geometry g, List<Vec3i> sorted, Vec3d piv,
                                     GraphEvaluator.Sources sources, List<Mismatch> out, int[] total) {
        GridRotation[] rots = {
                GridRotation.NONE,
                new GridRotation(0, 1, 0),
                new GridRotation(0, 2, 0),
                new GridRotation(0, 3, 0)
        };
        GridRotation[] invRots = {
                GridRotation.NONE,
                new GridRotation(0, 3, 0),
                new GridRotation(0, 2, 0),
                new GridRotation(0, 1, 0)
        };
        UnaryOperator<String> canon = canonicalizer(sources);
        @SuppressWarnings("unchecked")
        UnaryOperator<String>[] fwd = new UnaryOperator[4];
        @SuppressWarnings("unchecked")
        UnaryOperator<String>[] inv = new UnaryOperator[4];
        List<Map<String, String>> fwdCaches = new ArrayList<>(4);
        List<Map<String, String>> invCaches = new ArrayList<>(4);
        for (int k = 0; k < 4; k++) {
            fwd[k] = k == 0 || sources == null ? canon : safeTransform(sources.blockRotation(rots[k]), canon);
            inv[k] = k == 0 || sources == null ? canon : safeTransform(sources.blockRotation(invRots[k]), canon);
            fwdCaches.add(new HashMap<>());
            invCaches.add(new HashMap<>());
        }

        Set<Vec3i> visited = new HashSet<>();
        for (Vec3i p : sorted) {
            if (!visited.add(p)) continue;
            Vec3d rel = Vec3d.of(p).sub(piv);
            List<Vec3i> uniquePos = new ArrayList<>(4);
            List<Integer> uniqueIdx = new ArrayList<>(4);
            for (int k = 0; k < 4; k++) {
                Vec3i rk = k == 0 ? p : rots[k].apply(rel).add(piv).toVec3i();
                visited.add(rk);
                if (!uniquePos.contains(rk)) {
                    uniquePos.add(rk);
                    uniqueIdx.add(k);
                }
            }
            if (uniquePos.size() == 1) {
                String raw = g.blocks.get(p).state();
                String actual = fwdCaches.get(0).computeIfAbsent(raw, fwd[0]);
                String rot90 = fwdCaches.get(1).computeIfAbsent(raw, fwd[1]);
                if (!Objects.equals(actual, rot90)) {
                    record(out, total, new Mismatch(p, p, actual, rot90));
                }
                continue;
            }
            checkOrbit(g, uniquePos, uniqueIdx, fwd, inv, fwdCaches, invCaches, out, total);
        }
    }

    private static void checkOrbit(GraphEvaluator.Geometry g, List<Vec3i> positions, List<Integer> slots,
                                   UnaryOperator<String>[] fwd, UnaryOperator<String>[] inv,
                                   List<Map<String, String>> fwdCaches, List<Map<String, String>> invCaches,
                                   List<Mismatch> out, int[] total) {
        int m = positions.size();
        String[] actual = new String[m];
        String[] canonical = new String[m];
        Map<String, Integer> counts = new LinkedHashMap<>();
        int nullCount = 0;

        for (int i = 0; i < m; i++) {
            GraphEvaluator.Cell c = g.blocks.get(positions.get(i));
            if (c == null) {
                nullCount++;
                continue;
            }
            actual[i] = c.state();
            int k = slots.get(i);
            canonical[i] = invCaches.get(k).computeIfAbsent(actual[i], inv[k]);
            counts.merge(canonical[i], 1, Integer::sum);
        }

        String bestCanon = null;
        int bestCount = 0;
        for (var e : counts.entrySet()) {
            if (e.getValue() > bestCount) {
                bestCount = e.getValue();
                bestCanon = e.getKey();
            }
        }
        // Empty cells win only when strictly more than half the orbit is empty (e.g. 1 stray block in 4).
        String winnerCanon = nullCount > bestCount ? null : bestCanon;
        int refIdx = 0;
        for (int i = 0; i < m; i++) {
            if (Objects.equals(canonical[i], winnerCanon)) {
                refIdx = i;
                break;
            }
        }
        Vec3i refPos = positions.get(refIdx);

        for (int i = 0; i < m; i++) {
            if (Objects.equals(canonical[i], winnerCanon)) continue;
            int k = slots.get(i);
            String expected = winnerCanon == null ? null
                    : (k == 0 ? winnerCanon : fwdCaches.get(k).computeIfAbsent(winnerCanon, fwd[k]));
            Vec3i partner = winnerCanon == null ? positions.get((i + 1) % m) : refPos;
            record(out, total, new Mismatch(positions.get(i), partner, actual[i], expected));
        }
    }

    private static UnaryOperator<String> canonicalizer(GraphEvaluator.Sources sources) {
        if (sources == null) return UnaryOperator.identity();
        UnaryOperator<String> rot0 = sources.blockRotation(GridRotation.NONE);
        return s -> safeApply(rot0, s);
    }

    private static UnaryOperator<String> safeTransform(UnaryOperator<String> fn, UnaryOperator<String> canon) {
        if (fn == null) return canon;
        return s -> safeApply(canon, safeApply(fn, s));
    }

    private static String safeApply(UnaryOperator<String> fn, String state) {
        if (state == null) return null;
        try {
            return fn.apply(state);
        } catch (RuntimeException e) {
            return state;
        }
    }

    private static void record(List<Mismatch> out, int[] total, Mismatch m) {
        total[0]++;
        if (out.size() < MAX_MISMATCHES) out.add(m);
    }
}
