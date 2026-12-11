package dev.vitruvius.heavymatica.export;

import dev.vitruvius.VitruviusPaths;
import dev.vitruvius.heavymatica.Heavymatica;
import dev.vitruvius.heavymatica.core.HeavymaticRegion;
import dev.vitruvius.heavymatica.place.HeavymaticPlacement;
import dev.vitruvius.heavymatica.place.PlacementStore;
import dev.vitruvius.api.FolderActionContext;
import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * "Export" on a folder row or group selection: queues a job that scans the heavymatics with {@link TerrainScanner}
 * and streams one combined text directly to disk (and to clipboard if within size limits). Client thread only.
 */
public final class FolderExport {
    /** Split large exports into numbered part files so they stay manageable for an LLM. */
    public static final int PART_SIZE = 50;

    private static Job running;

    private FolderExport() {}

    /** The folder action handler. */
    public static void run(FolderActionContext ctx) {
        Set<String> ids = new HashSet<>(ctx.entryIds());
        List<HeavymaticPlacement> placements = new ArrayList<>();
        for (HeavymaticPlacement p : PlacementStore.all()) if (ids.contains(p.entryId())) placements.add(p);
        if (placements.isEmpty()) {
            ExportQueue.chat("No heavymatics in folder " + ctx.folderName() + ".");
            return;
        }
        List<String> order = ctx.entryIds();   // keep the folder's list order
        placements.sort(Comparator.comparingInt(p -> order.indexOf(p.entryId())));
        ExportQueue.enqueue("folder " + ctx.folderName(), () -> startJob(ctx.folderName(), placements, true));
    }

    /**
     * Queues scanning of a given list of placements (they need not be in the store: array copies are stand-alone
     * snapshots) and writes one combined text named {@code name}.
     */
    public static void runGroup(String name, List<HeavymaticPlacement> placements) {
        if (placements.isEmpty()) {
            ExportQueue.chat("No heavymatics to export.");
            return;
        }
        List<HeavymaticPlacement> copy = new ArrayList<>(placements);
        ExportQueue.enqueue(name, () -> startJob(name, copy, false));
    }

    private static void startJob(String name, List<HeavymaticPlacement> placements, boolean isFolder) {
        Path dir = VitruviusPaths.heavymaticaDir().resolve("exports");
        String baseName = LlmExportText.sanitize(name);
        int totalParts = Math.max(1, (placements.size() + PART_SIZE - 1) / PART_SIZE);
        Job job = new Job(name, placements, dir, baseName, totalParts);
        try {
            job.openPart(0);
        } catch (IOException e) {
            Heavymatica.LOGGER.warn("could not open folder export file", e);
            ExportQueue.chat("Exporting " + name + " failed: " + e.getMessage());
            ExportQueue.finishCurrent();
            return;
        }
        String partsNote = totalParts > 1 ? ", " + totalParts + " parts" : "";
        ExportQueue.chat((isFolder ? "Scanning folder " : "Scanning ") + name + " (" + placements.size() + " heavymatics" + partsNote + ")...");
        running = job;
        running.startNext();
    }

    private static void writeHeader(String folderName, List<HeavymaticPlacement> placements, int part, int totalParts, Appendable out) throws IOException {
        out.append("// Folder ").append(folderName);
        if (totalParts > 1) out.append(" (part ").append(Integer.toString(part)).append('/').append(Integer.toString(totalParts)).append(')');
        out.append(": ").append(Integer.toString(placements.size()))
                .append(placements.size() == 1 ? " heavymatic" : " heavymatics").append('\n');
        Map<String, List<String>> owners = new LinkedHashMap<>();
        for (HeavymaticPlacement p : placements) {
            for (HeavymaticRegion r : p.spec().regions()) {
                owners.computeIfAbsent(p.manhattanAreaName(r), k -> new ArrayList<>()).add(p.manhattanName());
            }
        }
        for (Map.Entry<String, List<String>> e : owners.entrySet()) {
            if (e.getValue().size() > 1) {
                out.append("// Note: Manhattan area \"").append(e.getKey()).append("\" is defined by ")
                        .append(Integer.toString(e.getValue().size())).append(" heavymatics (")
                        .append(String.join(", ", e.getValue())).append("); the later definition wins.\n");
            }
        }
    }

    public static boolean isRunning() {
        return running != null;
    }

    /** Live progress of the running folder/group export, or null when idle. */
    public static ExportQueue.Progress progress() {
        Job j = running;
        if (j == null) return null;
        int total = j.placements.size();
        float cur = j.current != null ? Math.max(0f, TerrainScanner.progress(j.current)) : 0f;
        float frac = total <= 0 ? 0f : Math.min(1f, (j.next + cur) / total);
        return new ExportQueue.Progress(j.folderName, j.written, total, frac, ExportQueue.pendingCount());
    }

