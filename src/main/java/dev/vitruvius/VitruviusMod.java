package dev.vitruvius;

import dev.vitruvius.build.BuildingTools;
import dev.vitruvius.compat.litematica.LitematicaShortcutBridge;
import dev.vitruvius.dh.DhBridge;
import dev.vitruvius.editor.EditorMode;
import dev.vitruvius.editor.mc.Reconciler;
import dev.vitruvius.heavymatica.Heavymatica;
import dev.vitruvius.render.VitruviusWorldRenderer;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;

public final class VitruviusMod implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        dev.vitruvius.editor.EditorUiTest.configureScreenshots();
        migrateOldConfig();   // the mod used to be called Litematica Array (id schemarray)
        VitruviusPaths.fs();   // Liskov's filesystem before any setting is read
        EditorMode.init();   // F6 editor mode
        LiskovIntegration.init();

        VitruviusWorldRenderer.init();
        BuildingTools.init();
        if (FabricLoader.getInstance().isModLoaded("litematica")
                && FabricLoader.getInstance().isModLoaded("malilib")) {
            LitematicaShortcutBridge.init();
        }
        if (FabricLoader.getInstance().isModLoaded("distanthorizons")) {
            DhBridge.init();
        }

        dev.vitruvius.api.VitruviusApi.registerObjectType(new dev.vitruvius.editor.capture.CaptureType());   // Add > Capture area
        Heavymatica.init();
        dev.vitruvius.perf.PerfMonitorWindow.init();
        dev.vitruvius.mcp.McpBridge.init();   // MCP server for AI clients, loopback only
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            Reconciler.onDisconnect();   // saves the open projects
        });
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            var perf = dev.vitruvius.perf.PerfMonitor.get();
            try {
                long tRec = dev.vitruvius.perf.PerfMonitor.begin();
                Reconciler.tick(mc);
                perf.end(dev.vitruvius.perf.PerfSlot.TICK_RECONCILE, tRec);

                long tSes = dev.vitruvius.perf.PerfMonitor.begin();
                dev.vitruvius.editor.EditorSession.tick(mc);   // undo stack, drift, autosave
                perf.end(dev.vitruvius.perf.PerfSlot.TICK_SESSION, tSes);

                dev.vitruvius.editor.EditorSelfTest.tick(mc);   // -Dvitruvius.editortest=1 only
                dev.vitruvius.editor.EditorUiTest.tick(mc);     // -Dvitruvius.uitest only
                dev.vitruvius.editor.EditorStressTest.tick(mc);   // -Dvitruvius.stresstest=PxO only
            } catch (Throwable t) {
                System.out.println("[Vitruvius] editor failed: " + t);
            } finally {
                perf.endTick();
            }
            try {
                LiskovIntegration.tick(mc);
            } catch (Throwable t) {
                System.out.println("[Vitruvius] integration failed: " + t);
            }
        });
    }

    /** Renames config/schemarray to config/vitruvius once, so projects, shapes and folders survive the rename. */
    private static void migrateOldConfig() {
        try {
            java.nio.file.Path cfg = FabricLoader.getInstance().getConfigDir();
            java.nio.file.Path old = cfg.resolve("schemarray"), now = cfg.resolve("vitruvius");
            if (java.nio.file.Files.isDirectory(old) && !java.nio.file.Files.exists(now)) {
                java.nio.file.Files.move(old, now);
                System.out.println("[Vitruvius] moved config/schemarray to config/vitruvius");
            }
        } catch (Exception e) {
            System.out.println("[Vitruvius] could not move the old config folder: " + e);
        }
    }
}
