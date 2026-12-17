package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.view.Ui;
import dev.vitruvius.editor.workbench.AssemblyGraph.*;
import dev.vitruvius.editor.workbench.AssemblyGraph.ParmUi.MenuItem;
import dev.vitruvius.editor.workbench.AssemblyGraph.ParmUi.Widget;
import imgui.ImGui;
import imgui.flag.*;
import imgui.type.ImBoolean;
import java.util.*;

/**
 * The parameter interface of an assembly (a Vitruvius digital asset) in the workbench: how its inputs show in the
 * parameter panel (tabs, sections, toggles, menus, sliders, help, hide and disable conditions), and the editor that
 * sets that up, after Houdini's Type Properties > Parameters.
 */
final class InterfacePanel {
    private final WorkbenchWindow w;
    /** Node IDs from the root to the assembly whose interface the editor shows; null when the editor is closed. */
    private List<String> editing;
    private String selectedPort;
    private final ImBoolean editorOpen = new ImBoolean(true);

    InterfacePanel(WorkbenchWindow w) { this.w = w; }

    void open(List<String> path) {
        editing = path;
        selectedPort = null;
        editorOpen.set(true);
    }

    // ------------------------------------------------------------------ parameter panel

    /** The assembly's valued inputs as its interface lays them out: loose ones first, then tabs with their sections. */
    void draw(Node owner) {
        AssemblyInterface.Folder layout = AssemblyInterface.layout(owner);
        if (layout.ports().isEmpty() && layout.children().isEmpty()) return;
        ImGui.separatorText("Parameters");
        drawFolderBody(owner, layout, true);
    }

    private void drawFolderBody(Node owner, AssemblyInterface.Folder folder, boolean live) {
        for (Node port : folder.ports()) drawParm(owner, port, live);
        if (folder.children().isEmpty()) return;
        if (folder.path().isEmpty()) {
            List<AssemblyInterface.Folder> tabs = folder.children().stream().filter(f -> anyVisible(owner, f)).toList();
            if (tabs.isEmpty()) return;
            if (ImGui.beginTabBar("##interface-tabs")) {
                for (AssemblyInterface.Folder tab : tabs) {
                    if (ImGui.beginTabItem(tab.name() + "##tab-" + tab.path())) {
                        drawFolderBody(owner, tab, live);
                        ImGui.endTabItem();
                    }
                }
                ImGui.endTabBar();
            }
            return;
        }
        for (AssemblyInterface.Folder section : folder.children()) {
            if (!anyVisible(owner, section)) continue;
            if (ImGui.collapsingHeader(section.name() + "##section-" + section.path(), ImGuiTreeNodeFlags.DefaultOpen)) {
                ImGui.indent();
                drawFolderBody(owner, section, live);
                ImGui.unindent();
            }
        }
    }

    /** Houdini hides a folder whose parameters are all hidden. */
    private static boolean anyVisible(Node owner, AssemblyInterface.Folder f) {
        for (Node p : f.ports()) if (!AssemblyInterface.hidden(owner, p)) return true;
        for (AssemblyInterface.Folder c : f.children()) if (anyVisible(owner, c)) return true;
        return false;
    }

    /** One input: its widget for the value it passes when unwired, or what drives it. {@code live}: the panel, with wires and references. */
    private void drawParm(Node owner, Node port, boolean live) {
        if (live && AssemblyInterface.hidden(owner, port)) return;
        ParmUi ui = AssemblyInterface.ui(port);
        ImGui.pushID(port.id);
        if (ui.separator) ImGui.separator();
        boolean off = live && AssemblyInterface.disabled(owner, port);
        if (off) ImGui.beginDisabled();
        String wire = live ? owner.inputs.get(port.id) : null;
        String ref = live ? owner.refs.get(port.id) : null;
        if (wire != null) {
            WorkbenchWindow.parameterField(port.name, 0);
            Node from = w.graph().nodes.stream().filter(x -> x.id.equals(AssemblyGraph.sourceId(wire))).findFirst().orElse(null);
            ImGui.textDisabled("Wired from " + (from == null ? "?" : AssemblyGraph.outputLabel(from, wire)));
            help(ui, port);
        } else if (ref != null) {
            WorkbenchWindow.parameterField(port.name, 0);
            ImGui.textDisabled("Reference");
            help(ui, port);
            w.refMenu(owner, port.id);
        } else {
            drawValue(port);
            help(ui, port);
            if (live) w.refMenu(owner, port.id);
        }
        if (off) ImGui.endDisabled();
        ImGui.popID();
    }

    private static void help(ParmUi ui, Node port) {
        if (!ui.help.isBlank()) Ui.tooltip(ui.help);
    }

