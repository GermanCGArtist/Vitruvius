package dev.vitruvius.editor.workbench;

import com.google.gson.JsonArray;
import com.google.gson.JsonPrimitive;
import dev.vitruvius.editor.workbench.AssemblyGraph.*;
import java.util.*;

/**
 * The parameter a handle edits. A binding path starts at the node that declares it, like a relative reference, and uses node
 * IDs, so renames do not break it. When the named parameter is driven by a wire or reference, the binding follows it back to the
 * value a person would type, through assembly inputs too. If there is no single such value the binding says why, and the
 * handle is shown disabled.
 */
public final class ParamBinding {
    public enum Kind { NUMBER, INTEGER, BOOL, CHOICE, VECTOR, BLOCK, CURVE }

    /** Curve points as a parameter: {@code <curve node>/points}. */
    public static final String POINTS = "points";
    /** Settings that are not sockets but make sense on a handle. */
    private static final Set<String> SWITCHES = Set.of("curveSmooth", "curveClosed", "curveAlign", "keep", "bypassed", "atEdge", "shareMiddle",
            "usePivot", "pivotCenter", "fillInside", "perLayer", "randomTurns", "keepOnly", "useBox", "invertMask", "connectPanes",
            "noiseFlat", "noiseRidged", "fieldInvert");

    public final Origin at;
    public final Node node;
    public final String key;
    /** 0 X, 1 Y, 2 Z of a vector; -1 for the whole parameter. */
    public final int component;
    public final Kind kind;
    public final List<String> choices;
    public final Double minimum, maximum;
    /** Why this cannot be edited, or null. */
    public final String problem;

    private ParamBinding(Origin at, Node node, String key, int component, Kind kind, List<String> choices, Double minimum, Double maximum, String problem) {
        this.at = at; this.node = node; this.key = key; this.component = component; this.kind = kind; this.choices = choices;
        this.minimum = minimum; this.maximum = maximum; this.problem = problem;
    }
    private static ParamBinding broken(Origin at, String problem) { return new ParamBinding(at, null, "", -1, Kind.NUMBER, List.of(), null, null, problem); }
    public boolean editable() { return problem == null; }

    public String label() {
        if (node == null) return "?";
        String name = key.equals(POINTS) ? "Points" : SWITCHES.contains(key) ? key : NodeRefs.label(node, key);
        return node.name + " / " + name + (component < 0 ? "" : " " + "XYZ".charAt(component));
    }

    /** The parameters of a node a handle can be bound to, with their labels. */
    public static Map<String,String> bindable(Node n) {
        Map<String,String> out = new LinkedHashMap<>();
        if (n.op == Op.CURVE) out.put(POINTS, "Points");
        for (String key : NodeRefs.params(n)) {
            out.put(key, NodeRefs.label(n, key));
            if (NodeRefs.paramType(n, key) == Type.VECTOR) for (String c : List.of("x", "y", "z")) out.put(key + "." + c, NodeRefs.label(n, key) + " " + c.toUpperCase(Locale.ROOT));
        }
        for (String s : SWITCHES) if (relevant(n, s)) out.put(s, s);
        return out;
    }
    private static boolean relevant(Node n, String s) {
        return switch (s) {
            case "curveSmooth", "curveClosed" -> n.op == Op.CURVE;
            case "curveAlign" -> n.op == Op.CURVE_INSTANCE;
            case "keep", "atEdge", "shareMiddle" -> n.op == Op.MIRROR;
            case "usePivot", "pivotCenter" -> n.op == Op.TRANSFORM || n.op == Op.MIRROR || n.op == Op.SYMMETRY_ARRAY;
            case "fillInside", "perLayer" -> n.op == Op.SHELL;
            case "randomTurns" -> n.op == Op.INSTANCE;
            case "keepOnly" -> n.op == Op.BLAST;
            case "useBox" -> n.op == Op.GROUP;
            case "invertMask" -> n.op == Op.MERGE;
            case "connectPanes" -> GraphEvaluator.supportsNeighborConnections(n.op);
            case "noiseFlat", "noiseRidged" -> n.op == Op.NOISE;
            case "fieldInvert" -> n.op == Op.FIELD_REMAP;
            default -> n.bypassable();
        };
    }

