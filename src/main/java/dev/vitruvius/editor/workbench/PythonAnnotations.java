package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.Diagnostic.*;
import dev.vitruvius.editor.workbench.PyScript.Builtin;
import dev.vitruvius.editor.workbench.PyScript.PyObject;
import dev.vitruvius.editor.workbench.PyScript.Tuple;
import java.util.*;

/**
 * What a script declares besides blocks: {@code guides}, {@code handles} and {@code validation}, and {@code curve1}, the
 * curve wired into it. These objects only collect data while the script runs. The viewport works from that data, so a script
 * never runs for a mouse event or a frame.
 */
final class PythonAnnotations {
    private PythonAnnotations() {}

    // ------------------------------------------------------------------ reading arguments

    /** Positional and named arguments under the names a function declares. */
    private static final class Args {
        final String fn; final Map<String,Object> values = new LinkedHashMap<>(); final PyScript py; final Set<String> read = new HashSet<>();
        Args(PyScript py, String fn, List<Object> args, Map<String,Object> kw, String... names) {
            this.py = py; this.fn = fn;
            if (args.size() > names.length) throw new IllegalArgumentException(fn + "() takes at most " + names.length + " positional arguments: " + String.join(", ", names));
            for (int i = 0; i < args.size(); i++) values.put(names[i], args.get(i));
            for (var e : kw.entrySet()) if (values.put(e.getKey(), e.getValue()) != null) throw new IllegalArgumentException(fn + "() got " + e.getKey() + " twice");
        }
        boolean has(String k) { return get(k) != null; }
        Object get(String k) { read.add(k); return values.get(k); }
        Object need(String k) { Object v = get(k); if (v == null) throw new IllegalArgumentException(fn + "() needs " + k); return v; }
        String text(String k, String fallback) { Object v = get(k); return v == null ? fallback : PyScript.str(v); }
        double number(String k, double fallback) { Object v = get(k); return v == null ? fallback : finite(v, k); }
        Double limit(String k) { Object v = get(k); return v == null ? null : finite(v, k); }
        private double finite(Object v, String k) {
            double d = PyScript.num(v);
            if (!Double.isFinite(d)) throw new IllegalArgumentException(fn + "(): " + k + " must be a finite number");
            return d;
        }
        boolean flag(String k, boolean fallback) { Object v = get(k); return v == null ? fallback : truth(v); }
        Vec3d vector(String k, Vec3d fallback) { Object v = get(k); return v == null ? fallback : PythonAnnotations.vector(py, v, fn + "(): " + k); }
        Vec3d direction(String k, Vec3d fallback) { Object v = get(k); return v == null ? fallback : PythonAnnotations.direction(py, v, fn + "(): " + k); }
        int color(String k, int fallback) { Object v = get(k); return v == null ? fallback : PythonAnnotations.color(v); }
        List<Object> list(String k) {
            Object v = get(k);
            if (v == null) return List.of();
            if (v instanceof Number || v instanceof String) return List.of(v);
            List<Object> out = new ArrayList<>();
            for (Object o : py.iterate(v)) out.add(o);
            return out;
        }
        List<Integer> indices(String k) { return list(k).stream().map(o -> (int) finite(o, k)).toList(); }
        /** A misspelt option would silently do nothing: name it instead. */
        void done() {
            for (String k : values.keySet()) if (!read.contains(k)) throw new IllegalArgumentException(fn + "() has no option '" + k + "'. It takes " + new TreeSet<>(read));
        }
    }

    static boolean truth(Object v) { return switch (v) { case null -> false; case Boolean b -> b; case Number n -> n.doubleValue() != 0; case String s -> !s.isEmpty(); default -> true; }; }

    static Vec3d vector(PyScript py, Object v, String what) {
        if (v instanceof String || v instanceof Number) throw new IllegalArgumentException(what + " needs (x, y, z)");
        List<Object> items = new ArrayList<>();
        for (Object o : py.iterate(v)) items.add(o);
        if (items.size() != 3) throw new IllegalArgumentException(what + " needs (x, y, z)");
        Vec3d out = new Vec3d(PyScript.num(items.get(0)), PyScript.num(items.get(1)), PyScript.num(items.get(2)));
        if (!Double.isFinite(out.x()) || !Double.isFinite(out.y()) || !Double.isFinite(out.z())) throw new IllegalArgumentException(what + " must be finite");
        return out;
    }
    static Vec3d direction(PyScript py, Object v, String what) {
        if (!(v instanceof String s)) {
            Vec3d d = vector(py, v, what);
            if (d.length() < 1e-9) throw new IllegalArgumentException(what + " cannot be zero");
            return d.normalize();
        }
        return switch (s.strip().toLowerCase(Locale.ROOT)) {
            case "x", "+x", "east" -> new Vec3d(1, 0, 0); case "-x", "west" -> new Vec3d(-1, 0, 0);
            case "y", "+y", "up" -> Vec3d.UP; case "-y", "down" -> new Vec3d(0, -1, 0);
            case "z", "+z", "south" -> new Vec3d(0, 0, 1); case "-z", "north" -> new Vec3d(0, 0, -1);
            default -> throw new IllegalArgumentException(what + ": '" + s + "' is no direction. Use x, -x, up, north... or (x, y, z)");
        };
    }
    private static final Map<String,Integer> COLORS = Map.ofEntries(Map.entry("red", 0xF05050), Map.entry("green", 0x4DF0A0), Map.entry("blue", 0x4F8FE0),
            Map.entry("yellow", 0xFFE066), Map.entry("orange", 0xFF9F43), Map.entry("cyan", 0x4DE8F0), Map.entry("white", 0xFFFFFF), Map.entry("purple", 0xB388FF),
            Map.entry("pink", 0xFF80B0), Map.entry("gray", 0x9AA5B1), Map.entry("black", 0x101418), Map.entry("amber", 0xFFC04D));
    static int color(Object v) {
        if (v instanceof Number n) return n.intValue() & 0xFFFFFF;
        String s = PyScript.str(v).strip().toLowerCase(Locale.ROOT);
        Integer named = COLORS.get(s);
        if (named != null) return named;
        try { return Integer.parseInt(s.startsWith("#") ? s.substring(1) : s, 16) & 0xFFFFFF; }
        catch (NumberFormatException e) { throw new IllegalArgumentException("Unknown colour '" + s + "': use \"#4DF0A0\" or one of " + new TreeSet<>(COLORS.keySet())); }
    }