    /** The widget for an input's own value (its default on the assembly). */
    private void drawValue(Node port) {
        ParmUi ui = AssemblyInterface.ui(port);
        String label = port.name + "##value";
        switch (port.type()) {
            case NUMBER -> {
                switch (ui.widget) {
                    case TOGGLE -> {
                        if (ImGui.checkbox(label, port.value != 0)) w.edit(port.name, () -> port.value = port.value != 0 ? 0 : 1);
                    }
                    case MENU -> menu(port, label);
                    case SLIDER -> {
                        double lo = ui.min != null ? ui.min : 0, hi = ui.max != null ? ui.max : lo + 10;
                        int flags = ui.strict ? ImGuiSliderFlags.AlwaysClamp : ImGuiSliderFlags.None;
                        String field = WorkbenchWindow.parameterField(label, 0);
                        if (port.integer) {
                            int[] v = {(int) Math.round(port.value)};
                            boolean edited = ImGui.sliderInt(field, v, (int) Math.ceil(lo), (int) Math.floor(hi), "%d", flags);
                            w.numericItem(edited, () -> port.value = AssemblyInterface.limit(port, v[0]));
                        } else {
                            float[] v = {(float) port.value};
                            boolean edited = ImGui.sliderFloat(field, v, (float) lo, (float) hi, "%.4g", flags);
                            w.numericItem(edited && Float.isFinite(v[0]), () -> port.value = AssemblyInterface.limit(port, v[0]));
                        }
                    }
                    case AUTO -> number(label, port, port.value, v -> port.value = v);
                }
            }
            case VECTOR -> {
                ImGui.text(port.name);
                for (int axis = 0; axis < 3; axis++) {
                    int component = axis;
                    number(String.valueOf("XYZ".charAt(axis)) + "##axis" + axis, port, port.vector.get(axis),
                            v -> port.vector = port.vector.with(component, v));
                }
            }
            case BLOCK_STATE -> {
                if (ui.widget == Widget.MENU) menu(port, label);
                else w.blockState(label, port);
            }
            default -> {}
        }
    }

    /** A drag field that keeps a strict range. */
    private void number(String label, Node port, double value, java.util.function.DoubleConsumer setter) {
        ParmUi ui = AssemblyInterface.ui(port);
        String field = WorkbenchWindow.parameterField(label, 0);
        boolean strict = ui.strict;
        if (port.integer) {
            int[] v = {(int) Math.round(value)};
            int lo = strict && ui.min != null ? (int) Math.ceil(ui.min) : Integer.MIN_VALUE;
            int hi = strict && ui.max != null ? (int) Math.floor(ui.max) : Integer.MAX_VALUE;
            boolean edited = ImGui.dragInt(field, v, 0.2f, lo, hi, "%d", strict ? ImGuiSliderFlags.AlwaysClamp : ImGuiSliderFlags.None);
            w.numericItem(edited, () -> setter.accept(AssemblyInterface.limit(port, v[0])));
        } else {
            float[] v = {(float) value};
            float lo = strict && ui.min != null ? ui.min.floatValue() : -Float.MAX_VALUE;
            float hi = strict && ui.max != null ? ui.max.floatValue() : Float.MAX_VALUE;
            boolean edited = ImGui.dragFloat(field, v, 0.05f, lo, hi, "%.4g", strict ? ImGuiSliderFlags.AlwaysClamp : ImGuiSliderFlags.None);
            w.numericItem(edited && Float.isFinite(v[0]), () -> setter.accept(AssemblyInterface.limit(port, v[0])));
        }
    }

    private void menu(Node port, String label) {
        List<MenuItem> items = AssemblyInterface.ui(port).menu;
        int at = AssemblyInterface.menuIndex(port);
        String current = at >= 0 ? items.get(at).label()
                : port.type() == Type.BLOCK_STATE ? port.block : AssemblyInterface.integral(port) ? String.valueOf(Math.round(port.value)) : String.valueOf(port.value);
        if (WorkbenchWindow.parameterCombo(label, current)) {
            for (int i = 0; i < items.size(); i++) {
                MenuItem item = items.get(i);
                if (ImGui.selectable(item.label() + "##item" + i, i == at) && i != at)
                    w.edit(port.name, () -> AssemblyInterface.choose(port, item));
            }
            if (items.isEmpty()) ImGui.textDisabled("No entries: add them in the interface editor");
            ImGui.endCombo();
        }
    }

    // ------------------------------------------------------------------ interface editor (Type Properties)

