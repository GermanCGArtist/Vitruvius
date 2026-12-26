package dev.vitruvius.editor.workbench;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.vitruvius.editor.workbench.AssemblyGraph.*;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.util.*;

/**
 * Graph edits by name and value, for scripts and the MCP server: find a node by ID, ID prefix or name, make a node
 * from an operator name, set a parameter or a socket's own value from JSON, and wire sockets with type and cycle
 * checks. Every method works on one graph level and throws {@link IllegalArgumentException} with a message a person
 * (or a language model) can act on.
 */
public final class GraphOps {
    private GraphOps() {}

    /** Node fields a parameter edit may not touch: structure, not settings. */
    static final Set<String> STRUCTURAL = Set.of("id", "op", "inputs", "refs", "assembly", "edits", "canvasX", "canvasY", "loopIndex", "presets");
    private static final Map<String, Field> FIELDS = new LinkedHashMap<>();
    static {
        for (Field f : Node.class.getDeclaredFields()) {
            int m = f.getModifiers();
            if (Modifier.isStatic(m) || Modifier.isTransient(m)) continue;
            f.setAccessible(true);
            FIELDS.put(f.getName(), f);
        }
    }

    /** The parameter fields of a node that can be set (everything but the structure). */
    public static List<String> paramNames() {
        return FIELDS.keySet().stream().filter(k -> !STRUCTURAL.contains(k)).toList();
    }

    // ------------------------------------------------------------------ lookup

    /** An operator by enum name or menu label, any case: "ARRAY", "array", "shape generator", "shape_generator". */
    public static Op op(String name) {
        String key = name.trim().toUpperCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
        for (Op op : Op.values()) if (op.name().equals(key)) return op;
        for (Op op : Op.values())
            if (GraphEdits.label(op).toUpperCase(Locale.ROOT).replace(' ', '_').replace("_/_", "_").equals(key.replace("_/_", "_"))) return op;
        throw new IllegalArgumentException("Unknown node type '" + name + "'. Call list_node_types for the types.");
    }

    /** A node of {@code g} by ID, unique ID prefix (4+ characters) or name (any case); null when nothing matches. */
    public static Node find(AssemblyGraph g, String key) {
        if (key == null || key.isBlank()) return null;
        String k = AssemblyGraph.sourceId(key.trim());
        for (Node n : g.nodes) if (n.id.equals(k)) return n;
        List<Node> named = g.nodes.stream().filter(n -> n.name.equals(k)).toList();
        if (named.size() == 1) return named.getFirst();
        if (named.isEmpty()) named = g.nodes.stream().filter(n -> n.name.equalsIgnoreCase(k)).toList();
        if (named.size() == 1) return named.getFirst();
        if (named.size() > 1)
            throw new IllegalArgumentException(named.size() + " nodes are named '" + k + "'; use the ID: "
                    + named.stream().map(n -> n.id).toList());
        if (k.length() >= 4) {
            List<Node> prefixed = g.nodes.stream().filter(n -> n.id.startsWith(k)).toList();
            if (prefixed.size() == 1) return prefixed.getFirst();
        }
        return null;
    }

    public static Node require(AssemblyGraph g, String key) {
        Node n = find(g, key);
        if (n == null) throw new IllegalArgumentException("No node '" + key + "' on this level. Call get_graph for the nodes.");
        return n;
    }

    /** A socket of {@code n} by key or label, any case. */
    public static String socket(Node n, String key) {
        List<String> sockets = n.sockets();
        for (String s : sockets) if (s.equals(key)) return s;
        for (String s : sockets) if (s.equalsIgnoreCase(key) || n.socketLabel(s).equalsIgnoreCase(key)) return s;
        if (n.op == Op.MERGE) return MergeInputs.resolveVariadicKey(key);
        return null;
    }

