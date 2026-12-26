package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.view.Ui;
import dev.vitruvius.editor.workbench.Annotations.CheckSpec;
import dev.vitruvius.editor.workbench.AssemblyGraph.*;
import dev.vitruvius.editor.workbench.SplineEditor.Insert;
import dev.vitruvius.editor.workbench.SplineOptions.*;
import imgui.ImGui;
import java.util.*;
import java.util.function.*;

/** Parameter panels of the Curve, Guide, Handle and Validation nodes, the binding picker and the list of findings. */
final class AnnotationInspector {
    private final WorkbenchWindow w;
    private final ViewportOverlay overlay;
    /** A handle waiting for the parameter it should edit. */
    private record Pick(Origin handle, String channel) {}
    private Pick pick;
    boolean panel = true;
    private boolean errors = true, warnings = true, infos = true, onlySelected, details;

    AnnotationInspector(WorkbenchWindow w, ViewportOverlay overlay) { this.w = w; this.overlay = overlay; }

    void draw(Node n) {
        switch (n.op) {
            case CURVE -> curve(n);
            case GUIDE -> guide(n);
            case HANDLE -> handle(n);
            case VALIDATE -> check(n);
            case VALIDATION_GATE -> {
                combo("Stop placement on", n.check.gate, CheckSpec.Gate.values(), g -> g.label, g -> n.check.gate = g);
                ImGui.textWrapped("The preview stays visible. Placing, baking and exporting are refused while such findings exist.");
            }
            case CURVE_MEASURE -> {
                strings("Measure", n.measure, AnnotationNodes.MEASURES, v -> n.measure = v);
                if (n.measure.equals("segment_length") || n.measure.equals("distance")) if (WorkbenchWindow.free(n, "index")) w.integer("Index", (int) n.value, v -> n.value = Math.max(0, v));
            }
            case CURVE_SAMPLE -> {
                strings("Sample", n.measure, AnnotationNodes.SAMPLES, v -> n.measure = v);
                if (WorkbenchWindow.free(n, "distance") && !n.measure.equals("end")) w.number(n.measure.equals("point") ? "Point" : "Distance", n.value, v -> n.value = v);
            }
            case CURVE_TRIM -> {
                if (WorkbenchWindow.free(n, "along")) w.number("From", n.mathA, v -> n.mathA = Math.max(0, v));
                if (WorkbenchWindow.free(n, "distance")) w.number("Length", n.value, v -> n.value = Math.max(0, v));
                Ui.tooltip("Blocks kept along the curve. The curve's own points stay as they are.");
            }
            default -> { }
        }
    }

    // ------------------------------------------------------------------ small fields

    private void check(String label, boolean value, String tip, Runnable flip) {
        if (ImGui.checkbox(label, value)) w.edit(label, flip);
        if (tip != null) Ui.tooltip(tip);
    }
    private <T> void combo(String label, T now, T[] values, Function<T,String> name, Consumer<T> pick) {
        if (!WorkbenchWindow.parameterCombo(label, name.apply(now))) return;
        for (T v : values) if (ImGui.selectable(name.apply(v), v == now) && v != now) w.edit(label, () -> pick.accept(v));
        ImGui.endCombo();
    }
    private void strings(String label, String now, List<String> values, Consumer<String> pick) {
        if (!WorkbenchWindow.parameterCombo(label, now.replace('_', ' '))) return;
        for (String v : values) if (ImGui.selectable(v.replace('_', ' '), v.equals(now))) w.edit(label, () -> pick.accept(v));
        ImGui.endCombo();
    }
    private void color(String label, int rgb, IntConsumer set) {
        float[] c = {(rgb >> 16 & 255) / 255f, (rgb >> 8 & 255) / 255f, (rgb & 255) / 255f};
        boolean edited = ImGui.colorEdit3(WorkbenchWindow.parameterField(label, 0), c);
        w.numericItem(edited, () -> set.accept(Math.round(c[0] * 255) << 16 | Math.round(c[1] * 255) << 8 | Math.round(c[2] * 255)));
    }
    private <E extends Enum<E>> void bits(String title, E[] values, int now, Function<E,String> name, IntConsumer set) {
        if (!ImGui.treeNode(title)) return;
        for (E v : values) {
            int bit = 1 << v.ordinal();
            if (ImGui.checkbox(name.apply(v), (now & bit) != 0)) w.edit(title, () -> set.accept(now ^ bit));
        }
        ImGui.treePop();
    }
    private static String pretty(Enum<?> e) { return e.name().charAt(0) + e.name().substring(1).toLowerCase(Locale.ROOT); }