    /** The floating editor; drawn after the workbench window so that it stays on top. */
    void drawEditor() {
        if (editing == null) return;
        Node owner = w.resolve(editing);
        if (owner == null || owner.assembly == null) { editing = null; return; }
        float s = Ui.s();
        ImGui.setNextWindowSize(820 * s, 560 * s, ImGuiCond.FirstUseEver);
        ImGui.setNextWindowPos(ImGui.getMainViewport().getCenterX(), ImGui.getMainViewport().getCenterY(), ImGuiCond.FirstUseEver, .5f, .5f);
        editorOpen.set(true);
        if (ImGui.begin("Parameter interface: " + owner.name + "###assembly-interface", editorOpen, ImGuiWindowFlags.NoCollapse)) {
            List<Node> ports = AssemblyInterface.ports(owner);
            Node selected = ports.stream().filter(p -> p.id.equals(selectedPort)).findFirst().orElse(ports.isEmpty() ? null : ports.getFirst());
            selectedPort = selected == null ? null : selected.id;
            float listWidth = Math.min(280 * s, ImGui.getContentRegionAvailX() * .38f);
            ImGui.beginChild("##interface-list", listWidth, 0, true);
            drawList(owner, ports, selected);
            ImGui.endChild();
            ImGui.sameLine();
            ImGui.beginChild("##interface-settings", 0, 0, true);
            if (selected == null) ImGui.textDisabled("No inputs yet. Add one on the left, or Expose a socket from inside the assembly.");
            else drawSettings(owner, selected);
            ImGui.endChild();
        }
        ImGui.end();
        if (!editorOpen.get()) editing = null;
    }

    private void drawList(Node owner, List<Node> ports, Node selected) {
        if (WorkbenchWindow.parameterCombo("Add##add-parm", "New parameter...")) {
            for (AssemblyInterface.Kind kind : AssemblyInterface.Kind.values()) if (ImGui.selectable(kind.label)) {
                Node[] made = new Node[1];
                w.edit("Add parameter", () -> made[0] = AssemblyInterface.add(owner, kind));
                if (made[0] != null) selectedPort = made[0].id;
            }
            ImGui.endCombo();
        }
        Ui.tooltip("Adds an input to the assembly. Inside, reference it (right-click a parameter: Paste relative reference)\nor wire its port, like a spare parameter on a Houdini asset.");
        boolean has = selected != null;
        int at = has ? ports.indexOf(selected) : -1;
        if (!has || at <= 0) ImGui.beginDisabled();
        if (ImGui.smallButton("Up")) w.edit("Move parameter", () -> AssemblyInterface.move(owner, selected, -1));
        if (!has || at <= 0) ImGui.endDisabled();
        ImGui.sameLine();
        if (!has || at >= ports.size() - 1) ImGui.beginDisabled();
        if (ImGui.smallButton("Down")) w.edit("Move parameter", () -> AssemblyInterface.move(owner, selected, 1));
        if (!has || at >= ports.size() - 1) ImGui.endDisabled();
        ImGui.sameLine();
        if (!has) ImGui.beginDisabled();
        if (ImGui.smallButton("Delete")) {
            w.edit("Delete parameter", () -> AssemblyInterface.remove(owner, selected));
            selectedPort = null;
        }
        if (!has) ImGui.endDisabled();
        Ui.tooltip("Deletes the input port inside the assembly, and the wires from it.");
        ImGui.separator();
        String folder = null;
        for (Node port : ports) {
            String f = AssemblyInterface.cleanFolder(AssemblyInterface.ui(port).folder);
            if (!f.equals(folder)) {
                folder = f;
                ImGui.textDisabled(f.isEmpty() ? "(top)" : f.replace("/", " / "));
            }
            String kind = kindLabel(port);
            if (ImGui.selectable("   " + port.name + "   " + kind + "##port" + port.id, port == selected)) selectedPort = port.id;
        }
    }

    private static String kindLabel(Node port) {
        ParmUi ui = AssemblyInterface.ui(port);
        String hidden = ui.hidden ? ", invisible" : "";
        return "(" + switch (port.type()) {
            case NUMBER -> ui.widget == Widget.TOGGLE ? "toggle" : ui.widget == Widget.MENU ? "menu"
                    : (port.integer ? "integer" : "float") + (ui.widget == Widget.SLIDER ? " slider" : "");
            case VECTOR -> "vector";
            case BLOCK_STATE -> ui.widget == Widget.MENU ? "block menu" : "block";
            default -> port.type().name().toLowerCase(Locale.ROOT).replace('_', ' ') + " input";
        } + hidden + ")";
    }

