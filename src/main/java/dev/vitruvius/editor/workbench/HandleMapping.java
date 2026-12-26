package dev.vitruvius.editor.workbench;

import java.util.List;

/**
 * How far a handle is dragged against what its parameter becomes. The parameter always starts from the value it has: the
 * mapping gives the change since the drag began, so grabbing a handle never makes the value jump.
 *
 * @param scale       parameter units per block (or degree) of drag
 * @param offset      added to the handle's own value before an expression or remap sees it
 * @param invert      dragging forwards lowers the value
 * @param minimum     lowest value written, or null
 * @param maximum     highest value written, or null
 * @param quantize    values are multiples of this; 0 for any
 * @param round       whole numbers only
 * @param logarithmic every 8 blocks of drag double the value (times scale)
 * @param from        linear remap: handle values from..from become to..to; null for none
 * @param expression  an {@link Expression} of {@code ch("value")} (the handle), {@code ch("start")} (the parameter before the drag)
 *                    and {@code ch("delta")} (blocks dragged); null for none
 */
public record HandleMapping(double scale, double offset, boolean invert, Double minimum, Double maximum, double quantize, boolean round,
                            boolean logarithmic, List<Double> from, List<Double> to, String expression) {
    public static final HandleMapping DIRECT = new HandleMapping(1, 0, false, null, null, 0, false, false, null, null, null);

    public HandleMapping {
        if (!Double.isFinite(scale) || scale == 0) scale = 1;
        if (!Double.isFinite(offset)) offset = 0;
        if (!Double.isFinite(quantize) || quantize < 0) quantize = 0;
        if (from != null && (to == null || from.size() != 2 || to.size() != 2 || from.get(0).equals(from.get(1)))) { from = null; to = null; }
        if (expression != null && expression.isBlank()) expression = null;
    }
    public HandleMapping limited(Double min, Double max) {
        return new HandleMapping(scale, offset, invert, minimum == null ? min : minimum, maximum == null ? max : maximum, quantize, round, logarithmic, from, to, expression);
    }
    public HandleMapping stepped(double step) {
        return quantize > 0 ? this : new HandleMapping(scale, offset, invert, minimum, maximum, step, round, logarithmic, from, to, expression);
    }

    /** The parameter's value after dragging {@code delta} from {@code start}, before snapping. */
    public double raw(double start, double delta) {
        double d = invert ? -delta : delta;
        if (logarithmic) {
            double base = start == 0 ? 1 : start;
            return base * Math.pow(2, d * scale / 8);
        }
        if (expression != null) {
            Expression e = Expression.parse(expression);
            // whatever the expression gives before the drag is not a change
            return start + eval(e, start, d) - eval(e, start, 0);
        }
        if (from != null) return start + d * scale * (to.get(1) - to.get(0)) / (from.get(1) - from.get(0));
        return start + d * scale;
    }
    private double eval(Expression e, double start, double d) {
        return e.evaluate(name -> switch (name) {
            case "value" -> offset + d * scale;
            case "start" -> start;
            case "delta" -> d;
            default -> throw new IllegalArgumentException("A handle expression reads value, start and delta, not " + name);
        });
    }
    /** {@link #raw}, held to the limits, the step and whole numbers. {@code step} replaces {@link #quantize} when it is 0 or more. */
    public double apply(double start, double delta, double step) {
        double v = raw(start, delta), q = step >= 0 ? step : quantize;
        // no drag, no change: an off-grid value stays what it is until it is moved
        if (delta == 0) return start;
        if (q > 0) { double base = minimum != null && minimum % q != 0 ? minimum : 0; v = SplineRouting.snap(v, q, base); }
        if (round) v = Math.rint(v);
        return limit(v);
    }
    public double limit(double v) {
        if (minimum != null) v = Math.max(minimum, v);
        if (maximum != null) v = Math.min(maximum, v);
        return v + 0.0;
    }
}