    // ------------------------------------------------------------------ curve

    private void curve(Node n) {
        SplineEditor spline = overlay.splineOf(n);
        boolean on = overlay.editing() && spline != null;
        if (Ui.button(on ? "Leave spline editing" : "Edit Spline", on, true, 0, "Edit the points in the viewport (Tab)")) {
            if (on) overlay.toggle(); else overlay.edit(new Origin(w.scopePath(), n.id));
        }
        splineSettings(n);
        check("Closed", n.curveClosed, "Join the last point to the first.", () -> n.curveClosed = !n.curveClosed);
        if (spline == null) { ImGui.textDisabled("Another curve is being edited"); return; }
        SplineData d = spline.base();
        ImGui.separatorText(d.size() + " points");
        for (int i = 0; i < d.size(); i++) {
            int index = i, id = d.ids().get(i);
            ImGui.pushID("pt" + id);
            boolean selected = spline.selected(id), wrong = finding(n, id);
            if (Objects.equals(overlay.scrollTo, id)) { ImGui.setScrollHereY(.4f); overlay.scrollTo = null; }
            String name = "Point " + i + (d.closed() ? "" : i == 0 ? "   start" : i == d.size() - 1 ? "   end" : "") + (wrong ? "   ! has a problem" : "");
            if (Objects.equals(overlay.hoveredPoint(), id)) name += "   <";
            if (ImGui.selectable(name + "###row", selected)) spline.click(id, ImGui.getIO().getKeyShift());
            if (ImGui.isItemHovered()) overlay.inspectorHover = id;
            w.vector3d("##xyz", d.points().get(i), v -> n.curvePoints.set(index, v));
            if (ImGui.smallButton("Insert after")) overlay.insertAfter(id, overlay.insert);
            Ui.tooltip("New points: " + overlay.insert.label + ". Right-click for other places.");
            if (ImGui.beginPopupContextItem("##insert")) {
                for (Insert how : Insert.values()) if (ImGui.menuItem(how.label, "", how == overlay.insert)) { overlay.insert = how; w.saveView(); overlay.insertAfter(id, how); }
                ImGui.endPopup();
            }
            ImGui.sameLine();
            if (d.size() > 2 && ImGui.smallButton("Remove")) { spline.click(id, false); overlay.once("Remove point", spline::delete); }
            if (n.spline != null && n.spline.bezier) {
                ImGui.sameLine();
                ImGui.setNextItemWidth(110 * Ui.s());
                var t = d.tangent(i);
                if (ImGui.beginCombo("##tangent", pretty(t.type()))) {
                    for (var type : SplineData.TangentType.values()) if (ImGui.selectable(pretty(type), type == t.type())) { spline.click(id, false); overlay.once("Tangents", () -> spline.tangentType(type)); }
                    ImGui.endCombo();
                }
            }
            ImGui.popID();
        }
        if (ImGui.button("Add point")) overlay.insertAfter(null, Insert.INHERIT);
        Ui.tooltip("The new point starts exactly where the last one is. Drag it in the viewport, or type its coordinates.");
    }
    private boolean finding(Node n, int id) {
        Origin at = new Origin(w.scopePath(), n.id);
        return w.geometry().notes.diagnostics.stream().anyMatch(d -> at.equals(d.curve()) && d.severity() != Diagnostic.Severity.INFO && d.pointIds().contains(id) && !overlay.provisional(d));
    }

