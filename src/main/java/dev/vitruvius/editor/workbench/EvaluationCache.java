package dev.vitruvius.editor.workbench;

import com.google.gson.JsonElement;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;

/**
 * Thread-safe, bounded immutable cache of node evaluation results shared across edits and instances.
 * <p>
 * Entries are bounded by both maximum entry count and maximum total block/region weight using LRU eviction.
 * Every cached {@link GraphEvaluator.Geometry} is frozen immutable before insertion so concurrent readers
 * and multiple instances sharing the same source can reuse upstream outputs safely.
 * <p>
 * Up to {@link #MAX_VARIANTS_PER_NODE} distinct input combinations are retained per node slot so two
 * instances sharing a source file with different overrides do not thrash each other's cached upstream nodes.
 */
public final class EvaluationCache {
    public static final int DEFAULT_MAX_ENTRIES = 512;
    public static final long DEFAULT_MAX_BLOCKS = 2_000_000L;
    private static final int MAX_VARIANTS_PER_NODE = 8;

    /** Snapshot of cache performance and residency counters for diagnostics and perf monitors. */
    public record Stats(long hits, long misses, long evictions, int entries, long blocks) {}

    /** An input read: a wire, or the parameter key whose reference was followed; and the value it gave. */
    record Dep(String wire, String reference, Object value) {}

