package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.workbench.SplineOptions.*;
import java.util.*;

/**
 * Spline edit mode without the mouse, keyboard or screen: which points are selected, the operation in progress, its axis
 * constraint and typed distance. The gizmo, the modal keys and the handles all drive this one object, so moving a point any
 * of these ways gives the same result.
 *
 * <p>{@link #base()} is the confirmed curve, {@link #data()} the provisional one while an operation runs. Cancelling an
 * operation drops the provisional value; the base was never touched.
 */
public final class SplineEditor {
    public enum Mode { VERTEX, SEGMENT, SPLINE }
    public enum Tool { GRAB, EXTRUDE, DUPLICATE, ROTATE, SCALE, DRAW }
    public enum Pivot {
        ACTIVE("Active point"), MEDIAN("Median"), BOUNDS("Bounding box centre"), CUSTOM("Custom");
        public final String label;
        Pivot(String label) { this.label = label; }
    }
    /** Where a new point goes when it is inserted after another. */
    public enum Insert {
        INHERIT("At the same place"), MIDPOINT("Middle of the next segment"), CONTINUE("Along the previous direction"), CURSOR("At the pointer");
        public final String label;
        Insert(String label) { this.label = label; }
    }

    private SplineData base, live;
    private SplineOptions options;
    private Mode mode = Mode.VERTEX;
    /** Selected points, or (segment mode) the points the selected spans start at; the active one was picked last. */
    private final LinkedHashSet<Integer> selected = new LinkedHashSet<>();
    private Integer active;
    private Tool tool;
    /** Free axes as bits (1 X, 2 Y, 4 Z). */
    private int axes = 7;
    private boolean constrained, absolute, fine, invertSnap;
    private final StringBuilder typed = new StringBuilder();
    private Vec3d raw = Vec3d.ZERO, target;
    private String targetName;
    private double amount;
    private int sign = 1;
    /** Points this operation adds, and those it moves with where they started. */
    private Integer added;
    private final Map<Integer,Vec3d> start = new LinkedHashMap<>();
    private final Set<Integer> selectedBefore = new LinkedHashSet<>();
    private Integer activeBefore;
    private SplineData stage;
    private boolean prepend;
    public Pivot pivot = Pivot.ACTIVE;
    public Vec3d customPivot = Vec3d.ZERO;
    /** Confirming an extrusion starts the next one. */
    public boolean continuous;
    private String note = "";

    public SplineEditor(SplineData data, SplineOptions options) { base = live = data; this.options = options; }

    public SplineData base() { return base; }
    public SplineData data() { return live; }
    public SplineOptions options() { return options; }
    public void options(SplineOptions options) { this.options = options; }
    public Mode mode() { return mode; }
    public Tool tool() { return tool; }
    public boolean busy() { return tool != null; }
    public Integer active() { return active; }
    /** Why the last request was refused or changed; empty when there is nothing to say. */
    public String note() { return note; }
    public int axes() { return axes; }
    public boolean constrained() { return constrained; }
    public boolean absolute() { return absolute; }
    public String typed() { return typed.toString(); }
    public String targetName() { return target == null ? null : targetName; }

    /** The curve changed outside (undo, the inspector): keep what still exists selected, and drop a running operation. */
    public void replace(SplineData data) {
        if (tool != null) end();
        base = live = data;
        selected.retainAll(data.ids());
        if (active != null && data.index(active) < 0) active = selected.isEmpty() ? null : last(selected);
    }

    // ------------------------------------------------------------------ selection

    private static Integer last(Collection<Integer> c) { Integer out = null; for (Integer i : c) out = i; return out; }