    /** How a curve may be edited: shared by the Curve node, a curve handle and the viewport's options. */
    void splineSettings(Node n) {
        SplineSpec s = n.spline;
        if (n.op == Op.CURVE) {
            SplineType now = SplineSpec.type(n);
            var allowed = s.options().types();
            combo("Spline type", now, Arrays.stream(SplineType.values()).filter(t -> t == now || allowed.contains(t)).toArray(SplineType[]::new), t -> t.label, t -> SplineSpec.type(n, t));
        }
        combo("Routing", s.routing, Routing.values(), r -> r.label, r -> s.routing = r);
        Ui.tooltip("What viewport edits may do. Points typed here are never changed.");
        if (s.routing.orthogonal()) combo("Diagonal moves", s.diagonal, Diagonal.values(), d -> d.label, d -> s.diagonal = d);
        w.number("Snap", s.snap, v -> s.snap = Math.clamp(v, 0, 256));
        Ui.tooltip("Blocks. 0 turns grid snapping off.");
        for (double v : new double[]{.125, .25, .5, 1, 2, 4}) {
            if (v != .125) ImGui.sameLine();
            if (ImGui.smallButton(Vec3d.fmt(v) + "##snap")) w.edit("Snap", () -> s.snap = v);
        }
        check("Keep height in free moves", s.keepLevel, "Moving without an axis stays on the level the point is on. Press Y to change the height.", () -> s.keepLevel = !s.keepLevel);
        bits("Snap to", Snap.values(), s.targets, v -> v.label, v -> s.targets = v);
        bits("Show", Show.values(), s.shown, v -> v == Show.XRAY ? "Points through blocks" : pretty(v), v -> s.shown = v);
        bits("Allowed tools", Allow.values(), s.allowed, v -> v == Allow.SEGMENT ? "Edit segments" : pretty(v), v -> s.allowed = v);
        bits("Allowed spline types", SplineType.values(), s.types == 0 ? (1 << SplineType.values().length) - 1 : s.types, v -> v.label, v -> s.types = v);
    }

    // ------------------------------------------------------------------ guide

    private void guide(Node n) {
        Guide.Spec s = n.guide;
        combo("Guide", s.kind, Guide.Kind.values(), k -> k.label, k -> s.kind = k);
        w.string("Label", s.label, v -> s.label = v);
        boolean line = s.kind == Guide.Kind.LINE || s.kind == Guide.Kind.ARROW, curve = n.inputs.containsKey("curve");
        if (WorkbenchWindow.free(n, "position") && !(curve && s.kind != Guide.Kind.LABEL && s.kind != Guide.Kind.MARKER)) w.vector3d("Position", n.vector, v -> n.vector = v);
        if (WorkbenchWindow.free(n, "end") && !curve && (line || s.kind == Guide.Kind.BOX || s.kind == Guide.Kind.DIMENSION || s.kind == Guide.Kind.RING))
            w.vector3d(s.kind == Guide.Kind.RING ? "Axis" : "End", n.otherVector, v -> n.otherVector = v);
        if (s.kind == Guide.Kind.RING && WorkbenchWindow.free(n, "radius")) w.number("Radius", n.value, v -> n.value = Math.max(0, v));
        color("Colour", s.color, v -> s.color = v);
        w.number("Width", s.width, v -> s.width = Math.clamp(v, .5, 16));
        w.number("Opacity", s.opacity, v -> s.opacity = Math.clamp(v, 0, 1));
        if (line) {
            w.number("Arrow spacing", s.spacing, v -> s.spacing = Math.max(0, v));
            Ui.tooltip("Blocks between arrow heads. 0 puts one at the end.");
            check("Flowing arrows", s.flow, "Arrow heads travel along the line.", () -> s.flow = !s.flow);
            check("Dashed", s.dashed, null, () -> s.dashed = !s.dashed);
        }
        check("Through blocks", s.xray, "Off: blocks in front hide it.", () -> s.xray = !s.xray);
        check("Visible", s.visible, null, () -> s.visible = !s.visible);
        ImGui.textDisabled("Guides are never placed, baked or exported.");
    }

    // ------------------------------------------------------------------ handle

