package dev.vitruvius.editor.workbench;

import java.util.List;
import java.util.Locale;

/** Blender-compatible floating-point scalar math, vector math, and vector measure operations. */
public final class NodeMath {
    private NodeMath() {}

    public enum Category {
        FUNCTIONS("Functions"),
        COMPARISON("Comparison"),
        ROUNDING("Rounding"),
        TRIGONOMETRIC("Trigonometric"),
        CONVERSION("Conversion");

        public final String label;
        Category(String label) { this.label = label; }
    }

    public enum Scalar {
        // Functions
        ADD(Category.FUNCTIONS, 2),
        SUBTRACT(Category.FUNCTIONS, 2),
        MULTIPLY(Category.FUNCTIONS, 2),
        DIVIDE(Category.FUNCTIONS, 2),
        MULTIPLY_ADD(Category.FUNCTIONS, 3),
        POWER(Category.FUNCTIONS, 2),
        LOGARITHM(Category.FUNCTIONS, 2),
        SQUARE_ROOT(Category.FUNCTIONS, 1),
        INVERSE_SQRT(Category.FUNCTIONS, 1),
        ABSOLUTE(Category.FUNCTIONS, 1),
        EXPONENT(Category.FUNCTIONS, 1),
        NEGATE(Category.FUNCTIONS, 1),

        // Comparison
        MINIMUM(Category.COMPARISON, 2),
        MAXIMUM(Category.COMPARISON, 2),
        LESS_THAN(Category.COMPARISON, 2),
        GREATER_THAN(Category.COMPARISON, 2),
        SIGN(Category.COMPARISON, 1),
        COMPARE(Category.COMPARISON, 3),
        SMOOTH_MIN(Category.COMPARISON, 3),
        SMOOTH_MAX(Category.COMPARISON, 3),
        CLAMP(Category.COMPARISON, 3),
        EQUAL(Category.COMPARISON, 2),

        // Rounding
        ROUND(Category.ROUNDING, 1),
        FLOOR(Category.ROUNDING, 1),
        CEIL(Category.ROUNDING, 1),
        TRUNC(Category.ROUNDING, 1),
        FRACT(Category.ROUNDING, 1),
        MODULO(Category.ROUNDING, 2),
        FLOORED_MODULO(Category.ROUNDING, 2),
        FLOOR_DIVIDE(Category.ROUNDING, 2),
        WRAP(Category.ROUNDING, 3),
        SNAP(Category.ROUNDING, 2),
        PINGPONG(Category.ROUNDING, 2),

        // Trigonometric
        SINE(Category.TRIGONOMETRIC, 1),
        COSINE(Category.TRIGONOMETRIC, 1),
        TANGENT(Category.TRIGONOMETRIC, 1),
        ARCSINE(Category.TRIGONOMETRIC, 1),
        ARCCOSINE(Category.TRIGONOMETRIC, 1),
        ARCTANGENT(Category.TRIGONOMETRIC, 1),
        ARCTAN2(Category.TRIGONOMETRIC, 2),
        SINH(Category.TRIGONOMETRIC, 1),
        COSH(Category.TRIGONOMETRIC, 1),
        TANH(Category.TRIGONOMETRIC, 1),

        // Conversion
        RADIANS(Category.CONVERSION, 1),
        DEGREES(Category.CONVERSION, 1);

        public final Category category;
        public final int arity;

        Scalar(Category category, int arity) {
            this.category = category;
            this.arity = arity;
        }

        public boolean isRoundingOp() {
            return this == ROUND || this == FLOOR || this == CEIL || this == TRUNC;
        }

        public String socketLabel(String key) {
            return switch (this) {
                case MULTIPLY_ADD -> switch (key) { case "a" -> "Value"; case "b" -> "Multiplier"; default -> "Addend"; };
                case LOGARITHM -> key.equals("a") ? "Value" : "Base";
                case COMPARE -> switch (key) { case "a" -> "A"; case "b" -> "B"; default -> "Epsilon"; };
                case SMOOTH_MIN, SMOOTH_MAX -> switch (key) { case "a" -> "A"; case "b" -> "B"; default -> "Distance"; };
                case CLAMP -> switch (key) { case "a" -> "Value"; case "b" -> "Min"; default -> "Max"; };
                case WRAP -> switch (key) { case "a" -> "Value"; case "b" -> "Max"; default -> "Min"; };
                case SNAP -> key.equals("a") ? "Value" : "Increment";
                case PINGPONG -> key.equals("a") ? "Value" : "Scale";
                case ARCTAN2 -> key.equals("a") ? "A" : "B";
                default -> arity == 1 ? "Value" : key.toUpperCase(Locale.ROOT);
            };
        }

