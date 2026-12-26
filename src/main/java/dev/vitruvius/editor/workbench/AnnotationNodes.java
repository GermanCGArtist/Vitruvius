package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.AssemblyGraph.Node;
import dev.vitruvius.editor.workbench.Diagnostic.Severity;
import dev.vitruvius.editor.workbench.GraphEvaluator.Geometry;
import java.util.*;

/** What the Guide, Handle, validation and curve measuring nodes compute, given their evaluated inputs. */
final class AnnotationNodes {
    private AnnotationNodes() {}

    static Guide guide(Node n, Origin here, Curve curve, Vec3d position, Vec3d end, double radius, Geometry geometry) {
        Guide.Spec s = n.guide;
        List<Vec3d> points;
        Vec3d axis = Vec3d.UP;
        double size = s.spacing;
        switch (s.kind) {
            case LINE, ARROW -> points = curve != null ? curve.points() : List.of(position, end);
            case DIMENSION -> points = curve != null && !curve.points().isEmpty() ? List.of(curve.points().getFirst(), curve.points().getLast()) : List.of(position, end);
            case BOX -> {
                if (n.inputs.containsKey("geometry") && !n.inputs.containsKey("position") && !n.inputs.containsKey("end")
                        && !(geometry.blocks.isEmpty() && geometry.regions.isEmpty())) {
                    Box b = geometry.bounds();
                    points = List.of(Vec3d.of(b.min()), Vec3d.of(b.maxExclusive()).sub(new Vec3d(1, 1, 1)));
                } else points = List.of(position, end);
            }
            case RING -> { points = List.of(position); axis = end; size = Math.max(0, radius); }
            default -> points = List.of(position);
        }
        return new Guide("guide", s.kind, points, axis, size, s.label, s.color, s.width, s.opacity, s.dashed, s.flow, curve != null && curve.closed(), s.xray, here, Placement.IDENTITY);
    }

    static Handle handle(Node n, Origin here, Curve curve, Vec3d position, Vec3d heading, double radius, boolean show) {
        Handle.Spec s = n.handle;
        Handle h = new Handle();
        h.kind = s.kind; h.source = here;
        h.id = s.handleId.isBlank() ? n.id : s.handleId;
        h.label = s.label.isBlank() ? n.name : s.label;
        h.tooltip = s.tooltip; h.icon = s.icon;
        h.color = s.color; h.hoverColor = s.hoverColor; h.activeColor = s.activeColor;
        h.size = Math.clamp(s.size, .1, 10); h.opacity = Math.clamp(s.opacity, 0, 1);
        h.snap = Math.max(0, s.snap); h.sensitivity = s.sensitivity;
        h.minimum = s.limitMin ? s.minimum : null; h.maximum = s.limitMax ? s.maximum : null;
        h.screenSize = s.screenSize; h.xray = s.xray; h.visible = s.visible && show; h.enabled = s.enabled;
        h.worldSpace = s.worldSpace; h.uniform = s.uniform; h.showWhen = s.showWhen; h.priority = s.priority; h.axes = s.axes == 0 ? 7 : s.axes;
        h.bindings = List.copyOf(s.binds);
        h.choices = List.copyOf(s.choices);
        h.role = s.role; h.connectionType = s.connectionType; h.required = s.required; h.snapDistance = s.snapDistance;
        h.position = position; h.radius = radius;
        h.axis = heading.length() < 1e-9 ? new Vec3d(1, 0, 0) : heading.normalize();
        boolean placed = n.inputs.containsKey("position") || n.refs.containsKey("position");
        if (s.kind == Handle.Kind.CURVE) {
            h.along = curve == null ? List.of() : curve.control() == null ? curve.points() : curve.control().points();
            h.curve = curve == null || curve.control() == null ? null : curve.control().source();
            h.spline = n.spline.options();
            if (!h.along.isEmpty()) h.position = h.along.getFirst();
        } else if (s.kind == Handle.Kind.AXIS && curve != null) {
            h.along = curve.points();
            if (!placed) h.position = curve.at(curve.length());
        }
        return h;
    }

