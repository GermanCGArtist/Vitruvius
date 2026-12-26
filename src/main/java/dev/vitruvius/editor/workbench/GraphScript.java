package dev.vitruvius.editor.workbench;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import dev.vitruvius.editor.workbench.AssemblyGraph.*;

import java.util.*;

/**
 * Vitruvius graph script: a few lines of text that build or change a node setup (including nested subnets),
 * or dump an existing graph back to text.
 * <pre>
 * # a row of four hollow towers
 * tower = shape shape=cylinder size=[7,12,7] block=minecraft:stone_bricks
 * hollow = shell geometry=tower
 * row = array geometry=hollow step=[10,0,0] count=4
 * output row                       # wire into the level's Assembly Output
 * set row count=6                  # change a node made earlier or one already in the graph
 * connect row -> @"Old node".geometry
 * disconnect @Output.geometry
 * delete @"Shape Generator"
 * enter my_group                   # enter an assembly or repeat subnet
 * leave                            # return to parent graph
 * display hollow                   # show this node in the viewport
 * arrange                          # lay the level out
 * </pre>
 */
public final class GraphScript {
    /** What a script did: the variables it made (name to node ID) and a line per step. */
    public record Outcome(Map<String,String> variables, List<String> log, String display, boolean arrange) {}

    private static final Set<String> RESERVED = Set.of(
            "set", "connect", "wire", "disconnect", "unwire", "delete", "remove",
            "output", "display", "show", "arrange", "layout", "code",
            "enter", "leave", "up", "clear_subnet", "loop_index"
    );

    private static final class Scope {
        final AssemblyGraph graph;
        final Node owner; // null at root
        final Map<String,Node> vars = new LinkedHashMap<>();
        final List<Node> made = new ArrayList<>();
        Scope(AssemblyGraph graph, Node owner) { this.graph = graph; this.owner = owner; }
    }

    private final Deque<Scope> stack = new ArrayDeque<>();
    private final List<String> log = new ArrayList<>();
    private String display;
    private boolean arrange;

    private GraphScript(AssemblyGraph g) { stack.push(new Scope(g, null)); }

    private Scope cur() { return stack.peek(); }
    private AssemblyGraph g() { return cur().graph; }
    private Map<String,Node> vars() { return cur().vars; }
    private List<Node> made() { return cur().made; }

    /** Runs {@code script} on {@code g}; throws with the line number on the first error (the caller undoes the rest). */
    public static Outcome run(AssemblyGraph g, String script) {
        GraphScript s = new GraphScript(g);
        String[] lines = script.split("\r?\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = stripComment(lines[i]).trim();
            if (line.isEmpty()) continue;
            if (line.matches("(?i)code\\s+.+<<<")) {
                int from = i;
                StringBuilder code = new StringBuilder();
                for (i++; i < lines.length && !lines[i].trim().equals(">>>"); i++) code.append(lines[i]).append('\n');
                if (i >= lines.length) throw new IllegalArgumentException("Line " + (from + 1) + ": code block is missing its closing >>>");
                try { s.setCode(line.substring(4, line.length() - 3).trim(), code.toString()); }
                catch (IllegalArgumentException e) { throw new IllegalArgumentException("Line " + (from + 1) + " (" + line + "): " + e.getMessage(), e); }
                continue;
            }
            try {
                for (String statement : splitStatements(line)) if (!statement.isBlank()) s.statement(statement.trim());
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Line " + (i + 1) + " (" + line + "): " + e.getMessage(), e);
            }
        }
        while (s.stack.size() > 1) s.placeScope(s.stack.pop());
        Scope root = s.stack.peek();
        s.placeScope(root);
        Map<String,String> ids = new LinkedHashMap<>();
        root.vars.forEach((k, v) -> ids.put(k, v.id));
        return new Outcome(ids, s.log, s.display, s.arrange);
    }

    private void placeScope(Scope scope) {
        Set<Node> unplaced = Collections.newSetFromMap(new IdentityHashMap<>());
        unplaced.addAll(scope.made);
        for (Node n : scope.made) { unplaced.remove(n); GraphOps.place(scope.graph, n, unplaced); }
    }

    /** {@code code <node> <<<} block: sets the node's script (a Python node's code). */
    private void setCode(String key, String code) {
        Node n = node(unquote(key));
        n.code = code;
        log.add("code " + n.name);
    }

