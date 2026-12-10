package dev.vitruvius.editor.workbench;

import imgui.ImDrawList;
import imgui.ImGui;

/** Draws a sampled field as a greyscale image: 0 black, 1 white; values below 0 tint blue, above 1 tint red. */
final class FieldPreview {
    private FieldPreview() {}

    static int color(float v, float alpha) {
        if (Float.isNaN(v)) return ImGui.getColorU32(1f, 0f, 1f, alpha);
        if (v < 0) { float t = Math.min(1f, -v); return ImGui.getColorU32(0f, 0.15f * t, 0.35f + 0.5f * t, alpha); }
        if (v > 1) { float t = Math.min(1f, v - 1); return ImGui.getColorU32(1f, 1f - 0.6f * t, 1f - 0.7f * t, alpha); }
        float g = 0.04f + 0.92f * v;                                         // keep 0 off pure black so it reads on dark panels
        return ImGui.getColorU32(g, g, g, alpha);
    }

    /**
     * The image in a square of {@code size} pixels, at most {@code cells} cells a side (so a canvas thumbnail stays
     * cheap at any preview size). Z grows downward, like the top view.
     */
    static void draw(ImDrawList dl, float x, float y, float size, Field.Image image, int cells, float alpha) {
        int n = Math.max(1, Math.min(cells, image.size()));
        float cell = size / n;
        for (int j = 0; j < n; j++)
            for (int i = 0; i < n; i++) {
                float v = image.at((i + 0.5f) / n, (j + 0.5f) / n);
                float x0 = x + i * cell, y0 = y + j * cell;
                dl.addRectFilled(x0, y0, x0 + cell + 0.5f, y0 + cell + 0.5f, color(v, alpha));
            }
    }

    /** Lowest, highest and mean value, for the status line and the parameters panel. */
    static float[] range(Field.Image image) {
        float lo = Float.POSITIVE_INFINITY, hi = Float.NEGATIVE_INFINITY;
        double sum = 0;
        for (float v : image.values()) { lo = Math.min(lo, v); hi = Math.max(hi, v); sum += v; }
        return new float[]{lo, hi, (float) (sum / Math.max(1, image.values().length))};
    }
}
