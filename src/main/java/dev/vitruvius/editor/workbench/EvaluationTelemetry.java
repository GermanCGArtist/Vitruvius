package dev.vitruvius.editor.workbench;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe per-evaluation telemetry collector for graph evaluation, caching, disk IO, and phase timings.
 * Call {@link #snapshot()} to obtain an immutable view safe to pass across threads or into perf monitors.
 */
public final class EvaluationTelemetry {
    public record Snapshot(
            long generation,
            boolean draft,
            long cacheHits,
            long cacheMisses,
            long regeneratedNodes,
            long skippedBranches,
            long cancellations,
            long diskWrites,
            long skippedDiskWrites,
            long evalNanos,
            long splitNanos,
            long writeNanos
    ) {
        public long totalNanos() {
            return evalNanos + splitNanos + writeNanos;
        }
    }

    private final long generation;
    private final boolean draft;
    private final AtomicLong cacheHits = new AtomicLong();
    private final AtomicLong cacheMisses = new AtomicLong();
    private final AtomicLong regeneratedNodes = new AtomicLong();
    private final AtomicLong skippedBranches = new AtomicLong();
    private final AtomicLong cancellations = new AtomicLong();
    private final AtomicLong diskWrites = new AtomicLong();
    private final AtomicLong skippedDiskWrites = new AtomicLong();
    private final AtomicLong evalNanos = new AtomicLong();
    private final AtomicLong splitNanos = new AtomicLong();
    private final AtomicLong writeNanos = new AtomicLong();

    public EvaluationTelemetry() {
        this(0L, false);
    }

    public EvaluationTelemetry(long generation, boolean draft) {
        this.generation = generation;
        this.draft = draft;
    }

    public long generation() { return generation; }
    public boolean draft() { return draft; }

    public void recordCacheHit() { cacheHits.incrementAndGet(); }
    public void recordCacheMiss() { cacheMisses.incrementAndGet(); }
    public void recordRegeneratedNode() { regeneratedNodes.incrementAndGet(); }
    public void recordSkippedBranch() { skippedBranches.incrementAndGet(); }
    public void recordSkippedBranches(long count) { if (count > 0) skippedBranches.addAndGet(count); }
    public void recordCancellation() { cancellations.incrementAndGet(); }
    public void recordDiskWrite() { diskWrites.incrementAndGet(); }
    public void recordSkippedDiskWrite() { skippedDiskWrites.incrementAndGet(); }
    public void addEvalNanos(long nanos) { if (nanos > 0) evalNanos.addAndGet(nanos); }
    public void addSplitNanos(long nanos) { if (nanos > 0) splitNanos.addAndGet(nanos); }
    public void addWriteNanos(long nanos) { if (nanos > 0) writeNanos.addAndGet(nanos); }

    public long cacheHits() { return cacheHits.get(); }
    public long cacheMisses() { return cacheMisses.get(); }
    public long regeneratedNodes() { return regeneratedNodes.get(); }
    public long skippedBranches() { return skippedBranches.get(); }
    public long cancellations() { return cancellations.get(); }
    public long diskWrites() { return diskWrites.get(); }
    public long skippedDiskWrites() { return skippedDiskWrites.get(); }
    public long evalNanos() { return evalNanos.get(); }
    public long splitNanos() { return splitNanos.get(); }
    public long writeNanos() { return writeNanos.get(); }

    public Snapshot snapshot() {
        return new Snapshot(
                generation,
                draft,
                cacheHits.get(),
                cacheMisses.get(),
                regeneratedNodes.get(),
                skippedBranches.get(),
                cancellations.get(),
                diskWrites.get(),
                skippedDiskWrites.get(),
                evalNanos.get(),
                splitNanos.get(),
                writeNanos.get()
        );
    }
}
