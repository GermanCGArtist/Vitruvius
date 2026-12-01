package dev.vitruvius.editor.view;

import dev.liskov.ui.host.LiskovUiHost;
import dev.liskov.ui.theme.MubTheme;
import imgui.ImDrawList;
import imgui.ImGui;

import java.util.List;

/**
 * A Blender-style pie menu: up to eight entries around the pointer, picked by the direction of the pointer from the
 * centre. Tap the key and click an entry, or hold the key, point and let go. Esc, a right click or a click in the
 * middle closes it. The slots go in Blender's order: left, right, bottom, top, top left, top right, bottom left,
 * bottom right. Drawn on ImGui's foreground list in window coordinates (those of {@link LiskovUiHost#cursorX()}).
 */
public final class PieMenu {
    private PieMenu() {}

    /** One entry; a null run (or not enabled) is shown greyed and cannot be picked. */
    public record Slice(String label, String shortcut, Runnable run, boolean enabled) {
        public static Slice of(String label, String shortcut, Runnable run) {
            return new Slice(label, shortcut, run, true);
        }
    }

    private static final double[] ANGLES = {180, 0, 90, 270, 225, 315, 135, 45};   // degrees, screen y down
    private static final float RADIUS = 118, DEAD = 22;
    private static final long HOLD_NANOS = 250_000_000L;

    private static List<Slice> slices;
    private static String title;
    private static float cx, cy;
    private static int key;
    private static long openedAt;

    public static boolean isOpen() {
        return slices != null;
    }

    /** Opens at the pointer; {@code key} is the GLFW key that opened it (releasing it after a hold picks). */
    public static void open(String menuTitle, List<Slice> entries, int openKey) {
        slices = entries.subList(0, Math.min(8, entries.size()));
        title = menuTitle;
        cx = (float) LiskovUiHost.cursorX();
        cy = (float) LiskovUiHost.cursorY();
        key = openKey;
        openedAt = System.nanoTime();
    }

    public static void close() {
        slices = null;
    }

    /** The slot the pointer points at, or -1 inside the dead zone. Pure, for the tests. */
    public static int slotAt(int count, double dx, double dy, double dead) {
        if (Math.hypot(dx, dy) < dead || count == 0) return -1;
        double a = Math.toDegrees(Math.atan2(dy, dx));
        int best = -1;
        double bestDiff = 999;
        for (int i = 0; i < count; i++) {
            double d = Math.abs(((a - ANGLES[i]) % 360 + 540) % 360 - 180);
            if (d < bestDiff) {
                bestDiff = d;
                best = i;
            }
        }
        return best;
    }

    private static int hovered() {
        return slotAt(slices.size(), LiskovUiHost.cursorX() - cx, LiskovUiHost.cursorY() - cy, DEAD * scale());
    }

    private static float scale() {
        return LiskovUiHost.scale();
    }

    /** A left press while open: runs the entry pointed at (or closes from the middle). Always consumes the press. */
    public static void onLeftPress() {
        if (!isOpen()) return;
        pick(hovered());
    }

    /** The opening key was released: after a hold, the entry pointed at runs (a quick tap leaves the menu open). */
    public static void onKeyRelease(int releasedKey) {
        if (!isOpen() || releasedKey != key) return;
        if (System.nanoTime() - openedAt < HOLD_NANOS) return;
        int h = hovered();
        if (h >= 0) pick(h);
    }

    private static void pick(int i) {
        List<Slice> s = slices;
        close();
        if (i < 0 || s == null || i >= s.size()) return;
        Slice sl = s.get(i);
        if (sl.enabled() && sl.run() != null) sl.run().run();
    }

    public static void draw() {
        if (!isOpen()) return;
        float sc = scale();
        ImDrawList dl = ImGui.getForegroundDrawList();
        int h = hovered();
        // the centre: a ring with a notch toward the pointer
        dl.addCircleFilled(cx, cy, DEAD * sc, Ui.c(MubTheme.PANEL, 0.85f), 32);
        dl.addCircle(cx, cy, DEAD * sc, Ui.c(MubTheme.BORDER_HI), 32, 1.5f * sc);
        if (h >= 0) {
            double a = Math.toRadians(ANGLES[h]);
            dl.pathArcTo(cx, cy, DEAD * sc, (float) (a - 0.45), (float) (a + 0.45), 12);
            dl.pathStroke(Ui.c(MubTheme.ACCENT), 0, 4f * sc);
        }
        if (title != null) {
            float tw = ImGui.calcTextSizeX(title);
            dl.addText(cx - tw * 0.5f, cy - (RADIUS + 54) * sc, Ui.c(MubTheme.DIM), title);
        }
        for (int i = 0; i < slices.size(); i++) {
            Slice s = slices.get(i);
            double a = Math.toRadians(ANGLES[i]);
            float px = cx + (float) Math.cos(a) * RADIUS * sc, py = cy + (float) Math.sin(a) * RADIUS * sc;
            String text = s.label();
            float tw = ImGui.calcTextSizeX(text), th = ImGui.getFontSize();
            float sw = s.shortcut() == null || s.shortcut().isEmpty() ? 0 : ImGui.calcTextSizeX(s.shortcut()) + 10 * sc;
            float w = tw + sw + 18 * sc, bh = th + 10 * sc;
            // left-hand slots grow to the left, right-hand ones to the right, top and bottom are centred
            float x0 = Math.cos(a) < -0.3 ? px - w : Math.cos(a) > 0.3 ? px : px - w * 0.5f;
            float y0 = py - bh * 0.5f;
            boolean hot = i == h && s.enabled();
            dl.addRectFilled(x0, y0, x0 + w, y0 + bh, Ui.c(hot ? MubTheme.SEL : MubTheme.PANEL, 0.96f), 0f);
            dl.addRect(x0, y0, x0 + w, y0 + bh, Ui.c(hot ? MubTheme.ACCENT : MubTheme.BORDER_HI), 0f, 0, 1f * sc);
            dl.addText(x0 + 9 * sc, y0 + 5 * sc, Ui.c(!s.enabled() ? MubTheme.GUTTER : hot ? MubTheme.ACCENT : MubTheme.FG), text);
            if (sw > 0) dl.addText(x0 + 9 * sc + tw + 10 * sc, y0 + 5 * sc, Ui.c(MubTheme.DIM), s.shortcut());
        }
    }
}
