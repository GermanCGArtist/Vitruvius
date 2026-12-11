package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.workbench.AssemblyGraph.*;
import java.util.*;

/**
 * The parameter interface of an assembly (Houdini's Type Properties for a digital asset): which body inputs it shows,
 * in what order, in which tabs and sections, and with which widget, range, menu and conditions. The settings live on
 * each input port ({@link Node#ui}); this class holds the logic shared by the editor, the parameter panel and tests.
 */
public final class AssemblyInterface {
    private AssemblyInterface() {}

    /** Kinds of parameter the interface editor can add from scratch. */
    public enum Kind {
        FLOAT("Float"), INTEGER("Integer"), TOGGLE("Toggle"), MENU("Menu"), VECTOR("Vector"),
        BLOCK("Block state"), BLOCK_MENU("Block menu");
        public final String label;
        Kind(String label) { this.label = label; }
    }

    /** One level of the folder tree: its own parameters, then its sub-folders (tabs at the top level, sections below). */
    public record Folder(String name, String path, List<Node> ports, List<Folder> children) {
        Folder child(String name) {
            for (Folder f : children) if (f.name.equals(name)) return f;
            Folder f = new Folder(name, path.isEmpty() ? name : path + "/" + name, new ArrayList<>(), new ArrayList<>());
            children.add(f);
            return f;
        }
    }

    private static final ParmUi PLAIN = new ParmUi();

    /** The port's settings, or the plain defaults (read only) when it has none. */
    public static ParmUi ui(Node port) { return port.ui != null ? port.ui : PLAIN; }

    /** The port's settings, created on first edit. */
    public static ParmUi edit(Node port) {
        if (port.ui == null) port.ui = new ParmUi();
        return port.ui;
    }

    /** "  Shape / / Roof " becomes "Shape/Roof". */
    public static String cleanFolder(String folder) {
        if (folder == null) return "";
        List<String> parts = new ArrayList<>();
        for (String part : folder.split("/")) if (!part.isBlank()) parts.add(part.strip());
        return String.join("/", parts);
    }

    /** The inputs on the interface, in order: every input port of the body but a Repeat's index. */
    public static List<Node> ports(Node owner) {
        if (owner.assembly == null) return List.of();
        List<Node> out = new ArrayList<>();
        for (Node n : owner.assembly.nodes) if (n.parameter() && !n.id.equals(owner.loopIndex)) out.add(n);
        return out;
    }

    /** Inputs that hold a value the panel can edit (numbers, vectors, block states), as opposed to geometry and the like. */
    public static boolean valued(Node port) { return NodeRefs.referenceable(port.type()); }

    /** The folder tree of the valued inputs, in port order; folders appear in the order their first input does. */
    public static Folder layout(Node owner) {
        Folder root = new Folder("", "", new ArrayList<>(), new ArrayList<>());
        for (Node port : ports(owner)) {
            if (!valued(port)) continue;
            Folder f = root;
            String folder = ui(port).folder;
            if (folder != null && !folder.isBlank()) for (String part : cleanFolder(folder).split("/")) f = f.child(part);
            f.ports.add(port);
        }
        return root;
    }