        public double apply(double a, double b, double c) {
            double result = switch (this) {
                case ADD -> a + b;
                case SUBTRACT -> a - b;
                case MULTIPLY -> a * b;
                case DIVIDE -> {
                    if (b == 0.0) throw new IllegalArgumentException("Division by zero");
                    yield a / b;
                }
                case MULTIPLY_ADD -> a * b + c;
                case POWER -> Math.pow(a, b);
                case LOGARITHM -> {
                    if (a <= 0.0 || b <= 0.0 || b == 1.0)
                        throw new IllegalArgumentException("Logarithm needs positive value and base != 1");
                    yield Math.log(a) / Math.log(b);
                }
                case SQUARE_ROOT -> {
                    if (a < 0.0) throw new IllegalArgumentException("Square Root needs a nonnegative input");
                    yield Math.sqrt(a);
                }
                case INVERSE_SQRT -> {
                    if (a <= 0.0) throw new IllegalArgumentException("Inverse Sqrt needs a positive input");
                    yield 1.0 / Math.sqrt(a);
                }
                case ABSOLUTE -> Math.abs(a);
                case EXPONENT -> Math.exp(a);
                case NEGATE -> -a;

                case MINIMUM -> Math.min(a, b);
                case MAXIMUM -> Math.max(a, b);
                case LESS_THAN -> a < b ? 1.0 : 0.0;
                case GREATER_THAN -> a > b ? 1.0 : 0.0;
                case SIGN -> Math.signum(a);
                case COMPARE -> Math.abs(a - b) <= Math.abs(c) ? 1.0 : 0.0;
                case SMOOTH_MIN -> smoothMin(a, b, c);
                case SMOOTH_MAX -> -smoothMin(-a, -b, c);
                case CLAMP -> Math.clamp(a, Math.min(b, c), Math.max(b, c));
                case EQUAL -> Math.abs(a - b) <= 1e-9 ? 1.0 : 0.0;

                case ROUND -> Math.floor(a + 0.5);
                case FLOOR -> Math.floor(a);
                case CEIL -> Math.ceil(a);
                case TRUNC -> a < 0.0 ? Math.ceil(a) : Math.floor(a);
                case FRACT -> a - Math.floor(a);
                case MODULO -> {
                    if (b == 0.0) throw new IllegalArgumentException("Modulo by zero");
                    yield a % b;
                }
                case FLOORED_MODULO -> {
                    if (b == 0.0) throw new IllegalArgumentException("Modulo by zero");
                    yield a - Math.floor(a / b) * b;
                }
                case FLOOR_DIVIDE -> {
                    if (b == 0.0) throw new IllegalArgumentException("Division by zero");
                    yield Math.floor(a / b);
                }
                case WRAP -> wrap(a, b, c);
                case SNAP -> b == 0.0 ? 0.0 : Math.floor(a / b) * b;
                case PINGPONG -> pingpong(a, b);

                case SINE -> Math.sin(a);
                case COSINE -> Math.cos(a);
                case TANGENT -> Math.tan(a);
                case ARCSINE -> {
                    if (a < -1.0 || a > 1.0) throw new IllegalArgumentException("Arcsine input must be in [-1, 1]");
                    yield Math.asin(a);
                }
                case ARCCOSINE -> {
                    if (a < -1.0 || a > 1.0) throw new IllegalArgumentException("Arccosine input must be in [-1, 1]");
                    yield Math.acos(a);
                }
                case ARCTANGENT -> Math.atan(a);
                case ARCTAN2 -> Math.atan2(a, b);
                case SINH -> Math.sinh(a);
                case COSH -> Math.cosh(a);
                case TANH -> Math.tanh(a);

                case RADIANS -> Math.toRadians(a);
                case DEGREES -> Math.toDegrees(a);
            };
            if (!Double.isFinite(result)) {
                throw new IllegalArgumentException(label(this) + " produced a non-finite value");
            }
            return result == 0.0 ? 0.0 : result;
        }

        private static double smoothMin(double a, double b, double distance) {
            if (distance == 0.0) return Math.min(a, b);
            double h = Math.max(distance - Math.abs(a - b), 0.0) / distance;
            return Math.min(a, b) - h * h * distance * 0.25;
        }

        private static double wrap(double value, double max, double min) {
            double range = max - min;
            return range == 0.0 ? min : value - range * Math.floor((value - min) / range);
        }

        private static double pingpong(double value, double scale) {
            if (scale == 0.0) return 0.0;
            double twoScale = 2.0 * scale;
            double t = (value - scale) / twoScale;
            double fract = t - Math.floor(t);
            return Math.abs(fract * twoScale - scale);
        }
    }

