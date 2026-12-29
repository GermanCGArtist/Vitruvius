package dev.vitruvius.perf;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vitruvius.mcp.McpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class PerfToolsTest {
    private static JsonObject call(McpServer server, String tool, JsonObject args) {
        JsonObject req = new JsonObject();
        req.addProperty("jsonrpc", "2.0");
        req.addProperty("id", 1);
        req.addProperty("method", "tools/call");
        JsonObject params = new JsonObject();
        params.addProperty("name", tool);
        params.add("arguments", args == null ? new JsonObject() : args);
        req.add("params", params);
        JsonObject resp = server.handle(req).getAsJsonObject();
        JsonObject result = resp.getAsJsonObject("result");
        assertFalse(result.has("isError") && result.get("isError").getAsBoolean(), "Unexpected tool error: " + resp);
        String text = result.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString();
        return JsonParser.parseString(text).getAsJsonObject();
    }

    @Test
    void snapshotTraceAndResetToolsWork(@TempDir Path dir) {
        PerfMonitor pm = new PerfMonitor();
        McpServer server = new McpServer("vitruvius-test", "1.0", "test");
        new PerfTools(pm, dir).register(server);

        pm.beginFrame();
        pm.record(PerfSlot.RENDER_DRAW, 3_000_000L);
        pm.endFrame();

        JsonObject snap = call(server, "perf_snapshot", new JsonObject());
        assertEquals(1, snap.getAsJsonObject("summary").get("frameSamples").getAsInt());

        JsonObject startArgs = new JsonObject();
        startArgs.addProperty("action", "start");
        startArgs.addProperty("duration_seconds", 10);
        JsonObject started = call(server, "perf_trace", startArgs);
        assertTrue(started.get("active").getAsBoolean());

        pm.beginFrame();
        pm.record(PerfSlot.RENDER_PREP, 1_000_000L);
        pm.endFrame();

        JsonObject statusArgs = new JsonObject();
        statusArgs.addProperty("action", "status");
        JsonObject status = call(server, "perf_trace", statusArgs);
        assertTrue(status.get("active").getAsBoolean());
        assertTrue(status.get("spanCount").getAsInt() >= 1);

        Path traceFile = dir.resolve("mcp-trace.json");
        JsonObject exportArgs = new JsonObject();
        exportArgs.addProperty("action", "export");
        exportArgs.addProperty("path", traceFile.toString());
        JsonObject exported = call(server, "perf_trace", exportArgs);
        assertTrue(exported.get("ok").getAsBoolean());
        assertTrue(Files.exists(traceFile));
        assertTrue(exported.get("spanCount").getAsInt() >= 1);

        JsonObject reset = call(server, "perf_reset", new JsonObject());
        assertTrue(reset.get("ok").getAsBoolean());
        assertEquals(0, pm.frameSampleCount());
    }
}