    /** Fast comparable signature backed by immutable field snapshots and precomputed hash code. */
    record Signature(Object[] fields, int hash) {
        Signature(JsonElement json) {
            this(new Object[]{json}, json.hashCode());
        }
        Signature(Object[] fields) {
            this(fields, computeHash(fields));
        }
        private static int computeHash(Object[] fields) {
            int h = 1;
            for (Object o : fields) h = 31 * h + (o == null ? 0 : o.hashCode());
            return h;
        }
        @Override public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Signature other) || hash != other.hash || fields.length != other.fields.length) return false;
            for (int i = 0; i < fields.length; i++) {
                Object a = fields[i], b = other.fields[i];
                if (a != b && !Objects.equals(a, b)) return false;
            }
            return true;
        }
        @Override public int hashCode() { return hash; }
    }

    /** Immutable cached evaluation output with complete dependency snapshot and work weight. */
    record Entry(Signature signature, Object value, List<Dep> deps, long cost, long weight, long sequence) {
        Entry {
            deps = List.copyOf(deps);
            GraphEvaluator.freezeIfGeometry(value);
        }
    }

    private record FrozenEntry(Object value, boolean draft) {
        FrozenEntry {
            GraphEvaluator.freezeIfGeometry(value);
        }
    }

    /** Global LRU key identifying one cached variant across the root cache and all child/instance views. */
    private record SlotKey(EvaluationCache owner, String nodeId, long sequence) {}

    private static final class SharedStore {
        final int maxEntries;
        final long maxBlocks;
        final Object lock = new Object();
        final LinkedHashMap<SlotKey, Entry> lru = new LinkedHashMap<>(64, 0.75f, true);
        /** Identity ref-counts so shared Geometry objects (SWITCH/OUTPUT/NULL/DOT) are only weighed once. */
        final IdentityHashMap<Object, Integer> geometryRefs = new IdentityHashMap<>();
        final AtomicLong hits = new AtomicLong();
        final AtomicLong misses = new AtomicLong();
        final AtomicLong evictions = new AtomicLong();
        final AtomicLong seq = new AtomicLong();
        long totalBlocks;

        SharedStore(int maxEntries, long maxBlocks) {
            this.maxEntries = Math.max(1, maxEntries);
            this.maxBlocks = Math.max(0L, maxBlocks);
        }

        private void accountAddLocked(Entry entry) {
            if (entry.value instanceof GraphEvaluator.Geometry g) {
                int count = geometryRefs.getOrDefault(g, 0);
                geometryRefs.put(g, count + 1);
                if (count == 0) totalBlocks += entry.weight;
            } else {
                totalBlocks += entry.weight;
            }
        }

        private void accountRemoveLocked(Entry entry) {
            if (entry.value instanceof GraphEvaluator.Geometry g) {
                Integer count = geometryRefs.get(g);
                if (count == null || count <= 1) {
                    geometryRefs.remove(g);
                    if (count != null) totalBlocks -= entry.weight;
                } else {
                    geometryRefs.put(g, count - 1);
                }
            } else {
                totalBlocks -= entry.weight;
            }
        }

        void removeLocked(SlotKey key) {
            Entry removed = lru.remove(key);
            if (removed != null) accountRemoveLocked(removed);
        }

        void touchLocked(SlotKey key) {
            lru.get(key);
        }

        void putLocked(SlotKey key, Entry entry) {
            Entry prev = lru.put(key, entry);
            if (prev != null) accountRemoveLocked(prev);
            accountAddLocked(entry);
            evictLocked();
        }

        void evictLocked() {
            Iterator<Map.Entry<SlotKey, Entry>> it = lru.entrySet().iterator();
            while (it.hasNext() && (lru.size() > maxEntries || (maxBlocks > 0 && totalBlocks > maxBlocks))) {
                Map.Entry<SlotKey, Entry> oldest = it.next();
                SlotKey key = oldest.getKey();
                Entry entry = oldest.getValue();
                it.remove();
                accountRemoveLocked(entry);
                key.owner.removeVariantLocked(key.nodeId, entry);
                evictions.incrementAndGet();
            }
        }

        Stats stats() {
            synchronized (lock) {
                return new Stats(hits.get(), misses.get(), evictions.get(), lru.size(), totalBlocks);
            }
        }
    }

    private final SharedStore store;
    /** Per-node bounded variant list (most-recently-used first) for multi-instance sharing without thrashing. */
    private final Map<String, ArrayList<Entry>> variants = new HashMap<>();
    /** Package-private read-only view of the most recent entry per node ID (kept for existing package tests). */
    final Map<String, EvaluationCache.Entry> entries = new AbstractMap<>() {
        @Override public boolean containsKey(Object key) {
            synchronized (store.lock) { return variants.containsKey(key); }
        }
        @Override public EvaluationCache.Entry get(Object key) {
            synchronized (store.lock) {
                ArrayList<EvaluationCache.Entry> list = variants.get(key);
                return list == null || list.isEmpty() ? null : list.getFirst();
            }
        }
        @Override public Set<Map.Entry<String, EvaluationCache.Entry>> entrySet() {
            synchronized (store.lock) {
                Map<String, EvaluationCache.Entry> copy = new LinkedHashMap<>();
                for (var e : variants.entrySet()) {
                    if (!e.getValue().isEmpty()) copy.put(e.getKey(), e.getValue().getFirst());
                }
                return Collections.unmodifiableSet(copy.entrySet());
            }
        }
    };
    /** Results of frozen nodes, kept whatever their inputs do until the node is unfrozen (mode-tagged). */
    private final Map<String, FrozenEntry> frozen = new HashMap<>();
    private final Map<String, EvaluationCache> children = new HashMap<>();
    private final Map<Object, EvaluationCache> instances = new HashMap<>();
    private Object key;

    public EvaluationCache() {
        this(DEFAULT_MAX_ENTRIES, DEFAULT_MAX_BLOCKS);
    }

    public EvaluationCache(int maxEntries, long maxBlocks) {
        this(new SharedStore(maxEntries, maxBlocks));
    }

    private EvaluationCache(SharedStore store) {
        this.store = store;
    }

    /** The cache for the graph inside an assembly node. */
    EvaluationCache child(String nodeId) {
        synchronized (store.lock) {
            return children.computeIfAbsent(nodeId, id -> new EvaluationCache(store));
        }
    }

    /** Returns an instance-scoped cache sharing the same global LRU bounds and eviction pool. */
    public EvaluationCache forInstance(Object instanceKey) {
        if (instanceKey == null) return this;
        synchronized (store.lock) {
            return instances.computeIfAbsent(instanceKey, id -> new EvaluationCache(store));
        }
    }

    /** Drops everything when the key changes, such as the folder that sources resolve against. */
    public void keyedBy(Object key) {
        synchronized (store.lock) {
            if (!Objects.equals(this.key, key)) {
                clearLocked();
                this.key = key;
            }
        }
    }

    public void clear() {
        synchronized (store.lock) {
            clearLocked();
        }
    }

    private void clearLocked() {
        for (var e : variants.entrySet()) {
            String nodeId = e.getKey();
            for (Entry entry : e.getValue()) store.removeLocked(new SlotKey(this, nodeId, entry.sequence));
        }
        variants.clear();
        frozen.clear();
        for (EvaluationCache child : children.values()) child.clearLocked();
        children.clear();
        for (EvaluationCache inst : instances.values()) inst.clearLocked();
        instances.clear();
    }

    /** Returns a thread-safe snapshot of cumulative hits, misses, evictions, entry count, and block weight. */
    public Stats stats() {
        return store.stats();
    }

    public long hits() { return stats().hits(); }
    public long misses() { return stats().misses(); }
    public long evictions() { return stats().evictions(); }
    public long cachedBlocks() { return stats().blocks(); }

    /** Returns all cached variants matching {@code signature} for {@code nodeId}, most recently used first. */
    List<Entry> candidates(String nodeId, Signature signature) {
        synchronized (store.lock) {
            List<Entry> list = variants.get(nodeId);
            if (list == null || list.isEmpty()) return List.of();
            List<Entry> matches = null;
            for (Entry entry : list) {
                if (entry.signature.equals(signature)) {
                    if (matches == null) matches = new ArrayList<>(Math.min(4, list.size()));
                    matches.add(entry);
                }
            }
            return matches == null ? List.of() : matches;
        }
    }

    void recordHit(String nodeId, Entry entry) {
        store.hits.incrementAndGet();
        synchronized (store.lock) {
            store.touchLocked(new SlotKey(this, nodeId, entry.sequence));
            ArrayList<Entry> list = variants.get(nodeId);
            if (list != null && list.size() > 1 && list.getFirst() != entry) {
                if (list.remove(entry)) list.addFirst(entry);
            }
        }
    }

    void recordMiss() {
        store.misses.incrementAndGet();
    }

    void put(String nodeId, Signature signature, Object value, List<Dep> deps, long cost) {
        long weight = estimateWeight(value);
        if (store.maxBlocks > 0 && weight > store.maxBlocks) return;
        long seq = store.seq.incrementAndGet();
        Entry entry = new Entry(signature, value, deps, cost, weight, seq);
        synchronized (store.lock) {
            ArrayList<Entry> list = variants.computeIfAbsent(nodeId, id -> new ArrayList<>(2));
            // When the node's own signature changes, drop obsolete variants for this node ID.
            // Keep multiple variants ONLY when signature matches (multi-instance sharing with different deps/overrides).
            for (int i = list.size() - 1; i >= 0; i--) {
                Entry existing = list.get(i);
                if (!existing.signature.equals(signature) || sameDeps(existing.deps, entry.deps)) {
                    store.removeLocked(new SlotKey(this, nodeId, existing.sequence));
                    list.remove(i);
                }
            }
            list.addFirst(entry);
            while (list.size() > MAX_VARIANTS_PER_NODE) {
                Entry dropped = list.removeLast();
                store.removeLocked(new SlotKey(this, nodeId, dropped.sequence));
                store.evictions.incrementAndGet();
            }
            store.putLocked(new SlotKey(this, nodeId, seq), entry);
        }
    }

    void remove(String nodeId) {
        synchronized (store.lock) {
            ArrayList<Entry> list = variants.remove(nodeId);
            if (list != null) {
                for (Entry entry : list) store.removeLocked(new SlotKey(this, nodeId, entry.sequence));
            }
        }
    }

    private void removeVariantLocked(String nodeId, Entry target) {
        ArrayList<Entry> list = variants.get(nodeId);
        if (list == null) return;
        list.remove(target);
        if (list.isEmpty()) variants.remove(nodeId);
    }

    Object getFrozen(String nodeId, boolean draft) {
        synchronized (store.lock) {
            FrozenEntry entry = frozen.get(nodeId);
            return entry != null && entry.draft == draft ? entry.value : null;
        }
    }

    void putFrozen(String nodeId, Object value, boolean draft) {
        synchronized (store.lock) {
            frozen.put(nodeId, new FrozenEntry(value, draft));
        }
    }

    private static boolean sameDeps(List<Dep> a, List<Dep> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            Dep x = a.get(i), y = b.get(i);
            if (!Objects.equals(x.wire, y.wire) || !Objects.equals(x.reference, y.reference)) return false;
            if (!GraphEvaluator.sameValue(x.value, y.value)) return false;
        }
        return true;
    }

    private static long estimateWeight(Object value) {
        if (value instanceof GraphEvaluator.Geometry g) {
            return g.blocks.size() + g.regions.size() + g.cuts.size();
        }
        if (value instanceof GraphEvaluator.Locations l) {
            return l.points().size();
        }
        return 1L;
    }

    /** Forgets nodes the graph no longer has, so deleted nodes do not keep their geometry alive. */
    public void retain(AssemblyGraph graph) {
        synchronized (store.lock) {
            retainLocked(graph);
        }
    }

    private void retainLocked(AssemblyGraph graph) {
        Map<String, Node> live = new HashMap<>();
        for (Node n : graph.nodes) live.put(n.id, n);
        variants.entrySet().removeIf(e -> {
            if (live.containsKey(e.getKey())) return false;
            for (Entry entry : e.getValue()) store.removeLocked(new SlotKey(this, e.getKey(), entry.sequence));
            return true;
        });
        frozen.keySet().removeIf(id -> live.get(id) == null || !live.get(id).frozen);
        children.entrySet().removeIf(e -> {
            Node n = live.get(e.getKey());
            if (n == null || n.assembly == null) {
                e.getValue().clearLocked();
                return true;
            }
            e.getValue().retainLocked(n.assembly);
            return false;
        });
        for (EvaluationCache inst : instances.values()) inst.retainLocked(graph);
    }

    int size() {
        synchronized (store.lock) {
            return variants.size();
        }
    }
}