    private static Object whole(double v) { return v == Math.rint(v) && Math.abs(v) < 1e15 ? (Object) (long) v : (Object) v; }
    static Tuple tuple(Vec3d p) { return new Tuple(List.of(whole(p.x()), whole(p.y()), whole(p.z()))); }
    static Tuple tuple(Vec3i p) { return new Tuple(List.of((long) p.x(), (long) p.y(), (long) p.z())); }

    // ------------------------------------------------------------------ curve1

    static final class CurveObject implements PyObject {
        final Curve curve;
        private final PyScript py;
        private final Annotations notes;
        private final Origin source;
        private Route route;
        CurveObject(Curve curve, PyScript py) { this(curve, py, null, null); }
        CurveObject(Curve curve, PyScript py, Annotations notes, Origin source) {
            this.curve = curve; this.py = py; this.notes = notes; this.source = source;
        }
        Route route() { return route == null ? route = Route.of(curve) : route; }
        private static Map<Object, Object> frameDict(CurveAttachment.Frame f, boolean outOfRange) {
            Map<Object, Object> m = new LinkedHashMap<>();
            m.put("origin", tuple(f.origin()));
            m.put("tangent", tuple(f.tangent()));
            m.put("right", tuple(f.right()));
            m.put("up", tuple(f.up()));
            m.put("station", whole(f.station()));
            m.put("elevation", whole(f.elevation()));
            m.put("out_of_range", outOfRange);
            return m;
        }
        @Override public String typeName() { return "Curve"; }
        @Override public Object attribute(String name) {
            return switch (name) {
                case "points" -> new ArrayList<Object>(route().points.stream().map(PythonAnnotations::tuple).toList());
                case "branches" -> {
                    List<Object> out = new ArrayList<>();
                    for (Curve b : curve.allBranches()) {
                        out.add(new ArrayList<Object>(b.points().stream().map(PythonAnnotations::tuple).toList()));
                    }
                    yield out;
                }
                case "junctions" -> {
                    List<Object> out = new ArrayList<>();
                    for (Curve.Junction j : curve.junctions(1e-4)) {
                        Vec3d p = j.position();
                        List<Object> idxList = new ArrayList<>();
                        for (int bi : j.branchIndices()) idxList.add((long) bi);
                        out.add(new Tuple(List.of(whole(p.x()), whole(p.y()), whole(p.z()), idxList)));
                    }
                    yield out;
                }
                case "ids" -> new ArrayList<Object>(route().ids.stream().map(i -> (Object) (long) i).toList());
                case "path" -> new ArrayList<Object>(curve.points().stream().map(PythonAnnotations::tuple).toList());
                case "closed" -> curve.closed();
                case "length" -> whole(curve.length());
                case "segments" -> { List<Object> out = new ArrayList<>(); for (var s : route().segments) out.add(new SegmentObject(s)); yield out; }
                case "cells" -> { List<Object> out = new ArrayList<>(route().visits.size()); for (var v : route().visits) out.add(tuple(v.cell())); yield out; }
                case "owners" -> { List<Object> out = new ArrayList<>(route().visits.size()); for (var v : route().visits) out.add((long) v.segment()); yield out; }
                case "distances" -> { List<Object> out = new ArrayList<>(route().visits.size()); for (var v : route().visits) out.add(whole(v.distance())); yield out; }
                case "repeated" -> { List<Object> out = new ArrayList<>(); for (Vec3i c : route().repeated().keySet()) out.add(tuple(c)); yield out; }
                case "at" -> (Builtin) (a, k) -> { var in = new Args(py, "curve.at", a, k, "distance"); return tuple(curve.at(PyScript.num(in.need("distance")))); };
                case "trim" -> (Builtin) (a, k) -> {
                    var in = new Args(py, "curve.trim", a, k, "start", "end");
                    return new CurveObject(curve.trim(in.number("start", 0), in.number("end", curve.length())), py, notes, source);
                };
                case "frame" -> (Builtin) (a, k) -> {
                    var in = new Args(py, "curve.frame", a, k, "station");
                    double s = in.number("station", 0);
                    in.done();
                    return frameDict(CurveAttachment.frameAt(curve, s), false);
                };
                case "attach" -> (Builtin) (a, k) -> {
                    var in = new Args(py, "curve.attach", a, k, "id", "station", "offset");
                    String id = in.text("id", "attach");
                    double station = in.number("station", 0);
                    double offset = in.number("offset", 0);
                    Double minOff = in.limit("min_offset");
                    Double maxOff = in.limit("max_offset");
                    double lateral = in.number("lateral", 0);
                    double halfW = in.number("half_width", 0);
                    double clearance = in.number("clearance", 0);
                    String param = in.text("parameter", null);
                    in.done();
                    var att = new CurveAttachment.Attachment(id, curve, station, offset, minOff, maxOff, lateral, halfW, clearance, param);
                    if (notes != null) {
                        notes.add(att.toHandle(source));
                        notes.add(att.spanGuide(source));
                        for (Diagnostic d : CurveAttachment.validateSweep(List.of(att), null, null, source)) notes.add(d);
                    }
                    return frameDict(att.frame(), att.outOfRange());
                };
                case "count", "__len__" -> (Builtin) (a, k) -> (long) route().points.size();
                default -> throw new IllegalArgumentException("Curve has no attribute '" + name
                        + "'. It has points, branches, junctions, ids, segments, cells, owners, distances, repeated, path, length, closed, at(d), trim(start, end), frame(station), attach(...)");
            };
        }
    }
    private record SegmentObject(Route.Segment s) implements PyObject {
        @Override public String typeName() { return "Segment"; }
        @Override public Object attribute(String name) {
            return switch (name) {
                case "index" -> (long) s.index();
                case "first" -> (long) s.from();
                case "last" -> (long) s.to();
                case "start" -> tuple(s.start());
                case "end" -> tuple(s.end());
                case "length" -> whole(s.length());
                case "distance" -> whole(s.distance());
                case "direction" -> tuple(s.direction());
                case "axis" -> s.axis() < 0 ? null : (Object) "xyz".substring(s.axis(), s.axis() + 1);
                case "vertical" -> s.vertical();
                case "cells" -> { List<Object> out = new ArrayList<>(); for (Vec3i c : s.cells()) out.add(tuple(c)); yield out; }
                case "label" -> s.label();
                default -> throw new IllegalArgumentException("Segment has no attribute '" + name
                        + "'. It has index, first, last, start, end, length, distance, direction, axis, vertical, cells, label");
            };
        }
    }
    private static Curve curve(Args in, String key, Curve fallback) {
        Object v = in.get(key);
        if (v == null) return fallback;
        if (v instanceof CurveObject c) return c.curve;
        throw new IllegalArgumentException(in.fn + "(): " + key + " must be a curve such as curve1");
    }