    /** The selected points: in segment mode both ends of each selected segment. */
    public Set<Integer> vertices() {
        if (mode == Mode.SPLINE) return new LinkedHashSet<>(live.ids());
        if (mode == Mode.VERTEX) return Collections.unmodifiableSet(selected);
        Set<Integer> out = new LinkedHashSet<>();
        for (int span : spans()) { out.add(live.ids().get(span)); out.add(live.ids().get(live.end(span))); }
        return out;
    }
    /** The selected spans (segment mode only). */
    public List<Integer> spans() {
        if (mode != Mode.SEGMENT) return List.of();
        return selected.stream().map(live::index).filter(i -> i >= 0 && i < live.spans()).sorted().toList();
    }
    public boolean selected(int id) { return vertices().contains(id); }

    public void mode(Mode next) {
        if (busy() || next == mode) return;
        Set<Integer> points = new LinkedHashSet<>(vertices());
        mode = next;
        selected.clear();
        if (next == Mode.VERTEX) selected.addAll(points);
        else if (next == Mode.SEGMENT)
            for (int s = 0; s < live.spans(); s++) if (points.contains(live.ids().get(s)) && points.contains(live.ids().get(live.end(s)))) selected.add(live.ids().get(s));
        active = selected.isEmpty() ? null : last(selected);
    }
    /** A click on a point; {@code toggle} adds or removes it. */
    public void click(int id, boolean toggle) {
        if (busy() || live.index(id) < 0) return;
        if (mode != Mode.VERTEX) mode(Mode.VERTEX);
        pick(id, toggle);
    }
    public void clickSpan(int span, boolean toggle) {
        if (busy() || span < 0 || span >= live.spans()) return;
        if (mode != Mode.SEGMENT) { mode = Mode.SEGMENT; selected.clear(); }
        pick(live.ids().get(span), toggle);
    }
    private void pick(int id, boolean toggle) {
        note = "";
        if (toggle && selected.remove(id)) { if (Objects.equals(active, id)) active = selected.isEmpty() ? null : last(selected); return; }
        if (!toggle) selected.clear();
        selected.remove(id);
        selected.add(id);
        active = id;
    }
    public void selectAll() {
        if (busy()) return;
        selected.clear();
        if (mode == Mode.SEGMENT) for (int s = 0; s < live.spans(); s++) selected.add(live.ids().get(s));
        else selected.addAll(live.ids());
        if (active == null || !selected.contains(active)) active = last(selected);
    }
    public void selectNone() { if (!busy()) { selected.clear(); active = null; note = ""; } }
    /** Box selection: the points (or in segment mode the spans, by their first point) that were inside. */
    public void selectBox(Collection<Integer> ids, boolean add) {
        if (busy()) return;
        if (!add) selected.clear();
        selected.addAll(ids);
        active = selected.isEmpty() ? null : last(selected);
    }

    // ------------------------------------------------------------------ operations

    /** Starts an operation on the selection; false (with a {@link #note}) when it cannot. */
    public boolean begin(Tool next) {
        if (busy()) cancel();
        note = "";
        prepend = false;
        added = null;
        start.clear();
        stage = base;
        selectedBefore.clear(); selectedBefore.addAll(selected);
        activeBefore = active;
        Allow need = next == Tool.EXTRUDE || next == Tool.DRAW ? Allow.EXTRUDE : next == Tool.DUPLICATE ? Allow.INSERT
                : mode == Mode.SEGMENT ? Allow.SEGMENT : Allow.MOVE;
        if (!options.allows(need)) return refuse(SplineOptions.refusal(need));
        switch (next) {
            case EXTRUDE -> {
                if (base.size() == 0) return refuse("Draw the first point before extruding");
                Integer from = active != null && mode == Mode.VERTEX ? active : base.ids().getLast();
                int i = base.index(from);
                if (base.closed() && base.size() > 2) return refuse("A closed curve has no end to extrude. Insert a point instead");
                if (i != 0 && i != base.size() - 1)
                    return refuse("Point " + i + " is inside the route, and this curve has one path. Insert a point, or select an end to extrude");
                prepend = i == 0 && base.size() > 1;
                Vec3d at = base.points().get(i);
                added = base.nextId();
                stage = base.inserted(prepend ? 0 : base.size(), at);     // starts exactly on the end it grows from
                start.put(added, at);
                mode = Mode.VERTEX;
                selected.clear(); selected.add(added); active = added;
            }
            case DUPLICATE -> {
                List<Integer> from = base.ids().stream().filter(vertices()::contains).toList();
                if (from.isEmpty()) return refuse("Select the points to duplicate");
                int at = base.index(from.getLast()) + 1;
                Set<Integer> copies = new LinkedHashSet<>();
                for (int id : from) {
                    copies.add(stage.nextId());
                    start.put(stage.nextId(), base.point(id));
                    stage = stage.inserted(at++, base.point(id));
                }
                mode = Mode.VERTEX;
                selected.clear(); selected.addAll(copies); active = last(copies);
            }
            case GRAB, ROTATE, SCALE -> {
                if (vertices().isEmpty()) return refuse("Select a point first");
                for (int id : base.ids()) if (vertices().contains(id)) start.put(id, base.point(id));
                if (next != Tool.GRAB && start.size() < 2) return refuse("Select two or more points to " + (next == Tool.ROTATE ? "rotate" : "scale"));
            }
            case DRAW -> { }
        }
        tool = next;
        axes = 7; constrained = false; absolute = false; typed.setLength(0); sign = 1;
        raw = Vec3d.ZERO; target = null; amount = next == Tool.SCALE ? 1 : 0;
        update();
        return true;
    }
    private boolean refuse(String why) { note = why; return false; }

