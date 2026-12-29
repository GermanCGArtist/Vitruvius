package dev.vitruvius.editor.assets;

import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.workbench.GraphEvaluator;
import dev.vitruvius.editor.workbench.PreviewImage;
import dev.vitruvius.editor.workbench.ProceduralAssets;
import dev.vitruvius.editor.workbench.WorkbenchFiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Off-thread, cancellable catalog preview regenerator for procedural {@code .lasm} assemblies.
 *
 * <p>Never triggered automatically when browsing folders. Preserves existing valid custom artwork
 * unless {@code overwriteCustom} is explicitly requested by the user.
 */
public final class PreviewRegenerator {
    private PreviewRegenerator() {}

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Vitruvius preview regenerator");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    public static final class Job {
        private final int total;
        private final AtomicInteger done = new AtomicInteger();
        private final AtomicInteger regenerated = new AtomicInteger();
        private final AtomicInteger skipped = new AtomicInteger();
        private final AtomicInteger failed = new AtomicInteger();
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final AtomicBoolean running = new AtomicBoolean(true);
        private final CountDownLatch latch = new CountDownLatch(1);
        private volatile String currentName = "";
        private volatile String lastError = "";

        Job(int total) {
            this.total = total;
        }

        public int total() { return total; }
        public int done() { return done.get(); }
        public int regenerated() { return regenerated.get(); }
        public int skipped() { return skipped.get(); }
        public int failed() { return failed.get(); }
        public boolean running() { return running.get(); }
        public boolean cancelled() { return cancelled.get(); }
        public String currentName() { return currentName; }
        public String lastError() { return lastError; }
        public void cancel() { cancelled.set(true); }

        public void awaitCompletion() throws InterruptedException {
            latch.await();
        }
    }

    /** Starts an asynchronous regeneration job for the given {@code .lasm} files. */
    public static Job start(List<Path> targets, boolean overwriteCustom, ThumbnailCache cache) {
        List<Path> copy = List.copyOf(targets == null ? List.of() : targets);
        Job job = new Job(copy.size());
        if (copy.isEmpty()) {
            job.running.set(false);
            job.latch.countDown();
            return job;
        }
        WORKER.submit(() -> {
            try {
                for (Path file : copy) {
                    if (job.cancelled.get()) break;
                    job.currentName = file.getFileName().toString();
                    try {
                        if (!overwriteCustom && hasValidExistingPreview(file)) {
                            job.skipped.incrementAndGet();
                        } else {
                            regenerateOne(file, job);
                            if (cache != null) cache.invalidate(file);
                            job.regenerated.incrementAndGet();
                        }
                    } catch (IOException | RuntimeException ex) {
                        job.failed.incrementAndGet();
                        job.lastError = file.getFileName() + ": " + ex.getMessage();
                    } finally {
                        job.done.incrementAndGet();
                    }
                }
            } finally {
                job.running.set(false);
                job.currentName = "";
                job.latch.countDown();
            }
        });
        return job;
    }

    private static boolean hasValidExistingPreview(Path lasmFile) {
        String name = lasmFile.getFileName().toString();
        boolean isDedicated = name.equalsIgnoreCase(ProceduralAssets.DEFINITION);
        Path target = isDedicated
                ? lasmFile.resolveSibling(ProceduralAssets.PREVIEW)
                : lasmFile.resolveSibling(name.substring(0, name.length() - 5) + ".png");
        if (ThumbnailPolicy.readPng(target).ok()) return true;
        if (isDedicated) {
            try {
                AssemblyIo.Lasm lasm = AssemblyIo.read(lasmFile);
                if (lasm.extra != null && lasm.extra.has("asset") && lasm.extra.get("asset").isJsonObject()) {
                    if (lasm.extra.getAsJsonObject("asset").has("captured") && Files.isRegularFile(target)) {
                        return true;
                    }
                }
            } catch (IOException | RuntimeException ignored) {}
        }
        return false;
    }

    private static void regenerateOne(Path lasmFile, Job job) throws IOException {
        AssemblyIo.Lasm lasm = AssemblyIo.read(lasmFile);
        if (lasm.graph == null) throw new IOException("No procedural graph to render");
        var eval = new GraphEvaluator(lasm.graph, new WorkbenchFiles(lasmFile.getParent()))
                .cancelWhen(job.cancelled::get);
        var geo = eval.geometry(lasm.graph.output);
        if (job.cancelled.get()) return;
        byte[] raw = PreviewImage.render(geo, PreviewImage.View.ISO_SE, ThumbnailPolicy.TARGET_MAX_DIM);
        byte[] normalized = ThumbnailPolicy.normalizeForWrite(raw);

        String name = lasmFile.getFileName().toString();
        Path out = name.equalsIgnoreCase(ProceduralAssets.DEFINITION)
                ? lasmFile.resolveSibling(ProceduralAssets.PREVIEW)
                : lasmFile.resolveSibling(name.substring(0, name.length() - 5) + ".png");
        Files.createDirectories(out.getParent());
        Path tmp = Files.createTempFile(out.getParent(), ".preview-", ".tmp");
        try {
            Files.write(tmp, normalized);
            Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
