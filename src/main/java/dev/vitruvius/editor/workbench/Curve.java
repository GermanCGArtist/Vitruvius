package dev.vitruvius.editor.workbench;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.vitruvius.editor.core.Vec3i;
import java.util.*;

/**
 * A polyline in block space, the workbench's curve primitive. Smooth curves are tessellated when they are made, so every
 * curve is a list of points; a point at whole coordinates runs through the centre of that block.
 */
public record Curve(List<Vec3d> points, boolean closed, Control control) {
    public static final Curve EMPTY = new Curve(List.of(), false);
    /** Segments per control span of a smoothed curve. */
    static final int SMOOTH_STEPS = 10;
    /** Coarser segments per control span used in interactive draft preview mode. */
    static final int DRAFT_SMOOTH_STEPS = 4;

    /**
     * The control points a curve was made from, in order, with IDs that stay with a point when others are inserted or
     * removed. {@code spans} names the control span each segment of the finished curve belongs to, so a validator can
     * tell which control points a sampled segment came from. {@code source} is the Curve node, when there is one.
     */
    public record Control(List<Vec3d> points, List<Integer> ids, boolean closed, List<Integer> spans, Origin source) {
        public Control {
            points = List.copyOf(points);
            ids = List.copyOf(ids);
            spans = List.copyOf(spans);
            if (ids.size() != points.size()) throw new IllegalArgumentException("Curve point IDs do not match its points");
        }
    }

    public Curve {
        points = List.copyOf(points);
        closed = closed && points.size() > 2;
        if (control != null && control.spans.size() != segments(points.size(), closed)) control = null;
    }

    public Curve(List<Vec3d> points, boolean closed) { this(points, closed, null); }

    private static int segments(int points, boolean closed) { return points < 2 ? 0 : closed ? points : points - 1; }

    /** The same path, knowing the control points it was drawn with ({@code steps} segments per control span). */
    public Curve controlled(List<Vec3d> control, List<Integer> ids, int steps, Origin source) {
        List<Integer> spans = new ArrayList<>();
        for (int i = 0; i < segments(); i++) spans.add(i / steps);
        return new Curve(points, closed, new Control(control, ids, closed, spans, source));
    }

    /** The part from {@code start} to {@code end} blocks along the curve; the control points it came from are kept. */
    public Curve trim(double start, double end) {
        double total = length(), from = Math.clamp(start, 0, total), to = Math.clamp(end, from, total);
        if (from <= 0 && to >= total && !closed) return this;
        List<Vec3d> out = new ArrayList<>();
        List<Integer> spans = new ArrayList<>();
        double at = 0;
        for (int i = 0; i < segments(); i++) {
            Vec3d a = points.get(i), b = end(i);
            double length = a.distance(b), next = at + length;
            if (length > 0 && next > from && at < to) {
                Vec3d p = a.add(b.sub(a).scale(Math.max(0, from - at) / length)), q = a.add(b.sub(a).scale(Math.min(length, to - at) / length));
                if (out.isEmpty()) out.add(p);
                out.add(q);
                spans.add(control == null ? i : control.spans.get(i));
            }
            at = next;
        }
        if (out.isEmpty() && !points.isEmpty()) out.add(at(from));
        return new Curve(out, false, control == null ? null : new Control(control.points, control.ids, control.closed, spans, control.source));
    }

    /** The position {@code distance} blocks along the curve, held to its ends. */
    public Vec3d at(double distance) {
        if (points.isEmpty()) return Vec3d.ZERO;
        double left = Math.max(0, distance);
        for (int i = 0; i < segments(); i++) {
            Vec3d a = points.get(i), b = end(i);
            double length = a.distance(b);
            if (left <= length && length > 0) return a.add(b.sub(a).scale(left / length));
            left -= length;
        }
        return closed ? points.getFirst() : points.getLast();
    }

