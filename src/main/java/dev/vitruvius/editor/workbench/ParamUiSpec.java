package dev.vitruvius.editor.workbench;

import java.util.Objects;

/**
 * UI and constraint metadata for HDA input nodes ({@code NUMBER_INPUT}, {@code VECTOR_INPUT},
 * {@code BLOCK_STATE_INPUT}). Exposed via {@link GraphOps#NESTED} as {@code paramUi.<field>}.
 */
public final class ParamUiSpec implements Cloneable {
    public Double min, max;
    public double step = 0;
    public String folder = "", tooltip = "", unit = "";
    public boolean readOnly;

    public ParamUiSpec() {}

    /** True for input node operators that expose outer parameter UI metadata. */
    public static boolean supports(AssemblyGraph.Op op) {
        return op == AssemblyGraph.Op.NUMBER_INPUT
                || op == AssemblyGraph.Op.VECTOR_INPUT
                || op == AssemblyGraph.Op.BLOCK_STATE_INPUT;
    }

    public ParamUiSpec copy() {
        try {
            return (ParamUiSpec) clone();
        } catch (CloneNotSupportedException e) {
            throw new AssertionError(e);
        }
    }

    /** Repairs null strings, non-finite limits/steps, negative steps, and inverted min/max bounds. */
    public void repair() {
        if (min != null && !Double.isFinite(min)) min = null;
        if (max != null && !Double.isFinite(max)) max = null;
        if (min != null && max != null && min > max) {
            Double tmp = min;
            min = max;
            max = tmp;
        }
        if (!Double.isFinite(step) || step < 0) step = 0;
        if (folder == null) folder = "";
        if (tooltip == null) tooltip = "";
        if (unit == null) unit = "";
    }

    /** Clamps {@code value} to {@code [min, max]} and rounds when {@code integer} is true. */
    public double clamp(double value, boolean integer) {
        if (!Double.isFinite(value)) value = 0.0;
        double v = integer ? Math.rint(value) : value;
        if (integer && min != null && max != null) {
            double lo = Math.ceil(min), hi = Math.floor(max);
            if (lo <= hi) return normZero(Math.clamp(v, lo, hi));
        }
        if (min != null) v = Math.max(min, v);
        if (max != null) v = Math.min(max, v);
        if (integer) v = Math.rint(v);
        return normZero(v);
    }

    /** Clamps each component of {@code v} to {@code [min, max]} when bounded. */
    public Vec3d clamp(Vec3d v) {
        if (v == null) return Vec3d.ZERO;
        if (min == null && max == null) return v;
        return new Vec3d(clamp(v.x(), false), clamp(v.y(), false), clamp(v.z(), false));
    }

    /** Snaps {@code value} to {@link #step} (when {@code > 0}) and clamps to {@code [min, max]}. */
    public double snap(double value, boolean integer) {
        double v = Double.isFinite(value) ? value : 0.0;
        if (step > 0 && Double.isFinite(step)) {
            if (min != null) v = min + Math.rint((v - min) / step) * step;
            else if (max != null) v = max - Math.rint((max - v) / step) * step;
            else v = Math.rint(v / step) * step;
        }
        return clamp(v, integer);
    }

    private static double normZero(double v) {
        return v == 0.0 ? 0.0 : v;
    }

    /** Formats a live readout value with optional {@link #unit} suffix for UI display. */
    public static String formatReadout(AssemblyGraph.Node port, Object val) {
        ParamUiSpec ui = port.paramUi;
        String text = switch (val) {
            case Number num -> formatNumber(num.doubleValue(), port.integer);
            case Vec3d v -> formatNumber(v.x(), false) + ", " + formatNumber(v.y(), false) + ", " + formatNumber(v.z(), false);
            case null -> "";
            default -> val.toString();
        };
        if (ui != null && !ui.unit.isBlank()) {
            String unit = ui.unit.strip();
            return text.isEmpty() ? unit : text + " " + unit;
        }
        return text;
    }

    private static String formatNumber(double d, boolean integer) {
        if (!Double.isFinite(d)) return "0";
        double v = d == 0.0 ? 0.0 : d;
        if (integer || (v == Math.rint(v) && Math.abs(v) < 1e15)) return Long.toString(Math.round(v));
        String s = String.format(java.util.Locale.ROOT, "%.4f", v);
        int dot = s.indexOf('.');
        if (dot >= 0) {
            int end = s.length();
            while (end > dot + 1 && s.charAt(end - 1) == '0') end--;
            if (end == dot + 1) end = dot;
            s = s.substring(0, end);
        }
        return s;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ParamUiSpec other)) return false;
        return Double.compare(step, other.step) == 0
                && readOnly == other.readOnly
                && Objects.equals(min, other.min)
                && Objects.equals(max, other.max)
                && Objects.equals(folder, other.folder)
                && Objects.equals(tooltip, other.tooltip)
                && Objects.equals(unit, other.unit);
    }

    @Override
    public int hashCode() {
        return Objects.hash(min, max, step, folder, tooltip, unit, readOnly);
    }
}