    private void handle(Node n) {
        Handle.Spec s = n.handle;
        Handle.Kind kind = s.kind;
        Origin here = new Origin(w.scopePath(), n.id);
        check("Enabled", s.enabled, null, () -> s.enabled = !s.enabled);
        combo("Handle", kind, Handle.Kind.values(), k -> k.label, k -> s.kind = k);
        w.string("Label", s.label, v -> s.label = v);
        if (kind == Handle.Kind.CURVE) {
            ImGui.textWrapped(n.inputs.containsKey("curve") ? "Makes the wired curve editable wherever this asset is shown." : "Wire the Curve node to edit into the curve input.");
            splineSettings(n);
        } else {
            ImGui.separatorText("Edits");
            binding(n, here, "value", kind == Handle.Kind.POSITION || kind == Handle.Kind.SCALE ? "All axes" : "Parameter");
            if (kind == Handle.Kind.POSITION || kind == Handle.Kind.SCALE) for (String c : List.of("x", "y", "z")) binding(n, here, c, c.toUpperCase(Locale.ROOT));
            ImGui.separatorText("Placement");
            if (WorkbenchWindow.free(n, "position")) w.vector3d("Position", n.vector, v -> n.vector = v);
            if (kind != Handle.Kind.POSITION && kind != Handle.Kind.SCALE && kind != Handle.Kind.CHOICE && WorkbenchWindow.free(n, "heading")) {
                w.vector3d(kind == Handle.Kind.CONNECTION ? "Faces" : "Axis", n.otherVector, v -> n.otherVector = v);
                for (int i = 0; i < 6; i++) {
                    int axis = i / 2, sign = i % 2 == 0 ? 1 : -1;
                    if (i > 0) ImGui.sameLine();
                    if (ImGui.smallButton((sign > 0 ? "+" : "-") + "XYZ".charAt(axis))) w.edit("Handle axis", () -> n.otherVector = Vec3d.ZERO.with(axis, sign));
                }
            }
            if (kind == Handle.Kind.RADIUS && WorkbenchWindow.free(n, "radius")) w.number("Shown radius", n.value, v -> n.value = Math.max(0, v));
            if (kind == Handle.Kind.POSITION || kind == Handle.Kind.SCALE) for (int i = 0; i < 3; i++) {
                int bit = 1 << i;
                if (i > 0) ImGui.sameLine();
                if (ImGui.checkbox("XYZ".charAt(i) + "##axes", (s.axes & bit) != 0)) w.edit("Handle axes", () -> s.axes ^= bit);
            }
            if (kind == Handle.Kind.SCALE) check("Uniform", s.uniform, null, () -> s.uniform = !s.uniform);
            if (kind == Handle.Kind.DIRECTION || kind == Handle.Kind.CHOICE) {
                w.string("Choices", String.join(", ", s.choices), v -> { s.choices.clear(); for (String c : v.split(",")) if (!c.isBlank()) s.choices.add(c.strip()); });
                Ui.tooltip(kind == Handle.Kind.DIRECTION ? "horizontal, all, or names such as north, east, up. Comma separated." : "Comma separated names. Empty: the parameter's own choices.");
            }
            if (kind == Handle.Kind.CONNECTION) {
                strings("Role", s.role, List.of("input", "output", "both"), v -> s.role = v);
                w.string("Connection type", s.connectionType, v -> s.connectionType = v);
                w.number("Snap distance", s.snapDistance, v -> s.snapDistance = Math.max(0, v));
                check("Must be connected", s.required, null, () -> s.required = !s.required);
            }
            if (kind != Handle.Kind.TOGGLE && kind != Handle.Kind.CHOICE && kind != Handle.Kind.DIRECTION) {
                w.number(kind == Handle.Kind.ROTATION ? "Snap (degrees)" : "Snap", s.snap, v -> s.snap = Math.max(0, v));
                w.number("Sensitivity", s.sensitivity, v -> s.sensitivity = v);
                check("Minimum", s.limitMin, null, () -> s.limitMin = !s.limitMin);
                if (s.limitMin) w.number("At least", s.minimum, v -> s.minimum = v);
                check("Maximum", s.limitMax, null, () -> s.limitMax = !s.limitMax);
                if (s.limitMax) w.number("At most", s.maximum, v -> s.maximum = v);
            }
        }
        if (!ImGui.collapsingHeader("Look and behaviour")) return;
        w.string("Stable ID", s.handleId, v -> s.handleId = v.strip());
        Ui.tooltip("Empty uses the node's own ID, which survives renames.");
        w.string("Tooltip", s.tooltip, v -> s.tooltip = v);
        if (kind == Handle.Kind.TOGGLE) strings("Icon", s.icon.isEmpty() ? "check" : s.icon, List.of("check", "arrow"), v -> s.icon = v.equals("check") ? "" : v);
        color("Colour", s.color, v -> s.color = v);
        color("Hover colour", s.hoverColor, v -> s.hoverColor = v);
        color("Active colour", s.activeColor, v -> s.activeColor = v);
        w.number("Opacity", s.opacity, v -> s.opacity = Math.clamp(v, 0, 1));
        w.number("Size", s.size, v -> s.size = Math.clamp(v, .1, 10));
        check("Same size at any zoom", s.screenSize, null, () -> s.screenSize = !s.screenSize);
        check("Through blocks", s.xray, "Off: blocks in front hide it.", () -> s.xray = !s.xray);
        check("World axes", s.worldSpace, "Off: the handle turns with the asset.", () -> s.worldSpace = !s.worldSpace);
        combo("Shown", s.showWhen, Handle.ShowWhen.values(), v -> v == Handle.ShowWhen.ALWAYS ? "Always" : "When its node is selected", v -> s.showWhen = v);
        check("Visible", s.visible, null, () -> s.visible = !s.visible);
        w.integer("Priority", s.priority, v -> s.priority = Math.clamp(v, -9, 9));
        Ui.tooltip("Where handles overlap, the higher one gets the click.");
    }

