package dev.vitruvius.editor.workbench;

import dev.liskov.ui.theme.MubTheme;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.ui.Keymap;
import dev.vitruvius.editor.view.Ui;
import dev.vitruvius.editor.workbench.AssemblyGraph.*;
import dev.vitruvius.editor.workbench.SplineEditor.*;
import dev.vitruvius.editor.workbench.SplineOptions.*;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.type.ImString;
import org.lwjgl.glfw.GLFW;
import java.util.*;
import java.util.function.BooleanSupplier;

/**
 * Everything interactive in the workbench viewport that is not a block: guides, handles, spline editing and findings share one
 * projection, one hit test and one drag. The rules live in {@link SplineEditor} and {@link HandleDrag}; this class turns the
 * pointer and keys into calls on them. An interaction edits the graph's own values as one undo step, and the graph is then
 * evaluated as after any other edit: scripts never see the mouse.
 */
final class ViewportOverlay implements SolidView.Overlay {
    static final int[] AXIS = {0xE05561, 0x8BC34A, 0x4F8FE0};
    private static final int START = 0x5BD66F, END = 0xFF9F43, POINT = 0x8FC7FF, SELECTED = 0xFFE066, ACTIVE = 0xFFFFFF, HOVER = 0x4DE8F0,
            INVALID = 0xF04E4E, AMBER = 0xFFB020, VALID = 0x4DF0A0, INK = 0x0C1016;
    enum Plane { XZ("Level (XZ)"), XY("XY"), YZ("YZ"), SURFACE("Block faces"), CUSTOM("Custom"); final String label; Plane(String l) { label = l; } }

    private enum Part { HANDLE, POINT, SPAN, GIZMO, END, MIDDLE, TANGENT, FINDING }
    /** Something under the pointer. */
    private record Hot(Part part, Object what, int index) {}

    private final WorkbenchWindow w;
    private final SolidView view;

    // settings, kept with the session
    boolean showGuides = true, showHandles = true, selectedOnly, snapping = true, showFindings = true, infos;
    float handleSize = 1, handleOpacity = 1;
    Insert insert = Insert.INHERIT;
    Plane plane = Plane.XZ;
    Vec3d planeAt = Vec3d.ZERO, planeNormal = Vec3d.UP;
    /** What the gizmo does. */
    Tool gizmo = Tool.GRAB;
    boolean hideGizmo;

    // the curve being worked on
    private Origin at, lastSelected;
    private SplineEditor spline;
    private boolean editing;
    private Handle curveHandle;
    private Integer provisional;
    Integer scrollTo, inspectorHover;

    // the interaction in progress
    private HandleDrag drag;
    private Handle dragged;
    private int dragPart;
    private HandleMath.Ray from;
    private float fromX, fromY;
    private Vec3d grab;
    private boolean held, plusClick, wasDirty, boxing, boxArmed, created;
    private Hot armed;
    private double turned, startAlong;
    private SplineData pushed;
    private record Tangent(int id, boolean out, Vec3d start, SplineData base) {}
    private Tangent tangent;

    // this frame
    private ImDrawList dl;
    private SolidView.Hit hit;
    private GraphEvaluator.Geometry geometry;
    private HandleMath.Ray ray;
    private float mx, my, s;
    private Hot hot, next;
    private double nearest;
    private int budget;
    private double seconds;
    /** The overlay used the click: the model under it must not. */
    boolean consumed;

    private GraphEvaluator.Geometry checkedFor;
    private final Map<Handle.Key,HandleDrag> checked = new HashMap<>();
    private Vec3d snapMark;
    private String snapName;
    private SplineData fixPreview;
    private Diagnostic fixFor;

    private Handle entry;
    private int entryAxis;
    private boolean openEntry, openMenu, openChoices;
    private Hot menuFor;
    private Handle choicesFor;
    private final ImString entryText = new ImString(64), distance = new ImString("8", 32);

    ViewportOverlay(WorkbenchWindow w, SolidView view) { this.w = w; this.view = view; view.overlay = this; }

    // ------------------------------------------------------------------ state for the window

    boolean editing() { return editing; }
    /** An interaction is running: the preview keeps up with it instead of restarting on every change. */
    boolean busy() { return drag != null || tangent != null || spline != null && spline.busy(); }
    SplineEditor spline() { return spline; }
    /** The editor of this Curve node, or null when another curve is being worked on. */
    SplineEditor splineOf(Node n) { sync(); return at != null && at.equals(new Origin(w.scopePath(), n.id)) ? spline : null; }
    Integer hoveredPoint() { return hot != null && hot.part() == Part.POINT ? (Integer) hot.what() : null; }
    Handle curveHandle() { return curveHandle; }
    boolean provisional(Diagnostic d) {
        Integer id = spline != null && spline.busy() ? spline.active() : provisional;
        return id != null && d.pointIds().contains(id) && at != null && at.equals(d.curve());
    }
    void reset() { at = lastSelected = null; spline = null; editing = false; curveHandle = null; drag = null; tangent = null; armed = null; boxing = boxArmed = false; provisional = null; fixPreview = null; checkedFor = null; checked.clear(); }

    private Node node() { Node n = at == null ? null : at.find(w.root()); return n != null && n.op == Op.CURVE ? n : null; }

    private void target(Origin origin) {
        if (origin != null && origin.equals(at) && spline != null) return;
        at = origin;
        spline = null; curveHandle = null; provisional = null; editing = false;
        Node n = node();
        if (n == null) { at = null; return; }
        spline = new SplineEditor(SplineData.of(n), n.spline.options());
        sync();
    }

    /** Follows the selected node, the undo history and the latest evaluation. */
    private void sync() {
        Node sel = w.active();
        Origin chosen = sel != null && sel.op == Op.CURVE ? new Origin(w.scopePath(), sel.id) : null;
        if (!busy() && !Objects.equals(chosen, lastSelected)) {
            if (chosen != null) target(chosen);
            else if (!editing) target(null);
            lastSelected = chosen;
        }
        if (at == null) return;
        Node n = node();
        if (n == null) { at = null; spline = null; editing = false; return; }
        if (!busy()) {
            SplineData now = SplineData.of(n);
            if (!now.equals(spline.base())) spline.replace(now);
        }
        curveHandle = null;
        if (w.geometry() != null) for (Handle h : w.geometry().notes.handles) if (h.kind == Handle.Kind.CURVE && at.equals(h.curve)) { curveHandle = h; break; }
        SplineOptions o = curveHandle != null && curveHandle.spline != null ? curveHandle.spline : n.spline.options();
        if (!snapping && !o.routing().grid()) o = new SplineOptions(o.routing(), o.diagonal(), 0, o.targets(), o.allowed(), o.shown(), o.preserveElevation(), o.types());
        spline.options(o);
        for (int i = 0; i < 3; i++) spline.axisNames[i] = String.valueOf("XYZ".charAt(worldAxis(i)));
        if (provisional != null && !Objects.equals(provisional, spline.active())) provisional = null;
    }
    private Placement frame() { return curveHandle == null ? Placement.IDENTITY : curveHandle.frame; }
    private Vec3d world(Vec3d local) { return frame().point(local); }
    private static Vec3d unit(int axis) { return Vec3d.ZERO.with(axis, 1); }
    private int worldAxis(int local) { return SplineRouting.dominant(frame().direction(unit(local))); }
    private int localAxis(int world) { return SplineRouting.dominant(frame().localDirection(unit(world))); }
    private int worldMask(int local) { int m = 0; for (int i = 0; i < 3; i++) if ((local & 1 << i) != 0) m |= 1 << worldAxis(i); return m; }

    @Override public boolean draws(Curve c) { return at != null && c.control() != null && at.equals(c.control().source()); }

    // ------------------------------------------------------------------ commands

    private void say(String text) { if (text != null && !text.isEmpty()) w.message(text); }

    /** Tab: enters spline edit mode on the selected curve, or on the asset's exposed one; again leaves it. */
    boolean toggle() {
        if (editing) { cancel(); editing = false; if (lastSelected == null) target(null); return true; }
        sync();
        Origin o = at;
        if (o == null && hot != null && hot.part() == Part.HANDLE && hot.what() instanceof Handle h && h.kind == Handle.Kind.CURVE) o = h.curve;
        if (o == null && w.geometry() != null)
            o = w.geometry().notes.handles.stream().filter(h -> h.kind == Handle.Kind.CURVE && h.enabled && h.curve != null).map(h -> h.curve).findFirst().orElse(null);
        return edit(o);
    }
    boolean edit(Origin o) {
        if (o == null) return false;
        target(o);
        if (spline == null) return false;
        editing = true;
        hideGizmo = false;
        if (spline.active() == null && spline.base().size() > 0) spline.click(spline.base().ids().getLast(), false);
        w.showViewport();
        return true;
    }
    /** A new Curve node, drawn from the first click on. */
    void create() {
        cancel();
        wasDirty = w.isDirty();
        w.beginChange();
        Node n = w.addCurve();
        target(new Origin(w.scopePath(), n.id));
        lastSelected = at;
        editing = true;
        created = true;
        w.showViewport();
        start(Tool.DRAW, false, false);
    }

    /** Starts a modal operation; {@code hold} ends it when the mouse button is let go. */
    boolean begin(Tool tool, boolean hold) { return start(tool, hold, true); }
    private boolean start(Tool tool, boolean hold, boolean fresh) {
        sync();
        if (spline == null) return false;
        if (spline.busy()) cancel();
        if (fresh) created = false;
        if (!spline.begin(tool)) { say(spline.note()); return false; }
        if (fresh) { wasDirty = w.isDirty(); w.beginChange(); }
        anchor(hold);
        w.message("");
        push();
        return true;
    }
    private void anchor(boolean hold) {
        from = ray; fromX = mx; fromY = my; held = hold; turned = 0;
        Vec3d p = spline.pivot();
        grab = world(p == null ? Vec3d.ZERO : p);
        pushed = spline.base();
    }
    /** Shows the provisional curve: the graph is evaluated with it, but nothing is recorded yet. */
    private void push() {
        Node n = node();
        if (n == null || spline.data().equals(pushed)) return;
        pushed = spline.data();
        pushed.applyTo(n);
        w.liveChange();
    }
    void finish() {
        if (spline == null || !spline.busy()) return;
        if (spline.tool() == Tool.DRAW && spline.data().size() < 2) { cancel(); say("A spline needs two points"); return; }
        boolean kept = spline.confirm();
        String note = spline.note();
        Node n = node();
        if (kept && n != null) { spline.base().applyTo(n); w.endChange(); }
        else w.revertChange(wasDirty);
        created = false; snapMark = null; plusClick = false;
        if (spline.busy()) { wasDirty = true; w.beginChange(); anchor(false); }     // continuous extrusion goes on from the new end
        else if (!kept) { Node back = node(); if (back != null) spline.replace(SplineData.of(back)); }
        scrollTo = spline.active();
        say(note);
    }
    /** Ends whatever is running and puts everything back as it was. */
    void cancel() {
        boolean any = busy();
        if (drag != null) { drag = null; dragged = null; }
        if (tangent != null) tangent = null;
        if (spline != null && spline.busy()) spline.cancel();
        armed = null; boxing = boxArmed = false; snapMark = null; plusClick = false;
        if (!any) return;
        w.revertChange(wasDirty);
        if (created) { created = false; at = null; spline = null; editing = false; lastSelected = null; }
        Node n = node();
        if (n != null && spline != null) spline.replace(SplineData.of(n));
    }

