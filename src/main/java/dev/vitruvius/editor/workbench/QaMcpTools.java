package dev.vitruvius.editor.workbench;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.vitruvius.mcp.McpServer;
import dev.vitruvius.mcp.McpServer.Result;
import dev.vitruvius.mcp.McpServer.Tool;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Registers the Asset Iteration & QA MCP tools ({@code reload_asset}, {@code qa_lint},
 * {@code feedback_latest}, {@code camera_rig}, {@code qa_overlays}, {@code run_matrix})
 * on {@link McpServer}. See {@code docs/qa-workflow.md}.
 */
public final class QaMcpTools {
    private final LiveAssetWatcher watcher;
    private final Supplier<Path> feedbackRootSupplier;

    public QaMcpTools(LiveAssetWatcher watcher, Supplier<Path> feedbackRootSupplier) {
        this.watcher = watcher;
        this.feedbackRootSupplier = feedbackRootSupplier;
    }

    public void register(McpServer server) {
        server.add(new Tool(
                "reload_asset",
                "Headlessly re-evaluate a linked .vgs/.lasm file off-thread, run AssetQaLinter, and trigger live preview reload. See docs/qa-workflow.md.",
                schema(
                        str("path", "Path to .vgs or .lasm file", true),
                        str("placement_id", "Optional LiveScene placement ID", false),
                        obj("overrides", "Optional parameter override map (JSON object)"),
                        bool("structural", "Include floating blocks and merge overlap checks; default false")),
                this::reloadAsset));

        server.add(new Tool(
                "qa_lint",
                "Run state & connection linter (bare walls/bars/fences, isolated walls, torches on railings, unpaired rails, 16M volume limit, and eval diagnostics) on a .vgs/.lasm file.",
                schema(
                        str("path", "Path to .vgs or .lasm file", true),
                        obj("overrides", "Optional parameter override map (JSON object)"),
                        bool("structural", "Include floating blocks and merge overlap checks; default false")),
                this::qaLint));

        server.add(new Tool(
                "feedback_latest",
                "Load the latest annotated screenshot feedback bundle (prompt.md, meta.json, and optionally annotated.png). See docs/qa-workflow.md.",
                schema(bool("include_image", "Include annotated.png in the response; default true")),
                this::feedbackLatest));

        server.add(new Tool(
                "camera_rig",
                "Manage named qa-cameras.json bookmarks, capture headless renders, and diff before/after PNGs (actions: list, init, capture, diff).",
                schema(
                        str("action", "list, init, capture, or diff", true),
                        str("rig_path", "Path to qa-cameras.json", false),
                        str("bookmark", "Bookmark name (for capture)", false),
                        str("asset", "Path to .vgs or .lasm file (for capture)", false),
                        str("out_png", "Optional output PNG path (for capture)", false),
                        str("before_png", "Before PNG path (for diff)", false),
                        str("after_png", "After PNG path (for diff)", false),
                        str("diff_out", "Optional output path for diff heatmap PNG", false)),
                this::cameraRig));

        server.add(new Tool(
                "qa_overlays",
                "Toggle live visual QA overlays (block-light heatmap, clearance envelope, lint markers) and interactive X/Y/Z slice plane.",
                schema(
                        bool("light", "Toggle block-light heatmap overlay"),
                        bool("clearance", "Toggle clearance envelope overlay"),
                        bool("lint", "Toggle lint markers overlay"),
                        num("min_clearance", "Minimum clearance headroom in blocks (1..32)"),
                        bool("slice_enabled", "Enable or disable X/Y/Z slice clipping plane"),
                        str("slice_axis", "Slice axis: x, y, or z", false),
                        num("slice_at", "Slice plane coordinate")),
                this::qaOverlays));

        server.add(new Tool(
                "run_matrix",
                "Run parameter preset sweep from qa-matrix.json and emit HTML/Markdown/JSON QA reports with thumbnails.",
                schema(
                        str("asset", "Path to .vgs or .lasm file", true),
                        str("config_path", "Optional qa-matrix.json path", false),
                        str("out_dir", "Output directory for report.html, report.md, thumbnails", false),
                        num("size", "Thumbnail size in pixels (default 256)"),
                        bool("structural", "Include floating/overlap checks; default true")),
                this::runMatrix));
    }

