package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.Diagnostic.*;
import java.util.*;

/**
 * Checks a curve in the order it is travelled. It works on the {@link Route}, not on the set of blocks the curve fills, so
 * it can tell a proper elevator from one that is run through twice, a crossing at another height from a real one, and a
 * doubled point from two points that happen to lie on the same spot later on.
 */
public final class RouteValidator {
    private RouteValidator() {}

    public enum Check { DUPLICATES, RETRACE, OVERLAP, CROSSING, DIAGONAL, GRID, LENGTH, CLEARANCE, COLLINEAR }
    /**
     * @param minimum   shortest segment allowed, in blocks (LENGTH)
     * @param clearance least distance between the centres of two runs that lie side by side (CLEARANCE); 2 leaves one
     *                  block between them, which both may share as a wall
     */
    public record Rules(Set<Check> checks, double minimum, int clearance, Severity diagonal) {
        public static final Rules BASIC = new Rules(EnumSet.of(Check.DUPLICATES, Check.RETRACE, Check.OVERLAP, Check.CROSSING), 0, 0, Severity.ERROR);
        /** What the editor shows for a Curve node by itself: only what its own routing mode asks for. */
        public static Rules editing(SplineOptions options) {
            EnumSet<Check> c = EnumSet.of(Check.DUPLICATES);
            if (options.routing().orthogonal()) { c.add(Check.RETRACE); c.add(Check.OVERLAP); c.add(Check.DIAGONAL); }
            if (options.routing().grid()) c.add(Check.GRID);
            return new Rules(c, 0, 0, Severity.WARNING);
        }
        boolean has(Check c) { return checks.contains(c); }
    }

    /** At most this many findings: a hopeless route should not bury its first problem. */
    static final int MOST = 64;

    private static final class Run {
        final Route route; final Rules rules; final Origin source;
        final List<Diagnostic> out = new ArrayList<>();
        /** Blocks already explained by a finding, and segment pairs already named. */
        final Set<Vec3i> explained = new HashSet<>();
        final Set<Long> pairs = new HashSet<>();
        Run(Route route, Rules rules, Origin source) { this.route = route; this.rules = rules; this.source = source; }

        void add(String kind, Severity severity, String title, String message, List<Integer> points, List<Integer> segments,
                 String suggestion, Fix... fixes) {
            if (out.size() >= MOST) return;
            List<Integer> ids = points.stream().map(route.ids::get).toList();
            out.add(new Diagnostic(kind + ids, severity, title, message, source, route.source, points, ids, segments,
                    points.stream().map(route.points::get).toList(), null, suggestion, List.of(fixes), severity == Severity.ERROR, Placement.IDENTITY));
        }
        Fix fix(FixKind kind, String label, double amount, int... points) {
            return new Fix(kind, label, Arrays.stream(points).mapToObj(route.ids::get).toList(), amount, null);
        }
        boolean pair(int a, int b) { return pairs.add((long) Math.min(a, b) << 32 | Math.max(a, b)); }
    }