    /** One finished edit of the curve, as one undo step. */
    boolean once(String what, BooleanSupplier change) {
        sync();
        if (spline == null) return false;
        if (spline.busy()) cancel();
        w.message("");
        boolean done = change.getAsBoolean();
        String note = spline.note();
        if (done) {
            SplineData next = spline.base();
            Origin where = at;
            w.edit(what, () -> next.applyTo(where.find(w.root())));
            scrollTo = spline.active();
        }
        say(note);
        return done;
    }
    /** A new point after {@code id} (null: at the end), selected and ready to be moved from where it is. */
    boolean insertAfter(Integer id, Insert how) {
        Vec3d cursor = how == Insert.CURSOR ? cursor(null) : null;
        boolean done = once("Add point", () -> spline.insertAfter(id, how, cursor));
        if (done) { provisional = spline.active(); gizmo = Tool.GRAB; hideGizmo = false; }
        return done;
    }
    void apply(Diagnostic d, Diagnostic.Fix fix) {
        fixPreview = null; fixFor = null;
        if (fix.kind() == Diagnostic.FixKind.SET_PARAMETER) {
            ParamBinding p = ParamBinding.of(w.root(), d.source(), fix.parameter());
            if (!p.editable()) say(p.problem); else w.edit(fix.label(), () -> p.set(fix.amount()));
            return;
        }
        Node n = d.curve() == null ? null : d.curve().find(w.root());
        SplineData next = n == null ? null : QuickFix.apply(SplineData.of(n), fix);
        if (next == null) { say("This correction no longer fits the curve"); return; }
        w.edit(fix.label(), () -> next.applyTo(d.curve().find(w.root())));
    }
    /** Shows what a fix would do, while its menu entry is pointed at. */
    void preview(Diagnostic d, Diagnostic.Fix fix) {
        Node n = d.curve() == null || fix == null ? null : d.curve().find(w.root());
        fixPreview = n == null ? null : QuickFix.apply(SplineData.of(n), fix);
        fixFor = d;
    }
    /** Selects what a finding is about, and looks at it. */
    void reveal(Diagnostic d, boolean focus) {
        Node curve = d.curve() == null ? null : d.curve().find(w.root());
        if (curve != null && curve.op == Op.CURVE) {
            target(d.curve());
            w.reveal(d.curve());
            lastSelected = at;
            if (spline != null) {
                spline.mode(Mode.VERTEX);
                spline.selectNone();
                spline.selectBox(d.pointIds().stream().filter(i -> spline.base().index(i) >= 0).toList(), false);
                scrollTo = spline.active();
            }
        } else if (d.source() != null) w.reveal(d.source());
        if (focus && !d.positions().isEmpty()) view.focus(d.frame().point(d.positions().getFirst()));
    }

    // ------------------------------------------------------------------ keys

    boolean key(int key, int mods, Keymap.Lookup keys, boolean overView) {
        if (drag != null || tangent != null) { if (key == GLFW.GLFW_KEY_ESCAPE) cancel(); return true; }
        if (spline != null && spline.busy()) { operationKey(key, mods, keys); return true; }
        if (boxing || boxArmed) { if (key == GLFW.GLFW_KEY_ESCAPE) boxing = boxArmed = false; return true; }
        if (!overView) return false;
        if (keys.matches("spline.edit", key, mods)) return toggle();
        if (!editing || spline == null) return false;
        String id = Keymap.SPLINE_DEFAULTS.stream().map(Keymap.Binding::id).filter(b -> !b.startsWith("spline.axis") && !b.equals("spline.plane") && keys.matches(b, key, mods)).findFirst().orElse(null);
        if (id == null) return false;
        run(id);
        return true;
    }
    void run(String id) {
        switch (id) {
            case "spline.move" -> begin(Tool.GRAB, false);
            case "spline.extrude" -> begin(Tool.EXTRUDE, false);
            case "spline.duplicate" -> begin(Tool.DUPLICATE, false);
            case "spline.rotate" -> begin(Tool.ROTATE, false);
            case "spline.scale" -> begin(Tool.SCALE, false);
            case "spline.draw" -> begin(Tool.DRAW, false);
            case "spline.insert" -> insertAfter(spline.active(), insert);
            case "spline.delete", "spline.delete.alt" -> once("Delete points", spline::delete);
            case "spline.dissolve" -> once("Dissolve points", spline::dissolve);
            case "spline.all" -> spline.selectAll();
            case "spline.none" -> spline.selectNone();
            case "spline.box" -> boxArmed = true;
            case "spline.mode" -> spline.mode(Mode.values()[(spline.mode().ordinal() + 1) % 3]);
            case "spline.close" -> once("Close spline", spline::toggleClosed);
            case "spline.reverse" -> once("Reverse spline", spline::reverse);
            case "spline.xray" -> { Node n = node(); if (n != null) w.edit("See points through blocks", () -> n.spline.shown ^= Show.XRAY.bit()); }
            case "spline.focus" -> { Vec3d p = spline.pivot(); if (p != null) view.focus(world(p)); }
            default -> { }
        }
    }
    private void operationKey(int key, int mods, Keymap.Lookup keys) {
        for (int i = 0; i < 3; i++) if (keys.matches("spline.axis." + "xyz".charAt(i), key, mods & ~Keymap.SHIFT)) {
            int local = localAxis(i);
            boolean lock = (mods & Keymap.SHIFT) != 0;
            spline.constrain(local, lock);
            if (!lock && spline.constrained() && frame().localDirection(unit(i)).get(local) < 0) spline.direction(local, false);
            push();
            return;
        }
        switch (key) {
            case GLFW.GLFW_KEY_ESCAPE -> cancel();
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> finish();
            case GLFW.GLFW_KEY_BACKSPACE -> { if (spline.tool() == Tool.DRAW) spline.unplace(); else spline.backspace(); push(); }
            default -> {
                if (spline.tool() == Tool.DRAW) { if (keys.matches("spline.plane", key, mods)) plane = Plane.values()[(plane.ordinal() + 1) % Plane.values().length]; return; }
                char c = character(key);
                if (c != 0 && spline.type(c)) push();
            }
        }
    }
    private static char character(int key) {
        if (key >= GLFW.GLFW_KEY_0 && key <= GLFW.GLFW_KEY_9) return (char) ('0' + key - GLFW.GLFW_KEY_0);
        if (key >= GLFW.GLFW_KEY_KP_0 && key <= GLFW.GLFW_KEY_KP_9) return (char) ('0' + key - GLFW.GLFW_KEY_KP_0);
        return switch (key) {
            case GLFW.GLFW_KEY_PERIOD, GLFW.GLFW_KEY_COMMA, GLFW.GLFW_KEY_KP_DECIMAL -> '.';
            case GLFW.GLFW_KEY_MINUS, GLFW.GLFW_KEY_KP_SUBTRACT -> '-';
            case GLFW.GLFW_KEY_EQUAL, GLFW.GLFW_KEY_KP_EQUAL -> '=';
            default -> 0;
        };
    }

    // ------------------------------------------------------------------ one frame

    // for the in-game test: where things are on screen, and what drawing them costs
    float[] handleAt(String id) { for (Handle h : w.geometry().notes.handles) if (h.id.equals(id)) return new float[]{view.sx(h.worldPosition()), view.sy(h.worldPosition())}; throw new IllegalStateException("no handle " + id); }
    float[] gizmoAt(int axis) { Vec3d p = world(spline.pivot()); p = p.add(unit(axis).scale(74 * Ui.s() * handleSize * view.unit(p) * .7)); return new float[]{view.sx(p), view.sy(p)}; }
    private long frames, cost, most;
    double costMean() { return cost / 1e6 / Math.max(1, frames); }
    double costMost() { return most / 1e6; }

    @Override public void draw(ImDrawList dl, SolidView.Hit hit, boolean hovered) {
        long start = System.nanoTime();
        frame(dl, hit, hovered);
        long took = System.nanoTime() - start;
        cost += took; frames++; most = Math.max(most, took);
    }
    private void frame(ImDrawList dl, SolidView.Hit hit, boolean hovered) {
        this.dl = dl; this.hit = hit;
        s = Ui.s(); mx = ImGui.getMousePosX(); my = ImGui.getMousePosY();
        ray = view.ray(mx, my);
        geometry = w.geometry();
        seconds = System.nanoTime() / 1e9;
        budget = 6000; consumed = false; next = null; nearest = Double.MAX_VALUE;
        sync();
        check();
        if (showGuides) for (Guide g : geometry.notes.guides) guide(g);
        if (showHandles) for (Handle h : geometry.notes.handles) if (shown(h)) handle(h);
        if (spline != null) curve();
        if (showFindings) findings();
        if (fixPreview != null) {
            path(fixPreview.points().stream().map(p -> (fixFor == null ? Placement.IDENTITY : fixFor.frame()).point(p)).toList(), fixPreview.closed(), VALID, 3, 1, true, true);
        }

        if (drag != null) dragHandle();
        else if (tangent != null) dragTangent();
        else if (spline != null && spline.busy()) operate(hovered);
        else if (boxing || boxArmed) box(hovered);
        else if (armed != null) armed();
        else {
            hot = hovered ? next : null;
            if (hovered) idle();
        }
        hud();
        inspectorHover = null;
    }

    private void offer(Part part, Object what, int index, double distance, int priority) {
        double rank = distance - priority * 1000.0;
        if (rank < nearest) { nearest = rank; next = new Hot(part, what, index); }
    }
    private boolean hot(Part part, Object what, int index) { return hot != null && hot.part() == part && hot.index() == index && Objects.equals(hot.what(), what); }

    private void idle() {
        if (hot != null) { consumed = true; tip(); }
        if (view.rightClick) {
            if (hot != null && hot.part() == Part.POINT && !spline.selected((Integer) hot.what())) spline.click((Integer) hot.what(), false);
            if (hot != null && hot.part() == Part.SPAN && !spline.spans().contains(hot.index())) spline.clickSpan(hot.index(), false);
            if (hot != null || editing) { menuFor = hot; openMenu = true; }
        }
        if (!ImGui.isMouseClicked(0)) return;
        boolean shift = ImGui.getIO().getKeyShift(), twice = ImGui.isMouseDoubleClicked(0);
        fromX = mx; fromY = my; from = ray;
        if (hot == null) {
            if (editing) { consumed = true; boxing = true; }
            return;
        }
        switch (hot.part()) {
            case HANDLE -> press((Handle) hot.what(), hot.index(), twice);
            case POINT -> {
                int id = (Integer) hot.what();
                if (twice) { view.focus(world(spline.base().point(id))); return; }
                if (shift || !spline.selected(id)) spline.click(id, shift);
                scrollTo = spline.active();
                if (!shift) armed = hot;
            }
            case SPAN -> {
                if (twice && !editing) { edit(at); return; }
                if (shift || !spline.spans().contains(hot.index())) spline.clickSpan(hot.index(), shift);
                if (!shift) armed = hot;
            }
            case GIZMO -> {
                int part = hot.index();
                if (!begin(gizmo, true)) return;
                if (gizmo == Tool.EXTRUDE) spline.direction(part % 3, part < 3);
                else if (part < 3) spline.axes(1 << part);
                else if (part < 6) spline.axes(7 & ~(1 << part - 3));
            }
            case END -> {
                spline.click(hot.index() == 0 ? spline.base().ids().getFirst() : spline.base().ids().getLast(), false);
                if (begin(Tool.EXTRUDE, true)) plusClick = true;
            }
            case MIDDLE -> {
                int span = hot.index();
                if (once("Insert point", () -> spline.insertMidpoint(span))) armed = new Hot(Part.POINT, spline.active(), 0);
            }
            case TANGENT -> {
                int id = (Integer) hot.what();
                var t = spline.base().tangent(spline.base().index(id));
                wasDirty = w.isDirty();
                w.beginChange();
                tangent = new Tangent(id, hot.index() == 1, hot.index() == 1 ? t.out() : t.in(), spline.base());
            }
            case FINDING -> reveal((Diagnostic) hot.what(), twice);
        }
    }
    /** A press on a point or segment: moving the pointer turns it into a drag. */
    private void armed() {
        consumed = true;
        if (!ImGui.isMouseDown(0)) { armed = null; return; }
        if (Math.hypot(mx - fromX, my - fromY) < 4 * s) return;
        armed = null;
        HandleMath.Ray first = from;
        float x = fromX, y = fromY;
        if (begin(Tool.GRAB, true)) { from = first; fromX = x; fromY = y; }
    }
    private void box(boolean hovered) {
        consumed = true;
        if (boxArmed) {
            if (hovered && ImGui.isMouseClicked(0)) { boxArmed = false; boxing = true; fromX = mx; fromY = my; }
            return;
        }
        float x0 = Math.min(fromX, mx), x1 = Math.max(fromX, mx), y0 = Math.min(fromY, my), y1 = Math.max(fromY, my);
        boolean moved = x1 - x0 > 3 * s || y1 - y0 > 3 * s;
        if (moved) {
            dl.addRectFilled(x0, y0, x1, y1, Ui.c(HOVER, .12f));
            dl.addRect(x0, y0, x1, y1, Ui.c(HOVER, .9f));
        }
        if (ImGui.isMouseDown(0)) return;
        boxing = false;
        if (spline == null) return;
        if (!moved) { spline.selectNone(); return; }
        List<Integer> in = new ArrayList<>();
        SplineData d = spline.base();
        for (int i = 0; i < d.size(); i++) {
            Vec3d p = world(d.points().get(i));
            if (spline.mode() == Mode.SEGMENT) { if (i >= d.spans()) continue; p = p.add(world(d.points().get(d.end(i)))).scale(.5); }
            float x = view.sx(p), y = view.sy(p);
            if (x >= x0 && x <= x1 && y >= y0 && y <= y1) in.add(d.ids().get(i));
        }
        spline.selectBox(in, ImGui.getIO().getKeyShift());
        scrollTo = spline.active();
    }

    // ------------------------------------------------------------------ operations on the spline