    /** The parameter {@code path} names, seen from node {@code holder}, followed back to where its value is typed. */
    public static ParamBinding resolve(AssemblyGraph root, Origin holder, String path) {
        if (path == null || path.isBlank()) return broken(holder, "Not bound to a parameter");
        List<String> scope = new ArrayList<>(holder.path());
        String[] steps = path.strip().split("/");
        String last = steps[steps.length - 1];
        Node node;
        if (steps.length == 1) node = holder.find(root);
        else {
            int i = 0;
            for (; i < steps.length - 2 && steps[i].equals(".."); i++) {
                if (scope.isEmpty()) return broken(holder, "The binding " + path + " climbs above the top assembly");
                scope.removeLast();
            }
            for (; i < steps.length - 2; i++) {
                AssemblyGraph g = level(root, scope);
                Node step = g == null ? null : NodeRefs.find(g, steps[i]);
                if (step == null || step.assembly == null) return broken(holder, "The assembly behind this binding is gone");
                scope.add(step.id);
            }
            AssemblyGraph g = level(root, scope);
            node = g == null ? null : NodeRefs.find(g, steps[steps.length - 2]);
        }
        if (node == null) return broken(holder, "The bound node is gone. Bind the handle again");
        return follow(root, scope, node, last, 0);
    }
    private static AssemblyGraph level(AssemblyGraph root, List<String> scope) { return new Origin(scope, "").graph(root); }

    /** Follows to the typed value; a script control on the way keeps its limits, choices and kind for whatever feeds it. */
    private static ParamBinding follow(AssemblyGraph root, List<String> scope, Node node, String path, int depth) {
        ParamBinding b = trace(root, scope, node, path, depth);
        PythonNode.Param p = node.op == Op.PYTHON ? PythonNode.socketControl(node, NodeRefs.Key.parse(path).name()) : null;
        if (p == null || b.problem != null || b.kind != Kind.NUMBER && b.kind != Kind.INTEGER) return b;
        Kind kind = switch (p.type()) { case INT -> Kind.INTEGER; case BOOL -> Kind.BOOL; case CHOICE -> Kind.CHOICE; default -> b.kind; };
        Double low = b.minimum == null ? p.min() : p.min() == null ? b.minimum : (Double) Math.max(b.minimum, p.min());
        Double high = b.maximum == null ? p.max() : p.max() == null ? b.maximum : (Double) Math.min(b.maximum, p.max());
        return new ParamBinding(b.at, b.node, b.key, b.component, kind, p.choices(), low, high, null);
    }
    private static ParamBinding trace(AssemblyGraph root, List<String> scope, Node node, String path, int depth) {
        Origin at = new Origin(scope, node.id);
        if (depth > 64) return broken(at, "The parameter follows itself in a circle");
        var parsed = NodeRefs.Key.parse(path);
        String key = parsed.name();
        int c = parsed.component();
        if (key.equals(POINTS) && node.op == Op.CURVE) return new ParamBinding(at, node, POINTS, -1, Kind.CURVE, List.of(), null, null, null);
        if (SWITCHES.contains(key)) return new ParamBinding(at, node, key, -1, Kind.BOOL, List.of(), null, null, null);
        boolean own = NodeRefs.VALUE.equals(key) && NodeRefs.hasValue(node);
        if (!own && !node.sockets().contains(key)) return broken(at, node.name + " has no parameter " + key);
        if (own && node.paramUi != null && node.paramUi.readOnly) return broken(at, node.name + " is read-only");
        Type type = NodeRefs.paramType(node, key);
        if (c >= 0 && type != Type.VECTOR) return broken(at, node.name + " / " + NodeRefs.label(node, key) + " is not a vector");
        String suffix = c < 0 ? "" : "." + "xyz".charAt(c);

        // an assembly input that something outside feeds: the value belongs to this instance's own socket
        if (own && node.parameter() && !scope.isEmpty()) {
            Node owner = new Origin(scope.subList(0, scope.size() - 1), scope.getLast()).find(root);
            if (owner != null && node.id.equals(owner.loopIndex)) return broken(at, node.name + " counts the loop: it has no value to edit");
            if (owner != null && (owner.inputs.containsKey(node.id) || owner.refs.containsKey(node.id)))
                return follow(root, scope.subList(0, scope.size() - 1), owner, node.id + suffix, depth + 1);
        }
        if (!own && node.bodySocket(key) && !node.inputs.containsKey(key) && !node.refs.containsKey(key)) {
            List<String> inside = new ArrayList<>(scope);
            inside.add(node.id);
            Node port = node.assembly.find(key);
            if (port.op == Op.CURVE_INPUT) return broken(at, "Connect a Curve node to " + port.name + " to edit it");
            return follow(root, inside, port, NodeRefs.VALUE + suffix, depth + 1);
        }
        String wire = own ? null : node.inputs.get(key);
        if (wire != null) return source(root, scope, at, node, key, c, wire, depth);
        String ref = node.refs.get(key);
        if (ref != null) {
            if (NodeRefs.isExpression(ref)) return broken(at, node.name + " / " + NodeRefs.label(node, key) + " is an expression: " + NodeRefs.expressionText(ref) + ". Bind the handle to a parameter it reads");
            List<String> to = new ArrayList<>(scope);
            String[] steps = ref.split("/");
            int i = 0;
            for (; i < steps.length - 2 && steps[i].equals(".."); i++) { if (to.isEmpty()) return broken(at, "The reference " + ref + " leads nowhere"); to.removeLast(); }
            for (; i < steps.length - 2; i++) {
                Node step = NodeRefs.find(level(root, to), steps[i]);
                if (step == null || step.assembly == null) return broken(at, "The reference " + ref + " leads nowhere");
                to.add(step.id);
            }
            Node target = steps.length == 1 ? node : NodeRefs.find(level(root, to), steps[steps.length - 2]);
            return target == null ? broken(at, "The reference " + ref + " leads nowhere") : follow(root, to, target, steps[steps.length - 1] + suffix, depth + 1);
        }
        return typed(at, node, key, c, type);
    }