    // ------------------------------------------------------------------ guides

    record Guides(Annotations notes, Origin source, PyScript py, int[] count) implements PyObject {
        @Override public String typeName() { return "guides"; }
        @Override public Object attribute(String name) {
            return switch (name) {
                case "line", "curve" -> (Builtin) (a, k) -> { var in = args(name, a, k, "points"); return add(in, Guide.Kind.LINE, path(in), null, 0); };
                case "arrow" -> (Builtin) (a, k) -> {
                    var in = args(name, a, k, "start", "end");
                    if (in.has("points")) return add(in, Guide.Kind.ARROW, path(in), null, in.number("spacing", 0));
                    Vec3d start = vector(py, in.need("start"), "guides.arrow(): start");
                    Vec3d end = in.has("end") ? in.vector("end", null) : start.add(in.direction("direction", new Vec3d(1, 0, 0)).scale(in.number("length", 1)));
                    return add(in, Guide.Kind.ARROW, List.of(start, end), null, in.number("spacing", 0));
                };
                case "label" -> (Builtin) (a, k) -> { var in = args(name, a, k, "position", "label"); return add(in, Guide.Kind.LABEL, List.of(vector(py, in.need("position"), "guides.label(): position")), null, 0); };
                case "point", "marker" -> (Builtin) (a, k) -> { var in = args(name, a, k, "position", "label"); return add(in, Guide.Kind.MARKER, List.of(vector(py, in.need("position"), "guides.point(): position")), null, in.number("size", 1)); };
                case "box" -> (Builtin) (a, k) -> { var in = args(name, a, k, "minimum", "maximum"); return add(in, Guide.Kind.BOX, List.of(vector(py, in.need("minimum"), "guides.box(): minimum"), vector(py, in.need("maximum"), "guides.box(): maximum")), null, 0); };
                case "ring" -> (Builtin) (a, k) -> { var in = args(name, a, k, "center", "axis", "radius"); return add(in, Guide.Kind.RING, List.of(vector(py, in.need("center"), "guides.ring(): center")), in.direction("axis", Vec3d.UP), in.number("radius", 1)); };
                case "dimension" -> (Builtin) (a, k) -> { var in = args(name, a, k, "start", "end", "label"); return add(in, Guide.Kind.DIMENSION, List.of(vector(py, in.need("start"), "guides.dimension(): start"), vector(py, in.need("end"), "guides.dimension(): end")), null, 0); };
                case "clear" -> (Builtin) (a, k) -> { notes.clearGuides(source); return null; };
                default -> throw new IllegalArgumentException("guides has no '" + name + "'. It has line, arrow, label, point, box, ring, dimension, curve, clear");
            };
        }
        private Args args(String fn, List<Object> a, Map<String,Object> k, String... names) { return new Args(py, "guides." + fn, a, k, names); }
        private List<Vec3d> path(Args in) {
            Object v = in.need("points");
            if (v instanceof CurveObject c) return c.curve.closed() ? closed(c.curve.points()) : c.curve.points();
            List<Vec3d> out = new ArrayList<>();
            for (Object o : py.iterate(v)) out.add(vector(py, o, in.fn + "(): a point"));
            return out;
        }
        private static List<Vec3d> closed(List<Vec3d> p) { List<Vec3d> out = new ArrayList<>(p); out.add(p.getFirst()); return out; }
        private Object add(Args in, Guide.Kind kind, List<Vec3d> points, Vec3d axis, double size) {
            boolean visible = in.flag("visible", true);
            Guide g = new Guide(in.text("id", kind.name().toLowerCase(Locale.ROOT) + count[0]++), kind, points, axis, size, in.text("label", ""), in.color("color", 0x4DF0A0),
                    in.number("width", 2), in.number("opacity", .9), in.flag("dashed", false), in.flag("flow", false), in.flag("closed", false), in.flag("xray", true), source, Placement.IDENTITY);
            in.done();
            if (visible && (points.size() > 1 || kind != Guide.Kind.LINE)) notes.add(g);
            return null;
        }
    }