    /** A sample along the curve: where it is and the direction the curve runs there. */
    public record Sample(Vec3d position, Vec3d tangent) {
        public Vec3i block() { return position.toVec3i(); }
        /** Quarter turns about Y that point an asset's +X along the curve (one turn takes +X to +Z). */
        public int yTurns() {
            if (Math.abs(tangent.x()) < 1e-9 && Math.abs(tangent.z()) < 1e-9) return 0;
            return Math.floorMod((int) Math.round(Math.atan2(tangent.z(), tangent.x()) / (Math.PI / 2)), 4);
        }
    }

    int segments() { return segments(points.size(), closed); }
    Vec3d end(int segment) { return points.get((segment + 1) % points.size()); }

    public double length() {
        double total = 0;
        for (int i = 0; i < segments(); i++) total += points.get(i).distance(end(i));
        return total;
    }

    /**
     * Points every {@code spacing} blocks of arc length, starting {@code offset} blocks in. An open curve also gets its
     * end point when the spacing lands on it.
     */
    public List<Sample> resample(double spacing, double offset, int limit) {
        if (!(spacing > 0) || !Double.isFinite(spacing)) throw new IllegalArgumentException("Spacing must be above 0");
        List<Sample> out = new ArrayList<>();
        if (points.isEmpty()) return out;
        if (points.size() == 1) { out.add(new Sample(points.getFirst(), new Vec3d(1, 0, 0))); return out; }
        double total = length();
        if (total < 1e-9) { out.add(new Sample(points.getFirst(), new Vec3d(1, 0, 0))); return out; }
        double start = closed ? (offset % spacing + spacing) % spacing : Math.max(0, offset);
        int segment = 0;
        double segmentStart = 0, segmentLength = points.getFirst().distance(end(0));
        for (double at = start; at <= total + 1e-9; at += spacing) {
            if (closed && at >= total - 1e-9 && !out.isEmpty()) break;          // the start point is not repeated
            while (segment < segments() - 1 && at > segmentStart + segmentLength) {
                segmentStart += segmentLength;
                segment++;
                segmentLength = points.get(segment).distance(end(segment));
            }
            Vec3d a = points.get(segment), b = end(segment);
            double t = segmentLength < 1e-12 ? 0 : Math.clamp((at - segmentStart) / segmentLength, 0, 1);
            out.add(new Sample(a.add(b.sub(a).scale(t)), b.sub(a).normalize()));
            if (out.size() > limit) throw new IllegalArgumentException("Too many points on the curve: raise the spacing");
        }
        return out;
    }

    /** The blocks the curve passes through, without gaps (each step moves at most a quarter block). */
    public Set<Vec3i> rasterize(int limit) {
        Set<Vec3i> cells = new LinkedHashSet<>();
        if (points.size() == 1) cells.add(points.getFirst().toVec3i());
        for (int i = 0; i < segments(); i++) {
            Vec3d a = points.get(i), b = end(i);
            int steps = Math.max(1, (int) Math.ceil(a.distance(b) * 4));
            for (int s = 0; s <= steps; s++) {
                cells.add(a.add(b.sub(a).scale((double) s / steps)).toVec3i());
                if (cells.size() > limit) throw new IllegalArgumentException("Curve is too long to rasterize");
            }
        }
        return cells;
    }

    /** A Catmull-Rom spline through the control points. */
    public static Curve smooth(List<Vec3d> control, boolean closed) {
        return smooth(control, closed, SMOOTH_STEPS);
    }

    static Curve smooth(List<Vec3d> control, boolean closed, int steps) {
        int n = control.size();
        if (n < 3) return new Curve(control, closed);
        int sCount = Math.max(1, steps);
        List<Vec3d> out = new ArrayList<>();
        int spans = closed ? n : n - 1;
        for (int i = 0; i < spans; i++) {
            Vec3d p0 = control.get(closed ? Math.floorMod(i - 1, n) : Math.max(0, i - 1));
            Vec3d p1 = control.get(i);
            Vec3d p2 = control.get((i + 1) % n);
            Vec3d p3 = control.get(closed ? (i + 2) % n : Math.min(n - 1, i + 2));
            for (int s = 0; s < sCount; s++) out.add(catmullRom(p0, p1, p2, p3, (double) s / sCount));
        }
        if (!closed) out.add(control.getLast());
        return new Curve(out, closed);
    }