    private void statement(String line) {
        List<String> t = tokens(line);
        if (t.isEmpty()) return;
        String head = t.getFirst();
        if (t.size() >= 3 && t.get(1).equals("=")) { make(head, t.get(2), t.subList(3, t.size())); return; }
        switch (head.toLowerCase(Locale.ROOT)) {
            case "set" -> {
                need(t, 2, "set <node> key=value ...");
                Node n = node(t.get(1));
                assign(n, t.subList(2, t.size()));
                log.add("set " + n.name);
            }
            case "connect", "wire" -> {
                int arrow = t.indexOf("->");
                if (arrow != 2 || t.size() != 4) throw new IllegalArgumentException("Write: connect <from>[#output] -> <to>[.socket]");
                Port from = port(t.get(1)), to = port(t.get(3));
                String socket = GraphOps.wire(g(), from.node, from.output, to.node, to.socket);
                log.add("wired " + from.node.name + " -> " + to.node.name + "." + socket);
            }
            case "disconnect", "unwire" -> {
                need(t, 2, "disconnect <node>.<socket>");
                Port to = port(t.get(1));
                if (to.socket == null) { to.node.inputs.clear(); log.add("disconnected every input of " + to.node.name); }
                else {
                    String key = GraphOps.socket(to.node, to.socket);
                    if (key == null || to.node.inputs.remove(key) == null) throw new IllegalArgumentException(to.node.name + "." + to.socket + " has no wire");
                    log.add("disconnected " + to.node.name + "." + key);
                }
            }
            case "delete", "remove" -> {
                need(t, 2, "delete <node> ...");
                List<Node> doomed = new ArrayList<>();
                for (String key : t.subList(1, t.size())) {
                    Node n = node(key);
                    if (n.op == Op.OUTPUT) throw new IllegalArgumentException("The Assembly Output cannot be deleted");
                    doomed.add(n);
                }
                GraphEdits.remove(g(), doomed);
                vars().values().removeAll(doomed);
                made().removeAll(doomed);
                log.add("deleted " + doomed.stream().map(n -> n.name).toList());
            }
            case "output" -> {
                need(t, 2, "output <node>");
                if (t.get(1).contains("=") && !t.get(1).startsWith("@")) { assign(g().find(g().output), t.subList(1, t.size())); log.add("set the output"); return; }
                Port from = port(t.get(1));
                Node out = g().find(g().output);
                GraphOps.wire(g(), from.node, from.output, out, "geometry");
                log.add("output <- " + from.node.name);
            }
            case "display", "show" -> {
                need(t, 2, "display <node>");
                display = node(t.get(1)).id;
            }
            case "arrange", "layout" -> arrange = true;
            case "enter" -> {
                need(t, 2, "enter <group> [fresh]");
                Node group = node(t.get(1));
                if (group.assembly == null) throw new IllegalArgumentException(group.name + " is not an assembly or repeat node");
                boolean fresh = t.size() >= 3 && t.get(2).equalsIgnoreCase("fresh");
                if (fresh) clearSubnet(group);
                stack.push(new Scope(group.assembly, group));
                log.add("entered " + group.name);
            }
            case "clear_subnet" -> {
                if (cur().owner == null) throw new IllegalArgumentException("clear_subnet only runs inside an entered subnet");
                clearSubnet(cur().owner);
                vars().clear();
                made().clear();
                log.add("cleared " + cur().owner.name);
            }
            case "loop_index" -> {
                need(t, 2, "loop_index <number_input>");
                if (cur().owner == null || cur().owner.op != Op.REPEAT) throw new IllegalArgumentException("loop_index only runs inside a Repeat subnet");
                Node idx = node(t.get(1));
                if (idx.op != Op.NUMBER_INPUT) throw new IllegalArgumentException(idx.name + " is not a NUMBER_INPUT");
                cur().owner.loopIndex = idx.id;
                log.add("loop_index <- " + idx.name);
            }
            case "leave", "up" -> {
                if (stack.size() <= 1) throw new IllegalArgumentException("Already at top level");
                Scope popped = stack.pop();
                placeScope(popped);
                log.add("left " + popped.owner.name);
            }
            default -> make(null, head, t.subList(1, t.size()));
        }
    }

    private static void clearSubnet(Node group) {
        AssemblyGraph sub = group.assembly;
        sub.nodes.removeIf(n -> n.op != Op.OUTPUT);
        sub.boxes.clear();
        Node out = sub.find(sub.output);
        out.inputs.clear();
        group.loopIndex = null;
    }

    private static void need(List<String> t, int n, String usage) {
        if (t.size() < n) throw new IllegalArgumentException("Write: " + usage);
    }

    private void make(String var, String type, List<String> args) {
        if (var != null && !var.matches("[A-Za-z_][A-Za-z0-9_]*")) throw new IllegalArgumentException("Bad variable name '" + var + "'");
        Op op = GraphOps.op(type);
        String name = null;
        List<String> rest = new ArrayList<>();
        for (String a : args) {
            if (a.startsWith("name=")) name = unquote(a.substring(5));
            else rest.add(a);
        }
        if (name == null && var != null) name = pretty(var);
        Node n = GraphOps.add(g(), op, name);
        made().add(n);
        if (var != null) vars().put(var, n);
        assign(n, rest);
        log.add("made " + n.name + " (" + op + ")" + (var == null ? "" : " as " + var));
    }

