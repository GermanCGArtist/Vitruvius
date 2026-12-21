package dev.vitruvius.editor.view;

import dev.liskov.ui.theme.MubTheme;
import dev.liskov.ui.host.LiskovUiHost;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiHoveredFlags;
import imgui.flag.ImGuiStyleVar;
import imgui.type.ImBoolean;

/** Shared editor controls and theme tokens. Render thread only. */
public final class Ui {
    private Ui() {}

    /** Semantic editor tokens synced with the active {@link MubTheme.Preset}. */
    public static int AX_X = MubTheme.ERR, AX_Y = MubTheme.OK, AX_Z = MubTheme.PLAYER, BOOL = MubTheme.BOT, LINK = MubTheme.PLAYER,
            T_FOLDER = MubTheme.META, T_OBJECT = MubTheme.PLAYER, DIM_ON_SEL = MubTheme.DIM, AREA = MubTheme.CF, OVERLAP = MubTheme.ERR;

    /** Syncs editor semantic tokens with the active {@link MubTheme} palette. */
    public static void syncTheme() {
        AX_X = MubTheme.ERR;
        AX_Y = MubTheme.OK;
        AX_Z = MubTheme.PLAYER;
        BOOL = MubTheme.BOT;
        LINK = MubTheme.PLAYER;
        T_FOLDER = MubTheme.META;
        T_OBJECT = MubTheme.PLAYER;
        DIM_ON_SEL = MubTheme.DIM;
        AREA = MubTheme.CF;
        OVERLAP = MubTheme.ERR;
    }

    public static float s() {
        return LiskovUiHost.scale();
    }

    public static int c(int rgb) {
        return MubTheme.u32(surface(rgb));
    }

    public static int c(int rgb, float a) {
        return MubTheme.u32(surface(rgb), a);
    }

    private static int surface(int rgb) {
        if (LiskovUiHost.themePreset() != MubTheme.Preset.SYNTH_TERMINAL) return rgb;
        if (rgb == MubTheme.BG) return 0x191b1e;
        if (rgb == MubTheme.PANEL) return 0x222428;
        if (rgb == MubTheme.SURFACE) return 0x2a2d32;
        if (rgb == MubTheme.BTN) return 0x31343a;
        if (rgb == MubTheme.HOVER) return 0x393d45;
        if (rgb == MubTheme.BORDER_HI) return 0x44484f;
        if (rgb == MubTheme.LINE) return 0x33373d;
        if (rgb == MubTheme.LINE2) return 0x2b2e33;
        return rgb;
    }

    // ------------------------------------------------------------------ windows

    private static int styleVars, styleColors;
    private static boolean drawFocusFrame;

    /**
     * Begins an editor window with 0px sharp terminal geometry and 1px border. Always pair with {@link #endWindow()},
     * also when this returns false.
     */
    /** The id (after ###) of the editor window under the pointer this frame, or null (reset by the editor layer). */
    public static String hoveredWindow;