    /** The point an operation turns around, and where the gizmo sits. */
    public Vec3d pivot() {
        if (pivot == Pivot.CUSTOM) return customPivot;
        Collection<Vec3d> at = tool == null || start.isEmpty() ? vertices().stream().map(live::point).toList() : start.values();
        if (at.isEmpty()) return null;
        if (pivot == Pivot.ACTIVE && active != null) {
            Vec3d own = tool == null ? live.index(active) >= 0 && mode == Mode.VERTEX ? live.point(active) : null : start.get(active);
            if (own != null) return own;
        }
        if (pivot == Pivot.BOUNDS) {
            Vec3d lo = null, hi = null;
            for (Vec3d p : at) {
                lo = lo == null ? p : new Vec3d(Math.min(lo.x(), p.x()), Math.min(lo.y(), p.y()), Math.min(lo.z(), p.z()));
                hi = hi == null ? p : new Vec3d(Math.max(hi.x(), p.x()), Math.max(hi.y(), p.y()), Math.max(hi.z(), p.z()));
            }
            return lo.add(hi).scale(.5);
        }
        Vec3d sum = Vec3d.ZERO;
        for (Vec3d p : at) sum = sum.add(p);
        return sum.scale(1.0 / at.size());
    }

    /** X, Y or Z during an operation: only that axis, or with {@code lock} everything but it. The same again frees it. */
    public void constrain(int axis, boolean lock) {
        int next = lock ? 7 & ~(1 << axis) : 1 << axis;
        if (constrained && axes == next) { axes = 7; constrained = false; }
        else { axes = next; constrained = true; }
        sign = 1;
        update();
    }
    /** A gizmo part or direction button: these axes, not toggled. */
    public void axes(int mask) { axes = mask == 0 ? 7 : mask & 7; constrained = axes != 7; sign = 1; update(); }
    /** One of the six directions: typed distances count along it. */
    public void direction(int axis, boolean positive) { axes = 1 << axis; constrained = true; sign = positive ? 1 : -1; update(); }

    /** A typed character of a distance; false when it is not one. */
    public boolean type(char c) {
        if (tool == null || tool == Tool.DRAW) return false;
        if (c >= '0' && c <= '9') typed.append(c);
        else if (c == '.' || c == ',') { if (typed.indexOf(".") >= 0) return true; typed.append('.'); }
        else if (c == '-') { if (typed.length() > 0 && typed.charAt(0) == '-') typed.deleteCharAt(0); else typed.insert(0, '-'); }
        else if (c == '=') absolute = !absolute;
        else return false;
        update();
        return true;
    }
    public void backspace() { if (typed.length() > 0) typed.setLength(typed.length() - 1); update(); }