    /** Every folder path in use, parents included, in order. */
    public static List<String> folders(Node owner) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (Node port : ports(owner)) {
            String folder = cleanFolder(ui(port).folder);
            if (folder.isEmpty()) continue;
            String[] parts = folder.split("/");
            for (int i = 1; i <= parts.length; i++) out.add(String.join("/", Arrays.copyOf(parts, i)));
        }
        return List.copyOf(out);
    }

    // ------------------------------------------------------------------ conditions

    /**
     * Evaluates a Hide When / Disable When expression: {@code ch("Name")} reads a sibling input by name (or ID),
     * {@code ch("Offset.y")} one vector component. It reads the inputs' own values on this node.
     * Blank is false. Throws IllegalArgumentException with a readable message on an error.
     */
    public static boolean condition(Node owner, String text) {
        if (text == null || text.isBlank()) return false;
        Expression e = Expression.parse(text.strip());
        return e.evaluate(path -> value(owner, path)) != 0;
    }

    /** Why a condition fails to evaluate, or null when it works (or is blank). */
    public static String conditionError(Node owner, String text) {
        try { condition(owner, text); return null; }
        catch (IllegalArgumentException e) { return Objects.toString(e.getMessage(), "Invalid condition"); }
    }

    private static boolean safely(Node owner, String text) {
        try { return condition(owner, text); }
        catch (IllegalArgumentException e) { return false; }
    }

    /** Whether the panel leaves this input out: Invisible, or its Hide When holds. */
    public static boolean hidden(Node owner, Node port) {
        ParmUi ui = ui(port);
        return ui.hidden || safely(owner, ui.hideWhen);
    }

    /** Whether the panel greys this input out: its Disable When holds. */
    public static boolean disabled(Node owner, Node port) { return safely(owner, ui(port).disableWhen); }

    private static double value(Node owner, String path) {
        NodeRefs.Key key = NodeRefs.Key.parse(path.strip());
        Node port = find(owner, key.name());
        if (port == null) throw new IllegalArgumentException("No input named " + key.name());
        return switch (port.type()) {
            case NUMBER -> port.integer || integral(port) ? Math.round(port.value) : port.value;
            case VECTOR -> port.vector.get(key.component() < 0 ? 0 : key.component());
            default -> throw new IllegalArgumentException(port.name + " is not a number");
        };
    }

    static Node find(Node owner, String nameOrId) {
        for (Node p : ports(owner)) if (p.id.equals(nameOrId)) return p;
        for (Node p : ports(owner)) if (p.name.equals(nameOrId)) return p;
        for (Node p : ports(owner)) if (p.name.equalsIgnoreCase(nameOrId)) return p;
        return null;
    }

    // ------------------------------------------------------------------ values

    /** Whole numbers only: an Integer input, a toggle, or a number menu. */
    public static boolean integral(Node port) {
        ParmUi.Widget w = ui(port).widget;
        return port.integer || w == ParmUi.Widget.TOGGLE || w == ParmUi.Widget.MENU && port.type() == Type.NUMBER;
    }

    /** A number kept inside a strict range (unchanged otherwise), whole when the input is integral. */
    public static double limit(Node port, double v) {
        ParmUi ui = ui(port);
        if (ui.widget == ParmUi.Widget.TOGGLE && port.type() == Type.NUMBER) return v != 0 ? 1 : 0;
        if (ui.strict) {
            if (ui.min != null) v = Math.max(v, ui.min);
            if (ui.max != null) v = Math.min(v, ui.max);
        }
        return v;
    }

    /** What an input passes into the body, with its strict range and toggle applied; anything else unchanged. */
    static Object limit(Node port, Object value) {
        if (port.ui == null) return value;
        if (value instanceof Double d) return limit(port, d.doubleValue());
        if (value instanceof Number n && port.type() == Type.NUMBER) return limit(port, n.doubleValue());
        if (value instanceof Vec3d v && ui(port).strict)
            return new Vec3d(limit(port, v.x()), limit(port, v.y()), limit(port, v.z()));
        return value;
    }

    /** The menu entry that matches the input's value, or -1. */
    public static int menuIndex(Node port) {
        List<ParmUi.MenuItem> menu = ui(port).menu;
        for (int i = 0; i < menu.size(); i++) {
            String v = menu.get(i).value();
            if (port.type() == Type.BLOCK_STATE ? v.equals(port.block) : number(v) != null && Math.abs(number(v) - port.value) < 1e-9)
                return i;
        }
        return -1;
    }

    /** Sets the input to a menu entry's value. */
    public static void choose(Node port, ParmUi.MenuItem item) {
        if (port.type() == Type.BLOCK_STATE) port.block = item.value();
        else {
            Double v = number(item.value());
            if (v == null) throw new IllegalArgumentException("Menu value " + item.value() + " is not a number");
            port.value = v;
        }
    }

    static Double number(String text) {
        try { return Double.parseDouble(text.strip()); }
        catch (RuntimeException e) { return null; }
    }

    // ------------------------------------------------------------------ editing

    /** Moves an input one place up (-1) or down (+1) among the interface's inputs; the sockets follow the same order. */
    public static void move(Node owner, Node port, int direction) {
        List<Node> ports = ports(owner);
        int at = ports.indexOf(port), to = at + Integer.signum(direction);
        if (at < 0 || to < 0 || to >= ports.size()) return;
        List<Node> nodes = owner.assembly.nodes;
        Collections.swap(nodes, nodes.indexOf(port), nodes.indexOf(ports.get(to)));
    }

    /** Adds an input of a kind to the body, named uniquely, next to the other inputs. */
    public static Node add(Node owner, Kind kind) {
        AssemblyGraph body = owner.assembly;
        Op op = switch (kind) {
            case FLOAT, INTEGER, TOGGLE, MENU -> Op.NUMBER_INPUT;
            case VECTOR -> Op.VECTOR_INPUT;
            case BLOCK, BLOCK_MENU -> Op.BLOCK_STATE_INPUT;
        };
        String base = switch (kind) {
            case FLOAT -> "Value"; case INTEGER -> "Count"; case TOGGLE -> "Enable"; case MENU -> "Mode";
            case VECTOR -> "Offset"; case BLOCK, BLOCK_MENU -> "Block";
        };
        float x = Float.NEGATIVE_INFINITY, y = Float.POSITIVE_INFINITY;
        for (Node p : ports(owner)) { x = Math.max(x, p.canvasX); y = Math.min(y, p.canvasY); }
        Node port = body.add(op, uniqueName(body, base));
        if (Float.isFinite(x)) { port.canvasX = x + GraphEdits.COLUMN; port.canvasY = y; }
        ParmUi ui = edit(port);
        switch (kind) {
            case FLOAT -> { port.value = 1; ui.min = 0d; ui.max = 10d; }
            case INTEGER -> { port.integer = true; port.value = 1; ui.min = 0d; ui.max = 10d; }
            case TOGGLE -> { port.integer = true; port.value = 0; ui.widget = ParmUi.Widget.TOGGLE; }
            case MENU -> {
                port.integer = true; port.value = 0; ui.widget = ParmUi.Widget.MENU;
                ui.menu = new ArrayList<>(List.of(new ParmUi.MenuItem("First", "0"), new ParmUi.MenuItem("Second", "1")));
            }
            case VECTOR -> port.vector = Vec3d.ZERO;
            case BLOCK -> {}
            case BLOCK_MENU -> {
                ui.widget = ParmUi.Widget.MENU;
                ui.menu = new ArrayList<>(List.of(new ParmUi.MenuItem("Oak", "minecraft:oak_planks"),
                        new ParmUi.MenuItem("Spruce", "minecraft:spruce_planks"), new ParmUi.MenuItem("Stone", "minecraft:stone_bricks")));
                port.block = "minecraft:oak_planks";
            }
        }
        return port;
    }

    /** Deletes an input: its port, the wires from it in the body, and the owner's wire, reference and preset values for it. */
    public static void remove(Node owner, Node port) {
        if (!ports(owner).contains(port)) throw new IllegalArgumentException("Not an input of " + owner.name);
        GraphEdits.remove(owner.assembly, List.of(port));
        owner.inputs.remove(port.id);
        owner.refs.remove(port.id);
        for (var preset : owner.presets.values()) preset.remove(port.id);
    }

    static String uniqueName(AssemblyGraph body, String base) {
        Set<String> taken = new HashSet<>();
        for (Node n : body.nodes) taken.add(n.name);
        if (!taken.contains(base)) return base;
        for (int i = 2; ; i++) if (!taken.contains(base + " " + i)) return base + " " + i;
    }

    /** Range hints for an input promoted from an operator's socket, like Houdini keeps the parameter's own range. */
    static void hints(Node target, String socket, Node port) {
        if (target.bodySocket(socket)) {                                 // a nested asset's input keeps its look one level up
            Node inner = target.assembly.find(socket);
            port.ui = inner.ui == null ? null : inner.ui.copy();
            return;
        }
        if (port.type() != Type.NUMBER) return;
        ParmUi ui = edit(port);
        switch (socket) {
            case "percent" -> { ui.min = 0d; ui.max = 100d; ui.strict = true; ui.widget = ParmUi.Widget.SLIDER; }
            case "count", "thickness", "octaves", "clearance", "param1", "param2" -> { ui.min = 0d; ui.max = 10d; }
            case "roughness", "factor", "threshold" -> { ui.min = 0d; ui.max = 1d; }
            case "turns", "turnsX", "turnsZ" -> {
                ui.widget = ParmUi.Widget.MENU;
                ui.menu = new ArrayList<>(List.of(new ParmUi.MenuItem("0°", "0"), new ParmUi.MenuItem("90°", "1"),
                        new ParmUi.MenuItem("180°", "2"), new ParmUi.MenuItem("270°", "3")));
            }
            case "axis" -> {
                ui.widget = ParmUi.Widget.MENU;
                ui.menu = new ArrayList<>(List.of(new ParmUi.MenuItem("X", "0"), new ParmUi.MenuItem("Y", "1"), new ParmUi.MenuItem("Z", "2")));
            }
            default -> port.ui = null;
        }
    }
}
