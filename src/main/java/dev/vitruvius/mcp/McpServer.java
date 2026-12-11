package dev.vitruvius.mcp;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A Model Context Protocol server (the "Streamable HTTP" transport, JSON responses only) on the loopback interface.
 * An AI client such as Claude Code connects to {@code http://127.0.0.1:<port>/mcp} and calls the tools registered here.
 * <p>
 * Minecraft-free on purpose, so the protocol is unit tested: the tools decide on their own which thread they run on.
 * Only loopback connections are served, and a request whose Origin header is not a localhost page is refused, so a
 * web page the player visits cannot drive the game (DNS rebinding).
 */
public final class McpServer {
    /** Protocol revisions this server speaks; the newest is offered when the client asks for one it does not know. */
    static final List<String> PROTOCOLS = List.of("2025-06-18", "2025-03-26", "2024-11-05");
    private static final int MAX_BODY = 8 << 20;
    private static final Gson GSON = new com.google.gson.GsonBuilder().disableHtmlEscaping().create();

    /** What a tool returns: text for the model (JSON as text is fine), and whether it is an error the model should see. */
    public record Result(String text, boolean error, List<byte[]> pngs) {
        public static Result ok(String text) { return new Result(text, false, List.of()); }
        public static Result ok(JsonElement json) { return new Result(GSON.toJson(json), false, List.of()); }
        public static Result fail(String text) { return new Result(text, true, List.of()); }
        /** Text followed by PNG images the model can look at. */
        public static Result withImages(JsonElement json, List<byte[]> pngs) { return new Result(GSON.toJson(json), false, List.copyOf(pngs)); }
    }

    public interface Handler { Result call(JsonObject arguments) throws Exception; }

    /** A tool: its name, what it does (the model reads this), a JSON schema of its arguments, and its handler. */
    public record Tool(String name, String description, JsonObject inputSchema, Handler handler) {}

    private final String name, version, instructions;
    private final Map<String, Tool> tools = new LinkedHashMap<>();
    private volatile ServerSocket socket;
    private ExecutorService pool;

    public McpServer(String name, String version, String instructions) {
        this.name = name;
        this.version = version;
        this.instructions = instructions;
    }

    public McpServer add(Tool tool) { tools.put(tool.name(), tool); return this; }

    public List<Tool> tools() { return List.copyOf(tools.values()); }

    // ------------------------------------------------------------------ JSON-RPC

    /** Answers one JSON-RPC message or batch; null when nothing is to be sent back (notifications, responses). */
    public JsonElement handle(JsonElement message) {
        if (message instanceof JsonArray batch) {
            JsonArray out = new JsonArray();
            for (JsonElement m : batch) {
                JsonElement r = handle(m);
                if (r != null) out.add(r);
            }
            return out.isEmpty() ? null : out;
        }
        if (!(message instanceof JsonObject request)) return error(JsonNull.INSTANCE, -32600, "Invalid request");
        JsonElement id = request.get("id");
        if (!request.has("method")) return null;   // a response to something we never send; ignore
        String method = request.get("method").getAsString();
        JsonObject params = request.has("params") && request.get("params").isJsonObject()
                ? request.getAsJsonObject("params") : new JsonObject();
        if (id == null || id.isJsonNull()) return null;   // notifications (initialized, cancelled) need no answer
        try {
            return switch (method) {
                case "initialize" -> result(id, initialize(params));
                case "ping" -> result(id, new JsonObject());
                case "tools/list" -> result(id, listTools());
                case "tools/call" -> callTool(id, params);
                case "resources/list" -> result(id, list("resources"));
                case "resources/templates/list" -> result(id, list("resourceTemplates"));
                case "prompts/list" -> result(id, list("prompts"));
                default -> error(id, -32601, "Method not found: " + method);
            };
        } catch (RuntimeException e) {
            return error(id, -32603, String.valueOf(e.getMessage()));
        }
    }

    private JsonObject initialize(JsonObject params) {
        String asked = params.has("protocolVersion") ? params.get("protocolVersion").getAsString() : PROTOCOLS.getFirst();
        JsonObject out = new JsonObject();
        out.addProperty("protocolVersion", PROTOCOLS.contains(asked) ? asked : PROTOCOLS.getFirst());
        JsonObject caps = new JsonObject(), toolCaps = new JsonObject();
        toolCaps.addProperty("listChanged", false);
        caps.add("tools", toolCaps);
        out.add("capabilities", caps);
        JsonObject info = new JsonObject();
        info.addProperty("name", name);
        info.addProperty("version", version);
        out.add("serverInfo", info);
        if (instructions != null) out.addProperty("instructions", instructions);
        return out;
    }

    private JsonObject listTools() {
        JsonArray list = new JsonArray();
        for (Tool t : tools.values()) {
            JsonObject o = new JsonObject();
            o.addProperty("name", t.name());
            o.addProperty("description", t.description());
            o.add("inputSchema", t.inputSchema());
            list.add(o);
        }
        JsonObject out = new JsonObject();
        out.add("tools", list);
        return out;
    }

    private static JsonObject list(String key) {
        JsonObject out = new JsonObject();
        out.add(key, new JsonArray());
        return out;
    }

    private JsonObject callTool(JsonElement id, JsonObject params) {
        String toolName = params.has("name") ? params.get("name").getAsString() : "";
        Tool tool = tools.get(toolName);
        if (tool == null) return error(id, -32602, "Unknown tool: " + toolName);
        JsonObject args = params.has("arguments") && params.get("arguments").isJsonObject()
                ? params.getAsJsonObject("arguments") : new JsonObject();
        Result r;
        try {
            r = tool.handler().call(args);
            if (r == null) r = Result.ok("done");
        } catch (IllegalArgumentException | IllegalStateException | UnsupportedOperationException | JsonParseException e) {
            r = Result.fail(String.valueOf(e.getMessage()));
        } catch (Exception e) {
            r = Result.fail(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        JsonObject out = new JsonObject();
        JsonArray content = new JsonArray();
        JsonObject text = new JsonObject();
        text.addProperty("type", "text");
        text.addProperty("text", r.text());
        content.add(text);
        for (byte[] png : r.pngs()) {
            JsonObject image = new JsonObject();
            image.addProperty("type", "image");
            image.addProperty("data", java.util.Base64.getEncoder().encodeToString(png));
            image.addProperty("mimeType", "image/png");
            content.add(image);
        }
        out.add("content", content);
        out.addProperty("isError", r.error());
        return result(id, out);
    }

    private static JsonObject result(JsonElement id, JsonObject result) {
        JsonObject out = new JsonObject();
        out.addProperty("jsonrpc", "2.0");
        out.add("id", id);
        out.add("result", result);
        return out;
    }

    static JsonObject error(JsonElement id, int code, String message) {
        JsonObject out = new JsonObject(), err = new JsonObject();
        out.addProperty("jsonrpc", "2.0");
        out.add("id", id == null ? JsonNull.INSTANCE : id);
        err.addProperty("code", code);
        err.addProperty("message", message);
        out.add("error", err);
        return out;
    }

    // ------------------------------------------------------------------ HTTP

    /** Starts listening on 127.0.0.1:{@code port} (0 picks a free port); returns the port. */
    public synchronized int start(int port) throws IOException {
        if (socket != null) return socket.getLocalPort();
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        s.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 16);
        socket = s;
        pool = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "vitruvius-mcp");
            t.setDaemon(true);
            return t;
        });
        Thread accept = new Thread(this::acceptLoop, "vitruvius-mcp-accept");
        accept.setDaemon(true);
        accept.start();
        return s.getLocalPort();
    }

    public synchronized void stop() {
        try { if (socket != null) socket.close(); } catch (IOException ignored) {}
        socket = null;
        if (pool != null) pool.shutdownNow();
        pool = null;
    }

    public boolean running() { return socket != null && !socket.isClosed(); }

    public int port() { ServerSocket s = socket; return s == null ? -1 : s.getLocalPort(); }

    private void acceptLoop() {
        ServerSocket s = socket;
        while (s != null && !s.isClosed()) {
            try {
                Socket client = s.accept();
                if (!client.getInetAddress().isLoopbackAddress()) { client.close(); continue; }
                ExecutorService p = pool;
                if (p == null) { client.close(); break; }
                p.execute(() -> serve(client));
            } catch (SocketException closed) {
                return;
            } catch (IOException e) {
                System.out.println("[Vitruvius] MCP accept failed: " + e);
            }
        }
    }

    private void serve(Socket client) {
        try (client) {
            client.setSoTimeout(120_000);
            InputStream in = new BufferedInputStream(client.getInputStream());
            OutputStream out = client.getOutputStream();
            while (true) {
                Request req = Request.read(in);
                if (req == null) return;
                boolean keepAlive = !"close".equalsIgnoreCase(req.header("connection"));
                Response res = respond(req);
                res.write(out, keepAlive);
                if (!keepAlive) return;
            }
        } catch (SocketTimeoutException | SocketException ignored) {
        } catch (IOException e) {
            System.out.println("[Vitruvius] MCP connection failed: " + e);
        }
    }

    /** One HTTP exchange; package-private for the tests. */
    Response respond(Request req) {
        String origin = req.header("origin");
        if (origin != null && !localOrigin(origin)) return Response.text(403, "Forbidden origin");
        String path = req.path.contains("?") ? req.path.substring(0, req.path.indexOf('?')) : req.path;
        if (!path.equals("/mcp") && !path.equals("/mcp/") && !path.equals("/")) return Response.text(404, "Not found. The MCP endpoint is /mcp");
        switch (req.method) {
            case "POST" -> {
                JsonElement message;
                try {
                    message = JsonParser.parseString(new String(req.body, StandardCharsets.UTF_8));
                } catch (JsonParseException e) {
                    return Response.json(400, error(JsonNull.INSTANCE, -32700, "Parse error"));
                }
                JsonElement answer = handle(message);
                return answer == null ? Response.text(202, "") : Response.json(200, answer);
            }
            case "GET" -> { return Response.text(405, "This server sends no server-initiated messages; use POST"); }
            case "DELETE" -> { return Response.text(200, ""); }
            case "OPTIONS" -> { return Response.text(204, ""); }
            default -> { return Response.text(405, "Method not allowed"); }
        }
    }

    static boolean localOrigin(String origin) {
        String o = origin.toLowerCase(Locale.ROOT);
        if (o.equals("null")) return false;
        int scheme = o.indexOf("://");
        if (scheme < 0) return false;
        String host = o.substring(scheme + 3);
        int end = host.indexOf('/');
        if (end >= 0) host = host.substring(0, end);
        if (host.startsWith("[")) host = host.substring(0, host.indexOf(']') + 1);
        else if (host.contains(":")) host = host.substring(0, host.indexOf(':'));
        return host.equals("localhost") || host.equals("127.0.0.1") || host.equals("[::1]");
    }

    static final class Request {
        final String method, path;
        final Map<String, String> headers;
        final byte[] body;

        Request(String method, String path, Map<String, String> headers, byte[] body) {
            this.method = method;
            this.path = path;
            this.headers = headers;
            this.body = body;
        }

        String header(String key) { return headers.get(key.toLowerCase(Locale.ROOT)); }

        /** Reads one request; null at the end of the stream. */
        static Request read(InputStream in) throws IOException {
            String line = line(in);
            while (line != null && line.isEmpty()) line = line(in);
            if (line == null) return null;
            String[] parts = line.split(" ");
            if (parts.length < 2) throw new IOException("Bad request line");
            Map<String, String> headers = new LinkedHashMap<>();
            for (String h = line(in); h != null && !h.isEmpty(); h = line(in)) {
                int colon = h.indexOf(':');
                if (colon > 0) headers.put(h.substring(0, colon).trim().toLowerCase(Locale.ROOT), h.substring(colon + 1).trim());
            }
            byte[] body;
            if ("chunked".equalsIgnoreCase(headers.get("transfer-encoding"))) {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                while (true) {
                    String size = line(in);
                    if (size == null) throw new IOException("Truncated chunk");
                    int semi = size.indexOf(';');
                    int n = Integer.parseInt((semi < 0 ? size : size.substring(0, semi)).trim(), 16);
                    if (n == 0) { for (String t = line(in); t != null && !t.isEmpty(); t = line(in)) {} break; }
                    if (buf.size() + n > MAX_BODY) throw new IOException("Request too large");
                    buf.write(in.readNBytes(n));
                    line(in);
                }
                body = buf.toByteArray();
            } else {
                int length = headers.containsKey("content-length") ? Integer.parseInt(headers.get("content-length")) : 0;
                if (length < 0 || length > MAX_BODY) throw new IOException("Request too large");
                body = in.readNBytes(length);
                if (body.length < length) throw new IOException("Truncated body");
            }
            return new Request(parts[0].toUpperCase(Locale.ROOT), parts[1], headers, body);
        }

        private static String line(InputStream in) throws IOException {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            int c;
            while ((c = in.read()) >= 0) {
                if (c == '\n') break;
                if (c != '\r') buf.write(c);
                if (buf.size() > 16384) throw new IOException("Header line too long");
            }
            if (c < 0 && buf.size() == 0) return null;
            return buf.toString(StandardCharsets.ISO_8859_1);
        }
    }

    record Response(int status, String type, byte[] body) {
        static Response text(int status, String text) {
            return new Response(status, "text/plain; charset=utf-8", text.getBytes(StandardCharsets.UTF_8));
        }

        static Response json(int status, JsonElement json) {
            return new Response(status, "application/json", GSON.toJson(json).getBytes(StandardCharsets.UTF_8));
        }

        void write(OutputStream out, boolean keepAlive) throws IOException {
            String reason = switch (status) {
                case 200 -> "OK"; case 202 -> "Accepted"; case 204 -> "No Content"; case 400 -> "Bad Request";
                case 403 -> "Forbidden"; case 404 -> "Not Found"; case 405 -> "Method Not Allowed"; default -> "Status";
            };
            List<String> lines = new ArrayList<>();
            lines.add("HTTP/1.1 " + status + " " + reason);
            lines.add("Content-Type: " + type);
            lines.add("Content-Length: " + body.length);
            lines.add("Cache-Control: no-store");
            if (status == 405) lines.add("Allow: POST, DELETE");
            lines.add(keepAlive ? "Connection: keep-alive" : "Connection: close");
            out.write((String.join("\r\n", lines) + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            out.write(body);
            out.flush();
        }
    }
}