    /** Pointer movement since the operation began, in blocks. {@code free}: Ctrl, which turns snapping round for now. */
    public void drag(Vec3d delta, boolean fine, boolean free) {
        raw = delta; this.fine = fine; invertSnap = free;
        update();
    }
    /** Pointer turn (degrees) or scale factor since the operation began. */
    public void turn(double amount, boolean fine, boolean free) { this.amount = amount; this.fine = fine; invertSnap = free; update(); }
    /** The place under the pointer that the active point snaps to, or null. */
    public void target(Vec3d at, String name) { target = at; targetName = name; update(); }

    private Double number() {
        String t = typed.toString();
        if (t.isEmpty() || t.equals("-") || t.equals(".") || t.equals("-.")) return null;
        try { return Double.parseDouble(t); } catch (NumberFormatException e) { return null; }
    }
    private boolean snapping() { return options.snap() > 0 && !(invertSnap && !options.routing().grid()); }
    private double step() { return fine && !options.routing().grid() ? options.snap() / 4 : options.snap(); }
    private double offset() { return !options.snapsTo(Snap.GRID) && options.snapsTo(Snap.CORNER) ? .5 : 0; }

    private double snap(double v) {
        double step = options.routing().grid() && options.snap() <= 0 ? 1 : step();
        if (options.snapsTo(Snap.GRID) && (options.snapsTo(Snap.HALF) || options.snapsTo(Snap.CORNER)) && step >= 1 && !options.routing().grid()) step = .5;
        else if (options.snapsTo(Snap.HALF) && !options.routing().grid()) step = Math.min(step, .5);
        return SplineRouting.snap(v, step, offset());
    }

    /** Works the provisional curve out again from the start of the operation: nothing accumulates between frames. */
    private void update() {
        if (tool == null) return;
        note = "";
        if (tool == Tool.DRAW) return;
        if (tool == Tool.ROTATE || tool == Tool.SCALE) { live = transformed(); return; }
        Vec3d from = start.get(active != null && start.containsKey(active) ? active : start.keySet().iterator().next());
        Vec3d delta = delta(from);
        Map<Integer,Vec3d> to = new LinkedHashMap<>();
        start.forEach((id, p) -> to.put(id, p.add(delta)));
        live = tool == Tool.GRAB ? SplineRouting.move(stage, to, options) : stage.moved(to);
        if (tool == Tool.GRAB && delta.length() > SplineRouting.EPS && live.equals(stage)) note = "Strict routing: this move would make a segment diagonal";
    }

