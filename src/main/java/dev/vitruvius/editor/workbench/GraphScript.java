package dev.vitruvius.editor.workbench;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import dev.vitruvius.editor.workbench.AssemblyGraph.*;

import java.util.*;

/**
 * Vitruvius graph script: a few lines of text that build or change a node setup on one graph level, as one step.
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
 * display hollow                   # show this node in the viewport
 * arrange                          # lay the level out
 * </pre>
 * {@code name = type key=value ...} makes a node; a bare {@code type key=value ...} makes one without a variable.
 * A value is a number, {@code true}/{@code false}, a vector {@code [x,y,z]}, any JSON in {@code [...]} or
 * {@code {...}}, a quoted string, or a bare word (block IDs, enum names). A value that names a variable, or
 * {@code @Name} / {@code @"Name with spaces"} / {@code @id} for a node already in the graph, wires that node into the
 * socket ({@code @Name#1} for a second output). {@code ref.count="../Rows/count"} sets a relative reference.
 * Keys are socket names or labels (their own value when unwired) or parameter names (see list_node_types).
 */
public final class GraphScript {
    /** What a script did: the variables it made (name to node ID) and a line per step. */
    public record Outcome(Map<String,String> variables, List<String> log, String display, boolean arrange) {}

    private final AssemblyGraph g;
    private final Map<String,Node> vars = new LinkedHashMap<>();
    private final List<String> log = new ArrayList<>();
    private final List<Node> made = new ArrayList<>();
    private String display;
    private boolean arrange;

    private GraphScript(AssemblyGraph g) { this.g = g; }

    /** Runs {@code script} on {@code g}; throws with the line number on the first error (the caller undoes the rest). */
    public static Outcome run(AssemblyGraph g, String script) {
        GraphScript s = new GraphScript(g);
        String[] lines = script.split("\r?\n");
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
        Set<Node> unplaced = Collections.newSetFromMap(new IdentityHashMap<>());
        unplaced.addAll(s.made);
        for (Node n : s.made) { unplaced.remove(n); GraphOps.place(g, n, unplaced); }
        Map<String,String> ids = new LinkedHashMap<>();
        s.vars.forEach((k, v) -> ids.put(k, v.id));
        return new Outcome(ids, s.log, s.display, s.arrange);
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
                String socket = GraphOps.wire(g, from.node, from.output, to.node, to.socket);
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
                GraphEdits.remove(g, doomed);
                vars.values().removeAll(doomed);
                made.removeAll(doomed);
                log.add("deleted " + doomed.stream().map(n -> n.name).toList());
            }
            case "output" -> {
                need(t, 2, "output <node>");
                if (t.get(1).contains("=") && !t.get(1).startsWith("@")) { assign(g.find(g.output), t.subList(1, t.size())); log.add("set the output"); return; }
                Port from = port(t.get(1));
                Node out = g.find(g.output);
                GraphOps.wire(g, from.node, from.output, out, "geometry");
                log.add("output <- " + from.node.name);
            }
            case "display", "show" -> {
                need(t, 2, "display <node>");
                display = node(t.get(1)).id;
            }
            case "arrange", "layout" -> arrange = true;
            default -> make(null, head, t.subList(1, t.size()));
        }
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
        Node n = GraphOps.add(g, op, name);
        made.add(n);
        if (var != null) vars.put(var, n);
        assign(n, rest);
        log.add("made " + n.name + " (" + op + ")" + (var == null ? "" : " as " + var));
    }

    /** "rowCount" and "row_count" become "Row count". */
    private static String pretty(String var) {
        String spaced = var.replaceAll("([a-z0-9])([A-Z])", "$1 $2").replace('_', ' ').trim().toLowerCase(Locale.ROOT);
        return spaced.isEmpty() ? var : Character.toUpperCase(spaced.charAt(0)) + spaced.substring(1);
    }

    private void assign(Node n, List<String> args) {
        for (String a : args) {
            int eq = a.indexOf('=');
            if (eq <= 0) throw new IllegalArgumentException("Expected key=value, got '" + a + "'");
            String key = a.substring(0, eq), raw = a.substring(eq + 1);
            if (raw.isEmpty()) throw new IllegalArgumentException("No value for " + key);
            Port source = GraphOps.socket(n, key) != null ? wireSource(raw) : null;
            if (source != null) {
                GraphOps.wire(g, source.node, source.output, n, key);
                continue;
            }
            GraphOps.set(g, n, key, value(raw));
        }
    }

    /** The node a value wires in: a variable, or {@code @node}; null for a plain value. */
    private Port wireSource(String raw) {
        if (raw.startsWith("@")) return port(raw);
        String base = raw.contains("#") ? raw.substring(0, raw.indexOf('#')) : raw;
        if (vars.containsKey(base)) return port(raw);
        return null;
    }

    private static JsonElement value(String raw) {
        if (raw.startsWith("\"")) return new JsonPrimitive(unquote(raw));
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
            int close = s.indexOf('"', 1);
            if (close < 0) throw new IllegalArgumentException("Unclosed quote in " + text);
            name = s.substring(1, close);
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
        if (s.startsWith(".")) socket = s.substring(1);
        else if (!s.isEmpty()) throw new IllegalArgumentException("Cannot read '" + text + "'");
        return new Port(at ? existing(name) : node(name), output, socket);
    }

    private Node node(String key) {
        if (key.startsWith("@") || key.startsWith("\"")) return port(key).node;
        Node n = vars.get(key);
        return n != null ? n : existing(key);
    }

    private Node existing(String key) {
        if (key.equalsIgnoreCase("output") || key.equalsIgnoreCase("assembly output")) {
            Node out = GraphOps.find(g, key);
            return out != null ? out : g.find(g.output);
        }
        return GraphOps.require(g, key);
    }

    // ------------------------------------------------------------------ text

    private static String unquote(String s) {
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) return s.substring(1, s.length() - 1).replace("\\\"", "\"");
        return s;
    }

    private static String stripComment(String line) {
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') quoted = !quoted;
            else if (c == '#' && !quoted && (i == 0 || Character.isWhitespace(line.charAt(i - 1)))) return line.substring(0, i);
        }
        return line;
    }

    /** Statements on one line separated by {@code ;} outside quotes and brackets. */
    private static List<String> splitStatements(String line) {
        List<String> out = new ArrayList<>();
        int depth = 0, start = 0;
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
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
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"' && (i == 0 || line.charAt(i - 1) != '\\')) quoted = !quoted;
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
