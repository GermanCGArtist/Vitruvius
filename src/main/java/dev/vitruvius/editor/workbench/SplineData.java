package dev.vitruvius.editor.workbench;

import java.util.*;

/**
 * A Curve node's editable data as one immutable value: control points in order, an ID per point that never changes or gets
 * reused, Bezier tangents by point ID, and whether the curve is closed. Every edit returns a new value, so an operation in
 * progress can be thrown away without a trace.
 */
public record SplineData(List<Vec3d> points, List<Integer> ids, Map<Integer,Tangent> tangents, boolean closed, int nextId) {
    /** How a Bezier point's two handles behave. */
    public enum TangentType { AUTOMATIC, ALIGNED, VECTOR, FREE }
    /** Handles relative to the point. AUTOMATIC and VECTOR ignore them and follow the neighbours. */
    public record Tangent(TangentType type, Vec3d in, Vec3d out) {
        static final Tangent AUTO = new Tangent(TangentType.AUTOMATIC, Vec3d.ZERO, Vec3d.ZERO);
        public Tangent {
            type = type == null ? TangentType.AUTOMATIC : type;
            in = (in == null ? Vec3d.ZERO : in).add(Vec3d.ZERO);
            out = (out == null ? Vec3d.ZERO : out).add(Vec3d.ZERO);         // -0 becomes 0, so equal handles compare equal
        }
    }

    public SplineData {
        points = List.copyOf(points);
        ids = List.copyOf(ids);
        tangents = Map.copyOf(tangents);
        if (ids.size() != points.size()) throw new IllegalArgumentException("Curve point IDs do not match its points");
    }

    public static SplineData of(List<Vec3d> points) {
        List<Integer> ids = new ArrayList<>();
        for (int i = 0; i < points.size(); i++) ids.add(i);
        return new SplineData(points, ids, Map.of(), false, points.size());
    }

    public static SplineData of(AssemblyGraph.Node n) {
        SplineSpec spec = n.spline == null ? SplineSpec.legacy() : n.spline;
        List<Integer> ids = syncIds(spec.ids, n.curvePoints.size(), spec.nextId);
        return new SplineData(n.curvePoints, ids, spec.tangents, n.curveClosed, next(ids, spec.nextId));
    }

    /** IDs for {@code count} points: the known ones that are usable, then new ones (points set by a script have none). */
    static List<Integer> syncIds(List<Integer> known, int count, int nextId) {
        List<Integer> out = new ArrayList<>(count);
        Set<Integer> seen = new HashSet<>();
        int next = next(known == null ? List.of() : known, nextId);
        for (int i = 0; i < count; i++) {
            Integer id = known != null && i < known.size() ? known.get(i) : null;
            if (id == null || !seen.add(id)) { id = next++; seen.add(id); }
            out.add(id);
        }
        return out;
    }
    private static int next(List<Integer> ids, int nextId) {
        int next = Math.max(0, nextId);
        for (Integer id : ids) if (id != null) next = Math.max(next, id + 1);
        return next;
    }

    /** Writes this back to the node. */
    public void applyTo(AssemblyGraph.Node n) {
        if (n.spline == null) n.spline = SplineSpec.legacy();
        n.curvePoints = new ArrayList<>(points);
        n.spline.ids = new ArrayList<>(ids);
        n.spline.tangents = new TreeMap<>(tangents);
        n.spline.tangents.keySet().retainAll(ids);
        n.curveClosed = closed;
        n.spline.nextId = nextId;
    }

    public int size() { return points.size(); }
    public int index(int id) { return ids.indexOf(id); }
    public Vec3d point(int id) { return points.get(ids.indexOf(id)); }
    public int spans() { return points.size() < 2 ? 0 : closed && points.size() > 2 ? points.size() : points.size() - 1; }
    /** The index of the point a span ends on. */
    public int end(int span) { return (span + 1) % points.size(); }
    public Vec3d vector(int span) { return points.get(end(span)).sub(points.get(span)); }

