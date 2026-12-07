package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import java.util.Locale;

/**
 * Floating-point 3D vector for Assembly Workbench math and parameter evaluation.
 * Serializes as {@code {"x":..., "y":..., "z":...}} matching {@link Vec3i} JSON.
 */
public record Vec3d(double x, double y, double z) {
    public static final Vec3d ZERO = new Vec3d(0, 0, 0);
    public static final Vec3d ONE = new Vec3d(1, 1, 1);
    public static final Vec3d UP = new Vec3d(0, 1, 0);

    public static Vec3d of(Vec3i v) {
        return v == null ? ZERO : new Vec3d(v.x(), v.y(), v.z());
    }

    public Vec3i toVec3i() {
        return new Vec3i((int) Math.round(x), (int) Math.round(y), (int) Math.round(z));
    }

    public double get(int axis) {
        return axis == 0 ? x : axis == 1 ? y : z;
    }

    public Vec3d with(int axis, double v) {
        return switch (axis) {
            case 0 -> new Vec3d(v, y, z);
            case 1 -> new Vec3d(x, v, z);
            default -> new Vec3d(x, y, v);
        };
    }

    public Vec3d add(Vec3d o) { return new Vec3d(x + o.x, y + o.y, z + o.z); }
    public Vec3d sub(Vec3d o) { return new Vec3d(x - o.x, y - o.y, z - o.z); }
    public Vec3d mul(Vec3d o) { return new Vec3d(x * o.x, y * o.y, z * o.z); }
    public Vec3d scale(double s) { return new Vec3d(x * s, y * s, z * s); }
    public double dot(Vec3d o) { return x * o.x + y * o.y + z * o.z; }

    public Vec3d cross(Vec3d o) {
        return new Vec3d(
                y * o.z - z * o.y,
                z * o.x - x * o.z,
                x * o.y - y * o.x);
    }

    public double lengthSquared() { return x * x + y * y + z * z; }
    public double length() { return Math.sqrt(lengthSquared()); }
    public double distance(Vec3d o) { return sub(o).length(); }

    public Vec3d normalize() {
        double len = length();
        return len < 1e-12 ? ZERO : scale(1.0 / len);
    }

    public static String fmt(double v) {
        if (!Double.isFinite(v)) return "0";
        double clean = Math.abs(v) < 1e-12 ? 0.0 : v;
        if (Math.abs(clean - Math.rint(clean)) < 1e-9 && Math.abs(clean) < 1e15) {
            return Long.toString((long) Math.rint(clean));
        }
        String s = String.format(Locale.ROOT, "%.3f", clean);
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '0') end--;
        if (end > 0 && s.charAt(end - 1) == '.') end--;
        s = s.substring(0, end);
        return s.equals("-0") ? "0" : s;
    }

    public String format() {
        return fmt(x) + " " + fmt(y) + " " + fmt(z);
    }
}