    /** "rowCount" and "row_count" become "Row count". */
    private static String pretty(String var) {
        String spaced = var.replaceAll("([a-z0-9])([A-Z])", "$1 $2").replace('_', ' ').trim().toLowerCase(Locale.ROOT);
        return spaced.isEmpty() ? var : Character.toUpperCase(spaced.charAt(0)) + spaced.substring(1);
    }

    private void assign(Node n, List<String> args) {
        List<String> positional = new ArrayList<>();
        List<String> later = new ArrayList<>();
        for (String a : args) {
            int eq = topLevelEquals(a);
            if (eq <= 0) {
                if (n.op == Op.MERGE && eq < 0) { positional.add(a); continue; }
                throw new IllegalArgumentException("Expected key=value, got '" + a + "'");
            }
            String key = unquote(a.substring(0, eq)), raw = a.substring(eq + 1);
            if (raw.isEmpty()) throw new IllegalArgumentException("No value for " + key);
            if (isModeParam(key)) {
                GraphOps.set(g(), n, key, value(raw));
            } else {
                later.add(a);
            }
        }
        String inputsList = null;
        for (String a : later) {
            int eq = topLevelEquals(a);
            String key = unquote(a.substring(0, eq)), raw = a.substring(eq + 1);
            if (n.op == Op.MERGE && key.equals("inputs")) {
                if (!positional.isEmpty()) throw new IllegalArgumentException("Cannot mix positional merge inputs with inputs=[...]");
                inputsList = raw;
                continue;
            }
            if (!positional.isEmpty() && MergeInputs.parseIndex(key) >= 0) {
                throw new IllegalArgumentException("Cannot mix positional merge inputs with " + key + "=...");
            }
            Port source = GraphOps.socket(n, key) != null ? wireSource(raw) : null;
            if (source != null) {
                GraphOps.wire(g(), source.node, source.output, n, key);
                continue;
            }
            GraphOps.set(g(), n, key, value(raw));
        }
        if (inputsList != null) {
            wireMergeList(n, parseInputList(inputsList));
        } else if (!positional.isEmpty()) {
            wireMergeList(n, positional);
        }
    }

    private void wireMergeList(Node n, List<String> items) {
        if (items.size() > AssemblyGraph.MAX_MERGE_INPUTS) {
            throw new IllegalArgumentException(n.name + " supports at most " + AssemblyGraph.MAX_MERGE_INPUTS + " inputs");
        }
        List<Port> resolved = new ArrayList<>(items.size());
        for (String item : items) resolved.add(mergePort(item));
        MergeInputs.clearGeometryWires(n);
        n.mergeInputs = Math.clamp(Math.max(n.mergeInputs, Math.max(2, resolved.size())), 2, AssemblyGraph.MAX_MERGE_INPUTS);
        for (int i = 0; i < resolved.size(); i++) {
            Port src = resolved.get(i);
            GraphOps.wire(g(), src.node, src.output, n, MergeInputs.key(i));
        }
    }

    private Port mergePort(String raw) {
        String s = raw.trim();
        if (s.startsWith("\"") && s.endsWith("\"") && s.length() >= 2) {
            String unquoted = unquote(s);
            Node varNode = vars().get(unquoted);
            if (varNode != null) return new Port(varNode, 0, null);
        }
        return port(s);
    }