    static List<Diagnostic> check(Node n, Origin here, Curve curve, Geometry geometry, Geometry support, Vec3d lo, Vec3d hi,
                                  double minimum, double condition, GraphEvaluator evaluator) {
        var s = n.check;
        List<Diagnostic> found = switch (s.kind) {
            case CURVE -> route(curve, RouteValidator.Rules.BASIC, here);
            case SEGMENT_LENGTH -> route(curve, rules(minimum, RouteValidator.Check.LENGTH), here);
            case ORTHOGONAL -> route(curve, rules(0, RouteValidator.Check.DIAGONAL), here);
            case OVERLAP -> route(curve, rules(0, RouteValidator.Check.RETRACE, RouteValidator.Check.OVERLAP), here);
            case SELF_INTERSECTION -> route(curve, rules(0, RouteValidator.Check.CROSSING), here);
            case CLEARANCE -> route(curve, rules(minimum, RouteValidator.Check.CLEARANCE), here);
            case BOUNDS -> bounds(here, geometry, lo, hi);
            case BLOCK_SUPPORT -> support(here, geometry, support, evaluator);
            case CONNECTION -> connections(here, geometry, s.role);
            case REPORT_WARNING, REPORT_ERROR -> condition == 0 ? List.of() : List.of(finding(here, "report", Severity.ERROR,
                    s.title.isBlank() ? n.name : s.title, s.message, List.of(lo), List.of(), s.suggestion));
            case HEADROOM -> StructuralValidator.headroom(here, geometry, minimum);
            case FLOATING_BLOCKS -> StructuralValidator.floatingBlocks(here, geometry);
            case MERGE_OVERLAPS -> StructuralValidator.mergeOverlaps(here, geometry);
            case BOT_SAFETY -> StructuralValidator.botSafety(here, geometry, minimum);
        };
        Severity want = s.kind == Annotations.CheckSpec.Kind.REPORT_ERROR ? Severity.ERROR : s.kind == Annotations.CheckSpec.Kind.REPORT_WARNING ? Severity.WARNING : s.severity;
        if (want == Severity.ERROR) return found;
        return found.stream().map(d -> d.severity() != Severity.ERROR ? d : new Diagnostic(d.id(), want, d.title(), d.message(), d.source(), d.curve(), d.points(),
                d.pointIds(), d.segments(), d.positions(), d.bounds(), d.suggestion(), d.fixes(), false, d.frame())).toList();
    }
    private static List<Diagnostic> route(Curve c, RouteValidator.Rules rules, Origin here) { return RouteValidator.check(Route.of(c), rules, here); }
    private static RouteValidator.Rules rules(double minimum, RouteValidator.Check... checks) {
        return new RouteValidator.Rules(EnumSet.copyOf(List.of(checks)), minimum, (int) Math.ceil(minimum), Severity.ERROR);
    }
    private static Diagnostic finding(Origin here, String id, Severity severity, String title, String message, List<Vec3d> positions, List<Vec3d> bounds, String suggestion) {
        return new Diagnostic(id, severity, title, message, here, null, List.of(), List.of(), List.of(), positions, bounds, suggestion, List.of(), severity == Severity.ERROR, Placement.IDENTITY);
    }

    private static List<Diagnostic> bounds(Origin here, Geometry g, Vec3d a, Vec3d b) {
        Vec3i lo = new Vec3i((int) Math.ceil(Math.min(a.x(), b.x())), (int) Math.ceil(Math.min(a.y(), b.y())), (int) Math.ceil(Math.min(a.z(), b.z())));
        Vec3i hi = new Vec3i((int) Math.floor(Math.max(a.x(), b.x())), (int) Math.floor(Math.max(a.y(), b.y())), (int) Math.floor(Math.max(a.z(), b.z())));
        int outside = 0;
        List<Vec3d> at = new ArrayList<>();
        for (Vec3i p : g.blocks.keySet())
            if (p.x() < lo.x() || p.y() < lo.y() || p.z() < lo.z() || p.x() > hi.x() || p.y() > hi.y() || p.z() > hi.z()) { outside++; if (at.size() < 32) at.add(Vec3d.of(p)); }
        if (outside == 0) return List.of();
        List<String> sides = new ArrayList<>();
        Box have = g.bounds();
        for (int i = 0; i < 3; i++) {
            int under = lo.get(i) - have.min().get(i), over = have.maxExclusive().get(i) - 1 - hi.get(i);
            if (under > 0) sides.add(RouteValidator.blocks(under) + " towards -" + "XYZ".charAt(i));
            if (over > 0) sides.add(RouteValidator.blocks(over) + " towards +" + "XYZ".charAt(i));
        }
        return List.of(finding(here, "bounds", Severity.ERROR, "Outside the allowed bounds", RouteValidator.blocks(outside) + " outside; the build sticks out " + String.join(", ", sides) + ".",
                at, List.of(Vec3d.of(lo), Vec3d.of(hi)), "Make it smaller, or move it inside."));
    }