    public enum Vector {
        ADD(Scalar.ADD),
        SUBTRACT(Scalar.SUBTRACT),
        MULTIPLY(Scalar.MULTIPLY),
        DIVIDE(Scalar.DIVIDE),
        MULTIPLY_ADD(List.of("vector", "other", "third")),

        CROSS_PRODUCT(List.of("vector", "other")),
        PROJECT(List.of("vector", "other")),
        REFLECT(List.of("vector", "other")),
        REFRACT(List.of("vector", "other", "factor")),
        FACEFORWARD(List.of("vector", "other", "third")),
        SCALE(List.of("vector", "factor")),

        NORMALIZE(List.of("vector")),
        ABSOLUTE(Scalar.ABSOLUTE),
        NEGATE(Scalar.NEGATE),
        MINIMUM(Scalar.MINIMUM),
        MAXIMUM(Scalar.MAXIMUM),
        FLOOR(Scalar.FLOOR),
        CEIL(Scalar.CEIL),
        ROUND(Scalar.ROUND),
        FRACTION(Scalar.FRACT),
        MODULO(Scalar.MODULO),
        WRAP(List.of("vector", "other", "third")),
        SNAP(Scalar.SNAP),
        SINE(Scalar.SINE),
        COSINE(Scalar.COSINE),
        TANGENT(Scalar.TANGENT);

        public final List<String> sockets;
        private final Scalar operation;

        Vector(Scalar scalar) {
            this.sockets = scalar.arity == 1 ? List.of("vector") : List.of("vector", "other");
            this.operation = scalar;
        }

        Vector(List<String> sockets) {
            this.sockets = sockets;
            this.operation = null;
        }

        public String socketLabel(String key) {
            return switch (this) {
                case MULTIPLY_ADD -> switch (key) { case "vector" -> "Vector"; case "other" -> "Multiplier"; default -> "Addend"; };
                case REFLECT -> key.equals("vector") ? "Vector" : "Normal";
                case REFRACT -> switch (key) { case "vector" -> "Vector"; case "other" -> "Normal"; default -> "IOR"; };
                case FACEFORWARD -> switch (key) { case "vector" -> "Vector"; case "other" -> "Incident"; default -> "Reference"; };
                case SCALE -> key.equals("vector") ? "Vector" : "Scale";
                case WRAP -> switch (key) { case "vector" -> "Vector"; case "other" -> "Max"; default -> "Min"; };
                case SNAP -> key.equals("vector") ? "Vector" : "Increment";
                default -> switch (key) { case "vector" -> "A"; case "other" -> "B"; case "third" -> "C"; default -> "Scale"; };
            };
        }

        public Vec3d apply(Vec3d a, Vec3d b, Vec3d c, double factor) {
            return switch (this) {
                case MULTIPLY_ADD -> new Vec3d(
                        a.x() * b.x() + c.x(),
                        a.y() * b.y() + c.y(),
                        a.z() * b.z() + c.z());
                case CROSS_PRODUCT -> a.cross(b);
                case PROJECT -> {
                    double bb = b.dot(b);
                    yield bb == 0.0 ? Vec3d.ZERO : b.scale(a.dot(b) / bb);
                }
                case REFLECT -> {
                    Vec3d n = b.normalize();
                    yield a.sub(n.scale(2.0 * a.dot(n)));
                }
                case REFRACT -> {
                    Vec3d n = b.normalize();
                    double dot = a.dot(n);
                    double k = 1.0 - factor * factor * (1.0 - dot * dot);
                    yield k < 0.0 ? Vec3d.ZERO : a.scale(factor).sub(n.scale(factor * dot + Math.sqrt(k)));
                }
                case FACEFORWARD -> b.dot(c) < 0.0 ? a : a.scale(-1.0);
                case SCALE -> a.scale(factor);
                case NORMALIZE -> a.normalize();
                case WRAP -> new Vec3d(
                        Scalar.WRAP.apply(a.x(), b.x(), c.x()),
                        Scalar.WRAP.apply(a.y(), b.y(), c.y()),
                        Scalar.WRAP.apply(a.z(), b.z(), c.z()));
                default -> new Vec3d(
                        operation.apply(a.x(), b.x(), c.x()),
                        operation.apply(a.y(), b.y(), c.y()),
                        operation.apply(a.z(), b.z(), c.z()));
            };
        }
    }

    public enum Measure {
        DOT_PRODUCT, LENGTH, DISTANCE;

        public double apply(Vec3d a, Vec3d b) {
            return switch (this) {
                case DOT_PRODUCT -> a.dot(b);
                case LENGTH -> a.length();
                case DISTANCE -> a.distance(b);
            };
        }
    }

    public static String label(Enum<?> value) {
        String name = value.name().toLowerCase(Locale.ROOT).replace('_', ' ');
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }
}