    private Vec3d delta(Vec3d from) {
        int free = axes;
        boolean level = options.routing().level();
        if (level && (free & ~2) != 0) free &= ~2;
        if (level && free == 2) { note = "This curve stays level: Y is locked"; return Vec3d.ZERO; }
        Double number = number();
        if (number != null) {
            int axis = numberAxis(free);
            double want = absolute ? number : from.get(axis) + number * (constrained ? sign : numberSign(axis));
            double got = want;
            if (options.routing().grid()) {
                got = snap(want);
                if (Math.abs(got - want) > SplineRouting.EPS) note = Vec3d.fmt(want) + " is off the grid: snaps to " + Vec3d.fmt(got);
            }
            return Vec3d.ZERO.with(axis, got - from.get(axis));
        }
        if (target != null) {
            Vec3d d = target.sub(from);
            for (int i = 0; i < 3; i++) if ((free & 1 << i) == 0) d = d.with(i, 0);
            return orthogonal(d);
        }
        Vec3d d = fine ? raw.scale(.1) : raw;
        for (int i = 0; i < 3; i++) if ((free & 1 << i) == 0) d = d.with(i, 0);
        d = orthogonal(d);
        if (snapping() || options.routing().grid())
            for (int i = 0; i < 3; i++) if (Math.abs(d.get(i)) > SplineRouting.EPS) d = d.with(i, snap(from.get(i) + d.get(i)) - from.get(i));
        return d;
    }
    /** An extruded segment of an orthogonal route runs along the axis the pointer moved furthest on. */
    private Vec3d orthogonal(Vec3d d) {
        return tool == Tool.EXTRUDE && options.routing().orthogonal() && d.length() > SplineRouting.EPS ? SplineRouting.onAxis(d, SplineRouting.dominant(d)) : d;
    }
    /** The axis a typed distance means: the constraint, the way the pointer went, or the way the route was going. */
    private int numberAxis(int free) {
        for (int i = 0; i < 3; i++) if (free == 1 << i) return i;
        Vec3d hint = raw;
        if (hint.length() < SplineRouting.EPS && tool == Tool.EXTRUDE) hint = outward();
        for (int i = 0; i < 3; i++) if ((free & 1 << i) == 0) hint = hint.with(i, 0);
        if (hint.length() > SplineRouting.EPS) return SplineRouting.dominant(hint);
        return (free & 1) != 0 ? 0 : (free & 4) != 0 ? 2 : 1;
    }
    private int numberSign(int axis) {
        Vec3d hint = raw.length() < SplineRouting.EPS && tool == Tool.EXTRUDE ? outward() : raw;
        return hint.get(axis) < -SplineRouting.EPS ? -1 : 1;
    }
    /** The way the route runs out of the end that is being extruded. */
    private Vec3d outward() {
        if (base.size() < 2) return Vec3d.ZERO;
        return prepend ? base.points().getFirst().sub(base.points().get(1)).normalize()
                : base.points().getLast().sub(base.points().get(base.size() - 2)).normalize();
    }

    private SplineData transformed() {
        Vec3d at = pivot();
        Double number = number();
        Map<Integer,Vec3d> to = new LinkedHashMap<>();
        if (tool == Tool.ROTATE) {
            int axis = axes == 1 ? 0 : axes == 4 ? 2 : 1;
            double step = options.routing().orthogonal() ? 90 : fine ? 1 : 15;
            double angle = number != null ? number : !invertSnap || options.routing().orthogonal() ? Math.rint(amount / step) * step : amount;
            if (number != null && options.routing().orthogonal() && Math.abs(Math.rint(number / 90) * 90 - number) > 1e-6) {
                angle = Math.rint(number / 90) * 90;
                note = "Orthogonal routes turn by quarter turns: " + Vec3d.fmt(number) + "° becomes " + Vec3d.fmt(angle) + "°";
            }
            amountShown = angle;
            double a = angle;
            start.forEach((id, p) -> to.put(id, clean(HandleMath.rotate(p, at, axis, a))));
        } else {
            double f = number != null ? number : !invertSnap ? Math.rint(amount * (fine ? 100 : 10)) / (fine ? 100 : 10) : amount;
            amountShown = f;
            start.forEach((id, p) -> {
                Vec3d d = p.sub(at);
                for (int i = 0; i < 3; i++) if ((axes & 1 << i) != 0 && !(i == 1 && options.routing().level())) d = d.with(i, d.get(i) * f);
                to.put(id, clean(at.add(d)));
            });
        }
        if (options.routing().grid()) to.replaceAll((id, p) -> new Vec3d(snap(p.x()), snap(p.y()), snap(p.z())));
        return SplineRouting.move(stage, to, options);
    }
    private double amountShown;
    /** Rounds away the noise of a sine, so a quarter turn of whole coordinates gives whole coordinates. */
    private static Vec3d clean(Vec3d p) {
        double[] v = {p.x(), p.y(), p.z()};
        for (int i = 0; i < 3; i++) if (Math.abs(v[i] - Math.rint(v[i])) < 1e-9) v[i] = Math.rint(v[i]) + 0.0;
        return new Vec3d(v[0], v[1], v[2]);
    }