    private void drawSettings(Node owner, Node port) {
        ImGui.pushID(port.id);
        WorkbenchWindow panel = w;
        panel.string("Label", port.name, v -> port.name = v);
        Ui.tooltip("The name on the node's socket and in the parameter panel.");
        if (!AssemblyInterface.valued(port)) {
            ImGui.textDisabled("A " + port.type().name().toLowerCase(Locale.ROOT).replace('_', ' ')
                    + " input is a socket only: wire it on the node. Up and Down set its place among the sockets.");
            ImGui.popID();
            return;
        }
        ParmUi ui = AssemblyInterface.ui(port);
        // widget
        List<Widget> widgets = switch (port.type()) {
            case NUMBER -> List.of(Widget.AUTO, Widget.SLIDER, Widget.TOGGLE, Widget.MENU);
            case BLOCK_STATE -> List.of(Widget.AUTO, Widget.MENU);
            default -> List.of(Widget.AUTO);
        };
        if (widgets.size() > 1 && WorkbenchWindow.parameterCombo("Widget", ui.widget.label)) {
            for (Widget option : widgets) if (ImGui.selectable(option.label, option == ui.widget) && option != ui.widget)
                panel.edit("Parameter widget", () -> {
                    ParmUi u = AssemblyInterface.edit(port);
                    u.widget = option;
                    if (option == Widget.TOGGLE) { port.integer = true; port.value = port.value != 0 ? 1 : 0; }
                    if (option == Widget.MENU && port.type() == Type.NUMBER) {
                        port.integer = true;
                        if (u.menu.isEmpty()) u.menu = new ArrayList<>(List.of(new MenuItem("First", "0"), new MenuItem("Second", "1")));
                    }
                    if (option == Widget.MENU && port.type() == Type.BLOCK_STATE && u.menu.isEmpty())
                        u.menu = new ArrayList<>(List.of(new MenuItem(port.block.replace("minecraft:", ""), port.block)));
                });
            ImGui.endCombo();
        }
        if (port.type() == Type.NUMBER && ui.widget != Widget.TOGGLE && ui.widget != Widget.MENU
                && WorkbenchWindow.parameterCombo("Type", port.integer ? "Integer" : "Float")) {
            if (ImGui.selectable("Float", !port.integer) && port.integer) panel.edit("Float parameter", () -> port.integer = false);
            if (ImGui.selectable("Integer", port.integer) && !port.integer)
                panel.edit("Integer parameter", () -> { port.integer = true; port.value = Math.rint(port.value); });
            ImGui.endCombo();
        }
        // folder
        panel.string("Folder", ui.folder, v -> AssemblyInterface.edit(port).folder = v);   // cleaned where it is read
        Ui.tooltip("Tab the parameter sits in, and an optional section in that tab: Shape, or Shape/Roof. Blank: above the tabs.");
        List<String> folders = AssemblyInterface.folders(owner);
        if (!folders.isEmpty() && WorkbenchWindow.parameterCombo("Pick folder", ui.folder.isBlank() ? "(top)" : AssemblyInterface.cleanFolder(ui.folder))) {
            if (ImGui.selectable("(top)", ui.folder.isBlank())) panel.edit("Parameter folder", () -> AssemblyInterface.edit(port).folder = "");
            for (String f : folders) if (ImGui.selectable(f, f.equals(AssemblyInterface.cleanFolder(ui.folder))))
                panel.edit("Parameter folder", () -> AssemblyInterface.edit(port).folder = f);
            ImGui.endCombo();
        }
        // default
        ImGui.separatorText("Default");
        drawValue(port);
        // range
        boolean ranged = port.type() == Type.VECTOR || port.type() == Type.NUMBER && (ui.widget == Widget.AUTO || ui.widget == Widget.SLIDER);
        if (ranged) {
            ImGui.separatorText("Range");
            bound("Min", ui.min, v -> AssemblyInterface.edit(port).min = v);
            bound("Max", ui.max, v -> AssemblyInterface.edit(port).max = v);
            if (ImGui.checkbox("Strict (lock to the range)", ui.strict)) panel.edit("Strict range", () -> {
                ParmUi u = AssemblyInterface.edit(port);
                u.strict = !u.strict;
                if (u.strict && port.type() == Type.NUMBER) port.value = AssemblyInterface.limit(port, port.value);
            });
            Ui.tooltip("Keep values inside Min..Max: typed, dragged, wired or referenced. Off: the range only sets the slider's ends.");
        }
        if (ui.widget == Widget.MENU) drawMenuItems(port, ui);
        // help and conditions
        ImGui.separatorText("Behaviour");
        panel.string("Help", ui.help, v -> AssemblyInterface.edit(port).help = v);
        Ui.tooltip("Shown when the pointer rests on the parameter.");
        condition(owner, port, "Hide when", ui.hideWhen, v -> AssemblyInterface.edit(port).hideWhen = v);
        condition(owner, port, "Disable when", ui.disableWhen, v -> AssemblyInterface.edit(port).disableWhen = v);
        ImGui.textDisabled("Conditions read other inputs by name: ch(\"Roof\") == 0, ch(\"Mode\") != 2, ch(\"Size.y\") < 4");
        if (ImGui.checkbox("Invisible", ui.hidden)) panel.edit("Invisible parameter", () -> AssemblyInterface.edit(port).hidden = !ui.hidden);
        Ui.tooltip("Keep the input working but never show it in the parameter panel.");
        ImGui.sameLine();
        if (ImGui.checkbox("Separator above", ui.separator)) panel.edit("Parameter separator", () -> AssemblyInterface.edit(port).separator = !ui.separator);
        ImGui.popID();
    }

