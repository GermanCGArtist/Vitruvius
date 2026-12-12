package dev.vitruvius.editor.workbench;

final class ViewScale {
    private ViewScale() {}

    static double resize(double pixels, double oldW, double oldH, double w, double h) {
        return pixels * Math.min(w, h) / Math.min(oldW, oldH);
    }

    static double zoom(double pixels, double wheel) {
        // Fit can land outside the wheel limits. Allow a gradual return to range.
        return Math.clamp(pixels * Math.pow(1.10, wheel), Math.min(pixels, .001), Math.max(pixels, 400));
    }
}