    private static ParamBinding source(AssemblyGraph root, List<String> scope, Origin at, Node node, String key, int c, String wire, int depth) {
        Node from = NodeRefs.find(level(root, scope), AssemblyGraph.sourceId(wire));
        if (from == null) return broken(at, "The driver of " + NodeRefs.label(node, key) + " is gone");
        String suffix = c < 0 ? "" : "." + "xyz".charAt(c);
        if (from.bypassed) return broken(at, from.name + " is bypassed");
        switch (from.op) {
            case NUMBER, BLOCK_STATE, NUMBER_INPUT, VECTOR_INPUT, BLOCK_STATE_INPUT -> { return follow(root, scope, from, NodeRefs.VALUE + suffix, depth + 1); }
            case CURVE -> { return follow(root, scope, from, POINTS, depth + 1); }
            case NULL, DOT -> { return follow(root, scope, from, "input" + suffix, depth + 1); }
            case VECTOR -> {
                if (c >= 0) return follow(root, scope, from, "xyz".substring(c, c + 1), depth + 1);
                if (from.inputs.isEmpty() && from.refs.isEmpty())
                    return new ParamBinding(new Origin(scope, from.id), from, "vector", -1, Kind.VECTOR, List.of(), null, null, null);
            }
            case SEPARATE_XYZ -> { return follow(root, scope, from, "vector." + "xyz".charAt(AssemblyGraph.sourceIndex(wire)), depth + 1); }
            case COMPONENT -> { if (!from.inputs.containsKey("axis") && !from.refs.containsKey("axis")) return follow(root, scope, from, "vector." + "xyz".charAt(Math.clamp(from.axis, 0, 2)), depth + 1); }
            case SWITCH -> { if (!from.inputs.containsKey("index") && !from.refs.containsKey("index")) {
                String in = "in" + Math.clamp((int) Math.round(from.value), 0, Math.max(0, from.switchInputs - 1));
                if (from.inputs.containsKey(in)) return follow(root, scope, from, in + suffix, depth + 1);
            } }
            case CURVE_INPUT -> {
                if (scope.isEmpty()) return broken(at, from.name + " has no curve");
                Node owner = new Origin(scope.subList(0, scope.size() - 1), scope.getLast()).find(root);
                if (owner != null && owner.inputs.containsKey(from.id)) return source(root, scope.subList(0, scope.size() - 1), at, owner, from.id, -1, owner.inputs.get(from.id), depth + 1);
                return broken(at, "Connect a Curve node to " + from.name + " to edit it");
            }
            default -> { }
        }
        return broken(at, node.name + " / " + NodeRefs.label(node, key) + " is worked out by " + from.name + " (" + GraphEdits.label(from.op) + "). Bind the handle to a value that feeds it");
    }

