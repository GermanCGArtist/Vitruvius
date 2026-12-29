package dev.vitruvius.render;

import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;

import java.util.concurrent.atomic.AtomicInteger;

/** Compact bottom-right corner HUD progress bar while a large schematic is loading, meshing, or building diff overlays. */
public final class SchematicLoadingHud {
    private static final int WIDTH = 190;
    private static final int HEIGHT = 22;
    private static final int PAD = 5;
    private static final int BAR_H = 4;
    private static final long MESH_SHOW_DELAY_MS = 400L;

    private static final AtomicInteger ACTIVE_LOADS = new AtomicInteger(0);
    private static volatile String activeLoadLabel;
    private static volatile boolean initialized;
    private static long meshBusySinceMs;

    private SchematicLoadingHud() {}

    static void init() {
        if (initialized) return;
        initialized = true;
        HudElementRegistry.addLast(
                Identifier.fromNamespaceAndPath("vitruvius", "schematic_loading_progress"),
                SchematicLoadingHud::extract
        );
    }

    /** Marks the start of an async schematic read / scene evaluation task. */
    public static void beginLoad(String label) {
        ACTIVE_LOADS.incrementAndGet();
        activeLoadLabel = (label == null || label.isBlank()) ? "schematic" : label;
    }

    /** Marks the end of an async schematic read / scene evaluation task. */
    public static void endLoad() {
        if (ACTIVE_LOADS.decrementAndGet() <= 0) {
            ACTIVE_LOADS.set(0);
            activeLoadLabel = null;
        }
    }

    private static void extract(GuiGraphicsExtractor g, DeltaTracker delta) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null) return;

        int activeLoads = ACTIVE_LOADS.get();
        String title;
        float fraction;
        boolean indeterminate = false;

        if (activeLoads > 0) {
            meshBusySinceMs = 0L;
            String name = activeLoadLabel != null ? activeLoadLabel : "schematic";
            String suffix = activeLoads > 1 ? " (+" + (activeLoads - 1) + ")" : "";
            title = "Loading " + trim(mc.font, name, WIDTH - PAD * 2 - mc.font.width("Loading ") - mc.font.width(suffix)) + suffix;
            fraction = 0f;
            indeterminate = true;
        } else {
            SectionMeshCache.Progress p = VitruviusWorldRenderer.meshProgress();
            if (p == null) {
                meshBusySinceMs = 0L;
                return;
            }
            long now = System.currentTimeMillis();
            if (meshBusySinceMs == 0L) {
                meshBusySinceMs = now;
                return;
            }
            if (now - meshBusySinceMs < MESH_SHOW_DELAY_MS) return;
            int pct = Math.max(0, Math.min(100, Math.round(p.fraction() * 100f)));
            title = p.label() + " (" + p.done() + "/" + p.total() + " · " + pct + "%)";
            fraction = p.fraction();
        }

        Font font = mc.font;
        int x0 = g.guiWidth() - WIDTH - 8;
        int y0 = g.guiHeight() - HEIGHT - 28; // bottom-right, cleanly above status bar / spectating pill
        int x1 = x0 + WIDTH;
        int y1 = y0 + HEIGHT;

        // panel background + 1px border
        g.fill(x0 - 1, y0 - 1, x1 + 1, y1 + 1, 0xFF3A4A5E);
        g.fill(x0, y0, x1, y1, 0xCC11151C);

        g.text(font, trim(font, title, WIDTH - PAD * 2), x0 + PAD, y0 + 4, 0xFFE6EDF3, true);

        int bx0 = x0 + PAD;
        int bx1 = x1 - PAD;
        int by0 = y1 - PAD - BAR_H + 1;
        int by1 = by0 + BAR_H;
        int barW = bx1 - bx0;
        g.fill(bx0, by0, bx1, by1, 0xFF222A35);

        if (indeterminate) {
            int segW = Math.max(24, barW / 4);
            long t = (System.currentTimeMillis() / 12) % (barW + segW);
            int sx0 = Math.max(bx0, bx0 + (int) t - segW);
            int sx1 = Math.min(bx1, bx0 + (int) t);
            if (sx1 > sx0) g.fill(sx0, by0, sx1, by1, 0xFF3B82F6);
        } else {
            int fillW = Math.round(barW * Math.max(0f, Math.min(1f, fraction)));
            if (fillW > 0) g.fill(bx0, by0, bx0 + fillW, by1, 0xFF3B82F6);
        }
    }

    private static String trim(Font font, String label, int maxW) {
        String s = font.plainSubstrByWidth(label, Math.max(24, maxW));
        if (!s.equals(label) && s.length() > 1) return s.substring(0, s.length() - 1) + "…";
        return s;
    }
}