    private void bound(String label, Double value, java.util.function.Consumer<Double> setter) {
        boolean on = value != null;
        if (ImGui.checkbox("##has" + label, on)) w.edit(label + " of range", () -> setter.accept(on ? null : 0d));
        Ui.tooltip(on ? "Remove this end of the range." : "Give the range this end.");
        ImGui.sameLine();
        if (!on) { ImGui.textDisabled(label + ": none"); return; }
        float[] v = {value.floatValue()};
        boolean edited = ImGui.dragFloat(WorkbenchWindow.parameterField(label, 0), v, 0.05f, -Float.MAX_VALUE, Float.MAX_VALUE, "%.4g");
        w.numericItem(edited && Float.isFinite(v[0]), () -> setter.accept((double) v[0]));
    }

    private void drawMenuItems(Node port, ParmUi ui) {
        ImGui.separatorText("Menu");
        boolean blocks = port.type() == Type.BLOCK_STATE;
        ImGui.textDisabled(blocks ? "Each entry: the label shown, and the block state it sets." : "Each entry: the label shown, and the number it sets.");
        for (int i = 0; i < ui.menu.size(); i++) {
            int index = i;
            MenuItem item = ui.menu.get(i);
            ImGui.pushID("item" + i);
            float half = Math.max(60 * Ui.s(), (ImGui.getContentRegionAvailX() - 90 * Ui.s()) / 2);
            imgui.type.ImString label = new imgui.type.ImString(item.label(), 128);
            ImGui.setNextItemWidth(half);
            if (ImGui.inputText("##label", label))
                w.edit("Menu entry", () -> AssemblyInterface.edit(port).menu.set(index, new MenuItem(label.get(), item.value())));
            ImGui.sameLine();
            imgui.type.ImString value = new imgui.type.ImString(item.value(), 256);
            ImGui.setNextItemWidth(half);
            if (ImGui.inputText("##value", value))
                w.edit("Menu entry", () -> AssemblyInterface.edit(port).menu.set(index, new MenuItem(item.label(), value.get().strip())));
            if (!blocks && AssemblyInterface.number(item.value()) == null) {
                ImGui.sameLine();
                ImGui.textColored(1f, .45f, .4f, 1f, "!");
                Ui.tooltip("Not a number");
            }
            ImGui.sameLine();
            if (ImGui.smallButton("x")) w.edit("Delete menu entry", () -> AssemblyInterface.edit(port).menu.remove(index));
            ImGui.popID();
        }
        if (ImGui.smallButton("Add entry")) w.edit("Add menu entry", () -> {
            List<MenuItem> menu = AssemblyInterface.edit(port).menu;
            String next = blocks ? "minecraft:stone" : String.valueOf(menu.stream().map(m -> AssemblyInterface.number(m.value()))
                    .filter(Objects::nonNull).mapToLong(Math::round).max().orElse(-1) + 1);
            menu.add(new MenuItem(blocks ? "Stone" : "Entry " + next, next));
        });
        if (!blocks) Ui.tooltip("Wire the input into a Switch's Select input, or reference it, to pick a variant per entry.");
    }

    private void condition(Node owner, Node port, String label, String text, java.util.function.Consumer<String> setter) {
        w.string(label, text, v -> setter.accept(v));
        String error = AssemblyInterface.conditionError(owner, text);
        if (error != null) ImGui.textColored(1f, .45f, .4f, 1f, "   " + error);
        else if (!text.isBlank())
            ImGui.textDisabled("   now " + (AssemblyInterface.condition(owner, text) ? "true: " + (label.startsWith("Hide") ? "hidden" : "greyed out") : "false"));
    }
}
