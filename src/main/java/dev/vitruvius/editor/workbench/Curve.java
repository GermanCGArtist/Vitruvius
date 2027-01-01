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
public record Curve(List<Vec3d> points, boolean closed, Control control, List<Curve> extraBranches) {
    public static final Curve EMPTY = new Curve(List.of(), false);
    /** Segments per control span of a smoothed curve. */
    static final int SMOOTH_STEPS = 10;
    /** Coarser segments per control span used in interactive draft preview mode. */
    static final int DRAFT_SMOOTH_STEPS = 4;

    /** Bezier handle mode for a curve control vertex. */
    public enum HandleType { VECTOR, AUTO, ALIGNED, FREE }

    /** Per-vertex Bezier handle metadata relative to the vertex position. */
    public record HandleData(HandleType type, Vec3d in, Vec3d out) {
        public static final HandleData VECTOR = new HandleData(HandleType.VECTOR, Vec3d.ZERO, Vec3d.ZERO);
        public HandleData {
            type = type == null ? HandleType.VECTOR : type;
            in = in == null ? Vec3d.ZERO : in;
            out = out == null ? Vec3d.ZERO : out;
        }
        public boolean isDefault() {
            return type == HandleType.VECTOR && in.length() < 1e-9 && out.length() < 1e-9;
        }
    }

    /** Serializable data for a single branch in a curve network. */
    public record BranchData(List<Vec3d> points, boolean closed, boolean smooth,
                             List<Double> fillets, List<HandleData> handles) {
        public BranchData(List<Vec3d> points, boolean closed, boolean smooth) {
            this(points, closed, smooth, List.of(), List.of());
        }
        public BranchData {
            points = points == null ? List.of() : List.copyOf(points);
            fillets = fillets == null ? List.of() : List.copyOf(fillets);
            handles = handles == null ? List.of() : List.copyOf(handles);
        }
    }