    // ------------------------------------------------------------------ handles

    record Handles(Annotations notes, Origin source, PyScript py, Curve curve1) implements PyObject {
        @Override public String typeName() { return "handles"; }
        @Override public Object attribute(String name) {
            return switch (name) {
                case "axis" -> (Builtin) (a, k) -> {
                    var in = args(name, a, k, "id", "position", "axis", "parameter");
                    Handle h = start(in, Handle.Kind.AXIS);
                    Curve along = curve(in, "along", null);
                    if (along != null) { h.along = along.points(); h.position = in.vector("position", along.at(along.length())); }
                    else h.position = vector(py, in.need("position"), "handles.axis(): position");
                    h.axis = in.direction("axis", new Vec3d(1, 0, 0));
                    moves(in, h);
                    return add(in, h);
                };
                case "position" -> (Builtin) (a, k) -> {
                    var in = args(name, a, k, "id", "position", "parameter");
                    Handle h = start(in, Handle.Kind.POSITION);
                    h.position = vector(py, in.need("position"), "handles.position(): position");
                    h.axes = axes(in);
                    moves(in, h);
                    return add(in, h);
                };
                case "scale" -> (Builtin) (a, k) -> {
                    var in = args(name, a, k, "id", "position", "parameter");
                    Handle h = start(in, Handle.Kind.SCALE);
                    h.position = vector(py, in.need("position"), "handles.scale(): position");
                    h.axes = axes(in);
                    h.uniform = in.flag("uniform", in.get("parameter") instanceof String);
                    return add(in, h);
                };
                case "rotation" -> (Builtin) (a, k) -> {
                    var in = args(name, a, k, "id", "center", "axis", "parameter");
                    Handle h = start(in, Handle.Kind.ROTATION);
                    h.position = vector(py, in.need("center"), "handles.rotation(): center");
                    h.axis = in.direction("axis", Vec3d.UP);
                    h.radius = in.number("radius", 3);
                    h.snap = in.number("snap_degrees", 15);
                    return add(in, h);
                };
                case "radius" -> (Builtin) (a, k) -> {
                    var in = args(name, a, k, "id", "center", "axis", "radius", "parameter");
                    Handle h = start(in, Handle.Kind.RADIUS);
                    h.position = vector(py, in.need("center"), "handles.radius(): center");
                    h.axis = in.direction("axis", Vec3d.UP);
                    h.radius = PyScript.num(in.need("radius"));
                    return add(in, h);
                };
                case "toggle" -> (Builtin) (a, k) -> {
                    var in = args(name, a, k, "id", "position", "parameter");
                    Handle h = start(in, Handle.Kind.TOGGLE);
                    h.position = vector(py, in.need("position"), "handles.toggle(): position");
                    h.axis = in.direction("axis", h.axis);
                    return add(in, h);
                };
                case "direction", "choice" -> (Builtin) (a, k) -> {
                    var in = args(name, a, k, "id", "position", "parameter", "choices");
                    Handle h = start(in, name.equals("choice") ? Handle.Kind.CHOICE : Handle.Kind.DIRECTION);
                    h.position = vector(py, in.need("position"), "handles." + name + "(): position");
                    h.axis = in.direction("direction", h.axis);
                    List<String> choices = new ArrayList<>();
                    for (Object o : in.list("choices")) choices.add(o instanceof String s ? s : tupleText(o));
                    h.choices = choices;
                    return add(in, h);
                };
                case "curve" -> (Builtin) (a, k) -> {
                    var in = args(name, a, k, "id", "curve", "parameter");
                    Handle h = start(in, Handle.Kind.CURVE);
                    Curve c = curve(in, "curve", curve1);
                    if (c == null) throw new IllegalArgumentException("handles.curve() needs a curve: wire one into Curve 1 and pass curve=curve1");
                    h.along = c.control() == null ? c.points() : c.control().points();
                    h.curve = c.control() == null ? null : c.control().source();
                    h.position = h.along.isEmpty() ? Vec3d.ZERO : h.along.getFirst();
                    h.bindings = List.of();
                    in.get("parameter");
                    h.spline = spline(in);
                    return add(in, h);
                };
                case "connection" -> (Builtin) (a, k) -> {
                    var in = args(name, a, k, "id", "position", "direction");
                    Handle h = start(in, Handle.Kind.CONNECTION);
                    h.position = vector(py, in.need("position"), "handles.connection(): position");
                    h.axis = in.direction("direction", new Vec3d(1, 0, 0));
                    h.connectionType = in.text("connection_type", "");
                    h.role = in.text("role", "output").toLowerCase(Locale.ROOT);
                    if (!Set.of("input", "output", "both").contains(h.role)) throw new IllegalArgumentException("handles.connection(): role is input, output or both");
                    h.required = in.flag("required", false);
                    h.snapDistance = in.number("snap_distance", 1.5);
                    return add(in, h);
                };
                case "clear" -> (Builtin) (a, k) -> { notes.clearHandles(source); return null; };
                case "group" -> (Builtin) (a, k) -> {
                    var in = args(name, a, k, "name", "ids");
                    String group = PyScript.str(in.need("name"));
                    return each(in, h -> h.group = group);
                };
                case "visible" -> (Builtin) (a, k) -> { var in = args(name, a, k, "ids", "value"); boolean v = in.flag("value", true); return each(in, h -> h.visible = v); };
                case "enabled" -> (Builtin) (a, k) -> { var in = args(name, a, k, "ids", "value"); boolean v = in.flag("value", true); return each(in, h -> h.enabled = v); };
                case "transform" -> (Builtin) (a, k) -> {
                    var in = args(name, a, k, "offset", "turns", "ids");
                    Vec3i offset = in.vector("offset", Vec3d.ZERO).toVec3i();
                    var rotation = new GridRotation(0, (int) in.number("turns", 0), 0);
                    Placement move = Placement.of(p -> rotation.apply(p).add(offset));
                    return each(in, h -> h.frame = h.frame.then(move));
                };
                default -> throw new IllegalArgumentException("handles has no '" + name
                        + "'. It has axis, position, scale, rotation, radius, curve, toggle, direction, choice, connection, clear, group, transform, visible, enabled");
            };
        }
        private Args args(String fn, List<Object> a, Map<String,Object> k, String... names) { return new Args(py, "handles." + fn, a, k, names); }
        private String tupleText(Object o) { return vector(py, o, "a direction").format(); }
        /** Changes this script's handles: those named, or all of them. They are not published yet, so they may be edited in place. */
        private Object each(Args in, java.util.function.Consumer<Handle> edit) {
            Set<String> ids = new HashSet<>();
            for (Object o : in.list("ids")) ids.add(PyScript.str(o));
            boolean all = !in.has("ids");
            in.done();
            for (Handle h : notes.handles) if (source.equals(h.source) && (all || ids.remove(h.id))) edit.accept(h);
            if (!ids.isEmpty()) throw new IllegalArgumentException(in.fn + "(): no handle " + ids + " (declare it first)");
            return null;
        }
        /** {@code curve=curve1, points=[3]}: the handle moves control points of the curve instead of a parameter. */
        private void moves(Args in, Handle h) {
            if (!in.has("points")) return;
            Curve c = curve(in, "curve", curve1);
            if (c == null || c.control() == null) throw new IllegalArgumentException(in.fn + "(): points needs a curve with control points");
            List<Integer> ids = new ArrayList<>();
            for (int i : in.indices("points")) {
                if (i < 0 || i >= c.control().ids().size()) throw new IllegalArgumentException(in.fn + "(): there is no point " + i);
                ids.add(c.control().ids().get(i));
            }
            h.curve = c.control().source();
            h.curvePoints = List.copyOf(ids);
        }
        private static int axes(Args in) {
            String s = in.text("axes", "xyz").toLowerCase(Locale.ROOT);
            int mask = (s.contains("x") ? 1 : 0) | (s.contains("y") ? 2 : 0) | (s.contains("z") ? 4 : 0);
            if (mask == 0) throw new IllegalArgumentException(in.fn + "(): axes is some of \"xyz\"");
            return mask;
        }
        private Handle start(Args in, Handle.Kind kind) {
            Handle h = new Handle();
            h.kind = kind;
            h.source = source;
            h.id = PyScript.str(in.need("id"));
            if (h.id.isBlank()) throw new IllegalArgumentException(in.fn + "() needs an id");
            h.label = in.text("label", ""); h.tooltip = in.text("tooltip", ""); h.icon = in.text("icon", ""); h.group = in.text("group", "");
            h.color = in.color("color", h.color); h.hoverColor = in.color("hover_color", h.hoverColor); h.activeColor = in.color("active_color", h.activeColor);
            h.size = Math.clamp(in.number("size", 1), .1, 10); h.opacity = Math.clamp(in.number("opacity", 1), 0, 1);
            h.snap = Math.max(0, in.number("snap", 1));
            h.sensitivity = in.number("sensitivity", 1);
            h.minimum = in.limit("minimum"); h.maximum = in.limit("maximum");
            h.screenSize = in.flag("screen_size", true); h.visible = in.flag("visible", true); h.enabled = in.flag("enabled", true); h.xray = in.flag("xray", true);
            h.worldSpace = in.text("space", "local").equalsIgnoreCase("world");
            h.showWhen = in.flag("selected_only", false) ? Handle.ShowWhen.SELECTED : Handle.ShowWhen.ALWAYS;
            h.priority = (int) in.number("priority", 0);
            HandleMapping shared = mapping(in);
            List<Handle.Binding> binds = new ArrayList<>();
            bindings(in.get("parameter"), "value", shared, binds, in);
            for (Object extra : in.list("also")) {
                if (!(extra instanceof Map<?,?> m)) throw new IllegalArgumentException(in.fn + "(): also is a list of dicts like {\"parameter\": \"width\", \"scale\": 0.5}");
                Map<String,Object> kw = new LinkedHashMap<>();
                m.forEach((key, v) -> kw.put(PyScript.str(key), v));
                Args one = new Args(py, in.fn + " also", List.of(), kw);
                bindings(one.need("parameter"), one.text("channel", "value"), mapping(one), binds, one);
                one.done();
            }
            h.bindings = List.copyOf(binds);
            return h;
        }
        /** "length", ["px", "py", "pz"], or {"x": "px", "z": "pz"}. */
        private void bindings(Object p, String channel, HandleMapping mapping, List<Handle.Binding> out, Args in) {
            if (p == null) return;
            if (p instanceof String s) { out.add(new Handle.Binding(channel, s, mapping)); return; }
            if (p instanceof Map<?,?> m) { m.forEach((k, v) -> { if (v != null) out.add(new Handle.Binding(PyScript.str(k).toLowerCase(Locale.ROOT), PyScript.str(v), mapping)); }); return; }
            int i = 0;
            for (Object o : py.iterate(p)) {
                if (i > 2) throw new IllegalArgumentException(in.fn + "(): parameter takes at most three names, for x, y and z");
                if (o != null) out.add(new Handle.Binding("xyz".substring(i, i + 1), PyScript.str(o), mapping));
                i++;
            }
        }
        private HandleMapping mapping(Args in) {
            List<Object> remap = in.list("remap");
            List<Double> from = null, to = null;
            if (!remap.isEmpty()) {
                if (remap.size() != 2) throw new IllegalArgumentException(in.fn + "(): remap is ((from, to), (from, to))");
                from = pair(remap.get(0)); to = pair(remap.get(1));
            }
            String expression = in.text("expression", null);
            if (expression != null) Expression.parse(expression);
            return new HandleMapping(in.number("scale", 1), in.number("offset", 0), in.flag("invert", false), null, null, in.number("quantize", 0),
                    in.flag("round", false), in.flag("logarithmic", false), from, to, expression);
        }
        private List<Double> pair(Object o) {
            List<Double> out = new ArrayList<>();
            for (Object v : py.iterate(o)) out.add(PyScript.num(v));
            if (out.size() != 2) throw new IllegalArgumentException("A remap range is (from, to)");
            return out;
        }
        private static <T extends Enum<T>> T choice(Args in, String key, T fallback, Class<T> type) {
            String s = in.text(key, null);
            if (s == null) return fallback;
            try { return Enum.valueOf(type, s.strip().toUpperCase(Locale.ROOT).replace(' ', '_').replace('-', '_')); }
            catch (IllegalArgumentException e) { throw new IllegalArgumentException(in.fn + "(): " + key + " is one of " + Arrays.toString(type.getEnumConstants()).toLowerCase(Locale.ROOT)); }
        }
        private static SplineOptions spline(Args in) {
            String type = in.text("spline_type", null);
            boolean orthogonal = in.flag("orthogonal", type != null && type.equalsIgnoreCase("orthogonal"));
            var routing = choice(in, "routing", orthogonal ? SplineOptions.Routing.ORTHOGONAL_3D : SplineOptions.Routing.GRID, SplineOptions.Routing.class);
            var diagonal = choice(in, "diagonal", orthogonal ? SplineOptions.Diagonal.PRESERVE : SplineOptions.Diagonal.WARN, SplineOptions.Diagonal.class);
            boolean editable = in.flag("editable", true);
            int allowed = 0;
            for (var what : SplineOptions.Allow.values())
                if (in.flag("allow_" + (what == SplineOptions.Allow.SEGMENT ? "segment_edit" : what.name().toLowerCase(Locale.ROOT)), true) && editable) allowed |= what.bit();
            int shown = 0;
            for (var what : SplineOptions.Show.values()) {
                String key = "show_" + switch (what) { case NUMBERS -> "indices"; case XRAY -> "xray"; default -> what.name().toLowerCase(Locale.ROOT); };
                if (in.flag(key, (SplineOptions.DEFAULT_SHOWN & what.bit()) != 0)) shown |= what.bit();
            }
            int targets = SplineOptions.DEFAULT_TARGETS;
            if (in.has("snap_to")) {
                targets = 0;
                for (Object o : in.list("snap_to")) {
                    String s = PyScript.str(o).toUpperCase(Locale.ROOT);
                    try { targets |= SplineOptions.Snap.valueOf(s).bit(); }
                    catch (IllegalArgumentException e) { throw new IllegalArgumentException("handles.curve(): snap_to takes " + Arrays.toString(SplineOptions.Snap.values()).toLowerCase(Locale.ROOT)); }
                }
            }
            Set<SplineOptions.SplineType> types = type == null ? Set.of() : Set.of(switch (type.toLowerCase(Locale.ROOT)) {
                case "orthogonal" -> SplineOptions.SplineType.ORTHOGONAL; case "polyline" -> SplineOptions.SplineType.POLYLINE;
                case "bezier" -> SplineOptions.SplineType.BEZIER; case "catmull_rom", "catmull-rom", "smooth" -> SplineOptions.SplineType.CATMULL_ROM;
                default -> throw new IllegalArgumentException("handles.curve(): spline_type is polyline, orthogonal, bezier or catmull_rom"); });
            return new SplineOptions(routing, diagonal, in.number("snap", 1), targets, allowed, shown, in.flag("preserve_elevation", true), types);
        }
        private Object add(Args in, Handle h) {
            in.done();
            if (notes.handles.stream().anyMatch(o -> o.key().equals(h.key()))) throw new IllegalArgumentException(in.fn + "(): there is already a handle '" + h.id + "'. IDs must be unique");
            notes.add(h);
            return null;
        }
    }

