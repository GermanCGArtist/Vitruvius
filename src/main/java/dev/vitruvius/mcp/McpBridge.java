package dev.vitruvius.mcp;

import dev.vitruvius.VitruviusPaths;
import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.workbench.WorkbenchTools;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Starts the built-in MCP server with the game. Settings live in {@code <vitruvius config>/mcp.properties}
 * ({@code enabled}, {@code port}); {@code -Dvitruvius.mcp=false} or {@code -Dvitruvius.mcp.port=N} override them.
 * The server only listens on 127.0.0.1.
 */
public final class McpBridge {
    public static final int DEFAULT_PORT = 25595;
    private static McpServer server;
    private static String status = "off";

    private McpBridge() {}

    public static synchronized void init() {
        Properties p = settings();
        boolean enabled = Boolean.parseBoolean(System.getProperty("vitruvius.mcp", p.getProperty("enabled", "true")));
        if (enabled) start();
        else status = "off (enable it in the editor's Window menu or in mcp.properties)";
    }

    public static synchronized boolean running() { return server != null && server.running(); }

    public static synchronized String status() { return status; }

    public static synchronized String url() { return running() ? "http://127.0.0.1:" + server.port() + "/mcp" : null; }

    /** Turns the server on or off and remembers the choice. */
    public static synchronized void setEnabled(boolean on) {
        Properties p = settings();
        p.setProperty("enabled", Boolean.toString(on));
        store(p);
        if (on) start();
        else stop();
    }

    private static void start() {
        if (running()) return;
        int port = DEFAULT_PORT;
        try { port = Integer.parseInt(System.getProperty("vitruvius.mcp.port", settings().getProperty("port", Integer.toString(DEFAULT_PORT))).trim()); }
        catch (NumberFormatException ignored) {}
        String version = FabricLoader.getInstance().getModContainer("vitruvius")
                .map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("dev");
        McpServer s = new McpServer("vitruvius", version, WorkbenchTools.INSTRUCTIONS);
        new WorkbenchTools(McpBridge::host).register(s);
        new dev.vitruvius.editor.workbench.QaMcpTools(
                new dev.vitruvius.editor.workbench.LiveAssetWatcher(res -> {
                    if (res.ok()) {
                        System.out.println("[Vitruvius] Hot-reloaded " + res.file().getFileName()
                                + " (" + res.geometry().blocks.size() + " blocks, " + res.elapsedMs() + " ms)");
                    } else {
                        System.out.println("[Vitruvius] Hot-reload failed for " + res.file().getFileName()
                                + ": " + res.error());
                    }
                }),
                dev.vitruvius.editor.workbench.FeedbackWindow::defaultFeedbackRoot
        ).register(s);
        new dev.vitruvius.perf.PerfTools(
                dev.vitruvius.perf.PerfMonitor.get(),
                VitruviusPaths.configDir().resolve("perf-traces"),
                McpBridge::applyPerfToggles
        ).register(s);
        try {
            int bound = s.start(port);
            server = s;
            status = "listening on http://127.0.0.1:" + bound + "/mcp";
            System.out.println("[Vitruvius] MCP server " + status);
        } catch (IOException e) {
            status = "could not listen on port " + port + ": " + e.getMessage();
            System.out.println("[Vitruvius] MCP server " + status);
        }
    }

    private static void stop() {
        if (server != null) server.stop();
        server = null;
        status = "off";
    }

    /** The workbench of the editor session, looked up on the client thread. */
    private static WorkbenchTools.Host host() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.isSameThread()) return find();
        CompletableFuture<WorkbenchTools.Host> f = new CompletableFuture<>();
        mc.execute(() -> {
            try { f.complete(find()); } catch (Throwable t) { f.completeExceptionally(t); }
        });
        try {
            return f.get(30, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("The game did not answer: " + e.getMessage());
        }
    }

    private static WorkbenchTools.Host find() {
        if (Minecraft.getInstance().level == null) return null;
        EditorSession s = EditorSession.get();
        return s == null ? null : s.workbench.mcpHost();
    }

    private static com.google.gson.JsonObject applyPerfToggles(com.google.gson.JsonObject args) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.isSameThread()) return applyPerfTogglesOnClient(args);
        CompletableFuture<com.google.gson.JsonObject> f = new CompletableFuture<>();
        mc.execute(() -> {
            try { f.complete(applyPerfTogglesOnClient(args)); }
            catch (Throwable t) { f.completeExceptionally(t); }
        });
        try {
            return f.get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("The game did not answer: " + e.getMessage());
        }
    }

    private static com.google.gson.JsonObject applyPerfTogglesOnClient(com.google.gson.JsonObject args) {
        var live = dev.vitruvius.scene.LiveScene.shared();
        if (args.has("rendering") && args.get("rendering").isJsonPrimitive()) {
            live.setRenderingEnabled(args.get("rendering").getAsBoolean());
        }
        if (args.has("diffs") && args.get("diffs").isJsonPrimitive()) {
            dev.vitruvius.render.VitruviusWorldRenderer.setShowDiffOverlays(args.get("diffs").getAsBoolean());
        }
        if (args.has("solid") && args.get("solid").isJsonPrimitive()) {
            dev.vitruvius.render.VitruviusWorldRenderer.setGhostAlpha(args.get("solid").getAsBoolean() ? 1.0f : 0.70f);
        }
        if (args.has("heavymatica_outlines") && args.get("heavymatica_outlines").isJsonPrimitive()) {
            dev.vitruvius.heavymatica.render.HeavymaticRender.setShowOutlines(args.get("heavymatica_outlines").getAsBoolean());
        }
        var out = new com.google.gson.JsonObject();
        out.addProperty("rendering", live.isRenderingEnabled());
        out.addProperty("diffs", dev.vitruvius.render.VitruviusWorldRenderer.showDiffOverlays());
        out.addProperty("solid", dev.vitruvius.render.VitruviusWorldRenderer.ghostAlpha() >= 0.99f);
        out.addProperty("ghostAlpha", dev.vitruvius.render.VitruviusWorldRenderer.ghostAlpha());
        out.addProperty("heavymatica_outlines", dev.vitruvius.heavymatica.render.HeavymaticRender.showOutlines());
        out.addProperty("editorMode", dev.vitruvius.editor.EditorMode.isActive());

        var loader = FabricLoader.getInstance();
        var mods = new com.google.gson.JsonObject();
        mods.addProperty("total", loader.getAllMods().size());
        var keyMods = new com.google.gson.JsonArray();
        for (String id : new String[]{"distanthorizons", "sodium", "iris", "neurath", "liskov", "litematica", "malilib", "manhattan"}) {
            if (loader.isModLoaded(id)) keyMods.add(id);
        }
        mods.add("key", keyMods);
        out.add("loadedMods", mods);
        return out;
    }

    private static Path file() { return VitruviusPaths.configDir().resolve("mcp.properties"); }

    private static Properties settings() {
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(file())) {
            p.load(in);
        } catch (IOException missing) {
            p.setProperty("enabled", "true");
            p.setProperty("port", Integer.toString(DEFAULT_PORT));
            store(p);
        }
        return p;
    }

    private static void store(Properties p) {
        try {
            Files.createDirectories(file().getParent());
            try (OutputStream out = Files.newOutputStream(file())) {
                p.store(out, "Vitruvius MCP server: lets AI clients (Claude Code, Claude Desktop) edit the Assembly Workbench. Loopback only.");
            }
        } catch (IOException e) {
            System.out.println("[Vitruvius] cannot save mcp.properties: " + e);
        }
    }
}
