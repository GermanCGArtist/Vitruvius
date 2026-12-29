package dev.vitruvius.perf;

import com.google.gson.JsonObject;
import dev.vitruvius.mcp.McpServer;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.function.Function;

/**
 * MCP tools exposing {@link PerfMonitor} snapshots, peak resets, Perfetto / Chrome Trace export,
 * render-thread stack sampling, and live A/B render toggles.
 * Minecraft-free so it can be unit-tested directly against {@link McpServer}.
 */
public final class PerfTools {
    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    private final PerfMonitor monitor;
    private final Path traceDir;
    private final Function<JsonObject, JsonObject> toggleHandler;

    public PerfTools(Path traceDir) {
        this(PerfMonitor.get(), traceDir, null);
    }

    public PerfTools(PerfMonitor monitor, Path traceDir) {
        this(monitor, traceDir, null);
    }

    public PerfTools(PerfMonitor monitor, Path traceDir, Function<JsonObject, JsonObject> toggleHandler) {
        this.monitor = monitor;
        this.traceDir = traceDir;
        this.toggleHandler = toggleHandler;
    }

    public void register(McpServer server) {
        server.add(new McpServer.Tool(
                "perf_snapshot",
                "Returns a live Vitruvius performance snapshot: FPS, frame/tick timings (avg/P95/P99/max), subsystem breakdown, renderer/meshing/scene counters, GC/memory stats, recent spikes, and optionally Workbench node timings and recent slow events.",
                snapshotSchema(),
                this::snapshot
        ));
        server.add(new McpServer.Tool(
                "perf_sample",
                "Samples the live render thread's stack trace to reveal where total frame time (including Minecraft, other mods, ImGui, and GPU waits) is spent.",
                sampleSchema(),
                this::sample
        ));
        server.add(new McpServer.Tool(
                "perf_toggle",
                "Reads or toggles Vitruvius render flags for automated A/B performance testing (rendering, diffs, solid, heavymatica_outlines, reset).",
                toggleSchema(),
                this::toggle
        ));
        server.add(new McpServer.Tool(
                "perf_trace",
                "Controls Perfetto / Chrome Trace JSON recording (action: start, stop, export, or status). Open exported .json files at https://ui.perfetto.dev for a multi-threaded timeline.",
                traceSchema(),
                this::trace
        ));
        server.add(new McpServer.Tool(
                "perf_reset",
                "Resets peak frame/tick timings, rolling ring buffers, recent spikes, and recent slow events in the Vitruvius performance monitor.",
                emptySchema(),
                this::reset
        ));
    }

    private McpServer.Result snapshot(JsonObject args) {
        boolean reset = boolArg(args, "reset", false);
        boolean includeEvents = boolArg(args, "include_events", true);
        boolean includeWorkbench = boolArg(args, "include_workbench", true);
        JsonObject json = monitor.snapshotJson(includeEvents, includeWorkbench);
        if (reset) monitor.resetPeaks();
        return McpServer.Result.ok(json);
    }

    private McpServer.Result sample(JsonObject args) {
        int durationMs = intArg(args, "duration_ms", 3000);
        int intervalMs = intArg(args, "interval_ms", 2);
        int topN = intArg(args, "top_n", 25);
        JsonObject res = monitor.sampleRenderThread(durationMs, intervalMs, topN);
        if (res.has("error")) {
            return McpServer.Result.fail(res.get("error").getAsString());
        }
        return McpServer.Result.ok(res);
    }

    private McpServer.Result toggle(JsonObject args) {
        if (toggleHandler == null) {
            return McpServer.Result.fail("perf_toggle is not available in this context.");
        }
        try {
            JsonObject state = toggleHandler.apply(args == null ? new JsonObject() : args);
            if (boolArg(args, "reset", false)) {
                monitor.resetPeaks();
            }
            if (state != null) {
                state.add("summary", monitor.snapshotJson(false, false).getAsJsonObject("summary"));
            }
            return McpServer.Result.ok(state == null ? new JsonObject() : state);
        } catch (Exception e) {
            return McpServer.Result.fail("perf_toggle failed: " + e.getMessage());
        }
    }

