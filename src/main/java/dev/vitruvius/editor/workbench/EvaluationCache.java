package dev.vitruvius.editor.workbench;

import com.google.gson.JsonElement;
import java.util.*;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;

/**
 * Node results kept from one preview run to the next, so an edit only recomputes the nodes it affects.
 * <p>
 * An entry is reused when the node's own settings (its {@link GraphEvaluator} signature) are unchanged and every
 * input it read last time still gives the same value: the same Geometry object, or an equal number, vector or
 * block state; a followed parameter reference counts as an input too. A changed node therefore gives a new value and invalidates exactly the nodes downstream of it,
 * while a change that leaves a value equal stops there. Entries hold complete node results only, so a run that
 * was cancelled part way still leaves a valid cache. Not thread safe: one evaluation at a time.
 */
public final class EvaluationCache {
    /** An input read: a wire, or the parameter key whose reference was followed; and the value it gave. */
    record Dep(String wire, String reference, Object value) {}
    record Entry(JsonElement signature, Object value, List<Dep> deps, long cost) {}

    final Map<String,Entry> entries = new HashMap<>();
    /** Results of frozen nodes, kept whatever their inputs do until the node is unfrozen. */
    final Map<String,Object> frozen = new HashMap<>();
    private final Map<String,EvaluationCache> children = new HashMap<>();
    private Object key;

    /** The cache for the graph inside an assembly node. */
    EvaluationCache child(String nodeId) { return children.computeIfAbsent(nodeId, id -> new EvaluationCache()); }

    /** Drops everything when the key changes, such as the folder that sources resolve against. */
    public void keyedBy(Object key) {
        if (!Objects.equals(this.key, key)) { clear(); this.key = key; }
    }

    public void clear() { entries.clear(); frozen.clear(); children.clear(); }

    /** Forgets nodes the graph no longer has, so deleted nodes do not keep their geometry alive. */
    public void retain(AssemblyGraph graph) {
        Map<String,Node> live = new HashMap<>();
        for (Node n : graph.nodes) live.put(n.id, n);
        entries.keySet().retainAll(live.keySet());
        frozen.keySet().removeIf(id -> live.get(id) == null || !live.get(id).frozen);
        children.entrySet().removeIf(e -> {
            Node n = live.get(e.getKey());
            if (n == null || n.assembly == null) return true;
            e.getValue().retain(n.assembly);
            return false;
        });
    }

    int size() { return entries.size(); }
}