    /** Ends the operation and keeps its result; false when it changed nothing. */
    public boolean confirm() {
        if (tool == null) return false;
        Tool done = tool;
        String said = note;
        if (done == Tool.EXTRUDE && live.point(added).distance(start.get(added)) < SplineRouting.EPS) { cancel(); note = "Nothing extruded: the new point did not move"; return false; }
        boolean changed = !live.equals(base);
        base = live;
        end();
        note = said;
        selected.retainAll(live.ids());
        if (changed && done == Tool.EXTRUDE && continuous) begin(Tool.EXTRUDE);
        return changed;
    }
    /** Ends the operation; the curve and the selection are exactly as before it. */
    public void cancel() {
        if (tool == null) return;
        live = base;
        boolean restore = tool == Tool.EXTRUDE || tool == Tool.DUPLICATE;
        end();
        if (restore) { selected.clear(); selected.addAll(selectedBefore); active = activeBefore; }
        note = "";
    }
    private void end() {
        tool = null; typed.setLength(0); target = null; axes = 7; constrained = false; absolute = false; start.clear(); added = null; stage = null;
    }

    // ------------------------------------------------------------------ drawing

    /** Where a drawn point lands when the pointer is at {@code at}: snapped, and on one axis from the end when routing asks for it. */
    public Vec3d drawn(Vec3d at, boolean free) {
        invertSnap = free;
        Vec3d p = at;
        if (live.size() > 0) {
            Vec3d from = live.points().getLast();
            if (options.routing().level()) p = p.with(1, from.y());
            if (constrained) for (int i = 0; i < 3; i++) if ((axes & 1 << i) == 0) p = p.with(i, from.get(i));
            if (options.routing().orthogonal()) p = from.add(orthogonalDraw(p.sub(from)));
        }
        if (target != null) return p;
        if (snapping() || options.routing().grid()) p = new Vec3d(snap(p.x()), snap(p.y()), snap(p.z()));
        return p;
    }
    private static Vec3d orthogonalDraw(Vec3d d) { return d.length() < SplineRouting.EPS ? Vec3d.ZERO : SplineRouting.onAxis(d, SplineRouting.dominant(d)); }
    /** Adds a point at the end while drawing; a second click on the same place is ignored. */
    public boolean place(Vec3d at) {
        if (tool != Tool.DRAW || live.size() > 0 && live.points().getLast().distance(at) < SplineRouting.EPS) return false;
        int id = live.nextId();
        live = live.inserted(live.size(), at);
        mode = Mode.VERTEX;
        selected.clear(); selected.add(id); active = id;
        return true;
    }
    /** Takes the last drawn point back. */
    public void unplace() {
        if (tool == Tool.DRAW && live.size() > base.size()) {
            live = live.removed(List.of(live.ids().getLast()));
            selected.clear();
            active = live.size() == 0 ? null : live.ids().getLast();
            if (active != null) selected.add(active);
        }
    }

    // ------------------------------------------------------------------ one-step edits

    private boolean apply(SplineData next, Integer select) {
        if (busy() || next == null || next.equals(base)) return false;
        base = live = next;
        selected.retainAll(next.ids());
        if (active != null && next.index(active) < 0) active = null;
        if (select != null) { mode = Mode.VERTEX; selected.clear(); selected.add(select); active = select; }
        return true;
    }
    private boolean permitted(Allow what) { note = options.allows(what) ? "" : SplineOptions.refusal(what); return note.isEmpty(); }

