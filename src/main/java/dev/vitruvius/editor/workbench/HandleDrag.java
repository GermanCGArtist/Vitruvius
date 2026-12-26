package dev.vitruvius.editor.workbench;

import java.util.*;

/**
 * One interaction with a handle: from grabbing it to letting go. It writes the bound parameters of the document and nothing
 * else, so the graph has no loop: the parameter changes, then the graph is evaluated as after any other edit. Every update is
 * worked out from the values at the start, and {@link #cancel} puts exactly those back.
 */
public final class HandleDrag {
    private record Part(Handle.Binding binding, ParamBinding target, Object start) {
        int axis() { return switch (binding.channel()) { case "x" -> 0; case "y" -> 1; case "z" -> 2; default -> -1; }; }
        HandleMapping mapping(Handle h) {
            HandleMapping m = binding.mapping().limited(h.minimum, h.maximum);
            return m.limited(target.minimum, target.maximum);
        }
    }

    public final Handle handle;
    private final List<Part> parts = new ArrayList<>();
    private final String problem;
    private boolean changed;
    /** The Curve node whose points this handle moves, and those points before the drag. */
    private AssemblyGraph.Node curveNode;
    private SplineData curveStart;
    private AssemblyGraph.Node curveBefore;

    public HandleDrag(AssemblyGraph root, Handle handle) {
        this.handle = handle;
        String why = null;
        if (!handle.enabled) why = "This handle is switched off";
        else if (handle.kind == Handle.Kind.CURVE) {
            if (handle.curve == null || handle.curve.find(root) == null) why = "This curve does not come from a Curve node, so it has no points to edit";
        } else if (!handle.curvePoints.isEmpty()) {
            curveNode = handle.curve == null ? null : handle.curve.find(root);
            if (curveNode == null || curveNode.op != AssemblyGraph.Op.CURVE) why = "This curve does not come from a Curve node, so it has no points to edit";
            else {
                curveStart = SplineData.of(curveNode);
                curveBefore = curveNode.copy();
                if (!new HashSet<>(curveStart.ids()).containsAll(handle.curvePoints)) why = "The point behind this handle is gone";
            }
        } else if (handle.bindings.isEmpty()) {
            if (handle.kind != Handle.Kind.CONNECTION) why = "Not bound to a parameter. Select its node and use Bind parameter";
        } else for (Handle.Binding b : handle.bindings) {
            ParamBinding p = ParamBinding.of(root, handle.source, b.path());
            if (!p.editable()) { why = p.problem; break; }
            if (p.kind == ParamBinding.Kind.BLOCK || p.kind == ParamBinding.Kind.CURVE) { why = p.label() + " cannot be changed by this handle"; break; }
            Part part = new Part(b, p, p.get());
            boolean vector = p.kind == ParamBinding.Kind.VECTOR;
            if (vector && handle.kind != Handle.Kind.POSITION && handle.kind != Handle.Kind.SCALE && handle.kind != Handle.Kind.DIRECTION && handle.kind != Handle.Kind.CONNECTION) {
                why = p.label() + " is a vector: bind one of its components (.x, .y, .z)"; break;
            }
            if (b.mapping().expression() != null) try { b.mapping().raw(1, 1); } catch (IllegalArgumentException e) { why = "Mapping expression: " + e.getMessage(); break; }
            parts.add(part);
        }
        problem = why;
    }

    /** Why the handle cannot be used, or null. */
    public String problem() { return problem; }
    public boolean changed() { return changed; }
    /** Whether this edits a curve rather than parameters. */
    public boolean movesCurve() { return curveNode != null; }
    public List<ParamBinding> targets() { return parts.stream().map(Part::target).toList(); }

    /** The step values snap to: the handle's, or with {@code free} (Ctrl) none; without a step, Ctrl snaps to whole values. */
    private double step(boolean fine, boolean free) {
        double s = handle.snap;
        if (free) return s > 0 ? 0 : 1;
        return fine ? s / 10 : s;
    }