    /** A cubic Bezier spline; {@code in} and {@code out} are each point's tangent handles relative to the point. */
    public static Curve bezier(List<Vec3d> control, List<Vec3d> in, List<Vec3d> out, boolean closed) {
        return bezier(control, in, out, closed, SMOOTH_STEPS);
    }

    static Curve bezier(List<Vec3d> control, List<Vec3d> in, List<Vec3d> out, boolean closed, int steps) {
        int n = control.size();
        if (n < 2) return new Curve(control, closed);
        int sCount = Math.max(1, steps);
        List<Vec3d> path = new ArrayList<>();
        int spans = segments(n, closed && n > 2);
        for (int i = 0; i < spans; i++) {
            int j = (i + 1) % n;
            Vec3d a = control.get(i), b = a.add(out.get(i)), d = control.get(j), c = d.add(in.get(j));
            for (int s = 0; s < sCount; s++) {
                double t = (double) s / sCount, u = 1 - t;
                path.add(a.scale(u*u*u).add(b.scale(3*u*u*t)).add(c.scale(3*u*t*t)).add(d.scale(t*t*t)));
            }
        }
        if (!(closed && n > 2)) path.add(control.getLast());
        return new Curve(path, closed);
    }

    private static Vec3d catmullRom(Vec3d p0, Vec3d p1, Vec3d p2, Vec3d p3, double t) {
        double t2 = t * t, t3 = t2 * t;
        return p1.scale(2)
                .add(p2.sub(p0).scale(t))
                .add(p0.scale(2).sub(p1.scale(5)).add(p2.scale(4)).sub(p3).scale(t2))
                .add(p1.scale(3).sub(p0).sub(p2.scale(3)).add(p3).scale(t3))
                .scale(0.5);
    }

    /** A circle or arc of {@code degrees} around {@code center}, in the plane across {@code axis} (0 X, 1 Y, 2 Z). */
    public static Curve circle(Vec3d center, double radius, int axis, double degrees) {
        if (!(radius > 0) || !Double.isFinite(radius)) throw new IllegalArgumentException("Radius must be above 0");
        double sweep = Math.clamp(degrees, -360, 360);
        boolean full = Math.abs(Math.abs(sweep) - 360) < 1e-9;
        int steps = Math.clamp((int) Math.ceil(Math.abs(sweep) / 360 * Math.max(16, 2 * Math.PI * radius)), 3, 4096);
        List<Vec3d> out = new ArrayList<>();
        int count = full ? steps : steps + 1;
        for (int i = 0; i < count; i++) {
            double a = Math.toRadians(sweep) * i / steps;
            double u = Math.cos(a) * radius, v = Math.sin(a) * radius;
            out.add(center.add(switch (Math.clamp(axis, 0, 2)) {
                case 0 -> new Vec3d(0, v, u);
                case 2 -> new Vec3d(u, v, 0);
                default -> new Vec3d(u, 0, v);
            }));
        }
        return new Curve(out, full);
    }

    /** Serializable representation of a {@code CURVE_INPUT} override stored in {@code paramOverrides}. */
    public boolean isOrthogonal() {
        for(int i=0;i<segments();i++) {
            var a=points.get(i);
            if(a.x()!=end(i).x() && a.z()!=end(i).z()) return false;
        }
        return true;
    }

    public static Vec3d snapOrthogonal(Vec3d a,Vec3d b,int step) {
        double x=b.x()-a.x(),z=b.z()-a.z();
        return Math.abs(x)>=Math.abs(z)?new Vec3d(a.x()+Math.round(x/step)*step,b.y(),a.z()):
            new Vec3d(a.x(),b.y(),a.z()+Math.round(z/step)*step);
    }

    public static JsonObject toOverrideJson(OverrideData d) {
        var obj=toOverrideJson(d.points,d.closed,d.smooth);
        if(d.terrain!=null) obj.add("terrain",d.terrain.toJson());
        if(d.alignment!=null) obj.add("alignment",new com.google.gson.Gson().toJsonTree(d.alignment));
        return obj;
    }