    /**
     * A new point after point {@code id} (or at the end when null). INHERIT copies its coordinates exactly: a point is moved
     * from where it is, never from zero.
     */
    public boolean insertAfter(Integer id, Insert how, Vec3d cursor) {
        int i = id == null ? base.size() - 1 : base.index(id);
        if (!permitted(i == base.size() - 1 ? Allow.EXTRUDE : Allow.INSERT)) return false;
        if (i < 0) return apply(base.inserted(0, cursor != null && how == Insert.CURSOR ? cursor : Vec3d.ZERO), base.nextId());
        Vec3d here = base.points().get(i);
        Vec3d at = switch (how) {
            case INHERIT -> here;
            case MIDPOINT -> i < base.spans() ? middle(i) : here;
            case CONTINUE -> i == 0 ? here : here.add(base.points().get(i).sub(base.points().get(i - 1)));
            case CURSOR -> cursor == null ? here : cursor;
        };
        return apply(base.inserted(i + 1, at), base.nextId());
    }
    private Vec3d middle(int span) {
        Vec3d mid = base.points().get(span).add(base.vector(span).scale(.5));
        return options.routing().grid() ? new Vec3d(snap(mid.x()), snap(mid.y()), snap(mid.z())) : mid;
    }
    /** A point in the middle of a segment, which leaves the route as it is. */
    public boolean insertMidpoint(int span) {
        return permitted(Allow.INSERT) && span >= 0 && span < base.spans() && apply(base.inserted(span + 1, middle(span)), base.nextId());
    }
    public boolean subdivide(int span, int parts) {
        if (!permitted(Allow.INSERT) || span < 0 || span >= base.spans() || parts < 2) return false;
        Vec3d a = base.points().get(span), d = base.vector(span), before = a, end = a.add(d);
        SplineData next = base;
        int at = span + 1;
        for (int i = 1; i < Math.min(parts, 256); i++) {
            Vec3d p = a.add(d.scale((double) i / parts));
            if (options.routing().grid()) p = new Vec3d(snap(p.x()), snap(p.y()), snap(p.z()));
            if (p.distance(before) < SplineRouting.EPS || p.distance(end) < SplineRouting.EPS) continue;
            next = next.inserted(at++, p);
            before = p;
        }
        if (next == base) note = "The segment is too short to divide on the grid";
        return apply(next, null);
    }
    public boolean delete() {
        Set<Integer> doomed = new LinkedHashSet<>(vertices());
        if (!permitted(Allow.DELETE) || doomed.isEmpty()) return false;
        if (base.size() - doomed.size() < 2) { note = "A curve keeps at least two points"; return false; }
        int near = base.index(doomed.iterator().next());
        boolean done = apply(base.removed(doomed), null);
        if (done) { int id = base.ids().get(Math.clamp(near - 1, 0, base.size() - 1)); mode = Mode.VERTEX; selected.clear(); selected.add(id); active = id; }
        return done;
    }
    /** Removes points in the middle of straight runs: among the selected ones, or everywhere when fewer than two are. */
    public boolean dissolve() {
        if (!permitted(Allow.DELETE)) return false;
        List<Integer> doomed = new ArrayList<>(SplineRouting.redundant(base));
        if (vertices().size() > 1) doomed.retainAll(vertices());
        if (doomed.isEmpty()) { note = "No redundant points"; return false; }
        return apply(base.removed(doomed), null);
    }
    public boolean reverse() { return permitted(Allow.MOVE) && apply(base.reversed(), null); }
    public boolean toggleClosed() { return permitted(Allow.SEGMENT) && base.size() > 2 && apply(base.withClosed(!base.closed()), null); }
    /** Puts the selected points on the active point's coordinate on one axis. */
    public boolean align(int axis) {
        if (!permitted(Allow.MOVE) || active == null || vertices().size() < 2) { if (note.isEmpty()) note = "Select two or more points to align"; return false; }
        double v = base.point(active).get(axis);
        Map<Integer,Vec3d> to = new LinkedHashMap<>();
        for (int id : vertices()) to.put(id, base.point(id).with(axis, v));
        return apply(SplineRouting.move(base, to, options), null);
    }
    /** Gives a segment an exact length; the rest of the route moves along and keeps its shape. */
    public boolean length(int span, double length) {
        if (!permitted(Allow.SEGMENT) || span < 0 || span >= base.spans() || base.end(span) == 0) return false;
        Vec3d d = base.vector(span);
        if (d.length() < SplineRouting.EPS || !(length > 0) || !Double.isFinite(length)) { note = "A segment needs a direction and a length above 0"; return false; }
        double want = options.routing().grid() ? Math.max(options.snap() > 0 ? options.snap() : 1, snap(length)) : length;
        if (Math.abs(want - length) > SplineRouting.EPS) note = Vec3d.fmt(length) + " is off the grid: used " + Vec3d.fmt(want);
        String said = note;
        boolean done = apply(base.shifted(span + 1, d.normalize().scale(want - d.length())), null);
        note = said;
        return done;
    }
    public boolean tangentType(SplineData.TangentType type) {
        if (!permitted(Allow.MOVE) || vertices().isEmpty()) return false;
        SplineData next = base;
        for (int id : vertices()) { var t = base.tangent(base.index(id)); next = next.withTangent(id, new SplineData.Tangent(type, t.in(), t.out())); }
        return apply(next, null);
    }
    /** Moves one Bezier handle; an aligned point keeps the other one opposite. */
    public static SplineData tangent(SplineData data, int id, boolean outgoing, Vec3d offset) {
        var t = data.tangent(data.index(id));
        var type = t.type() == SplineData.TangentType.AUTOMATIC ? SplineData.TangentType.ALIGNED
                : t.type() == SplineData.TangentType.VECTOR ? SplineData.TangentType.FREE : t.type();
        Vec3d in = outgoing ? t.in() : offset, out = outgoing ? offset : t.out();
        if (type == SplineData.TangentType.ALIGNED && offset.length() > SplineRouting.EPS) {
            if (outgoing) in = offset.normalize().scale(-t.in().length()); else out = offset.normalize().scale(-t.out().length());
        }
        return data.withTangent(id, new SplineData.Tangent(type, in, out));
    }

