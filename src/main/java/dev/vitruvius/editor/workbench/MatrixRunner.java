package dev.vitruvius.editor.workbench;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vitruvius.editor.io.AssemblyIo;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java parameter matrix sweep runner: evaluates an asset across named parameter presets,
 * runs {@link AssetQaLinter} (including 16M volume budget, floating blocks, and merge overlaps),
 * renders headless isometric thumbnails, and emits {@code report.html}, {@code report.md},
 * and {@code report.json}.
 */
public final class MatrixRunner {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    public static final String DEFAULT_CONFIG = "qa-matrix.json";

    /** One named parameter preset in {@code qa-matrix.json}. */
    public record Preset(String name, Map<String, JsonElement> overrides) {}

    /** Evaluation + lint outcome for a single preset. */
    public record PresetResult(
            String name,
            boolean ok,
            long elapsedMs,
            int blocks,
            long volume,
            boolean overVolumeLimit,
            int overlaps,
            int lintErrors,
            int lintWarnings,
            Map<String, Integer> countsByKind,
            String thumbnailFile,
            String error
    ) {
        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("name", name);
            o.addProperty("ok", ok);
            o.addProperty("elapsed_ms", elapsedMs);
            o.addProperty("blocks", blocks);
            o.addProperty("volume", volume);
            o.addProperty("over_volume_limit", overVolumeLimit);
            o.addProperty("overlaps", overlaps);
            o.addProperty("lint_errors", lintErrors);
            o.addProperty("lint_warnings", lintWarnings);
            JsonObject kinds = new JsonObject();
            countsByKind.forEach(kinds::addProperty);
            o.add("counts_by_kind", kinds);
            if (thumbnailFile != null) o.addProperty("thumbnail", thumbnailFile);
            if (error != null) o.addProperty("error", error);
            return o;
        }
    }

    /** Complete matrix run summary and output paths. */
    public record RunResult(Path asset, Path outDir, Path htmlReport, Path mdReport, Path jsonReport, List<PresetResult> results) {
        public int failedCount() {
            int n = 0;
            for (PresetResult r : results) if (!r.ok() || r.lintErrors() > 0 || r.overVolumeLimit()) n++;
            return n;
        }

        public JsonObject toJson() {
            JsonObject root = new JsonObject();
            root.addProperty("asset", asset.toAbsolutePath().normalize().toString());
            root.addProperty("out_dir", outDir.toAbsolutePath().normalize().toString());
            root.addProperty("html_report", htmlReport.toAbsolutePath().normalize().toString());
            root.addProperty("md_report", mdReport.toAbsolutePath().normalize().toString());
            root.addProperty("total", results.size());
            root.addProperty("failed", failedCount());
            JsonArray arr = new JsonArray();
            for (PresetResult r : results) arr.add(r.toJson());
            root.add("results", arr);
            return root;
        }
    }

    private MatrixRunner() {}

    public static List<Preset> loadPresets(Path configFile) throws IOException {
        if (configFile == null || !Files.isRegularFile(configFile)) {
            return List.of(new Preset("default", Map.of()));
        }
        JsonObject root = JsonParser.parseString(Files.readString(configFile, StandardCharsets.UTF_8)).getAsJsonObject();
        List<Preset> out = new ArrayList<>();
        if (root.has("presets") && root.get("presets").isJsonArray()) {
            for (JsonElement el : root.getAsJsonArray("presets")) {
                if (!el.isJsonObject()) continue;
                JsonObject obj = el.getAsJsonObject();
                String name = obj.has("name") ? obj.get("name").getAsString() : "preset_" + out.size();
                Map<String, JsonElement> ov = new LinkedHashMap<>();
                if (obj.has("overrides") && obj.get("overrides").isJsonObject()) {
                    for (var e : obj.getAsJsonObject("overrides").entrySet()) {
                        ov.put(e.getKey(), e.getValue().deepCopy());
                    }
                }
                out.add(new Preset(name, ov));
            }
        }
        return out.isEmpty() ? List.of(new Preset("default", Map.of())) : out;
    }

    public static RunResult run(Path assetFile, List<Preset> presets, Path outDir, int thumbSize, boolean includeStructural) throws IOException {
        Path absAsset = assetFile.toAbsolutePath().normalize();
        Path absOut = outDir.toAbsolutePath().normalize();
        Files.createDirectories(absOut);

        AssemblyGraph baseGraph;
        if (VgsReload.isVgs(absAsset)) {
            baseGraph = VgsReload.load(absAsset).graph();
        } else {
            AssemblyIo.Lasm lasm = AssemblyIo.read(absAsset);
            if (lasm.graph == null) {
                throw new IllegalArgumentException(absAsset.getFileName() + " has no procedural workbench graph");
            }
            baseGraph = lasm.graph;
        }
        baseGraph.validate();

        List<PresetResult> results = new ArrayList<>();
        int size = thumbSize <= 0 ? 256 : Math.min(512, thumbSize);

        for (Preset preset : presets) {
            long start = System.nanoTime();
            try {
                Map<String, JsonElement> ov = preset.overrides().isEmpty() ? null : preset.overrides();
                GraphEvaluator eval = new GraphEvaluator(baseGraph, new WorkbenchCli.HeadlessSources(absAsset.getParent()), ov);
                Object val = eval.evaluate(baseGraph.output);
                long ms = (System.nanoTime() - start) / 1_000_000L;
                if (!(val instanceof GraphEvaluator.Geometry geo)) {
                    results.add(new PresetResult(preset.name(), false, ms, 0, 0L, false, 0, 1, 0, Map.of(), null, "Output is not geometry"));
                    continue;
                }
                AssetQaLinter.Report lint = AssetQaLinter.lint(geo, null, includeStructural);
                String thumbName = null;
                String thumbError = null;
                if (!geo.blocks.isEmpty() && geo.blocks.size() <= 400_000) {
                    try {
                        byte[] png = PreviewImage.render(geo, PreviewImage.View.ISO_SE, size);
                        thumbName = "thumb_" + sanitize(preset.name()) + ".png";
                        Files.write(absOut.resolve(thumbName), png);
                    } catch (Throwable ex) {
                        thumbError = "thumbnail failed: " + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
                    }
                }
                results.add(new PresetResult(
                        preset.name(), true, ms, lint.blockCount(), lint.volume(),
                        lint.overVolumeLimit(), geo.overlaps, lint.errors(), lint.warnings(),
                        lint.countsByKind(), thumbName, thumbError));
            } catch (Throwable ex) {
                long ms = (System.nanoTime() - start) / 1_000_000L;
                String msg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                results.add(new PresetResult(preset.name(), false, ms, 0, 0L, false, 0, 1, 0, Map.of(), null, msg));
            }
        }

        Path htmlPath = absOut.resolve("report.html");
        Path mdPath = absOut.resolve("report.md");
        Path jsonPath = absOut.resolve("report.json");

        RunResult summary = new RunResult(absAsset, absOut, htmlPath, mdPath, jsonPath, List.copyOf(results));
        Files.writeString(mdPath, renderMarkdown(summary), StandardCharsets.UTF_8);
        Files.writeString(htmlPath, renderHtml(summary), StandardCharsets.UTF_8);
        Files.writeString(jsonPath, GSON.toJson(summary.toJson()), StandardCharsets.UTF_8);
        return summary;
    }

    private static String renderMarkdown(RunResult run) {
        StringBuilder sb = new StringBuilder();
        sb.append("# QA Matrix Report — ").append(run.asset().getFileName()).append("\n\n");
        sb.append("| Preset | Status | Time | Blocks | Volume (vs 16M) | Overlaps | Errors | Warnings | Thumbnail |\n");
        sb.append("| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | --- |\n");
        for (PresetResult r : run.results()) {
            String status = (!r.ok() || r.lintErrors() > 0 || r.overVolumeLimit()) ? "FAIL" : (r.lintWarnings() > 0 ? "WARN" : "PASS");
            double pct = Math.round((r.volume() * 1000.0) / AssetQaLinter.Report.WORKBENCH_VOLUME_LIMIT) / 10.0;
            String thumb = r.thumbnailFile() == null ? "—" : "![" + r.name() + "](" + r.thumbnailFile() + ")";
            sb.append(String.format(Locale.ROOT,
                    "| `%s` | **%s** | %d ms | %,d | %,d (%.1f%%) | %,d | %d | %d | %s |\n",
                    r.name(), status, r.elapsedMs(), r.blocks(), r.volume(), pct, r.overlaps(),
                    r.lintErrors(), r.lintWarnings(), thumb));
        }
        return sb.toString();
    }

    private static String renderHtml(RunResult run) {
        StringBuilder sb = new StringBuilder();
        sb.append("""
                <!doctype html><html lang="en"><head><meta charset="utf-8">
                <title>Vitruvius QA Matrix</title>
                <style>
                body{font-family:system-ui,-apple-system,sans-serif;background:#14171d;color:#e6edf3;margin:24px}
                h1{font-size:20px;margin-bottom:16px}
                table{border-collapse:collapse;width:100%;background:#1b2029;border-radius:8px;overflow:hidden}
                th,td{padding:10px 12px;border-bottom:1px solid #2b3240;text-align:left;vertical-align:middle}
                th{background:#222834;font-size:12px;text-transform:uppercase;color:#9aa7b8}
                .pass{color:#4ade80;font-weight:700}.warn{color:#fbbf24;font-weight:700}.fail{color:#f87171;font-weight:700}
                img{width:144px;height:144px;object-fit:contain;background:#0f1217;border-radius:4px}
                .err{color:#fca5a5;font-size:12px}
                </style></head><body>
                """);
        sb.append("<h1>Vitruvius QA Matrix — ").append(esc(run.asset().getFileName().toString())).append("</h1>\n");
        sb.append("<table><thead><tr><th>Thumb</th><th>Preset</th><th>Status</th><th>Time</th><th>Blocks</th><th>Volume / 16M</th><th>Overlaps</th><th>Lint (E/W)</th></tr></thead><tbody>\n");
        for (PresetResult r : run.results()) {
            boolean fail = !r.ok() || r.lintErrors() > 0 || r.overVolumeLimit();
            String cls = fail ? "fail" : (r.lintWarnings() > 0 ? "warn" : "pass");
            String label = fail ? "FAIL" : (r.lintWarnings() > 0 ? "WARN" : "PASS");
            double pct = Math.round((r.volume() * 1000.0) / AssetQaLinter.Report.WORKBENCH_VOLUME_LIMIT) / 10.0;
            sb.append("<tr>");
            sb.append("<td>").append(r.thumbnailFile() == null ? "—" : "<img src=\"" + esc(r.thumbnailFile()) + "\" alt=\"" + esc(r.name()) + "\">").append("</td>");
            sb.append("<td><code>").append(esc(r.name())).append("</code>");
            if (r.error() != null) sb.append("<div class=\"err\">").append(esc(r.error())).append("</div>");
            sb.append("</td>");
            sb.append("<td class=\"").append(cls).append("\">").append(label).append("</td>");
            sb.append("<td>").append(r.elapsedMs()).append(" ms</td>");
            sb.append("<td>").append(String.format(Locale.ROOT, "%,d", r.blocks())).append("</td>");
            sb.append("<td>").append(String.format(Locale.ROOT, "%,d (%.1f%%)", r.volume(), pct)).append("</td>");
            sb.append("<td>").append(String.format(Locale.ROOT, "%,d", r.overlaps())).append("</td>");
            sb.append("<td>").append(r.lintErrors()).append(" / ").append(r.lintWarnings()).append("</td>");
            sb.append("</tr>\n");
        }
        sb.append("</tbody></table></body></html>\n");
        return sb.toString();
    }

    private static String sanitize(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]+", "_");
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