    private void operate(boolean hovered) {
        consumed = true;
        boolean shift = ImGui.getIO().getKeyShift(), ctrl = ImGui.getIO().getKeyCtrl();
        SplineOptions o = spline.options();
        switch (spline.tool()) {
            case DRAW -> { drawing(hovered, ctrl); return; }
            case ROTATE -> {
                int local = spline.axes() == 1 ? 0 : spline.axes() == 4 ? 2 : 1;
                Vec3d axis = frame().direction(unit(local));
                Vec3d a = HandleMath.onPlane(from, grab, axis, view.perspective), b = HandleMath.onPlane(ray, grab, axis, view.perspective);
                if (a != null && b != null && b.distance(grab) > 1e-6) turned = HandleMath.unwind(turned, HandleMath.angle(a.sub(grab), b.sub(grab), axis));
                spline.turn(turned, shift, ctrl);
                ring(grab, axis, 60 * s * view.unit(grab), Ui.c(AXIS[worldAxis(local)], .8f), 2);
            }
            case SCALE -> {
                double x = view.sx(grab), y = view.sy(grab), first = Math.max(8, Math.hypot(fromX - x, fromY - y));
                spline.turn(Math.hypot(mx - x, my - y) / first, shift, ctrl);
            }
            default -> {
                int mask = worldMask(spline.axes());
                Vec3d d = HandleMath.drag(from, ray, grab, mask, o.routing().level() || o.preserveElevation(), view.forward(), view.perspective);
                target(ctrl || !snapping || !spline.typed().isEmpty() || Math.hypot(mx - fromX, my - fromY) < 2);
                spline.drag(frame().localDirection(d), shift, ctrl);
                constraint(mask);
            }
        }
        push();
        if (view.rightClick) { cancel(); return; }
        if (held) {
            if (ImGui.isMouseDown(0)) return;
            if (plusClick && Math.hypot(mx - fromX, my - fromY) < 4 * s) { plusClick = false; held = false; return; }     // a click on the plus: the next click sets the point
            finish();
        } else if (hovered && ImGui.isMouseClicked(0)) finish();
    }
    /** Looks for something to snap to under the pointer, in the order points, sockets, midpoints, guides, segments, faces. */
    private void target(boolean off) {
        snapMark = null; snapName = null;
        SplineOptions o = spline.options();
        if (!off) {
            SplineData d = spline.data();
            Set<Integer> moving = spline.vertices();
            double[] best = {12 * s};
            if (o.snapsTo(Snap.POINT)) for (int i = 0; i < d.size(); i++) if (!moving.contains(d.ids().get(i))) near(world(d.points().get(i)), "Point " + i, best);
            if (o.snapsTo(Snap.CONNECTION)) for (Handle h : geometry.notes.handles) if (h.kind == Handle.Kind.CONNECTION && !sameCurveEnd(h)) near(h.worldPosition(), h.label.isBlank() ? "Connection" : h.label, best);
            if (snapMark == null) for (int i = 0; i < d.spans(); i++) {
                if (moving.contains(d.ids().get(i)) || moving.contains(d.ids().get(d.end(i)))) continue;
                Vec3d a = world(d.points().get(i)), b = world(d.points().get(d.end(i)));
                if (o.snapsTo(Snap.MIDPOINT)) near(a.add(b).scale(.5), "Midpoint " + i + " → " + d.end(i), best);
                if (o.snapsTo(Snap.SEGMENT)) {
                    double[] at = HandleMath.toSegment(mx, my, view.sx(a), view.sy(a), view.sx(b), view.sy(b));
                    near(a.add(b.sub(a).scale(at[1])), "Segment " + i + " → " + d.end(i), best);
                }
            }
            if (snapMark == null && o.snapsTo(Snap.GUIDE)) for (Vec3d p : crossings()) near(p, "Guide intersection", best);
            if (snapMark == null && o.snapsTo(Snap.FACE) && hit != null) { snapMark = Vec3d.of(hit.block().add(hit.normal())); snapName = "Block face"; }
        }
        Vec3d local = snapMark == null ? null : frame().localPoint(snapMark);
        if (local != null && o.routing().grid()) {
            double step = o.snap() > 0 ? o.snap() : 1;
            local = new Vec3d(SplineRouting.snap(local.x(), step, 0), SplineRouting.snap(local.y(), step, 0), SplineRouting.snap(local.z(), step, 0));
        }
        spline.target(local, snapName);
        if (snapMark != null) {
            float x = view.sx(snapMark), y = view.sy(snapMark);
            dl.addCircle(x, y, 11 * s, Ui.c(HOVER), 24, 2);
            text(x + 14 * s, y + 6 * s, snapName, HOVER);
        }
    }
    /** The pipe's own sockets sit on the points being moved: they would hold them in place. */
    private boolean sameCurveEnd(Handle h) {
        for (int id : spline.vertices()) if (spline.data().index(id) >= 0 && world(spline.data().point(id)).distance(h.worldPosition()) < 1.5) return true;
        return Math.hypot(view.sx(h.worldPosition()) - fromX, view.sy(h.worldPosition()) - fromY) < 12 * s;
    }
    private void near(Vec3d p, String name, double[] best) {
        double d = Math.hypot(view.sx(p) - mx, view.sy(p) - my);
        if (d < best[0]) { best[0] = d; snapMark = p; snapName = name; }
    }
    private List<Vec3d> crossings() {
        List<Vec3d[]> lines = new ArrayList<>();
        for (Guide g : geometry.notes.guides) for (int i = 1; i < g.points().size() && lines.size() < 200; i++)
            if (g.kind() == Guide.Kind.LINE || g.kind() == Guide.Kind.ARROW || g.kind() == Guide.Kind.DIMENSION) lines.add(new Vec3d[]{g.frame().point(g.points().get(i - 1)), g.frame().point(g.points().get(i))});
        List<Vec3d> out = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) for (int j = i + 1; j < lines.size(); j++) {
            Vec3d a = lines.get(i)[0], u = lines.get(i)[1].sub(a), b = lines.get(j)[0], v = lines.get(j)[1].sub(b);
            if (u.length() < 1e-9 || v.length() < 1e-9) continue;
            double t = HandleMath.alongAxis(new HandleMath.Ray(b, v), a, u);
            if (Double.isNaN(t) || t < -1e-6 || t > u.length() + 1e-6) continue;
            Vec3d p = a.add(u.normalize().scale(t));
            double k = p.sub(b).dot(v.normalize());
            if (k < -1e-6 || k > v.length() + 1e-6 || b.add(v.normalize().scale(k)).distance(p) > 1e-3) continue;
            out.add(p);
        }
        return out;
    }
    /** The free axes of the running operation: coloured lines, and a tinted plane when one axis is locked. */
    private void constraint(int mask) {
        if (!spline.constrained()) return;
        double reach = 400 * s * view.unit(grab);
        for (int i = 0; i < 3; i++) if ((mask & 1 << i) != 0) view.stroke(dl, grab.sub(unit(i).scale(reach)), grab.add(unit(i).scale(reach)), Ui.c(AXIS[i], .75f), 1.5f);
        if (Integer.bitCount(mask) == 2) {
            int off = Integer.numberOfTrailingZeros(7 & ~mask), a = (off + 1) % 3, b = (off + 2) % 3;
            double r = 90 * s * view.unit(grab);
            quad(grab.add(unit(a).scale(-r)).add(unit(b).scale(-r)), unit(a).scale(2 * r), unit(b).scale(2 * r), Ui.c(AXIS[off], .14f), 0);
        }
    }

    /** Where the pointer is on the construction plane, in the curve's own coordinates; {@code last} is the point before. */
    private Vec3d cursor(Vec3d last) {
        Vec3d origin = last != null ? world(last) : plane == Plane.CUSTOM ? planeAt : spline != null && spline.pivot() != null ? world(spline.pivot()) : planeAt;
        Vec3d p = null;
        if (plane == Plane.SURFACE && hit != null) p = Vec3d.of(hit.block().add(hit.normal()));
        else p = HandleMath.onPlane(ray, plane == Plane.CUSTOM ? planeAt : origin, normal(), view.perspective);
        if (p == null || p.distance(origin) > 100_000) return null;
        return frame().localPoint(p);
    }
    private Vec3d normal() {
        return switch (plane) { case XY -> unit(2); case YZ -> unit(0); case CUSTOM -> planeNormal.length() < 1e-9 ? Vec3d.UP : planeNormal.normalize(); default -> Vec3d.UP; };
    }
    private void drawing(boolean hovered, boolean ctrl) {
        SplineData d = spline.data();
        Vec3d last = d.size() == 0 ? null : d.points().getLast(), raw;
        int mask = worldMask(spline.axes());
        if (last != null && spline.constrained() && Integer.bitCount(mask) == 1) {
            int axis = Integer.numberOfTrailingZeros(mask);
            double t = HandleMath.alongAxis(ray, world(last), unit(axis));
            raw = Double.isNaN(t) ? null : frame().localPoint(world(last).add(unit(axis).scale(t)));
            grab = world(last);
            constraint(mask);
        } else raw = cursor(last);
        spline.target(null, null);
        target(ctrl || !snapping);
        if (snapMark != null) raw = frame().localPoint(snapMark);
        if (raw == null || !hovered) { if (view.rightClick) finish(); return; }
        Vec3d p = spline.drawn(raw, ctrl), at = world(p);
        float x = view.sx(at), y = view.sy(at);
        if (last != null) {
            Vec3d v = p.sub(last);
            view.stroke(dl, world(last), at, Ui.c(INK, .8f), 5);
            view.stroke(dl, world(last), at, Ui.c(SELECTED), 2.5f);
            int axis = SplineRouting.axis(Vec3d.ZERO, at.sub(world(last)));
            text(x + 14 * s, y + 8 * s, Vec3d.fmt(v.length()) + " blocks" + (axis < 0 ? "" : " " + direction(axis, at.sub(world(last)).get(axis) > 0)), SELECTED);
        }
        dl.addCircleFilled(x, y, 5 * s, Ui.c(SELECTED));
        text(x + 14 * s, y - 10 * s, p.format() + (p.y() != 0 ? "   (height " + Vec3d.fmt(p.y()) + ")" : ""), ACTIVE);
        if (ImGui.isMouseClicked(0)) { spline.place(p); push(); if (ImGui.isMouseDoubleClicked(0) && spline.data().size() > 1) finish(); }
        else if (view.rightClick) finish();
    }
    static String direction(int axis, boolean positive) {
        return switch (axis) { case 0 -> positive ? "east (+X)" : "west (-X)"; case 1 -> positive ? "up (+Y)" : "down (-Y)"; default -> positive ? "south (+Z)" : "north (-Z)"; };
    }
    private void dragTangent() {
        consumed = true;
        Vec3d p = world(tangent.base().point(tangent.id()));
        Vec3d d = HandleMath.drag(from, ray, p, 7, false, view.forward(), view.perspective);
        SplineData next = SplineEditor.tangent(tangent.base(), tangent.id(), tangent.out(), tangent.start().add(frame().localDirection(d)));
        Node n = node();
        if (n != null && !next.equals(SplineData.of(n))) { next.applyTo(n); w.liveChange(); }
        if (!ImGui.isMouseDown(0)) { tangent = null; w.endChange(); }
    }

    // ------------------------------------------------------------------ handles

    /** Works out once per evaluation which handles can be used, and why not. */
    private void check() {
        if (checkedFor == geometry) return;
        checkedFor = geometry;
        checked.clear();
        for (Handle h : geometry.notes.handles) checked.put(h.key(), new HandleDrag(w.root(), h));
    }
    private boolean shown(Handle h) {
        if (!h.visible) return dragged != null && dragged.key().equals(h.key());
        if (!selectedOnly && h.showWhen != Handle.ShowWhen.SELECTED) return true;
        Node n = w.active();
        if (n == null || h.source == null) return false;
        var chain = new ArrayList<>(h.source.path());
        chain.add(h.source.node());
        return chain.contains(n.id) || h.curve != null && h.curve.node().equals(n.id);
    }
    private Vec3d[] directions(Handle h) {
        Vec3d[] out = new Vec3d[3];
        for (int i = 0; i < 3; i++) out[i] = h.worldSpace ? unit(i) : h.frame.direction(unit(i));
        return out;
    }
    private double length(Handle h, Vec3d p) { return h.screenSize ? 46 * s * h.size * handleSize * view.unit(p) : 1.5 * h.size * handleSize; }

    private void handle(Handle h) {
        Vec3d p = h.worldPosition();
        if (!h.xray && !view.sees(p) && (dragged == null || !dragged.key().equals(h.key()))) return;
        HandleDrag state = checked.get(h.key());
        String problem = state == null ? "Updating" : state.problem();
        boolean active = dragged != null && dragged.key().equals(h.key()), over = hot != null && hot.part() == Part.HANDLE && hot.what() instanceof Handle o && o.key().equals(h.key());
        int rgb = problem != null ? 0x7A808C : active ? h.activeColor : over ? h.hoverColor : h.color;
        float a = (float) (h.opacity * handleOpacity) * (problem != null ? .5f : active || over ? 1 : .85f);
        int color = Ui.c(rgb, a), rank = 30 + Math.clamp(h.priority, -9, 9);
        float x = view.sx(p), y = view.sy(p);
        if (h.kind != Handle.Kind.CURVE && Float.isNaN(x)) return;
        double len = length(h, p);
        switch (h.kind) {
            case AXIS -> {
                Vec3d dir = h.worldAxis();
                if (!h.along.isEmpty()) {
                    Curve path = new Curve(h.along, false);
                    double at = nearestAlong(h.along, h.position);
                    Vec3d d = path.at(at).sub(path.at(Math.max(0, at - .05)));
                    if (d.length() < 1e-9) d = path.at(Math.min(path.length(), at + .05)).sub(path.at(at));
                    if (d.length() > 1e-9) dir = h.frame.direction(d.normalize());
                }
                Vec3d tip = p.add(dir.scale(len)), tail = p.sub(dir.scale(len * .35));
                arrow(tail, tip, rgb, a, active || over ? 4 : 3);
                dl.addCircleFilled(x, y, 4.5f * s, color);
                offerLine(h, 0, tail, tip, rank);
            }
            case POSITION, SCALE -> {
                Vec3d[] d = directions(h);
                boolean scale = h.kind == Handle.Kind.SCALE;
                if (!h.uniform) for (int i = 0; i < 3; i++) if ((h.axes & 1 << i) != 0) {
                    boolean on = active ? dragPart == i : over && hot.index() == i;
                    int c = problem != null ? rgb : on ? h.hoverColor : AXIS[SplineRouting.dominant(d[i])];
                    Vec3d tip = p.add(d[i].scale(len));
                    if (scale) { view.stroke(dl, p, tip, Ui.c(c, a), 3); box(tip, 5, Ui.c(c, a)); } else arrow(p, tip, c, a, on ? 4 : 3);
                    offerLine(h, i, p, tip, rank);
                }
                if (!scale) planes(h, p, d, len, a, active, over, rank);
                box(p, over && hot.index() == 6 || active && dragPart == 6 ? 7 : 5.5f, color);
                offer(Part.HANDLE, h, 6, 4 * s + Math.hypot(mx - x, my - y), Math.hypot(mx - x, my - y) < 8 * s ? rank : -999);
            }
            case ROTATION -> {
                Vec3d axis = h.worldAxis();
                double r = len * 1.2;
                double d = ring(p, axis, r, color, active || over ? 4 : 2.5f);
                view.stroke(dl, p, p.add(axis.scale(len * .5)), Ui.c(rgb, a * .5f), 1.5f);
                if (active) {
                    Vec3d u = HandleMath.onPlane(from, p, axis, view.perspective);
                    if (u != null && u.distance(p) > 1e-6) {
                        Vec3d first = u.sub(p).normalize().scale(r);
                        view.stroke(dl, p, p.add(first), Ui.c(ACTIVE, .5f), 1.5f);
                        view.stroke(dl, p, p.add(HandleMath.rotate(first, axis, turned)), color, 2);
                    }
                }
                if (d < 8 * s) offer(Part.HANDLE, h, 0, d, rank);
            }
            case RADIUS -> {
                Vec3d axis = h.worldAxis();
                double d = ring(p, axis, Math.max(h.radius, 1e-3), color, active || over ? 4 : 2.5f);
                Vec3d[] across = HandleMath.across(axis);
                for (Vec3d u : List.of(across[0], across[0].scale(-1), across[1], across[1].scale(-1))) box(p.add(u.scale(h.radius)), 4.5f, color);
                dl.addCircleFilled(x, y, 2.5f * s, color);
                if (d < 8 * s) offer(Part.HANDLE, h, 0, d, rank);
            }
            case CURVE -> {
                if (at != null && at.equals(h.curve) || h.along.isEmpty()) return;
                List<Vec3d> points = h.along.stream().map(h.frame::point).toList();
                path(points, false, rgb, 2, a * .7f, false, h.xray);
                for (int i = 0; i < points.size(); i++) {
                    float px = view.sx(points.get(i)), py = view.sy(points.get(i));
                    if (Float.isNaN(px)) continue;
                    marker(px, py, 5 * s, i == 0 ? 1 : i == points.size() - 1 ? 2 : 0, over ? HOVER : i == 0 ? START : i == points.size() - 1 ? END : POINT, a);
                    double d = Math.hypot(mx - px, my - py);
                    if (d < 10 * s) offer(Part.HANDLE, h, i, d + 4 * s, rank);          // the nearest wins, and a handle exactly on the point before the point
                    if (i > 0) offerLine(h, i, points.get(i - 1), points.get(i), 9);
                }
                return;
            }
            case TOGGLE -> {
                boolean on = state != null && problem == null && !state.targets().isEmpty() && state.targets().getFirst().number() != 0;
                float r = (over ? 13 : 11.5f) * s * (float) Math.clamp(h.size * handleSize, .5, 3);
                if (h.icon.equals("arrow")) arrow(p.sub(h.worldAxis().scale(len * .7)), p.add(h.worldAxis().scale(len * .7)), rgb, a, over ? 6 : 5);
                else {
                    dl.addCircleFilled(x, y, r, Ui.c(INK, .85f * a));
                    dl.addCircle(x, y, r, color, 28, 2);
                    if (on) { dl.addLine(x - r * .45f, y, x - r * .1f, y + r * .4f, color, 2.5f); dl.addLine(x - r * .1f, y + r * .4f, x + r * .5f, y - r * .35f, color, 2.5f); }
                }
                double d = Math.hypot(mx - x, my - y);
                if (d < r + 3 * s) offer(Part.HANDLE, h, 0, d, rank);
                if (h.icon.equals("arrow")) offerLine(h, 0, p.sub(h.worldAxis().scale(len * .7)), p.add(h.worldAxis().scale(len * .7)), rank);
            }
            case DIRECTION -> {
                List<String> names = state == null || problem != null ? h.choices : state.options();
                int now = state == null || problem != null ? -1 : state.selected();
                boolean any = false;
                for (int i = 0; i < names.size(); i++) {
                    Vec3d d = HandleDrag.direction(names.get(i));
                    if (d == null) continue;
                    any = true;
                    if (!h.worldSpace) d = h.frame.direction(d);
                    boolean on = over && hot.index() == i;
                    arrow(p.add(d.scale(len * .35)), p.add(d.scale(len)), on ? h.hoverColor : i == now ? h.activeColor : rgb, i == now || on ? a : a * .5f, i == now ? 4 : 2.5f);
                    offerLine(h, i, p.add(d.scale(len * .35)), p.add(d.scale(len)), rank);
                }
                if (!any) pill(h, x, y, state, problem, color, rank);
                else dl.addCircleFilled(x, y, 3.5f * s, color);
            }
            case CHOICE -> pill(h, x, y, state, problem, color, rank);
            case CONNECTION -> {
                Handle near = null;
                double best = h.snapDistance;
                for (Handle o : geometry.notes.handles) if (o.kind == Handle.Kind.CONNECTION && !o.key().equals(h.key()) && o.worldPosition().distance(p) <= best) { near = o; best = o.worldPosition().distance(p); }
                String why = near == null ? null : h.mismatch(near);
                int c = near != null ? why == null ? VALID : INVALID : h.required ? AMBER : h.color;
                if (over || active) c = h.hoverColor;
                Vec3d axis = h.worldAxis();
                double r = h.screenSize ? 12 * s * h.size * handleSize * view.unit(p) : .5 * h.size;
                double d = ring(p, axis, r, Ui.c(c, a), 2.5f);
                boolean in = h.role.equals("input");
                Vec3d far = p.add(axis.scale(r * 2.6));
                arrow(in ? far : p, in ? p : far, c, a, 2.5f);
                if (near != null) view.stroke(dl, p, near.worldPosition(), Ui.c(c, a), 1.5f);
                if (why != null) text(x + 14 * s, y - 18 * s, "✕ " + why, INVALID);
                double at = Math.min(d, Math.hypot(mx - x, my - y));
                if (at < 10 * s) offer(Part.HANDLE, h, 6, at, rank - 2);
            }
        }
        if (active) text(mx + 16 * s, my + 12 * s, (h.label.isBlank() ? "" : h.label + "  ") + drag.value(), h.activeColor);
    }
    private void planes(Handle h, Vec3d p, Vec3d[] d, double len, float a, boolean active, boolean over, int rank) {
        for (int off = 0; off < 3; off++) {
            int u = (off + 1) % 3, v = (off + 2) % 3;
            if ((h.axes & 1 << u) == 0 || (h.axes & 1 << v) == 0) continue;
            boolean on = active ? dragPart == 3 + off : over && hot.index() == 3 + off;
            double q = len * .28;
            Vec3d corner = p.add(d[u].scale(q)).add(d[v].scale(q));
            if (quad(corner, d[u].scale(q), d[v].scale(q), Ui.c(on ? HOVER : AXIS[SplineRouting.dominant(d[off])], on ? .75f : .38f * a), 1)) offer(Part.HANDLE, h, 3 + off, 2, rank);
        }
    }
    private void pill(Handle h, float x, float y, HandleDrag state, String problem, int color, int rank) {
        String value = state == null || problem != null ? "?" : state.value();
        String text = (h.label.isBlank() ? "" : h.label + ": ") + value;
        float width = ImGui.calcTextSizeX(text) + 16 * s, height = ImGui.getTextLineHeight() + 6 * s, x0 = x - width / 2, y0 = y - height / 2;
        dl.addRectFilled(x0, y0, x0 + width, y0 + height, Ui.c(INK, .88f), height / 2);
        dl.addRect(x0, y0, x0 + width, y0 + height, color, height / 2, 0, 1.6f);
        dl.addText(x0 + 8 * s, y0 + 3 * s, Ui.c(ACTIVE), text);
        if (mx >= x0 && mx <= x0 + width && my >= y0 && my <= y0 + height) offer(Part.HANDLE, h, -1, 1, rank);
    }
    private void offerLine(Handle h, int part, Vec3d a, Vec3d b, int rank) {
        double d = HandleMath.toSegment(mx, my, view.sx(a), view.sy(a), view.sx(b), view.sy(b))[0];
        if (d < 8 * s) offer(Part.HANDLE, h, part, d, rank);
    }
    private static double nearestAlong(List<Vec3d> points, Vec3d p) {
        double best = Double.MAX_VALUE, at = 0, sum = 0;
        for (int i = 1; i < points.size(); i++) {
            Vec3d a = points.get(i - 1), v = points.get(i).sub(a);
            double l = v.length(), t = l < 1e-9 ? 0 : Math.clamp(p.sub(a).dot(v) / l, 0, l), d = l < 1e-9 ? a.distance(p) : a.add(v.scale(t / l)).distance(p);
            if (d < best - 1e-9) { best = d; at = sum + t; }
            sum += l;
        }
        return at;
    }
    /** The distance along a path of the place nearest to the pointer; among places on top of each other the one nearest to {@code near}. */
    private double pointerAlong(Handle h, double near) {
        double best = Double.MAX_VALUE, at = near, sum = 0;
        for (int i = 1; i < h.along.size(); i++) {
            Vec3d a = h.frame.point(h.along.get(i - 1)), b = h.frame.point(h.along.get(i));
            float ax = view.sx(a), ay = view.sy(a), bx = view.sx(b), by = view.sy(b);
            double l = a.distance(b);
            if (!Float.isNaN(ax + bx)) {
                double[] d = HandleMath.toSegment(mx, my, ax, ay, bx, by);
                double here = sum + d[1] * l, cost = d[0] + Math.abs(here - near) * .02;
                if (cost < best) { best = cost; at = here; }
            }
            sum += l;
        }
        return at;
    }

    private void press(Handle h, int part, boolean twice) {
        if (h.kind == Handle.Kind.CURVE) {
            if (h.curve == null || h.curve.find(w.root()) == null) { say("This curve does not come from a Curve node, so it has no points to edit"); return; }
            Integer id = null;
            Node n = h.curve.find(w.root());
            var ids = SplineData.of(n).ids();
            if (part >= 0 && part < ids.size() && Math.hypot(mx - view.sx(h.frame.point(h.along.get(part))), my - view.sy(h.frame.point(h.along.get(part)))) < 10 * s) id = ids.get(part);
            if (!edit(h.curve)) return;
            if (id != null) { spline.click(id, false); armed = new Hot(Part.POINT, id, 0); scrollTo = id; }
            return;
        }
        HandleDrag d = new HandleDrag(w.root(), h);
        if (d.problem() != null) { say((h.label.isBlank() ? h.id : h.label) + ": " + d.problem()); return; }
        switch (h.kind) {
            case TOGGLE -> change(d::toggle);
            case DIRECTION -> { if (part >= 0) change(() -> d.choose(part)); else choices(h, d); }
            case CHOICE -> choices(h, d);
            default -> {
                if (h.bindings.isEmpty() && !d.movesCurve()) return;                      // a plain connection marker
                if (twice) { ask(h, part); return; }
                wasDirty = w.isDirty();
                w.beginChange();
                drag = d; dragged = h; dragPart = part; turned = 0;
                startAlong = h.along.isEmpty() ? 0 : pointerAlong(h, nearestAlong(h.along, h.position));
            }
        }
    }
    private void choices(Handle h, HandleDrag d) {
        int n = d.options().size();
        if (n > 2 && n <= 24) { choicesFor = h; openChoices = true; }
        else change(() -> d.choose((d.selected() + 1) % Math.max(1, n)));
    }
    private void change(BooleanSupplier edit) {
        w.message("");
        w.beginChange();
        if (edit.getAsBoolean()) { w.liveChange(); w.endChange(); }
    }
    private void ask(Handle h, int part) {
        entry = h; entryAxis = h.kind == Handle.Kind.POSITION || h.kind == Handle.Kind.SCALE ? part < 3 ? part : -1 : -1;
        entryText.set("");
        openEntry = true;
    }
    private void dragHandle() {
        consumed = true;
        Handle h = dragged;
        Vec3d p = h.worldPosition(), axis = h.worldAxis();
        boolean shift = ImGui.getIO().getKeyShift(), ctrl = ImGui.getIO().getKeyCtrl() != !snapping;
        boolean did = false;
        switch (h.kind) {
            case AXIS -> {
                double d;
                if (!h.along.isEmpty()) d = pointerAlong(h, startAlong) - startAlong;
                else d = HandleMath.alongAxis(ray, p, axis) - HandleMath.alongAxis(from, p, axis);
                if (!Double.isNaN(d)) did = drag.drag(d, shift, ctrl);
            }
            case RADIUS -> {
                Vec3d a = HandleMath.onPlane(from, p, axis, view.perspective), b = HandleMath.onPlane(ray, p, axis, view.perspective);
                if (a != null && b != null) did = drag.drag(b.distance(p) - a.distance(p), shift, ctrl);
            }
            case ROTATION -> {
                Vec3d a = HandleMath.onPlane(from, p, axis, view.perspective), b = HandleMath.onPlane(ray, p, axis, view.perspective);
                if (a != null && b != null && b.distance(p) > 1e-6) { turned = HandleMath.unwind(turned, HandleMath.angle(a.sub(p), b.sub(p), axis)); did = drag.drag(turned, shift, ctrl); }
            }
            default -> {
                Vec3d[] dirs = directions(h);
                int mask = 0;
                if (dragPart < 3 && dragPart >= 0) mask = 1 << SplineRouting.dominant(dirs[dragPart]);
                else for (int i = 0; i < 3; i++) if ((h.axes & 1 << i) != 0 && (dragPart < 3 || dragPart > 5 || i != dragPart - 3)) mask |= 1 << SplineRouting.dominant(dirs[i]);
                Vec3d d = h.uniform ? dirs[0].scale((mx - fromX - (my - fromY)) * view.unit(p))
                        : HandleMath.drag(from, ray, p, mask, Integer.bitCount(mask) == 3, view.forward(), view.perspective);
                if (h.kind == Handle.Kind.CONNECTION && !ctrl) for (Handle o : geometry.notes.handles)
                    if (o.kind == h.kind && !o.key().equals(h.key()) && o.worldPosition().distance(p.add(d)) <= h.snapDistance && h.mismatch(o) == null) d = o.worldPosition().sub(p);
                did = drag.drag(d, shift, ctrl);
                Vec3d at = p;
                if (Integer.bitCount(mask) < 3) for (int i = 0; i < 3; i++) if ((mask & 1 << i) != 0)
                    view.stroke(dl, at.sub(unit(i).scale(300 * s * view.unit(at))), at.add(unit(i).scale(300 * s * view.unit(at))), Ui.c(AXIS[i], .5f), 1.2f);
            }
        }
        if (did) w.liveChange();
        // the active handle stays on screen even when the edit makes the graph fail
        if (geometry.notes.handles.stream().noneMatch(o -> o.key().equals(h.key()))) handle(h);
        if (view.rightClick) { cancel(); return; }
        if (!ImGui.isMouseDown(0)) {
            boolean changed = drag.changed();
            drag = null; dragged = null;
            if (changed) w.endChange(); else w.revertChange(wasDirty);
        }
    }

    // ------------------------------------------------------------------ the curve being edited

    private void curve() {
        SplineData d = spline.data();
        SplineOptions o = spline.options();
        boolean xray = o.shows(Show.XRAY), op = spline.busy();
        List<Vec3d> points = d.points().stream().map(this::world).toList();
        Set<Integer> selected = spline.vertices();
        Set<Integer> spans = new HashSet<>(spline.spans());
        Map<Integer,Diagnostic.Severity> bad = new HashMap<>(), badSpans = new HashMap<>();
        if (showFindings) for (Diagnostic f : geometry.notes.diagnostics) if (at.equals(f.curve()) && f.severity() != Diagnostic.Severity.INFO && !provisional(f)) {
            for (int id : f.pointIds()) bad.merge(id, f.severity(), (a, b) -> a.compareTo(b) > 0 ? a : b);
            for (int i : f.segments()) badSpans.merge(i, f.severity(), (a, b) -> a.compareTo(b) > 0 ? a : b);
        }
        // the line, segment by segment
        boolean straight = SplineSpec.type(node()) == SplineType.POLYLINE || SplineSpec.type(node()) == SplineType.ORTHOGONAL;
        if (!straight && d.size() > 1) path(d.curve(SplineSpec.type(node()), at).points().stream().map(this::world).toList(), false, 0x9CCC65, 2.5f, 1, false, xray);
        for (int i = 0; i < d.spans(); i++) {
            Vec3d a = points.get(i), b = points.get(d.end(i));
            boolean over = hot(Part.SPAN, at, i), on = spans.contains(i);
            var wrong = badSpans.get(i);
            int rgb = on ? SELECTED : over ? HOVER : wrong == Diagnostic.Severity.ERROR ? INVALID : wrong != null ? AMBER : VALID;
            path(List.of(a, b), false, rgb, on || over ? 4 : 2.5f, straight ? 1 : .35f, wrong != null, xray);
            float ax = view.sx(a), ay = view.sy(a), bx = view.sx(b), by = view.sy(b);
            if (Float.isNaN(ax + bx)) continue;
            double px = Math.hypot(bx - ax, by - ay);
            if (!op) {
                double[] near = HandleMath.toSegment(mx, my, ax, ay, bx, by);
                if (near[0] < 6 * s) offer(Part.SPAN, at, i, near[0], editing ? 10 : 5);
            }
            if (!editing && !over) continue;
            Vec3d mid = a.add(b).scale(.5);
            if (o.shows(Show.DIRECTIONS) && px > 50 * s) chevron(a.add(b.sub(a).scale(.66)), b.sub(a).normalize(), rgb, .9f, 7 * s);
            if (o.shows(Show.LENGTHS) && px > 44 * s) text(view.sx(mid) + 9 * s, view.sy(mid) - 16 * s, Vec3d.fmt(d.vector(i).length()), 0xC8D2E0);
            if (editing && !op && px > 70 * s && o.allows(Allow.INSERT)) plus(view.sx(a.add(b.sub(a).scale(.5))), view.sy(mid), Part.MIDDLE, i, 5.5f);
        }
        if (o.shows(Show.POINTS) || editing) numbers(d, points, selected, bad, o, xray, op);
        if (editing && !op && d.size() > 0 && !d.closed() && o.allows(Allow.EXTRUDE)) {
            end(points, 0); if (d.size() > 1) end(points, points.size() - 1);
        }
        if (SplineSpec.type(node()) == SplineType.BEZIER) for (int id : selected) if (d.index(id) >= 0) {
            var t = d.tangent(d.index(id));
            Vec3d p = d.point(id);
            for (int side = 0; side < 2; side++) {
                Vec3d q = world(p.add(side == 1 ? t.out() : t.in()));
                if (q.distance(world(p)) < 1e-6) continue;
                boolean over = hot(Part.TANGENT, id, side);
                view.stroke(dl, world(p), q, Ui.c(0xC792EA, .8f), 1.5f);
                float x = view.sx(q), y = view.sy(q);
                dl.addCircleFilled(x, y, (over ? 6 : 4.5f) * s, Ui.c(over ? HOVER : 0xC792EA));
                if (!op && Math.hypot(mx - x, my - y) < 9 * s) offer(Part.TANGENT, id, side, Math.hypot(mx - x, my - y), 47);
            }
        }
        if (!op && !hideGizmo && !selected.isEmpty() && o.shows(Show.GIZMO)) gizmo();
    }

    /** Numbered points. Points on the same place keep one label each, fanned out with leader lines. */
    private void numbers(SplineData d, List<Vec3d> points, Set<Integer> selected, Map<Integer,Diagnostic.Severity> bad, SplineOptions o, boolean xray, boolean op) {
        Map<Vec3d,List<Integer>> stacks = new LinkedHashMap<>();
        for (int i = 0; i < d.size(); i++) stacks.computeIfAbsent(d.points().get(i), k -> new ArrayList<>()).add(i);
        for (var stack : stacks.values()) for (int k = 0; k < stack.size(); k++) {
            int i = stack.get(k), id = d.ids().get(i);
            Vec3d p = points.get(i);
            float x = view.sx(p), y = view.sy(p);
            if (Float.isNaN(x)) continue;
            boolean on = selected.contains(id), active = Objects.equals(spline.active(), id), over = hot(Part.POINT, id, 0) || Objects.equals(inspectorHover, id);
            if (!xray && !on && !view.sees(p)) continue;
            boolean first = i == 0 && !d.closed(), last = i == d.size() - 1 && !d.closed();
            var wrong = bad.get(id);
            int rgb = over ? HOVER : active ? ACTIVE : on ? SELECTED : wrong == Diagnostic.Severity.ERROR ? INVALID : first ? START : last ? END : POINT;
            float r = (on || over ? 6.5f : 5.5f) * s;
            float lx = x, ly = y - r - 13 * s;
            if (stack.size() > 1) {                                                // one label per point, each with its own leader line
                double turn = -Math.PI / 2 + (k - (stack.size() - 1) / 2.0) * 1.1;
                lx = x + (float) Math.cos(turn) * 30 * s; ly = y + (float) Math.sin(turn) * 30 * s;
                dl.addLine(x, y, lx, ly, Ui.c(rgb, .9f), 1.3f);
            }
            if (wrong != null) dl.addCircle(x, y, r + 4 * s, Ui.c(wrong == Diagnostic.Severity.ERROR ? INVALID : AMBER), 24, 2);
            if (Objects.equals(provisional, id)) dl.addCircle(x, y, r + 7 * s, Ui.c(AMBER, .7f), 10, 1.5f);
            if (k == 0 || on) marker(x, y, r, first ? 1 : last ? 2 : 0, rgb, 1);
            if (active) dl.addCircle(x, y, r + 2.5f * s, Ui.c(SELECTED), 24, 1.6f);
            if (o.shows(Show.NUMBERS)) {
                String text = (wrong != null ? "! " : "") + i + (o.shows(Show.COORDINATES) || over ? "  " + d.points().get(i).format() : "");
                float width = ImGui.calcTextSizeX(text), height = ImGui.getTextLineHeight(), x0 = lx - width / 2, y0 = ly - height / 2;
                dl.addRectFilled(x0 - 4 * s, y0 - 1, x0 + width + 4 * s, y0 + height + 1, Ui.c(INK, .85f), 4);
                dl.addRect(x0 - 4 * s, y0 - 1, x0 + width + 4 * s, y0 + height + 1, Ui.c(rgb, .9f), 4);
                dl.addText(x0, y0, Ui.c(rgb == POINT ? ACTIVE : rgb), text);
                if (!op && mx >= x0 - 4 * s && mx <= x0 + width + 4 * s && my >= y0 && my <= y0 + height) offer(Part.POINT, id, 0, 1, 48);
            }
            double near = Math.hypot(mx - x, my - y);
            if (!op && near < 10 * s) offer(Part.POINT, id, 0, near + (stack.size() - k) * .01, on && !hideGizmo ? 44 : 46);
        }
    }
    private void end(List<Vec3d> points, int i) {
        Vec3d p = points.get(i), out = points.size() < 2 ? unit(0) : i == 0 ? p.sub(points.get(1)) : p.sub(points.get(i - 1));
        float x = view.sx(p), y = view.sy(p);
        if (Float.isNaN(x)) return;
        Vec3d q = out.length() < 1e-9 ? p : p.add(out.normalize().scale(.01));
        double dx = view.sx(q) - x, dy = view.sy(q) - y, l = Math.hypot(dx, dy);
        if (l < 1e-6) { dx = i == 0 ? -1 : 1; dy = 0; l = 1; }
        // beside the end, not on the gizmo's arrow
        double ox = (dx - dy * .75) / l * 27 * s, oy = (dy + dx * .75) / l * 27 * s;
        dl.addLine(x, y, x + (float) ox, y + (float) oy, Ui.c(i == 0 ? START : END, .5f), 1.2f);
        plus(x + (float) ox, y + (float) oy, Part.END, i == 0 ? 0 : 1, 8);
    }
    private void plus(float x, float y, Part part, int index, float r) {
        boolean over = hot(part, at, index);
        int rgb = over ? HOVER : 0xDCE6F2;
        r *= s;
        dl.addCircleFilled(x, y, r, Ui.c(INK, .85f));
        dl.addCircle(x, y, r, Ui.c(rgb, over ? 1 : .7f), 20, 1.4f);
        dl.addLine(x - r * .5f, y, x + r * .5f, y, Ui.c(rgb), 1.6f);
        dl.addLine(x, y - r * .5f, x, y + r * .5f, Ui.c(rgb), 1.6f);
        double d = Math.hypot(mx - x, my - y);
        if (d < r + 3 * s) offer(part, at, index, d, 49);
    }

    private void gizmo() {
        Vec3d pivot = spline.pivot();
        if (pivot == null) return;
        Vec3d p = world(pivot);
        float x = view.sx(p), y = view.sy(p);
        if (Float.isNaN(x)) return;
        double len = 74 * s * handleSize * view.unit(p);
        boolean level = spline.options().routing().level();
        for (int i = 0; i < 3; i++) {
            Vec3d d = frame().direction(unit(i));
            int c = AXIS[worldAxis(i)];
            if (gizmo == Tool.ROTATE) {
                if (spline.options().routing().level() && i != 1) continue;
                boolean over = hot(Part.GIZMO, at, i);
                double near = ring(p, d, len * .8, Ui.c(over ? HOVER : c, .9f), over ? 4 : 2.5f);
                if (near < 6 * s) offer(Part.GIZMO, at, i, near, 50);
                continue;
            }
            if (level && i == 1) continue;
            for (int side = 0; side < (gizmo == Tool.EXTRUDE ? 2 : 1); side++) {
                int part = i + side * 3;
                boolean over = hot(Part.GIZMO, at, part);
                Vec3d dir = side == 0 ? d : d.scale(-1), start = p.add(dir.scale(len * .18)), tip = p.add(dir.scale(side == 0 ? len : len * .75));
                if (gizmo == Tool.SCALE) { view.stroke(dl, start, tip, Ui.c(over ? HOVER : c), over ? 4 : 3); box(tip, 5.5f, Ui.c(over ? HOVER : c)); }
                else arrow(start, tip, over ? HOVER : c, 1, over ? 4.5f : 3.5f);
                double near = HandleMath.toSegment(mx, my, view.sx(start), view.sy(start), view.sx(tip), view.sy(tip))[0];
                if (near < 7 * s) offer(Part.GIZMO, at, part, near, 50);
            }
        }
        if (gizmo == Tool.GRAB) for (int off = 0; off < 3; off++) {
            if (level && off != 1) continue;
            Vec3d u = frame().direction(unit((off + 1) % 3)), v = frame().direction(unit((off + 2) % 3));
            boolean over = hot(Part.GIZMO, at, 3 + off);
            Vec3d corner = p.add(u.scale(len * .3)).add(v.scale(len * .3));
            if (quad(corner, u.scale(len * .2), v.scale(len * .2), Ui.c(over ? HOVER : AXIS[worldAxis(off)], over ? .8f : .45f), 1.2f)) offer(Part.GIZMO, at, 3 + off, 2, 50);
        }
        if (gizmo == Tool.GRAB || gizmo == Tool.SCALE) {
            boolean over = hot(Part.GIZMO, at, 6);
            dl.addCircle(x, y, 10.5f * s, Ui.c(over ? HOVER : ACTIVE, over ? 1 : .75f), 24, over ? 2.5f : 1.5f);
            double near = Math.abs(Math.hypot(mx - x, my - y) - 10.5 * s);
            if (near < 3.5 * s) offer(Part.GIZMO, at, 6, near, 50);
        }
    }

    // ------------------------------------------------------------------ findings

    static int color(Diagnostic.Severity s) { return switch (s) { case ERROR -> INVALID; case WARNING -> AMBER; default -> HOVER; }; }
    static String mark(Diagnostic.Severity s) { return switch (s) { case ERROR -> "[!]"; case WARNING -> "[?]"; default -> "[i]"; }; }

    private void findings() {
        int labels = 0;
        List<float[]> used = new ArrayList<>();
        for (Diagnostic d : geometry.notes.diagnostics) {
            if (d.severity() == Diagnostic.Severity.INFO && !infos || provisional(d)) continue;
            int rgb = color(d.severity());
            boolean over = hot(Part.FINDING, d, 0);
            Node n = d.curve() == null ? null : d.curve().find(w.root());
            Vec3d label = null;
            if (n != null && n.op == Op.CURVE) {
                SplineData c = SplineData.of(n);
                // segments on top of each other are drawn side by side, dashed, so both can be seen
                for (int k = 0; k < d.segments().size(); k++) {
                    int i = d.segments().get(k);
                    if (i < 0 || i >= c.spans()) continue;
                    Vec3d a = d.frame().point(c.points().get(i)), b = d.frame().point(c.points().get(c.end(i)));
                    offsetDashes(a, b, rgb, d.segments().size() < 2 ? 0 : (k % 2 == 0 ? 5 : -5) * s, over ? 4 : 3);
                    if (label == null) label = a.add(b).scale(.5);
                }
                if (label == null) for (int id : d.pointIds()) if (c.index(id) >= 0) { label = d.frame().point(c.point(id)); break; }
            }
            for (Vec3d q : d.positions()) {
                Vec3d p = d.frame().point(q);
                if (label == null) label = p;
                if (d.positions().size() > 24) continue;
                float x = view.sx(p), y = view.sy(p);
                if (!Float.isNaN(x)) dl.addCircle(x, y, 9 * s, Ui.c(rgb, .9f), 20, 2);
            }
            if (d.bounds().size() == 2) wire(d.frame().point(d.bounds().get(0)), d.frame().point(d.bounds().get(1)), Ui.c(rgb, .8f), 1.5f);
            if (label == null || labels++ >= 12) continue;
            float x = view.sx(label), y = view.sy(label);
            if (Float.isNaN(x)) continue;
            x += 18 * s; y += 14 * s;
            String text = d.title();
            float width = ImGui.calcTextSizeX(text) + 30 * s, height = ImGui.getTextLineHeight() + 6 * s;
            boolean moved = true;
            for (int guard = 0; moved && guard < 20; guard++) { moved = false; for (float[] o : used) if (x < o[2] && x + width > o[0] && y < o[3] && y + height > o[1]) { y = o[3] + 3; moved = true; } }
            used.add(new float[]{x, y, x + width, y + height});
            dl.addRectFilled(x, y, x + width, y + height, Ui.c(INK, .9f), 4);
            dl.addRect(x, y, x + width, y + height, Ui.c(over ? HOVER : rgb), 4, 0, over ? 2 : 1.2f);
            warning(x + 12 * s, y + height / 2, 7 * s, rgb);
            dl.addText(x + 23 * s, y + 3 * s, Ui.c(ACTIVE), text);
            if (mx >= x && mx <= x + width && my >= y && my <= y + height) offer(Part.FINDING, d, 0, 1, 20);
        }
    }
    private void warning(float x, float y, float r, int rgb) {
        dl.addTriangleFilled(x, y - r, x - r, y + r * .8f, x + r, y + r * .8f, Ui.c(rgb));
        dl.addLine(x, y - r * .35f, x, y + r * .25f, Ui.c(INK), 1.8f);
        dl.addCircleFilled(x, y + r * .55f, 1.1f, Ui.c(INK));
    }
    private void offsetDashes(Vec3d a, Vec3d b, int rgb, float offset, float width) {
        float ax = view.sx(a), ay = view.sy(a), bx = view.sx(b), by = view.sy(b);
        if (Float.isNaN(ax + bx)) return;
        double l = Math.hypot(bx - ax, by - ay);
        if (l < 1) return;
        float nx = (float) (-(by - ay) / l) * offset, ny = (float) ((bx - ax) / l) * offset;
        double dash = 9 * s, phase = seconds * 14 * s % (2 * dash);
        for (double t = -phase; t < l && budget-- > 0; t += 2 * dash) {
            double t0 = Math.max(0, t) / l, t1 = Math.min(l, t + dash) / l;
            if (t1 <= t0) continue;
            dl.addLine((float) (ax + (bx - ax) * t0) + nx, (float) (ay + (by - ay) * t0) + ny, (float) (ax + (bx - ax) * t1) + nx, (float) (ay + (by - ay) * t1) + ny, Ui.c(rgb), width);
        }
    }

    // ------------------------------------------------------------------ guides

    private void guide(Guide g) {
        List<Vec3d> pts = g.points().stream().map(g.frame()::point).toList();
        if (pts.isEmpty()) return;
        float a = (float) g.opacity(), width = (float) g.width();
        int rgb = g.color();
        Vec3d first = pts.getFirst();
        switch (g.kind()) {
            case LINE, ARROW -> {
                path(pts, g.closed(), rgb, width * 3.2f, a * .16f, false, g.xray());
                path(pts, g.closed(), rgb, width, a, g.dashed(), g.xray());
                if (g.kind() == Guide.Kind.ARROW || g.flow()) heads(pts, g, rgb, a);
                if (!g.label().isBlank()) label(pts.get(pts.size() / 2), g.label(), rgb, g.xray());
            }
            case LABEL -> label(first, g.label(), rgb, g.xray());
            case MARKER -> {
                if (!g.xray() && !view.sees(first)) return;
                float x = view.sx(first), y = view.sy(first), r = (float) Math.max(2, 5 * Math.max(.2, g.size() == 0 ? 1 : g.size())) * s;
                if (Float.isNaN(x)) return;
                dl.addCircleFilled(x, y, r + 3 * s, Ui.c(rgb, a * .2f));
                dl.addCircleFilled(x, y, r, Ui.c(rgb, a));
                if (!g.label().isBlank()) text(x + r + 4 * s, y - 7 * s, g.label(), rgb);
            }
            case BOX -> {
                Vec3d b = pts.size() > 1 ? pts.get(1) : first;
                wire(first, b, Ui.c(rgb, a), width);
                if (!g.label().isBlank()) label(first.add(b).scale(.5), g.label(), rgb, true);
            }
            case RING -> { ring(first, g.frame().direction(g.axis()).normalize(), g.size(), Ui.c(rgb, a), width); if (!g.label().isBlank()) label(first, g.label(), rgb, true); }
            case DIMENSION -> {
                Vec3d b = pts.size() > 1 ? pts.getLast() : first;
                path(List.of(first, b), false, rgb, width, a, false, g.xray());
                for (Vec3d e : List.of(first, b)) { float x = view.sx(e), y = view.sy(e); if (!Float.isNaN(x)) dl.addCircleFilled(x, y, 3 * s, Ui.c(rgb, a)); }
                label(first.add(b).scale(.5), g.label().isBlank() ? Vec3d.fmt(first.distance(b)) : g.label(), rgb, true);
            }
        }
    }
    private void label(Vec3d p, String value, int rgb, boolean xray) {
        if (!xray && !view.sees(p)) return;
        float x = view.sx(p), y = view.sy(p);
        if (!Float.isNaN(x)) text(x + 6 * s, y - 16 * s, value, rgb);
    }
    /** Arrow heads along a path; with flow they wander along it. */
    private void heads(List<Vec3d> pts, Guide g, int rgb, float a) {
        Curve path = new Curve(pts, g.closed());
        double total = path.length(), gap = g.size() > 0 ? g.size() : g.flow() ? 4 : 0;
        if (total < 1e-9) return;
        float r = (5 + (float) g.width() * 1.6f) * s;
        if (gap <= 0) { Vec3d end = path.at(total); chevron(end, end.sub(path.at(Math.max(0, total - .1))).normalize(), rgb, a, r); return; }
        gap = Math.max(gap, total / 400);
        for (double d = g.flow() ? seconds * 3 % gap : gap / 2; d <= total; d += gap) {
            Vec3d p = path.at(d), dir = path.at(Math.min(total, d + .05)).sub(path.at(Math.max(0, d - .05)));
            if (dir.length() < 1e-9 || !g.xray() && budget-- > 0 && !view.sees(p)) continue;
            chevron(p, dir.normalize(), rgb, a, r);
        }
    }

    // ------------------------------------------------------------------ drawing

    private void text(float x, float y, String value, int rgb) {
        int ink = Ui.c(INK, .9f);
        for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) if (i != 0 || j != 0) dl.addText(x + i, y + j, ink, value);
        dl.addText(x, y, Ui.c(rgb), value);
    }
    /** A polyline, dashed or cut where blocks hide it. */
    private void path(List<Vec3d> pts, boolean closed, int rgb, float width, float a, boolean dashed, boolean xray) {
        int color = Ui.c(rgb, a);
        double gone = 0;
        for (int i = 1; i < pts.size() + (closed && pts.size() > 2 ? 1 : 0); i++) {
            Vec3d p = pts.get(i - 1), q = pts.get(i % pts.size());
            double l = p.distance(q);
            if (!dashed && xray || budget <= 0) { view.stroke(dl, p, q, color, width); continue; }
            int n = (int) Math.clamp(Math.ceil(l * 2), 1, 256);
            Vec3d run = null;
            for (int k = 0; k < n; k++) {
                Vec3d mid = p.add(q.sub(p).scale((k + .5) / n));
                budget--;
                boolean on = (!dashed || ((long) Math.floor(gone + (k + .5) * l / n) & 1) == 0) && (xray || view.sees(mid));
                if (on && run == null) run = p.add(q.sub(p).scale((double) k / n));
                if (!on && run != null) { view.stroke(dl, run, p.add(q.sub(p).scale((double) k / n)), color, width); run = null; }
            }
            if (run != null) view.stroke(dl, run, q, color, width);
            gone += l;
        }
    }
    private void arrow(Vec3d a, Vec3d b, int rgb, float alpha, float width) {
        float ax = view.sx(a), ay = view.sy(a), bx = view.sx(b), by = view.sy(b);
        if (Float.isNaN(ax + bx)) return;
        double l = Math.hypot(bx - ax, by - ay);
        int color = Ui.c(rgb, alpha);
        if (l < 6 * s) { dl.addCircle(bx, by, 6 * s, color, 18, width * .6f); dl.addCircleFilled(bx, by, 2 * s, color); return; }     // pointing at the viewer
        float ux = (float) ((bx - ax) / l), uy = (float) ((by - ay) / l), h = Math.min(12 * s, (float) l * .5f), r = h * .5f;
        dl.addLine(ax, ay, bx - ux * h * .8f, by - uy * h * .8f, Ui.c(INK, .6f * alpha), width + 2.5f);
        dl.addLine(ax, ay, bx - ux * h * .8f, by - uy * h * .8f, color, width);
        dl.addTriangleFilled(bx, by, bx - ux * h - uy * r, by - uy * h + ux * r, bx - ux * h + uy * r, by - uy * h - ux * r, color);
    }
    private void chevron(Vec3d p, Vec3d dir, int rgb, float a, float r) {
        float x = view.sx(p), y = view.sy(p), x1 = view.sx(p.add(dir.scale(.05))), y1 = view.sy(p.add(dir.scale(.05)));
        double l = Math.hypot(x1 - x, y1 - y);
        if (Float.isNaN(x + x1)) return;
        if (l < .05 / view.unit(p) * .15) { dl.addCircle(x, y, r * .6f, Ui.c(rgb, a), 14, 2); return; }
        float ux = (float) ((x1 - x) / l), uy = (float) ((y1 - y) / l), w = r * .7f;
        dl.addLine(x - ux * w - uy * w, y - uy * w + ux * w, x + ux * w * .5f, y + uy * w * .5f, Ui.c(rgb, a), 2.4f * s);
        dl.addLine(x - ux * w + uy * w, y - uy * w - ux * w, x + ux * w * .5f, y + uy * w * .5f, Ui.c(rgb, a), 2.4f * s);
    }
    /** A circle around an axis; returns the pointer's distance to it in pixels. */
    private double ring(Vec3d p, Vec3d axis, double r, int color, float width) {
        Vec3d[] d = HandleMath.across(axis);
        Vec3d last = p.add(d[0].scale(r));
        double near = Double.MAX_VALUE;
        for (int i = 1; i <= 48; i++) {
            double t = i * Math.PI / 24;
            Vec3d q = p.add(d[0].scale(r * Math.cos(t))).add(d[1].scale(r * Math.sin(t)));
            view.stroke(dl, last, q, color, width);
            float ax = view.sx(last), bx = view.sx(q);
            if (!Float.isNaN(ax + bx)) near = Math.min(near, HandleMath.toSegment(mx, my, ax, view.sy(last), bx, view.sy(q))[0]);
            last = q;
        }
        return near;
    }
    /** A parallelogram; returns whether the pointer is in it. */
    private boolean quad(Vec3d corner, Vec3d u, Vec3d v, int color, float edge) {
        Vec3d[] c = {corner, corner.add(u), corner.add(u).add(v), corner.add(v)};
        float[] x = new float[4], y = new float[4];
        for (int i = 0; i < 4; i++) { x[i] = view.sx(c[i]); y[i] = view.sy(c[i]); if (Float.isNaN(x[i])) return false; }
        dl.addQuadFilled(x[0], y[0], x[1], y[1], x[2], y[2], x[3], y[3], color);
        if (edge > 0) dl.addQuad(x[0], y[0], x[1], y[1], x[2], y[2], x[3], y[3], color, edge);
        boolean in = false;
        double area = 0;
        for (int i = 0, j = 3; i < 4; j = i++) {
            area += x[j] * y[i] - x[i] * y[j];
            if ((y[i] > my) != (y[j] > my) && mx < (x[j] - x[i]) * (my - y[i]) / (y[j] - y[i]) + x[i]) in = !in;
        }
        return in && Math.abs(area) > 60;                                      // seen edge-on it cannot be grabbed
    }
    private void box(Vec3d p, float r, int color) {
        float x = view.sx(p), y = view.sy(p);
        if (Float.isNaN(x)) return;
        r *= s;
        dl.addRectFilled(x - r - 1, y - r - 1, x + r + 1, y + r + 1, Ui.c(INK, .8f));
        dl.addRectFilled(x - r, y - r, x + r, y + r, color);
    }
    /** Points differ by shape as well as colour: 1 the start (triangle), 2 the end (square), else a circle. */
    private void marker(float x, float y, float r, int shape, int rgb, float a) {
        int ink = Ui.c(INK, .95f * a), color = Ui.c(rgb, a);
        switch (shape) {
            case 1 -> {
                float q = r * 1.35f;
                dl.addTriangleFilled(x + q + 2, y, x - q * .8f - 1.5f, y - q - 2, x - q * .8f - 1.5f, y + q + 2, ink);
                dl.addTriangleFilled(x + q, y, x - q * .8f, y - q, x - q * .8f, y + q, color);
            }
            case 2 -> { dl.addRectFilled(x - r - 1.5f, y - r - 1.5f, x + r + 1.5f, y + r + 1.5f, ink); dl.addRectFilled(x - r, y - r, x + r, y + r, color); }
            default -> { dl.addCircleFilled(x, y, r + 1.6f, ink); dl.addCircleFilled(x, y, r, color); }
        }
    }
    /** The outline of the blocks from {@code a} to {@code b}. */
    private void wire(Vec3d a, Vec3d b, int color, float width) {
        double[] lo = new double[3], hi = new double[3];
        for (int i = 0; i < 3; i++) { lo[i] = Math.min(a.get(i), b.get(i)) - .5; hi[i] = Math.max(a.get(i), b.get(i)) + .5; }
        for (int i = 0; i < 8; i++) for (int bit = 1; bit < 8; bit <<= 1) if ((i & bit) == 0) {
            int j = i | bit;
            view.stroke(dl, new Vec3d((i & 1) == 0 ? lo[0] : hi[0], (i & 2) == 0 ? lo[1] : hi[1], (i & 4) == 0 ? lo[2] : hi[2]),
                    new Vec3d((j & 1) == 0 ? lo[0] : hi[0], (j & 2) == 0 ? lo[1] : hi[1], (j & 4) == 0 ? lo[2] : hi[2]), color, width);
        }
    }

    private void tip() {
        String text = switch (hot.part()) {
            case HANDLE -> {
                Handle h = (Handle) hot.what();
                HandleDrag d = checked.get(h.key());
                StringBuilder t = new StringBuilder(h.label.isBlank() ? h.id : h.label);
                if (d != null && d.problem() == null && !d.value().isEmpty()) t.append(": ").append(d.value());
                if (!h.tooltip.isBlank()) t.append('\n').append(h.tooltip);
                if (h.kind == Handle.Kind.CONNECTION) t.append('\n').append(h.role).append(h.connectionType.isBlank() ? "" : " · " + h.connectionType);
                if (d != null && d.problem() != null) t.append('\n').append(d.problem());
                else if (h.kind == Handle.Kind.CURVE) t.append("\nClick to edit the points");
                else if (!h.bindings.isEmpty() && h.kind != Handle.Kind.TOGGLE && h.kind != Handle.Kind.CHOICE && h.kind != Handle.Kind.DIRECTION) t.append("\nDrag. Shift: fine, Ctrl: other snapping, double-click: type a value");
                yield t.toString();
            }
            case POINT -> {
                SplineData d = spline.base();
                int id = (Integer) hot.what(), i = d.index(id);
                if (i < 0) yield null;
                StringBuilder t = new StringBuilder("Point " + i + (i == 0 ? " (start)" : i == d.size() - 1 ? " (end)" : "") + "   " + d.points().get(i).format());
                if (i > 0 || d.closed()) { int before = (i + d.size() - 1) % d.size(); if (before < d.spans()) t.append("\nFrom point ").append(before).append(": ").append(RouteValidator.blocks(d.vector(before).length())); }
                if (i < d.spans()) t.append("\nTo point ").append(d.end(i)).append(": ").append(RouteValidator.blocks(d.vector(i).length()));
                yield t.toString();
            }
            case SPAN -> hot.index() < spline.base().spans() ? "Segment " + hot.index() + " → " + spline.base().end(hot.index()) + "   " + RouteValidator.blocks(spline.base().vector(hot.index()).length()) : null;
            case END -> "Extend the route. Drag, or click and then click the new place";
            case MIDDLE -> "Insert a point here";
            case FINDING -> ((Diagnostic) hot.what()).text();
            default -> null;
        };
        if (text != null) ImGui.setTooltip(text);
    }

    /** The running operation, or what the keys do. */
    private void hud() {
        float x = view.left() + 12 * s, y = view.top() + 10 * s, line = ImGui.getTextLineHeightWithSpacing();
        if (view.stale) { text(x, y, "Showing the last result that worked", AMBER); y += line; }
        if (spline == null) return;
        if (spline.busy()) {
            List<String> lines = spline.hud();
            float width = 0;
            for (String l : lines) width = Math.max(width, ImGui.calcTextSizeX(l));
            dl.addRectFilled(x - 6 * s, y - 4 * s, x + width + 10 * s, y + line * lines.size() + 4 * s, Ui.c(INK, .85f), 5);
            for (int i = 0; i < lines.size(); i++) {
                String l = lines.get(i);
                int rgb = i == 0 ? SELECTED : i == lines.size() - 1 && !spline.note().isEmpty() ? AMBER : ACTIVE;
                if (l.startsWith("Axis: ")) rgb = AXIS["XYZ".indexOf(l.charAt(6))];
                dl.addText(x, y + line * i, Ui.c(rgb), l);
            }
        }
        if (!editing) return;
        String keys = spline.tool() == Tool.DRAW ? "Click: point   Enter: finish   Esc: cancel   P: plane (" + plane.label + ")   X Y Z: axis   Backspace: undo point"
                : spline.busy() ? "X Y Z: axis   0-9: distance   Enter: confirm   Esc: cancel   Shift X Y Z: lock axis   Shift: fine   Ctrl: snapping   =: absolute"
                : "Tab: leave   E: extrude   G: move   R: rotate   S: scale   D: draw   W: insert   X: delete   A: all   B: box   M: points/segments";
        float left = view.left() + 84 * s, bottom = view.top() + view.height() - 8 * s, room = view.left() + view.width() - 14 * s - left;     // right of the axis gizmo
        while (ImGui.calcTextSizeX(keys) > room && keys.lastIndexOf("   ") > 0) keys = keys.substring(0, keys.lastIndexOf("   "));
        if (ImGui.calcTextSizeX(keys) <= room) {
            dl.addRectFilled(left - 6 * s, bottom - line - 2 * s, left + ImGui.calcTextSizeX(keys) + 6 * s, bottom, Ui.c(INK, .8f), 4);
            dl.addText(left, bottom - line, Ui.c(0xC8D2E0), keys);
        }
        dl.addRect(view.left() + 1, view.top() + 1, view.left() + view.width() - 1, view.top() + view.height() - 1, Ui.c(SELECTED, .7f), 0, 0, 2);
    }

    // ------------------------------------------------------------------ toolbar and menus (ImGui windows)

    /** The tools of spline edit mode, one row. */
    void toolbar() {
        if (!editing || spline == null) return;
        ImGui.textDisabled("Edit Spline");
        tool("Select", hideGizmo, () -> hideGizmo = true);
        tool("Move", !hideGizmo && gizmo == Tool.GRAB, () -> { hideGizmo = false; gizmo = Tool.GRAB; });
        tool("Extrude", !hideGizmo && gizmo == Tool.EXTRUDE, () -> { hideGizmo = false; gizmo = Tool.EXTRUDE; });
        tool("Rotate", !hideGizmo && gizmo == Tool.ROTATE, () -> { hideGizmo = false; gizmo = Tool.ROTATE; });
        tool("Scale", !hideGizmo && gizmo == Tool.SCALE, () -> { hideGizmo = false; gizmo = Tool.SCALE; });
        tool("Insert point", false, () -> insertAfter(spline.active(), insert));
        tool("Delete point", false, () -> run("spline.delete"));
        tool("Draw spline", spline.tool() == Tool.DRAW, () -> begin(Tool.DRAW, false));
        tool("Extend...", false, () -> ImGui.openPopup("##spline-extend"));
        if (ImGui.beginPopup("##spline-extend")) { extend(); ImGui.endPopup(); }
        tool("Options", false, () -> ImGui.openPopup("##spline-options"));
        if (ImGui.beginPopup("##spline-options")) { options(); ImGui.endPopup(); }
        WorkbenchWindow.toolbarItem("Points");
        for (Mode m : Mode.values()) {
            if (m != Mode.VERTEX) ImGui.sameLine();
            if (ImGui.radioButton(m == Mode.VERTEX ? "Points" : m == Mode.SEGMENT ? "Segments" : "Whole", spline.mode() == m)) spline.mode(m);
        }
        tool("Done", false, this::toggle);
    }
    private static void tool(String label, boolean on, Runnable run) {
        WorkbenchWindow.toolbarItem(label);
        if (Ui.button(label, on, true, 0, null)) run.run();
    }
    /** Six directions and a distance: extends the route without turning the camera. */
    private void extend() {
        ImGui.textDisabled("Extend the route from its " + (spline.active() != null && spline.base().index(spline.active()) == 0 ? "start" : "end"));
        ImGui.setNextItemWidth(90 * s);
        ImGui.inputText("blocks", distance);
        double by;
        try { by = Double.parseDouble(distance.get().strip().replace(',', '.')); } catch (NumberFormatException e) { ImGui.textDisabled("Type a number"); return; }
        for (int i = 0; i < 6; i++) {
            int axis = new int[]{0, 0, 1, 1, 2, 2}[i];
            boolean plus = i % 2 == 0;
            if (plus && i > 0) ImGui.separator();
            if (ImGui.button(direction(axis, plus))) extend(axis, plus, by);
            if (plus) ImGui.sameLine();
        }
        if (ImGui.checkbox("Keep extruding after a confirm", spline.continuous)) spline.continuous = !spline.continuous;
    }
    /** One extrusion of an exact length along a world direction. */
    boolean extend(int axis, boolean positive, double blocks) {
        SplineData d = spline.base();
        if (d.size() > 0 && (spline.active() == null || spline.base().index(spline.active()) != 0)) spline.click(d.ids().getLast(), false);
        boolean again = spline.continuous;
        spline.continuous = false;
        if (!begin(Tool.EXTRUDE, false)) return false;
        int local = localAxis(axis);
        spline.direction(local, frame().localDirection(unit(axis)).get(local) > 0 == positive);
        for (char c : Vec3d.fmt(blocks).toCharArray()) spline.type(c);
        push();
        int before = d.size();
        finish();
        spline.continuous = again;
        return spline.base().size() > before;
    }
    private void options() {
        combo("New points", insert.label, Insert.values(), v -> v.label, v -> { insert = v; w.saveView(); });
        combo("Pivot", spline.pivot.label, Pivot.values(), v -> v.label, v -> spline.pivot = v);
        if (spline.pivot == Pivot.CUSTOM) { double[] v = vector("Pivot at", spline.customPivot); if (v != null) spline.customPivot = new Vec3d(v[0], v[1], v[2]); }
        combo("Draw on", plane.label, Plane.values(), v -> v.label, v -> plane = v);
        if (plane == Plane.CUSTOM) {
            double[] v = vector("Plane at", planeAt); if (v != null) planeAt = new Vec3d(v[0], v[1], v[2]);
            v = vector("Plane normal", planeNormal); if (v != null) planeNormal = new Vec3d(v[0], v[1], v[2]);
        }
        Node n = node();
        if (n == null) return;
        ImGui.separator();
        if (curveHandle != null && curveHandle.spline != null && !curveHandle.spline.equals(n.spline.options())) ImGui.textDisabled("Routing and snapping are set by the asset's handle");
        w.splineSettings(n);
    }
    private static double[] vector(String label, Vec3d v) {
        float[] f = {(float) v.x(), (float) v.y(), (float) v.z()};
        ImGui.setNextItemWidth(180 * Ui.s());
        return ImGui.inputFloat3(label, f) ? new double[]{f[0], f[1], f[2]} : null;
    }
    static <T> void combo(String label, String now, T[] values, java.util.function.Function<T,String> name, java.util.function.Consumer<T> pick) {
        ImGui.setNextItemWidth(180 * Ui.s());
        if (!ImGui.beginCombo(label, now)) return;
        for (T v : values) if (ImGui.selectable(name.apply(v), name.apply(v).equals(now))) pick.accept(v);
        ImGui.endCombo();
    }

    void popups() {
        if (openEntry) { ImGui.openPopup("##handle-value"); openEntry = false; }
        if (openMenu) { ImGui.openPopup("##viewport-menu"); openMenu = false; }
        if (openChoices) { ImGui.openPopup("##handle-choices"); openChoices = false; }
        if (ImGui.beginPopup("##handle-value")) {
            if (entry != null) {
                HandleDrag d = new HandleDrag(w.root(), entry);
                ImGui.textDisabled((entry.label.isBlank() ? entry.id : entry.label) + (entryAxis < 0 ? "" : " " + "XYZ".charAt(entryAxis)) + "   now " + d.value());
                if (ImGui.isWindowAppearing()) ImGui.setKeyboardFocusHere();
                if (ImGui.inputText("##value", entryText, imgui.flag.ImGuiInputTextFlags.EnterReturnsTrue)) {
                    try { double v = Double.parseDouble(entryText.get().strip().replace(',', '.')); change(() -> d.enter(v, entryAxis)); }
                    catch (NumberFormatException e) { say("Type a number"); }
                    ImGui.closeCurrentPopup();
                }
            }
            ImGui.endPopup();
        }
        if (ImGui.beginPopup("##handle-choices")) {
            if (choicesFor != null) {
                HandleDrag d = new HandleDrag(w.root(), choicesFor);
                List<String> names = d.options();
                int now = d.selected();
                for (int i = 0; i < names.size(); i++) { int pick = i; if (ImGui.menuItem(names.get(i) + "##" + i, "", i == now)) change(() -> d.choose(pick)); }
            }
            ImGui.endPopup();
        }
        if (ImGui.beginPopup("##viewport-menu")) { menu(); ImGui.endPopup(); }
    }
    private void menu() {
        if (menuFor != null && menuFor.part() == Part.HANDLE) {
            Handle h = (Handle) menuFor.what();
            ImGui.textDisabled(h.label.isBlank() ? h.id : h.label);
            HandleDrag d = new HandleDrag(w.root(), h);
            if (d.problem() != null) ImGui.textDisabled(d.problem());
            if (h.kind == Handle.Kind.CURVE) { if (ImGui.menuItem("Edit spline")) edit(h.curve); }
            else if (d.problem() == null && ImGui.menuItem("Type a value...")) ask(h, menuFor.index());
            if (ImGui.menuItem("Select its node")) w.reveal(h.source);
            Node n = h.source == null ? null : h.source.find(w.root());
            if (n != null && n.op == Op.HANDLE && h.kind != Handle.Kind.CURVE && ImGui.menuItem("Bind parameter...")) { w.reveal(h.source); w.pickBinding(n, "value"); }
            for (ParamBinding p : d.targets()) if (p.editable() && ImGui.menuItem("Show " + p.label())) w.reveal(p.at);
            return;
        }
        if (menuFor != null && menuFor.part() == Part.FINDING) {
            Diagnostic d = (Diagnostic) menuFor.what();
            ImGui.textDisabled(d.title());
            fixes(d);
            return;
        }
        if (spline == null) return;
        if (!editing) { if (ImGui.menuItem("Edit spline", "Tab")) edit(at); ImGui.separator(); }
        List<Integer> spans = spline.spans();
        if (!spans.isEmpty()) {
            int span = spans.getFirst();
            ImGui.textDisabled("Segment " + span + " → " + spline.base().end(span));
            ImGui.setNextItemWidth(80 * s);
            if (ImGui.isWindowAppearing()) distance.set(Vec3d.fmt(spline.base().vector(span).length()));
            if (ImGui.inputText("Exact length", distance, imgui.flag.ImGuiInputTextFlags.EnterReturnsTrue)) {
                try { double v = Double.parseDouble(distance.get().strip().replace(',', '.')); once("Segment length", () -> spline.length(span, v)); } catch (NumberFormatException e) { say("Type a number"); }
                ImGui.closeCurrentPopup();
            }
            if (ImGui.menuItem("Move", "G")) begin(Tool.GRAB, false);
            if (ImGui.menuItem("Insert point in the middle")) once("Insert point", () -> spline.insertMidpoint(span));
            if (ImGui.beginMenu("Subdivide")) { for (int k : List.of(2, 3, 4, 8)) if (ImGui.menuItem("into " + k)) once("Subdivide", () -> spline.subdivide(span, k)); ImGui.endMenu(); }
        } else if (spline.active() != null) {
            Integer id = spline.active();
            ImGui.textDisabled("Point " + spline.base().index(id));
            if (ImGui.menuItem("Extrude", "E")) begin(Tool.EXTRUDE, false);
            if (ImGui.menuItem("Move", "G")) begin(Tool.GRAB, false);
            if (ImGui.beginMenu("Extend to")) { extend(); ImGui.endMenu(); }
            if (ImGui.beginMenu("Insert after")) { for (Insert how : Insert.values()) if (ImGui.menuItem(how.label)) insertAfter(id, how); ImGui.endMenu(); }
            if (ImGui.menuItem("Look at it", "F")) view.focus(world(spline.base().point(id)));
            if (SplineSpec.type(node()) == SplineType.BEZIER && ImGui.beginMenu("Tangents")) {
                for (var t : SplineData.TangentType.values()) if (ImGui.menuItem(t.name().charAt(0) + t.name().substring(1).toLowerCase(Locale.ROOT))) once("Tangents", () -> spline.tangentType(t));
                ImGui.endMenu();
            }
        }
        if (spline.vertices().size() > 1 && ImGui.beginMenu("Align to the active point")) {
            for (int i = 0; i < 3; i++) { int axis = i; if (ImGui.menuItem("Same " + "XYZ".charAt(i))) once("Align", () -> spline.align(localAxis(axis))); }
            ImGui.endMenu();
        }
        if (!spline.vertices().isEmpty() && ImGui.menuItem("Delete", "X")) run("spline.delete");
        ImGui.separator();
        if (ImGui.menuItem("Dissolve redundant points", "Ctrl X")) run("spline.dissolve");
        if (ImGui.menuItem("Reverse direction", "Shift R")) run("spline.reverse");
        if (ImGui.menuItem(spline.base().closed() ? "Open the spline" : "Close the spline", "Alt C")) run("spline.close");
        if (ImGui.menuItem("Draw more points", "D")) run("spline.draw");
    }
    void fixes(Diagnostic d) {
        boolean any = false;
        for (Diagnostic.Fix fix : d.fixes()) {
            if (ImGui.menuItem(fix.label())) apply(d, fix);
            else if (ImGui.isItemHovered()) { preview(d, fix); any = true; }
        }
        if (d.fixes().isEmpty()) ImGui.textDisabled("No automatic correction");
        if (!any && fixFor == d) { fixPreview = null; fixFor = null; }
    }
    void clearPreview() { fixPreview = null; fixFor = null; }
}