    /** Socket key: type, for messages and descriptions. */
    public static String socketList(Node n) {
        List<String> out = new ArrayList<>();
        for (String s : n.sockets()) {
            String label = n.socketLabel(s);
            out.add((label.equalsIgnoreCase(s) ? s : s + " (" + label + ")") + ": " + n.inputType(s).name().toLowerCase(Locale.ROOT));
        }
        return out.isEmpty() ? "none" : String.join(", ", out);
    }

    // ------------------------------------------------------------------ making and wiring

    /** Adds a node with the editor's default name and settings. */
    public static Node add(AssemblyGraph g, Op op, String name) {
        if (op == Op.OUTPUT && g.nodes.stream().anyMatch(n -> n.op == Op.OUTPUT))
            throw new IllegalArgumentException("This level already has its Assembly Output; wire into it instead");
        if (g.nodes.size() >= 1024) throw new IllegalArgumentException("A graph level holds at most 1024 nodes");
        return g.add(op, name == null || name.isBlank() ? GraphEdits.title(op) : name);
    }

    /** Wires output {@code output} of {@code from} into {@code socket} of {@code to} (the first socket that fits when null). */
    public static String wire(AssemblyGraph g, Node from, int output, Node to, String socket) {
        if (from == to) throw new IllegalArgumentException("A node cannot feed itself");
        if (from.op == Op.OUTPUT) throw new IllegalArgumentException("The Assembly Output has no output to wire from");
        if (output < 0 || output >= Math.max(1, AssemblyGraph.outputCount(from)))
            throw new IllegalArgumentException(from.name + " has no output " + output);
        Type type = from.op == Op.SEPARATE_XYZ ? Type.NUMBER : from.type();
        String key;
        if (socket == null || socket.isBlank()) {
            key = GraphEdits.socketFor(to, type);
            if (key == null) {
                if (to.op == Op.MERGE && type == Type.GEOMETRY && to.mergeInputs >= AssemblyGraph.MAX_MERGE_INPUTS)
                    throw new IllegalArgumentException(to.name + " already has all " + AssemblyGraph.MAX_MERGE_INPUTS + " geometry inputs");
                throw new IllegalArgumentException(to.name + " has no " + type.name().toLowerCase(Locale.ROOT)
                        + " socket. Its sockets: " + socketList(to));
            }
        } else {
            key = socket(to, socket);
            if (key == null) {
                if (to.op == Op.MERGE && MergeInputs.parseIndex(socket.trim().toLowerCase(Locale.ROOT)) >= AssemblyGraph.MAX_MERGE_INPUTS)
                    throw new IllegalArgumentException(to.name + " supports at most " + AssemblyGraph.MAX_MERGE_INPUTS
                            + " inputs (in0..in" + (AssemblyGraph.MAX_MERGE_INPUTS - 1) + ")");
                throw new IllegalArgumentException(to.name + " has no socket '" + socket + "'. Its sockets: " + socketList(to));
            }
        }
        if (to.inputType(key) != type)
            throw new IllegalArgumentException(to.name + "." + key + " takes " + to.inputType(key).name().toLowerCase(Locale.ROOT)
                    + ", but " + from.name + " makes " + type.name().toLowerCase(Locale.ROOT));
        if (g.dependsOn(from, to.id)) throw new IllegalArgumentException("Wiring " + from.name + " into " + to.name + " would make a cycle");
        MergeInputs.prepareSocket(to, key);
        to.wire(key, from, output);
        return key;
    }

    // ------------------------------------------------------------------ values