    public static List<Diagnostic> check(Route route, Rules rules, Origin source) {
        Run r = new Run(route, rules, source);
        List<Route.Segment> real = route.segments.stream().filter(s -> s.length() > SplineRouting.EPS).toList();
        if (rules.has(Check.DUPLICATES)) duplicates(r);
        if (rules.has(Check.RETRACE)) retraced(r, real);
        if (rules.has(Check.OVERLAP) || rules.has(Check.CROSSING)) meetings(r, real);
        if (rules.has(Check.DIAGONAL)) for (var s : real) if (s.axis() < 0) {
            List<String> axes = new ArrayList<>();
            for (int i = 0; i < 3; i++) if (Math.abs(s.end().get(i) - s.start().get(i)) > SplineRouting.EPS) axes.add("XYZ".substring(i, i + 1));
            r.add("diagonal", rules.diagonal(), "Segment " + s.label() + " is diagonal", "It changes " + String.join(" and ", axes) + " at once.",
                    List.of(s.from(), s.to()), List.of(s.index()), "Add a corner, or move a point so that only one of them changes.",
                    r.fix(FixKind.INSERT_CORNER, "Insert a corner", 0, s.from(), s.to()));
        }
        if (rules.has(Check.GRID)) for (int i = 0; i < route.points.size(); i++) {
            Vec3d p = route.points.get(i);
            if (p.distance(Vec3d.of(p.toVec3i())) > SplineRouting.EPS)
                r.add("grid", Severity.WARNING, "Point " + i + " is off the block grid", "It lies at " + p.format() + ".", List.of(i), List.of(),
                        "Move it to whole coordinates.", r.fix(FixKind.SNAP_TO_GRID, "Snap to the grid", 1, i));
        }
        if (rules.has(Check.LENGTH)) for (var s : real) if (s.length() < rules.minimum() - SplineRouting.EPS) {
            double missing = rules.minimum() - s.length();
            r.add("short", Severity.ERROR, "Segment " + s.label() + " is too short", "It is " + blocks(s.length()) + " long and needs " + blocks(rules.minimum()) + ".",
                    List.of(s.from(), s.to()), List.of(s.index()), "Extend the segment by " + blocks(missing) + ".",
                    r.fix(FixKind.EXTEND_SEGMENT, "Extend by " + blocks(missing), missing, s.from(), s.to()));
        }
        if (rules.has(Check.CLEARANCE) && rules.clearance() > 1) clearance(r);
        if (rules.has(Check.COLLINEAR)) for (int id : SplineRouting.redundant(new SplineData(route.points, route.ids, Map.of(), false, 0))) {
            int i = route.ids.indexOf(id);
            r.add("collinear", Severity.INFO, "Point " + i + " is not needed", "It lies in the middle of a straight run.", List.of(i), List.of(),
                    "Remove it to simplify the route.", r.fix(FixKind.REMOVE_COLLINEAR, "Remove the point", 0, i));
        }
        return r.out;
    }

    static String blocks(double n) { return Vec3d.fmt(n) + (Math.abs(n - 1) < 1e-9 ? " block" : " blocks"); }

    private static void duplicates(Run r) {
        for (var s : r.route.segments) if (s.length() <= SplineRouting.EPS)
            r.add("duplicate", Severity.ERROR, "Points " + s.from() + " and " + s.to() + " are at the same place",
                    "The segment between them has no length.", List.of(s.from(), s.to()), List.of(s.index()),
                    "Move Point " + s.to() + ", or remove it.", r.fix(FixKind.REMOVE_POINT, "Remove Point " + s.to(), 0, s.to()));
    }

    /** A segment that turns straight back over the one before it. */
    private static void retraced(Run r, List<Route.Segment> real) {
        for (int i = 0; i + 1 < real.size(); i++) {
            var a = real.get(i); var b = real.get(i + 1);
            if (a.direction().dot(b.direction()) > -1 + 1e-9) continue;
            r.pair(a.index(), b.index());
            b.cells().stream().filter(new HashSet<>(a.cells())::contains).forEach(r.explained::add);
            int p = a.from(), q = b.from(), back = b.to();
            boolean shaft = a.vertical(), same = r.route.points.get(p).distance(r.route.points.get(back)) < SplineRouting.EPS;
            String section = shaft ? "elevator shaft" : "section";
            String title = same ? "Point " + back + " overlaps Point " + p
                    : "Segment " + b.label() + " turns straight back over segment " + a.label();
            String next = shaft ? "Move Point " + back + " horizontally before " + (b.end().y() < b.start().y() ? "descending" : "ascending") + "."
                    : "Turn a corner at Point " + q + " before going back.";
            r.add("retrace", Severity.ERROR, title, "The route returns through the existing " + section + ".", List.of(p, q, back), List.of(a.index(), b.index()), next,
                    r.fix(FixKind.REMOVE_RETRACE, "Remove Point " + back + " and continue from Point " + q, 0, q, back),
                    r.fix(FixKind.MOVE_SHAFT, "Return two blocks further on", 2, p, q, back));
        }
    }

