package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.workbench.AssemblyGraph.*;
import java.util.*;

/**
 * Houdini-style relative parameter references ({@code ch("../node/parm")}). A reference path is a list of steps separated
 * by {@code /}: {@code ..} climbs to the assembly that holds the current one, a node step enters that node (an assembly
 * when more steps follow), and the last step names the parameter. Node steps are node IDs, so renaming a node keeps its
 * references; a step that is no ID is looked up by name, so hand-typed paths such as {@code ../Rows/count} work as well.
 */
public final class NodeRefs {
    private NodeRefs() {}

    /** The node's own value (a Value, Combine XYZ-free constant, block state or assembly input), as opposed to a socket. */
    public static final String VALUE = "value";
    private static final Set<Op> VALUE_OPS = EnumSet.of(Op.NUMBER, Op.NUMBER_INPUT, Op.VECTOR_INPUT,
            Op.BLOCK_STATE, Op.BLOCK_STATE_INPUT);

    public static boolean referenceable(Type type) {
        return type == Type.NUMBER || type == Type.VECTOR || type == Type.BLOCK_STATE;
    }

    /** The parameters of a node that can hold or be the target of a reference. */
    public static List<String> params(Node n) {
        List<String> out = new ArrayList<>();
        if (VALUE_OPS.contains(n.op)) out.add(VALUE);
        for (String socket : n.sockets()) if (referenceable(n.inputType(socket))) out.add(socket);
        return out;
    }

    public static boolean hasValue(Node n) { return VALUE_OPS.contains(n.op); }

    public static Type paramType(Node n, String key) {
        return VALUE.equals(key) && hasValue(n) ? n.type() : n.inputType(key);
    }

    public static String label(Node n, String key) {
        return VALUE.equals(key) && hasValue(n) ? "Value" : n.socketLabel(key);
    }

    /** The path from a node in the {@code from} scope to parameter {@code key} of node {@code nodeId} in the {@code to} scope. */
    public static String relative(List<String> from, List<String> to, String nodeId, String key) {
        int common = 0;
        while (common < from.size() && common < to.size() && from.get(common).equals(to.get(common))) common++;
        List<String> steps = new ArrayList<>();
        for (int i = common; i < from.size(); i++) steps.add("..");
        steps.addAll(to.subList(common, to.size()));
        steps.add(nodeId);
        steps.add(key);
        return String.join("/", steps);
    }

    static Node find(AssemblyGraph g, String step) {
        for (Node n : g.nodes) if (n.id.equals(step)) return n;
        for (Node n : g.nodes) if (n.name.equals(step)) return n;
        return null;
    }

    public record Target(AssemblyGraph graph, Node node, String key, int depth) {}

    // ------------------------------------------------------------------ expressions

    /** A reference that starts with this is an expression over references, such as {@code =ch("../Rows/count") * 2}. */
    public static final String EXPRESSION = "=";

    public static boolean isExpression(String ref) { return ref != null && ref.startsWith(EXPRESSION); }

    /** The expression text of an expression reference, without its marker. */
    public static String expressionText(String ref) { return ref.substring(EXPRESSION.length()); }

    /** The {@code ch()} paths a reference follows: itself for a plain path, each {@code ch()} of an expression. */
    public static List<String> paths(String ref) {
        if (!isExpression(ref)) return ref == null ? List.of() : List.of(ref);
        List<String> known = PATHS.get(ref);
        if (known != null) return known;
        List<String> paths;
        try {
            paths = Expression.parse(expressionText(ref)).references().stream().map(Expression.Reference::path).toList();
        } catch (IllegalArgumentException e) {
            paths = List.of();
        }
        if (PATHS.size() > 1024) PATHS.clear();
        PATHS.put(ref, paths);
        return paths;
    }

    /** Parsed expressions: the node graph draws reference lines every frame and need not parse each one again. */
    private static final Map<String,List<String>> PATHS = new java.util.concurrent.ConcurrentHashMap<>();

    /** A path's last step split into parameter and vector component: {@code size.y} is ("size", 1); {@code count} is ("count", -1). */
    public record Key(String name, int component) {
        public static Key parse(String step) {
            int dot = step.lastIndexOf('.');
            if (dot > 0 && dot == step.length() - 2) {
                int axis = "xyz".indexOf(Character.toLowerCase(step.charAt(dot + 1)));
                if (axis >= 0) return new Key(step.substring(0, dot), axis);
            }
            return new Key(step, -1);
        }
    }

