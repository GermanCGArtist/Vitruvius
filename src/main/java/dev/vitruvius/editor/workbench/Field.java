package dev.vitruvius.editor.workbench;

/**
 * A value at every block position, nominally 0 to 1: what noise, field math and remap nodes pass along.
 * A mask is a field that gives 0 or 1. Fields are pure functions, so one may be sampled from any thread.
 */
@FunctionalInterface
public interface Field {
    double at(int x, int y, int z);

    static Field constant(double value) { return (x, y, z) -> value; }

    /** How the Field math node combines A and B. */
    enum Combine {
        ADD("Add", "A + B"), SUBTRACT("Subtract", "A - B"), MULTIPLY("Multiply", "A × B: B masks A"),
        MIN("Minimum", "The lower of A and B (intersect masks)"), MAX("Maximum", "The higher of A and B (unite masks)"),
        MIX("Mix", "Blend from A to B by Factor"), DIFFERENCE("Difference", "|A - B|"),
        SCREEN("Screen", "1 - (1 - A)(1 - B): brightens without going past 1");
        public final String label, hint;
        Combine(String label, String hint) { this.label = label; this.hint = hint; }
        public double apply(double a, double b, double factor) {
            return switch (this) {
                case ADD -> a + b;
                case SUBTRACT -> a - b;
                case MULTIPLY -> a * b;
                case MIN -> Math.min(a, b);
                case MAX -> Math.max(a, b);
                case MIX -> a + (b - a) * factor;
                case DIFFERENCE -> Math.abs(a - b);
                case SCREEN -> 1 - (1 - a) * (1 - b);
            };
        }
    }

    /** How the Remap node maps Low..High onto 0..1. */
    enum Remap {
        LINEAR("Linear", "Low becomes 0, High becomes 1, straight in between."),
        SMOOTH("Smooth", "Like Linear with eased ends (smoothstep)."),
        THRESHOLD("Threshold", "1 at and above Low, else 0: turns noise into a mask. High is not used."),
        BAND("Band", "1 between Low and High, else 0: a contour stripe or a height band.");
        public final String label, hint;
        Remap(String label, String hint) { this.label = label; this.hint = hint; }
        public double apply(double v, double low, double high) {
            return switch (this) {
                case LINEAR -> high == low ? (v >= low ? 1 : 0) : (v - low) / (high - low);
                case SMOOTH -> {
                    double t = high == low ? (v >= low ? 1 : 0) : Math.clamp((v - low) / (high - low), 0.0, 1.0);
                    yield t * t * (3 - 2 * t);
                }
                case THRESHOLD -> v >= low ? 1 : 0;
                case BAND -> v >= Math.min(low, high) && v <= Math.max(low, high) ? 1 : 0;
            };
        }
    }

    /**
     * A field sampled once per block over a square on the XZ plane, for the node editor's thumbnails and the
     * viewport. values is row-major: values[z * size + x] holds the block at (originX + x, y, originZ + z).
     */
    record Image(int originX, int y, int originZ, int size, float[] values) {
        /** Largest preview square a node may ask for, in blocks per side. */
        public static final int MAX_SIZE = 128, MIN_SIZE = 8;

        public static Image sample(Field field, int originX, int y, int originZ, int size) {
            size = Math.clamp(size, MIN_SIZE, MAX_SIZE);
            float[] values = new float[size * size];
            for (int z = 0; z < size; z++)
                for (int x = 0; x < size; x++) {
                    double v = field.at(originX + x, y, originZ + z);
                    values[z * size + x] = Double.isFinite(v) ? (float) v : 0f;
                }
            return new Image(originX, y, originZ, size, values);
        }

        /** The value at a fraction (0..1) across and down the square, nearest block. */
        public float at(float u, float v) {
            int x = Math.clamp((int) (u * size), 0, size - 1), z = Math.clamp((int) (v * size), 0, size - 1);
            return values[z * size + x];
        }
    }
}
