package dev.vitruvius.editor.workbench;

import java.util.*;

/** Keeps routes on axes: which axis a segment runs along, carrying neighbours along with a move, and inserting corners. */
public final class SplineRouting {
    private SplineRouting() {}
    static final double EPS = 1e-6;

    /** The one axis {@code b - a} runs along (0 X, 1 Y, 2 Z); -1 when it is diagonal or the points coincide. */
    public static int axis(Vec3d a, Vec3d b) {
        int found = -1;
        for (int i = 0; i < 3; i++) if (Math.abs(b.get(i) - a.get(i)) > EPS) {
            if (found >= 0) return -1;
            found = i;
        }
        return found;
    }
    public static boolean diagonal(Vec3d a, Vec3d b) { return a.distance(b) > EPS && axis(a, b) < 0; }

    /** The axis with the largest share of {@code d}; ties go to X, then Z. */
    public static int dominant(Vec3d d) {
        double x = Math.abs(d.x()), y = Math.abs(d.y()), z = Math.abs(d.z());
        return x >= y && x >= z ? 0 : z >= y ? 2 : 1;
    }
    public static Vec3d onAxis(Vec3d d, int axis) { return Vec3d.ZERO.with(axis, d.get(axis)); }

    /**
     * What a move of some points to {@code targets} gives under {@code options}. {@code before} is the route without the
     * move, holding the same points: only segments the move turned diagonal are treated, never ones that already were.
     */
    public static SplineData move(SplineData before, Map<Integer,Vec3d> targets, SplineOptions options) {
        SplineData moved = before.moved(targets);
        if (!options.routing().orthogonal() || !worse(before, moved)) return moved;
        return switch (options.diagonal()) {
            case WARN -> moved;
            case BEND -> bend(before, moved);
            case PRESERVE -> bend(before, carry(before, targets));
            case STRICT -> strict(before, targets);
        };
    }

    /** Whether a segment between two points of {@code before} became diagonal in {@code after}. */
    private static boolean worse(SplineData before, SplineData after) {
        for (int s = 0; s < after.spans(); s++) if (turned(before, after, s)) return true;
        return false;
    }
    private static boolean turned(SplineData before, SplineData after, int span) {
        if (!diagonal(after.points().get(span), after.points().get(after.end(span)))) return false;
        int a = before.index(after.ids().get(span)), b = before.index(after.ids().get(after.end(span)));
        return a < 0 || b < 0 || !diagonal(before.points().get(a), before.points().get(b));
    }

    /** The largest single-axis part of the move that keeps every segment on an axis, else no move at all. */
    private static SplineData strict(SplineData before, Map<Integer,Vec3d> targets) {
        Integer first = targets.keySet().stream().findFirst().orElse(null);
        if (first == null) return before;
        Vec3d delta = targets.get(first).sub(before.point(first));
        List<Integer> axes = new ArrayList<>(List.of(0, 1, 2));
        axes.sort(Comparator.comparingDouble(a -> -Math.abs(delta.get(a))));
        for (int axis : axes) {
            if (Math.abs(delta.get(axis)) < EPS) continue;
            Map<Integer,Vec3d> only = new LinkedHashMap<>();
            targets.forEach((id, p) -> { Vec3d from = before.point(id); only.put(id, from.with(axis, p.get(axis))); });
            SplineData moved = before.moved(only);
            if (!worse(before, moved)) return moved;
        }
        return before;
    }

    /**
     * Moves neighbours just enough to keep right angles: a segment along X passes on the Y and Z part of a move, so the
     * change runs along the route until a segment takes it up by getting longer or shorter.
     */
    private static SplineData carry(SplineData before, Map<Integer,Vec3d> targets) {
        int n = before.size();
        List<Vec3d> p = new ArrayList<>(before.moved(targets).points());
        Set<Integer> fixed = new HashSet<>();
        Deque<Integer> open = new ArrayDeque<>();
        for (int id : targets.keySet()) { int i = before.index(id); if (i >= 0 && fixed.add(i)) open.add(i); }
        while (!open.isEmpty()) {
            int i = open.poll();
            for (int step : new int[]{-1, 1}) {
                int j = i + step;
                if (j < 0 || j >= n) { if (!before.closed() || n < 3) continue; j = Math.floorMod(j, n); }
                if (fixed.contains(j)) continue;
                int axis = axis(before.points().get(i), before.points().get(j));
                if (axis < 0) continue;                                      // coincident or already diagonal: nothing to keep
                Vec3d next = p.get(i).with(axis, p.get(j).get(axis));
                if (next.distance(p.get(j)) < EPS) continue;
                p.set(j, next);
                fixed.add(j);
                open.add(j);
            }
        }
        return new SplineData(p, before.ids(), before.tangents(), before.closed(), before.nextId());
    }

