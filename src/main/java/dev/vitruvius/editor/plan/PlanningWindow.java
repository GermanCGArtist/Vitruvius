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
import java.util.Map;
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
    private static final ImBoolean INCLUDE_UNKNOWN = new ImBoolean(false);
    private static boolean verify;
    private static Map<PlanJob.Discrepancy, Map<String, List<PlanJob.Issue>>> issueGroups;
    private static final ImBoolean ONLY_MISSING = new ImBoolean(true);
    private static final ImString FILTER = new ImString(64);
    private record FilterState(String query, boolean onlyMissing, boolean includeUnknown) {}
    private static final java.util.EnumMap<dev.vitruvius.editor.view.Workspaces.Kind, FilterState> filters =
            new java.util.EnumMap<>(dev.vitruvius.editor.view.Workspaces.Kind.class);
    private static dev.vitruvius.editor.view.Workspaces.Kind filterWorkspace;
    private static PlanJob job;
    private static String title = "";
    private static ProjectNode project;
    private static final Set<String> ticked = new HashSet<>();

    /** Starts counting for these nodes and shows the window. */
    public static void open(EditorSession s, List<Node> nodes) {
        open(s, nodes, false);
    }

    public static void open(EditorSession s, List<Node> nodes, boolean verifyMode) {
        verify = verifyMode;
        issueGroups = null;
        if (nodes.isEmpty() || Reconciler.core() == null) return;
        job = new PlanJob(Reconciler.core(), nodes, verifyMode);
        title = nodes.size() == 1 ? nodes.get(0).name() : nodes.size() + " objects";
        project = s.scene().projectOf(nodes.get(0));
        ticked.clear();
        ticked.addAll(loadTicks());
        OPEN.set(true);
        if (job.copies() == 0) s.toast(ToastQueue.Level.INFO, "Nothing placed there to count (hidden objects are left out)");
    }

    public static void setVisible(boolean visible) { OPEN.set(visible); }

    public static boolean isOpen() {
        return OPEN.get();
    }

    public static PlanJob job() {
        return job;
    }

    public static void draw(EditorSession s) {
        if (!OPEN.get()) return;
        var workspace = s.workspaces.active();
        if (workspace != filterWorkspace) {
            if (filterWorkspace != null) {
                filters.put(filterWorkspace, new FilterState(FILTER.get(), ONLY_MISSING.get(), INCLUDE_UNKNOWN.get()));
            }
            filterWorkspace = workspace;
            FilterState filter = filters.getOrDefault(workspace, new FilterState("", true, false));
            FILTER.set(filter.query());
            ONLY_MISSING.set(filter.onlyMissing());
            INCLUDE_UNKNOWN.set(filter.includeUnknown());
        }
        if (job != null) job.step(4_000_000L);                                     // 4 ms a frame while counting
        float sc = Ui.s();
        var viewport = ImGui.getMainViewport();
        ImGui.setNextWindowPos(viewport.getPosX() + 56 * sc, viewport.getPosY() + 112 * sc, ImGuiCond.FirstUseEver);
        ImGui.setNextWindowSize(Math.min(760 * sc, viewport.getSizeX() - 70 * sc),
                Math.min(520 * sc, viewport.getSizeY() - 150 * sc), ImGuiCond.FirstUseEver);
        if (Ui.beginWindow(s.workspaces.window(s, (verify ? "Verify" : "Planning") + (title.isBlank() ? "" : " · " + title), "Requirements"), OPEN, 0, 0.97f)) {
            if (job == null) {
                ImGui.textWrapped("Open a project to inspect the blocks required by its scene.");
            } else if (!job.finished()) {
                ImGui.progressBar((float) job.progress(), -1, 0, String.format(Locale.ROOT, "Counting %d copies… %.0f%%", job.copies(), job.progress() * 100));
            } else {
                body(s, sc);
            }
        }
        Ui.endWindow();
    }

    private static void body(EditorSession s, float sc) {
        if (verify) {
            drawIssues();
            return;
        }
        List<PlanJob.Line> lines = job.result();
        long totalItems = 0, missingItems = 0;
        for (PlanJob.Line l : lines) {
            totalItems += l.total();
            missingItems += l.gathering(INCLUDE_UNKNOWN.get());
        }
        ImGui.checkbox("Only outstanding materials or corrections", ONLY_MISSING);
        ImGui.checkbox("Include unknowns in gathering totals", INCLUDE_UNKNOWN);
        ImGui.setNextItemWidth(Math.min(160 * sc, ImGui.getContentRegionAvailX()));
        ImGui.inputTextWithHint("##pfilter", "Filter items…", FILTER);
        if (ImGui.getContentRegionAvailX() >= 310 * sc) ImGui.sameLine();
        if (Ui.button("Export to Excel", true, !lines.isEmpty(), 0, null)) export(s, lines);
        ImGui.textColored(Ui.c(MubTheme.DIM), String.format(Locale.ROOT, "%d kinds, %,d items in all, %,d still needed%s", lines.size(), totalItems, missingItems,
                job.unloaded() > 0 ? String.format(Locale.ROOT, " (%,d blocks in unloaded chunks)", job.unloaded()) : ""));
        String q = FILTER.get().strip().toLowerCase(Locale.ROOT);
        int flags = ImGuiTableFlags.RowBg | ImGuiTableFlags.BordersInnerV | ImGuiTableFlags.ScrollY
                | ImGuiTableFlags.ScrollX | ImGuiTableFlags.SizingFixedFit | ImGuiTableFlags.Resizable;
        if (ImGui.beginTable("##plan", 8, flags)) {
            ImGui.tableSetupScrollFreeze(0, 1);
            ImGui.tableSetupColumn("Item", ImGuiTableColumnFlags.WidthFixed, 150 * sc);
            ImGui.tableSetupColumn(ONLY_MISSING.get() ? "Needed" : "Total", ImGuiTableColumnFlags.WidthFixed, 68 * sc);
            ImGui.tableSetupColumn("Stacks", ImGuiTableColumnFlags.WidthFixed, 60 * sc);
            ImGui.tableSetupColumn("SB + st + items", ImGuiTableColumnFlags.WidthFixed, 106 * sc);
            ImGui.tableSetupColumn("Have", ImGuiTableColumnFlags.WidthFixed, 55 * sc);
            ImGui.tableSetupColumn("Done", ImGuiTableColumnFlags.WidthFixed, 40 * sc);
            ImGui.tableSetupColumn("Unknown", ImGuiTableColumnFlags.WidthFixed, 72 * sc);
            ImGui.tableSetupColumn("Corrections", ImGuiTableColumnFlags.WidthFixed, 85 * sc);
            ImGui.tableHeadersRow();
            for (PlanJob.Line l : lines) {
                long n = ONLY_MISSING.get() ? l.gathering(INCLUDE_UNKNOWN.get()) : l.total();
                if (n == 0 && l.unknown() == 0 && l.corrections() == 0) continue;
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
                ImGui.tableSetColumnIndex(6);
                ImGui.text(Long.toString(l.unknown()));
                ImGui.tableSetColumnIndex(7);
                ImGui.text(Long.toString(l.corrections()));
            }
            ImGui.endTable();
        }
    }

    private static void drawIssues() {
        if (issueGroups == null) {
            issueGroups = new java.util.EnumMap<>(PlanJob.Discrepancy.class);
            for (PlanJob.Issue issue : job.issues()) {
                issueGroups.computeIfAbsent(issue.type(), unused -> new java.util.TreeMap<>())
                        .computeIfAbsent(issue.material(), unused -> new ArrayList<>()).add(issue);
            }
        }
        if (issueGroups.isEmpty()) ImGui.text("No discrepancies in loaded chunks.");
        for (var group : issueGroups.entrySet()) {
            String type = switch (group.getKey()) {
                case MISSING -> "Missing";
                case WRONG_BLOCK -> "Wrong block";
                case WRONG_STATE -> "Wrong state";
            };
            int count = group.getValue().values().stream().mapToInt(List::size).sum();
            if (!ImGui.treeNode(type + " (" + count + ")")) continue;
            for (var material : group.getValue().entrySet()) {
                if (!ImGui.treeNode(material.getKey() + " (" + material.getValue().size() + ")")) continue;
                for (PlanJob.Issue issue : material.getValue()) {
                    var at = issue.location();
                    if (ImGui.selectable(at.x() + ", " + at.y() + ", " + at.z())) {
                        dev.vitruvius.editor.cam.EditorCamera.get().setTarget(at.x() + .5, at.y() + .5, at.z() + .5);
                    }
                }
                ImGui.treePop();
            }
            ImGui.treePop();
        }
    }

    /** Writes Exports/<name> requirements.xlsx in the schematics folder. Returns the file, or null. */
    public static Path export(EditorSession s, List<PlanJob.Line> lines) {
        List<XlsxWriter.Row> rows = new ArrayList<>();
        for (PlanJob.Line l : lines) {
            long n = ONLY_MISSING.get() ? l.gathering(INCLUDE_UNKNOWN.get()) : l.total();
            if (n == 0 && ONLY_MISSING.get() && l.unknown() == 0 && l.corrections() == 0) continue;
            rows.add(new XlsxWriter.Row(l.name(), l.total(), l.missing(), l.stackSize(), l.available(), ticked.contains(l.id()), l.unknown(), l.corrections(),
                    l.gathering(INCLUDE_UNKNOWN.get())));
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
