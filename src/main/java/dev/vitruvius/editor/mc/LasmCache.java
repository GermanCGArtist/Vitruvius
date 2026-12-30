package dev.vitruvius.editor.mc;

import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonSyntaxException;
import dev.vitruvius.editor.core.AssemblyNode;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.ComponentGroups;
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

    /** Classifies why a linked assembly failed to load or validate so UI never mislabels bad params as unreadable files. */
    public enum FailureKind { NONE, UNREADABLE, PARSE_ERROR, VALIDATION_BLOCKED, EVAL_ERROR }

    /** Structured diagnostic/failure state for a linked assembly instance. */
    public record ProblemInfo(
            FailureKind kind,
            String summary,
            List<Diagnostic> diagnostics,
            List<String> affectedControls,
            boolean stalePreviewRetained
    ) {
        public ProblemInfo {
            diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
            affectedControls = affectedControls == null ? List.of() : List.copyOf(affectedControls);
        }
    }

    private record Key(Path file, UUID instance) {}
    private record Chunk(AlignmentChunker.Slice slice, SceneOutput.Result result,
                         Map<String, String> fingerprints, Map<String, Schematic> schematics) {}
    private record RouteCache(Path base, long mtime, long size, Map<String, JsonElement> controls,
                              TerrainProfile terrain, boolean draft, ComponentGroups.GroupingMode groupingMode,
                              List<Chunk> chunks) {}
    private record Request(Path base, long mtime, long size, Map<String, JsonElement> overrides, boolean draft,
                           ComponentGroups.GroupingMode groupingMode, int worldY) {}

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
            ComponentGroups.GroupingMode groupingMode,
            Map<String, String> fingerprints,
            Map<String, Schematic> schematics,
            int worldY
    ) {}

    private record FailedEntry(
            Path base,
            long mtime,
            long size,
            Map<String, JsonElement> overrides,
            boolean draft,
            ComponentGroups.GroupingMode groupingMode,
            int worldY,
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
    private final Map<Key, ProblemInfo> problemInfos = new HashMap<>();
    private final Map<Key, Path> lastBaseByKey = new HashMap<>();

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

    /** Marks whether an instance is actively being dragged (enables optional native draft mode). */
    public synchronized void setDragging(Path file, AssemblyNode instance, boolean dragging) {
        if (file == null || instance == null) return;
        boolean hasOverrides = !instance.paramOverrides().isEmpty();
        Key key = new Key(file, hasOverrides ? instance.id() : null);
        Key instKey = new Key(file, instance.id());
        if (dragging) {
            beginInteractive(instance.id());
        } else {
            boolean was = interactiveInstances.contains(instance.id());
            endInteractive(instance.id());
            if (was) {
                Path base = lastBaseByKey.getOrDefault(key, lastBaseByKey.get(instKey));
                if (base != null && this != SHARED) {
                    parts(file, base, instance);
                } else if (base != null) {
                    Entry prev = cache.get(key);
                    if (prev != null && prev.draft()) {
                        forceFullInstances.remove(instance.id());
                        ComponentGroups.GroupingMode mode = instance.groupingMode();
                        Request req = new Request(base, prev.mtime, prev.size, prev.overrides, false, mode, prev.worldY);
                        cancelState(key, false);
                        long gen = nextGeneration.incrementAndGet();
                        KeyState state = new KeyState();
                        state.latestGen = gen;
                        state.latestRequest = req;
                        state.cancelFlag = new AtomicBoolean();
                        states.put(key, state);
                        state.runningTask = WORKER.submit(() -> load(key, req, gen, state.cancelFlag, prev));
                        updateQueueDepth();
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
        for (var e : states.entrySet()) {
            if (e.getValue().latestRequest != null && e.getValue().latestRequest.base != null
                    && e.getValue().latestRequest.base.toAbsolutePath().normalize().equals(norm)) {
                victims.add(e.getKey());
            }
        }
        Set<Path> victimFiles = new HashSet<>();
        for (Key k : victims) {
            cancelState(k, false);
            cache.remove(k);
            failures.remove(k);
            problems.remove(k);
            problemInfos.remove(k);
            routes.remove(k);
            lastBaseByKey.remove(k);
            victimFiles.add(k.file().toAbsolutePath().normalize());
        }
        for (Path f : victimFiles) {
            boolean stillUsed = false;
            for (Key k : cache.keySet()) {
                if (k.file().toAbsolutePath().normalize().equals(f)) { stillUsed = true; break; }
            }
            if (!stillUsed) evalCaches.remove(f);
        }
        if (!victims.isEmpty()) {
            updateQueueDepth();
            revision++;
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
        problemInfos.keySet().removeIf(k -> instanceId.equals(k.instance()));
        lastBaseByKey.keySet().removeIf(k -> instanceId.equals(k.instance()));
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
        boolean draft = request.draft();
        ComponentGroups.GroupingMode groupingMode = request.groupingMode() == null
                ? ComponentGroups.GroupingMode.AUTHORED : request.groupingMode();
        Map<String, JsonElement> overrides = draft
                ? withDraftOverride(assembly, request.overrides())
                : request.overrides();
        Map<String, String> prevFingerprints = (prevEntry != null && prevEntry.draft() == draft
                && prevEntry.groupingMode() == groupingMode && prevEntry.fingerprints() != null)
                ? prevEntry.fingerprints() : Map.of();
        Map<String, Schematic> prevSchematics = (prevEntry != null && prevEntry.draft() == draft
                && prevEntry.groupingMode() == groupingMode && prevEntry.schematics() != null)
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
                    && old.draft == draft && old.groupingMode == groupingMode && old.controls.equals(controls);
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
                    ).withInstanceWorldY(request.worldY());
                    SceneOutput.DetailedResult detailed = SceneOutput.evaluateDetailed(
                            key.file(), base, assembly, overrides, slice, "#" + key.instance(), files, opts, groupingMode);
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
                    new RouteCache(base, mtime, size, controls, d.terrain(), draft, groupingMode, chunks),
                    draft, gen, Map.copyOf(allFingerprints), Map.copyOf(allSchematics), telemetry
            );
        }

        EvaluationOptions opts = EvaluationOptions.preview(
                gen, () -> cancelFlag.get() || Thread.currentThread().isInterrupted(),
                evalCache, draft, writeDisk, prevFingerprints, telemetry
        ).withInstanceWorldY(request.worldY());
        SceneOutput.DetailedResult detailed = SceneOutput.evaluateDetailed(
                key.file(), base, assembly, overrides, null, "#" + key.instance(), files, opts, groupingMode);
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

    /** Why {@link #parts} returned null (or retained a stale preview) for this file and instance, or null. */
    public synchronized String problem(Path file, AssemblyNode instance) {
        ProblemInfo info = problemInfo(file, instance);
        return info == null ? null : info.summary();
    }

    /** Structured diagnostic/failure info for this file and instance, matching the {@link #parts} key rule. */
    public synchronized ProblemInfo problemInfo(Path file, AssemblyNode instance) {
        if (file == null) return null;
        boolean hasOverrides = instance != null && !instance.paramOverrides().isEmpty();
        Key key = new Key(file, hasOverrides ? instance.id() : null);
        ProblemInfo own = problemInfos.get(key);
        if (own != null) return own;
        return hasOverrides ? problemInfos.get(new Key(file, null)) : null;
    }

    /** Returns a reason why exporting or copying this instance must be refused (invalid, stale, or draft), or null. */
    public synchronized String exportBlockReason(Path file, AssemblyNode instance) {
        ProblemInfo info = problemInfo(file, instance);
        if (info != null) {
            return info.stalePreviewRetained()
                    ? "Preview is stale because current parameters are invalid: " + info.summary()
                    : info.summary();
        }
        Entry e = entryFor(file, instance);
        if (e != null && e.draft()) {
            return "Draft preview output cannot be exported or copied as final";
        }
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
        UUID instanceId = overrides.isEmpty() ? null : instance.id();
        Key key = new Key(file, instanceId);
        if (overrides.isEmpty() && instance != null) {
            Key instKey = new Key(file, instance.id());
            failures.remove(instKey);
            problems.remove(instKey);
            problemInfos.remove(instKey);
        }
        if (base != null) lastBaseByKey.put(key, base);
        ComponentGroups.GroupingMode groupingMode = instance == null ? ComponentGroups.GroupingMode.AUTHORED : instance.groupingMode();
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
                String msg = "file unreadable: " + e.getMessage();
                problems.put(key, msg);
                problemInfos.put(key, new ProblemInfo(FailureKind.UNREADABLE, msg, List.of(), List.of(), false));
                report(file, "cannot read " + file + ": " + e.getMessage());
                return null;
            }
        }

        boolean draft = instance != null && interactiveInstances.contains(instance.id());
        boolean forceFull = instance != null && !draft && forceFullInstances.remove(instance.id());
        boolean usesWorldY = overrides.containsKey(RouteModel.OVERRIDE_KEY);
        int worldY = usesWorldY && instance != null ? instance.transform().pos().y() : 0;
        if (!usesWorldY && instance != null) {
            for (var ovVal : overrides.values()) {
                if (ovVal != null && ovVal.isJsonObject()) {
                    var obj = ovVal.getAsJsonObject();
                    if (obj.has("terrain") && obj.get("terrain").isJsonObject()
                            && obj.getAsJsonObject("terrain").has("fallbackWorldY")) {
                        usesWorldY = true;
                        worldY = instance.transform().pos().y();
                        break;
                    }
                }
            }
        }
        Request request = new Request(base, mtime, size, overrides, draft, groupingMode, worldY);

        Entry e = cache.get(key);
        boolean cacheHit = !forceFull && e != null
                && e.base.equals(base) && e.mtime == mtime && e.size == size
                && e.overrides.equals(overrides)
                && e.groupingMode == groupingMode
                && e.worldY == worldY
                && (draft || !e.draft);
        if (cacheHit) {
            failures.remove(key);
            problems.remove(key);
            problemInfos.remove(key);
            return e.parts;
        }

        FailedEntry f = failures.get(key);
        if (!forceFull && f != null && f.base.equals(base) && f.mtime == mtime && f.size == size
                && f.overrides.equals(overrides) && f.draft == draft && f.groupingMode == groupingMode && f.worldY == worldY) {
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
            AssemblyIo.Lasm assembly;
            try {
                assembly = AssemblyIo.read(file);
            } catch (dev.vitruvius.editor.io.FormatException | JsonParseException | IllegalStateException parseEx) {
                synchronized (this) {
                    if (!isCurrentLocked(key, gen)) {
                        PerfMonitor.get().incCounter(PerfCounter.PREVIEW_STALE_REJECTED);
                        return null;
                    }
                    states.remove(key);
                    updateQueueDepth();
                    cache.remove(key);
                    String msg = "parse error: " + parseEx.getMessage();
                    failures.put(key, new FailedEntry(base, mtime, size, overrides, request.draft, request.groupingMode, request.worldY, msg));
                    problems.put(key, msg);
                    problemInfos.put(key, new ProblemInfo(FailureKind.PARSE_ERROR, msg, List.of(), List.of(), false));
                    revision++;
                    report(file, "cannot parse " + file + ": " + parseEx.getMessage());
                    return null;
                }
            }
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
                cache.put(key, new Entry(base, mtime, size, overrides, parts, meta, isDraftResult, gen,
                        request.groupingMode, fingerprints, schematics, request.worldY));
                failures.remove(key);
                reported.remove(file);
                problems.remove(key);
                problemInfos.remove(key);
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
                Entry kept = cache.get(key);
                boolean keepStale = kept != null && (ex instanceof SceneOutput.Blocked
                        || !(ex instanceof IOException || ex instanceof dev.vitruvius.editor.io.FormatException || ex instanceof JsonParseException));
                if (!keepStale) {
                    cache.remove(key);
                    kept = null;
                }
                FailureKind kind;
                String message;
                List<Diagnostic> diags = List.of();
                List<String> controls = List.of();
                if (ex instanceof SceneOutput.Blocked b) {
                    kind = FailureKind.VALIDATION_BLOCKED;
                    message = b.getMessage();
                    diags = b.diagnostics();
                    controls = b.affectedControls();
                } else if (ex instanceof dev.vitruvius.editor.io.FormatException || ex instanceof JsonSyntaxException || ex instanceof JsonParseException) {
                    kind = FailureKind.PARSE_ERROR;
                    message = "parse error: " + ex.getMessage();
                } else if (ex instanceof IOException) {
                    kind = FailureKind.UNREADABLE;
                    message = "file unreadable: " + ex.getMessage();
                } else {
                    kind = FailureKind.EVAL_ERROR;
                    message = "evaluation error: " + ex.getMessage();
                }
                failures.put(key, new FailedEntry(base, mtime, size, overrides, request.draft, request.groupingMode, request.worldY, message));
                problems.put(key, message);
                problemInfos.put(key, new ProblemInfo(kind, message, diags, controls, kept != null));
                revision++;
                report(file, (kind == FailureKind.VALIDATION_BLOCKED ? "not placed, " : "cannot read ") + file + ": " + ex.getMessage());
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
        problemInfos.keySet().removeIf(k -> k.file().equals(file));
        lastBaseByKey.keySet().removeIf(k -> k.file().equals(file));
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
        problemInfos.clear();
        lastBaseByKey.clear();
        reported.clear();
    }

    private static Map<String, JsonElement> withDraftOverride(AssemblyIo.Lasm assembly, Map<String, JsonElement> overrides) {
        var cap = DraftCapability.detect(assembly);
        if (cap.isEmpty()) return overrides;
        var next = new LinkedHashMap<>(overrides);
        next.put(cap.get().id, new com.google.gson.JsonPrimitive(1));
        return next;
    }

    private void report(Path file, String msg) {
        if (reported.add(file)) System.out.println("[Vitruvius] " + msg);
    }
}
