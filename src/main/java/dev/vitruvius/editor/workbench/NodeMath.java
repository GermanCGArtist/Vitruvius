package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import java.math.BigInteger;
import java.util.List;
import java.util.Locale;

public final class NodeMath {
    private NodeMath() {}

    public enum Scalar {
        ADD(2), SUBTRACT(2), MULTIPLY(2), DIVIDE(2), MULTIPLY_ADD(3), POWER(2),
        SQUARE_ROOT(1), ABSOLUTE(1), NEGATE(1), SIGN(1),
        MINIMUM(2), MAXIMUM(2), CLAMP(3), MODULO(2), FLOOR_DIVIDE(2),
        LESS_THAN(2), GREATER_THAN(2), EQUAL(2);

        final int arity;
        Scalar(int arity) { this.arity = arity; }

        int apply(int a, int b, int c) {
            return switch (this) {
                case ADD -> Math.addExact(a,b);
                case SUBTRACT -> Math.subtractExact(a,b);
                case MULTIPLY -> Math.multiplyExact(a,b);
                case DIVIDE -> Math.divideExact(a,b);
                case MULTIPLY_ADD -> Math.toIntExact((long)a*b+c);
                case POWER -> power(a,b);
                case SQUARE_ROOT -> {
                    if (a < 0) throw new IllegalArgumentException("Square Root needs a nonnegative input");
                    yield (int)Math.sqrt(a);
                }
                case ABSOLUTE -> Math.absExact(a);
                case NEGATE -> Math.negateExact(a);
                case SIGN -> Integer.signum(a);
                case MINIMUM -> Math.min(a,b);
                case MAXIMUM -> Math.max(a,b);
                case CLAMP -> Math.clamp(a,b,c);
                case MODULO -> Math.floorMod(a,b);
                case FLOOR_DIVIDE -> Math.floorDivExact(a,b);
                case LESS_THAN -> a < b ? 1 : 0;
                case GREATER_THAN -> a > b ? 1 : 0;
                case EQUAL -> a == b ? 1 : 0;
            };
        }

        private static int power(int base, int exponent) {
            if (exponent < 0) throw new IllegalArgumentException("Power needs a nonnegative exponent");
            int result = 1;
            while (exponent != 0) {
                if ((exponent & 1) != 0) result = Math.multiplyExact(result,base);
                exponent >>>= 1;
                if (exponent != 0) base = Math.multiplyExact(base,base);
            }
            return result;
        }
    }

    public enum Vector {
        ADD(Scalar.ADD), SUBTRACT(Scalar.SUBTRACT), MULTIPLY(Scalar.MULTIPLY), DIVIDE(Scalar.DIVIDE),
        MINIMUM(Scalar.MINIMUM), MAXIMUM(Scalar.MAXIMUM), MODULO(Scalar.MODULO),
        ABSOLUTE(Scalar.ABSOLUTE), NEGATE(Scalar.NEGATE),
        CROSS_PRODUCT(List.of("vector","other")), SCALE(List.of("vector","factor"));

        final List<String> sockets;
        private final Scalar operation;

        Vector(Scalar scalar) {
            this.sockets = scalar.arity == 1 ? List.of("vector") : List.of("vector","other");
            this.operation = scalar;
        }

        Vector(List<String> sockets) {
            this.sockets = sockets;
            this.operation = null;
        }

        Vec3i apply(Vec3i a, Vec3i b, int factor) {
            if (this == CROSS_PRODUCT) return new Vec3i(
                    determinant(a.y(),b.z(),a.z(),b.y()),determinant(a.z(),b.x(),a.x(),b.z()),
                    determinant(a.x(),b.y(),a.y(),b.x()));
            if (this == SCALE) b = new Vec3i(factor,factor,factor);
            Scalar op = this == SCALE ? Scalar.MULTIPLY : operation;
            return new Vec3i(op.apply(a.x(),b.x(),0),op.apply(a.y(),b.y(),0),op.apply(a.z(),b.z(),0));
        }

        private static int determinant(int a, int b, int c, int d) {
            return Math.toIntExact((long)a*b-(long)c*d);
        }
    }

    public enum Measure {
        DOT_PRODUCT, LENGTH, DISTANCE;

        int apply(Vec3i a, Vec3i b) {
            if (this == DOT_PRODUCT) {
                return product(a.x(),b.x()).add(product(a.y(),b.y())).add(product(a.z(),b.z())).intValueExact();
            }
            long x = (long)a.x()-b.x(), y = (long)a.y()-b.y(), z = (long)a.z()-b.z();
            return product(x,x).add(product(y,y)).add(product(z,z)).sqrt().intValueExact();
        }

        private static BigInteger product(long a, long b) { return BigInteger.valueOf(a).multiply(BigInteger.valueOf(b)); }
    }

    static String label(Enum<?> value) {
        String name = value.name().toLowerCase(Locale.ROOT).replace('_',' ');
        return Character.toUpperCase(name.charAt(0))+name.substring(1);
    }
}