    private static ParamBinding typed(Origin at, Node node, String key, int c, Type type) {
        Double uiMin = node.paramUi != null ? node.paramUi.min : null;
        Double uiMax = node.paramUi != null ? node.paramUi.max : null;
        if (type == Type.VECTOR) return new ParamBinding(at, node, key, c, c < 0 ? Kind.VECTOR : Kind.NUMBER, List.of(), uiMin, uiMax, null);
        if (type == Type.BLOCK_STATE) return new ParamBinding(at, node, key, -1, Kind.BLOCK, List.of(), null, null, null);
        if (type != Type.NUMBER) return broken(at, node.name + " / " + NodeRefs.label(node, key) + " has no value of its own");
        PythonNode.Param p = PythonNode.socketControl(node, key);
        if (p == null && node.op == Op.NUMBER_INPUT) p = control(at, node);
        if (p != null) {
            Kind kind = switch (p.type()) { case INT -> Kind.INTEGER; case BOOL -> Kind.BOOL; case CHOICE -> Kind.CHOICE; case BLOCK -> Kind.BLOCK; default -> Kind.NUMBER; };
            Double low = tightenMin(p.min(), uiMin);
            Double high = tightenMax(p.max(), uiMax);
            if (low != null && high != null && low > high) { low = p.min(); high = p.max(); }
            return new ParamBinding(at, node, key, -1, kind, p.choices(), low, high, null);
        }
        boolean whole = node.integer && node.op != Op.PYTHON || Set.of("count", "seed", "turns", "turnsX", "turnsZ", "thickness", "param1", "param2", "axis", "octaves").contains(key);
        return new ParamBinding(at, node, key, -1, whole ? Kind.INTEGER : Kind.NUMBER, List.of(), uiMin, uiMax, null);
    }

    private static Double tightenMin(Double pyMin, Double uiMin) {
        if (pyMin == null) return uiMin;
        if (uiMin == null) return pyMin;
        return Math.max(pyMin, uiMin);
    }

    private static Double tightenMax(Double pyMax, Double uiMax) {
        if (pyMax == null) return uiMax;
        if (uiMax == null) return pyMax;
        return Math.min(pyMax, uiMax);
    }
    /** An assembly input that feeds a script's parameter behaves like that parameter. Set by resolve() only for its own graph. */
    private static PythonNode.Param control(Origin at, Node input) {
        AssemblyGraph g = GRAPH.get();
        return g == null ? null : Optional.ofNullable(at.graph(g)).map(level -> PythonNode.exposedControl(level, input)).orElse(null);
    }
    private static final ThreadLocal<AssemblyGraph> GRAPH = new ThreadLocal<>();

    /** {@link #resolve}, with the choices and limits of script parameters behind assembly inputs. */
    public static ParamBinding of(AssemblyGraph root, Origin holder, String path) {
        GRAPH.set(root);
        try { return resolve(root, holder, path); }
        catch (RuntimeException e) { return broken(holder, Objects.toString(e.getMessage(), "The binding cannot be followed")); }
        finally { GRAPH.remove(); }
    }

    // ------------------------------------------------------------------ the value