    public static boolean beginWindow(String title, ImBoolean open, int flags, float alpha) {
        float s = s();
        ImGui.pushStyleVar(ImGuiStyleVar.WindowRounding, 0f);
        ImGui.pushStyleVar(ImGuiStyleVar.WindowPadding, 10 * s, 8 * s);
        ImGui.pushStyleVar(ImGuiStyleVar.WindowBorderSize, 1f);
        ImGui.pushStyleVar(ImGuiStyleVar.ItemSpacing, 6 * s, 6 * s);
        ImGui.pushStyleVar(ImGuiStyleVar.ItemInnerSpacing, 5 * s, 4 * s);
        ImGui.pushStyleVar(ImGuiStyleVar.FrameRounding, 0f);
        ImGui.pushStyleVar(ImGuiStyleVar.PopupRounding, 0f);
        ImGui.pushStyleVar(ImGuiStyleVar.ScrollbarSize, 8 * s);
        ImGui.pushStyleVar(ImGuiStyleVar.FramePadding, 8 * s, 5.5f * s);
        styleVars = 9;
        ImGui.pushStyleColor(ImGuiCol.WindowBg, c(MubTheme.PANEL, alpha));
        ImGui.pushStyleColor(ImGuiCol.Border, c(MubTheme.BORDER_HI));
        ImGui.pushStyleColor(ImGuiCol.TitleBg, c(MubTheme.BG));
        ImGui.pushStyleColor(ImGuiCol.TitleBgActive, c(MubTheme.BG));
        ImGui.pushStyleColor(ImGuiCol.TitleBgCollapsed, c(MubTheme.BG));
        styleColors = 5;
        MubTheme.push(MubTheme.uiBold());
        boolean visible = ImGui.begin(title, open, flags | imgui.flag.ImGuiWindowFlags.NoCollapse);
        WorkspaceDocking.recordWindow(title);
        ImGui.popFont();
        ImGui.popStyleVar();                       // the taller title frame padding
        styleVars--;
        ImGui.pushStyleVar(ImGuiStyleVar.FramePadding, 8 * s, 4.5f * s);
        styleVars++;
        MubTheme.push(MubTheme.ui());
        drawFocusFrame = visible && ImGui.isWindowFocused(imgui.flag.ImGuiFocusedFlags.RootAndChildWindows);
        if (visible && ImGui.isWindowHovered(imgui.flag.ImGuiHoveredFlags.RootAndChildWindows)) {
            int k = title.indexOf("###");
            hoveredWindow = k >= 0 ? title.substring(k + 3) : title;
            if (hoveredWindow.startsWith("vitruvius-")) {
                int last = hoveredWindow.lastIndexOf('-');
                if (last >= 0) hoveredWindow = hoveredWindow.substring(last + 1);
            }
        }
        return visible;
    }

    public static void endWindow() {
        if (drawFocusFrame) {
            ImDrawList dl = ImGui.getWindowDrawList();
            float x = ImGui.getWindowPosX(), y = ImGui.getWindowPosY(), w = ImGui.getWindowWidth(), h = ImGui.getWindowHeight();
            dl.pushClipRectFullScreen();
            dl.addRect(x, y, x + w, y + h, c(MubTheme.ACCENT), 0f, 0, 1f);
            dl.popClipRect();
        }
        drawFocusFrame = false;
        ImGui.popFont();
        ImGui.end();
        ImGui.popStyleColor(styleColors);
        ImGui.popStyleVar(styleVars);
    }

    // ------------------------------------------------------------------ text and rules

    /** An upper-case terminal section heading (`── TITLE`). */
    public static void label(String text) {
        MubTheme.push(MubTheme.small());
        ImGui.pushStyleColor(ImGuiCol.Text, c(MubTheme.GUTTER));
        ImGui.text("── " + text.toUpperCase(java.util.Locale.ROOT));
        ImGui.popStyleColor();
        ImGui.popFont();
    }

    /** A section start: a 1 px LINE rule, then the `── HEADING`. */
    public static void section(String heading) {
        float s = s();
        ImGui.dummy(0, 3 * s);
        ImDrawList dl = ImGui.getWindowDrawList();
        float x = ImGui.getWindowPosX() + 1, w = ImGui.getWindowWidth() - 2, y = ImGui.getCursorScreenPosY();
        dl.addLine(x, y, x + w, y, c(MubTheme.LINE), 1f);
        ImGui.dummy(0, 5 * s);
        label(heading);
    }

    public static void dim(String text) {
        ImGui.pushStyleColor(ImGuiCol.Text, c(MubTheme.DIM));
        ImGui.textWrapped(text);
        ImGui.popStyleColor();
    }

    public static void smallDim(String text) {
        MubTheme.push(MubTheme.small());
        ImGui.pushStyleColor(ImGuiCol.Text, c(MubTheme.DIM));
        ImGui.textWrapped(text);
        ImGui.popStyleColor();
        ImGui.popFont();
    }

    public static void colored(int rgb, String text) {
        ImGui.pushStyleColor(ImGuiCol.Text, c(rgb));
        ImGui.textWrapped(text);
        ImGui.popStyleColor();
    }

    /** Shortens text in the middle with an ellipsis so it fits {@code maxW} pixels. */
    public static String fitMiddle(String text, float maxW) {
        if (ImGui.calcTextSizeX(text) <= maxW) return text;
        int keep = text.length();
        while (keep > 4) {
            keep--;
            int head = keep / 2, tail = keep - head;
            String t = text.substring(0, head) + "…" + text.substring(text.length() - tail);
            if (ImGui.calcTextSizeX(t) <= maxW) return t;
        }
        return "…";
    }

