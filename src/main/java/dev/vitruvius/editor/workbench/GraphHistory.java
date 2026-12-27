package dev.vitruvius.editor.workbench;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.util.*;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;

/**
 * Undo history that stores what changed instead of whole graph copies.
 *
 * <p>The history remembers the last committed state as one JSON string per top-level node. {@link #commit}
 * compares the live graph with it and records only the nodes that were added, removed or changed (a change
 * inside a group records that group node). Changes made between commits, such as a drag or a slider, become
 * one step at the next commit, which also runs at the start of an undo.
 */
final class GraphHistory {
    static final int DEPTH = 60;
    private static final Gson JSON = new GsonBuilder().serializeSpecialFloatingPointValues().create();

    /** Graph fields other than the nodes. */
    private record Header(int version, String layout, String output, List<NetworkBox> boxes) {}

    /** One step. A null entry in a node map means the node did not exist on that side. Null order: unchanged. */
    private record Change(String headerBefore, String headerAfter, List<String> orderBefore, List<String> orderAfter,
                          Map<String,String> before, Map<String,String> after) {}

    private final Deque<Change> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private Map<String,String> nodes = new HashMap<>();
    private List<String> order = List.of();
    private String header = "";

    /** Forgets every step and takes {@code graph} as the committed state. */
    void reset(AssemblyGraph graph) {
        undo.clear();
        redo.clear();
        capture(graph);
    }

    boolean canUndo() { return !undo.isEmpty(); }
    boolean canRedo() { return !redo.isEmpty(); }
    int size() { return undo.size(); }

    /** Records how {@code graph} differs from the committed state as one undo step; false when nothing changed. */
    boolean commit(AssemblyGraph graph) {
        return commitMove(graph, null);
    }

    /** For a position-only change from a committed baseline, reuse all untouched node JSON. */
    boolean commitMove(AssemblyGraph graph, Set<String> moved) {
        String nextHeader = header(graph);
        List<String> nextOrder = new ArrayList<>(graph.nodes.size());
        Map<String,String> nextNodes = new HashMap<>(graph.nodes.size() * 2);
        Map<String,String> before = new HashMap<>(), after = new HashMap<>();
        for (Node n : graph.nodes) {
            String json = moved != null && !moved.contains(n.id) ? nodes.get(n.id) : null;
            if (json == null) json = JSON.toJson(n);
            nextOrder.add(n.id);
            nextNodes.put(n.id, json);
            String old = nodes.get(n.id);
            if (!json.equals(old)) { before.put(n.id, old); after.put(n.id, json); }
        }
        for (String id : order) if (!nextNodes.containsKey(id)) { before.put(id, nodes.get(id)); after.put(id, null); }
        boolean reordered = !nextOrder.equals(order);
        if (before.isEmpty() && !reordered && nextHeader.equals(header)) return false;
        undo.push(new Change(header, nextHeader, reordered ? order : null, reordered ? List.copyOf(nextOrder) : null,
                before, after));
        while (undo.size() > DEPTH) undo.removeLast();
        redo.clear();
        header = nextHeader;
        order = List.copyOf(nextOrder);
        nodes = nextNodes;
        return true;
    }

    /** The committed state, built from {@code graph} (which may have drifted) without recording a step. */
    AssemblyGraph revert(AssemblyGraph graph) {
        Map<String,String> changed = new HashMap<>();
        Map<String,Node> live = new HashMap<>();
        for (Node n : graph.nodes) live.put(n.id, n);
        for (String id : order) {
            Node n = live.get(id);
            String json = nodes.get(id);
            if (n == null || !JSON.toJson(n).equals(json)) changed.put(id, json);
        }
        return build(graph, header, order, changed);
    }

    /** Commits any pending change, then steps back; null when there is nothing to undo. */
    AssemblyGraph undo(AssemblyGraph graph) {
        commit(graph);
        if (undo.isEmpty()) return null;
        Change c = undo.pop();
        redo.push(c);
        return apply(graph, c.headerBefore, c.orderBefore, c.before);
    }

    /** Steps forward again; null when there is nothing to redo or the graph changed since the undo. */
    AssemblyGraph redo(AssemblyGraph graph) {
        commit(graph);
        if (redo.isEmpty()) return null;
        Change c = redo.pop();
        undo.push(c);
        return apply(graph, c.headerAfter, c.orderAfter, c.after);
    }

    private AssemblyGraph apply(AssemblyGraph graph, String nextHeader, List<String> nextOrder, Map<String,String> side) {
        // Without an order change no node was added or removed, so the committed order still holds.
        AssemblyGraph next = build(graph, nextHeader, nextOrder != null ? nextOrder : order, side);
        capture(next);
        return next;
    }

    /** A new graph: nodes named in {@code replaced} come from their JSON, the rest are reused from {@code graph}. */
    private static AssemblyGraph build(AssemblyGraph graph, String headerJson, List<String> ids, Map<String,String> replaced) {
        Header h = JSON.fromJson(headerJson, Header.class);
        AssemblyGraph next = new AssemblyGraph();
        next.version = h.version();
        next.layout = h.layout();
        next.output = h.output();
        next.boxes = h.boxes() == null ? new ArrayList<>() : new ArrayList<>(h.boxes());
        Map<String,Node> live = new HashMap<>();
        for (Node n : graph.nodes) live.put(n.id, n);
        for (String id : ids) {
            Node n = replaced.containsKey(id) ? JSON.fromJson(replaced.get(id), Node.class) : live.get(id);
            if (n == null) throw new IllegalStateException("Undo history lost node " + id);
            next.nodes.add(n);
        }
        return next;
    }

    private void capture(AssemblyGraph graph) {
        header = header(graph);
        List<String> ids = new ArrayList<>(graph.nodes.size());
        Map<String,String> json = new HashMap<>(graph.nodes.size() * 2);
        for (Node n : graph.nodes) { ids.add(n.id); json.put(n.id, JSON.toJson(n)); }
        order = List.copyOf(ids);
        nodes = json;
    }

    private static String header(AssemblyGraph graph) {
        return JSON.toJson(new Header(graph.version, graph.layout, graph.output, graph.boxes));
    }
}