    /** The current value: a Double, Boolean, Vec3d or String; null for a curve. */
    public Object get() {
        if (problem != null || kind == Kind.CURVE) return null;
        if (SWITCHES.contains(key)) return flag();
        if (node.op == Op.PYTHON) {
            PythonNode.Param p = PythonNode.socketControl(node, key);
            if (p != null) {
                String raw = node.pyParams.get(p.name());
                if (kind == Kind.BLOCK) return raw != null ? raw : p.defaultValue();
                double v = PythonNode.paramDouble(p, raw);
                return kind == Kind.BOOL ? (Object) (v != 0) : v;
            }
        }
        if (NodeRefs.VALUE.equals(key) && NodeRefs.hasValue(node)) {
            if (kind == Kind.BLOCK) return node.block;
            if (node.type() == Type.VECTOR) return component < 0 ? node.vector : (Object) node.vector.get(component);
            return kind == Kind.BOOL ? (Object) (node.value != 0) : node.value;
        }
        Object v = key.equals("vector") && node.op == Op.VECTOR ? node.vector : GraphEvaluator.localValue(node, key);
        return component >= 0 && v instanceof Vec3d vector ? (Object) vector.get(component) : v;
    }
    /** The current value as a number (a bool is 0 or 1); 0 when it has none. */
    public double number() { return switch (get()) { case Double d -> d; case Boolean b -> b ? 1 : 0; case null, default -> 0; }; }

    /** Writes a value the way the inspector would. Numbers are rounded and held to the parameter's own limits. */
    public void set(Object value) {
        if (problem != null) throw new IllegalArgumentException(problem);
        if (kind == Kind.CURVE) throw new IllegalArgumentException("Curve points are edited with a curve handle");
        if (SWITCHES.contains(key)) { GraphOps.setParams(node, object(key, new JsonPrimitive((Boolean) value))); return; }
        double n = switch (value) { case Number v -> v.doubleValue(); case Boolean b -> b ? 1 : 0; default -> 0; };
        if (value instanceof Number || value instanceof Boolean) {
            if (!Double.isFinite(n)) throw new IllegalArgumentException("Not a finite number");
            if (kind == Kind.INTEGER || kind == Kind.CHOICE) n = Math.rint(n);
            if (minimum != null) n = Math.max(minimum, n);
            if (maximum != null) n = Math.min(maximum, n);
        }
        if (node.op == Op.PYTHON) {
            PythonNode.Param p = PythonNode.socketControl(node, key);
            if (p != null) {
                node.pyParams.put(p.name(), switch (kind) { case BLOCK -> value.toString(); case BOOL -> Boolean.toString(n != 0);
                    case INTEGER, CHOICE -> Integer.toString((int) n); default -> Double.toString(n); });
                return;
            }
        }
        if (NodeRefs.VALUE.equals(key) && NodeRefs.hasValue(node)) {
            if (kind == Kind.BLOCK) node.block = value.toString();
            else if (node.type() == Type.VECTOR) node.vector = component < 0 ? (Vec3d) value : node.vector.with(component, n);
            else node.value = n;
            return;
        }
        if (component >= 0 || value instanceof Vec3d) {
            Vec3d v = component < 0 ? (Vec3d) value : ((Vec3d) GraphEvaluator.localValue(node, key)).with(component, n);
            if (key.equals("vector") && node.op == Op.VECTOR) { node.vector = v; return; }
            JsonArray a = new JsonArray();
            a.add(v.x()); a.add(v.y()); a.add(v.z());
            GraphOps.setSocketValue(node, key, a);
        } else GraphOps.setSocketValue(node, key, value instanceof String s ? new JsonPrimitive(s) : new JsonPrimitive(n));
    }
    private boolean flag() {
        try { return Node.class.getField(key).getBoolean(node); } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }
    private static com.google.gson.JsonObject object(String key, JsonPrimitive v) { var o = new com.google.gson.JsonObject(); o.add(key, v); return o; }

    /** The binding path from node {@code holder} to {@code key} of a node in the graph at {@code scope}. */
    public static String path(Origin holder, List<String> scope, String nodeId, String key) {
        if (holder.path().equals(scope) && holder.node().equals(nodeId)) return key;
        return NodeRefs.relative(holder.path(), scope, nodeId, key);
    }
}