    public record OverrideData(List<Vec3d> points, boolean closed, boolean smooth,
                               TerrainProfile terrain, AlignmentData.Settings alignment) {
        public OverrideData(List<Vec3d> points,boolean closed,boolean smooth){this(points,closed,smooth,null,null);}
        public OverrideData {
            points = points == null ? List.of() : List.copyOf(points);
        }
    }

    /** Serializes control points, closed, and smooth flags to JSON for {@code AssemblyNode.paramOverrides}. */
    public static JsonObject toOverrideJson(List<Vec3d> points, boolean closed, boolean smooth) {
        JsonObject obj = new JsonObject();
        JsonArray arr = new JsonArray();
        for (Vec3d p : points) {
            JsonArray pt = new JsonArray();
            pt.add(p.x());
            pt.add(p.y());
            pt.add(p.z());
            arr.add(pt);
        }
        obj.add("points", arr);
        obj.addProperty("closed", closed);
        obj.addProperty("smooth", smooth);
        return obj;
    }

    /** Parses a {@code CURVE_INPUT} override JSON object (or bare array of {@code [x,y,z]} points). */
    public static OverrideData parseOverride(JsonElement el) {
        if (el == null || el.isJsonNull()) return new OverrideData(List.of(), false, false);
        JsonArray pts = null;
        boolean closed = false;
        boolean smooth = false;
        if (el.isJsonArray()) {
            pts = el.getAsJsonArray();
        } else if (el.isJsonObject()) {
            JsonObject obj = el.getAsJsonObject();
            if (obj.has("points") && obj.get("points").isJsonArray()) pts = obj.getAsJsonArray("points");
            if (obj.has("closed") && obj.get("closed").isJsonPrimitive()) closed = obj.get("closed").getAsBoolean();
            if (obj.has("smooth") && obj.get("smooth").isJsonPrimitive()) smooth = obj.get("smooth").getAsBoolean();
        }
        List<Vec3d> out = new ArrayList<>();
        if (pts != null) {
            for (JsonElement item : pts) {
                if (item.isJsonArray() && item.getAsJsonArray().size() >= 3) {
                    JsonArray a = item.getAsJsonArray();
                    double x = a.get(0).getAsDouble(), y = a.get(1).getAsDouble(), z = a.get(2).getAsDouble();
                    if (Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)) out.add(new Vec3d(x, y, z));
                } else if (item.isJsonObject()) {
                    JsonObject o = item.getAsJsonObject();
                    if (o.has("x") && o.has("y") && o.has("z")) {
                        double x = o.get("x").getAsDouble(), y = o.get("y").getAsDouble(), z = o.get("z").getAsDouble();
                        if (Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)) out.add(new Vec3d(x, y, z));
                    }
                }
            }
        }
        var data=el.isJsonObject()?el.getAsJsonObject():new JsonObject();
        return new OverrideData(out, closed && out.size() > 2, smooth,
            TerrainProfile.fromJson(data.getAsJsonObject("terrain")),
            new com.google.gson.Gson().fromJson(data.get("alignment"),AlignmentData.Settings.class));
    }

    /** Builds a {@link Curve} (optionally Catmull-Rom smoothed) from a {@code paramOverrides} JSON element. */
    public static Curve fromOverrideJson(JsonElement el) {
        return fromOverrideJson(el, SMOOTH_STEPS);
    }

    static Curve fromOverrideJson(JsonElement el, int smoothSteps) {
        OverrideData data = parseOverride(el);
        if (data.points().isEmpty()) return EMPTY;
        List<Integer> ids = new ArrayList<>(data.points().size());
        for (int i = 0; i < data.points().size(); i++) ids.add(i);
        if (data.smooth() && data.points().size() >= 3) {
            int steps = Math.max(1, smoothSteps);
            return smooth(data.points(), data.closed(), steps).controlled(data.points(), ids, steps, null);
        }
        return new Curve(data.points(), data.closed()).controlled(data.points(), ids, 1, null);
    }
}
