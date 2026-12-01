package dev.vitruvius.editor.ui;

import java.util.Objects;

/**
 * Litematica's render layers (malilib's {@code LayerRange}) as plain data: which blocks of the schematics are shown.
 * {@code axis} is 0, 1 or 2 for X, Y, Z. Each mode uses its own value, as Litematica keeps them: {@code single} for one
 * layer, {@code above} for everything from a layer up, {@code below} for everything up to a layer, and
 * {@code min}/{@code max} for a range. Pure, so the UI rules are unit-tested; {@code mc.LayerAdapter} reads and writes it.
 */
public record LayerView(Mode mode, int axis, int single, int above, int below, int min, int max) {
    public enum Mode {
        ALL("All"), SINGLE("Single layer"), RANGE("Range"), BELOW("All below"), ABOVE("All above");

        public final String label;

        Mode(String label) {
            this.label = label;
        }
    }

    public static final String[] AXES = {"X", "Y", "Z"};

    public LayerView {
        Objects.requireNonNull(mode, "mode");
        if (axis < 0 || axis > 2) throw new IllegalArgumentException("axis " + axis);
        if (min > max) {
            int t = min;
            min = max;
            max = t;
        }
    }

    public static LayerView all() {
        return new LayerView(Mode.ALL, 1, 64, 64, 64, 60, 70);
    }

    public LayerView withMode(Mode m) {
        return new LayerView(m, axis, single, above, below, min, max);
    }

    public LayerView withAxis(int a) {
        return new LayerView(mode, a, single, above, below, min, max);
    }

    public LayerView withRange(int lo, int hi) {
        return new LayerView(mode, axis, single, above, below, lo, hi);
    }

    /** The value the current mode moves ({@code min} for a range). */
    public int value() {
        return switch (mode) {
            case SINGLE -> single;
            case ABOVE -> above;
            case BELOW -> below;
            case RANGE -> min;
            case ALL -> single;
        };
    }

    /** Moves the shown layers by {@code d} blocks along the axis (a range moves as a whole). */
    public LayerView stepped(int d) {
        return switch (mode) {
            case SINGLE -> new LayerView(mode, axis, single + d, above, below, min, max);
            case ABOVE -> new LayerView(mode, axis, single, above + d, below, min, max);
            case BELOW -> new LayerView(mode, axis, single, above, below + d, min, max);
            case RANGE -> new LayerView(mode, axis, single, above, below, min + d, max + d);
            case ALL -> this;
        };
    }

    /** Puts the current mode's layer on a coordinate (a range keeps its thickness and starts there). */
    public LayerView at(int coordinate) {
        return switch (mode) {
            case SINGLE -> new LayerView(mode, axis, coordinate, above, below, min, max);
            case ABOVE -> new LayerView(mode, axis, single, coordinate, below, min, max);
            case BELOW -> new LayerView(mode, axis, single, above, coordinate, min, max);
            case RANGE -> new LayerView(mode, axis, single, above, below, coordinate, coordinate + (max - min));
            case ALL -> new LayerView(mode, axis, coordinate, above, below, min, max);
        };
    }

    /**
     * The shown slab on the axis as inclusive {lo, hi}, clamped to {@code [worldMin, worldMax]}; null when every layer
     * is shown.
     */
    public int[] slab(int worldMin, int worldMax) {
        int lo, hi;
        switch (mode) {
            case SINGLE -> lo = hi = single;
            case ABOVE -> {
                lo = above;
                hi = worldMax;
            }
            case BELOW -> {
                lo = worldMin;
                hi = below;
            }
            case RANGE -> {
                lo = min;
                hi = max;
            }
            default -> {
                return null;
            }
        }
        return new int[] {Math.max(worldMin, lo), Math.min(worldMax, hi)};
    }

    /** Whether a block is shown. */
    public boolean contains(int x, int y, int z) {
        int[] s = slab(Integer.MIN_VALUE, Integer.MAX_VALUE);
        if (s == null) return true;
        int v = axis == 0 ? x : axis == 1 ? y : z;
        return v >= s[0] && v <= s[1];
    }

    /** Short text for the toolbar: "All", "Y = 64", "Y 60 to 70", "Y ≤ 64", "Y ≥ 64". */
    public String label() {
        String a = AXES[axis];
        return switch (mode) {
            case ALL -> "All layers";
            case SINGLE -> a + " = " + single;
            case RANGE -> a + " " + min + " to " + max;
            case BELOW -> a + " ≤ " + below;
            case ABOVE -> a + " ≥ " + above;
        };
    }
}
