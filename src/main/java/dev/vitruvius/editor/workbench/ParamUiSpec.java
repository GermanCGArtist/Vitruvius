package dev.vitruvius.editor.workbench;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * UI and constraint metadata for HDA input nodes ({@code NUMBER_INPUT}, {@code VECTOR_INPUT},
 * {@code BLOCK_STATE_INPUT}, {@code CURVE_INPUT}). Exposed via {@link GraphOps#NESTED} as {@code paramUi.<field>}.
 */
public final class ParamUiSpec implements Cloneable {
    public enum Widget {
        AUTO("Auto"), SLIDER("Slider"), TOGGLE("Toggle (bool)"), CHOICE("Choice dropdown"), SEED("Seed + Roll"), COLOR("Dye color (0-15)");
        public final String label;
        Widget(String label) { this.label = label; }
    }

    public Double min, max;
    public double step = 0;
    public String folder = "", tooltip = "", unit = "";
    public boolean readOnly;
    public Widget widget = Widget.AUTO;
    public List<String> choices = new ArrayList<>();
    public String visibleWhen = "", enabledWhen = "", placeholder = "";

    public ParamUiSpec() {}

    /** True for input node operators that expose outer parameter UI metadata. */
    public static boolean supports(AssemblyGraph.Op op) {
        return op == AssemblyGraph.Op.GEOMETRY_INPUT
                || op == AssemblyGraph.Op.NUMBER_INPUT
                || op == AssemblyGraph.Op.VECTOR_INPUT
                || op == AssemblyGraph.Op.BLOCK_STATE_INPUT
                || op == AssemblyGraph.Op.CURVE_INPUT;
    }

    public ParamUiSpec copy() {
        try {
            ParamUiSpec c = (ParamUiSpec) clone();
            c.choices = choices == null ? new ArrayList<>() : new ArrayList<>(choices);
            return c;
        } catch (CloneNotSupportedException e) {
            throw new AssertionError(e);
        }
    }

    /** Repairs null strings/lists/enum, non-finite limits/steps, negative steps, and inverted min/max bounds. */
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
        if (widget == null) widget = Widget.AUTO;
        if (choices == null) choices = new ArrayList<>();
        else choices = new ArrayList<>(choices);
        choices.removeIf(Objects::isNull);
        if (visibleWhen == null) visibleWhen = "";
        if (enabledWhen == null) enabledWhen = "";
        if (placeholder == null) placeholder = "";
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

    /**
     * Evaluates a lightweight visibility/enable condition expression against sibling input values.
     * Supports {@code flag}, {@code !flag}, {@code key=val}, {@code key!=val}, numeric comparisons
     * ({@code >}, {@code <}, {@code >=}, {@code <=}), and {@code &&} / {@code ||}.
     */
    public static boolean evaluateCondition(String expr, Map<String, Object> values) {
        if (expr == null || expr.isBlank()) return true;
        if (values == null || values.isEmpty()) return true;
        for (String orPart : expr.split("\\|\\|")) {
            boolean allTrue = true;
            for (String andPart : orPart.split("&&")) {
                if (!evalAtom(andPart.strip(), values)) {
                    allTrue = false;
                    break;
                }
            }
            if (allTrue) return true;
        }
        return false;
    }

    private static boolean evalAtom(String atom, Map<String, Object> values) {
        if (atom.isEmpty()) return true;
        if (atom.startsWith("!")) return !evalAtom(atom.substring(1).strip(), values);
        String[] ops = {"!=", ">=", "<=", "==", "=", ">", "<"};
        for (String op : ops) {
            int idx = atom.indexOf(op);
            if (idx > 0) {
                String key = atom.substring(0, idx).strip();
                String rhs = atom.substring(idx + op.length()).strip();
                if (!values.containsKey(key)) key = findKeyIgnoreCase(values, key);
                if (key == null) return true;
                Object lhs = values.get(key);
                return compare(lhs, op, rhs);
            }
        }
        String key = values.containsKey(atom) ? atom : findKeyIgnoreCase(values, atom);
        if (key == null) return true;
        Object val = values.get(key);
        return switch (val) {
            case null -> false;
            case Boolean b -> b;
            case Number n -> Math.abs(n.doubleValue()) > 1e-9;
            case String s -> !s.isBlank() && !s.equalsIgnoreCase("false") && !s.equals("0");
            default -> true;
        };
    }

    private static String findKeyIgnoreCase(Map<String, Object> values, String target) {
        for (String k : values.keySet()) {
            if (k.equalsIgnoreCase(target)) return k;
        }
        return null;
    }

    private static boolean compare(Object lhs, String op, String rhs) {
        if (rhs.equalsIgnoreCase("true")) rhs = "1";
        else if (rhs.equalsIgnoreCase("false")) rhs = "0";
        Double ln = toDouble(lhs);
        Double rn = tryParseDouble(rhs);
        if (ln != null && rn != null) {
            return switch (op) {
                case "=", "==" -> Math.abs(ln - rn) < 1e-9;
                case "!=" -> Math.abs(ln - rn) >= 1e-9;
                case ">" -> ln > rn;
                case "<" -> ln < rn;
                case ">=" -> ln >= rn;
                case "<=" -> ln <= rn;
                default -> true;
            };
        }
        String ls = lhs == null ? "" : lhs.toString().strip().toLowerCase(Locale.ROOT);
        String rs = rhs.toLowerCase(Locale.ROOT);
        return switch (op) {
            case "=", "==" -> ls.equals(rs);
            case "!=" -> !ls.equals(rs);
            default -> false;
        };
    }

    private static Double toDouble(Object o) {
        return switch (o) {
            case Number n -> n.doubleValue();
            case Boolean b -> b ? 1.0 : 0.0;
            case String s -> tryParseDouble(s.strip());
            case null, default -> null;
        };
    }

    private static Double tryParseDouble(String s) {
        try { return Double.parseDouble(s); }
        catch (NumberFormatException e) { return null; }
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
            case Curve c -> c.points().size() + " pts";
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
        String s = String.format(Locale.ROOT, "%.4f", v);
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
                && Objects.equals(unit, other.unit)
                && widget == other.widget
                && Objects.equals(choices, other.choices)
                && Objects.equals(visibleWhen, other.visibleWhen)
                && Objects.equals(enabledWhen, other.enabledWhen)
                && Objects.equals(placeholder, other.placeholder);
    }

    @Override
    public int hashCode() {
        return Objects.hash(min, max, step, folder, tooltip, unit, readOnly, widget, choices, visibleWhen, enabledWhen, placeholder);
    }
}
