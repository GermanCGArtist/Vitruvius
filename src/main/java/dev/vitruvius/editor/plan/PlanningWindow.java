package dev.vitruvius.editor.plan;

import dev.liskov.ui.theme.MubTheme;
import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.ProjectNode;
import dev.vitruvius.editor.mc.Reconciler;
import dev.vitruvius.editor.ui.ToastQueue;
import dev.vitruvius.editor.view.Ui;
import imgui.ImGui;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiTableColumnFlags;
import imgui.flag.ImGuiTableFlags;
import imgui.type.ImBoolean;
import imgui.type.ImString;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The planning window (right click ▸ Show requirements on a project, folder, assembly or selection): what it takes
 * to build that part, in items, stacks and shulker boxes, either everything or only what is not built yet, with what
 * the player has. Lines can be ticked off; Export writes the list as an Excel sheet with the same ticks.
 */
public final class PlanningWindow {
    private PlanningWindow() {}

    private static final ImBoolean OPEN = new ImBoolean(false);
    private static final ImBoolean ONLY_MISSING = new ImBoolean(true);
    private static final ImString FILTER = new ImString(64);
    private static PlanJob job;
    private static String title = "";
    private static ProjectNode project;
    private static final Set<String> ticked = new HashSet<>();

    /** Starts counting for these nodes and shows the window. */
    public static void open(EditorSession s, List<Node> nodes) {
        if (nodes.isEmpty() || Reconciler.core() == null) return;
        job = new PlanJob(Reconciler.core(), nodes);
        title = nodes.size() == 1 ? nodes.get(0).name() : nodes.size() + " objects";
        project = s.scene().projectOf(nodes.get(0));
        ticked.clear();
        ticked.addAll(loadTicks());
        OPEN.set(true);
        if (job.copies() == 0) s.toast(ToastQueue.Level.INFO, "Nothing placed there to count (hidden objects are left out)");
    }

    public static boolean isOpen() {
        return OPEN.get();
    }

    public static PlanJob job() {
        return job;
    }

    public static void draw(EditorSession s) {
        if (!OPEN.get() || job == null) return;
        job.step(4_000_000L);                                     // 4 ms a frame while counting
        float sc = Ui.s();
        ImGui.setNextWindowSize(640 * sc, 520 * sc, ImGuiCond.FirstUseEver);
        if (Ui.beginWindow("REQUIREMENTS: " + title + "###Requirements", OPEN, 0, 0.97f)) {
            if (!job.finished()) {
                ImGui.progressBar((float) job.progress(), -1, 0, String.format(Locale.ROOT, "Counting %d copies… %.0f%%", job.copies(), job.progress() * 100));
            } else {
                body(s, sc);
            }
        }
        Ui.endWindow();
    }