    private void binding(Node n, Origin here, String channel, String label) {
        ImGui.pushID("bind-" + channel);
        Handle.Binding b = n.handle.bind(channel);
        ParamBinding to = b == null ? null : ParamBinding.of(w.root(), here, b.path());
        ImGui.alignTextToFramePadding();
        ImGui.textUnformatted(label + ":");
        ImGui.sameLine();
        ImGui.textUnformatted(b == null ? "not bound" : to.editable() ? to.label() : "cannot be edited");
        ImGui.sameLine();
        boolean picking = pick != null && pick.handle().equals(here) && pick.channel().equals(channel);
        if (ImGui.smallButton(picking ? "Cancel" : "Bind parameter")) { if (picking) pick = null; else w.pickBinding(n, channel); }
        Ui.tooltip("Then select the node that has the parameter, and click the parameter.");
        if (b != null) {
            ImGui.sameLine();
            if (ImGui.smallButton("Unbind")) w.edit("Unbind", () -> n.handle.binds.remove(b));
            if (!to.editable()) ImGui.textWrapped(to.problem);
            if (ImGui.treeNode("Mapping")) { mapping(n, b); ImGui.treePop(); }
        }
        if (picking) ImGui.textWrapped("Select the node with the parameter in the graph.");
        ImGui.popID();
    }
    private void mapping(Node n, Handle.Binding b) {
        HandleMapping m = b.mapping();
        Consumer<HandleMapping> set = next -> n.handle.bind(new Handle.Binding(b.channel(), b.path(), next));
        w.number("Scale", m.scale(), v -> set.accept(new HandleMapping(v, m.offset(), m.invert(), m.minimum(), m.maximum(), m.quantize(), m.round(), m.logarithmic(), m.from(), m.to(), m.expression())));
        Ui.tooltip("Parameter units per block, or per degree.");
        check("Inverted", m.invert(), null, () -> set.accept(new HandleMapping(m.scale(), m.offset(), !m.invert(), m.minimum(), m.maximum(), m.quantize(), m.round(), m.logarithmic(), m.from(), m.to(), m.expression())));
        check("Whole numbers", m.round(), null, () -> set.accept(new HandleMapping(m.scale(), m.offset(), m.invert(), m.minimum(), m.maximum(), m.quantize(), !m.round(), m.logarithmic(), m.from(), m.to(), m.expression())));
        w.number("Multiples of", m.quantize(), v -> set.accept(new HandleMapping(m.scale(), m.offset(), m.invert(), m.minimum(), m.maximum(), Math.max(0, v), m.round(), m.logarithmic(), m.from(), m.to(), m.expression())));
        check("Logarithmic", m.logarithmic(), "Every 8 blocks of drag double the value.", () -> set.accept(new HandleMapping(m.scale(), m.offset(), m.invert(), m.minimum(), m.maximum(), m.quantize(), m.round(), !m.logarithmic(), m.from(), m.to(), m.expression())));
        limit("Lowest", m.minimum(), v -> set.accept(new HandleMapping(m.scale(), m.offset(), m.invert(), v, m.maximum(), m.quantize(), m.round(), m.logarithmic(), m.from(), m.to(), m.expression())));
        limit("Highest", m.maximum(), v -> set.accept(new HandleMapping(m.scale(), m.offset(), m.invert(), m.minimum(), v, m.quantize(), m.round(), m.logarithmic(), m.from(), m.to(), m.expression())));
        List<Double> from = m.from() == null ? List.of(0d, 1d) : m.from(), to = m.to() == null ? List.of(0d, 1d) : m.to();
        check("Remap", m.from() != null, null, () -> set.accept(new HandleMapping(m.scale(), m.offset(), m.invert(), m.minimum(), m.maximum(), m.quantize(), m.round(), m.logarithmic(), m.from() == null ? from : null, m.from() == null ? to : null, m.expression())));
        if (m.from() != null) for (int i = 0; i < 4; i++) {
            int k = i;
            w.number(List.of("Handle from", "Handle to", "Value from", "Value to").get(i), (i < 2 ? from : to).get(i % 2), v -> {
                List<Double> f = new ArrayList<>(from), t = new ArrayList<>(to);
                (k < 2 ? f : t).set(k % 2, v);
                if (!f.get(0).equals(f.get(1))) set.accept(new HandleMapping(m.scale(), m.offset(), m.invert(), m.minimum(), m.maximum(), m.quantize(), m.round(), m.logarithmic(), f, t, m.expression()));
            });
        }
        w.string("Expression", m.expression() == null ? "" : m.expression(), v -> set.accept(new HandleMapping(m.scale(), m.offset(), m.invert(), m.minimum(), m.maximum(), m.quantize(), m.round(), m.logarithmic(), m.from(), m.to(), v)));
        Ui.tooltip("Reads ch(\"value\"), ch(\"start\") and ch(\"delta\"), such as ch(\"start\") + ch(\"delta\") * 2");
        if (m.expression() != null) {
            try { Expression.parse(m.expression()); w.number("Offset", m.offset(), v -> set.accept(new HandleMapping(m.scale(), v, m.invert(), m.minimum(), m.maximum(), m.quantize(), m.round(), m.logarithmic(), m.from(), m.to(), m.expression()))); }
            catch (IllegalArgumentException e) { ImGui.textWrapped(e.getMessage()); }
        }
    }
    private void limit(String label, Double now, Consumer<Double> set) {
        check(label, now != null, null, () -> set.accept(now == null ? 0d : null));
        if (now != null) w.number(label + " value", now, set::accept);
    }

