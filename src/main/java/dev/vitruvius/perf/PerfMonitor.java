package dev.vitruvius.perf;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.BufferedWriter;
import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Core, Minecraft-free performance monitor with fixed-slot ring buffers (zero hot-path allocation),
 * live counters, async event log, spike flight recorder, Workbench node timings, GC/memory polling,
 * and Perfetto / Chrome Trace JSON export.
 */
public final class PerfMonitor {
    public static final int HISTORY_FRAMES = 300;
    public static final int HISTORY_TICKS = 200;
    public static final int HISTORY_PREVIEW_LATENCY = 200;
    public static final int MAX_EVENTS = 512;
    public static final int MAX_SPIKES = 20;
    public static final int MAX_TRACE_SPANS = 100_000;
    public static final int MAX_WORKBENCH_NODES = 100;

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final PerfMonitor INSTANCE = new PerfMonitor();

    public record SlotStats(
            PerfSlot slot,
            double avgMs,
            double p95Ms,
            double p99Ms,
            double maxMs,
            double lastMs,
            double avgCalls,
            double pctOfTotal
    ) {}

    public record PerfEvent(
            long timestampMs,
            String category,
            String label,
            String threadName,
            long durationNs,
            int workUnits
    ) {}

    public record WorkbenchNodeSample(
            String id,
            String name,
            String op,
            int blocks,
            int cuts,
            int regions,
            long ownNanos
    ) {}

    public record WorkbenchEvalSnapshot(
            long timestampMs,
            String graphName,
            long totalNanos,
            int totalNodes,
            int totalBlocks,
            List<WorkbenchNodeSample> slowestNodes
    ) {}

    public record MemorySnapshot(
            long heapUsedBytes,
            long heapMaxBytes,
            double allocRateMbPerSec,
            long gcCount,
            long gcTimeMs,
            long recentGcPauseMs
    ) {}

    public record SpikeRecord(
            long timestampMs,
            PerfSlot.Group group,
            long totalNs,
            long wallIntervalNs,
            long[] slotNs,
            int drawCalls,
            int cachedSections
    ) {
        public PerfSlot topSlot() {
            PerfSlot best = null;
            long bestNs = -1L;
            for (PerfSlot s : PerfSlot.VALUES) {
                if (s.group != group) continue;
                long ns = slotNs[s.ordinal()];
                if (ns > bestNs) {
                    bestNs = ns;
                    best = s;
                }
            }
            return best;
        }
    }

    public record TraceSpan(
            String name,
            String category,
            long startNs,
            long durNs,
            long tid,
            String threadName,
            int workUnits
    ) {}

    public record ExportResult(Path path, int spanCount, double durationSec) {}

    private static final class RingBuffer {
        final int capacity;
        final PerfSlot.Group group;
        final long[][] durations;
        final int[][] calls;
        final long[] wallIntervals;
        final long[] totals;
        final long[] peakNs = new long[PerfSlot.COUNT];
        long peakTotalNs;
        long peakWallNs;
        int head;
        int size;

        RingBuffer(int capacity, PerfSlot.Group group) {
            this.capacity = capacity;
            this.group = group;
            this.durations = new long[capacity][PerfSlot.COUNT];
            this.calls = new int[capacity][PerfSlot.COUNT];
            this.wallIntervals = new long[capacity];
            this.totals = new long[capacity];
        }

        long commit(long[] curNs, int[] curCalls, long wallIntervalNs) {
            long total = 0L;
            long[] dstDur = durations[head];
            int[] dstCalls = calls[head];
            for (int i = 0; i < PerfSlot.COUNT; i++) {
                long d = curNs[i];
                dstDur[i] = d;
                dstCalls[i] = curCalls[i];
                if (PerfSlot.VALUES[i].group == group) {
                    total += d;
                    if (d > peakNs[i]) peakNs[i] = d;
                }
            }
            totals[head] = total;
            wallIntervals[head] = wallIntervalNs;
            if (total > peakTotalNs) peakTotalNs = total;
            if (wallIntervalNs > peakWallNs) peakWallNs = wallIntervalNs;
            head = (head + 1) % capacity;
            if (size < capacity) size++;
            return total;
        }

        void resetPeaks() {
            Arrays.fill(peakNs, 0L);
            peakTotalNs = 0L;
            peakWallNs = 0L;
            head = 0;
            size = 0;
        }
    }

    private final Object lock = new Object();

    private final RingBuffer frameRing = new RingBuffer(HISTORY_FRAMES, PerfSlot.Group.FRAME);
    private final RingBuffer tickRing = new RingBuffer(HISTORY_TICKS, PerfSlot.Group.TICK);

    private final long[] curFrameNs = new long[PerfSlot.COUNT];
    private final int[] curFrameCalls = new int[PerfSlot.COUNT];
    private long lastFrameStartNs;
    private long curFrameWallNs;
    private boolean frameOpen;