    private SplineData with(List<Vec3d> points, List<Integer> ids, int nextId) { return new SplineData(points, ids, tangents, closed, nextId); }

    public SplineData moved(Map<Integer,Vec3d> positions) {
        if (positions.isEmpty()) return this;
        List<Vec3d> p = new ArrayList<>(points);
        positions.forEach((id, at) -> { int i = index(id); if (i >= 0) p.set(i, at); });
        return with(p, ids, nextId);
    }
    /** A new point at list position {@code index}; its ID is this value's {@link #nextId}. */
    public SplineData inserted(int index, Vec3d at) {
        List<Vec3d> p = new ArrayList<>(points);
        List<Integer> i = new ArrayList<>(ids);
        p.add(index, at);
        i.add(index, nextId);
        return with(p, i, nextId + 1);
    }
    public SplineData removed(Collection<Integer> doomed) {
        List<Vec3d> p = new ArrayList<>();
        List<Integer> i = new ArrayList<>();
        for (int k = 0; k < points.size(); k++) if (!doomed.contains(ids.get(k))) { p.add(points.get(k)); i.add(ids.get(k)); }
        return with(p, i, nextId);
    }
    public SplineData reversed() {
        Map<Integer,Tangent> t = new HashMap<>();
        tangents.forEach((id, v) -> t.put(id, new Tangent(v.type, v.out, v.in)));
        return new SplineData(points.reversed(), ids.reversed(), t, closed, nextId);
    }
    public SplineData withClosed(boolean value) { return new SplineData(points, ids, tangents, value, nextId); }
    public SplineData withTangent(int id, Tangent t) {
        Map<Integer,Tangent> all = new HashMap<>(tangents);
        all.put(id, t);
        return new SplineData(points, ids, all, closed, nextId);
    }
    /** Every point from list position {@code index} on, moved by {@code delta}. */
    public SplineData shifted(int index, Vec3d delta) {
        List<Vec3d> p = new ArrayList<>(points);
        for (int i = index; i < p.size(); i++) p.set(i, p.get(i).add(delta));
        return with(p, ids, nextId);
    }

    /** A point's Bezier handles relative to it, with automatic and vector ones worked out from the neighbours. */
    public Tangent tangent(int index) {
        Tangent t = tangents.getOrDefault(ids.get(index), Tangent.AUTO);
        if (t.type == TangentType.FREE || t.type == TangentType.ALIGNED) return t;
        int n = points.size();
        boolean loop = closed && n > 2;
        Vec3d here = points.get(index);
        Vec3d before = index > 0 ? points.get(index - 1) : loop ? points.get(n - 1) : here;
        Vec3d after = index < n - 1 ? points.get(index + 1) : loop ? points.get(0) : here;
        if (t.type == TangentType.VECTOR) return new Tangent(t.type, before.sub(here).scale(1/3.0), after.sub(here).scale(1/3.0));
        Vec3d along = after.sub(before).normalize();
        return new Tangent(t.type, along.scale(-here.distance(before) / 3), along.scale(here.distance(after) / 3));
    }

    /** The finished curve, carrying these control points. */
    public Curve curve(SplineOptions.SplineType type, Origin source) {
        return curve(type, source, Curve.SMOOTH_STEPS);
    }

    Curve curve(SplineOptions.SplineType type, Origin source, int smoothSteps) {
        int steps = Math.max(1, smoothSteps);
        return switch (type) {
            case CATMULL_ROM -> Curve.smooth(points, closed, steps).controlled(points, ids, points.size() < 3 ? 1 : steps, source);
            case BEZIER -> {
                List<Vec3d> in = new ArrayList<>(), out = new ArrayList<>();
                for (int i = 0; i < points.size(); i++) { Tangent t = tangent(i); in.add(t.in); out.add(t.out); }
                yield Curve.bezier(points, in, out, closed, steps).controlled(points, ids, points.size() < 2 ? 1 : steps, source);
            }
            default -> new Curve(points, closed).controlled(points, ids, 1, source);
        };
    }
}
