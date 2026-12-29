package dev.vitruvius.perf;

import com.google.gson.JsonObject;
import dev.vitruvius.mcp.McpServer;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/**
 * MCP tools exposing {@link PerfMonitor} snapshots, peak resets, and Perfetto / Chrome Trace export.
 * Minecraft-free so it can be unit-tested directly against {@link McpServer}.
 */
public final class PerfTools {
    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    private final PerfMonitor monitor;
    private final Path traceDir;

    public PerfTools(Path traceDir) {
        this(PerfMonitor.get(), traceDir);
    }

    public PerfTools(PerfMonitor monitor, Path traceDir) {
        this.monitor = monitor;
        this.traceDir = traceDir;
    }

    public void register(McpServer server) {
        server.add(new McpServer.Tool(
                "perf_snapshot",
                "Returns a live Vitruvius performance snapshot: FPS, frame/tick timings (avg/P95/P99/max), subsystem breakdown, renderer/meshing/scene counters, GC/memory stats, recent spikes, and optionally Workbench node timings and recent slow events.",
                snapshotSchema(),
                this::snapshot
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