    // ------------------------------------------------------------------ binding by picking

    void startPick(Node handle, String channel) { pick = new Pick(new Origin(w.scopePath(), handle.id), channel); }
    void reset() { pick = null; }
    private Node picking() {
        Node h = pick == null ? null : pick.handle().find(w.root());
        if (h == null || h.op != Op.HANDLE) { pick = null; return null; }
        return h;
    }
    /** While a handle waits for its parameter, every node offers its own at the top of the inspector. */
    void offerParameters(Node n) {
        Node h = picking();
        if (h == null || h == n) return;
        ImGui.separatorText("Bind " + h.name + " to");
        var offered = ParamBinding.bindable(n);
        for (var e : offered.entrySet()) if (ImGui.button(e.getValue() + "##bind-" + e.getKey())) { bind(n, e.getKey()); return; }
        if (offered.isEmpty()) ImGui.textDisabled("This node has nothing a handle can edit");
        if (ImGui.smallButton("Cancel binding")) pick = null;
        ImGui.separator();
    }
    /** The same choice from a parameter's own menu. */
    void menu(Node n, String key) {
        Node h = picking();
        if (h != null && h != n && ParamBinding.bindable(n).containsKey(key) && ImGui.menuItem("Bind " + h.name + " to this")) bind(n, key);
    }
    private void bind(Node n, String key) {
        Pick p = pick;
        pick = null;
        String path = ParamBinding.path(p.handle(), w.scopePath(), n.id, key);
        w.edit("Bind handle", () -> {
            Handle.Spec s = p.handle().find(w.root()).handle;
            Handle.Binding old = s.bind(p.channel());
            s.bind(new Handle.Binding(p.channel(), path, old == null ? HandleMapping.DIRECT : old.mapping()));
        });
        ParamBinding to = ParamBinding.of(w.root(), p.handle(), path);
        w.message(to.editable() ? "The handle now edits " + to.label() : to.problem);
        w.reveal(p.handle());
    }

