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