    /** Axis, radius (blocks) and rotation (degrees) handles: the drag since the start. Returns whether a parameter changed. */
    public boolean drag(double amount, boolean fine, boolean free) {
        if (curveNode != null) return movePoints(handle.axis.scale(amount * handle.sensitivity), fine, free);
        double d = amount * handle.sensitivity;
        boolean any = false;
        for (Part p : parts) any |= put(p, number(p, d, step(fine, free)));
        return any;
    }
    /** Position and scale handles: the drag since the start in world blocks, already held to the grabbed axes. */
    public boolean drag(Vec3d world, boolean fine, boolean free) {
        Vec3d d = (handle.worldSpace ? world : handle.frame.localDirection(world)).scale(handle.sensitivity);
        if (curveNode != null) return movePoints(d, fine, free);
        boolean any = false;
        double step = step(fine, free);
        for (Part p : parts) {
            if (p.target.kind == ParamBinding.Kind.VECTOR) {
                Vec3d start = (Vec3d) p.start, v = start;
                double all = d.get(SplineRouting.dominant(d));
                for (int i = 0; i < 3; i++) {
                    double part = handle.uniform ? all : d.get(i);
                    if (part != 0) v = v.with(i, p.mapping(handle).apply(start.get(i), part, p.binding.mapping().quantize() > 0 ? -1 : step));
                }
                any |= put(p, v);
            } else {
                int axis = p.axis();
                double part = axis >= 0 && !handle.uniform ? d.get(axis) : d.get(SplineRouting.dominant(d));
                any |= put(p, number(p, part, step));
            }
        }
        return any;
    }
    /** Moves control points by the rules of their Curve node; right angles are kept even where the node only warns. */
    private boolean movePoints(Vec3d delta, boolean fine, boolean free) {
        if (problem != null) return false;
        SplineOptions own = curveNode.spline.options();
        SplineOptions rules = own.diagonal() == SplineOptions.Diagonal.WARN
                ? new SplineOptions(own.routing(), SplineOptions.Diagonal.PRESERVE, own.snap(), own.targets(), own.allowed(), own.shown(), own.preserveElevation(), own.types()) : own;
        double step = own.routing().grid() ? Math.max(own.snap() > 0 ? own.snap() : 1, handle.snap) : step(fine, free);
        Vec3d first = curveStart.point(handle.curvePoints.getFirst()), d = delta;
        for (int i = 0; i < 3; i++) if (Math.abs(d.get(i)) > SplineRouting.EPS) d = d.with(i, SplineRouting.snap(first.get(i) + d.get(i), step, 0) - first.get(i));
        Map<Integer,Vec3d> to = new LinkedHashMap<>();
        for (int id : handle.curvePoints) to.put(id, curveStart.point(id).add(d));
        SplineData next = SplineRouting.move(curveStart, to, rules);
        if (next.equals(SplineData.of(curveNode))) return false;
        next.applyTo(curveNode);
        return changed = true;
    }
    private Object number(Part p, double delta, double step) {
        double start = start(p);
        return p.mapping(handle).apply(start, delta, p.binding.mapping().quantize() > 0 ? -1 : step);
    }
    private double start(Part p) {
        double v = p.start instanceof Double d ? d : p.start instanceof Boolean b ? b ? 1 : 0 : 0;
        // on a path the handle cannot stand beyond the end: a length above it starts from where the handle is
        return handle.along.isEmpty() ? v : p.mapping(handle).limit(v);
    }

    /** A typed value for the first parameter (or the given axis of a vector); the others follow by their mappings. */
    public boolean enter(double value, int axis) {
        if (curveNode != null) {
            int i = axis >= 0 ? axis : SplineRouting.dominant(handle.axis);
            return movePoints(Vec3d.ZERO.with(i, value - curveStart.point(handle.curvePoints.getFirst()).get(i)), false, false);
        }
        if (parts.isEmpty()) return false;
        Part first = parts.stream().filter(p -> axis < 0 || p.axis() == axis || p.target.kind == ParamBinding.Kind.VECTOR).findFirst().orElse(parts.getFirst());
        if (first.target.kind == ParamBinding.Kind.VECTOR) {
            int i = Math.max(0, axis);
            return put(first, ((Vec3d) first.start).with(i, first.mapping(handle).limit(value)));
        }
        boolean any = put(first, first.mapping(handle).limit(value));
        // the drag that would give this value, for the parameters that move along
        if (parts.size() > 1 && first.axis() < 0 && first.binding.mapping().expression() == null && !first.binding.mapping().logarithmic()) {
            double unit = first.mapping(handle).raw(start(first), 1) - start(first);
            if (unit != 0) { double d = (value - start(first)) / unit; for (Part p : parts) if (p != first) any |= put(p, number(p, d, 0)); }
        }
        return any;
    }

    /** Toggle handles: the other state. */
    public boolean toggle() {
        boolean any = false;
        for (Part p : parts) any |= put(p, p.target.kind == ParamBinding.Kind.BOOL ? (Object) (start(p) == 0) : (Object) (start(p) == 0 ? 1.0 : 0.0));
        return any;
    }

    /** What a choice or direction handle offers: its own list, else the parameter's options or the usual directions. */
    public List<String> options() {
        if (!handle.choices.isEmpty()) {
            if (handle.kind == Handle.Kind.DIRECTION && handle.choices.size() == 1) switch (handle.choices.getFirst().toLowerCase(Locale.ROOT)) {
                case "horizontal", "cardinal" -> { return HORIZONTAL; }
                case "all", "faces" -> { return FACES; }
                default -> { }
            }
            return handle.choices;
        }
        if (!parts.isEmpty() && !parts.getFirst().target.choices.isEmpty()) return parts.getFirst().target.choices;
        if (handle.kind == Handle.Kind.DIRECTION) return HORIZONTAL;
        if (!parts.isEmpty()) {
            var m = parts.getFirst().mapping(handle);
            if (m.minimum() != null && m.maximum() != null && m.maximum() - m.minimum() <= 64) {
                List<String> out = new ArrayList<>();
                for (double v = m.minimum(); v <= m.maximum(); v++) out.add(Vec3d.fmt(v));
                return out;
            }
        }
        return List.of("Off", "On");
    }
    public static final List<String> HORIZONTAL = List.of("north", "east", "south", "west"), FACES = List.of("north", "east", "south", "west", "up", "down");