    private static void body(EditorSession s, float sc) {
        List<PlanJob.Line> lines = job.result();
        long totalItems = 0, missingItems = 0;
        for (PlanJob.Line l : lines) {
            totalItems += l.total();
            missingItems += l.missing();
        }
        ImGui.checkbox("Only what is not built yet", ONLY_MISSING);
        ImGui.sameLine();
        ImGui.setNextItemWidth(160 * sc);
        ImGui.inputTextWithHint("##pfilter", "Filter items…", FILTER);
        ImGui.sameLine();
        if (Ui.button("Export to Excel", true, !lines.isEmpty(), 0, null)) export(s, lines);
        ImGui.textColored(Ui.c(MubTheme.DIM), String.format(Locale.ROOT, "%d kinds, %,d items in all, %,d still needed%s", lines.size(), totalItems, missingItems,
                job.unloaded() > 0 ? String.format(Locale.ROOT, " (%,d blocks in unloaded chunks count as missing)", job.unloaded()) : ""));
        String q = FILTER.get().strip().toLowerCase(Locale.ROOT);
        int flags = ImGuiTableFlags.RowBg | ImGuiTableFlags.BordersInnerV | ImGuiTableFlags.ScrollY | ImGuiTableFlags.SizingStretchProp;
        if (ImGui.beginTable("##plan", 6, flags)) {
            ImGui.tableSetupScrollFreeze(0, 1);
            ImGui.tableSetupColumn("Item", ImGuiTableColumnFlags.WidthStretch, 3f);
            ImGui.tableSetupColumn(ONLY_MISSING.get() ? "Needed" : "Total", ImGuiTableColumnFlags.WidthStretch, 1f);
            ImGui.tableSetupColumn("Stacks", ImGuiTableColumnFlags.WidthStretch, 1f);
            ImGui.tableSetupColumn("SB + st + items", ImGuiTableColumnFlags.WidthStretch, 1.8f);
            ImGui.tableSetupColumn("Have", ImGuiTableColumnFlags.WidthStretch, 0.9f);
            ImGui.tableSetupColumn("Done", ImGuiTableColumnFlags.WidthFixed, 40 * sc);
            ImGui.tableHeadersRow();
            for (PlanJob.Line l : lines) {
                long n = ONLY_MISSING.get() ? l.missing() : l.total();
                if (n == 0) continue;
                if (!q.isEmpty() && !l.name().toLowerCase(Locale.ROOT).contains(q) && !l.id().contains(q)) continue;
                boolean done = ticked.contains(l.id());
                ImGui.tableNextRow();
                int col = done ? Ui.c(MubTheme.GUTTER) : Ui.c(MubTheme.FG);
                ImGui.tableSetColumnIndex(0);
                ImGui.textColored(col, l.name());
                ImGui.tableSetColumnIndex(1);
                ImGui.textColored(col, String.format(Locale.ROOT, "%,d", n));
                ImGui.tableSetColumnIndex(2);
                ImGui.textColored(col, String.valueOf(Amounts.stacks(n, l.stackSize())));
                ImGui.tableSetColumnIndex(3);
                ImGui.textColored(col, Amounts.split(n, l.stackSize()).text());
                ImGui.tableSetColumnIndex(4);
                ImGui.textColored(l.available() >= n ? Ui.c(0x6fd08c) : col, String.format(Locale.ROOT, "%,d", l.available()));
                ImGui.tableSetColumnIndex(5);
                ImGui.pushID(l.id());
                if (Ui.toggle("##done", done)) {
                    if (done) ticked.remove(l.id());
                    else ticked.add(l.id());
                    saveTicks(s);
                }
                ImGui.popID();
            }
            ImGui.endTable();
        }
    }

    /** Writes Exports/<name> requirements.xlsx in the schematics folder. Returns the file, or null. */
    public static Path export(EditorSession s, List<PlanJob.Line> lines) {
        List<XlsxWriter.Row> rows = new ArrayList<>();
        for (PlanJob.Line l : lines) {
            long n = ONLY_MISSING.get() ? l.missing() : l.total();
            if (n == 0 && ONLY_MISSING.get()) continue;
            rows.add(new XlsxWriter.Row(l.name(), l.total(), l.missing(), l.stackSize(), l.available(), ticked.contains(l.id())));
        }
        String safe = title.replaceAll("[\\\\/:*?\"<>|]", "_").strip();
        Path file = s.schematicsDir().resolve("Exports").resolve((safe.isEmpty() ? "Requirements" : safe) + " requirements.xlsx");
        try {
            XlsxWriter.write(file, "Requirements: " + title, (ONLY_MISSING.get() ? "What is not built yet" : "Everything") + ", counted "
                    + java.time.LocalDate.now() + " by Vitruvius. Tick Done with the drop-down in column H.", rows);
            s.toast(ToastQueue.Level.INFO, "Saved " + s.schematicsDir().relativize(file).toString().replace('\\', '/'));
            return file;
        } catch (Exception e) {
            s.toast(ToastQueue.Level.WARN, "Export failed: " + e.getMessage());
            return null;
        }
    }

    // ---- the ticks are kept with the project (its unknown-fields part, saved with it)

    private static Set<String> loadTicks() {
        Set<String> out = new HashSet<>();
        if (project == null) return out;
        var e = project.extra().get("planTicks");
        if (e != null && e.isJsonArray()) for (var x : e.getAsJsonArray()) if (x.isJsonPrimitive()) out.add(x.getAsString());
        return out;
    }

    private static void saveTicks(EditorSession s) {
        if (project == null) return;
        com.google.gson.JsonArray a = new com.google.gson.JsonArray();
        ticked.stream().sorted().forEach(a::add);
        project.extra().add("planTicks", a);
        s.requestSave();
    }
}
