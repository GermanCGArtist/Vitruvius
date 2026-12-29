package dev.vitruvius.editor.mc;

import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.AssemblyNode;
import com.google.gson.JsonElement;
import java.util.UUID;
import dev.vitruvius.editor.workbench.*;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.io.AssemblyIo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Caches read-only linked parts until the source or its instance overrides change.
 * Unmodified instances share the default evaluation.
 */
public final class LasmCache {
    private static final LasmCache SHARED = new LasmCache();

    public static LasmCache shared() { return SHARED; }

    /** Cached evaluation metadata for a linked procedural assembly (annotations, counts, timing). */
    public record Metadata(
            int blockCount,
            int regionCount,
            long evalNanos,
            dev.vitruvius.editor.workbench.Annotations notes,
            dev.vitruvius.editor.core.Box bounds
    ) {}

    private record Key(Path file, UUID instance) {}
    private record Chunk(AlignmentChunker.Slice slice,SceneOutput.Result result) {}
    private record RouteCache(Path base,long mtime,long size,Map<String,JsonElement> controls,
                              TerrainProfile terrain,List<Chunk> chunks) {}
    private final Map<Key,RouteCache> routes=new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<Key, EvaluationCache> evalCaches = new HashMap<>();
    private final Map<Key, Map<String, String>> partDigests = new HashMap<>();
    private final Map<Key, Long> generations = new HashMap<>();
    private final Set<Key> draggingKeys = new HashSet<>();
    private final Map<Key, Path> lastBaseByKey = new HashMap<>();
    private static final java.util.concurrent.ExecutorService WORKER =
            java.util.concurrent.Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("Vitruvius assemblies").factory());
    private record Request(Path base, long mtime, long size, Map<String, JsonElement> overrides, boolean dragging,
                           dev.vitruvius.editor.core.ComponentGroups.GroupingMode groupingMode, long generation) {}
    private record Job(Request request, java.util.concurrent.Future<?> future) {}
    private final Map<Key, Job> pending = new HashMap<>();
    private volatile long revision;
    public long revision() { return revision; }

    private void cancel(Key key) {
        Job old = pending.remove(key);
        if (old != null) old.future.cancel(true);
    }

    /** Marks whether an instance is actively being dragged (enables optional native draft mode). */
    public synchronized void setDragging(Path file, AssemblyNode instance, boolean dragging) {
        if (file == null) return;
        boolean hasOverrides = instance != null && !instance.paramOverrides().isEmpty();
        Key key = new Key(file, hasOverrides ? instance.id() : null);
        // Also track instance-keyed drag state when overrides are toggled during drag
        Key instKey = instance == null ? key : new Key(file, instance.id());
        if (dragging) {
            draggingKeys.add(key);
            draggingKeys.add(instKey);
        } else {
            boolean was = draggingKeys.remove(key) | draggingKeys.remove(instKey);
            if (was) {
                Path base = lastBaseByKey.getOrDefault(key, lastBaseByKey.get(instKey));
                if (base != null && this != SHARED) {
                    // Standalone synchronous callers automatically rebuild full detail on release
                    parts(file, base, instance);
                } else if (base != null) {
                    // Live async editor immediately invalidates draft entry & triggers full rebuild
                    Entry prev = cache.get(key);
                    if (prev != null && prev.draft()) {
                        long gen = nextGen(key);
                        Request req = new Request(base, prev.mtime, prev.size, prev.overrides, false, prev.groupingMode(), gen);
                        cancel(key);
                        var task = WORKER.submit(() -> load(key, req));
                        pending.put(key, new Job(req, task));
                    }
                }
            }
        }
    }

    /** Cancels pending builds and releases all cached state owned by a closed project directory. */
    public synchronized void cancelForBase(Path base) {
        if (base == null) return;
        Path norm = base.toAbsolutePath().normalize();
        Set<Key> victims = new HashSet<>();
        for (var e : lastBaseByKey.entrySet()) {
            if (e.getValue() != null && e.getValue().toAbsolutePath().normalize().equals(norm)) victims.add(e.getKey());
        }
        for (var e : cache.entrySet()) {
            if (e.getValue().base != null && e.getValue().base.toAbsolutePath().normalize().equals(norm)) victims.add(e.getKey());
        }
        for (var e : pending.entrySet()) {
            if (e.getValue().request.base != null && e.getValue().request.base.toAbsolutePath().normalize().equals(norm)) victims.add(e.getKey());
        }
        for (Key k : victims) {
            cancel(k);
            cache.remove(k);
            failures.remove(k);
            problems.remove(k);
            routes.remove(k);
            evalCaches.remove(k);
            partDigests.remove(k);
            draggingKeys.remove(k);
            lastBaseByKey.remove(k);
            generations.remove(k);
        }
        if (!victims.isEmpty()) revision++;
    }

    private long nextGen(Key key) {
        long next = generations.getOrDefault(key, 0L) + 1L;
        generations.put(key, next);
        return next;
    }

    private static boolean sameTerrain(TerrainProfile a,TerrainProfile b,AlignmentChunker.Slice slice){
        if(a==b) return true;
        if(a==null || b==null || a.swathHalfWidth()!=b.swathHalfWidth() || !a.dimension().equals(b.dimension())) return false;
        // Allow for pier depth and portal overhangs just beyond the boundary stations.
        var list=slice.stations();
        for(int i=0;i<list.size();i++){
            var s=list.get(i);
            int pad=i==0 || i==list.size()-1 || i>0 && list.get(i-1).dx()!=s.dx()?8:0;
            for(int t=-pad;t<=pad;t++) for(int d=-a.swathHalfWidth();d<=a.swathHalfWidth();d++){
                int x=s.x()+s.dx()*t-s.dz()*d,z=s.z()+s.dz()*t+s.dx()*d;
                if(!a.at(x,z).equals(b.at(x,z))) return false;
            }
        }
        return true;
    }

    private record Evaluation(SceneOutput.Result result, RouteCache route) {}

    private Evaluation evaluate(SceneOutput.OutputFiles files, Key key, Path base, long mtime, long size, AssemblyIo.Lasm assembly,
                                Map<String, JsonElement> overrides, boolean draft,
                                dev.vitruvius.editor.core.ComponentGroups.GroupingMode groupingMode,
                                EvaluationCache evalCache, Map<String, String> prevDigests, Map<String, String> outDigests) throws IOException {
        for (var e : overrides.entrySet()) {
            if (!e.getValue().isJsonObject() || !e.getValue().getAsJsonObject().has("alignment")) continue;
            var d = Curve.parseOverride(e.getValue());
            if (d.alignment() == null || d.points().size() < 2 || assembly.graph.nodes.stream().noneMatch(n -> n.id.equals(e.getKey()) && "Highway_Route".equals(n.name))) continue;
            var controls = new HashMap<>(overrides);
            controls.remove(e.getKey());
            var old = routes.get(key);
            boolean reuse = old != null && old.base.equals(base) && old.mtime == mtime && old.size == size
                    && old.controls.equals(controls);
            var all = AlignmentData.stations(new Curve(d.points(), d.closed()), d.terrain(), d.alignment());
            var chunks = new java.util.ArrayList<Chunk>();
            var parts = new java.util.ArrayList<Node>();
            var notes = new Annotations();
            Box bounds = null;
            int blocks = 0, regions = 0, writes = 0, reused = 0;
            long time = 0;
            for (var slice : AlignmentChunker.split(all, d.alignment())) {
                var prev = reuse && slice.index() < old.chunks.size() ? old.chunks.get(slice.index()) : null;
                boolean hit = prev != null && prev.slice.equals(slice) && sameTerrain(old.terrain, d.terrain(), slice);
                var result = hit ? prev.result : SceneOutput.evaluate(key.file, base, assembly, overrides, slice, "#" + key.instance, files, evalCache, null, null, draft, groupingMode);
                chunks.add(new Chunk(slice, result));
                parts.addAll(result.parts());
                notes.addAll(result.notes(), Placement.IDENTITY);
                bounds = bounds == null ? result.bounds() : bounds.union(result.bounds());
                blocks += result.blockCount();
                regions += result.regionCount();
                if (!hit) { time += result.evalNanos(); writes += result.diskWrites(); reused += result.reusedParts(); }
            }
            return new Evaluation(new SceneOutput.Result(List.copyOf(parts), blocks, regions, time, notes, bounds, writes, reused),
                    new RouteCache(base, mtime, size, controls, d.terrain(), chunks));
        }
        return new Evaluation(SceneOutput.evaluate(key.file, base, assembly, overrides, null, "#" + key.instance, files, evalCache, draft ? null : prevDigests, draft ? null : outDigests, draft, groupingMode), null);
    }

    public enum FailureKind { UNREADABLE, PARSE_ERROR, VALIDATION_BLOCKED, EVAL_ERROR }

    /** Structured diagnostic and stale-preview state for a linked assembly evaluation failure. */
    public record ProblemInfo(
            FailureKind kind,
            String summary,
            List<Diagnostic> diagnostics,
            List<String> affectedControls,
            boolean stalePreviewRetained,
            boolean draft
    ) {}

    private record Entry(Path base, long mtime, long size, Map<String, JsonElement> overrides, List<Node> parts, Metadata meta, boolean draft,
                         dev.vitruvius.editor.core.ComponentGroups.GroupingMode groupingMode) {}
    private record FailedEntry(Path base, long mtime, long size, Map<String, JsonElement> overrides,
                               dev.vitruvius.editor.core.ComponentGroups.GroupingMode groupingMode, ProblemInfo info) {}

    private final Map<Key, Entry> cache = new HashMap<>();
    private final Map<Key, FailedEntry> failures = new HashMap<>();
    private final Set<Path> reported = new HashSet<>();
    /** Why the last read of a file (or one instance of it) failed. */
    private final Map<Key, ProblemInfo> problems = new HashMap<>();

    /** Why {@link #parts} failed or kept a stale preview for this file and instance, or null. */
    public synchronized ProblemInfo problemInfo(Path file, AssemblyNode instance) {
        if (file == null) return null;
        boolean hasOverrides = instance != null && !instance.paramOverrides().isEmpty();
        Key key = new Key(file, hasOverrides ? instance.id() : null);
        ProblemInfo info = problems.get(key);
        if (info != null) return info;
        return hasOverrides ? problems.get(new Key(file, null)) : null;
    }

    /** Why {@link #parts} returned null (or a stale preview) for this file and instance, or null. */
    public synchronized String problem(Path file, AssemblyNode instance) {
        ProblemInfo info = problemInfo(file, instance);
        return info == null ? null : info.summary();
    }

    /** Non-null reason when exporting or copying this assembly into the world must be refused. */
    public synchronized String exportBlockReason(Path file, AssemblyNode instance) {
        if (file == null) return "Assembly link is missing";
        ProblemInfo info = problemInfo(file, instance);
        if (info != null) {
            return (info.stalePreviewRetained() ? "Stale preview retained after error: " : "") + info.summary();
        }
        boolean hasOverrides = instance != null && !instance.paramOverrides().isEmpty();
        Entry e = cache.get(new Key(file, hasOverrides ? instance.id() : null));
        if (e != null && e.draft()) return "Draft preview output cannot be exported or copied into the world";
        return null;
    }

    /** Already-cached evaluation metadata for this file and instance, or null (never triggers evaluation). */
    public synchronized Metadata metadata(Path file, AssemblyNode instance) {
        if (file == null) return null;
        boolean hasOverrides = instance != null && !instance.paramOverrides().isEmpty();
        Entry e = cache.get(new Key(file, hasOverrides ? instance.id() : null));
        return e == null ? null : e.meta();
    }

    /** The parts of this .lasm, or null if it is missing or unreadable. */
    public List<Node> parts(Path file) {
        return parts(file, LinkPaths.ownerBase(file));
    }

    public List<Node> parts(Path file, Path base) {
        return parts(file, base, null);
    }

    private record FileStat(long mtime, long size, long checkedNs) {}
    private static final long STAT_TTL_NS = 1_000_000_000L;
    private final Map<Path, FileStat> statCache = new HashMap<>();

    public synchronized List<Node> parts(Path file, Path base, AssemblyNode instance) {
        Map<String, JsonElement> overrides = instance == null ? Map.of() : Map.copyOf(instance.paramOverrides());
        if (instance != null && overrides.isEmpty()) {
            Key instKey = new Key(file, instance.id());
            if (problems.remove(instKey) != null) revision++;
            failures.remove(instKey);
        }
        Key key = new Key(file, overrides.isEmpty() ? null : instance.id());
        lastBaseByKey.put(key, base);
        boolean dragging = draggingKeys.contains(key) || (instance != null && draggingKeys.contains(new Key(file, instance.id())));
        var groupingMode = instance != null ? instance.groupingMode() : dev.vitruvius.editor.core.ComponentGroups.GroupingMode.AUTHORED;
        long mtime, size;
        long now = System.nanoTime();
        FileStat cachedStat = this == SHARED ? statCache.get(file) : null;
        if (cachedStat != null && now - cachedStat.checkedNs() < STAT_TTL_NS) {
            mtime = cachedStat.mtime();
            size = cachedStat.size();
        } else {
            try {
                mtime = Files.getLastModifiedTime(file).toMillis();
                size = Files.size(file);
                if (this == SHARED) statCache.put(file, new FileStat(mtime, size, now));
            } catch (IOException e) {
                if (this == SHARED) statCache.remove(file);
                cancel(key);
                if (cache.remove(key) != null) revision++;
                failures.remove(key);
                ProblemInfo info = new ProblemInfo(FailureKind.UNREADABLE, "file unreadable: " + e.getMessage(),
                        List.of(), List.of(), false, false);
                problems.put(key, info);
                report(file, "cannot read " + file + ": " + e.getMessage());
                return null;
            }
        }
        Entry e = cache.get(key);
        if (e != null && e.base.equals(base) && e.mtime == mtime && e.size == size && e.overrides.equals(overrides)
                && e.groupingMode == groupingMode
                && (e.draft() == dragging || (!e.draft() && dragging))) {
            failures.remove(key);
            if (problems.remove(key) != null) revision++;
            return e.parts;
        }
        FailedEntry f = failures.get(key);
        if (f != null && f.base.equals(base) && f.mtime == mtime && f.size == size && f.overrides.equals(overrides)
                && f.groupingMode == groupingMode && !dragging) {
            return f.info().stalePreviewRetained() && e != null ? e.parts : null;
        }
        Job previous = pending.get(key);
        if (previous != null && previous.request.base.equals(base) && previous.request.mtime == mtime
                && previous.request.size == size && previous.request.overrides.equals(overrides)
                && previous.request.groupingMode == groupingMode
                && previous.request.dragging == dragging) {
            return e == null ? null : e.parts;
        }
        long gen = nextGen(key);
        Request request = new Request(base, mtime, size, overrides, dragging, groupingMode, gen);
        if (previous != null) cancel(key);
        // The live editor polls on each reconcile. Standalone importers need a complete result.
        if (this != SHARED) return load(key, request);
        var task = WORKER.submit(() -> load(key, request));
        pending.put(key, new Job(request, task));
        return e == null ? null : e.parts;
    }

    private boolean current(Key key, Request request) {
        if (this != SHARED) {
            return request.generation == generations.getOrDefault(key, request.generation);
        }
        Job job = pending.get(key);
        return job != null && job.request == request && request.generation == generations.getOrDefault(key, request.generation);
    }

    private List<Node> load(Key key, Request request) {
        Path file = key.file, base = request.base;
        long mtime = request.mtime, size = request.size;
        var overrides = request.overrides;
        AssemblyIo.Lasm assembly;
        try {
            assembly = AssemblyIo.read(file);
        } catch (IOException | RuntimeException ex) {
            synchronized (this) {
                if (!current(key, request)) return null;
                pending.remove(key);
                revision++;
                cache.remove(key);
                evalCaches.remove(key);
                partDigests.remove(key);
                boolean parseErr = ex instanceof dev.vitruvius.editor.io.FormatException
                        || ex instanceof com.google.gson.JsonParseException;
                FailureKind kind = parseErr ? FailureKind.PARSE_ERROR : FailureKind.UNREADABLE;
                String message = (parseErr ? "parse error: " : "file unreadable: ") + ex.getMessage();
                ProblemInfo info = new ProblemInfo(kind, message, List.of(), List.of(), false, false);
                failures.put(key, new FailedEntry(base, mtime, size, overrides, request.groupingMode, info));
                problems.put(key, info);
                report(file, "cannot read " + file + ": " + ex.getMessage());
                return null;
            }
        }
        EvaluationCache evalCache;
        Map<String, String> prevDigests;
        boolean draftMode = false;
        Map<String, JsonElement> effectiveOverrides = overrides;
        synchronized (this) {
            Entry prev = cache.get(key);
            if (prev != null && (prev.mtime != mtime || prev.size != size || !prev.base.equals(base))) {
                evalCaches.remove(key);
                partDigests.remove(key);
            } else if (prev != null && prev.groupingMode != request.groupingMode) {
                partDigests.remove(key);
            }
            evalCache = evalCaches.computeIfAbsent(key, k -> new EvaluationCache());
            prevDigests = partDigests.get(key);
        }
        if (request.dragging && assembly.graph != null) {
            var draftNode = DraftCapability.detect(assembly);
            if (draftNode.isPresent()) {
                String did = draftNode.get().id;
                JsonElement curVal = overrides.getOrDefault(did, overrides.get(draftNode.get().name));
                boolean alreadyDraft = curVal != null && curVal.isJsonPrimitive()
                        && curVal.getAsJsonPrimitive().isNumber() && curVal.getAsDouble() != 0.0;
                if (!alreadyDraft) {
                    draftMode = true;
                    effectiveOverrides = new HashMap<>(overrides);
                    effectiveOverrides.put(did, new com.google.gson.JsonPrimitive(1));
                }
            }
        }
        Map<String, String> outDigests = draftMode ? null : new HashMap<>();
        try (var files = new SceneOutput.OutputFiles()) {
            RouteCache route = null;
            List<Node> parts;
            Metadata meta;
            if (assembly.graph == null) {
                parts = List.copyOf(assembly.nodes);
                meta = null;
            } else {
                var evaluated = evaluate(files, key, base, mtime, size, assembly, effectiveOverrides, draftMode, request.groupingMode, evalCache, prevDigests, outDigests);
                route = evaluated.route;
                var eval = evaluated.result;
                parts = eval.parts();
                meta = new Metadata(eval.blockCount(), eval.regionCount(), eval.evalNanos(), eval.notes(), eval.bounds());
            }
            synchronized (this) {
                if (!current(key, request)) return null;
                files.publish();
                pending.remove(key);
                if (route == null) routes.remove(key);
                else routes.put(key, route);
                if (!draftMode && outDigests != null) partDigests.put(key, outDigests);
                cache.put(key, new Entry(base, mtime, size, overrides, parts, meta, draftMode, request.groupingMode));
                failures.remove(key);
                reported.remove(file);
                problems.remove(key);
                revision++;
                return parts;
            }
        } catch (java.util.concurrent.CancellationException cex) {
            return null;
        } catch (IOException | RuntimeException ex) {
            synchronized (this) {
                if (!current(key, request)) return null;
                pending.remove(key);
                revision++;
                boolean blocked = ex instanceof SceneOutput.Blocked;
                FailureKind kind = blocked ? FailureKind.VALIDATION_BLOCKED : FailureKind.EVAL_ERROR;
                List<Diagnostic> diags = blocked ? ((SceneOutput.Blocked) ex).diagnostics() : List.of();
                List<String> affected = blocked ? ((SceneOutput.Blocked) ex).affectedControls() : List.of();
                if (!blocked && ex instanceof GraphEvaluator.NodeError ne && ne.graph != null) {
                    Origin orig = new Origin(List.of(), ne.nodeId);
                    Diagnostic d = new Diagnostic("node_error", Diagnostic.Severity.ERROR,
                            "Evaluation error", ne.reason, orig, null, List.of(), List.of(), List.of(),
                            List.of(), List.of(), "Inspect or reset affected parameters.", List.of(), true, Placement.IDENTITY);
                    diags = List.of(d);
                    affected = EvaluationReport.resolveAffectedControlIds(assembly.graph, d);
                }
                Entry prevValid = cache.get(key);
                boolean retained = prevValid != null && !prevValid.parts.isEmpty();
                String message = blocked ? ex.getMessage() : "invalid parameters: " + ex.getMessage();
                ProblemInfo info = new ProblemInfo(kind, message, diags, affected, retained, false);
                failures.put(key, new FailedEntry(base, mtime, size, overrides, request.groupingMode, info));
                problems.put(key, info);
                report(file, (blocked ? "not placed, " : "evaluation failed, ") + file + ": " + ex.getMessage());
                return retained ? prevValid.parts : null;
            }
        }
    }

    public synchronized void invalidate(Path file) {
        if (file == null) return;
        statCache.remove(file);
        for (Key key : List.copyOf(pending.keySet())) if (key.file.equals(file)) cancel(key);
        revision++;
        routes.keySet().removeIf(k -> k.file().equals(file));
        evalCaches.keySet().removeIf(k -> k.file().equals(file));
        partDigests.keySet().removeIf(k -> k.file().equals(file));
        generations.keySet().removeIf(k -> k.file().equals(file));
        draggingKeys.removeIf(k -> k.file().equals(file));
        lastBaseByKey.keySet().removeIf(k -> k.file().equals(file));
        cache.keySet().removeIf(k -> k.file().equals(file));
        failures.keySet().removeIf(k -> k.file().equals(file));
        problems.keySet().removeIf(k -> k.file().equals(file));
        reported.remove(file);
    }

    public synchronized void clear() {
        List.copyOf(pending.keySet()).forEach(this::cancel);
        revision++;
        statCache.clear();
        routes.clear();
        evalCaches.clear();
        partDigests.clear();
        generations.clear();
        draggingKeys.clear();
        lastBaseByKey.clear();
        cache.clear();
        failures.clear();
        problems.clear();
        reported.clear();
    }

    private void report(Path file, String msg) {
        if (reported.add(file)) System.out.println("[Vitruvius] " + msg);
    }
}