    private McpServer.Result trace(JsonObject args) {
        String action = strArg(args, "action", "status").trim().toLowerCase();
        try {
            return switch (action) {
                case "start" -> {
                    int dur = intArg(args, "duration_seconds", 5);
                    monitor.startTrace(dur);
                    JsonObject out = traceStatusJson();
                    out.addProperty("ok", true);
                    out.addProperty("durationSeconds", Math.max(1, Math.min(120, dur)));
                    yield McpServer.Result.ok(out);
                }
                case "stop" -> {
                    monitor.stopTrace();
                    JsonObject out = traceStatusJson();
                    out.addProperty("ok", true);
                    yield McpServer.Result.ok(out);
                }
                case "export" -> {
                    String pathStr = strArg(args, "path", "");
                    Path target = pathStr.isBlank()
                            ? traceDir.resolve("vitruvius-trace-" + FILE_TS.format(Instant.now()) + ".json")
                            : Path.of(pathStr);
                    PerfMonitor.ExportResult res = monitor.exportTraceJson(target);
                    JsonObject out = new JsonObject();
                    out.addProperty("ok", true);
                    out.addProperty("path", res.path().toAbsolutePath().toString());
                    out.addProperty("spanCount", res.spanCount());
                    out.addProperty("durationSec", Math.round(res.durationSec() * 100.0) / 100.0);
                    yield McpServer.Result.ok(out);
                }
                case "status" -> {
                    JsonObject out = traceStatusJson();
                    out.addProperty("ok", true);
                    yield McpServer.Result.ok(out);
                }
                default -> McpServer.Result.fail("Unknown perf_trace action '" + action + "'. Use start, stop, export, or status.");
            };
        } catch (Exception e) {
            return McpServer.Result.fail("perf_trace failed: " + e.getMessage());
        }
    }

    private McpServer.Result reset(JsonObject args) {
        monitor.resetPeaks();
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        return McpServer.Result.ok(out);
    }

    private JsonObject traceStatusJson() {
        JsonObject out = new JsonObject();
        out.addProperty("active", monitor.isTracing());
        out.addProperty("remainingSec", Math.round(monitor.traceRemainingSec() * 100.0) / 100.0);
        out.addProperty("spanCount", monitor.traceSpanCount());
        return out;
    }

    private static JsonObject emptySchema() {
        JsonObject s = new JsonObject();
        s.addProperty("type", "object");
        s.add("properties", new JsonObject());
        return s;
    }

    private static JsonObject snapshotSchema() {
        JsonObject props = new JsonObject();
        props.add("reset", prop("boolean", "Reset peaks and rolling buffers after capturing this snapshot."));
        props.add("include_events", prop("boolean", "Include recent slow async/I/O events (default true)."));
        props.add("include_workbench", prop("boolean", "Include latest Workbench evaluation node timings (default true)."));
        JsonObject s = new JsonObject();
        s.addProperty("type", "object");
        s.add("properties", props);
        return s;
    }

    private static JsonObject sampleSchema() {
        JsonObject props = new JsonObject();
        props.add("duration_ms", prop("integer", "Sampling duration in milliseconds (200-15000, default 3000)."));
        props.add("interval_ms", prop("integer", "Sampling interval in milliseconds (1-20, default 2)."));
        props.add("top_n", prop("integer", "Number of top self/inclusive methods to return (5-60, default 25)."));
        JsonObject s = new JsonObject();
        s.addProperty("type", "object");
        s.add("properties", props);
        return s;
    }

    private static JsonObject toggleSchema() {
        JsonObject props = new JsonObject();
        props.add("rendering", prop("boolean", "Toggle LiveScene schematic rendering."));
        props.add("diffs", prop("boolean", "Toggle world-diff overlay rendering."));
        props.add("solid", prop("boolean", "Toggle solid project rendering (true = alpha 1.0, false = ghost 0.70)."));
        props.add("heavymatica_outlines", prop("boolean", "Toggle Heavymatica outline gizmos."));
        props.add("reset", prop("boolean", "Reset PerfMonitor ring buffers and peaks after applying toggles."));
        JsonObject s = new JsonObject();
        s.addProperty("type", "object");
        s.add("properties", props);
        return s;
    }

    private static JsonObject traceSchema() {
        JsonObject props = new JsonObject();
        props.add("action", prop("string", "One of: start, stop, export, status."));
        props.add("duration_seconds", prop("integer", "Recording duration when action=start (1-120, default 5)."));
        props.add("path", prop("string", "Optional output .json file path when action=export."));
        JsonObject s = new JsonObject();
        s.addProperty("type", "object");
        s.add("properties", props);
        return s;
    }

    private static JsonObject prop(String type, String description) {
        JsonObject o = new JsonObject();
        o.addProperty("type", type);
        o.addProperty("description", description);
        return o;
    }

    private static boolean boolArg(JsonObject args, String key, boolean def) {
        return args != null && args.has(key) && args.get(key).isJsonPrimitive() ? args.get(key).getAsBoolean() : def;
    }

    private static int intArg(JsonObject args, String key, int def) {
        return args != null && args.has(key) && args.get(key).isJsonPrimitive() ? args.get(key).getAsInt() : def;
    }

    private static String strArg(JsonObject args, String key, String def) {
        return args != null && args.has(key) && args.get(key).isJsonPrimitive() ? args.get(key).getAsString() : def;
    }
}