    /** Shortens text at the end. */
    public static String fitEnd(String text, float maxW) {
        if (ImGui.calcTextSizeX(text) <= maxW) return text;
        int n = text.length();
        while (n > 1 && ImGui.calcTextSizeX(text.substring(0, n) + "…") > maxW) n--;
        return text.substring(0, n) + "…";
    }

    public static void tooltip(String text) {
        if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled | ImGuiHoveredFlags.DelayShort)) ImGui.setTooltip(text);
    }

    // ------------------------------------------------------------------ widgets

    /** A sharp 0px key cap (17 high, BG fill, BORDER_HI border, monoS). Returns its right edge. */
    public static float keyCap(ImDrawList dl, float x, float y, String text, int textRgb) {
        float s = s();
        MubTheme.push(MubTheme.monoS());
        float w = ImGui.calcTextSizeX(text) + 10 * s, h = 17 * s, fh = ImGui.getFontSize();
        dl.addRectFilled(x, y, x + w, y + h, c(MubTheme.BG), 0f);
        dl.addRect(x, y, x + w, y + h, c(MubTheme.BORDER_HI), 0f);
        dl.addText(x + 5 * s, y + (h - fh) * 0.5f, c(textRgb), text);
        ImGui.popFont();
        return x + w;
    }

    public static float capWidth(String text) {
        MubTheme.push(MubTheme.monoS());
        float w = ImGui.calcTextSizeX(text) + 10 * s();
        ImGui.popFont();
        return w;
    }

    /** A sharp 0px bordered badge with text (17 high). Returns the width drawn. */
    public static float badge(ImDrawList dl, float x, float y, String text, int fillRgb, float fillAlpha, int textRgb) {
        float s = s();
        MubTheme.push(MubTheme.monoS());
        float w = ImGui.calcTextSizeX(text) + 10 * s, h = 17 * s, fh = ImGui.getFontSize();
        dl.addRectFilled(x, y, x + w, y + h, c(fillRgb, fillAlpha), 0f);
        dl.addRect(x, y, x + w, y + h, c(textRgb, 0.7f), 0f);
        dl.addText(x + 5 * s, y + (h - fh) * 0.5f, c(textRgb), text);
        ImGui.popFont();
        return w;
    }

    /**
     * A sharp 0px terminal button. {@code primary}: ModsUndBots CTA fill. A disabled button shows its reason as a tooltip.
     */
    public static boolean button(String label, boolean primary, boolean enabled, float w, String disabledTip) {
        if (primary) {
            ImGui.pushStyleColor(ImGuiCol.Button, c(MubTheme.CTA_BG));
            ImGui.pushStyleColor(ImGuiCol.ButtonHovered, c(MubTheme.CTA_BG, 0.86f));
            ImGui.pushStyleColor(ImGuiCol.ButtonActive, c(MubTheme.CTA_BG, 0.74f));
            ImGui.pushStyleColor(ImGuiCol.Text, c(MubTheme.CTA_FG));
            ImGui.pushStyleColor(ImGuiCol.Border, c(MubTheme.CTA_BG));
        }
        if (!enabled) ImGui.beginDisabled();
        boolean clicked = ImGui.button(label, w, 0);
        if (!enabled) {
            ImGui.endDisabled();
            if (disabledTip != null && !disabledTip.isEmpty()) tooltip(disabledTip);
        }
        if (primary) ImGui.popStyleColor(5);
        return clicked && enabled;
    }

    /** Sharp 0px segmented terminal control. Returns the clicked segment or -1; {@code active} -1 lights none. */
    public static int segmented(String id, String[] labels, int active, float totalW, boolean enabled) {
        float h = ImGui.getFrameHeight();
        float segW = totalW / labels.length;
        ImGui.beginGroup();
        float x0 = ImGui.getCursorScreenPosX(), y0 = ImGui.getCursorScreenPosY();
        ImDrawList dl = ImGui.getWindowDrawList();
        dl.addRectFilled(x0, y0, x0 + totalW, y0 + h, c(MubTheme.BG), 0f);
        dl.addRect(x0, y0, x0 + totalW, y0 + h, c(MubTheme.BORDER_HI), 0f);
        int clicked = -1;
        for (int i = 0; i < labels.length; i++) {
            float sx = x0 + i * segW;
            ImGui.setCursorScreenPos(sx, y0);
            boolean hit = ImGui.invisibleButton(id + i, segW, h);
            boolean hot = ImGui.isItemHovered() && enabled;
            boolean on = i == active;
            if (on) {
                dl.addRectFilled(sx + 1, y0 + 1, sx + segW - 1, y0 + h - 1, c(MubTheme.SEL), 0f);
                dl.addRect(sx, y0, sx + segW, y0 + h, c(MubTheme.ACCENT), 0f);
            } else if (hot) {
                dl.addRectFilled(sx + 1, y0 + 1, sx + segW - 1, y0 + h - 1, c(MubTheme.SURFACE), 0f);
            }
            if (i > 0 && !on && (i - 1) != active) {
                dl.addLine(sx, y0 + 1, sx, y0 + h - 1, c(MubTheme.LINE), 1f);
            }
            float tw = ImGui.calcTextSizeX(labels[i]), fh = ImGui.getFontSize();
            int rgb = !enabled ? MubTheme.GUTTER : on ? MubTheme.ACCENT : hot ? MubTheme.FG : MubTheme.DIM;
            dl.addText(sx + (segW - tw) * 0.5f, y0 + (h - fh) * 0.5f, c(rgb), labels[i]);
            if (hit && enabled) clicked = i;
        }
        ImGui.endGroup();
        return clicked;
    }

    /** Crisp terminal `[×]` / `[ ]` toggle matching ModsUndBots `term_toggle`. Returns true when clicked. */
    public static boolean toggle(String id, boolean on) {
        float s = s();
        MubTheme.push(MubTheme.monoS());
        String txt = on ? "[×]" : "[ ]";
        float w = Math.max(28 * s, ImGui.calcTextSizeX(txt) + 10 * s), h = 20 * s;
        float x = ImGui.getCursorScreenPosX(), y = ImGui.getCursorScreenPosY();
        boolean clicked = ImGui.invisibleButton(id, w, h);
        boolean hot = ImGui.isItemHovered();
        ImDrawList dl = ImGui.getWindowDrawList();
        if (on) {
            dl.addRectFilled(x, y, x + w, y + h, c(MubTheme.SEL), 0f);
            dl.addRect(x, y, x + w, y + h, c(MubTheme.ACCENT), 0f);
        } else {
            if (hot) dl.addRectFilled(x, y, x + w, y + h, c(MubTheme.SURFACE), 0f);
            dl.addRect(x, y, x + w, y + h, c(hot ? MubTheme.BORDER_HI : MubTheme.LINE), 0f);
        }
        float tw = ImGui.calcTextSizeX(txt), fh = ImGui.getFontSize();
        int rgb = on ? MubTheme.ACCENT : hot ? MubTheme.FG : MubTheme.GUTTER;
        dl.addText(x + (w - tw) * 0.5f, y + (h - fh) * 0.5f, c(rgb), txt);
        ImGui.popFont();
        return clicked;
    }

    /** A sharp 0px icon-only terminal button of {@code size}. Returns true when clicked. */
    public static boolean iconButton(String id, String icon, float size, boolean active, boolean enabled, String tip) {
        float x = ImGui.getCursorScreenPosX(), y = ImGui.getCursorScreenPosY();
        boolean clicked = ImGui.invisibleButton(id, size, size);
        boolean hot = ImGui.isItemHovered() && enabled;
        ImDrawList dl = ImGui.getWindowDrawList();
        if (active) {
            dl.addRectFilled(x, y, x + size, y + size, c(MubTheme.SEL), 0f);
            dl.addRect(x, y, x + size, y + size, c(MubTheme.ACCENT), 0f);
        } else if (hot) {
            dl.addRectFilled(x, y, x + size, y + size, c(MubTheme.SURFACE), 0f);
            dl.addRect(x, y, x + size, y + size, c(MubTheme.BORDER_HI), 0f);
        }
        int rgb = !enabled ? MubTheme.GUTTER : active ? MubTheme.ACCENT : hot ? MubTheme.FG : MubTheme.DIM;
        EditorIcons.draw(dl, icon, x + size * 0.5f, y + size * 0.5f, size * 0.30f, c(rgb));
        if (tip != null) tooltip(tip);
        return clicked && enabled;
    }
}