    /** Called every client tick: restarts the current scan if it was unexpectedly dropped while still in a world. */
    static void tick() {
        Job j = running;
        if (j == null || j.current == null || TerrainScanner.isScanning(j.current)) return;
        if (Minecraft.getInstance().level == null) return;
        if (++j.restarts <= 3) {
            j.startCurrent();
        } else {
            Heavymatica.LOGGER.warn("folder export: skipping {} after repeated scan failures", j.current.presetName());
            j.next++;
            j.startNext();
        }
    }

    /** Drops a running folder export silently (disconnect). */
    static void cancel() {
        Job j = running;
        running = null;
        if (j != null && j.sink != null) {
            try {
                j.sink.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static final class Job {
        final String folderName;
        final List<HeavymaticPlacement> placements;
        final Path dir;
        final String baseName;
        final int totalParts;
        final int partDigits;
        Path file;
        ExportQueue.StreamingSink sink;
        int currentPart = -1;
        long totalLines;
        int written;
        int next;
        int restarts;
        HeavymaticPlacement current;

        Job(String folderName, List<HeavymaticPlacement> placements, Path dir, String baseName, int totalParts) {
            this.folderName = folderName;
            this.placements = placements;
            this.dir = dir;
            this.baseName = baseName;
            this.totalParts = totalParts;
            this.partDigits = Math.max(2, Integer.toString(totalParts).length());
        }

        void openPart(int partIndex) throws IOException {
            if (sink != null) {
                totalLines += sink.lineCount();
                sink.close();
                sink = null;
            }
            currentPart = partIndex;
            if (totalParts <= 1) {
                file = dir.resolve(baseName + ".txt");
            } else {
                String fmt = "%s.part-%0" + partDigits + "d.txt";
                file = dir.resolve(String.format(java.util.Locale.ROOT, fmt, baseName, partIndex + 1));
            }
            int from = partIndex * PART_SIZE;
            int to = Math.min(placements.size(), from + PART_SIZE);
            sink = new ExportQueue.StreamingSink(file, totalParts <= 1);
            writeHeader(folderName, placements.subList(from, to), partIndex + 1, totalParts, sink);
        }

        void startNext() {
            restarts = 0;
            if (next >= placements.size()) {
                current = null;
                finish(this);
                return;
            }
            int targetPart = next / PART_SIZE;
            if (targetPart != currentPart) {
                try {
                    openPart(targetPart);
                } catch (IOException e) {
                    Heavymatica.LOGGER.warn("could not open folder export part {}", targetPart + 1, e);
                    current = null;
                    finish(this);
                    return;
                }
            }
            current = placements.get(next);
            startCurrent();
        }

        void startCurrent() {
            HeavymaticPlacement p = current;
            TerrainScanner.start(p, scans -> {
                if (running != this || current != p) return;
                try {
                    sink.append('\n');
                    LlmExportText.writeTo(p, scans, sink);
                    written++;
                } catch (IOException e) {
                    Heavymatica.LOGGER.warn("folder export write failed for {}", p.presetName(), e);
                }
                next++;
                startNext();
            });
        }
    }

    private static void finish(Job j) {
        running = null;
        try {
            boolean copied = false;
            long lines = j.totalLines;
            if (j.sink != null) {
                try (ExportQueue.StreamingSink sink = j.sink) {
                    lines += sink.lineCount();
                    if (j.totalParts <= 1 && sink.copiedToClipboard()) {
                        copied = ExportQueue.trySetClipboard(sink.clipboardText());
                    }
                }
            }
            if (j.totalParts > 1) {
                ExportQueue.chat("Saved " + j.folderName + ": " + j.written + " heavymatics in " + j.totalParts
                        + " parts (" + lines + " lines) to " + j.dir + java.io.File.separator + j.baseName + ".part-*.txt"));   // "*" is not a legal Windows path char: no resolve()
            } else if (copied) {
                ExportQueue.chat("Copied folder " + j.folderName + ": " + j.written + " heavymatics (" + lines
                        + " lines), also saved to " + j.file);
            } else {
                ExportQueue.chat("Saved folder " + j.folderName + ": " + j.written + " heavymatics (" + lines
                        + " lines) to " + j.file + " (too large for clipboard)");
            }
        } catch (IOException e) {
            Heavymatica.LOGGER.warn("could not finalize folder export", e);
            ExportQueue.chat("Saving folder export " + j.folderName + " failed: " + e.getMessage());
        } finally {
            ExportQueue.finishCurrent();
        }
    }
}
