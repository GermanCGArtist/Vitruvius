package dev.vitruvius.editor.workbench;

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
 * {@code feedback_latest}) on {@link McpServer}. See {@code docs/qa-workflow.md}.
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
                        str("placement_id", "Optional LiveScene placement ID", false)),
                this::reloadAsset));

        server.add(new Tool(
                "qa_lint",
                "Run state & connection linter (bare walls/bars/fences, isolated walls, torches on railings, unpaired rails, 16M volume limit) on a .vgs/.lasm file.",
                schema(
                        str("path", "Path to .vgs or .lasm file", true),
                        bool("structural", "Include floating blocks and merge overlap checks; default false")),
                this::qaLint));

        server.add(new Tool(
                "feedback_latest",
                "Load the latest annotated screenshot feedback bundle (prompt.md, meta.json, and optionally annotated.png). See docs/qa-workflow.md.",
                schema(bool("include_image", "Include annotated.png in the response; default true")),
                this::feedbackLatest));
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
        LiveAssetWatcher.ReloadResult res = watcher.reloadFile(placementId, file, Map.of());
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
        try {
            AssemblyGraph graph = VgsReload.isVgs(file)
                    ? VgsReload.load(file).graph()
                    : dev.vitruvius.editor.io.AssemblyIo.read(file).graph;
            if (graph == null) return Result.fail("No procedural workbench graph in " + file.getFileName());
            graph.validate();
            GraphEvaluator eval = new GraphEvaluator(graph, new WorkbenchCli.HeadlessSources(file.getParent()), null);
            Object val = eval.evaluate(graph.output);
            if (!(val instanceof GraphEvaluator.Geometry geo)) {
                return Result.fail("Assembly output is not geometry");
            }
            AssetQaLinter.Report report = AssetQaLinter.lint(geo, null, structural);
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

    private static JsonObject schema(Prop... props) {
        JsonObject root = new JsonObject();
        root.addProperty("type", "object");
        JsonObject properties = new JsonObject();
        com.google.gson.JsonArray required = new com.google.gson.JsonArray();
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

    private record Prop(String name, String type, String description, boolean required) {}
    private static Prop str(String n, String d, boolean r) { return new Prop(n, "string", d, r); }
    private static Prop bool(String n, String d) { return new Prop(n, "boolean", d, false); }
}