    // ------------------------------------------------------------------ validation nodes

    private void check(Node n) {
        CheckSpec s = n.check;
        combo("Check", s.kind, CheckSpec.Kind.values(), k -> k.label, k -> s.kind = k);
        if (!s.kind.report()) combo("Severity", s.severity, Diagnostic.Severity.values(), AnnotationInspector::pretty, v -> s.severity = v);
        if (s.kind == CheckSpec.Kind.SEGMENT_LENGTH || s.kind == CheckSpec.Kind.CLEARANCE)
            if (WorkbenchWindow.free(n, "minimum")) w.number(s.kind == CheckSpec.Kind.CLEARANCE ? "Clearance" : "Minimum length", n.value, v -> n.value = Math.max(0, v));
        if (s.kind == CheckSpec.Kind.HEADROOM || s.kind == CheckSpec.Kind.BOT_SAFETY)
            if (WorkbenchWindow.free(n, "minimum")) w.integer("Minimum headroom", (int) Math.round(n.value), v -> n.value = Math.clamp(v, 1, 16));
        if (s.kind == CheckSpec.Kind.BOUNDS) {
            if (WorkbenchWindow.free(n, "position")) w.vector3d("From", n.vector, v -> n.vector = v);
            if (WorkbenchWindow.free(n, "end")) w.vector3d("To", n.otherVector, v -> n.otherVector = v);
        }
        if (s.kind == CheckSpec.Kind.CONNECTION) strings("Needs", s.role, List.of("input", "output"), v -> s.role = v);
        if (s.kind.report()) {
            if (WorkbenchWindow.free(n, "condition")) check("Report now", n.mathC != 0, "Wire a number into Condition: anything but 0 reports.", () -> n.mathC = n.mathC == 0 ? 1 : 0);
            w.string("Title", s.title, v -> s.title = v);
            w.string("Explanation", s.message, v -> s.message = v);
            w.string("Suggestion", s.suggestion, v -> s.suggestion = v);
            if (WorkbenchWindow.free(n, "position")) w.vector3d("At", n.vector, v -> n.vector = v);
        }
        if (s.kind.curve() && !n.inputs.containsKey("curve")) ImGui.textDisabled("Wire the curve to check into the curve input.");
    }

    // ------------------------------------------------------------------ the list of findings