    private final long[] curTickNs = new long[PerfSlot.COUNT];
    private final int[] curTickCalls = new int[PerfSlot.COUNT];
    private long lastTickStartNs;
    private long curTickWallNs;

    private final AtomicLongArray counters = new AtomicLongArray(PerfCounter.COUNT);

    private final PerfEvent[] events = new PerfEvent[MAX_EVENTS];
    private int eventHead;
    private int eventSize;

    private final SpikeRecord[] spikes = new SpikeRecord[MAX_SPIKES];
    private int spikeHead;
    private int spikeSize;

    private volatile boolean paused;
    private volatile Thread renderThread;
    private volatile long frameSpikeThresholdNs = 16_000_000L;
    private volatile long tickSpikeThresholdNs = 25_000_000L;

    private volatile WorkbenchEvalSnapshot lastWorkbenchEval;

    private final long[] previewLatencyNs = new long[HISTORY_PREVIEW_LATENCY];
    private int previewLatencyHead;
    private int previewLatencySize;
    private long previewLatencyPeakNs;
    private long lastDraftLatencyNs;
    private long lastFullLatencyNs;

    // Memory / GC polling (throttled to >= 500ms)
    private long lastMemPollNs;
    private long prevHeapUsed;
    private long prevGcCount;
    private long prevGcTimeMs;
    private MemorySnapshot cachedMemory = new MemorySnapshot(0L, 0L, 0.0, 0L, 0L, 0L);

    // Tracing state
    private volatile boolean tracing;
    private volatile long traceStartNs;
    private volatile long traceEndNs;
    private volatile long traceActualEndNs;
    private final List<TraceSpan> traceSpans = new ArrayList<>();

    public static PerfMonitor get() {
        return INSTANCE;
    }

    PerfMonitor() {}

    public static long begin() {
        return System.nanoTime();
    }

    public void end(PerfSlot slot, long startNs) {
        long now = System.nanoTime();
        record(slot, now - startNs, startNs);
    }

    public void record(PerfSlot slot, long durationNs) {
        long now = System.nanoTime();
        record(slot, durationNs, now - Math.max(0L, durationNs));
    }

    public void record(PerfSlot slot, long durationNs, long startNs) {
        if (slot == null) return;
        long dur = Math.max(0L, durationNs);
        int idx = slot.ordinal();
        if (slot.group == PerfSlot.Group.FRAME) {
            curFrameNs[idx] += dur;
            curFrameCalls[idx]++;
        } else {
            curTickNs[idx] += dur;
            curTickCalls[idx]++;
        }
        if (tracing) {
            appendTraceSpan(slot.label, slot.group == PerfSlot.Group.FRAME ? "frame" : "tick", startNs, dur, 0);
        }
    }

    public void beginFrame() {
        renderThread = Thread.currentThread();
        long now = System.nanoTime();
        if (frameOpen) {
            endFrame();
        }
        if (lastFrameStartNs != 0L) {
            curFrameWallNs = Math.max(0L, now - lastFrameStartNs);
        } else {
            curFrameWallNs = 0L;
        }
        lastFrameStartNs = now;
        Arrays.fill(curFrameNs, 0L);
        Arrays.fill(curFrameCalls, 0);
        frameOpen = true;
    }

    public void endFrame() {
        if (!frameOpen) return;
        frameOpen = false;
        long now = System.nanoTime();
        if (tracing && now >= traceEndNs) {
            stopTrace();
        }
        if (!paused) {
            long total;
            long[] spikeCopy = null;
            synchronized (lock) {
                total = frameRing.commit(curFrameNs, curFrameCalls, curFrameWallNs);
                if (total >= frameSpikeThresholdNs) {
                    spikeCopy = Arrays.copyOf(curFrameNs, PerfSlot.COUNT);
                    recordSpikeLocked(PerfSlot.Group.FRAME, total, curFrameWallNs, spikeCopy);
                }
            }
        }
        Arrays.fill(curFrameNs, 0L);
        Arrays.fill(curFrameCalls, 0);
    }

    public void endTick() {
        long now = System.nanoTime();
        curTickWallNs = lastTickStartNs == 0L ? 0L : Math.max(0L, now - lastTickStartNs);
        lastTickStartNs = now;
        if (tracing && now >= traceEndNs) {
            stopTrace();
        }
        if (!paused) {
            synchronized (lock) {
                long total = tickRing.commit(curTickNs, curTickCalls, curTickWallNs);
                if (total >= tickSpikeThresholdNs) {
                    recordSpikeLocked(PerfSlot.Group.TICK, total, curTickWallNs, Arrays.copyOf(curTickNs, PerfSlot.COUNT));
                }
            }
        }
        Arrays.fill(curTickNs, 0L);
        Arrays.fill(curTickCalls, 0);
    }

