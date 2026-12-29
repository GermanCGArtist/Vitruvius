package dev.vitruvius.editor.mc;

import com.google.gson.JsonElement;
import dev.vitruvius.editor.core.AssemblyNode;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.workbench.*;
import dev.vitruvius.perf.PerfCounter;
import dev.vitruvius.perf.PerfMonitor;
import dev.vitruvius.schematic.Schematic;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Caches read-only linked parts until the source or its instance overrides change.
 * Unmodified instances share the default evaluation, and all instances of a source file
 * share a bounded thread-safe {@link EvaluationCache} for unchanged upstream nodes.
 *
 * <p>Live editor evaluations ({@link #shared()}) coalesce rapid interactive edits, assign
 * monotonic generation IDs to cancel superseded work and reject late completions, skip
 * disk writes via in-memory {@link Schematic}s, reuse unchanged components by content
 * fingerprint, and keep the last valid preview visible during in-flight rebuilds or
 * transient invalid inputs.
 */
public final class LasmCache {
    private static final LasmCache SHARED = new LasmCache();
    private static final long COALESCE_DELAY_MS = 45L;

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
    private record Chunk(AlignmentChunker.Slice slice, SceneOutput.Result result,
                         Map<String, String> fingerprints, Map<String, Schematic> schematics) {}
    private record RouteCache(Path base, long mtime, long size, Map<String, JsonElement> controls,
                              TerrainProfile terrain, boolean draft, List<Chunk> chunks) {}
    private record Request(Path base, long mtime, long size, Map<String, JsonElement> overrides, boolean draft) {}

    private static final class KeyState {
        long latestGen;
        Request latestRequest;
        AtomicBoolean cancelFlag = new AtomicBoolean();
        ScheduledFuture<?> coalesceTask;
        Future<?> runningTask;
    }

    private record Entry(
            Path base,
            long mtime,
            long size,
            Map<String, JsonElement> overrides,
            List<Node> parts,
            Metadata meta,
            boolean draft,
            long generation,
            Map<String, String> fingerprints,
            Map<String, Schematic> schematics
    ) {}

    private record FailedEntry(
            Path base,
            long mtime,
            long size,
            Map<String, JsonElement> overrides,
            boolean draft,
            String message
    ) {}

    private record Evaluation(
            SceneOutput.Result result,
            RouteCache route,
            boolean draft,
            long generation,
            Map<String, String> fingerprints,
            Map<String, Schematic> schematics,
            EvaluationTelemetry telemetry
    ) {}

    private static final ExecutorService WORKER =
            Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("Vitruvius assemblies").factory());
    private static final ScheduledExecutorService COALESCER =
            Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("Vitruvius assembly coalescer").factory());

    private final Map<Key, RouteCache> routes = new ConcurrentHashMap<>();
    private final Map<Path, EvaluationCache> evalCaches = new ConcurrentHashMap<>();
    private final Map<Key, KeyState> states = new HashMap<>();
    private final Set<UUID> interactiveInstances = ConcurrentHashMap.newKeySet();
    private final Set<UUID> forceFullInstances = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Long> editTimestamps = new ConcurrentHashMap<>();
    private final AtomicLong nextGeneration = new AtomicLong(1L);
    private volatile long revision;

    private final Map<Key, Entry> cache = new HashMap<>();
    private final Map<Key, FailedEntry> failures = new HashMap<>();
    private final Set<Path> reported = new HashSet<>();
    /** Why the last read of a file (or one instance of it) gave no parts. */
    private final Map<Key, String> problems = new HashMap<>();

    public long revision() { return revision; }

    /** Marks an assembly instance as being interactively dragged (enables draft previews + coalescing). */
    public void beginInteractive(UUID instanceId) {
        if (instanceId == null) return;
        forceFullInstances.remove(instanceId);
        interactiveInstances.add(instanceId);
    }

    /** Ends an interactive drag and forces an immediate full-detail rebuild on the next poll. */
    public void endInteractive(UUID instanceId) {
        if (instanceId == null) return;
        boolean wasInteractive = interactiveInstances.remove(instanceId);
        if (wasInteractive) {
            forceFullInstances.add(instanceId);
            revision++;
        }
    }

    /** Records when a user edit occurred so {@link PerfMonitor} can track input-to-preview latency. */
    public void noteEditTimestamp(UUID instanceId, long inputNanoTime) {
        if (instanceId != null && inputNanoTime > 0L) {
            editTimestamps.put(instanceId, inputNanoTime);
        }
    }

    /** Cancels any queued or running evaluation for an assembly instance and drops its cached state. */
    public synchronized void cancelInstance(UUID instanceId) {
        if (instanceId == null) return;
        interactiveInstances.remove(instanceId);
        forceFullInstances.remove(instanceId);
        editTimestamps.remove(instanceId);
        for (Key key : List.copyOf(states.keySet())) {
            if (instanceId.equals(key.instance())) {
                cancelState(key, false);
            }
        }
        routes.keySet().removeIf(k -> instanceId.equals(k.instance()));
        cache.keySet().removeIf(k -> instanceId.equals(k.instance()));
        failures.keySet().removeIf(k -> instanceId.equals(k.instance()));
        problems.keySet().removeIf(k -> instanceId.equals(k.instance()));
        updateQueueDepth();
        revision++;
    }

    /** Returns the cached in-memory schematic for a component path, or null if absent. */
    public synchronized Schematic schematic(Path file, AssemblyNode instance, String componentPath) {
        Entry e = entryFor(file, instance);
        if (e == null || e.schematics() == null) return null;
        return e.schematics().get(componentPath == null ? "" : componentPath);
    }

    /** Returns the cached content fingerprint for a component path, or null if absent. */
    public synchronized String fingerprint(Path file, AssemblyNode instance, String componentPath) {
        Entry e = entryFor(file, instance);
        if (e == null || e.fingerprints() == null) return null;
        return e.fingerprints().get(componentPath == null ? "" : componentPath);
    }

    /** Whether the currently cached preview for this file/instance is interactive draft geometry. */
    public synchronized boolean isDraft(Path file, AssemblyNode instance) {
        Entry e = entryFor(file, instance);
        return e != null && e.draft();
    }

    /** Monotonic generation ID of the currently cached preview for this file/instance (0 if none). */
    public synchronized long generation(Path file, AssemblyNode instance) {
        Entry e = entryFor(file, instance);
        return e == null ? 0L : e.generation();
    }

    private Entry entryFor(Path file, AssemblyNode instance) {
        if (file == null) return null;
        boolean hasOverrides = instance != null && !instance.paramOverrides().isEmpty();
        return cache.get(new Key(file, hasOverrides ? instance.id() : null));
    }

    private EvaluationCache evalCacheFor(Path file) {
        if (file == null) return null;
        return evalCaches.computeIfAbsent(file.toAbsolutePath().normalize(), f -> new EvaluationCache());
    }

    private void cancelState(Key key, boolean countAsCoalesced) {
        KeyState state = states.remove(key);
        if (state == null) return;
        if (state.coalesceTask != null && state.coalesceTask.cancel(false)) {
            if (countAsCoalesced) PerfMonitor.get().incCounter(PerfCounter.PREVIEW_COALESCED_EDITS);
        }
        state.cancelFlag.set(true);
        if (state.runningTask != null && !state.runningTask.isDone()) {
            state.runningTask.cancel(true);
            PerfMonitor.get().incCounter(PerfCounter.PREVIEW_CANCELLED);
        }
    }

    private void updateQueueDepth() {
        long depth = 0L;
        for (KeyState s : states.values()) {
            if ((s.coalesceTask != null && !s.coalesceTask.isDone())
                    || (s.runningTask != null && !s.runningTask.isDone())) {
                depth++;
            }
        }
        PerfMonitor.get().setCounter(PerfCounter.PREVIEW_QUEUE_DEPTH, depth);
    }

    private static boolean sameTerrain(TerrainProfile a, TerrainProfile b, AlignmentChunker.Slice slice) {
        if (a == b) return true;
        if (a == null || b == null || a.swathHalfWidth() != b.swathHalfWidth() || !a.dimension().equals(b.dimension())) return false;
        // Allow for pier depth and portal overhangs just beyond the boundary stations.
        var list = slice.stations();
        for (int i = 0; i < list.size(); i++) {
            var s = list.get(i);
            int pad = i == 0 || i == list.size() - 1 || i > 0 && list.get(i - 1).dx() != s.dx() ? 8 : 0;
            for (int t = -pad; t <= pad; t++) for (int d = -a.swathHalfWidth(); d <= a.swathHalfWidth(); d++) {
                int x = s.x() + s.dx() * t - s.dz() * d, z = s.z() + s.dz() * t + s.dx() * d;
                if (!a.at(x, z).equals(b.at(x, z))) return false;
            }
        }
        return true;
    }

    private Evaluation evaluate(
            SceneOutput.OutputFiles files,
            Key key,
            Path base,
            long mtime,
            long size,
            AssemblyIo.Lasm assembly,
            Request request,
            long gen,
            AtomicBoolean cancelFlag,
            Entry prevEntry
    ) throws IOException {
        boolean writeDisk = this != SHARED;
        EvaluationCache evalCache = this == SHARED ? evalCacheFor(key.file()) : null;
        EvaluationTelemetry telemetry = new EvaluationTelemetry();
        Map<String, JsonElement> overrides = request.overrides();
        boolean draft = request.draft();
        Map<String, String> prevFingerprints = (prevEntry != null && prevEntry.draft() == draft && prevEntry.fingerprints() != null)
                ? prevEntry.fingerprints() : Map.of();
        Map<String, Schematic> prevSchematics = (prevEntry != null && prevEntry.draft() == draft && prevEntry.schematics() != null)
                ? prevEntry.schematics() : Map.of();

        for (var e : overrides.entrySet()) {
            if (!e.getValue().isJsonObject() || !e.getValue().getAsJsonObject().has("alignment")) continue;
            var d = Curve.parseOverride(e.getValue());
            if (d.alignment() == null || d.points().size() < 2
                    || assembly.graph.nodes.stream().noneMatch(n -> n.id.equals(e.getKey()) && "Highway_Route".equals(n.name))) {
                continue;
            }
            var controls = new HashMap<>(overrides);
            controls.remove(e.getKey());
            var old = routes.get(key);
            boolean reuse = old != null && old.base.equals(base) && old.mtime == mtime && old.size == size
                    && old.draft == draft && old.controls.equals(controls);
            var all = AlignmentData.stations(new Curve(d.points(), d.closed()), d.terrain(), d.alignment());
            var chunks = new ArrayList<Chunk>();
            var parts = new ArrayList<Node>();
            var notes = new Annotations();
            Map<String, String> allFingerprints = new LinkedHashMap<>();
            Map<String, Schematic> allSchematics = new LinkedHashMap<>();
            Box bounds = null;
            int blocks = 0, regions = 0;
            long time = 0;
            for (var slice : AlignmentChunker.split(all, d.alignment())) {
                if (cancelFlag.get() || Thread.currentThread().isInterrupted()) {
                    throw new CancellationException("Superseded evaluation");
                }
                var prev = reuse && slice.index() < old.chunks.size() ? old.chunks.get(slice.index()) : null;
                boolean hit = prev != null && prev.slice.equals(slice) && sameTerrain(old.terrain, d.terrain(), slice);
                SceneOutput.Result sliceResult;
                Map<String, String> sliceFps;
                Map<String, Schematic> sliceSchems;
                if (hit) {
                    sliceResult = prev.result;
                    sliceFps = prev.fingerprints;
                    sliceSchems = prev.schematics;
                } else {
                    EvaluationOptions opts = EvaluationOptions.preview(
                            gen, () -> cancelFlag.get() || Thread.currentThread().isInterrupted(),
                            evalCache, draft, writeDisk,
                            prev != null ? prev.fingerprints : Map.of(),
                            telemetry
                    );
                    SceneOutput.DetailedResult detailed = SceneOutput.evaluateDetailed(
                            key.file(), base, assembly, overrides, slice, "#" + key.instance(), files, opts);
                    sliceResult = detailed.result();
                    sliceFps = detailed.componentFingerprints() != null ? detailed.componentFingerprints() : Map.of();
                    sliceSchems = mergeSchematics(sliceFps, prev != null ? prev.schematics : Map.of(), detailed.componentSchematics());
                    time += sliceResult.evalNanos();
                }
                chunks.add(new Chunk(slice, sliceResult, sliceFps, sliceSchems));
                parts.addAll(sliceResult.parts());
                notes.addAll(sliceResult.notes(), Placement.IDENTITY);
                bounds = bounds == null ? sliceResult.bounds() : bounds.union(sliceResult.bounds());
                blocks += sliceResult.blockCount();
                regions += sliceResult.regionCount();
                allFingerprints.putAll(sliceFps);
                allSchematics.putAll(sliceSchems);
            }
            return new Evaluation(
                    new SceneOutput.Result(List.copyOf(parts), blocks, regions, time, notes, bounds),
                    new RouteCache(base, mtime, size, controls, d.terrain(), draft, chunks),
                    draft, gen, Map.copyOf(allFingerprints), Map.copyOf(allSchematics), telemetry
            );
        }

        EvaluationOptions opts = EvaluationOptions.preview(
                gen, () -> cancelFlag.get() || Thread.currentThread().isInterrupted(),
                evalCache, draft, writeDisk, prevFingerprints, telemetry
        );
        SceneOutput.DetailedResult detailed = SceneOutput.evaluateDetailed(
                key.file(), base, assembly, overrides, null, "#" + key.instance(), files, opts);
        Map<String, String> fps = detailed.componentFingerprints() != null ? detailed.componentFingerprints() : Map.of();
        Map<String, Schematic> schems = mergeSchematics(fps, prevSchematics, detailed.componentSchematics());
        return new Evaluation(detailed.result(), null, detailed.draft(), detailed.generation(), fps, schems, telemetry);
    }

    private static Map<String, Schematic> mergeSchematics(
            Map<String, String> currentFingerprints,
            Map<String, Schematic> previousSchematics,
            Map<String, Schematic> updatedSchematics
    ) {
        if ((updatedSchematics == null || updatedSchematics.isEmpty())
                && (previousSchematics == null || previousSchematics.isEmpty())) {
            return Map.of();
        }
        Map<String, Schematic> merged = new LinkedHashMap<>();
        for (String compPath : currentFingerprints.keySet()) {
            Schematic s = updatedSchematics != null ? updatedSchematics.get(compPath) : null;
            if (s == null && previousSchematics != null) {
                s = previousSchematics.get(compPath);
            }
            if (s != null) merged.put(compPath, s);
        }
        if (updatedSchematics != null) {
            for (var e : updatedSchematics.entrySet()) {
                merged.putIfAbsent(e.getKey(), e.getValue());
            }
        }
        return Map.copyOf(merged);
    }

    /** Why {@link #parts} returned null for this file and instance, or null. */
    public synchronized String problem(Path file, AssemblyNode instance) {
        String own = instance == null ? null : problems.get(new Key(file, instance.id()));
        return own != null ? own : problems.get(new Key(file, null));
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
        UUID instanceId = overrides.isEmpty() ? null : instance.id();
        Key key = new Key(file, instanceId);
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
                cancelState(key, false);
                updateQueueDepth();
                if (cache.remove(key) != null) revision++;
                failures.remove(key);
                report(file, "cannot read " + file + ": " + e.getMessage());
                return null;
            }
        }

        boolean draft = this == SHARED && instance != null && interactiveInstances.contains(instance.id());
        boolean forceFull = this == SHARED && instance != null && !draft && forceFullInstances.remove(instance.id());
        Request request = new Request(base, mtime, size, overrides, draft);

        Entry e = cache.get(key);
        boolean cacheHit = !forceFull && e != null
                && e.base.equals(base) && e.mtime == mtime && e.size == size
                && e.overrides.equals(overrides)
                && (draft || !e.draft);
        if (cacheHit) {
            return e.parts;
        }

        FailedEntry f = failures.get(key);
        if (!forceFull && f != null && f.base.equals(base) && f.mtime == mtime && f.size == size
                && f.overrides.equals(overrides) && f.draft == draft) {
            // Keep the last valid preview visible during transient invalid curves/parameters.
            return e == null ? null : e.parts;
        }

        // Standalone importers need a synchronous, disk-backed, full-detail result.
        if (this != SHARED) {
            long gen = nextGeneration.incrementAndGet();
            return load(key, request, gen, new AtomicBoolean(), e);
        }

        KeyState existingState = states.get(key);
        if (!forceFull && existingState != null && existingState.latestRequest.equals(request)) {
            return e == null ? null : e.parts;
        }

        // Cancel any superseded queued or running evaluation for this key.
        cancelState(key, true);

        long gen = nextGeneration.incrementAndGet();
        KeyState state = new KeyState();
        state.latestGen = gen;
        state.latestRequest = request;
        state.cancelFlag = new AtomicBoolean();
        states.put(key, state);

        Entry snapshotEntry = e;
        if (draft) {
            state.coalesceTask = COALESCER.schedule(() -> dispatchIfCurrent(key, state, request, gen, snapshotEntry),
                    COALESCE_DELAY_MS, TimeUnit.MILLISECONDS);
        } else {
            state.runningTask = WORKER.submit(() -> load(key, request, gen, state.cancelFlag, snapshotEntry));
        }
        updateQueueDepth();
        // Always keep the last valid preview visible while the new generation evaluates.
        return e == null ? null : e.parts;
    }

    private void dispatchIfCurrent(Key key, KeyState state, Request request, long gen, Entry prevEntry) {
        synchronized (this) {
            if (states.get(key) != state || state.latestGen != gen || state.cancelFlag.get()) {
                return;
            }
            state.coalesceTask = null;
            state.runningTask = WORKER.submit(() -> load(key, request, gen, state.cancelFlag, prevEntry));
            updateQueueDepth();
        }
    }

    private boolean isCurrentLocked(Key key, long gen) {
        if (this != SHARED) return true;
        KeyState state = states.get(key);
        return state != null && state.latestGen == gen && !state.cancelFlag.get();
    }

    private List<Node> load(Key key, Request request, long gen, AtomicBoolean cancelFlag, Entry prevEntry) {
        Path file = key.file, base = request.base;
        long mtime = request.mtime, size = request.size;
        var overrides = request.overrides;
        long evalStartNs = System.nanoTime();
        long inputNs = key.instance != null ? editTimestamps.getOrDefault(key.instance, evalStartNs) : evalStartNs;
        try (var files = new SceneOutput.OutputFiles()) {
            if (cancelFlag.get() || Thread.currentThread().isInterrupted()) {
                PerfMonitor.get().incCounter(PerfCounter.PREVIEW_STALE_REJECTED);
                return null;
            }
            var assembly = AssemblyIo.read(file);
            RouteCache route = null;
            List<Node> parts;
            Metadata meta;
            boolean isDraftResult = false;
            Map<String, String> fingerprints = Map.of();
            Map<String, Schematic> schematics = Map.of();
            EvaluationTelemetry telemetry = null;
            if (assembly.graph == null) {
                parts = List.copyOf(assembly.nodes);
                meta = null;
            } else {
                var evaluated = evaluate(files, key, base, mtime, size, assembly, request, gen, cancelFlag, prevEntry);
                route = evaluated.route;
                var eval = evaluated.result;
                parts = eval.parts();
                meta = new Metadata(eval.blockCount(), eval.regionCount(), eval.evalNanos(), eval.notes(), eval.bounds());
                isDraftResult = evaluated.draft;
                fingerprints = evaluated.fingerprints;
                schematics = evaluated.schematics;
                telemetry = evaluated.telemetry;
            }
            synchronized (this) {
                if (!isCurrentLocked(key, gen)) {
                    PerfMonitor.get().incCounter(PerfCounter.PREVIEW_STALE_REJECTED);
                    return null;
                }
                if (this != SHARED) {
                    files.publish();
                }
                states.remove(key);
                if (route == null) routes.remove(key);
                else routes.put(key, route);
                cache.put(key, new Entry(base, mtime, size, overrides, parts, meta, isDraftResult, gen, fingerprints, schematics));
                failures.remove(key);
                reported.remove(file);
                problems.remove(key);
                recordTelemetry(key.file(), telemetry, isDraftResult, System.nanoTime() - inputNs);
                updateQueueDepth();
                revision++;
                return parts;
            }
        } catch (CancellationException | InterruptedIOException ex) {
            synchronized (this) {
                if (isCurrentLocked(key, gen)) {
                    states.remove(key);
                    updateQueueDepth();
                }
                PerfMonitor.get().incCounter(PerfCounter.PREVIEW_STALE_REJECTED);
            }
            return null;
        } catch (IOException | RuntimeException ex) {
            synchronized (this) {
                if (!isCurrentLocked(key, gen)) {
                    PerfMonitor.get().incCounter(PerfCounter.PREVIEW_STALE_REJECTED);
                    return null;
                }
                states.remove(key);
                updateQueueDepth();
                // Keep the last valid preview visible in cache; only record the diagnostic/failure.
                boolean blocked = ex instanceof SceneOutput.Blocked;
                String message = blocked ? ex.getMessage() : "file unreadable: " + ex.getMessage();
                failures.put(key, new FailedEntry(base, mtime, size, overrides, request.draft, message));
                problems.put(key, message);
                revision++;
                report(file, (blocked ? "not placed, " : "cannot read ") + file + ": " + ex.getMessage());
                Entry kept = cache.get(key);
                return kept == null ? null : kept.parts;
            }
        }
    }

    private void recordTelemetry(Path file, EvaluationTelemetry telemetry, boolean draft, long latencyNs) {
        var perf = PerfMonitor.get();
        perf.recordPreviewLatency(latencyNs, draft);
        if (draft) perf.incCounter(PerfCounter.PREVIEW_DRAFT_BUILDS);
        else perf.incCounter(PerfCounter.PREVIEW_COMMIT_BUILDS);
        if (telemetry != null) {
            var snap = telemetry.snapshot();
            perf.addCounter(PerfCounter.PREVIEW_CACHE_HITS, snap.cacheHits());
            perf.addCounter(PerfCounter.PREVIEW_CACHE_MISSES, snap.cacheMisses());
            perf.addCounter(PerfCounter.PREVIEW_REGENERATED_NODES, snap.regeneratedNodes());
            perf.addCounter(PerfCounter.PREVIEW_SKIPPED_BRANCHES, snap.skippedBranches());
            perf.addCounter(PerfCounter.PREVIEW_DISK_WRITES, snap.diskWrites());
            perf.addCounter(PerfCounter.PREVIEW_DISK_WRITES_SKIPPED, snap.skippedDiskWrites());
        }
        EvaluationCache ec = file == null ? null : evalCaches.get(file.toAbsolutePath().normalize());
        if (ec != null) {
            var st = ec.stats();
            perf.setCounter(PerfCounter.PREVIEW_CACHE_EVICTIONS, st.evictions());
        }
    }

    public synchronized void invalidate(Path file) {
        if (file == null) return;
        statCache.remove(file);
        evalCaches.remove(file.toAbsolutePath().normalize());
        for (Key key : List.copyOf(states.keySet())) {
            if (key.file.equals(file)) cancelState(key, false);
        }
        updateQueueDepth();
        revision++;
        routes.keySet().removeIf(k -> k.file().equals(file));
        cache.keySet().removeIf(k -> k.file().equals(file));
        failures.keySet().removeIf(k -> k.file().equals(file));
        problems.keySet().removeIf(k -> k.file().equals(file));
        reported.remove(file);
    }

    public synchronized void clear() {
        for (Key key : List.copyOf(states.keySet())) {
            cancelState(key, false);
        }
        updateQueueDepth();
        revision++;
        statCache.clear();
        evalCaches.clear();
        interactiveInstances.clear();
        forceFullInstances.clear();
        editTimestamps.clear();
        routes.clear();
        cache.clear();
        failures.clear();
        problems.clear();
        reported.clear();
    }

    private void report(Path file, String msg) {
        if (reported.add(file)) System.out.println("[Vitruvius] " + msg);
    }
}