    /**
     * Sets {@code key} of {@code n} to {@code value}: a socket's own value when no wire drives it (the field the
     * evaluator falls back to, such as {@code vector} for Array's step), else a parameter field by name.
     */
    public static void set(AssemblyGraph g, Node n, String key, JsonElement value) {
        if (key.equals("name")) {
            if (!value.isJsonPrimitive() || value.getAsString().isBlank()) throw new IllegalArgumentException("name needs text");
            n.name = value.getAsString();
            return;
        }
        if (key.startsWith("ref.") || key.startsWith("refs.")) {
            String param = key.substring(key.indexOf('.') + 1);
            if (!NodeRefs.params(n).contains(param))
                throw new IllegalArgumentException(n.name + " has no parameter '" + param + "' that takes a reference; it has " + NodeRefs.params(n));
            if (value.isJsonNull() || value.getAsString().isBlank()) n.refs.remove(param);
            else n.refs.put(param, value.getAsString());
            return;
        }
        if (key.equals("bind") || key.startsWith("bind.")) {
            if (n.handle == null) throw new IllegalArgumentException(n.name + " is not a Handle node: it binds no parameter");
            String channel = key.equals("bind") ? "value" : key.substring(5);
            String path = value.isJsonNull() ? "" : value.getAsString();
            if (path.isBlank()) n.handle.binds.removeIf(b -> b.channel().equals(channel));
            else {
                Handle.Binding old = n.handle.bind(channel);
                n.handle.bind(new Handle.Binding(channel, path, old == null ? null : old.mapping()));
            }
            return;
        }
        String socket = FIELDS.containsKey(key) && !n.sockets().contains(key) ? null : socket(n, key);
        if (socket != null) { setSocketValue(n, socket, value); return; }
        setParams(n, single(key, value));
    }

    private static JsonObject single(String key, JsonElement value) {
        JsonObject o = new JsonObject();
        o.add(key, value);
        return o;
    }

    /** The field an unwired socket falls back to; mirrors {@link GraphEvaluator#localValue}. */
    static void setSocketValue(Node n, String socket, JsonElement value) {
        if (n.bodySocket(socket)) {
            Node port = n.assembly.find(socket);
            String field = switch (port.type()) {
                case NUMBER -> "value";
                case VECTOR -> "vector";
                case BLOCK_STATE -> "block";
                default -> throw new IllegalArgumentException(n.name + "." + socket + " takes " + port.type().name().toLowerCase(Locale.ROOT) + ": wire a node into it");
            };
            setParams(port, single(field, value));
            return;
        }
        String field = switch (n.inputType(socket)) {
            case NUMBER -> switch (socket) {
                case "count", "seed", "turns", "turnsX", "turnsZ", "thickness", "param1", "param2", "axis", "octaves", "roughness" -> socket;
                case "steps" -> "stairSteps";
                case "width" -> "stairWidth";
                case "a" -> n.op == Op.MATH || n.op == Op.PYTHON ? "mathA" : null;
                case "min", "along", "low" -> "mathA";
                case "c", "high", "show", "condition" -> "mathC";
                case "scale" -> "noiseScale";
                case "x", "y", "z" -> "vector." + socket;
                default -> "value";
            };
            case VECTOR -> switch (socket) {
                case "other", "direction", "end", "heading" -> "otherVector";
                case "third" -> "thirdVector";
                case "pivot" -> "pivot";
                case "vector" -> n.op == Op.COMPONENT ? null : "vector";
                default -> "vector";
            };
            case BLOCK_STATE -> socket.equals("fill") ? "fill" : "block";
            default -> null;
        };
        if (field == null)
            throw new IllegalArgumentException(n.name + "." + socket + " takes " + n.inputType(socket).name().toLowerCase(Locale.ROOT)
                    + " and has no value of its own: wire a node into it");
        if (field.startsWith("vector.")) {
            int axis = "xyz".indexOf(field.charAt(7));
            double v = number(value, n.name + "." + socket);
            Vec3d old = n.vector;
            n.vector = new Vec3d(axis == 0 ? v : old.x(), axis == 1 ? v : old.y(), axis == 2 ? v : old.z());
            return;
        }
        setParams(n, single(field, value));
    }

    private static double number(JsonElement value, String what) {
        try { return value.getAsDouble(); }
        catch (RuntimeException e) { throw new IllegalArgumentException(what + " needs a number, not " + value); }
    }

