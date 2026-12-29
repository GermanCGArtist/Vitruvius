package dev.vitruvius.perf;

import dev.liskov.core.SemanticColor;
import dev.liskov.ui.host.LiskovUiHost;
import dev.liskov.ui.host.UiLayer;
import dev.liskov.ui.theme.MubTheme;
import dev.liskov.ui.theme.MubWidgets;
import dev.vitruvius.VitruviusPaths;
import dev.vitruvius.editor.view.Ui;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiTableColumnFlags;
import imgui.flag.ImGuiTableFlags;
import imgui.type.ImBoolean;
import imgui.type.ImString;
import net.minecraft.client.Minecraft;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Dockable Liskov ImGui Performance Monitor overlay. Works both during gameplay and in F6 editor mode
 * without blocking mouse grab so the user can monitor live performance while flying or building.
 */
public final class PerfMonitorWindow implements UiLayer {
    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);
    private static final int TABLE_FLAGS = ImGuiTableFlags.RowBg | ImGuiTableFlags.BordersInnerV
            | ImGuiTableFlags.Resizable | ImGuiTableFlags.ScrollY;

    private static final PerfMonitorWindow INSTANCE = new PerfMonitorWindow();

    private final ImBoolean open = new ImBoolean(false);
    private final ImString eventFilter = new ImString("", 64);
    private boolean initialized;
    private String lastTracePath;
    private boolean sortByPct = true;

    private PerfMonitorWindow() {}

    public static void init() {
        if (INSTANCE.initialized) return;
        INSTANCE.initialized = true;
        LiskovUiHost.register(INSTANCE);
    }

    public static boolean isOpen() {
        return INSTANCE.open.get();
    }

    public static void open() {
        INSTANCE.open.set(true);
    }

    public static void close() {
        INSTANCE.open.set(false);
    }

    public static void toggle() {
        INSTANCE.open.set(!INSTANCE.open.get());
    }

    @Override public String id() { return "vitruvius.perf"; }
    @Override public int order() { return 115; }

    @Override
    public boolean visible() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) {
            if (open.get()) open.set(false);
            return false;
        }
        return open.get();
    }

    @Override public boolean blocksMouseGrab() { return false; }

    @Override
    public boolean wantsMouse() {
        return visible() && !Minecraft.getInstance().mouseHandler.isMouseGrabbed();
    }

    @Override
    public boolean wantsKey(int key, int scancode, int action, int mods) {
        return visible() && LiskovUiHost.imguiWantsTextInput();
    }

    @Override
    public void draw() {
        if (!visible()) return;
        long t0 = PerfMonitor.begin();
        try {
            drawWindow();
        } finally {
            PerfMonitor.get().end(PerfSlot.UI_PERF, t0);
        }
    }

    private void drawWindow() {
        PerfMonitor pm = PerfMonitor.get();
        float sc = Ui.s();
        ImGui.setNextWindowSize(680 * sc, 480 * sc, ImGuiCond.FirstUseEver);
        if (!Ui.beginWindow("Performance Monitor###vitruvius-perf", open, 0, 0.94f)) {
            Ui.endWindow();
            return;
        }

        drawTopBar(pm, sc);
        ImGui.separator();
        drawFrameGraph(pm, sc);
        ImGui.spacing();

        if (ImGui.beginTabBar("##perf_tabs")) {
            if (ImGui.beginTabItem("Frame & Tick")) {
                drawFrameTickTab(pm, sc);
                ImGui.endTabItem();
            }
            if (ImGui.beginTabItem("Queues & Cache")) {
                drawQueuesTab(pm);
                ImGui.endTabItem();
            }
            if (ImGui.beginTabItem("Workbench")) {
                drawWorkbenchTab(pm, sc);
                ImGui.endTabItem();
            }
            if (ImGui.beginTabItem("Slow Events")) {
                drawEventsTab(pm, sc);
                ImGui.endTabItem();
            }
            ImGui.endTabBar();
        }

        Ui.endWindow();
    }

    private void drawTopBar(PerfMonitor pm, float sc) {
        PerfMonitor.MemorySnapshot mem = pm.memorySnapshot();
        double vitMs = pm.avgVitruviusFrameMs();
        double otherMs = pm.otherFrameMs();
        double budgetPct = (vitMs / 16.6667) * 100.0;

        ImGui.text(String.format(Locale.ROOT, "FPS %.0f  |  Frame %.1f / %.1f ms  |  ",
                pm.avgFps(), pm.avgFrameMs(), pm.p95FrameMs()));
        ImGui.sameLine(0, 0);
        pushBudgetColor(vitMs);
        ImGui.text(String.format(Locale.ROOT, "Vitruvius %.2f ms (%.0f%%)", vitMs, budgetPct));
        ImGui.popStyleColor();
        ImGui.sameLine(0, 0);
        ImGui.text(String.format(Locale.ROOT, "  |  MC/GPU %.1f ms  |  Heap %d/%d MB  |  GC %d (%dms)",
                otherMs,
                mem.heapUsedBytes() / (1024L * 1024L),
                mem.heapMaxBytes() / (1024L * 1024L),
                mem.gcCount(),
                mem.recentGcPauseMs()));

        if (ImGui.button(pm.isPaused() ? "Resume" : "Pause")) {
            pm.setPaused(!pm.isPaused());
        }
        ImGui.sameLine();
        if (ImGui.button("Reset")) {
            pm.resetPeaks();
        }
        ImGui.sameLine();
        if (pm.isTracing()) {
            String label = String.format(Locale.ROOT, "Stop & Export (%.1fs, %d spans)",
                    pm.traceRemainingSec(), pm.traceSpanCount());
            ImGui.pushStyleColor(ImGuiCol.Button, Ui.c(MubTheme.ERR, 0.7f));
            if (ImGui.button(label)) {
                exportTrace(pm);
            }
            ImGui.popStyleColor();
        } else {
            if (ImGui.button("Record 5s Trace")) {
                pm.startTrace(5);
                MubWidgets.ToastHost.push("Perfetto trace started (5s)", SemanticColor.FOCUS);
            }
            ImGui.sameLine();
            if (pm.traceSpanCount() > 0 && ImGui.button("Export Trace")) {
                exportTrace(pm);
            }
        }
        if (lastTracePath != null && !pm.isTracing()) {
            ImGui.sameLine();
            ImGui.textDisabled("Saved: " + Path.of(lastTracePath).getFileName());
            Ui.tooltip("Open at https://ui.perfetto.dev\n" + lastTracePath);
        }
        ImGui.sameLine(Math.max(ImGui.getCursorPosX(), ImGui.getWindowWidth() - 125 * sc));
        if (ImGui.checkbox("Sort by %", sortByPct)) {
            sortByPct = !sortByPct;
        }
    }

    private void exportTrace(PerfMonitor pm) {
        try {
            Path target = VitruviusPaths.configDir()
                    .resolve("perf-traces")
                    .resolve("vitruvius-trace-" + FILE_TS.format(Instant.now()) + ".json");
            PerfMonitor.ExportResult res = pm.exportTraceJson(target);
            lastTracePath = res.path().toAbsolutePath().toString();
            MubWidgets.ToastHost.push("Exported " + res.spanCount() + " spans to " + target.getFileName(), SemanticColor.FOCUS);
        } catch (Exception e) {
            MubWidgets.ToastHost.push("Trace export failed: " + e.getMessage(), SemanticColor.DANGER);
        }
    }

    private void drawFrameGraph(PerfMonitor pm, float sc) {
        float width = Math.max(120 * sc, ImGui.getContentRegionAvailX());
        float height = 92 * sc;
        float x0 = ImGui.getCursorScreenPosX();
        float y0 = ImGui.getCursorScreenPosY();
        ImDrawList dl = ImGui.getWindowDrawList();

        dl.addRectFilled(x0, y0, x0 + width, y0 + height, Ui.c(MubTheme.BG), 0f);
        dl.addRect(x0, y0, x0 + width, y0 + height, Ui.c(MubTheme.BORDER_HI), 0f);

        float[] totals = pm.frameHistoryTotalsMs();
        float[][] bySlot = pm.frameHistoryBySlotMs();
        int n = totals.length;

        float maxMs = 20f;
        for (float t : totals) {
            if (t > maxMs) maxMs = t;
        }
        maxMs = Math.min(200f, Math.max(20f, maxMs * 1.1f));

        // 8.3ms (120 FPS) and 16.6ms (60 FPS) guide lines
        float y8 = y0 + height - (8.33f / maxMs) * height;
        float y16 = y0 + height - (16.67f / maxMs) * height;
        if (y8 > y0 + 2 && y8 < y0 + height - 2) {
            dl.addLine(x0, y8, x0 + width, y8, MubTheme.u32(0x34D399, 0.35f), 1f);
            dl.addText(x0 + 4 * sc, y8 - 13 * sc, MubTheme.u32(0x34D399, 0.7f), "8.3ms");
        }
        if (y16 > y0 + 2 && y16 < y0 + height - 2) {
            dl.addLine(x0, y16, x0 + width, y16, MubTheme.u32(0xF59E0B, 0.45f), 1f);
            dl.addText(x0 + 4 * sc, y16 - 13 * sc, MubTheme.u32(0xF59E0B, 0.8f), "16.6ms");
        }

        if (n > 0) {
            int maxCols = PerfMonitor.HISTORY_FRAMES;
            float barW = width / maxCols;
            int offset = maxCols - n;
            for (int i = 0; i < n; i++) {
                float bx0 = x0 + (offset + i) * barW;
                float bx1 = bx0 + Math.max(1f, barW);
                float curY = y0 + height;
                for (PerfSlot s : PerfSlot.VALUES) {
                    if (s.group != PerfSlot.Group.FRAME) continue;
                    float ms = bySlot[s.ordinal()][i];
                    if (ms <= 0.001f) continue;
                    float bh = Math.min(height, (ms / maxMs) * height);
                    float nextY = Math.max(y0, curY - bh);
                    dl.addRectFilled(bx0, nextY, bx1, curY, MubTheme.u32(s.rgbColor, 0.9f), 0f);
                    curY = nextY;
                    if (curY <= y0) break;
                }
            }
        }

        ImGui.invisibleButton("##perf_graph", width, height);
        if (ImGui.isItemHovered() && n > 0) {
            float relX = ImGui.getIO().getMousePosX() - x0;
            int col = (int) ((relX / width) * PerfMonitor.HISTORY_FRAMES);
            int idx = col - (PerfMonitor.HISTORY_FRAMES - n);
            if (idx >= 0 && idx < n) {
                StringBuilder tip = new StringBuilder();
                tip.append(String.format(Locale.ROOT, "Frame #%d  (total %.2f ms)\n", idx + 1, totals[idx]));
                for (PerfSlot s : PerfSlot.VALUES) {
                    if (s.group != PerfSlot.Group.FRAME) continue;
                    float ms = bySlot[s.ordinal()][idx];
                    if (ms > 0.001f) {
                        tip.append(String.format(Locale.ROOT, "  %s: %.2f ms\n", s.label, ms));
                    }
                }
                ImGui.setTooltip(tip.toString().trim());
            }
        }
    }

    private void drawFrameTickTab(PerfMonitor pm, float sc) {
        float availY = ImGui.getContentRegionAvailY();
        float tableH = Math.max(140 * sc, availY * 0.62f);

        if (ImGui.beginChild("##perf_slots_scroll", 0, tableH, false)) {
            drawSlotTable("FRAME SLOTS", pm.frameStats());
            ImGui.spacing();
            drawSlotTable("TICK SLOTS", pm.tickStats());
        }
        ImGui.endChild();

        ImGui.separator();
        List<PerfMonitor.SpikeRecord> spikes = pm.recentSpikes();
        if (ImGui.collapsingHeader("Recent Spikes (" + spikes.size() + ")###perf_spikes")) {
            if (spikes.isEmpty()) {
                ImGui.textDisabled("No spikes recorded yet.");
            } else if (ImGui.beginTable("##spike_tbl", 5, TABLE_FLAGS, 0, Math.max(80 * sc, ImGui.getContentRegionAvailY()))) {
                ImGui.tableSetupColumn("Group", ImGuiTableColumnFlags.WidthFixed, 60 * sc);
                ImGui.tableSetupColumn("Total ms", ImGuiTableColumnFlags.WidthFixed, 76 * sc);
                ImGui.tableSetupColumn("Top slot", ImGuiTableColumnFlags.WidthStretch);
                ImGui.tableSetupColumn("Draws", ImGuiTableColumnFlags.WidthFixed, 62 * sc);
                ImGui.tableSetupColumn("Cached", ImGuiTableColumnFlags.WidthFixed, 62 * sc);
                ImGui.tableHeadersRow();
                for (PerfMonitor.SpikeRecord sp : spikes) {
                    ImGui.tableNextRow();
                    ImGui.tableNextColumn();
                    ImGui.text(sp.group().name());
                    ImGui.tableNextColumn();
                    double totalMs = sp.totalNs() / 1e6;
                    pushBudgetColor(totalMs);
                    ImGui.text(String.format(Locale.ROOT, "%.2f", totalMs));
                    ImGui.popStyleColor();
                    ImGui.tableNextColumn();
                    PerfSlot top = sp.topSlot();
                    ImGui.text(top == null ? "-" : top.label);
                    ImGui.tableNextColumn();
                    ImGui.text(Integer.toString(sp.drawCalls()));
                    ImGui.tableNextColumn();
                    ImGui.text(Integer.toString(sp.cachedSections()));
                }
                ImGui.endTable();
            }
        }
    }

    private void drawSlotTable(String heading, List<PerfMonitor.SlotStats> stats) {
        Ui.label(heading);
        if (sortByPct) {
            stats = new java.util.ArrayList<>(stats);
            stats.sort(Comparator.comparingDouble(PerfMonitor.SlotStats::avgMs).reversed());
        }
        if (ImGui.beginTable("##tbl_" + heading, 8, ImGuiTableFlags.RowBg | ImGuiTableFlags.BordersInnerV | ImGuiTableFlags.SizingStretchProp)) {
            ImGui.tableSetupColumn("Slot", ImGuiTableColumnFlags.WidthStretch, 2.2f);
            ImGui.tableSetupColumn("Avg ms", ImGuiTableColumnFlags.WidthStretch, 0.7f);
            ImGui.tableSetupColumn("P95", ImGuiTableColumnFlags.WidthStretch, 0.7f);
            ImGui.tableSetupColumn("P99", ImGuiTableColumnFlags.WidthStretch, 0.7f);
            ImGui.tableSetupColumn("Max", ImGuiTableColumnFlags.WidthStretch, 0.7f);
            ImGui.tableSetupColumn("Last", ImGuiTableColumnFlags.WidthStretch, 0.7f);
            ImGui.tableSetupColumn("Calls", ImGuiTableColumnFlags.WidthStretch, 0.6f);
            ImGui.tableSetupColumn("%", ImGuiTableColumnFlags.WidthStretch, 0.6f);
            ImGui.tableHeadersRow();
            for (PerfMonitor.SlotStats st : stats) {
                ImGui.tableNextRow();
                ImGui.tableNextColumn();
                ImGui.textColored(MubTheme.u32(st.slot().rgbColor), "■");
                ImGui.sameLine();
                ImGui.text(st.slot().label);
                ImGui.tableNextColumn();
                pushBudgetColor(st.avgMs());
                ImGui.text(String.format(Locale.ROOT, "%.2f", st.avgMs()));
                ImGui.popStyleColor();
                ImGui.tableNextColumn();
                ImGui.text(String.format(Locale.ROOT, "%.2f", st.p95Ms()));
                ImGui.tableNextColumn();
                ImGui.text(String.format(Locale.ROOT, "%.2f", st.p99Ms()));
                ImGui.tableNextColumn();
                pushBudgetColor(st.maxMs());
                ImGui.text(String.format(Locale.ROOT, "%.2f", st.maxMs()));
                ImGui.popStyleColor();
                ImGui.tableNextColumn();
                ImGui.text(String.format(Locale.ROOT, "%.2f", st.lastMs()));
                ImGui.tableNextColumn();
                ImGui.text(String.format(Locale.ROOT, "%.1f", st.avgCalls()));
                ImGui.tableNextColumn();
                ImGui.text(String.format(Locale.ROOT, "%.0f%%", st.pctOfTotal()));
            }
            ImGui.endTable();
        }
    }

    private void drawQueuesTab(PerfMonitor pm) {
        if (ImGui.beginChild("##perf_queues_scroll", 0, 0, false)) {
            if (ImGui.beginTable("##perf_counters_tbl", 2, ImGuiTableFlags.RowBg | ImGuiTableFlags.BordersInnerV)) {
                ImGui.tableSetupColumn("Metric", ImGuiTableColumnFlags.WidthStretch);
                ImGui.tableSetupColumn("Value", ImGuiTableColumnFlags.WidthFixed, 140 * Ui.s());
                ImGui.tableHeadersRow();

                String lastCat = null;
                for (PerfCounter c : PerfCounter.VALUES) {
                    if (!c.category.equals(lastCat)) {
                        lastCat = c.category;
                        ImGui.tableNextRow();
                        ImGui.tableNextColumn();
                        Ui.label(lastCat.toUpperCase(Locale.ROOT));
                        ImGui.tableNextColumn();
                    }
                    ImGui.tableNextRow();
                    ImGui.tableNextColumn();
                    ImGui.text(c.label);
                    ImGui.tableNextColumn();
                    long v = pm.getCounter(c);
                    if ("B".equals(c.unit)) {
                        ImGui.text(String.format(Locale.ROOT, "%.2f MB", v / (1024.0 * 1024.0)));
                    } else {
                        ImGui.text(Long.toString(v));
                    }
                }

                // Memory & GC rows
                PerfMonitor.MemorySnapshot mem = pm.memorySnapshot();
                ImGui.tableNextRow();
                ImGui.tableNextColumn();
                Ui.label("MEMORY & GC");
                ImGui.tableNextColumn();
                counterRow("Heap used / max", String.format(Locale.ROOT, "%d / %d MB",
                        mem.heapUsedBytes() / (1024L * 1024L), mem.heapMaxBytes() / (1024L * 1024L)));
                counterRow("Allocation rate", String.format(Locale.ROOT, "%.1f MB/s", mem.allocRateMbPerSec()));
                counterRow("GC collections total", Long.toString(mem.gcCount()));
                counterRow("GC time total", mem.gcTimeMs() + " ms");
                counterRow("GC pause (last 500ms)", mem.recentGcPauseMs() + " ms");

                ImGui.endTable();
            }
        }
        ImGui.endChild();
    }

    private static void counterRow(String label, String value) {
        ImGui.tableNextRow();
        ImGui.tableNextColumn();
        ImGui.text(label);
        ImGui.tableNextColumn();
        ImGui.text(value);
    }

    private void drawWorkbenchTab(PerfMonitor pm, float sc) {
        PerfMonitor.WorkbenchEvalSnapshot wb = pm.lastWorkbenchEval();
        if (wb == null) {
            ImGui.textDisabled("No Assembly Workbench evaluation recorded yet.");
            return;
        }
        double totalMs = wb.totalNanos() / 1e6;
        ImGui.text(String.format(Locale.ROOT, "Graph: %s  |  Total: %.2f ms  |  Nodes: %d  |  Blocks: %d",
                wb.graphName(), totalMs, wb.totalNodes(), wb.totalBlocks()));
        ImGui.separator();

        if (ImGui.beginTable("##wb_tbl", 6, TABLE_FLAGS, 0, 0)) {
            ImGui.tableSetupColumn("Node", ImGuiTableColumnFlags.WidthStretch);
            ImGui.tableSetupColumn("Op", ImGuiTableColumnFlags.WidthFixed, 100 * sc);
            ImGui.tableSetupColumn("Own ms", ImGuiTableColumnFlags.WidthFixed, 76 * sc);
            ImGui.tableSetupColumn("%", ImGuiTableColumnFlags.WidthFixed, 54 * sc);
            ImGui.tableSetupColumn("Blocks", ImGuiTableColumnFlags.WidthFixed, 70 * sc);
            ImGui.tableSetupColumn("Blk/ms", ImGuiTableColumnFlags.WidthFixed, 70 * sc);
            ImGui.tableHeadersRow();

            for (PerfMonitor.WorkbenchNodeSample n : wb.slowestNodes()) {
                double ownMs = n.ownNanos() / 1e6;
                double pct = totalMs > 0.001 ? (ownMs / totalMs) * 100.0 : 0.0;
                double blkPerMs = (n.blocks() > 0 && ownMs > 0.01) ? (n.blocks() / ownMs) : 0.0;
                ImGui.tableNextRow();
                ImGui.tableNextColumn();
                ImGui.text(n.name());
                ImGui.tableNextColumn();
                ImGui.textDisabled(n.op());
                ImGui.tableNextColumn();
                pushBudgetColor(ownMs);
                ImGui.text(String.format(Locale.ROOT, "%.2f", ownMs));
                ImGui.popStyleColor();
                ImGui.tableNextColumn();
                ImGui.text(String.format(Locale.ROOT, "%.0f%%", pct));
                ImGui.tableNextColumn();
                ImGui.text(n.blocks() >= 0 ? Integer.toString(n.blocks()) : "-");
                ImGui.tableNextColumn();
                ImGui.text(blkPerMs > 0.0 ? String.format(Locale.ROOT, "%.0f", blkPerMs) : "-");
            }
            ImGui.endTable();
        }
    }

    private void drawEventsTab(PerfMonitor pm, float sc) {
        ImGui.setNextItemWidth(220 * sc);
        ImGui.inputTextWithHint("##ev_filter", "Filter category or label...", eventFilter);
        ImGui.separator();

        String filter = eventFilter.get().trim().toLowerCase(Locale.ROOT);
        List<PerfMonitor.PerfEvent> events = pm.recentEvents(200);
        if (ImGui.beginTable("##ev_tbl", 5, TABLE_FLAGS, 0, 0)) {
            ImGui.tableSetupColumn("Category", ImGuiTableColumnFlags.WidthFixed, 82 * sc);
            ImGui.tableSetupColumn("Label", ImGuiTableColumnFlags.WidthStretch);
            ImGui.tableSetupColumn("Thread", ImGuiTableColumnFlags.WidthFixed, 130 * sc);
            ImGui.tableSetupColumn("Duration ms", ImGuiTableColumnFlags.WidthFixed, 84 * sc);
            ImGui.tableSetupColumn("Units", ImGuiTableColumnFlags.WidthFixed, 60 * sc);
            ImGui.tableHeadersRow();

            for (PerfMonitor.PerfEvent ev : events) {
                if (!filter.isEmpty()
                        && !ev.category().toLowerCase(Locale.ROOT).contains(filter)
                        && !ev.label().toLowerCase(Locale.ROOT).contains(filter)) {
                    continue;
                }
                ImGui.tableNextRow();
                ImGui.tableNextColumn();
                ImGui.textDisabled(ev.category());
                ImGui.tableNextColumn();
                ImGui.text(ev.label());
                ImGui.tableNextColumn();
                ImGui.textDisabled(ev.threadName());
                ImGui.tableNextColumn();
                double ms = ev.durationNs() / 1e6;
                pushBudgetColor(ms);
                ImGui.text(String.format(Locale.ROOT, "%.2f", ms));
                ImGui.popStyleColor();
                ImGui.tableNextColumn();
                ImGui.text(ev.workUnits() > 0 ? Integer.toString(ev.workUnits()) : "-");
            }
            ImGui.endTable();
        }
    }

    private static void pushBudgetColor(double ms) {
        if (ms >= 6.0) {
            ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(MubTheme.ERR));
        } else if (ms >= 2.0) {
            ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(MubTheme.WARN));
        } else {
            ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(MubTheme.FG));
        }
    }
}