    /** Inserts the corners that turn each segment the move made diagonal into runs along the axes. */
    public static SplineData bend(SplineData before, SplineData moved) {
        SplineData out = moved;
        for (int s = moved.spans() - 1; s >= 0; s--) if (turned(before, moved, s)) out = corner(out, s);
        return out;
    }

    /** Replaces diagonal span {@code span} by runs along the axes, choosing the order that does not run back over its neighbours. */
    public static SplineData corner(SplineData data, int span) {
        Vec3d a = data.points().get(span), b = data.points().get(data.end(span));
        List<Integer> axes = new ArrayList<>();
        for (int i = 0; i < 3; i++) if (Math.abs(a.get(i) - b.get(i)) > EPS) axes.add(i);
        if (axes.size() < 2) return data;
        boolean loop = data.closed() && data.size() > 2;
        Vec3d in = span > 0 ? data.vector(span - 1).normalize() : loop ? data.vector(data.spans() - 1).normalize() : Vec3d.ZERO;
        int next = span + 1;
        Vec3d out = next < data.spans() ? data.vector(next).normalize() : loop ? data.vector(0).normalize() : Vec3d.ZERO;
        List<Integer> best = null;
        double cost = Double.MAX_VALUE;
        for (List<Integer> order : orders(axes)) {
            Vec3d d = b.sub(a);
            Vec3d first = onAxis(d, order.getFirst()).normalize(), last = onAxis(d, order.getLast()).normalize();
            double c = (first.dot(in) < -.5 ? 100 : 0) + (last.dot(out) < -.5 ? 100 : 0)      // straight back over a neighbour
                    - (first.dot(in) > .5 ? 1 : 0) - (last.dot(out) > .5 ? 1 : 0)              // carries a neighbour on
                    + (order.getFirst() == 1 ? .1 : 0);                                        // level runs first, then the climb
            if (c < cost) { cost = c; best = order; }
        }
        SplineData result = data;
        Vec3d at = a;
        for (int i = 0; i < best.size() - 1; i++) {
            at = at.with(best.get(i), b.get(best.get(i)));
            result = result.inserted(span + 1 + i, at);
        }
        return result;
    }

    private static List<List<Integer>> orders(List<Integer> axes) {
        if (axes.size() == 1) return List.of(axes);
        List<List<Integer>> out = new ArrayList<>();
        for (Integer first : axes) {
            List<Integer> rest = new ArrayList<>(axes);
            rest.remove(first);
            for (List<Integer> tail : orders(rest)) { List<Integer> o = new ArrayList<>(List.of(first)); o.addAll(tail); out.add(o); }
        }
        return out;
    }

    /** IDs of points in the middle of a straight run: removing them does not change the route. */
    public static List<Integer> redundant(SplineData data) {
        List<Integer> out = new ArrayList<>();
        for (int i = 1; i < data.size() - 1; i++) {
            Vec3d a = data.points().get(i).sub(data.points().get(i - 1)), b = data.points().get(i + 1).sub(data.points().get(i));
            if (a.length() < EPS || b.length() < EPS) continue;
            if (a.normalize().dot(b.normalize()) > 1 - 1e-9) out.add(data.ids().get(i));
        }
        return out;
    }

    /** {@code v} on a grid of {@code step} blocks shifted by {@code offset}. */
    public static double snap(double v, double step, double offset) {
        return step <= 0 ? v : Math.rint((v - offset) / step) * step + offset;
    }
}