    /** Segments further apart along the route that share blocks: lying on each other, or crossing. */
    private static void meetings(Run r, List<Route.Segment> real) {
        Map<Integer,Integer> order = new HashMap<>();
        for (int i = 0; i < real.size(); i++) order.put(real.get(i).index(), i);
        Map<Long,List<Vec3i>> shared = new LinkedHashMap<>();
        Map<Vec3i,Set<Integer>> through = new LinkedHashMap<>();
        for (var s : real) for (Vec3i c : s.cells()) through.computeIfAbsent(c, k -> new LinkedHashSet<>()).add(s.index());
        for (var e : through.entrySet()) if (e.getValue().size() > 1) {
            Integer[] at = e.getValue().toArray(Integer[]::new);
            for (int i = 0; i < at.length; i++) for (int j = i + 1; j < at.length; j++)
                shared.computeIfAbsent((long) at[i] << 32 | at[j], k -> new ArrayList<>()).add(e.getKey());
        }
        boolean loop = r.route.curve.closed();
        // the pairs that share the most first, so a crossing block that is only the end of a longer overlap is not named again
        var pairs = new ArrayList<>(shared.entrySet());
        pairs.sort(Comparator.comparingInt(e -> -e.getValue().size()));
        for (var e : pairs) {
            var a = r.route.segments.get((int) (e.getKey() >> 32)); var b = r.route.segments.get((int) (long) e.getKey());
            int gap = order.get(b.index()) - order.get(a.index());
            if (gap == 1 || loop && gap == real.size() - 1 || r.pairs.contains(e.getKey())) continue;
            boolean over = a.axis() >= 0 && a.axis() == b.axis() && e.getValue().size() > 1;
            if (r.explained.containsAll(e.getValue())) continue;
            if (over ? !r.rules.has(Check.OVERLAP) : !r.rules.has(Check.CROSSING)) continue;
            r.pair(a.index(), b.index());
            r.explained.addAll(e.getValue());
            List<Integer> points = List.copyOf(new LinkedHashSet<>(List.of(a.from(), a.to(), b.from(), b.to())));
            Vec3i at = e.getValue().getFirst();
            if (over) r.add("overlap", Severity.ERROR, "Segment " + b.label() + " runs over segment " + a.label(),
                    "They share " + blocks(e.getValue().size()) + (a.vertical() ? " of the same shaft." : " of the same path."), points, List.of(a.index(), b.index()),
                    a.vertical() ? "Move one of the shafts sideways." : "Move one of them sideways, or to another height.");
            else r.add("crossing", Severity.ERROR, "Segment " + b.label() + " crosses segment " + a.label(),
                    "They meet at " + at.x() + ", " + at.y() + ", " + at.z() + ".", points, List.of(a.index(), b.index()),
                    "Lead one of them over or under the other.");
        }
    }

    /** Runs that lie side by side closer than the clearance, though the route between them is longer than that. */
    private static void clearance(Run r) {
        var visits = r.route.visits;
        Map<Long,int[]> found = new LinkedHashMap<>();
        for (var v : visits) for (int axis = 0; axis < 3; axis++) for (int d = 1; d < r.rules.clearance(); d++)
            for (int other : r.route.visits(v.cell().with(axis, v.cell().get(axis) + d))) {
                var w = visits.get(other);
                final int gap = d;
                if (Math.abs(w.index() - v.index()) <= d || w.segment() == v.segment()) continue;
                int a = Math.min(v.segment(), w.segment()), b = Math.max(v.segment(), w.segment());
                // a corner shorter than the clearance is met by its own neighbours: the pair around it carries the finding
                if (b - a < 2 || (r.route.curve.closed() && r.route.segments.size() - (b - a) < 2)) continue;
                int[] known = found.computeIfAbsent((long) a << 32 | b, k -> new int[]{gap});
                known[0] = Math.min(known[0], gap);
            }
        for (var e : found.entrySet()) {
            int i = (int) (e.getKey() >> 32), j = (int) (long) e.getKey(), distance = e.getValue()[0];
            if (r.pairs.contains(e.getKey())) continue;
            var a = r.route.segments.get(i); var b = r.route.segments.get(j);
            double missing = r.rules.clearance() - distance;
            boolean turn = j == i + 2 && a.axis() >= 0 && a.axis() == b.axis();
            var between = r.route.segments.get(i + 1);
            String text = distance == 1 ? "There is no block between them for a wall." : "There is only " + blocks(distance - 1) + " between them.";
            List<Integer> points = List.copyOf(new LinkedHashSet<>(List.of(a.from(), a.to(), b.from(), b.to())));
            if (turn) r.add("clearance", Severity.ERROR, "Segments " + a.label() + " and " + b.label() + " are too close", text, points, List.of(a.index(), b.index()),
                    "Extend segment " + between.label() + " by " + blocks(missing) + ".",
                    r.fix(FixKind.EXTEND_SEGMENT, "Extend segment " + between.label() + " by " + blocks(missing), missing, between.from(), between.to()));
            else r.add("clearance", Severity.ERROR, "Segments " + a.label() + " and " + b.label() + " are too close", text, points, List.of(a.index(), b.index()),
                    "Move them " + blocks(missing) + " further apart.");
        }
    }
}
