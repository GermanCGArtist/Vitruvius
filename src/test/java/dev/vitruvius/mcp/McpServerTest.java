package dev.vitruvius.mcp;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class McpServerTest {
    private static McpServer server() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        return new McpServer("vitruvius", "test", "hello")
                .add(new McpServer.Tool("echo", "Echoes", schema, a -> McpServer.Result.ok(a.toString())))
                .add(new McpServer.Tool("boom", "Fails", schema, a -> { throw new IllegalArgumentException("no"); }));
    }

    private static String post(int port, String body, String origin) throws IOException {
        try (Socket s = new Socket("127.0.0.1", port)) {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            String head = "POST /mcp HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\nAccept: application/json, text/event-stream\r\n"
                    + (origin == null ? "" : "Origin: " + origin + "\r\n") + "Content-Length: " + bytes.length + "\r\nConnection: close\r\n\r\n";
            OutputStream out = s.getOutputStream();
            out.write(head.getBytes(StandardCharsets.ISO_8859_1));
            out.write(bytes);
            out.flush();
            return new String(s.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test void speaksJsonRpcOverHttp() throws Exception {
        McpServer server = server();
        int port = server.start(0);
        try {
            String init = post(port, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},\"clientInfo\":{\"name\":\"t\",\"version\":\"1\"}}}", null);
            assertTrue(init.startsWith("HTTP/1.1 200"), init);
            JsonObject result = JsonParser.parseString(init.substring(init.indexOf("\r\n\r\n") + 4)).getAsJsonObject().getAsJsonObject("result");
            assertEquals("2025-03-26", result.get("protocolVersion").getAsString());
            assertEquals("vitruvius", result.getAsJsonObject("serverInfo").get("name").getAsString());
            assertTrue(post(port, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}", null).startsWith("HTTP/1.1 202"));
            String call = post(port, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"echo\",\"arguments\":{\"a\":1}}}", "http://localhost:6274");
            assertTrue(call.contains("{\\\"a\\\":1}"), call);
            assertTrue(post(port, "{}", "https://evil.example").startsWith("HTTP/1.1 403"));
        } finally {
            server.stop();
        }
    }

    @Test void toolErrorsAreResultsNotProtocolErrors() {
        var r = server().handle(JsonParser.parseString("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"boom\"}}"))
                .getAsJsonObject();
        assertTrue(r.getAsJsonObject("result").get("isError").getAsBoolean());
        var unknown = server().handle(JsonParser.parseString("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":{\"name\":\"nope\"}}"))
                .getAsJsonObject();
        assertEquals(-32602, unknown.getAsJsonObject("error").get("code").getAsInt());
    }

    @Test void originCheck() {
        assertTrue(McpServer.localOrigin("http://localhost:3000"));
        assertTrue(McpServer.localOrigin("http://127.0.0.1"));
        assertTrue(McpServer.localOrigin("http://[::1]:80"));
        assertFalse(McpServer.localOrigin("http://localhost.evil.com"));
        assertFalse(McpServer.localOrigin("null"));
    }
}