    private static List<String> parseInputList(String raw) {
        String s = raw.trim();
        if (!s.startsWith("[") || !s.endsWith("]")) {
            throw new IllegalArgumentException("inputs must be a list [a, b, ...], got " + raw);
        }
        String body = s.substring(1, s.length() - 1).trim();
        if (body.isEmpty()) throw new IllegalArgumentException("inputs list cannot be empty");
        List<String> items = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false, esc = false;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (esc) { esc = false; cur.append(c); continue; }
            if (c == '\\' && quoted) { esc = true; cur.append(c); continue; }
            if (c == '"') quoted = !quoted;
            if (!quoted && c == ',') {
                String item = cur.toString().trim();
                if (item.isEmpty()) throw new IllegalArgumentException("Empty entry in inputs=" + raw);
                items.add(item);
                cur.setLength(0);
                continue;
            }
            cur.append(c);
        }
        String last = cur.toString().trim();
        if (last.isEmpty()) throw new IllegalArgumentException("Empty entry in inputs=" + raw);
        items.add(last);
        return items;
    }

    private static int topLevelEquals(String s) {
        int depth = 0;
        boolean quoted = false, esc = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (esc) { esc = false; continue; }
            if (c == '\\' && quoted) { esc = true; continue; }
            if (c == '"') quoted = !quoted;
            else if (!quoted && (c == '[' || c == '{')) depth++;
            else if (!quoted && (c == ']' || c == '}')) depth--;
            else if (!quoted && depth == 0 && c == '=') return i;
        }
        return -1;
    }

    private static boolean isModeParam(String key) {
        return switch (key) {
            case "math", "vectorMath", "vectorMeasure", "fieldCombine", "clipMode", "symmetryMode",
                    "switchType", "switchInputs", "mergeInputs", "shape", "handle.kind", "guide.kind", "check.kind" -> true;
            default -> false;
        };
    }

    /** The node a value wires in: a variable, or {@code @node}; null for a plain value. */
    private Port wireSource(String raw) {
        if (raw.startsWith("@")) return port(raw);
        String base = raw.contains("#") ? raw.substring(0, raw.indexOf('#')) : raw;
        if (vars().containsKey(base)) return port(raw);
        return null;
    }

    private static JsonElement value(String raw) {
        if (raw.startsWith("\"")) return new JsonPrimitive(unquote(raw));
        if (raw.equals("null")) return com.google.gson.JsonNull.INSTANCE;
        if (raw.startsWith("[") || raw.startsWith("{")) {
            try { return JsonParser.parseString(raw); }
            catch (RuntimeException e) { throw new IllegalArgumentException("Bad JSON value " + raw); }
        }
        if (raw.equals("true") || raw.equals("false")) return new JsonPrimitive(Boolean.parseBoolean(raw));
        try { return new JsonPrimitive(Double.parseDouble(raw)); } catch (NumberFormatException ignored) {}
        return new JsonPrimitive(raw);
    }

    private record Port(Node node, int output, String socket) {}

    /** {@code var}, {@code @Name}, {@code @"Name"}, with {@code #n} (output) or {@code .socket}. */
    private Port port(String text) {
        String s = text;
        String socket = null;
        int output = 0;
        boolean at = s.startsWith("@");
        if (at) s = s.substring(1);
        String name;
        if (s.startsWith("\"")) {
            int close = findClosingQuote(s, 0);
            if (close < 0) throw new IllegalArgumentException("Unclosed quote in " + text);
            name = unquote(s.substring(0, close + 1));
            s = s.substring(close + 1);
        } else {
            int cut = s.length();
            for (int i = 0; i < s.length(); i++) if (s.charAt(i) == '.' || s.charAt(i) == '#') { cut = i; break; }
            name = s.substring(0, cut);
            s = s.substring(cut);
        }
        if (s.startsWith("#")) {
            int end = s.indexOf('.') < 0 ? s.length() : s.indexOf('.');
            try { output = Integer.parseInt(s.substring(1, end)); }
            catch (NumberFormatException e) { throw new IllegalArgumentException("Bad output number in " + text); }
            s = s.substring(end);
        }
        if (s.startsWith(".")) socket = unquote(s.substring(1));
        else if (!s.isEmpty()) throw new IllegalArgumentException("Cannot read '" + text + "'");
        return new Port(at ? existing(name) : node(name), output, socket);
    }

    private Node node(String key) {
        if (key.startsWith("@") || key.startsWith("\"")) return port(key).node;
        Node n = vars().get(key);
        return n != null ? n : existing(key);
    }

    private Node existing(String key) {
        if (key.equalsIgnoreCase("output") || key.equalsIgnoreCase("assembly output")) {
            Node out = GraphOps.find(g(), key);
            return out != null ? out : g().find(g().output);
        }
        return GraphOps.require(g(), key);
    }

    // ------------------------------------------------------------------ dumping (AssemblyGraph -> GraphScript)

    /** Serializes {@code g} (including nested subnets and Python blocks) into a runnable GraphScript. */
    public static String dump(AssemblyGraph g) { return dump(g, null); }

    /** Serializes {@code g} into a runnable GraphScript, emitting {@code display <var>} when {@code displayId} is set. */
    public static String dump(AssemblyGraph g, String displayId) {
        StringBuilder out = new StringBuilder();
        List<AssemblyGraph> levels = new ArrayList<>();
        levels.add(g);
        dumpLevel(g, levels, displayId, "", out, null);
        return out.toString();
    }

    private static void dumpLevel(AssemblyGraph g, List<AssemblyGraph> levels, String displayId, String indent, StringBuilder out, Node owner) {
        List<Node> ordered = topoOrder(g);
        Map<String,String> varById = new LinkedHashMap<>();
        Set<String> usedVars = new HashSet<>(RESERVED);
        for (Node n : ordered) {
            String base = toVarName(n.name, n.op);
            String var = base;
            int k = 2;
            while (!usedVars.add(var)) var = base + "_" + k++;
            varById.put(n.id, var);
        }

        Set<String> emittedIds = new HashSet<>();
        List<String> deferred = new ArrayList<>();
        for (Node n : ordered) {
            String var = varById.get(n.id);
            out.append(indent).append(var).append(" = ").append(n.op.name().toLowerCase(Locale.ROOT));
            if (!pretty(var).equals(n.name)) out.append(" name=").append(quote(n.name));

            Set<String> coveredFields = new HashSet<>();
            List<String> bodyAssigns = new ArrayList<>();

            StringBuilder afterCode = new StringBuilder();
            if (n.assembly == null) {
                for (String s : n.sockets()) {
                    // a script's own controls are sockets only once its code is there
                    if (n.op == Op.PYTHON && !Op.PYTHON.sockets.contains(s)) {
                        String from = n.inputs.get(s), source = from == null ? null : varById.get(AssemblyGraph.sourceId(from));
                        if (source != null) {
                            String ref = source + (AssemblyGraph.sourceIndex(from) > 0 ? "#" + AssemblyGraph.sourceIndex(from) : "");
                            if (emittedIds.contains(AssemblyGraph.sourceId(from))) afterCode.append(' ').append(s).append('=').append(ref);
                            else deferred.add(indent + "connect " + ref + " -> " + var + "." + s);
                        } else if (n.refs.containsKey(s)) afterCode.append(" ref.").append(s).append('=').append(quote(namedRef(levels, n.refs.get(s))));
                        continue;
                    }
                    String wire = n.inputs.get(s);
                    if (wire != null) {
                        String srcId = AssemblyGraph.sourceId(wire);
                        String srcVar = varById.get(srcId);
                        if (srcVar != null) {
                            String ref = srcVar + (AssemblyGraph.sourceIndex(wire) > 0 ? "#" + AssemblyGraph.sourceIndex(wire) : "");
                            if (emittedIds.contains(srcId)) out.append(' ').append(s).append('=').append(ref);
                            else deferred.add(indent + "connect " + ref + " -> " + var + "." + s);
                            String f = socketField(n, s);
                            if (f != null && !half(n, s)) coveredFields.add(f);
                        }
                    } else if (n.refs.containsKey(s)) {
                        out.append(" ref.").append(s).append('=').append(quote(namedRef(levels, n.refs.get(s))));
                        String f = socketField(n, s);
                        if (f != null && !half(n, s)) coveredFields.add(f);
                    }
                }
            }
            for (var ref : n.refs.entrySet()) {
                if (n.assembly == null && n.sockets().contains(ref.getKey())) continue;
                String shown = namedRef(levels, ref.getValue());
                if (n.assembly != null && n.bodySocket(ref.getKey())) {
                    bodyAssigns.add("ref." + socketKeyOrName(n, ref.getKey()) + "=" + quote(shown));
                } else {
                    out.append(" ref.").append(ref.getKey()).append('=').append(quote(shown));
                    if (NodeRefs.VALUE.equals(ref.getKey())) coveredFields.add(valueField(n));
                }
            }

            JsonObject changed = GraphOps.changedParams(n);
            if (n.handle != null && changed.has("handle.binds")) {
                // names instead of IDs, which the script's new nodes will not have
                List<Handle.Binding> named = n.handle.binds.stream().map(b -> new Handle.Binding(b.channel(), NodeRefs.named(levels, b.path()), b.mapping())).toList();
                Set<String> channels = new HashSet<>();
                if (named.stream().allMatch(b -> channels.add(b.channel()) && b.mapping().equals(HandleMapping.DIRECT))) {
                    changed.remove("handle.binds");
                    for (var b : named) out.append(b.channel().equals("value") ? " bind=" : " bind." + b.channel() + "=").append(quote(b.path()));
                } else changed.add("handle.binds", AssemblyGraph.JSON.toJsonTree(named));
            }
            for (var e : changed.entrySet()) {
                String field = e.getKey();
                if (field.equals("code") && n.op == Op.PYTHON) continue;
                if (coveredFields.contains(field)) continue;
                String paramKey = friendlyKey(n, field);
                out.append(' ').append(paramKey).append('=').append(formatValue(e.getValue()));
            }
            out.append('\n');

            if (n.op == Op.PYTHON) {
                out.append(indent).append("code ").append(var).append(" <<<\n");
                String code = n.code == null ? "" : n.code.replace("\r", "");
                if (!code.isEmpty()) {
                    out.append(code);
                    if (!code.endsWith("\n")) out.append('\n');
                }
                out.append(indent).append(">>>\n");
                if (!afterCode.isEmpty()) out.append(indent).append("set ").append(var).append(afterCode).append('\n');
            }

            if (n.assembly != null) {
                out.append(indent).append("enter ").append(var).append(" fresh\n");
                levels.add(n.assembly);
                dumpLevel(n.assembly, levels, null, indent + "  ", out, n);
                levels.removeLast();
                out.append(indent).append("leave\n");
                for (String s : n.sockets()) {
                    String wire = n.inputs.get(s);
                    String key = socketKeyOrName(n, s);
                    if (wire != null) {
                        String srcId = AssemblyGraph.sourceId(wire);
                        String srcVar = varById.get(srcId);
                        if (srcVar != null) {
                            String ref = srcVar + (AssemblyGraph.sourceIndex(wire) > 0 ? "#" + AssemblyGraph.sourceIndex(wire) : "");
                            if (emittedIds.contains(srcId)) bodyAssigns.add(key + "=" + ref);
                            else deferred.add(indent + "connect " + ref + " -> " + var + "." + key);
                        }
                    } else if (!n.refs.containsKey(s) && n.bodySocket(s)) {
                        Node port = n.assembly.find(s);
                        if (port.type() == Type.NUMBER && port.value != new Node(port.op, "").value)
                            bodyAssigns.add(key + "=" + formatNumber(port.value));
                        else if (port.type() == Type.VECTOR && !port.vector.equals(Vec3d.ZERO))
                            bodyAssigns.add(key + "=" + formatVec(port.vector));
                        else if (port.type() == Type.BLOCK_STATE && !Objects.equals(port.block, new Node(port.op, "").block))
                            bodyAssigns.add(key + "=" + formatString(port.block));
                    }
                }
                if (!bodyAssigns.isEmpty()) {
                    out.append(indent).append("set ").append(var);
                    for (String a : bodyAssigns) out.append(' ').append(a);
                    out.append('\n');
                }
            }
            emittedIds.add(n.id);
        }
        for (String line : deferred) out.append(line).append('\n');
        if (owner != null && owner.op == Op.REPEAT && owner.loopIndex != null && varById.containsKey(owner.loopIndex)) {
            out.append(indent).append("loop_index ").append(varById.get(owner.loopIndex)).append('\n');
        }
        Node outputNode = g.output == null ? null : g.nodes.stream().filter(x -> x.id.equals(g.output)).findFirst().orElse(null);
        if (outputNode != null) {
            String outWire = outputNode.inputs.get("geometry");
            if (outWire != null) {
                String srcVar = varById.get(AssemblyGraph.sourceId(outWire));
                if (srcVar != null) out.append(indent).append("output ").append(srcVar).append('\n');
            }
        }
        if (displayId != null && !displayId.equals(g.output) && varById.containsKey(displayId)) {
            out.append(indent).append("display ").append(varById.get(displayId)).append('\n');
        }
        for (NetworkBox b : g.boxes) {
            out.append(indent).append("# ").append(b.note != null ? "note: " + b.note.replace('\n', ' ') : "box: " + b.title).append('\n');
        }
    }

    private static List<Node> topoOrder(AssemblyGraph g) {
        List<Node> nonOut = new ArrayList<>();
        for (Node n : g.nodes) if (n.op != Op.OUTPUT) nonOut.add(n);
        nonOut.sort(Comparator.comparingDouble((Node n) -> n.canvasY)
                .thenComparingDouble(n -> n.canvasX)
                .thenComparing(n -> n.name)
                .thenComparing(n -> n.id));
        Map<String,Node> byId = new LinkedHashMap<>();
        for (Node n : nonOut) byId.put(n.id, n);
        List<Node> result = new ArrayList<>(nonOut.size());
        Set<String> visited = new HashSet<>(), active = new HashSet<>();
        for (Node n : nonOut) visitTopo(n, byId, visited, active, result);
        return result;
    }

    private static void visitTopo(Node n, Map<String,Node> byId, Set<String> visited, Set<String> active, List<Node> out) {
        if (!visited.add(n.id)) return;
        active.add(n.id);
        for (String wire : n.inputs.values()) {
            Node dep = byId.get(AssemblyGraph.sourceId(wire));
            if (dep != null && !active.contains(dep.id)) visitTopo(dep, byId, visited, active, out);
        }
        active.remove(n.id);
        out.add(n);
    }

    private static String toVarName(String name, Op op) {
        String raw = (name == null || name.isBlank() ? op.name() : name).toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
        if (raw.isEmpty() || Character.isDigit(raw.charAt(0))) raw = "n_" + raw;
        if (RESERVED.contains(raw)) raw = raw + "_node";
        return raw;
    }

    private static String namedRef(List<AssemblyGraph> levels, String ref) {
        if (ref == null) return "";
        if (!NodeRefs.isExpression(ref)) return NodeRefs.named(levels, ref);
        try {
            String expr = NodeRefs.rewritePaths(NodeRefs.expressionText(ref), p -> NodeRefs.named(levels, p));
            return expr == null ? ref : NodeRefs.EXPRESSION + expr;
        } catch (IllegalArgumentException e) {
            return ref;
        }
    }

    private static String socketKeyOrName(Node n, String socket) {
        if (!n.bodySocket(socket)) return socket;
        String label = n.assembly.find(socket).name;
        if (label == null || label.isBlank()) return socket;
        return formatString(label);
    }

    private static String valueField(Node n) {
        return switch (n.op) {
            case VECTOR_INPUT -> "vector";
            case BLOCK_STATE, BLOCK_STATE_INPUT -> "block";
            default -> "value";
        };
    }

    /** A component of a vector whose other components still use the node's own values. */
    private static boolean half(Node n, String socket) {
        return List.of("x", "y", "z").contains(socket) && !List.of("x", "y", "z").stream().allMatch(c -> n.inputs.containsKey(c) || n.refs.containsKey(c));
    }
    private static String socketField(Node n, String socket) {
        return switch (n.inputType(socket)) {
            case NUMBER -> switch (socket) {
                case "count", "seed", "turns", "turnsX", "turnsZ", "thickness", "param1", "param2", "axis", "octaves", "roughness" -> socket;
                case "steps" -> "stairSteps";
                case "width" -> "stairWidth";
                case "a" -> n.op == Op.MATH || n.op == Op.PYTHON ? "mathA" : null;
                case "min", "along", "low" -> "mathA";
                case "c", "high", "show", "condition" -> "mathC";
                case "scale" -> "noiseScale";
                case "x", "y", "z" -> "vector";
                default -> "value";
            };
            case VECTOR -> switch (socket) {
                case "other", "direction", "end", "heading" -> "otherVector";
                case "third" -> "thirdVector";
                case "pivot" -> "pivot";
                default -> "vector";
            };
            case BLOCK_STATE -> socket.equals("fill") ? "fill" : "block";
            default -> null;
        };
    }

    private static String friendlyKey(Node n, String field) {
        return switch (n.op) {
            case ARRAY -> field.equals("vector") ? "step" : field;
            case TRANSFORM -> field.equals("vector") ? "offset" : field;
            case SHAPE -> field.equals("vector") ? "size" : field;
            case CLIP -> field.equals("vector") ? "center" : field.equals("otherVector") ? "direction" : field.equals("value") ? "distance" : field;
            case CURVE_LINE -> field.equals("vector") ? "start" : field.equals("otherVector") ? "end" : field;
            case CURVE_CIRCLE -> field.equals("vector") ? "center" : field.equals("value") ? "radius" : field;
            case GUIDE, HANDLE -> switch (field) { case "vector" -> "position"; case "otherVector" -> n.op == Op.GUIDE ? "end" : "heading";
                case "value" -> "radius"; case "mathC" -> "show"; default -> field; };
            case VALIDATE -> switch (field) { case "vector" -> "position"; case "otherVector" -> "end"; case "value" -> "minimum"; case "mathC" -> "condition"; default -> field; };
            case CURVE_SAMPLE, CURVE_TRIM -> field.equals("value") ? "distance" : field.equals("mathA") ? "along" : field;
            case CURVE_POINTS, CURVE_INSTANCE -> field.equals("value") ? "spacing" : field.equals("mathA") ? "along" : field;
            case NOISE -> field.equals("vector") ? "offset" : field.equals("noiseScale") ? "scale" : field;
            case MATH -> field.equals("mathA") ? "a" : field.equals("value") ? "b" : field.equals("mathC") ? "c" : field;
            case PYTHON -> field.equals("mathA") ? "a" : field.equals("value") ? "b" : field.equals("mathC") ? "c" : field;
            case RANDOM -> field.equals("mathA") ? "min" : field.equals("value") ? "max" : field;
            case SHELL, GROUP, REPLACE -> field.equals("value") ? "percent" : field;
            case FILTER_POINTS -> field.equals("value") ? "threshold" : field;
            case FIELD_REMAP -> field.equals("mathA") ? "low" : field.equals("mathC") ? "high" : field;
            case FIELD_MATH -> field.equals("value") ? "factor" : field;
            case MASK -> field.equals("value") ? "clearance" : field;
            case STAIR_FLIGHT -> field.equals("stairSteps") ? "steps" : field.equals("stairWidth") ? "width" : field;
            default -> field;
        };
    }

    private static String formatValue(JsonElement el) {
        if (el.isJsonPrimitive()) {
            JsonPrimitive p = el.getAsJsonPrimitive();
            if (p.isBoolean()) return Boolean.toString(p.getAsBoolean());
            if (p.isNumber()) return formatNumber(p.getAsDouble());
            return formatString(p.getAsString());
        }
        return el.toString();
    }

    private static String formatNumber(double d) {
        if (d == Math.rint(d) && Math.abs(d) < 1e15) return Long.toString((long) d);
        return Double.toString(d);
    }

    private static String formatVec(Vec3d v) {
        return "[" + formatNumber(v.x()) + "," + formatNumber(v.y()) + "," + formatNumber(v.z()) + "]";
    }

    private static String formatString(String s) {
        if (s.isEmpty()) return "\"\"";
        boolean bare = !s.equals("true") && !s.equals("false");
        if (bare) {
            try { Double.parseDouble(s); bare = false; } catch (NumberFormatException ignored) {}
        }
        if (bare) {
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (Character.isWhitespace(c) || c == '"' || c == '\\' || c == ';' || c == '#') {
                    bare = false; break;
                }
            }
        }
        return bare ? s : quote(s);
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }

    // ------------------------------------------------------------------ text

    private static int findClosingQuote(String s, int openIdx) {
        boolean esc = false;
        for (int i = openIdx + 1; i < s.length(); i++) {
            char c = s.charAt(i);
            if (esc) { esc = false; continue; }
            if (c == '\\') { esc = true; continue; }
            if (c == '"') return i;
        }
        return -1;
    }

    private static String unquote(String s) {
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            StringBuilder sb = new StringBuilder(s.length() - 2);
            for (int i = 1; i < s.length() - 1; i++) {
                char c = s.charAt(i);
                if (c == '\\' && i + 1 < s.length() - 1) {
                    char next = s.charAt(++i);
                    sb.append(switch (next) { case 'n' -> '\n'; case 't' -> '\t'; default -> next; });
                } else sb.append(c);
            }
            return sb.toString();
        }
        return s;
    }

    private static String stripComment(String line) {
        boolean quoted = false, esc = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (esc) { esc = false; continue; }
            if (c == '\\' && quoted) { esc = true; continue; }
            if (c == '"') quoted = !quoted;
            else if (c == '#' && !quoted && (i == 0 || Character.isWhitespace(line.charAt(i - 1)))) return line.substring(0, i);
        }
        return line;
    }

    /** Statements on one line separated by {@code ;} outside quotes and brackets. */
    private static List<String> splitStatements(String line) {
        List<String> out = new ArrayList<>();
        int depth = 0, start = 0;
        boolean quoted = false, esc = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (esc) { esc = false; continue; }
            if (c == '\\' && quoted) { esc = true; continue; }
            if (c == '"') quoted = !quoted;
            else if (!quoted && (c == '[' || c == '{')) depth++;
            else if (!quoted && (c == ']' || c == '}')) depth--;
            else if (!quoted && depth == 0 && c == ';') { out.add(line.substring(start, i)); start = i + 1; }
        }
        out.add(line.substring(start));
        return out;
    }

    /** Words separated by spaces; quotes and brackets keep their spaces; "=" alone and "->" are their own tokens. */
    static List<String> tokens(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int depth = 0;
        boolean quoted = false, esc = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (esc) { esc = false; cur.append(c); continue; }
            if (c == '\\' && quoted) { esc = true; cur.append(c); continue; }
            if (c == '"') quoted = !quoted;
            if (!quoted && (c == '[' || c == '{')) depth++;
            if (!quoted && (c == ']' || c == '}')) depth--;
            if (!quoted && depth == 0 && Character.isWhitespace(c)) {
                if (!cur.isEmpty()) { out.add(cur.toString()); cur.setLength(0); }
                continue;
            }
            cur.append(c);
        }
        if (quoted) throw new IllegalArgumentException("Unclosed quote");
        if (depth != 0) throw new IllegalArgumentException("Unbalanced brackets");
        if (!cur.isEmpty()) out.add(cur.toString());
        // "a=shape" written without spaces around the variable's "="
        if (out.size() >= 1 && !out.getFirst().contains("[") && out.getFirst().matches("[A-Za-z_][A-Za-z0-9_]*=[A-Za-z_].*")
                && (out.size() == 1 || out.get(1).contains("="))) {
            String first = out.removeFirst();
            int eq = first.indexOf('=');
            String type = first.substring(eq + 1);
            if (!type.contains("=")) {
                try {
                    GraphOps.op(type);
                    out.addAll(0, List.of(first.substring(0, eq), "=", type));
                    return out;
                } catch (IllegalArgumentException notAType) { /* a key=value */ }
            }
            out.addFirst(first);
        }
        return out;
    }
}