    // ------------------------------------------------------------------ what the viewport tells the player

    /** The operation as short lines: what it is, its axis, the distance, the position and the snapping. */
    public List<String> hud() {
        if (tool == null) return List.of();
        List<String> out = new ArrayList<>();
        out.add(switch (tool) { case GRAB -> mode == Mode.SEGMENT ? "Move segment" : "Move"; case EXTRUDE -> "Extrude"; case DUPLICATE -> "Duplicate";
            case ROTATE -> "Rotate"; case SCALE -> "Scale"; case DRAW -> "Draw spline"; });
        if (constrained || tool == Tool.ROTATE) out.add(axisText());
        if (tool == Tool.ROTATE) out.add("Angle: " + (typed.isEmpty() ? Vec3d.fmt(amountShown) : typed) + "°");
        else if (tool == Tool.SCALE) out.add("Factor: " + (typed.isEmpty() ? Vec3d.fmt(amountShown) : typed));
        else if (tool != Tool.DRAW && active != null && start.containsKey(active)) {
            Vec3d at = live.point(active), d = at.sub(start.get(active));
            int axis = SplineRouting.axis(Vec3d.ZERO, d);
            if (absolute) out.add("Go to: " + (typed.isEmpty() ? "type a coordinate" : typed));
            else if (!typed.isEmpty()) out.add("Distance: " + typed + " blocks");
            else out.add(axis >= 0 ? "Distance: " + signed(d.get(axis)) + " blocks" : "Move: " + d.format());
            out.add("Position: (" + at.format() + ")");
        }
        out.add("Snap: " + (target != null && targetName != null ? targetName : !snapping() && !options.routing().grid() ? "off"
                : RouteValidator.blocks(options.routing().grid() && options.snap() <= 0 ? 1 : step())));
        if (!note.isEmpty()) out.add(note);
        return out;
    }
    static String signed(double v) { return (v > 0 ? "+" : "") + Vec3d.fmt(v); }
    /** What the viewport calls the axes: an asset that is turned has its own X along another one. */
    public String[] axisNames = {"X", "Y", "Z"};
    private String axisText() {
        if (tool == Tool.ROTATE) return "Around: " + axisNames[axes == 1 ? 0 : axes == 4 ? 2 : 1];
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < 3; i++) if ((axes & 1 << i) != 0) names.append(axisNames[i]);
        return switch (names.length()) { case 1 -> "Axis: " + names; case 2 -> "Plane: " + names; default -> "Free"; };
    }
}