    /** A shared vertex where 2 or more branches meet. */
    public record Junction(Vec3d position, List<Integer> branchIndices) {
        public Junction {
            branchIndices = List.copyOf(branchIndices);
        }
    }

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
        extraBranches = extraBranches == null ? List.of() : List.copyOf(extraBranches);
    }

    public Curve(List<Vec3d> points, boolean closed) { this(points, closed, null, List.of()); }

    public Curve(List<Vec3d> points, boolean closed, Control control) { this(points, closed, control, List.of()); }

    /** All branches in this curve network (branch 0 is {@code this}). */
    public List<Curve> allBranches() {
        if (extraBranches.isEmpty()) return List.of(this);
        List<Curve> out = new ArrayList<>(1 + extraBranches.size());
        out.add(this);
        out.addAll(extraBranches);
        return out;
    }

    /** Returns a copy of this curve carrying the given secondary branches (indices 1..N). */
    public Curve withExtraBranches(List<Curve> extras) {
        return new Curve(points, closed, control, extras == null ? List.of() : extras);
    }

    /** Finds every vertex shared by 2 or more branches within {@code eps} blocks. */
    public List<Junction> junctions(double eps) {
        List<Curve> all = allBranches();
        if (all.size() < 2) return List.of();
        double tol2 = eps * eps;
        List<Vec3d> anchors = new ArrayList<>();
        List<List<Integer>> members = new ArrayList<>();
        for (int bi = 0; bi < all.size(); bi++) {
            Curve b = all.get(bi);
            List<Vec3d> verts = b.control != null ? b.control.points : b.points;
            for (Vec3d v : verts) {
                int match = -1;
                for (int j = 0; j < anchors.size(); j++) {
                    Vec3d a = anchors.get(j);
                    double dx = a.x() - v.x(), dy = a.y() - v.y(), dz = a.z() - v.z();
                    if (dx * dx + dy * dy + dz * dz <= tol2) {
                        match = j;
                        break;
                    }
                }
                if (match < 0) {
                    anchors.add(v);
                    List<Integer> list = new ArrayList<>();
                    list.add(bi);
                    members.add(list);
                } else {
                    if (!members.get(match).contains(bi)) members.get(match).add(bi);
                }
            }
        }
        List<Junction> out = new ArrayList<>();
        for (int j = 0; j < anchors.size(); j++) {
            if (members.get(j).size() >= 2) {
                out.add(new Junction(anchors.get(j), members.get(j)));
            }
        }
        return out;
    }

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
        var obj = toOverrideJson(d.points, d.closed, d.smooth);
        if (d.terrain != null) obj.add("terrain", d.terrain.toJson());
        if (d.alignment != null) obj.add("alignment", new com.google.gson.Gson().toJsonTree(d.alignment));
        if (hasNonZeroFillet(d.fillets)) obj.add("fillets", filletsToJson(d.fillets));
        if (hasNonDefaultHandle(d.handles)) obj.add("handles", handlesToJson(d.handles));
        if (d.branches != null && d.branches.size() > 1) {
            JsonArray barr = new JsonArray();
            for (BranchData b : d.branches) {
                JsonObject bo = toOverrideJson(b.points(), b.closed(), b.smooth());
                if (hasNonZeroFillet(b.fillets())) bo.add("fillets", filletsToJson(b.fillets()));
                if (hasNonDefaultHandle(b.handles())) bo.add("handles", handlesToJson(b.handles()));
                barr.add(bo);
            }
            obj.add("branches", barr);
        }
        return obj;
    }

    public record OverrideData(List<Vec3d> points, boolean closed, boolean smooth,
                               TerrainProfile terrain, AlignmentData.Settings alignment,
                               List<Double> fillets, List<HandleData> handles,
                               List<BranchData> branches) {
        public OverrideData(List<Vec3d> points, boolean closed, boolean smooth) {
            this(points, closed, smooth, null, null, List.of(), List.of(), List.of());
        }
        public OverrideData(List<Vec3d> points, boolean closed, boolean smooth,
                            TerrainProfile terrain, AlignmentData.Settings alignment) {
            this(points, closed, smooth, terrain, alignment, List.of(), List.of(), List.of());
        }
        public OverrideData {
            points = points == null ? List.of() : List.copyOf(points);
            fillets = fillets == null ? List.of() : List.copyOf(fillets);
            handles = handles == null ? List.of() : List.copyOf(handles);
            branches = branches == null ? List.of() : List.copyOf(branches);
        }
        /** Effective list of branches; always contains at least branch 0 mirroring {@code points}. */
        public List<BranchData> allBranches() {
            if (!branches.isEmpty()) return branches;
            return List.of(new BranchData(points, closed, smooth, fillets, handles));
        }
    }

    private static boolean hasNonZeroFillet(List<Double> fillets) {
        if (fillets == null) return false;
        for (Double r : fillets) if (r != null && r > 1e-6) return true;
        return false;
    }

    private static boolean hasNonDefaultHandle(List<HandleData> handles) {
        if (handles == null) return false;
        for (HandleData h : handles) if (h != null && !h.isDefault()) return true;
        return false;
    }

    private static JsonArray filletsToJson(List<Double> fillets) {
        JsonArray arr = new JsonArray();
        for (Double r : fillets) arr.add(r == null || !Double.isFinite(r) ? 0.0 : Math.max(0.0, r));
        return arr;
    }

    private static List<Double> parseFillets(JsonElement el) {
        if (el == null || !el.isJsonArray()) return List.of();
        List<Double> out = new ArrayList<>();
        for (JsonElement item : el.getAsJsonArray()) {
            double v = item.isJsonPrimitive() ? item.getAsDouble() : 0.0;
            out.add(Double.isFinite(v) && v > 0 ? v : 0.0);
        }
        return out;
    }

    private static JsonArray handlesToJson(List<HandleData> handles) {
        JsonArray arr = new JsonArray();
        for (HandleData h : handles) {
            HandleData safe = h == null ? HandleData.VECTOR : h;
            JsonObject o = new JsonObject();
            o.addProperty("type", safe.type().name());
            JsonArray inArr = new JsonArray();
            inArr.add(safe.in().x()); inArr.add(safe.in().y()); inArr.add(safe.in().z());
            o.add("in", inArr);
            JsonArray outArr = new JsonArray();
            outArr.add(safe.out().x()); outArr.add(safe.out().y()); outArr.add(safe.out().z());
            o.add("out", outArr);
            arr.add(o);
        }
        return arr;
    }

    private static List<HandleData> parseHandles(JsonElement el) {
        if (el == null || !el.isJsonArray()) return List.of();
        List<HandleData> out = new ArrayList<>();
        for (JsonElement item : el.getAsJsonArray()) {
            if (!item.isJsonObject()) { out.add(HandleData.VECTOR); continue; }
            JsonObject o = item.getAsJsonObject();
            HandleType type = HandleType.VECTOR;
            if (o.has("type") && o.get("type").isJsonPrimitive()) {
                try { type = HandleType.valueOf(o.get("type").getAsString().toUpperCase(Locale.ROOT)); }
                catch (IllegalArgumentException ignored) {}
            }
            out.add(new HandleData(type, parseVec3(o.get("in")), parseVec3(o.get("out"))));
        }
        return out;
    }

    private static Vec3d parseVec3(JsonElement el) {
        if (el != null && el.isJsonArray() && el.getAsJsonArray().size() >= 3) {
            JsonArray a = el.getAsJsonArray();
            double x = a.get(0).getAsDouble(), y = a.get(1).getAsDouble(), z = a.get(2).getAsDouble();
            if (Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)) return new Vec3d(x, y, z);
        }
        return Vec3d.ZERO;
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

    private static List<Vec3d> parsePointsArray(JsonArray pts) {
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
        return out;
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
        List<Vec3d> out = parsePointsArray(pts);
        var data = el.isJsonObject() ? el.getAsJsonObject() : new JsonObject();
        List<Double> fillets = parseFillets(data.get("fillets"));
        List<HandleData> handles = parseHandles(data.get("handles"));
        List<BranchData> branches = List.of();
        if (data.has("branches") && data.get("branches").isJsonArray()) {
            List<BranchData> parsed = new ArrayList<>();
            for (JsonElement be : data.getAsJsonArray("branches")) {
                if (!be.isJsonObject()) continue;
                JsonObject bo = be.getAsJsonObject();
                List<Vec3d> bpts = parsePointsArray(bo.has("points") && bo.get("points").isJsonArray() ? bo.getAsJsonArray("points") : null);
                boolean bclosed = bo.has("closed") && bo.get("closed").isJsonPrimitive() && bo.get("closed").getAsBoolean();
                boolean bsmooth = bo.has("smooth") && bo.get("smooth").isJsonPrimitive() && bo.get("smooth").getAsBoolean();
                List<Double> bfillets = parseFillets(bo.get("fillets"));
                List<HandleData> bhandles = parseHandles(bo.get("handles"));
                parsed.add(new BranchData(bpts, bclosed && bpts.size() > 2, bsmooth, bfillets, bhandles));
            }
            if (!parsed.isEmpty()) {
                branches = parsed;
                if (out.isEmpty()) {
                    BranchData b0 = parsed.getFirst();
                    out = b0.points();
                    closed = b0.closed();
                    smooth = b0.smooth();
                    fillets = b0.fillets();
                    handles = b0.handles();
                }
            }
        }
        return new OverrideData(out, closed && out.size() > 2, smooth,
            TerrainProfile.fromJson(data.getAsJsonObject("terrain")),
            new com.google.gson.Gson().fromJson(data.get("alignment"), AlignmentData.Settings.class),
            fillets, handles, branches);
    }

    /**
     * Computes a 3D fillet/bevel polyline from {@code control} points using per-vertex {@code radii}.
     * Each corner's tangent distance is clamped to at most 49% of the shorter adjacent segment length.
     * Works for 90° and arbitrary non-90° turns, including 3D sloped corners.
     */
    public static Curve applyFillets(List<Vec3d> control, boolean closed, List<Double> radii) {
        return applyFillets(control, closed, radii, 0);
    }

    public static Curve applyFillets(List<Vec3d> control, boolean closed, List<Double> radii, int arcStepsOverride) {
        int n = control.size();
        if (n < 3) return new Curve(control, closed);
        boolean isClosed = closed;
        List<Vec3d> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            double r = (radii != null && i < radii.size() && radii.get(i) != null) ? radii.get(i) : 0.0;
            boolean interior = isClosed || (i > 0 && i < n - 1);
            Vec3d p1 = control.get(i);
            if (!interior || r <= 1e-6) {
                out.add(p1);
                continue;
            }
            Vec3d p0 = control.get(Math.floorMod(i - 1, n));
            Vec3d p2 = control.get(Math.floorMod(i + 1, n));
            Vec3d vIn = p0.sub(p1);
            Vec3d vOut = p2.sub(p1);
            double lIn = vIn.length();
            double lOut = vOut.length();
            if (lIn < 1e-6 || lOut < 1e-6) {
                out.add(p1);
                continue;
            }
            Vec3d uIn = vIn.scale(1.0 / lIn);
            Vec3d uOut = vOut.scale(1.0 / lOut);
            double dot = Math.clamp(uIn.dot(uOut), -1.0, 1.0);
            double angle = Math.acos(dot);
            // Nearly straight or folded back: skip fillet
            if (angle < 1e-3 || angle > Math.PI - 1e-3) {
                out.add(p1);
                continue;
            }
            double halfAngle = angle * 0.5;
            double tanHalf = Math.tan(halfAngle);
            double maxT = 0.49 * Math.min(lIn, lOut);
            double t = Math.min(r / tanHalf, maxT);
            if (t < 1e-6) {
                out.add(p1);
                continue;
            }
            double effR = t * tanHalf;
            Vec3d t1 = p1.add(uIn.scale(t));
            Vec3d t2 = p1.add(uOut.scale(t));
            Vec3d bis = uIn.add(uOut);
            double bisLen = bis.length();
            if (bisLen < 1e-6) {
                out.add(p1);
                continue;
            }
            bis = bis.scale(1.0 / bisLen);
            Vec3d center = p1.add(bis.scale(effR / Math.sin(halfAngle)));
            Vec3d r1 = t1.sub(center);
            Vec3d r2 = t2.sub(center);
            double sweep = Math.PI - angle;
            double arcLen = effR * sweep;
            int steps = arcStepsOverride > 0
                    ? Math.clamp(arcStepsOverride, 2, 128)
                    : Math.clamp((int) Math.ceil(arcLen / 2.5), 3, 64);
            double r1Len = r1.length();
            double r2Len = r2.length();
            double cDot = r1Len > 1e-9 && r2Len > 1e-9 ? Math.clamp(r1.dot(r2) / (r1Len * r2Len), -1.0, 1.0) : 1.0;
            double omega = Math.acos(cDot);
            double sinOmega = Math.sin(omega);
            for (int s = 0; s <= steps; s++) {
                double f = (double) s / steps;
                Vec3d pt;
                if (sinOmega < 1e-6) {
                    pt = t1.add(t2.sub(t1).scale(f));
                } else {
                    double w1 = Math.sin((1.0 - f) * omega) / sinOmega;
                    double w2 = Math.sin(f * omega) / sinOmega;
                    pt = center.add(r1.scale(w1)).add(r2.scale(w2));
                }
                out.add(pt);
            }
        }
        return new Curve(out, isClosed);
    }

    /** Resolves effective relative in/out tangent handles for every vertex based on its {@link HandleType}. */
    public static List<HandleData> resolveHandles(List<Vec3d> control, boolean closed, List<HandleData> handles) {
        int n = control.size();
        List<HandleData> resolved = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            HandleData h = (handles != null && i < handles.size() && handles.get(i) != null)
                    ? handles.get(i) : HandleData.VECTOR;
            if (h.type() == HandleType.VECTOR) {
                resolved.add(HandleData.VECTOR);
            } else if (h.type() == HandleType.AUTO) {
                Vec3d curr = control.get(i);
                Vec3d prev = (closed || i > 0) ? control.get(Math.floorMod(i - 1, n)) : null;
                Vec3d next = (closed || i < n - 1) ? control.get(Math.floorMod(i + 1, n)) : null;
                Vec3d inV, outV;
                if (prev != null && next != null) {
                    Vec3d tangent = next.sub(prev).scale(1.0 / 6.0);
                    inV = tangent.scale(-1.0);
                    outV = tangent;
                } else if (next != null) {
                    outV = next.sub(curr).scale(1.0 / 3.0);
                    inV = outV.scale(-1.0);
                } else if (prev != null) {
                    inV = prev.sub(curr).scale(1.0 / 3.0);
                    outV = inV.scale(-1.0);
                } else {
                    inV = Vec3d.ZERO;
                    outV = Vec3d.ZERO;
                }
                resolved.add(new HandleData(HandleType.AUTO, inV, outV));
            } else {
                resolved.add(h);
            }
        }
        return resolved;
    }

    /** Tessellates a single {@link BranchData} respecting Bezier handles, fillets, or smooth Catmull-Rom. */
    public static Curve tessellateBranch(BranchData b, int smoothSteps) {
        if (b == null || b.points().isEmpty()) return EMPTY;
        List<Vec3d> pts = b.points();
        boolean closed = b.closed() && pts.size() > 2;
        int steps = Math.max(1, smoothSteps);
        List<Integer> ids = new ArrayList<>(pts.size());
        for (int i = 0; i < pts.size(); i++) ids.add(i);

        if (hasNonDefaultHandle(b.handles()) && pts.size() >= 2) {
            List<HandleData> resolved = resolveHandles(pts, closed, b.handles());
            List<Vec3d> inVecs = new ArrayList<>(pts.size());
            List<Vec3d> outVecs = new ArrayList<>(pts.size());
            for (HandleData h : resolved) {
                inVecs.add(h.in());
                outVecs.add(h.out());
            }
            return bezier(pts, inVecs, outVecs, closed, steps).controlled(pts, ids, steps, null);
        }
        if (hasNonZeroFillet(b.fillets()) && pts.size() >= 3) {
            return applyFillets(pts, closed, b.fillets(), 0);
        }
        if (b.smooth() && pts.size() >= 3) {
            return smooth(pts, closed, steps).controlled(pts, ids, steps, null);
        }
        return new Curve(pts, closed).controlled(pts, ids, 1, null);
    }

    /** Builds a {@link Curve} (including optional extra branches, fillets, Bezier handles, or smoothing) from JSON. */
    public static Curve fromOverrideJson(JsonElement el) {
        return fromOverrideJson(el, SMOOTH_STEPS);
    }

    static Curve fromOverrideJson(JsonElement el, int smoothSteps) {
        OverrideData data = parseOverride(el);
        return fromOverrideData(data, smoothSteps);
    }

    public static Curve fromOverrideData(OverrideData data, int smoothSteps) {
        if (data == null || data.points().isEmpty()) return EMPTY;
        List<BranchData> all = data.allBranches();
        Curve primary = tessellateBranch(all.getFirst(), smoothSteps);
        if (all.size() <= 1) return primary;
        List<Curve> extras = new ArrayList<>(all.size() - 1);
        for (int i = 1; i < all.size(); i++) {
            BranchData b = all.get(i);
            if (!b.points().isEmpty()) extras.add(tessellateBranch(b, smoothSteps));
        }
        return primary.withExtraBranches(extras);
    }
}
