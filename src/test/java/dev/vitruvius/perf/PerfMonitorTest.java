package dev.vitruvius.perf;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PerfMonitorTest {
    @Test
    void recordsFrameAndTickStatistics() {
        PerfMonitor pm = new PerfMonitor();
        for (int i = 1; i <= 10; i++) {
            pm.beginFrame();
            pm.record(PerfSlot.RENDER_PREP, i * 1_000_000L);
            pm.record(PerfSlot.RENDER_DRAW, 2_000_000L);
            pm.endFrame();
        }
        List<PerfMonitor.SlotStats> stats = pm.frameStats();
        PerfMonitor.SlotStats prep = stats.stream().filter(s -> s.slot() == PerfSlot.RENDER_PREP).findFirst().orElseThrow();
        PerfMonitor.SlotStats draw = stats.stream().filter(s -> s.slot() == PerfSlot.RENDER_DRAW).findFirst().orElseThrow();

        assertEquals(5.5, prep.avgMs(), 0.01);
        assertEquals(10.0, prep.maxMs(), 0.01);
        assertEquals(10.0, prep.lastMs(), 0.01);
        assertEquals(10.0, prep.p95Ms(), 0.01);
        assertEquals(1.0, prep.avgCalls(), 0.01);
        assertTrue(prep.pctOfTotal() > draw.pctOfTotal());
        assertEquals(2.0, draw.avgMs(), 0.01);

        pm.record(PerfSlot.TICK_RECONCILE, 3_000_000L);
        pm.endTick();
        PerfMonitor.SlotStats rec = pm.tickStats().stream().filter(s -> s.slot() == PerfSlot.TICK_RECONCILE).findFirst().orElseThrow();
        assertEquals(3.0, rec.avgMs(), 0.01);
        assertEquals(100.0, rec.pctOfTotal(), 0.01);
    }

    @Test
    void pauseFreezesRingBuffers() {
        PerfMonitor pm = new PerfMonitor();
        pm.beginFrame();
        pm.record(PerfSlot.RENDER_SYNC, 1_500_000L);
        pm.endFrame();
        assertEquals(1, pm.frameSampleCount());

        pm.setPaused(true);
        pm.beginFrame();
        pm.record(PerfSlot.RENDER_SYNC, 9_000_000L);
        pm.endFrame();
        assertEquals(1, pm.frameSampleCount());
        assertEquals(1.5, pm.avgVitruviusFrameMs(), 0.01);
    }

    @Test
    void capturesSpikesWithBoundedHistory() {
        PerfMonitor pm = new PerfMonitor();
        pm.setFrameSpikeThresholdMs(10.0);
        pm.setCounter(PerfCounter.DRAW_CALLS, 42);
        pm.setCounter(PerfCounter.SECTIONS_CACHED, 128);

        for (int i = 0; i < 25; i++) {
            pm.beginFrame();
            pm.record(PerfSlot.RENDER_PREP, 12_000_000L + i * 100_000L);
            pm.endFrame();
        }
        List<PerfMonitor.SpikeRecord> spikes = pm.recentSpikes();
        assertEquals(PerfMonitor.MAX_SPIKES, spikes.size());
        assertEquals(PerfSlot.RENDER_PREP, spikes.getFirst().topSlot());
        assertEquals(42, spikes.getFirst().drawCalls());
        assertEquals(128, spikes.getFirst().cachedSections());
        assertTrue(spikes.getFirst().totalNs() > spikes.getLast().totalNs());
    }

    @Test
    void tracksCountersEventsAndWorkbenchNodesSorted() {
        PerfMonitor pm = new PerfMonitor();
        pm.setCounter(PerfCounter.VRAM_BYTES, 1024L);
        pm.addCounter(PerfCounter.VRAM_BYTES, 512L);
        pm.incCounter(PerfCounter.RECONCILE_PASSES);
        assertEquals(1536L, pm.getCounter(PerfCounter.VRAM_BYTES));
        assertEquals(1L, pm.getCounter(PerfCounter.RECONCILE_PASSES));

        pm.recordEvent("mesh", "section 0,0,0", 1000L, 2_500_000L, 120);
        List<PerfMonitor.PerfEvent> events = pm.recentEvents(10);
        assertEquals(1, events.size());
        assertEquals("mesh", events.getFirst().category());
        assertEquals(120, events.getFirst().workUnits());

        pm.recordWorkbenchEval("TestGraph", 10_000_000L, List.of(
                new PerfMonitor.WorkbenchNodeSample("a", "Fast", "BLOCK", 1, 0, 0, 100_000L),
                new PerfMonitor.WorkbenchNodeSample("b", "Slow", "BOOLEAN", 500, 10, 0, 7_500_000L),
                new PerfMonitor.WorkbenchNodeSample("c", "Mid", "ARRAY", 200, 0, 0, 2_000_000L)
        ));
        PerfMonitor.WorkbenchEvalSnapshot wb = pm.lastWorkbenchEval();
        assertNotNull(wb);
        assertEquals("TestGraph", wb.graphName());
        assertEquals(701, wb.totalBlocks());
        assertEquals("b", wb.slowestNodes().get(0).id());
        assertEquals("c", wb.slowestNodes().get(1).id());
        assertEquals("a", wb.slowestNodes().get(2).id());
    }

    @Test
    void exportsValidChromeTraceAndSnapshotJson(@TempDir Path dir) throws Exception {
        PerfMonitor pm = new PerfMonitor();
        pm.startTrace(10);
        assertTrue(pm.isTracing());

        pm.beginFrame();
        pm.record(PerfSlot.RENDER_PREP, 1_200_000L);
        pm.recordEvent("mesh", "section 1,2,3", System.nanoTime() - 500_000L, 500_000L, 32);
        pm.endFrame();

        assertTrue(pm.traceSpanCount() >= 2);
        Path out = dir.resolve("trace.json");
        PerfMonitor.ExportResult res = pm.exportTraceJson(out);
        assertFalse(pm.isTracing());
        assertTrue(Files.exists(out));
        assertTrue(res.spanCount() >= 2);

        JsonObject parsed = JsonParser.parseString(Files.readString(out)).getAsJsonObject();
        JsonArray traceEvents = parsed.getAsJsonArray("traceEvents");
        assertNotNull(traceEvents);
        boolean hasProcessMeta = false;
        boolean hasThreadMeta = false;
        boolean hasCompleteSpan = false;
        for (var el : traceEvents) {
            JsonObject ev = el.getAsJsonObject();
            String ph = ev.get("ph").getAsString();
            String name = ev.get("name").getAsString();
            if ("M".equals(ph) && "process_name".equals(name)) hasProcessMeta = true;
            if ("M".equals(ph) && "thread_name".equals(name)) hasThreadMeta = true;
            if ("X".equals(ph)) {
                hasCompleteSpan = true;
                assertTrue(ev.has("ts"));
                assertTrue(ev.has("dur"));
            }
        }
        assertTrue(hasProcessMeta);
        assertTrue(hasThreadMeta);
        assertTrue(hasCompleteSpan);

        JsonObject snap = pm.snapshotJson(true, true);
        assertTrue(snap.has("summary"));
        assertTrue(snap.has("frameSlots"));
        assertTrue(snap.has("tickSlots"));
        assertTrue(snap.has("counters"));
        assertTrue(snap.has("memory"));
        assertTrue(snap.has("spikes"));
        assertTrue(snap.has("events"));
        assertTrue(snap.has("trace"));
        assertTrue(snap.getAsJsonObject("summary").has("otherFrameMs"));
    }

    @Test
    void commitsPostEndMainSlotsOnNextBeginFrame() {
        PerfMonitor pm = new PerfMonitor();
        pm.beginFrame();
        pm.record(PerfSlot.RENDER_PREP, 1_000_000L);
        pm.record(PerfSlot.RENDER_DRAW, 2_000_000L);
        // Simulate slots recorded after END_MAIN (gizmos, editor UI, perf monitor)
        pm.record(PerfSlot.RENDER_GIZMOS, 1_500_000L);
        pm.record(PerfSlot.UI_EDITOR, 3_000_000L);
        pm.record(PerfSlot.UI_PERF, 500_000L);
        // Next frame's beginFrame() commits the previous frame instead of dropping post-END_MAIN timings
        pm.beginFrame();

        assertEquals(1, pm.frameSampleCount());
        assertEquals(8.0, pm.avgVitruviusFrameMs(), 0.01);
        assertTrue(pm.otherFrameMs() >= 0.0);

        var stats = pm.frameStats();
        assertEquals(1.5, stats.stream().filter(s -> s.slot() == PerfSlot.RENDER_GIZMOS).findFirst().orElseThrow().avgMs(), 0.01);
        assertEquals(3.0, stats.stream().filter(s -> s.slot() == PerfSlot.UI_EDITOR).findFirst().orElseThrow().avgMs(), 0.01);
        assertEquals(0.5, stats.stream().filter(s -> s.slot() == PerfSlot.UI_PERF).findFirst().orElseThrow().avgMs(), 0.01);
    }
}