    /** Connected pieces that rest neither on the support nor, without one, on the lowest layer of the build. */
    private static List<Diagnostic> support(Origin here, Geometry g, Geometry support, GraphEvaluator evaluator) {
        if (g.blocks.isEmpty()) return List.of();
        int floor = g.bounds().min().y();
        List<Vec3d> at = new ArrayList<>();
        int floating = 0;
        for (Geometry piece : evaluator.pieces(g)) {
            boolean held = false;
            for (Vec3i p : piece.blocks.keySet())
                if (support == null ? p.y() == floor : support.blocks.containsKey(p.add(new Vec3i(0, -1, 0)))) { held = true; break; }
            if (held) continue;
            floating++;
            if (at.size() < 32) at.add(Vec3d.of(piece.blocks.keySet().stream().min(Comparator.comparingInt(Vec3i::y)).orElseThrow()));
        }
        return floating == 0 ? List.of() : List.of(finding(here, "support", Severity.ERROR, floating == 1 ? "A piece floats" : floating + " pieces float",
                support == null ? "It touches neither the rest of the build nor its lowest layer." : "Nothing supports it from below.", at, List.of(), "Connect it, or put blocks underneath."));
    }

    private static List<Diagnostic> connections(Origin here, Geometry g, String role) {
        List<Diagnostic> out = new ArrayList<>();
        var sockets = g.notes.handles.stream().filter(h -> h.kind == Handle.Kind.CONNECTION).toList();
        if (sockets.stream().noneMatch(h -> h.role.equals(role) || h.role.equals("both")))
            out.add(finding(here, "missing", Severity.ERROR, "No " + role + " connection", "This part needs one to be joined to others.", List.of(), List.of(), "Add a Connection Handle with the role " + role + "."));
        for (int i = 0; i < sockets.size(); i++) for (int j = i + 1; j < sockets.size(); j++) {
            Handle a = sockets.get(i), b = sockets.get(j);
            if (a.worldPosition().distance(b.worldPosition()) > 1 + 1e-6) continue;
            String why = a.mismatch(b);
            if (why != null) out.add(finding(here, "mismatch " + a.id + " " + b.id, Severity.ERROR, a.label + " does not fit " + b.label, why + ".",
                    List.of(a.worldPosition(), b.worldPosition()), List.of(), "Turn one of them, or use matching types."));
        }
        return out;
    }

    static final List<String> MEASURES = List.of("length", "points", "segments", "segment_length", "distance", "blocks", "repeated");
    static double measure(Curve c, String what, int index) {
        Route r = Route.of(c);
        return switch (what) {
            case "points" -> r.points.size();
            case "segments" -> r.segments.size();
            case "segment_length" -> r.segments.isEmpty() ? 0 : r.segments.get(Math.clamp(index, 0, r.segments.size() - 1)).length();
            case "distance" -> r.segments.isEmpty() ? 0 : index >= r.segments.size() ? r.length : r.segments.get(Math.max(0, index)).distance();
            case "blocks" -> r.cells().size();
            case "repeated" -> r.repeated().size();
            default -> r.length;
        };
    }
    static final List<String> SAMPLES = List.of("position", "direction", "point", "end");
    static Vec3d sample(Curve c, String what, double at) {
        if (c.points().isEmpty()) return Vec3d.ZERO;
        return switch (what) {
            case "direction" -> {
                double total = c.length(), d = Math.clamp(at, 0, total);
                Vec3d v = c.at(Math.min(total, d + .01)).sub(c.at(Math.max(0, d - .01)));
                yield v.length() < 1e-9 ? new Vec3d(1, 0, 0) : v.normalize();
            }
            case "point" -> { var p = c.control() == null ? c.points() : c.control().points(); yield p.get(Math.clamp((int) Math.round(at), 0, p.size() - 1)); }
            case "end" -> c.closed() ? c.points().getFirst() : c.points().getLast();
            default -> c.at(at);
        };
    }
}
