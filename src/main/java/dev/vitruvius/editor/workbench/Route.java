package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import java.util.*;

/**
 * A curve in the order it is travelled: its control spans, the blocks each one passes through, and how far along the
 * curve every block lies. {@link Curve#rasterize} gives a set, in which a section that is run through twice looks like
 * one that is run through once; a route keeps every visit, so overlaps, retraced shafts and crossings can be told apart.
 */
public final class Route {
    /** One control span: point {@code from} to point {@code to} (indices), starting {@code distance} blocks in. */
    public record Segment(int index, int from, int to, int fromId, int toId, Vec3d start, Vec3d end, double length,
                          double distance, List<Vec3i> cells) {
        public Vec3d direction() { return end.sub(start).normalize(); }
        /** Exactly up or down. */
        public boolean vertical() { return length > 1e-6 && Math.abs(end.x()-start.x()) < 1e-6 && Math.abs(end.z()-start.z()) < 1e-6; }
        /** The one axis the span runs along (0 X, 1 Y, 2 Z), or -1 when it is diagonal or has no length. */
        public int axis() { return SplineRouting.axis(start, end); }
        public String label() { return from + " → " + to; }
    }
    /** One block of the path, in order. The same block appears again each time the path comes back to it. */
    public record Visit(int index, Vec3i cell, int segment, double distance) {}

    public final Curve curve;
    /** Control points; for a curve without control points, the curve's own. */
    public final List<Vec3d> points;
    public final List<Integer> ids;
    public final List<Segment> segments;
    public final List<Visit> visits;
    public final double length;
    public final Origin source;
    private final Map<Vec3i,List<Integer>> where = new HashMap<>();

    private Route(Curve curve, List<Vec3d> points, List<Integer> ids, List<Segment> segments, List<Visit> visits, Origin source) {
        this.curve = curve; this.points = points; this.ids = ids; this.source = source;
        this.segments = List.copyOf(segments);
        this.visits = List.copyOf(visits);
        this.length = curve.length();
        for (Visit v : this.visits) where.computeIfAbsent(v.cell, k -> new ArrayList<>(1)).add(v.index);
    }

    /** Indices into {@link #visits} of every time the path passes through {@code cell}. */
    public List<Integer> visits(Vec3i cell) { return where.getOrDefault(cell, List.of()); }
    public Set<Vec3i> cells() { return Collections.unmodifiableSet(where.keySet()); }

    /** Blocks the path passes through more than once, with the visits. */
    public Map<Vec3i,List<Integer>> repeated() {
        Map<Vec3i,List<Integer>> out = new LinkedHashMap<>();
        for (Visit v : visits) { var all = where.get(v.cell); if (all.size() > 1) out.put(v.cell, all); }
        return out;
    }

    public static Route of(Curve curve) { return of(curve, GraphEvaluator.LIMIT); }

    public static Route of(Curve curve, int limit) {
        var control = curve.control();
        List<Vec3d> points = control == null ? curve.points() : control.points();
        List<Integer> ids = control == null ? java.util.stream.IntStream.range(0, points.size()).boxed().toList() : control.ids();
        List<Segment> segments = new ArrayList<>();
        List<Visit> visits = new ArrayList<>();
        double at = 0;
        for (int i = 0; i < curve.segments(); ) {
            int span = control == null ? i : control.spans().get(i);
            Vec3d start = curve.points().get(i), end = start;
            double from = at, length = 0;
            List<Vec3i> cells = new ArrayList<>();
            for (; i < curve.segments() && (control == null ? i : control.spans().get(i)) == span; i++) {
                Vec3d a = curve.points().get(i), b = curve.end(i);
                double part = a.distance(b);
                int steps = Math.max(1, (int) Math.ceil(part * 4));
                for (int s = 0; s <= steps; s++) {
                    double t = (double) s / steps;
                    Vec3i cell = a.add(b.sub(a).scale(t)).toVec3i();
                    if (cells.isEmpty() || !cells.getLast().equals(cell)) cells.add(cell);
                    if (visits.isEmpty() || !visits.getLast().cell.equals(cell)) visits.add(new Visit(visits.size(), cell, segments.size(), from + length + part * t));
                    if (visits.size() > limit) throw new IllegalArgumentException("Curve is too long to rasterize");
                }
                length += part;
                end = b;
            }
            int to = (span + 1) % Math.max(1, points.size());
            segments.add(new Segment(segments.size(), span, to, ids.get(span), ids.get(to), start, end, length, from, List.copyOf(cells)));
            at = from + length;
        }
        if (visits.isEmpty() && !curve.points().isEmpty()) visits.add(new Visit(0, curve.points().getFirst().toVec3i(), 0, 0));
        return new Route(curve, points, ids, segments, visits, control == null ? null : control.source());
    }
}
