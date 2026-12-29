package dev.vitruvius.editor.workbench;

import com.google.gson.JsonElement;
import java.util.*;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;

/**
 * Bounded LRU node results cache kept from one preview run to the next, so an edit only recomputes
 * the nodes it affects.
 *
 * <p>An entry is reused when the node's own settings (its {@link GraphEvaluator} signature) are
 * unchanged and every input it read last time still gives the same value: the same Geometry object,
 * or an equal number, vector or block state; a followed parameter reference counts as an input too.
 * Entries hold complete node results only, so a run cancelled part way leaves a valid cache.
 */
public final class EvaluationCache {
    public static final int DEFAULT_MAX_ENTRIES = 256;
    public static final long DEFAULT_MAX_BLOCKS = 2_500_000L;

    /** An input read: a wire, or the parameter key whose reference was followed; and the value it gave. */
    record Dep(String wire, String reference, Object value) {}
    record Entry(JsonElement signature, Object value, List<Dep> deps, long cost) {
        int blockCount() { return value instanceof GraphEvaluator.Geometry g ? g.blocks.size() : 0; }
    }

    private final int maxEntries;
    private final long maxBlocks;
    private final LinkedHashMap<String, Entry> entriesMap;
    final Map<String, Entry> entries;
    /** Results of frozen nodes, kept whatever their inputs do until the node is unfrozen. */
    final Map<String, Object> frozen = new HashMap<>();
    private final Map<String, EvaluationCache> children = new HashMap<>();
    private Object key;
    private long cachedBlocks;
    private long hits;
    private long misses;
    private long evictions;

    public EvaluationCache() {
        this(DEFAULT_MAX_ENTRIES, DEFAULT_MAX_BLOCKS);
    }

    public EvaluationCache(int maxEntries, long maxBlocks) {
        this.maxEntries = Math.max(1, maxEntries);
        this.maxBlocks = Math.max(0L, maxBlocks);
        this.entriesMap = new LinkedHashMap<>(32, 0.75f, true);
        this.entries = entriesMap;
    }

    /** The cache for the graph inside an assembly node. */
    EvaluationCache child(String nodeId) {
        return children.computeIfAbsent(nodeId, id -> new EvaluationCache(maxEntries, maxBlocks));
    }

    /** Drops everything when the key changes, such as the folder that sources resolve against. */
    public void keyedBy(Object key) {
        if (!Objects.equals(this.key, key)) { clear(); this.key = key; }
    }

    public void clear() {
        entriesMap.clear();
        frozen.clear();
        children.clear();
        cachedBlocks = 0L;
    }

    void putEntry(String id, Entry entry) {
        Entry prev = entriesMap.put(id, entry);
        if (prev != null) cachedBlocks -= prev.blockCount();
        cachedBlocks += entry.blockCount();
        evictIfNeeded();
    }

    void removeEntry(String id) {
        Entry prev = entriesMap.remove(id);
        if (prev != null) cachedBlocks -= prev.blockCount();
    }

    private void evictIfNeeded() {
        Iterator<Map.Entry<String, Entry>> it = entriesMap.entrySet().iterator();
        while (it.hasNext() && (entriesMap.size() > maxEntries || (cachedBlocks > maxBlocks && entriesMap.size() > 1))) {
            Map.Entry<String, Entry> eldest = it.next();
            cachedBlocks -= eldest.getValue().blockCount();
            it.remove();
            evictions++;
        }
    }

    void recordHit() { hits++; }
    void recordMiss() { misses++; }

    public long hits() {
        long total = hits;
        for (EvaluationCache c : children.values()) total += c.hits();
        return total;
    }

    public long misses() {
        long total = misses;
        for (EvaluationCache c : children.values()) total += c.misses();
        return total;
    }

    public long evictions() {
        long total = evictions;
        for (EvaluationCache c : children.values()) total += c.evictions();
        return total;
    }

    public long cachedBlocks() {
        long total = cachedBlocks;
        for (EvaluationCache c : children.values()) total += c.cachedBlocks();
        return total;
    }

    /** Forgets nodes the graph no longer has, so deleted nodes do not keep their geometry alive. */
    public void retain(AssemblyGraph graph) {
        Map<String, Node> live = new HashMap<>();
        for (Node n : graph.nodes) live.put(n.id, n);
        Iterator<Map.Entry<String, Entry>> it = entriesMap.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Entry> e = it.next();
            if (!live.containsKey(e.getKey())) {
                cachedBlocks -= e.getValue().blockCount();
                it.remove();
            }
        }
        frozen.keySet().removeIf(id -> live.get(id) == null || !live.get(id).frozen);
        children.entrySet().removeIf(e -> {
            Node n = live.get(e.getKey());
            if (n == null || n.assembly == null) return true;
            e.getValue().retain(n.assembly);
            return false;
        });
    }

    int size() { return entriesMap.size(); }
}