    /**
     * A {@code ch()} path with every node step turned into a node ID, so it survives renames; null when it leads nowhere
     * or to no number. A one-step path ({@code count}, {@code size.x}) names a parameter of {@code holder} itself.
     */
    public static String canonical(List<AssemblyGraph> levels, Node holder, String path) {
        if (path == null || path.isBlank() || levels.isEmpty()) return null;
        String[] steps = path.strip().split("/");
        Key key = Key.parse(steps[steps.length - 1]);
        if (steps.length == 1) return numeric(holder, key) ? path.strip() : null;
        int depth = levels.size() - 1, i = 0;
        AssemblyGraph g = levels.get(depth);
        List<String> out = new ArrayList<>();
        for (; i < steps.length - 2 && steps[i].equals(".."); i++) {
            if (--depth < 0) return null;
            g = levels.get(depth);
            out.add("..");
        }
        for (; i < steps.length - 2; i++) {
            Node n = find(g, steps[i]);
            if (n == null || n.assembly == null) return null;
            out.add(n.id);
            g = n.assembly;
        }
        Node node = find(g, steps[steps.length - 2]);
        if (node == null || !numeric(node, key)) return null;
        out.add(node.id);
        out.add(steps[steps.length - 1]);
        return String.join("/", out);
    }

    /** Whether a {@code ch()} can read a number from this parameter: a number, or one component of a vector. */
    private static boolean numeric(Node n, Key key) {
        if (n == null || !params(n).contains(key.name())) return false;
        Type type = paramType(n, key.name());
        return key.component() < 0 ? type == Type.NUMBER : type == Type.VECTOR;
    }

    /** A path with node names in place of IDs and its parameter step as typed, for editing ({@code ../Rows/count}). */
    public static String named(List<AssemblyGraph> levels, String path) {
        String[] steps = path.split("/");
        if (steps.length < 2 || levels.isEmpty()) return path;
        int depth = levels.size() - 1;
        AssemblyGraph g = levels.get(depth);
        for (int i = 0; i < steps.length - 1; i++) {
            if (steps[i].equals("..")) { g = --depth >= 0 ? levels.get(depth) : null; continue; }
            Node n = g == null ? null : find(g, steps[i]);
            if (n == null) return path;
            steps[i] = n.name;
            g = n.assembly;
        }
        return String.join("/", steps);
    }

    /** An expression reference with each {@code ch()} path rewritten by {@code rewrite}; null when one of them returns null. */
    public static String rewritePaths(String text, java.util.function.UnaryOperator<String> rewrite) {
        Expression expression = Expression.parse(text);
        StringBuilder out = new StringBuilder(text);
        var refs = new ArrayList<>(expression.references());
        Collections.reverse(refs);
        for (var ref : refs) {
            String path = rewrite.apply(ref.path());
            if (path == null) return null;
            out.replace(ref.start(), ref.end(), quote(path));
        }
        return out.toString();
    }

    /** Escapes a path for the inside of a {@code ch("...")} literal. */
    static String quote(String path) {
        return path.replace("\\", "\\\\").replace("\"", "\\\"").replace("'", "\\'");
    }

    /** Whether text typed into the reference field is an expression rather than a bare path. */
    public static boolean looksLikeExpression(String text) {
        String t = text.strip().toLowerCase(java.util.Locale.ROOT);
        return t.startsWith(EXPRESSION) || t.contains("ch(") || t.contains("chf(");
    }

    /**
     * Resolves a path for the editor. {@code levels} holds the open graphs from the root down to the one holding the
     * reference; the result is null when a step is missing.
     */
    public static Target resolve(List<AssemblyGraph> levels, String path) {
        if (path == null || levels.isEmpty()) return null;
        String[] steps = path.split("/");
        if (steps.length < 2) return null;
        int depth = levels.size() - 1, i = 0;
        AssemblyGraph g = levels.get(depth);
        for (; i < steps.length - 2 && steps[i].equals(".."); i++) {
            if (--depth < 0) return null;
            g = levels.get(depth);
        }
        for (; i < steps.length - 2; i++) {
            Node n = find(g, steps[i]);
            if (n == null || n.assembly == null) return null;
            g = n.assembly;
            depth++;
        }
        Node node = find(g, steps[steps.length - 2]);
        String key = steps[steps.length - 1];
        if (node == null || !params(node).contains(key)) return null;
        return new Target(g, node, key, depth);
    }

    /** The path with node names in place of IDs, as the parameter pane shows it. */
    public static String describe(List<AssemblyGraph> levels, String path) {
        if (path == null) return "";
        String[] steps = path.split("/");
        if (steps.length < 2 || levels.isEmpty()) return path;
        StringBuilder out = new StringBuilder();
        int depth = levels.size() - 1;
        AssemblyGraph g = levels.get(depth);
        for (int i = 0; i < steps.length; i++) {
            String step = steps[i], shown = step;
            if (i == steps.length - 1) {
                Node holder = g == null ? null : find(g, steps[i - 1]);
                shown = holder == null ? step : label(holder, step);
            } else if (step.equals("..")) {
                g = --depth >= 0 ? levels.get(depth) : null;
            } else {
                Node n = g == null ? null : find(g, step);
                shown = n == null ? "?" + step : n.name;
                if (i < steps.length - 2) g = n == null ? null : n.assembly;
            }
            if (i > 0) out.append('/');
            out.append(shown);
        }
        return out.toString();
    }
}
