package dev.vitruvius.editor.workbench;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.vitruvius.editor.io.AssemblyIo;

import java.io.IOException;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Watches linked {@code .vgs} / {@code .lasm} asset files on disk with a 150 ms debounce,
 * re-evaluates them off the render thread, runs {@link AssetQaLinter}, and delivers the
 * new {@link GraphEvaluator.Geometry} to a callback (typically {@code LiveScene.putPlacement}).
 * <p>
 * Minecraft-free so it can be unit-tested and reused by both the in-game client and MCP tools.
 */
public final class LiveAssetWatcher implements AutoCloseable {
    public static final long DEFAULT_DEBOUNCE_MS = 150L;

    /** Result of a single headless reload attempt. */
    public record ReloadResult(
            String placementId,
            Path file,
            GraphEvaluator.Geometry geometry,
            AssetQaLinter.Report lint,
            long elapsedMs,
            String error
    ) {
        public boolean ok() { return error == null && geometry != null; }

        public JsonObject toJson() {
            JsonObject out = new JsonObject();
            if (placementId != null) out.addProperty("placement_id", placementId);
            out.addProperty("file", file.toAbsolutePath().normalize().toString());
            out.addProperty("ok", ok());
            out.addProperty("elapsed_ms", elapsedMs);
            if (error != null) {
                out.addProperty("error", error);
            } else {
                out.addProperty("blocks", geometry.blocks.size());
                if (lint != null) out.add("lint", lint.toJson());
            }
            return out;
        }
    }

    @FunctionalInterface
    public interface ReloadListener {
        void onReload(ReloadResult result);
    }

    private record Entry(String placementId, Path file, Map<String, JsonElement> overrides) {}