    /** The way an option of a direction handle points, in the handle's own space; null for a name that is no direction. */
    public static Vec3d direction(String option) {
        return switch (option.strip().toLowerCase(Locale.ROOT)) {
            case "north", "-z" -> new Vec3d(0, 0, -1); case "south", "z", "+z" -> new Vec3d(0, 0, 1);
            case "east", "x", "+x" -> new Vec3d(1, 0, 0); case "west", "-x" -> new Vec3d(-1, 0, 0);
            case "up", "y", "+y" -> Vec3d.UP; case "down", "-y" -> new Vec3d(0, -1, 0);
            default -> {
                String[] p = option.replaceAll("[()\\[\\]]", " ").trim().split("[,\\s]+");
                try { yield p.length == 3 ? new Vec3d(Double.parseDouble(p[0]), Double.parseDouble(p[1]), Double.parseDouble(p[2])).normalize() : null; }
                catch (NumberFormatException e) { yield null; }
            }
        };
    }
    /** The option in use now, or -1. */
    public int selected() {
        if (parts.isEmpty()) return -1;
        Object v = parts.getFirst().target.get();
        List<String> options = options();
        if (v instanceof Vec3d d) {
            for (int i = 0; i < options.size(); i++) { Vec3d o = direction(options.get(i)); if (o != null && o.distance(d.normalize()) < 1e-6) return i; }
            return -1;
        }
        double base = base(), n = v instanceof Boolean b ? b ? 1 : 0 : v instanceof Double x ? x : 0;
        int i = (int) Math.rint(n - base);
        return i >= 0 && i < options.size() ? i : -1;
    }
    /** Options without a list of their own count up from the lowest value. */
    private double base() {
        var p = parts.getFirst();
        return handle.choices.isEmpty() && p.target.choices.isEmpty() && handle.kind == Handle.Kind.CHOICE && p.mapping(handle).minimum() != null ? p.mapping(handle).minimum() : 0;
    }
    public boolean choose(int option) {
        List<String> options = options();
        if (option < 0 || option >= options.size()) return false;
        boolean any = false;
        for (Part p : parts) {
            if (p.target.kind == ParamBinding.Kind.VECTOR) { Vec3d d = direction(options.get(option)); if (d != null) any |= put(p, d); }
            else any |= put(p, p.target.kind == ParamBinding.Kind.BOOL ? (Object) (option != 0) : (Object) (base() + option));
        }
        return any;
    }

    private boolean put(Part p, Object value) {
        if (problem != null) return false;
        Object before = p.target.get();
        if (Objects.equals(before, value)) return false;
        p.target.set(value);
        boolean now = !Objects.equals(before, p.target.get());
        changed |= now;
        return now;
    }
    /** Puts back the values from before the interaction. */
    public void cancel() {
        if (curveNode != null) { curveNode.curvePoints = curveBefore.copy().curvePoints; curveNode.spline = curveBefore.spline.copy(); }
        for (Part p : parts) if (!Objects.equals(p.target.get(), p.start)) p.target.set(p.start);
        changed = false;
    }

    /** The current value, as shown next to the handle. */
    public String value() {
        if (curveNode != null && problem == null) {
            Vec3d at = SplineData.of(curveNode).point(handle.curvePoints.getFirst());
            return handle.kind == Handle.Kind.AXIS && SplineRouting.axis(Vec3d.ZERO, handle.axis) >= 0
                    ? "XYZ".charAt(SplineRouting.dominant(handle.axis)) + " " + Vec3d.fmt(at.get(SplineRouting.dominant(handle.axis))) : at.format();
        }
        if (parts.isEmpty()) return "";
        if (handle.kind == Handle.Kind.CHOICE || handle.kind == Handle.Kind.DIRECTION) { int i = selected(); return i < 0 ? "" : options().get(i); }
        StringJoiner out = new StringJoiner(", ");
        for (Part p : parts) {
            Object v = p.target.get();
            String text = switch (v) { case Vec3d d -> d.format(); case Boolean b -> b ? "on" : "off"; case Double d -> Vec3d.fmt(d); case null, default -> String.valueOf(v); };
            if (parts.size() == 1) return handle.kind == Handle.Kind.ROTATION && p.binding.mapping().scale() == 1 ? text + "°" : text;
            out.add((p.axis() >= 0 ? p.binding.channel().toUpperCase(Locale.ROOT) : p.target.label().replaceFirst(".* / ", "")) + " " + text);
        }
        return out.toString();
    }
}
