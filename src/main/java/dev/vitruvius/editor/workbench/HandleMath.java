package dev.vitruvius.editor.workbench;

/** The geometry of dragging in 3D: from pointer rays to distances, offsets and angles. The same for both projections. */
public final class HandleMath {
    private HandleMath() {}

    /** The line under the pointer: in an orthographic view all rays are parallel, in perspective they start at the eye. */
    public record Ray(Vec3d origin, Vec3d direction) {
        public Vec3d at(double t) { return origin.add(direction.scale(t)); }
    }

    /** How far along the line through {@code origin} the point nearest to the ray lies; NaN when they are nearly parallel. */
    public static double alongAxis(Ray ray, Vec3d origin, Vec3d axis) {
        Vec3d a = axis.normalize(), d = ray.direction().normalize();
        double b = a.dot(d), denominator = 1 - b * b;
        if (denominator < 1e-4) return Double.NaN;
        Vec3d w = origin.sub(ray.origin());
        return (b * d.dot(w) - a.dot(w)) / denominator;
    }

    /** Where the ray meets a plane; null when it runs along it or the plane is behind the eye of a perspective view. */
    public static Vec3d onPlane(Ray ray, Vec3d origin, Vec3d normal, boolean perspective) {
        double slope = ray.direction().dot(normal);
        if (Math.abs(slope) < 1e-3 * ray.direction().length() * normal.length()) return null;
        double t = origin.sub(ray.origin()).dot(normal) / slope;
        return perspective && t <= 0 ? null : ray.at(t);
    }

    /**
     * The pointer's movement from ray {@code from} to ray {@code to}, held to the free axes (bits 1 X, 2 Y, 4 Z). With all
     * three free the point moves on the level plane it lies in ({@code level}), or on the plane facing the viewer.
     */
    public static Vec3d drag(Ray from, Ray to, Vec3d at, int axes, boolean level, Vec3d view, boolean perspective) {
        int count = Integer.bitCount(axes & 7);
        if (count == 1) {
            int axis = Integer.numberOfTrailingZeros(axes);
            Vec3d a = Vec3d.ZERO.with(axis, 1);
            double t0 = alongAxis(from, at, a), t1 = alongAxis(to, at, a);
            return Double.isNaN(t0) || Double.isNaN(t1) ? Vec3d.ZERO : a.scale(t1 - t0);
        }
        Vec3d normal = count == 2 ? Vec3d.ZERO.with(Integer.numberOfTrailingZeros(7 & ~axes), 1)
                : level && Math.abs(view.normalize().y()) > .1 ? Vec3d.UP : view;
        Vec3d p0 = onPlane(from, at, normal, perspective), p1 = onPlane(to, at, normal, perspective);
        if (p0 == null || p1 == null) return Vec3d.ZERO;
        Vec3d d = p1.sub(p0);
        for (int i = 0; i < 3; i++) if ((axes & 1 << i) == 0) d = d.with(i, 0);
        return d;
    }

    /** A point turned about an axis (0 X, 1 Y, 2 Z) through {@code pivot}, right-handed. */
    public static Vec3d rotate(Vec3d p, Vec3d pivot, int axis, double degrees) {
        return pivot.add(rotate(p.sub(pivot), Vec3d.ZERO.with(axis, 1), degrees));
    }
    public static Vec3d rotate(Vec3d d, Vec3d axis, double degrees) {
        Vec3d k = axis.normalize();
        double a = Math.toRadians(degrees), c = Math.cos(a), s = Math.sin(a);
        return d.scale(c).add(k.cross(d).scale(s)).add(k.scale(k.dot(d) * (1 - c)));
    }

    /** The angle in degrees from {@code from} to {@code to} seen along {@code axis}, -180..180, right-handed. */
    public static double angle(Vec3d from, Vec3d to, Vec3d axis) {
        Vec3d k = axis.normalize();
        Vec3d a = from.sub(k.scale(from.dot(k))), b = to.sub(k.scale(to.dot(k)));
        return Math.toDegrees(Math.atan2(a.cross(b).dot(k), a.dot(b)));
    }
    /** Adds the turn since the last frame, so a drag past half a turn keeps counting instead of jumping back. */
    public static double unwind(double total, double angle) {
        double step = (angle - total) % 360;
        if (step > 180) step -= 360;
        if (step < -180) step += 360;
        return total + step;
    }

    /** Two directions that span the plane across {@code axis}. */
    public static Vec3d[] across(Vec3d axis) {
        Vec3d k = axis.normalize();
        Vec3d u = (Math.abs(k.y()) > .9 ? new Vec3d(1, 0, 0) : Vec3d.UP).cross(k).normalize();
        return new Vec3d[]{u, k.cross(u)};
    }

    /** Pixel distance from a point to a segment, and the share of the way along it (0..1) of the nearest place. */
    public static double[] toSegment(double px, double py, double ax, double ay, double bx, double by) {
        double dx = bx - ax, dy = by - ay, l = dx * dx + dy * dy;
        double t = l < 1e-9 ? 0 : Math.clamp(((px - ax) * dx + (py - ay) * dy) / l, 0, 1);
        return new double[]{Math.hypot(px - ax - dx * t, py - ay - dy * t), t};
    }
}