    /** Sets parameter fields from a JSON object of field name to value (see {@link #paramNames()}). */
    public static void setParams(Node n, JsonObject patch) {
        JsonObject flat = new JsonObject(), nested = new JsonObject();
        for (var e : patch.entrySet()) {
            if (e.getKey().contains(".")) nested.add(e.getKey(), e.getValue());
            else if (NESTED.contains(e.getKey()) && e.getValue().isJsonObject())
                for (var inner : e.getValue().getAsJsonObject().entrySet()) nested.add(e.getKey() + "." + inner.getKey(), inner.getValue());
            else flat.add(e.getKey(), e.getValue());
        }
        setFlat(n, flat);
        for (var e : nested.entrySet()) setNested(n, e.getKey(), e.getValue());
        if (n.paramUi != null) n.paramUi.repair();
    }

    /** Settings grouped in an object of their own: a parameter of one is written {@code handle.snap} or {@code spline.routing}. */
    static final Set<String> NESTED = Set.of("spline", "handle", "guide", "check", "paramUi");

    private static void setNested(Node n, String key, JsonElement value) {
        int dot = key.indexOf('.');
        String outer = key.substring(0, dot), inner = key.substring(dot + 1);
        Field holder = FIELDS.get(outer);
        if (!NESTED.contains(outer) || holder == null) throw new IllegalArgumentException("Unknown parameter '" + key + "' on " + n.name + " (" + n.op + ")");
        try {
            Object spec = holder.get(n);
            if (spec == null && outer.equals("paramUi") && ParamUiSpec.supports(n.op)) {
                n.paramUi = new ParamUiSpec();
                spec = n.paramUi;
            }
            if (spec == null) throw new IllegalArgumentException(n.name + " (" + n.op + ") has no " + outer + " settings");
            Field f;
            try { f = spec.getClass().getField(inner); }
            catch (NoSuchFieldException e) {
                throw new IllegalArgumentException("Unknown parameter '" + key + "'. " + outer + " has " + Arrays.stream(spec.getClass().getFields()).map(Field::getName).toList());
            }
            if (value.isJsonNull() && spec == n.paramUi && !f.getType().isPrimitive()) {
                f.set(spec, null);
                return;
            }
            JsonElement clean = f.getType() == int.class && !(value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) ? flags(f, value) : normalize(f, value);
            Object parsed;
            try { parsed = AssemblyGraph.JSON.fromJson(clean, f.getGenericType()); }
            catch (RuntimeException e) { throw new IllegalArgumentException("Bad value for " + key + " on " + n.name + ": " + e.getMessage()); }
            if (parsed == null) throw new IllegalArgumentException(key + " needs a value");
            f.set(spec, parsed);
            if (n.handle != null && spec == n.handle) {
                if (inner.equals("minimum")) n.handle.limitMin = true;
                if (inner.equals("maximum")) n.handle.limitMax = true;
                n.handle.repair();
            }
            if (spec == n.spline) n.spline.repair();
        } catch (IllegalAccessException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** A set of options as names, such as {@code ["grid", "corner"]} for spline.targets or "xz" for handle.axes. */
    private static JsonElement flags(Field f, JsonElement value) {
        Enum<?>[] names = switch (f.getName()) {
            case "targets" -> SplineOptions.Snap.values();
            case "allowed" -> SplineOptions.Allow.values();
            case "shown" -> SplineOptions.Show.values();
            case "types" -> SplineOptions.SplineType.values();
            default -> null;
        };
        if (f.getName().equals("axes") && value.isJsonPrimitive()) {
            int mask = 0;
            for (char c : value.getAsString().toLowerCase(Locale.ROOT).toCharArray()) {
                int axis = "xyz".indexOf(c);
                if (axis < 0) throw new IllegalArgumentException("axes is some of xyz, not " + value);
                mask |= 1 << axis;
            }
            return new JsonPrimitive(mask);
        }
        if (names == null) return normalize(f, value);
        JsonArray list = new JsonArray();
        if (value.isJsonArray()) list = value.getAsJsonArray(); else list.add(value);
        int mask = 0;
        for (JsonElement e : list) {
            String want = e.getAsString().trim().toUpperCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
            Enum<?> found = Arrays.stream(names).filter(x -> x.name().equals(want)).findFirst().orElse(null);
            if (found == null) throw new IllegalArgumentException(f.getName() + " takes " + Arrays.toString(names) + ", not " + e);
            mask |= 1 << found.ordinal();
        }
        return new JsonPrimitive(mask);
    }

    private static void setFlat(Node n, JsonObject patch) {
        if (patch.isEmpty()) return;
        JsonObject current = AssemblyGraph.JSON.toJsonTree(withoutAssembly(n)).getAsJsonObject();
        for (var e : patch.entrySet()) {
            String key = e.getKey();
            Field f = FIELDS.get(key);
            if (f == null || STRUCTURAL.contains(key))
                throw new IllegalArgumentException("Unknown parameter '" + key + "' on " + n.name + " (" + n.op + "). Sockets: "
                        + socketList(n) + ". Parameters: " + paramNames());
            current.add(key, normalize(f, e.getValue()));
        }
        Node parsed;
        try {
            parsed = AssemblyGraph.JSON.fromJson(current, Node.class);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("Bad value for " + patch.keySet() + " on " + n.name + ": " + ex.getMessage());
        }
        try {
            for (String key : patch.keySet()) {
                Field f = FIELDS.get(key);
                Object v = f.get(parsed);
                if (v == null && f.getType().isPrimitive()) continue;
                if (v == null && f.getType().isEnum()) throw new IllegalArgumentException(key + " must be one of " + Arrays.toString(f.getType().getEnumConstants()));
                f.set(n, v);
            }
            if (patch.has("mergeInputs") && n.op == Op.MERGE) MergeInputs.applyExplicitCount(n);
        } catch (IllegalAccessException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static Node withoutAssembly(Node n) {
        Node copy = n.copy();
        copy.assembly = null;
        return copy;
    }

    /** Friendlier JSON: vectors as [x, y, z], enum names in any case, palettes as [[at, block], ...]. */
    private static JsonElement normalize(Field f, JsonElement value) {
        Class<?> type = f.getType();
        if (type == Vec3d.class) return vector(value, f.getName());
        if (type.isEnum() && value.isJsonPrimitive()) {
            String name = value.getAsString().trim().toUpperCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
            for (Object c : type.getEnumConstants()) if (((Enum<?>) c).name().equals(name)) return new JsonPrimitive(name);
            throw new IllegalArgumentException(f.getName() + " must be one of " + Arrays.toString(type.getEnumConstants()));
        }
        if (type == List.class && value.isJsonArray() && f.getGenericType() instanceof ParameterizedType p) {
            Object item = p.getActualTypeArguments()[0];
            JsonArray out = new JsonArray();
            for (JsonElement e : value.getAsJsonArray()) {
                if (item == Vec3d.class) out.add(vector(e, f.getName()));
                else if (item == PaintStop.class && e.isJsonArray() && e.getAsJsonArray().size() == 2) {
                    JsonObject stop = new JsonObject();
                    stop.add("at", e.getAsJsonArray().get(0));
                    stop.add("block", e.getAsJsonArray().get(1));
                    out.add(stop);
                } else out.add(e);
            }
            return out;
        }
        if ((type == int.class || type == Integer.class) && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                && value.getAsString().startsWith("#")) {
            return new JsonPrimitive(Integer.parseInt(value.getAsString().substring(1), 16));
        }
        if (type == int.class && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber())
            return new JsonPrimitive((int) Math.round(value.getAsDouble()));
        return value;
    }

    private static JsonElement vector(JsonElement value, String what) {
        if (value.isJsonArray() && value.getAsJsonArray().size() == 3) {
            JsonArray a = value.getAsJsonArray();
            JsonObject o = new JsonObject();
            o.addProperty("x", number(a.get(0), what));
            o.addProperty("y", number(a.get(1), what));
            o.addProperty("z", number(a.get(2), what));
            return o;
        }
        if (value.isJsonObject()) return value;
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
            double v = value.getAsDouble();
            JsonObject o = new JsonObject();
            o.addProperty("x", v); o.addProperty("y", v); o.addProperty("z", v);
            return o;
        }
        throw new IllegalArgumentException(what + " needs a vector [x, y, z], not " + value);
    }

    // ------------------------------------------------------------------ describing

    /** The parameters of {@code n} that differ from a fresh node of its type. */
    public static JsonObject changedParams(Node n) {
        JsonObject mine = params(n), fresh = params(new Node(n.op, n.name));
        JsonObject out = new JsonObject();
        for (var e : mine.entrySet()) if (!Objects.equals(e.getValue(), fresh.get(e.getKey()))) out.add(e.getKey(), e.getValue());
        // setting a limit switches it on: say so when it is off
        for (String limit : List.of("Min", "Max")) {
            String on = "handle.limit" + limit;
            if (out.has("handle." + limit.toLowerCase(Locale.ROOT) + "imum") && !out.has(on)) out.add(on, mine.get(on));
        }
        return out;
    }

    /** Every parameter of {@code n}, vectors as [x, y, z]. */
    public static JsonObject params(Node n) {
        JsonObject all = AssemblyGraph.JSON.toJsonTree(withoutAssembly(n)).getAsJsonObject();
        JsonObject out = new JsonObject();
        for (var e : all.entrySet()) {
            if (STRUCTURAL.contains(e.getKey()) || e.getKey().equals("name")) continue;
            if (NESTED.contains(e.getKey()) && e.getValue().isJsonObject()) {
                boolean tangents = e.getKey().equals("spline") && n.spline != null && !n.spline.tangents.isEmpty();
                for (var inner : e.getValue().getAsJsonObject().entrySet()) {
                    // point IDs only matter to what refers to them
                    if (!tangents && e.getKey().equals("spline") && Set.of("ids", "nextId", "tangents").contains(inner.getKey())) continue;
                    out.add(e.getKey() + "." + inner.getKey(), inner.getValue());
                }
                continue;
            }
            out.add(e.getKey(), compact(e.getValue()));
        }
        return out;
    }

    private static JsonElement compact(JsonElement e) {
        if (e.isJsonObject()) {
            JsonObject o = e.getAsJsonObject();
            if (o.size() == 3 && o.has("x") && o.has("y") && o.has("z")) {
                JsonArray a = new JsonArray();
                a.add(o.get("x")); a.add(o.get("y")); a.add(o.get("z"));
                return a;
            }
        }
        if (e.isJsonArray()) {
            JsonArray out = new JsonArray();
            for (JsonElement x : e.getAsJsonArray()) out.add(compact(x));
            return out;
        }
        return e;
    }

    /** A node for get_graph: ID, type, name, wired sockets, references and changed parameters. */
    public static JsonObject describe(AssemblyGraph g, Node n, boolean allParams) {
        JsonObject o = new JsonObject();
        o.addProperty("id", n.id);
        o.addProperty("type", n.op.name());
        o.addProperty("name", n.name);
        o.addProperty("output", n.op == Op.OUTPUT ? "none" : n.op == Op.SEPARATE_XYZ ? "number x3 (#0 x, #1 y, #2 z)"
                : n.type().name().toLowerCase(Locale.ROOT));
        JsonObject sockets = new JsonObject();
        for (String s : n.sockets()) {
            String wire = n.inputs.get(s);
            String label = n.socketLabel(s);
            String key = label.equalsIgnoreCase(s) ? s : s + " (" + label + ")";
            if (wire != null) {
                Node from = g.nodes.stream().filter(x -> x.id.equals(AssemblyGraph.sourceId(wire))).findFirst().orElse(null);
                sockets.addProperty(key, "<- " + (from == null ? wire : from.name + " [" + wire + "]"));
            } else if (n.refs.containsKey(s)) sockets.addProperty(key, "ref " + n.refs.get(s));
            else {
                Object local;
                try { local = GraphEvaluator.localValue(n, s); } catch (RuntimeException e) { local = null; }
                String type = n.inputType(s).name().toLowerCase(Locale.ROOT);
                sockets.addProperty(key, type + (local == null || local instanceof GraphEvaluator.Geometry || type.equals("geometry")
                        || type.equals("points") || type.equals("surface") || type.equals("curve") || type.equals("field")
                        ? " (unwired)" : " = " + (local instanceof Vec3d v ? "[" + v.x() + ", " + v.y() + ", " + v.z() + "]" : local)));
            }
        }
        o.add("sockets", sockets);
        if (!n.refs.isEmpty()) o.add("refs", AssemblyGraph.JSON.toJsonTree(n.refs));
        o.add(allParams ? "params" : "changed", allParams ? params(n) : changedParams(n));
        if (n.assembly != null) o.addProperty("subnet", n.assembly.nodes.size() + " nodes inside (enter_group to edit)");
        if (n.bypassed) o.addProperty("bypassed", true);
        return o;
    }

    /** A node as one short text line for get_graph: {@code Name [id] TYPE: socket<-Source, socket=value; params k=v}. */
    public static String line(AssemblyGraph g, Node n, boolean allParams) {
        JsonObject d = describe(g, n, allParams);
        StringBuilder out = new StringBuilder(n.name).append(" [").append(n.id).append("] ").append(n.op.name());
        StringJoiner parts = new StringJoiner(", ");
        for (var e : d.getAsJsonObject("sockets").entrySet()) {
            String v = e.getValue().getAsString();
            if (v.startsWith("<- ")) parts.add(e.getKey() + "<-" + v.substring(3).replaceAll(" \\[[^\\]]*\\]$", ""));
            else if (v.startsWith("ref ")) parts.add(e.getKey() + " " + v);
            else if (!v.endsWith("(unwired)")) parts.add(e.getKey() + v.substring(v.indexOf(" =")));
        }
        if (parts.length() > 0) out.append(": ").append(parts);
        JsonObject p = d.getAsJsonObject(allParams ? "params" : "changed");
        if (p != null && !p.isEmpty()) out.append(" | ").append(WorkbenchTools.flat(p));
        if (n.assembly != null) out.append(" | subnet ").append(n.assembly.nodes.size()).append(" nodes");
        if (n.bypassed) out.append(" | bypassed");
        return out.toString();
    }

    /** Places a new node below what feeds it, or to the right of the graph. */
    public static void place(AssemblyGraph g, Node n) { place(g, n, Set.of()); }

    /** {@link #place(AssemblyGraph, Node)}, ignoring {@code unplaced} nodes (made in the same step, placed later). */
    public static void place(AssemblyGraph g, Node n, Set<Node> unplaced) {
        List<Node> feeds = new ArrayList<>();
        for (String wire : n.inputs.values())
            g.nodes.stream().filter(x -> x.id.equals(AssemblyGraph.sourceId(wire))).findFirst().ifPresent(feeds::add);
        feeds.removeIf(unplaced::contains);
        if (!feeds.isEmpty()) {
            n.canvasX = (float) feeds.stream().mapToDouble(x -> x.canvasX).average().orElse(0);
            n.canvasY = (float) feeds.stream().mapToDouble(x -> x.canvasY).max().orElse(0) + GraphEdits.ROW;
        } else {
            n.canvasX = (float) g.nodes.stream().filter(x -> x != n && !unplaced.contains(x)).mapToDouble(x -> x.canvasX).max().orElse(-GraphEdits.COLUMN) + GraphEdits.COLUMN;
            n.canvasY = (float) g.nodes.stream().filter(x -> x != n && !unplaced.contains(x)).mapToDouble(x -> x.canvasY).min().orElse(0);
        }
        for (int tries = 0; tries < 64; tries++) {
            boolean clash = false;
            for (Node o : g.nodes)
                if (o != n && !unplaced.contains(o) && Math.abs(o.canvasX - n.canvasX) < GraphEdits.COLUMN * .8f && Math.abs(o.canvasY - n.canvasY) < GraphEdits.ROW * .6f) { clash = true; break; }
            if (!clash) return;
            n.canvasX += GraphEdits.COLUMN;
        }
    }
}