    private Result reloadAsset(JsonObject args) {
        if (!args.has("path") || args.get("path").getAsString().isBlank()) {
            return Result.fail("Missing required argument: path");
        }
        Path file = Path.of(args.get("path").getAsString()).toAbsolutePath().normalize();
        if (!Files.isRegularFile(file)) {
            return Result.fail("File not found: " + file);
        }
        String placementId = args.has("placement_id") ? args.get("placement_id").getAsString() : null;
        boolean structural = args.has("structural") && args.get("structural").getAsBoolean();
        Map<String, JsonElement> overrides = parseOverrides(args);
        LiveAssetWatcher.ReloadResult res = watcher.reloadFile(placementId, file, overrides, structural);
        return res.ok() ? Result.ok(res.toJson()) : Result.fail(res.toJson().toString());
    }

    private Result qaLint(JsonObject args) {
        if (!args.has("path") || args.get("path").getAsString().isBlank()) {
            return Result.fail("Missing required argument: path");
        }
        Path file = Path.of(args.get("path").getAsString()).toAbsolutePath().normalize();
        if (!Files.isRegularFile(file)) {
            return Result.fail("File not found: " + file);
        }
        boolean structural = args.has("structural") && args.get("structural").getAsBoolean();
        Map<String, JsonElement> overrides = parseOverrides(args);
        try {
            AssemblyGraph graph = VgsReload.isVgs(file)
                    ? VgsReload.load(file).graph()
                    : dev.vitruvius.editor.io.AssemblyIo.read(file).graph;
            if (graph == null) return Result.fail("No procedural workbench graph in " + file.getFileName());
            graph.validate();
            GraphEvaluator eval = new GraphEvaluator(
                    graph,
                    new WorkbenchCli.HeadlessSources(file.getParent()),
                    overrides.isEmpty() ? null : overrides);
            Object val = eval.evaluate(graph.output);
            if (!(val instanceof GraphEvaluator.Geometry geo)) {
                return Result.fail("Assembly output is not geometry");
            }
            AssetQaLinter.Report report = AssetQaLinter.lint(geo, new Origin(List.of(), graph.output), structural);
            return Result.ok(report.toJson());
        } catch (Exception ex) {
            return Result.fail(ex.getClass().getSimpleName() + ": " + ex.getMessage());
        }
    }

    private Result feedbackLatest(JsonObject args) {
        boolean includeImage = !args.has("include_image") || args.get("include_image").getAsBoolean();
        try {
            FeedbackBundle.Loaded loaded = FeedbackBundle.loadLatest(feedbackRootSupplier.get(), includeImage);
            if (loaded == null) return Result.fail("No feedback bundle saved yet.");
            JsonObject out = new JsonObject();
            out.addProperty("dir", loaded.dir().toString());
            out.addProperty("prompt", loaded.promptText());
            out.add("meta", loaded.meta());
            if (loaded.annotatedPng() != null && loaded.annotatedPng().length > 0) {
                return Result.withImages(out, List.of(loaded.annotatedPng()));
            }
            return Result.ok(out);
        } catch (Exception ex) {
            return Result.fail("Failed to load latest feedback bundle: " + ex.getMessage());
        }
    }