    private static String count(long n, String what) { return n + " " + what + (n == 1 ? "" : "s"); }
    private long count(Diagnostic.Severity s) { return w.geometry().notes.diagnostics.stream().filter(d -> d.severity() == s && !overlay.provisional(d)).count(); }
    /** For the viewport toolbar. */
    String summary() {
        long e = count(Diagnostic.Severity.ERROR) + (w.failure() == null ? 0 : 1), warn = count(Diagnostic.Severity.WARNING);
        return e + warn == 0 ? "No problems" : (e == 0 ? "" : count(e, "error")) + (e > 0 && warn > 0 ? ", " : "") + (warn == 0 ? "" : count(warn, "warning"));
    }
    boolean open() { return panel && (w.failure() != null || w.geometry().notes.diagnostics.stream().anyMatch(d -> !overlay.provisional(d))); }

    void panel() {
        ImGui.alignTextToFramePadding();
        ImGui.textUnformatted("Validation");
        ImGui.sameLine();
        if (ImGui.checkbox(count(count(Diagnostic.Severity.ERROR), "error"), errors)) errors = !errors;
        ImGui.sameLine();
        if (ImGui.checkbox(count(count(Diagnostic.Severity.WARNING), "warning"), warnings)) warnings = !warnings;
        ImGui.sameLine();
        if (ImGui.checkbox(count(Diagnostic.Severity.INFO) + " info", infos)) infos = !infos;
        ImGui.sameLine();
        if (ImGui.checkbox("Selected node only", onlySelected)) onlySelected = !onlySelected;
        ImGui.sameLine();
        if (ImGui.smallButton("Close")) panel = false;
        ImGui.beginChild("##findings", 0, 0, false);
        boolean preview = false;
        if (w.failure() != null) {
            ImGui.pushStyleColor(imgui.flag.ImGuiCol.Text, Ui.c(ViewportOverlay.color(Diagnostic.Severity.ERROR)));
            ImGui.textWrapped("[!] The graph could not be evaluated: " + w.failure());
            ImGui.popStyleColor();
            if (w.failureTrace() != null && ImGui.treeNode("Developer details")) { ImGui.textUnformatted(w.failureTrace()); ImGui.treePop(); }
        }
        int row = 0;
        for (Diagnostic d : List.copyOf(w.geometry().notes.diagnostics)) {
            if (overlay.provisional(d) || onlySelected && !under(d)) continue;
            if (!(switch (d.severity()) { case ERROR -> errors; case WARNING -> warnings; case INFO -> infos; })) continue;
            ImGui.pushID(row++);
            ImGui.pushStyleColor(imgui.flag.ImGuiCol.Text, Ui.c(ViewportOverlay.color(d.severity())));
            ImGui.textUnformatted(ViewportOverlay.mark(d.severity()));
            ImGui.popStyleColor();
            ImGui.sameLine();
            if (ImGui.smallButton("Focus")) overlay.reveal(d, true);
            ImGui.sameLine();
            if (ImGui.smallButton("Select")) overlay.reveal(d, false);
            ImGui.sameLine();
            if (!d.fixes().isEmpty()) {
                if (ImGui.smallButton("Suggest fix")) ImGui.openPopup("##fix");
                if (ImGui.beginPopup("##fix")) { overlay.fixes(d); preview = true; ImGui.endPopup(); }
                ImGui.sameLine();
            }
            Node n = d.source() == null ? null : d.source().find(w.root());
            ImGui.textWrapped(d.title() + (n == null ? "" : "   (" + n.name + ")"));
            if (!d.message().isBlank() || !d.suggestion().isBlank()) {
                ImGui.indent();
                ImGui.pushStyleColor(imgui.flag.ImGuiCol.Text, ImGui.getColorU32(imgui.flag.ImGuiCol.TextDisabled));
                ImGui.textWrapped((d.message() + " " + d.suggestion()).strip());
                ImGui.popStyleColor();
                ImGui.unindent();
            }
            ImGui.popID();
        }
        if (!preview) overlay.clearPreview();
        ImGui.endChild();
    }
    private boolean under(Diagnostic d) {
        Node n = w.active();
        if (n == null) return true;
        for (Origin o : Arrays.asList(d.source(), d.curve())) if (o != null && (o.node().equals(n.id) || o.path().contains(n.id))) return true;
        return false;
    }
}