    private final long debounceMs;
    private final ReloadListener listener;
    private final Map<String, Entry> byPlacement = new ConcurrentHashMap<>();
    private final Map<Path, Set<String>> placementsByDir = new ConcurrentHashMap<>();
    private final Map<Path, WatchKey> keysByDir = new ConcurrentHashMap<>();
    private final Map<String, ScheduledFuture<?>> pending = new ConcurrentHashMap<>();
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "vitruvius-live-asset-watcher");
        t.setDaemon(true);
        return t;
    });
    private volatile WatchService watchService;
    private volatile Thread watchThread;
    private volatile boolean closed;

    public LiveAssetWatcher(ReloadListener listener) {
        this(DEFAULT_DEBOUNCE_MS, listener);
    }

    public LiveAssetWatcher(long debounceMs, ReloadListener listener) {
        this.debounceMs = Math.max(25L, debounceMs);
        this.listener = Objects.requireNonNull(listener, "listener");
    }

    /** Registers or updates a watched link between {@code placementId} and {@code file}. */
    public synchronized void watch(String placementId, Path file, Map<String, JsonElement> overrides) throws IOException {
        Objects.requireNonNull(placementId, "placementId");
        Path abs = file.toAbsolutePath().normalize();
        unwatch(placementId);
        byPlacement.put(placementId, new Entry(placementId, abs, overrides == null ? Map.of() : Map.copyOf(overrides)));
        Path dir = abs.getParent();
        if (dir != null && Files.isDirectory(dir)) {
            ensureWatcherStarted();
            placementsByDir.computeIfAbsent(dir, k -> ConcurrentHashMap.newKeySet()).add(placementId);
            if (!keysByDir.containsKey(dir)) {
                WatchKey key = dir.register(watchService,
                        StandardWatchEventKinds.ENTRY_CREATE,
                        StandardWatchEventKinds.ENTRY_MODIFY);
                keysByDir.put(dir, key);
            }
        }
    }

    /** Stops watching {@code placementId}. */
    public synchronized void unwatch(String placementId) {
        Entry prev = byPlacement.remove(placementId);
        if (prev == null) return;
        ScheduledFuture<?> task = pending.remove(placementId);
        if (task != null) task.cancel(false);
        Path dir = prev.file().getParent();
        if (dir != null) {
            Set<String> set = placementsByDir.get(dir);
            if (set != null) {
                set.remove(placementId);
                if (set.isEmpty()) {
                    placementsByDir.remove(dir);
                    WatchKey key = keysByDir.remove(dir);
                    if (key != null) key.cancel();
                }
            }
        }
    }

    public List<String> watchedIds() {
        return List.copyOf(byPlacement.keySet());
    }

    /** Immediately evaluates a {@code .vgs} or {@code .lasm} file synchronously and notifies the listener. */
    public ReloadResult reloadFile(String placementId, Path file, Map<String, JsonElement> overrides) {
        return reloadFile(placementId, file, overrides, false);
    }

    /** Immediately evaluates a {@code .vgs} or {@code .lasm} file synchronously with optional structural checks. */
    public ReloadResult reloadFile(String placementId, Path file, Map<String, JsonElement> overrides, boolean includeStructural) {
        Path abs = file.toAbsolutePath().normalize();
        long start = System.nanoTime();
        try {
            AssemblyGraph graph;
            if (VgsReload.isVgs(abs)) {
                graph = VgsReload.load(abs).graph();
            } else if (VgsReload.isLasm(abs)) {
                AssemblyIo.Lasm lasm = AssemblyIo.read(abs);
                if (lasm.graph == null) {
                    throw new IllegalArgumentException(abs.getFileName() + " has no procedural workbench graph");
                }
                graph = lasm.graph;
            } else {
                throw new IllegalArgumentException("Unsupported assembly file: " + abs.getFileName());
            }
            graph.validate();
            GraphEvaluator eval = new GraphEvaluator(
                    graph,
                    new WorkbenchCli.HeadlessSources(abs.getParent()),
                    overrides == null || overrides.isEmpty() ? null : overrides);
            Object val = eval.evaluate(graph.output);
            if (!(val instanceof GraphEvaluator.Geometry geo)) {
                throw new IllegalArgumentException("Assembly output is not geometry");
            }
            AssetQaLinter.Report lint = AssetQaLinter.lint(geo, new Origin(List.of(), graph.output), includeStructural);
            long ms = (System.nanoTime() - start) / 1_000_000L;
            ReloadResult res = new ReloadResult(placementId, abs, geo, lint, ms, null);
            listener.onReload(res);
            return res;
        } catch (Throwable ex) {
            long ms = (System.nanoTime() - start) / 1_000_000L;
            String msg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            ReloadResult res = new ReloadResult(placementId, abs, null, null, ms, msg);
            listener.onReload(res);
            return res;
        }
    }

    private void scheduleReload(Entry entry) {
        ScheduledFuture<?> prev = pending.remove(entry.placementId());
        if (prev != null) prev.cancel(false);
        ScheduledFuture<?> next = worker.schedule(
                () -> reloadFile(entry.placementId(), entry.file(), entry.overrides()),
                debounceMs,
                TimeUnit.MILLISECONDS);
        pending.put(entry.placementId(), next);
    }

    private void ensureWatcherStarted() throws IOException {
        if (watchService != null) return;
        watchService = FileSystems.getDefault().newWatchService();
        watchThread = new Thread(this::watchLoop, "vitruvius-watch-service");
        watchThread.setDaemon(true);
        watchThread.start();
    }

    private void watchLoop() {
        while (!closed) {
            WatchKey key;
            try {
                key = watchService.take();
            } catch (InterruptedException | ClosedWatchServiceException e) {
                return;
            }
            Path dir = (Path) key.watchable();
            Set<String> ids = placementsByDir.get(dir);
            if (ids != null && !ids.isEmpty()) {
                List<Path> touched = new ArrayList<>();
                for (WatchEvent<?> ev : key.pollEvents()) {
                    if (ev.kind() == StandardWatchEventKinds.OVERFLOW) continue;
                    Object ctx = ev.context();
                    if (ctx instanceof Path rel) touched.add(dir.resolve(rel).toAbsolutePath().normalize());
                }
                for (String id : ids) {
                    Entry e = byPlacement.get(id);
                    if (e != null && touched.contains(e.file())) {
                        scheduleReload(e);
                    }
                }
            }
            if (!key.reset()) {
                keysByDir.remove(dir);
            }
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        pending.values().forEach(f -> f.cancel(false));
        pending.clear();
        keysByDir.values().forEach(WatchKey::cancel);
        keysByDir.clear();
        placementsByDir.clear();
        byPlacement.clear();
        if (watchService != null) {
            try { watchService.close(); } catch (IOException ignored) {}
            watchService = null;
        }
        worker.shutdownNow();
    }
}
