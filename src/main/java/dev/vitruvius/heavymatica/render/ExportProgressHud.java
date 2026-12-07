package dev.vitruvius.heavymatica.render;

import dev.vitruvius.heavymatica.export.ExportQueue;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;

/** Compact bottom-center HUD progress bar while a Heavymatica LLM/Manhattan export is running. */
public final class ExportProgressHud {
    private static final int WIDTH = 240;
    private static final int HEIGHT = 26;
    private static final int PAD = 6;
    private static final int BAR_H = 5;

    private ExportProgressHud() {}

    static void init() {
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("vitruvius", "heavymatic_export_progress"), ExportProgressHud::extract);
    }

    private static void extract(GuiGraphicsExtractor g, DeltaTracker delta) {
        ExportQueue.Progress p = ExportQueue.activeProgress();
        if (p == null) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null) return;

        Font font = mc.font;
        int pct = Math.max(0, Math.min(100, Math.round(p.fraction() * 100f)));
        String suffix = p.total() > 1
                ? " (" + p.done() + "/" + p.total() + " · " + pct + "%)"
                : " (" + pct + "%)";
        if (p.queued() > 0) suffix += " +" + p.queued();

        int maxLabelW = WIDTH - PAD * 2 - font.width("Exporting ") - font.width(suffix);
        String name = font.plainSubstrByWidth(p.label(), Math.max(24, maxLabelW));
        if (!name.equals(p.label()) && name.length() > 1) name = name.substring(0, name.length() - 1) + "…";
        String title = "Exporting " + name + suffix;

        int x0 = (g.guiWidth() - WIDTH) / 2;
        int y0 = g.guiHeight() - 62;
        int x1 = x0 + WIDTH;
        int y1 = y0 + HEIGHT;

        // panel background + 1px border
        g.fill(x0 - 1, y0 - 1, x1 + 1, y1 + 1, 0xFF3A4A5E);
        g.fill(x0, y0, x1, y1, 0xCC11151C);

        g.text(font, title, x0 + PAD, y0 + 4, 0xFFE6EDF3, true);

        int bx0 = x0 + PAD;
        int bx1 = x1 - PAD;
        int by0 = y1 - PAD - BAR_H + 1;
        int by1 = by0 + BAR_H;
        g.fill(bx0, by0, bx1, by1, 0xFF222A35);
        int fillW = Math.round((bx1 - bx0) * Math.max(0f, Math.min(1f, p.fraction())));
        if (fillW > 0) g.fill(bx0, by0, bx0 + fillW, by1, 0xFF4EC9B0);
    }
}