    private Result cameraRig(JsonObject args) {
        String action = args.has("action") ? args.get("action").getAsString() : "list";
        try {
            return switch (action) {
                case "list" -> {
                    Path p = Path.of(args.has("rig_path") ? args.get("rig_path").getAsString() : CameraRig.DEFAULT_FILENAME);
                    yield Result.ok(CameraRig.load(p).toJson());
                }
                case "init" -> {
                    Path p = Path.of(args.has("rig_path") ? args.get("rig_path").getAsString() : CameraRig.DEFAULT_FILENAME);
                    CameraRig rig = CameraRig.defaultHighwayRig(0, 56, 0);
                    rig.save(p);
                    yield Result.ok(rig.toJson());
                }
                case "capture" -> {
                    if (!args.has("asset") || args.get("asset").getAsString().isBlank()) {
                        yield Result.fail("capture requires asset (.vgs or .lasm)");
                    }
                    Path asset = Path.of(args.get("asset").getAsString()).toAbsolutePath().normalize();
                    if (!Files.isRegularFile(asset)) {
                        yield Result.fail("Asset not found: " + asset);
                    }
                    Path rigPath = Path.of(args.has("rig_path") ? args.get("rig_path").getAsString() : CameraRig.DEFAULT_FILENAME);
                    CameraRig rig = CameraRig.load(rigPath);
                    String bmName = args.has("bookmark") ? args.get("bookmark").getAsString() : "top_plan";
                    CameraRig.Bookmark bm = rig.get(bmName);
                    if (bm == null) {
                        yield Result.fail("Unknown bookmark: " + bmName + " (available: " + rig.list().stream().map(CameraRig.Bookmark::name).toList() + ")");
                    }
                    AssemblyGraph graph = VgsReload.isVgs(asset)
                            ? VgsReload.load(asset).graph()
                            : dev.vitruvius.editor.io.AssemblyIo.read(asset).graph;
                    if (graph == null) yield Result.fail("No procedural workbench graph in " + asset.getFileName());
                    graph.validate();
                    GraphEvaluator eval = new GraphEvaluator(graph, new WorkbenchCli.HeadlessSources(asset.getParent()), null);
                    Object val = eval.evaluate(graph.output);
                    if (!(val instanceof GraphEvaluator.Geometry geo)) {
                        yield Result.fail("Assembly output is not geometry");
                    }
                    PreviewImage.View view = bm.pitch() >= 75f ? PreviewImage.View.TOP
                            : bm.pitch() <= -75f ? PreviewImage.View.BOTTOM
                            : PreviewImage.View.ISO_SE;
                    byte[] png = PreviewImage.render(geo, view, bm.size());
                    if (args.has("out_png")) {
                        Path out = Path.of(args.get("out_png").getAsString()).toAbsolutePath().normalize();
                        if (out.getParent() != null) Files.createDirectories(out.getParent());
                        Files.write(out, png);
                    }
                    JsonObject meta = new JsonObject();
                    meta.addProperty("bookmark", bm.name());
                    meta.addProperty("view", view.name());
                    meta.addProperty("size", bm.size());
                    meta.addProperty("blocks", geo.blocks.size());
                    meta.add("camera", bm.toJson());
                    yield Result.withImages(meta, List.of(png));
                }
                case "diff" -> {
                    if (!args.has("before_png") || !args.has("after_png")) {
                        yield Result.fail("diff requires before_png and after_png");
                    }
                    byte[] a = Files.readAllBytes(Path.of(args.get("before_png").getAsString()));
                    byte[] b = Files.readAllBytes(Path.of(args.get("after_png").getAsString()));
                    CameraRig.DiffResult diff = CameraRig.diffPng(a, b, 8);
                    if (args.has("diff_out")) {
                        Path out = Path.of(args.get("diff_out").getAsString());
                        if (out.getParent() != null) Files.createDirectories(out.getParent());
                        Files.write(out, diff.heatmapPng());
                    }
                    yield Result.withImages(diff.toJson(), List.of(diff.heatmapPng()));
                }
                default -> Result.fail("Unknown camera_rig action: " + action);
            };
        } catch (Exception ex) {
            return Result.fail(ex.getClass().getSimpleName() + ": " + ex.getMessage());
        }
    }