    // ------------------------------------------------------------------ validation

    record Validation(Annotations notes, Origin source, PyScript py, Curve curve1) implements PyObject {
        @Override public String typeName() { return "validation"; }
        @Override public Object attribute(String name) {
            return switch (name) {
                case "error", "warning", "info" -> (Builtin) (a, k) -> report(args(name, a, k, "id", "title", "message"), Severity.valueOf(name.toUpperCase(Locale.ROOT)));
                case "point" -> (Builtin) (a, k) -> { var in = args(name, a, k, "point", "id", "title", "message"); in.values.put("points", in.need("point")); return report(in, severity(in)); };
                case "segment" -> (Builtin) (a, k) -> { var in = args(name, a, k, "segment", "id", "title", "message"); in.need("segment"); return report(in, severity(in)); };
                case "position" -> (Builtin) (a, k) -> { var in = args(name, a, k, "position", "id", "title", "message"); in.need("position"); return report(in, severity(in)); };
                case "bounds" -> (Builtin) (a, k) -> { var in = args(name, a, k, "minimum", "maximum", "id", "title", "message"); in.need("minimum"); in.need("maximum"); return report(in, severity(in)); };
                case "require" -> (Builtin) (a, k) -> {
                    var in = args(name, a, k, "condition", "id", "title", "message");
                    if (!in.values.containsKey("condition")) throw new IllegalArgumentException("validation.require() needs condition");
                    boolean met = truth(in.get("condition"));
                    if (!met) report(in, severity(in));
                    return met;
                };
                case "curve" -> (Builtin) (a, k) -> {
                    var in = args(name, a, k, "curve", "checks");
                    Curve c = curve(in, "curve", curve1);
                    if (c == null) throw new IllegalArgumentException("validation.curve() needs a curve");
                    EnumSet<RouteValidator.Check> checks = EnumSet.noneOf(RouteValidator.Check.class);
                    for (Object o : in.list("checks")) {
                        try { checks.add(RouteValidator.Check.valueOf(PyScript.str(o).toUpperCase(Locale.ROOT))); }
                        catch (IllegalArgumentException e) { throw new IllegalArgumentException("validation.curve(): checks takes " + Arrays.toString(RouteValidator.Check.values()).toLowerCase(Locale.ROOT)); }
                    }
                    if (checks.isEmpty()) checks.addAll(RouteValidator.Rules.BASIC.checks());
                    double minimum = in.number("minimum", 0);
                    int clearance = (int) in.number("clearance", 0);
                    if (minimum > 0) checks.add(RouteValidator.Check.LENGTH);
                    if (clearance > 0) checks.add(RouteValidator.Check.CLEARANCE);
                    in.done();
                    var found = RouteValidator.check(Route.of(c), new RouteValidator.Rules(checks, minimum, clearance, Severity.ERROR), source);
                    found.forEach(notes::add);
                    return found.stream().noneMatch(d -> d.severity() == Severity.ERROR);
                };
                case "sweep" -> (Builtin) (a, k) -> {
                    var in = args(name, a, k, "curve", "station", "half_width");
                    Curve c = curve(in, "curve", curve1);
                    if (c == null) throw new IllegalArgumentException("validation.sweep() needs a curve");
                    double station = in.number("station", 0);
                    double offset = in.number("offset", 0);
                    Double minOff = in.limit("min_offset");
                    Double maxOff = in.limit("max_offset");
                    double lateral = in.number("lateral", 0);
                    double halfW = in.number("half_width", 0);
                    double clearance = in.number("clearance", 0);
                    String param = in.text("parameter", null);
                    String id = in.text("id", "sweep");
                    in.done();
                    var att = new CurveAttachment.Attachment(id, c, station, offset, minOff, maxOff, lateral, halfW, clearance, param);
                    var found = CurveAttachment.validateSweep(List.of(att), null, null, source);
                    found.forEach(notes::add);
                    return found.stream().noneMatch(Diagnostic::blocks);
                };
                case "is_valid" -> (Builtin) (a, k) -> notes.diagnostics.stream().noneMatch(d -> d.severity() == Severity.ERROR);
                case "count" -> (Builtin) (a, k) -> (long) notes.diagnostics.size();
                case "clear" -> (Builtin) (a, k) -> { notes.clearDiagnostics(source); return null; };
                default -> throw new IllegalArgumentException("validation has no '" + name
                        + "'. It has error, warning, info, point, segment, position, bounds, require, curve, is_valid, count, clear");
            };
        }
        private Args args(String fn, List<Object> a, Map<String,Object> k, String... names) { return new Args(py, "validation." + fn, a, k, names); }
        private static Severity severity(Args in) {
            String s = in.text("severity", "error").toUpperCase(Locale.ROOT);
            try { return Severity.valueOf(s); } catch (IllegalArgumentException e) { throw new IllegalArgumentException(in.fn + "(): severity is error, warning or info"); }
        }
        private Object report(Args in, Severity severity) {
            in.get("point"); in.get("condition"); in.get("severity");
            String id = PyScript.str(in.need("id"));
            Curve c = curve(in, "curve", curve1);
            Route route = c == null ? null : Route.of(c);
            List<Integer> points = new ArrayList<>(in.indices("points")), segments = new ArrayList<>(in.indices("segments"));
            if (in.has("segment")) for (Object o : in.list("segment")) segments.add((int) PyScript.num(o));
            List<Vec3d> positions = new ArrayList<>();
            if (in.has("position")) positions.add(in.vector("position", null));
            for (Object o : in.list("positions")) positions.add(vector(py, o, in.fn + "(): a position"));
            if ((!points.isEmpty() || !segments.isEmpty()) && route == null) throw new IllegalArgumentException(in.fn + "(): points and segments need a curve");
            for (int s : segments) {
                if (s < 0 || s >= route.segments.size()) throw new IllegalArgumentException(in.fn + "(): there is no segment " + s);
                if (points.isEmpty() || in.has("segment")) { var seg = route.segments.get(s); if (!points.contains(seg.from())) points.add(seg.from()); if (!points.contains(seg.to())) points.add(seg.to()); }
            }
            List<Integer> ids = new ArrayList<>();
            for (int p : points) {
                if (p < 0 || p >= route.points.size()) throw new IllegalArgumentException(in.fn + "(): there is no point " + p);
                ids.add(route.ids.get(p));
                positions.add(route.points.get(p));
            }
            List<Vec3d> bounds = in.has("minimum") && in.has("maximum") ? List.of(in.vector("minimum", null), in.vector("maximum", null)) : List.of();
            List<Fix> fixes = new ArrayList<>();
            Object fix = in.get("fix");
            if (fix instanceof Map<?,?> || fix instanceof String) fixes.add(fix(in, fix, ids, route));
            else if (fix != null) for (Object o : py.iterate(fix)) fixes.add(fix(in, o, ids, route));
            boolean blocks = in.flag("block_placement", severity == Severity.ERROR);
            var d = new Diagnostic(id, severity, in.text("title", id), in.text("message", ""), source, route == null ? null : route.source, points, ids, segments,
                    positions, bounds, in.text("suggestion", ""), fixes, blocks, Placement.IDENTITY);
            in.done();
            notes.add(d);
            return null;
        }
        /** One of the editor's own corrections by name. A script cannot supply code to run. */
        private Fix fix(Args in, Object o, List<Integer> ids, Route route) {
            Map<String,Object> kw = new LinkedHashMap<>();
            if (o instanceof Map<?,?> m) m.forEach((k, v) -> kw.put(PyScript.str(k), v)); else kw.put("kind", o);
            Args f = new Args(py, in.fn + " fix", List.of(), kw);
            FixKind kind;
            try { kind = FixKind.valueOf(PyScript.str(f.need("kind")).toUpperCase(Locale.ROOT)); }
            catch (IllegalArgumentException e) { throw new IllegalArgumentException(in.fn + "(): fix kind is one of " + Arrays.toString(FixKind.values()).toLowerCase(Locale.ROOT)); }
            List<Integer> on = ids;
            if (f.has("points")) {
                on = new ArrayList<>();
                for (int p : f.indices("points")) {
                    if (route == null || p < 0 || p >= route.ids.size()) throw new IllegalArgumentException(in.fn + "(): the fix names a point that does not exist: " + p);
                    on.add(route.ids.get(p));
                }
            }
            String label = kind.name().charAt(0) + kind.name().substring(1).toLowerCase(Locale.ROOT).replace('_', ' ');
            Fix out = new Fix(kind, f.text("label", label), on, f.number("amount", 0), f.text("parameter", null));
            if (kind == FixKind.SET_PARAMETER && out.parameter() == null) throw new IllegalArgumentException(in.fn + "(): set_parameter needs parameter and amount");
            f.done();
            return out;
        }
    }
}