    private void recordSpikeLocked(PerfSlot.Group group, long totalNs, long wallIntervalNs, long[] slotCopy) {
        int draws = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, counters.get(PerfCounter.DRAW_CALLS.ordinal())));
        int cached = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, counters.get(PerfCounter.SECTIONS_CACHED.ordinal())));
        spikes[spikeHead] = new SpikeRecord(System.currentTimeMillis(), group, totalNs, wallIntervalNs, slotCopy, draws, cached);
        spikeHead = (spikeHead + 1) % MAX_SPIKES;
        if (spikeSize < MAX_SPIKES) spikeSize++;
    }

    public void setPaused(boolean paused) {
        this.paused = paused;
    }

    public boolean isPaused() {
        return paused;
    }

    public void setFrameSpikeThresholdMs(double ms) {
        this.frameSpikeThresholdNs = (long) (Math.max(1.0, ms) * 1_000_000.0);
    }

    public double frameSpikeThresholdMs() {
        return frameSpikeThresholdNs / 1e6;
    }

    public void setTickSpikeThresholdMs(double ms) {
        this.tickSpikeThresholdNs = (long) (Math.max(1.0, ms) * 1_000_000.0);
    }

    public double tickSpikeThresholdMs() {
        return tickSpikeThresholdNs / 1e6;
    }

    public void resetPeaks() {
        synchronized (lock) {
            frameRing.resetPeaks();
            tickRing.resetPeaks();
            Arrays.fill(spikes, null);
            spikeHead = 0;
            spikeSize = 0;
            Arrays.fill(events, null);
            eventHead = 0;
            eventSize = 0;
            Arrays.fill(previewLatencyNs, 0L);
            previewLatencyHead = 0;
            previewLatencySize = 0;
            previewLatencyPeakNs = 0L;
            lastDraftLatencyNs = 0L;
            lastFullLatencyNs = 0L;
        }
    }

    // ------------------------------------------------------------------ Preview latency

    public void recordPreviewLatency(long durationNs, boolean draft) {
        long dur = Math.max(0L, durationNs);
        synchronized (lock) {
            previewLatencyNs[previewLatencyHead] = dur;
            previewLatencyHead = (previewLatencyHead + 1) % HISTORY_PREVIEW_LATENCY;
            if (previewLatencySize < HISTORY_PREVIEW_LATENCY) previewLatencySize++;
            if (dur > previewLatencyPeakNs) previewLatencyPeakNs = dur;
            if (draft) lastDraftLatencyNs = dur;
            else lastFullLatencyNs = dur;
        }
    }

    public double avgPreviewLatencyMs() {
        synchronized (lock) {
            if (previewLatencySize == 0) return 0.0;
            double sum = 0.0;
            for (int i = 0; i < previewLatencySize; i++) sum += previewLatencyNs[i];
            return (sum / previewLatencySize) / 1e6;
        }
    }

    public double p95PreviewLatencyMs() {
        synchronized (lock) {
            return percentilePositive(previewLatencyNs, previewLatencySize, 0.95) / 1e6;
        }
    }

    public double maxPreviewLatencyMs() {
        synchronized (lock) {
            return previewLatencyPeakNs / 1e6;
        }
    }

    public int previewLatencySampleCount() {
        synchronized (lock) {
            return previewLatencySize;
        }
    }

    // ------------------------------------------------------------------ Counters

    public void setCounter(PerfCounter counter, long value) {
        counters.set(counter.ordinal(), value);
    }

    public void addCounter(PerfCounter counter, long delta) {
        counters.addAndGet(counter.ordinal(), delta);
    }

    public void incCounter(PerfCounter counter) {
        counters.incrementAndGet(counter.ordinal());
    }

    public long getCounter(PerfCounter counter) {
        return counters.get(counter.ordinal());
    }

    // ------------------------------------------------------------------ Events

    public void recordEvent(String category, String label, long startNs, long durationNs, int workUnits) {
        long dur = Math.max(0L, durationNs);
        String threadName = Thread.currentThread().getName();
        String cat = category == null ? "general" : category;
        String lbl = label == null ? "" : label;
        PerfEvent ev = new PerfEvent(System.currentTimeMillis(), cat, lbl, threadName, dur, workUnits);
        synchronized (lock) {
            events[eventHead] = ev;
            eventHead = (eventHead + 1) % MAX_EVENTS;
            if (eventSize < MAX_EVENTS) eventSize++;
        }
        if (tracing) {
            appendTraceSpan(lbl, cat, startNs, dur, workUnits);
        }
    }

    public List<PerfEvent> recentEvents(int limit) {
        synchronized (lock) {
            int count = Math.min(eventSize, Math.max(0, limit));
            List<PerfEvent> out = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                int idx = (eventHead - 1 - i + MAX_EVENTS) % MAX_EVENTS;
                PerfEvent e = events[idx];
                if (e != null) out.add(e);
            }
            return out;
        }
    }

    public List<SpikeRecord> recentSpikes() {
        synchronized (lock) {
            List<SpikeRecord> out = new ArrayList<>(spikeSize);
            for (int i = 0; i < spikeSize; i++) {
                int idx = (spikeHead - 1 - i + MAX_SPIKES) % MAX_SPIKES;
                SpikeRecord s = spikes[idx];
                if (s != null) out.add(s);
            }
            return out;
        }
    }

    // ------------------------------------------------------------------ Workbench evals

    public void recordWorkbenchEval(String graphName, long totalNanos, List<WorkbenchNodeSample> nodes) {
        List<WorkbenchNodeSample> sorted = new ArrayList<>(nodes == null ? List.of() : nodes);
        sorted.sort(Comparator.comparingLong(WorkbenchNodeSample::ownNanos).reversed());
        int totalBlocks = 0;
        for (WorkbenchNodeSample n : sorted) {
            if (n.blocks() > 0) totalBlocks += n.blocks();
        }
        if (sorted.size() > MAX_WORKBENCH_NODES) {
            sorted = new ArrayList<>(sorted.subList(0, MAX_WORKBENCH_NODES));
        }
        String name = (graphName == null || graphName.isBlank()) ? "(untitled)" : graphName;
        lastWorkbenchEval = new WorkbenchEvalSnapshot(
                System.currentTimeMillis(),
                name,
                Math.max(0L, totalNanos),
                nodes == null ? 0 : nodes.size(),
                totalBlocks,
                List.copyOf(sorted)
        );
    }

    public WorkbenchEvalSnapshot lastWorkbenchEval() {
        return lastWorkbenchEval;
    }

    // ------------------------------------------------------------------ Memory & GC

    public MemorySnapshot memorySnapshot() {
        long now = System.nanoTime();
        synchronized (lock) {
            if (lastMemPollNs != 0L && now - lastMemPollNs < 500_000_000L) {
                return cachedMemory;
            }
            Runtime rt = Runtime.getRuntime();
            long used = Math.max(0L, rt.totalMemory() - rt.freeMemory());
            long max = Math.max(used, rt.maxMemory());

            long gcCount = 0L;
            long gcTimeMs = 0L;
            for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
                long c = bean.getCollectionCount();
                long t = bean.getCollectionTime();
                if (c > 0L) gcCount += c;
                if (t > 0L) gcTimeMs += t;
            }

            double allocRateMbPerSec = 0.0;
            long recentGcPauseMs = 0L;
            if (lastMemPollNs != 0L) {
                double dtSec = (now - lastMemPollNs) / 1e9;
                if (dtSec > 0.01 && used > prevHeapUsed) {
                    allocRateMbPerSec = ((used - prevHeapUsed) / (1024.0 * 1024.0)) / dtSec;
                }
                if (gcTimeMs > prevGcTimeMs) {
                    recentGcPauseMs = gcTimeMs - prevGcTimeMs;
                }
            }
            lastMemPollNs = now;
            prevHeapUsed = used;
            prevGcCount = gcCount;
            prevGcTimeMs = gcTimeMs;
            cachedMemory = new MemorySnapshot(used, max, allocRateMbPerSec, gcCount, gcTimeMs, recentGcPauseMs);
            return cachedMemory;
        }
    }

    // ------------------------------------------------------------------ Stats

    public List<SlotStats> frameStats() {
        synchronized (lock) {
            return computeStatsLocked(frameRing);
        }
    }

    public List<SlotStats> tickStats() {
        synchronized (lock) {
            return computeStatsLocked(tickRing);
        }
    }

    private static List<SlotStats> computeStatsLocked(RingBuffer ring) {
        int n = ring.size;
        double sumAll = 0.0;
        double[] sums = new double[PerfSlot.COUNT];
        for (int i = 0; i < n; i++) {
            for (PerfSlot s : PerfSlot.VALUES) {
                if (s.group != ring.group) continue;
                int si = s.ordinal();
                sums[si] += ring.durations[i][si];
                sumAll += ring.durations[i][si];
            }
        }

        List<SlotStats> out = new ArrayList<>();
        long[] scratch = new long[Math.max(1, n)];
        int lastIdx = n == 0 ? 0 : (ring.head - 1 + ring.capacity) % ring.capacity;
        for (PerfSlot s : PerfSlot.VALUES) {
            if (s.group != ring.group) continue;
            int si = s.ordinal();
            if (n == 0) {
                out.add(new SlotStats(s, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0));
                continue;
            }
            double callSum = 0.0;
            for (int i = 0; i < n; i++) {
                scratch[i] = ring.durations[i][si];
                callSum += ring.calls[i][si];
            }
            Arrays.sort(scratch, 0, n);
            double avgMs = (sums[si] / n) / 1e6;
            double p95Ms = percentile(scratch, n, 0.95) / 1e6;
            double p99Ms = percentile(scratch, n, 0.99) / 1e6;
            double maxMs = ring.peakNs[si] / 1e6;
            double lastMs = ring.durations[lastIdx][si] / 1e6;
            double avgCalls = callSum / n;
            double pct = sumAll > 0.0 ? (sums[si] / sumAll) * 100.0 : 0.0;
            out.add(new SlotStats(s, avgMs, p95Ms, p99Ms, maxMs, lastMs, avgCalls, pct));
        }
        return out;
    }

    private static long percentile(long[] sorted, int n, double q) {
        if (n <= 0) return 0L;
        int idx = (int) Math.ceil(q * n) - 1;
        idx = Math.max(0, Math.min(n - 1, idx));
        return sorted[idx];
    }

    /** Oldest-to-newest total Vitruvius frame ms history. */
    public float[] frameHistoryTotalsMs() {
        synchronized (lock) {
            int n = frameRing.size;
            float[] out = new float[n];
            int start = (frameRing.head - n + frameRing.capacity) % frameRing.capacity;
            for (int i = 0; i < n; i++) {
                out[i] = frameRing.totals[(start + i) % frameRing.capacity] / 1e6f;
            }
            return out;
        }
    }

    /** Oldest-to-newest per-slot frame ms history indexed by {@code [slot.ordinal()][sampleIndex]}. */
    public float[][] frameHistoryBySlotMs() {
        synchronized (lock) {
            int n = frameRing.size;
            float[][] out = new float[PerfSlot.COUNT][n];
            int start = (frameRing.head - n + frameRing.capacity) % frameRing.capacity;
            for (int i = 0; i < n; i++) {
                long[] row = frameRing.durations[(start + i) % frameRing.capacity];
                for (PerfSlot s : PerfSlot.VALUES) {
                    if (s.group != PerfSlot.Group.FRAME) continue;
                    out[s.ordinal()][i] = row[s.ordinal()] / 1e6f;
                }
            }
            return out;
        }
    }

    public int frameSampleCount() {
        synchronized (lock) {
            return frameRing.size;
        }
    }

    public double avgFrameMs() {
        synchronized (lock) {
            return avgPositive(frameRing.wallIntervals, frameRing.size) / 1e6;
        }
    }

    public double p95FrameMs() {
        synchronized (lock) {
            return percentilePositive(frameRing.wallIntervals, frameRing.size, 0.95) / 1e6;
        }
    }

    public double p99FrameMs() {
        synchronized (lock) {
            return percentilePositive(frameRing.wallIntervals, frameRing.size, 0.99) / 1e6;
        }
    }

    public double maxFrameMs() {
        synchronized (lock) {
            return frameRing.peakWallNs / 1e6;
        }
    }

    public double avgFps() {
        double ms = avgFrameMs();
        return ms > 0.001 ? 1000.0 / ms : 0.0;
    }

    public double avgVitruviusFrameMs() {
        synchronized (lock) {
            if (frameRing.size == 0) return 0.0;
            double sum = 0.0;
            for (int i = 0; i < frameRing.size; i++) sum += frameRing.totals[i];
            return (sum / frameRing.size) / 1e6;
        }
    }

    public double otherFrameMs() {
        return Math.max(0.0, avgFrameMs() - avgVitruviusFrameMs());
    }

    public double avgVitruviusTickMs() {
        synchronized (lock) {
            if (tickRing.size == 0) return 0.0;
            double sum = 0.0;
            for (int i = 0; i < tickRing.size; i++) sum += tickRing.totals[i];
            return (sum / tickRing.size) / 1e6;
        }
    }

    private static double avgPositive(long[] arr, int n) {
        double sum = 0.0;
        int count = 0;
        for (int i = 0; i < n; i++) {
            if (arr[i] > 0L) {
                sum += arr[i];
                count++;
            }
        }
        return count == 0 ? 0.0 : sum / count;
    }

    private static long percentilePositive(long[] arr, int n, double q) {
        long[] tmp = new long[n];
        int count = 0;
        for (int i = 0; i < n; i++) {
            if (arr[i] > 0L) tmp[count++] = arr[i];
        }
        if (count == 0) return 0L;
        Arrays.sort(tmp, 0, count);
        return percentile(tmp, count, q);
    }

    public String summaryLine() {
        MemorySnapshot mem = memorySnapshot();
        return String.format(
                Locale.ROOT,
                "fps=%.1f frameAvg=%.2fms frameP95=%.2fms vitFrame=%.2fms otherFrame=%.2fms vitTick=%.2fms previewAvg=%.2fms previewP95=%.2fms draws=%d cached=%d vram=%.1fMB heap=%d/%dMB gc=%d",
                avgFps(),
                avgFrameMs(),
                p95FrameMs(),
                avgVitruviusFrameMs(),
                otherFrameMs(),
                avgVitruviusTickMs(),
                avgPreviewLatencyMs(),
                p95PreviewLatencyMs(),
                getCounter(PerfCounter.DRAW_CALLS),
                getCounter(PerfCounter.SECTIONS_CACHED),
                getCounter(PerfCounter.VRAM_BYTES) / (1024.0 * 1024.0),
                mem.heapUsedBytes() / (1024L * 1024L),
                mem.heapMaxBytes() / (1024L * 1024L),
                mem.gcCount()
        );
    }

    // ------------------------------------------------------------------ Perfetto / Chrome Trace export

    public void startTrace(int durationSeconds) {
        int clamped = Math.max(1, Math.min(120, durationSeconds));
        long now = System.nanoTime();
        synchronized (lock) {
            traceSpans.clear();
            traceStartNs = now;
            traceEndNs = now + clamped * 1_000_000_000L;
            traceActualEndNs = 0L;
            tracing = true;
        }
    }

    public void stopTrace() {
        synchronized (lock) {
            if (tracing) {
                tracing = false;
                traceActualEndNs = System.nanoTime();
            }
        }
    }

    public boolean isTracing() {
        return tracing;
    }

    public double traceRemainingSec() {
        if (!tracing) return 0.0;
        return Math.max(0.0, (traceEndNs - System.nanoTime()) / 1e9);
    }

    public int traceSpanCount() {
        synchronized (lock) {
            return traceSpans.size();
        }
    }

    private void appendTraceSpan(String name, String category, long startNs, long durNs, int workUnits) {
        Thread t = Thread.currentThread();
        long tid = t.threadId();
        String tName = t.getName();
        synchronized (lock) {
            if (!tracing || traceSpans.size() >= MAX_TRACE_SPANS) return;
            traceSpans.add(new TraceSpan(name, category, startNs, durNs, tid, tName, workUnits));
        }
    }

    public ExportResult exportTraceJson(Path path) throws IOException {
        List<TraceSpan> snapshot;
        long baseNs;
        long endNs;
        synchronized (lock) {
            if (tracing) {
                tracing = false;
                traceActualEndNs = System.nanoTime();
            }
            snapshot = new ArrayList<>(traceSpans);
            baseNs = traceStartNs;
            endNs = traceActualEndNs > baseNs ? traceActualEndNs : System.nanoTime();
        }
        if (path.getParent() != null) {
            Files.createDirectories(path.getParent());
        }

        Map<Long, String> threads = new LinkedHashMap<>();
        for (TraceSpan s : snapshot) {
            threads.putIfAbsent(s.tid(), s.threadName());
        }

        try (BufferedWriter w = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
            w.write("{\"traceEvents\":[");
            boolean first = true;

            // Process name metadata
            JsonObject procMeta = new JsonObject();
            procMeta.addProperty("name", "process_name");
            procMeta.addProperty("ph", "M");
            procMeta.addProperty("pid", 1);
            JsonObject procArgs = new JsonObject();
            procArgs.addProperty("name", "Vitruvius");
            procMeta.add("args", procArgs);
            w.write(GSON.toJson(procMeta));
            first = false;

            // Thread name metadata
            for (var entry : threads.entrySet()) {
                if (!first) w.write(',');
                first = false;
                JsonObject meta = new JsonObject();
                meta.addProperty("name", "thread_name");
                meta.addProperty("ph", "M");
                meta.addProperty("pid", 1);
                meta.addProperty("tid", entry.getKey());
                JsonObject args = new JsonObject();
                args.addProperty("name", entry.getValue());
                meta.add("args", args);
                w.write(GSON.toJson(meta));
            }

            // Complete ("X") span events
            for (TraceSpan s : snapshot) {
                if (!first) w.write(',');
                first = false;
                double tsUs = Math.max(0.0, (s.startNs() - baseNs) / 1000.0);
                double durUs = Math.max(0.001, s.durNs() / 1000.0);
                JsonObject ev = new JsonObject();
                ev.addProperty("name", s.name());
                ev.addProperty("cat", s.category());
                ev.addProperty("ph", "X");
                ev.addProperty("pid", 1);
                ev.addProperty("tid", s.tid());
                ev.addProperty("ts", Math.round(tsUs * 100.0) / 100.0);
                ev.addProperty("dur", Math.round(durUs * 100.0) / 100.0);
                if (s.workUnits() > 0) {
                    JsonObject args = new JsonObject();
                    args.addProperty("workUnits", s.workUnits());
                    ev.add("args", args);
                }
                w.write(GSON.toJson(ev));
            }
            w.write("]}");
        }
        double durationSec = Math.max(0.0, (endNs - baseNs) / 1e9);
        return new ExportResult(path, snapshot.size(), durationSec);
    }

    // ------------------------------------------------------------------ JSON snapshot

    public JsonObject snapshotJson(boolean includeEvents, boolean includeWorkbench) {
        JsonObject root = new JsonObject();

        JsonObject summary = new JsonObject();
        summary.addProperty("fps", round2(avgFps()));
        summary.addProperty("frameAvgMs", round2(avgFrameMs()));
        summary.addProperty("frameP95Ms", round2(p95FrameMs()));
        summary.addProperty("frameP99Ms", round2(p99FrameMs()));
        summary.addProperty("frameMaxMs", round2(maxFrameMs()));
        summary.addProperty("vitruviusFrameAvgMs", round2(avgVitruviusFrameMs()));
        summary.addProperty("otherFrameMs", round2(otherFrameMs()));
        summary.addProperty("vitruviusTickAvgMs", round2(avgVitruviusTickMs()));
        summary.addProperty("previewLatencyAvgMs", round2(avgPreviewLatencyMs()));
        summary.addProperty("previewLatencyP95Ms", round2(p95PreviewLatencyMs()));
        summary.addProperty("previewLatencyMaxMs", round2(maxPreviewLatencyMs()));
        summary.addProperty("previewLatencySamples", previewLatencySampleCount());
        summary.addProperty("frameSamples", frameSampleCount());
        summary.addProperty("paused", paused);
        root.add("summary", summary);

        root.add("frameSlots", slotsToJson(frameStats()));
        root.add("tickSlots", slotsToJson(tickStats()));

        JsonObject ctrObj = new JsonObject();
        for (PerfCounter c : PerfCounter.VALUES) {
            ctrObj.addProperty(c.name(), getCounter(c));
        }
        root.add("counters", ctrObj);

        MemorySnapshot mem = memorySnapshot();
        JsonObject memObj = new JsonObject();
        memObj.addProperty("heapUsedBytes", mem.heapUsedBytes());
        memObj.addProperty("heapMaxBytes", mem.heapMaxBytes());
        memObj.addProperty("allocRateMbPerSec", round2(mem.allocRateMbPerSec()));
        memObj.addProperty("gcCount", mem.gcCount());
        memObj.addProperty("gcTimeMs", mem.gcTimeMs());
        memObj.addProperty("recentGcPauseMs", mem.recentGcPauseMs());
        root.add("memory", memObj);

        JsonArray spikeArr = new JsonArray();
        for (SpikeRecord sp : recentSpikes()) {
            JsonObject so = new JsonObject();
            so.addProperty("timestampMs", sp.timestampMs());
            so.addProperty("group", sp.group().name());
            so.addProperty("totalMs", round2(sp.totalNs() / 1e6));
            so.addProperty("wallIntervalMs", round2(sp.wallIntervalNs() / 1e6));
            PerfSlot top = sp.topSlot();
            so.addProperty("topSlot", top == null ? "" : top.name());
            so.addProperty("drawCalls", sp.drawCalls());
            so.addProperty("cachedSections", sp.cachedSections());
            spikeArr.add(so);
        }
        root.add("spikes", spikeArr);

        JsonObject traceObj = new JsonObject();
        traceObj.addProperty("active", tracing);
        traceObj.addProperty("remainingSec", round2(traceRemainingSec()));
        traceObj.addProperty("spanCount", traceSpanCount());
        root.add("trace", traceObj);

        if (includeWorkbench) {
            WorkbenchEvalSnapshot wb = lastWorkbenchEval;
            if (wb != null) {
                JsonObject wo = new JsonObject();
                wo.addProperty("timestampMs", wb.timestampMs());
                wo.addProperty("graphName", wb.graphName());
                wo.addProperty("totalMs", round2(wb.totalNanos() / 1e6));
                wo.addProperty("totalNodes", wb.totalNodes());
                wo.addProperty("totalBlocks", wb.totalBlocks());
                JsonArray nodesArr = new JsonArray();
                for (WorkbenchNodeSample ns : wb.slowestNodes()) {
                    JsonObject no = new JsonObject();
                    no.addProperty("id", ns.id());
                    no.addProperty("name", ns.name());
                    no.addProperty("op", ns.op());
                    no.addProperty("ownMs", round2(ns.ownNanos() / 1e6));
                    no.addProperty("blocks", ns.blocks());
                    no.addProperty("cuts", ns.cuts());
                    no.addProperty("regions", ns.regions());
                    nodesArr.add(no);
                }
                wo.add("slowestNodes", nodesArr);
                root.add("workbench", wo);
            }
        }

        if (includeEvents) {
            JsonArray evArr = new JsonArray();
            for (PerfEvent ev : recentEvents(100)) {
                JsonObject eo = new JsonObject();
                eo.addProperty("timestampMs", ev.timestampMs());
                eo.addProperty("category", ev.category());
                eo.addProperty("label", ev.label());
                eo.addProperty("thread", ev.threadName());
                eo.addProperty("durationMs", round2(ev.durationNs() / 1e6));
                eo.addProperty("workUnits", ev.workUnits());
                evArr.add(eo);
            }
            root.add("events", evArr);
        }

        return root;
    }

    private static JsonArray slotsToJson(List<SlotStats> stats) {
        JsonArray arr = new JsonArray();
        for (SlotStats st : stats) {
            JsonObject o = new JsonObject();
            o.addProperty("id", st.slot().name());
            o.addProperty("label", st.slot().label);
            o.addProperty("avgMs", round2(st.avgMs()));
            o.addProperty("p95Ms", round2(st.p95Ms()));
            o.addProperty("p99Ms", round2(st.p99Ms()));
            o.addProperty("maxMs", round2(st.maxMs()));
            o.addProperty("lastMs", round2(st.lastMs()));
            o.addProperty("avgCalls", round2(st.avgCalls()));
            o.addProperty("pct", round2(st.pctOfTotal()));
            arr.add(o);
        }
        return arr;
    }

    void setRenderThread(Thread thread) {
        this.renderThread = thread;
    }

    /**
     * Samples the render thread's stack trace over {@code durationMs} to reveal where non-Vitruvius
     * (Minecraft / other mods / GPU wait) frame time is spent.
     */
    public JsonObject sampleRenderThread(int durationMs, int intervalMs, int topN) {
        Thread rt = this.renderThread;
        if (rt == null || !rt.isAlive()) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "Render thread not captured yet (join a world first).");
            return err;
        }
        int dur = Math.max(200, Math.min(15_000, durationMs));
        int interval = Math.max(1, Math.min(20, intervalMs));
        int limit = Math.max(5, Math.min(60, topN));

        Map<String, Integer> selfCounts = new LinkedHashMap<>();
        Map<String, Integer> inclusiveCounts = new LinkedHashMap<>();
        Map<String, Integer> modCounts = new LinkedHashMap<>();
        Map<String, Integer> stateCounts = new LinkedHashMap<>();
        int totalSamples = 0;

        long endNs = System.nanoTime() + dur * 1_000_000L;
        java.util.HashSet<String> seenMethods = new java.util.HashSet<>();
        java.util.HashSet<String> seenMods = new java.util.HashSet<>();

        while (System.nanoTime() < endNs && rt.isAlive()) {
            Thread.State state = rt.getState();
            StackTraceElement[] st = rt.getStackTrace();
            totalSamples++;
            stateCounts.merge(state.name(), 1, Integer::sum);
            if (st.length > 0) {
                String top = st[0].getClassName() + "." + st[0].getMethodName();
                selfCounts.merge(top, 1, Integer::sum);
                seenMethods.clear();
                seenMods.clear();
                for (StackTraceElement el : st) {
                    String cls = el.getClassName();
                    String key = cls + "." + el.getMethodName();
                    if (seenMethods.add(key)) {
                        inclusiveCounts.merge(key, 1, Integer::sum);
                    }
                    String mod = classifyMod(cls);
                    if (seenMods.add(mod)) {
                        modCounts.merge(mod, 1, Integer::sum);
                    }
                }
            }
            try {
                Thread.sleep(interval);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }

        JsonObject out = new JsonObject();
        out.addProperty("threadName", rt.getName());
        out.addProperty("durationMs", dur);
        out.addProperty("intervalMs", interval);
        out.addProperty("samples", totalSamples);

        JsonObject statesObj = new JsonObject();
        for (var e : stateCounts.entrySet()) {
            statesObj.addProperty(e.getKey(), e.getValue());
        }
        out.add("threadStates", statesObj);
        out.add("byMod", rankCounts(modCounts, totalSamples, 30, "mod"));
        out.add("topSelf", rankCounts(selfCounts, totalSamples, limit, "method"));
        out.add("topInclusive", rankCounts(inclusiveCounts, totalSamples, limit, "method"));
        out.add("summary", snapshotJson(false, false).getAsJsonObject("summary"));
        return out;
    }

    private static JsonArray rankCounts(Map<String, Integer> counts, int total, int limit, String keyName) {
        List<Map.Entry<String, Integer>> list = new ArrayList<>(counts.entrySet());
        list.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        JsonArray arr = new JsonArray();
        int n = Math.min(limit, list.size());
        for (int i = 0; i < n; i++) {
            var e = list.get(i);
            JsonObject o = new JsonObject();
            o.addProperty(keyName, e.getKey());
            o.addProperty("samples", e.getValue());
            o.addProperty("pct", total > 0 ? round2((e.getValue() * 100.0) / total) : 0.0);
            arr.add(o);
        }
        return arr;
    }

    private static String classifyMod(String className) {
        if (className.startsWith("dev.vitruvius.")) return "vitruvius";
        if (className.startsWith("dev.liskov.")) return "liskov";
        if (className.startsWith("dev.neurath.")) return "neurath";
        if (className.startsWith("com.seibel.distanthorizons.")) return "distant_horizons";
        if (className.startsWith("net.caffeinemc.mods.sodium.")) return "sodium";
        if (className.startsWith("fi.dy.masa.")) return "litematica_malilib";
        if (className.startsWith("org.lwjgl.")) return "lwjgl_gpu";
        if (className.startsWith("com.mojang.blaze3d.") || className.startsWith("com.mojang.renderpearl.")) return "blaze3d_renderpearl";
        if (className.startsWith("net.minecraft.")) return "minecraft";
        if (className.startsWith("imgui.")) return "imgui";
        if (className.startsWith("java.") || className.startsWith("jdk.") || className.startsWith("sun.")) return "jvm";
        int dot1 = className.indexOf('.');
        if (dot1 < 0) return className;
        int dot2 = className.indexOf('.', dot1 + 1);
        return dot2 < 0 ? className.substring(0, dot1) : className.substring(0, dot2);
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