    private Result qaOverlays(JsonObject args) {
        QaOverlayState st = QaOverlayState.shared();
        if (args.has("light")) st.setBlockLightHeatmap(args.get("light").getAsBoolean());
        if (args.has("clearance")) st.setClearanceEnvelope(args.get("clearance").getAsBoolean());
        if (args.has("lint")) st.setLintMarkers(args.get("lint").getAsBoolean());
        if (args.has("min_clearance")) st.setMinClearance(args.get("min_clearance").getAsInt());
        if (args.has("slice_enabled") || args.has("slice_axis") || args.has("slice_at")) {
            boolean en = args.has("slice_enabled") ? args.get("slice_enabled").getAsBoolean() : st.sliceEnabled();
            String ax = args.has("slice_axis") ? args.get("slice_axis").getAsString() : st.sliceAxis();
            int at = args.has("slice_at") ? args.get("slice_at").getAsInt() : st.sliceAt();
            st.setSlice(en, ax, at);
        }
        return Result.ok(st.toJson());
    }

    private Result runMatrix(JsonObject args) {
        if (!args.has("asset") || args.get("asset").getAsString().isBlank()) {
            return Result.fail("Missing required argument: asset");
        }
        Path asset = Path.of(args.get("asset").getAsString()).toAbsolutePath().normalize();
        if (!Files.isRegularFile(asset)) return Result.fail("Asset not found: " + asset);
        Path cfg = args.has("config_path")
                ? Path.of(args.get("config_path").getAsString())
                : (asset.getParent() != null ? asset.getParent().resolve(MatrixRunner.DEFAULT_CONFIG) : Path.of(MatrixRunner.DEFAULT_CONFIG));
        Path outDir = args.has("out_dir")
                ? Path.of(args.get("out_dir").getAsString()).toAbsolutePath().normalize()
                : (asset.getParent() != null
                        ? asset.getParent().resolve("qa-matrix").resolve(VgsReload.stripExtension(asset.getFileName().toString()))
                        : Path.of("tmp/qa-matrix").resolve(VgsReload.stripExtension(asset.getFileName().toString())).toAbsolutePath().normalize());
        int size = args.has("size") ? args.get("size").getAsInt() : 256;
        boolean structural = !args.has("structural") || args.get("structural").getAsBoolean();
        try {
            List<MatrixRunner.Preset> presets = MatrixRunner.loadPresets(cfg);
            MatrixRunner.RunResult res = MatrixRunner.run(asset, presets, outDir, size, structural);
            return Result.ok(res.toJson());
        } catch (Exception ex) {
            return Result.fail(ex.getClass().getSimpleName() + ": " + ex.getMessage());
        }
    }

    private static JsonObject schema(Prop... props) {
        JsonObject root = new JsonObject();
        root.addProperty("type", "object");
        JsonObject properties = new JsonObject();
        JsonArray required = new JsonArray();
        for (Prop p : props) {
            JsonObject o = new JsonObject();
            o.addProperty("type", p.type);
            o.addProperty("description", p.description);
            properties.add(p.name, o);
            if (p.required) required.add(p.name);
        }
        root.add("properties", properties);
        if (!required.isEmpty()) root.add("required", required);
        return root;
    }

    private static Map<String, JsonElement> parseOverrides(JsonObject args) {
        if (!args.has("overrides") || !args.get("overrides").isJsonObject()) return Map.of();
        Map<String, JsonElement> map = new java.util.LinkedHashMap<>();
        for (var e : args.getAsJsonObject("overrides").entrySet()) {
            map.put(e.getKey(), e.getValue().deepCopy());
        }
        return map;
    }

    private record Prop(String name, String type, String description, boolean required) {}
    private static Prop str(String n, String d, boolean r) { return new Prop(n, "string", d, r); }
    private static Prop bool(String n, String d) { return new Prop(n, "boolean", d, false); }
    private static Prop num(String n, String d) { return new Prop(n, "number", d, false); }
    private static Prop obj(String n, String d) { return new Prop(n, "object", d, false); }
}
