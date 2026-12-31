package dev.vitruvius.editor.pick;

/**
 * Camera maths without Minecraft types: the ray under a screen point and the screen point of a world point. The
 * conventions are those of {@code EditorCamera}: yaw 0 looks south (+Z), pitch positive looks down, the vertical
 * field of view is {@code fovDeg}, and screen coordinates start at the top left.
 */
public final class ViewMath {
    private ViewMath() {}

    /**
     * Half the height of the view in blocks while the editor shows an orthographic view (numpad 5), else 0. Set once
     * per frame by the editor camera; every ray and projection below follows it, so picking, the gizmo and the labels
     * match what is drawn.
     */
    private static volatile double orthoHalfHeight;

    public static void setOrtho(double halfHeight) {
        orthoHalfHeight = Math.max(0, halfHeight);
    }

    public static double orthoHalfHeight() {
        return orthoHalfHeight;
    }

    public static boolean ortho() {
        return orthoHalfHeight > 0;
    }

    /** The camera basis for a yaw and pitch (degrees). */
    public record Basis(double fx, double fy, double fz, double rx, double ry, double rz, double ux, double uy, double uz) {
        public static Basis of(float yawDeg, float pitchDeg) {
            double y = Math.toRadians(yawDeg), p = Math.toRadians(pitchDeg), cp = Math.cos(p);
            double fx = -Math.sin(y) * cp, fy = -Math.sin(p), fz = Math.cos(y) * cp;
            double rx = -Math.cos(y), ry = 0, rz = -Math.sin(y);
            // up = right x forward
            double ux = ry * fz - rz * fy, uy = rz * fx - rx * fz, uz = rx * fy - ry * fx;
            return new Basis(fx, fy, fz, rx, ry, rz, ux, uy, uz);
        }
    }

    /** The unit direction of the ray through the pixel (sx, sy) of a w x h viewport. */
    public static double[] ray(Basis b, double fovDeg, double w, double h, double sx, double sy) {
        if (ortho()) return new double[] {b.fx(), b.fy(), b.fz()};          // every ray is parallel to the view
        double tan = Math.tan(Math.toRadians(fovDeg) * 0.5), aspect = w / h;
        double nx = (2 * sx / w - 1) * tan * aspect, ny = (1 - 2 * sy / h) * tan;
        double dx = b.fx() + b.rx() * nx + b.ux() * ny;
        double dy = b.fy() + b.ry() * nx + b.uy() * ny;
        double dz = b.fz() + b.rz() * nx + b.uz() * ny;
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        return new double[] {dx / len, dy / len, dz / len};
    }

    /**
     * Where the ray through the pixel (sx, sy) starts: the camera, or in an orthographic view the point of the view
     * plane under the pixel.
     */
    public static double[] rayOrigin(Basis b, double[] c, double w, double h, double sx, double sy) {
        if (!ortho()) return new double[] {c[0], c[1], c[2]};
        double hh = orthoHalfHeight, hw = hh * w / h;
        double nx = (2 * sx / w - 1) * hw, ny = (1 - 2 * sy / h) * hh;
        return new double[] {c[0] + b.rx() * nx + b.ux() * ny, c[1] + b.ry() * nx + b.uy() * ny, c[2] + b.rz() * nx + b.uz() * ny};
    }

    /**
     * Maps cursor coordinates from window/screen space ({@code winW x winH}) into ImGui display/draw space
     * ({@code dispW x dispH}) so drawing and hit-testing always share the same coordinate space under DPI scaling.
     */
    public static double[] toDisplay(double sx, double sy, double winW, double winH, double dispW, double dispH) {
        if (winW <= 0 || winH <= 0 || dispW <= 0 || dispH <= 0) return new double[] {sx, sy};
        return new double[] {sx * (dispW / winW), sy * (dispH / winH)};
    }

    /**
     * The screen position of a world point as {x, y, depth}, or null when it is behind the camera.
     *
     * @param c the camera position (x, y, z)
     */
    public static double[] project(Basis b, double[] c, double fovDeg, double w, double h, double px, double py, double pz) {
        double vx = px - c[0], vy = py - c[1], vz = pz - c[2];
        double depth = vx * b.fx() + vy * b.fy() + vz * b.fz();
        if (ortho()) {                                                     // no perspective: nothing is behind the view
            double hh = orthoHalfHeight, hw = hh * w / h;
            double ox = (vx * b.rx() + vy * b.ry() + vz * b.rz()) / hw;
            double oy = (vx * b.ux() + vy * b.uy() + vz * b.uz()) / hh;
            return new double[] {(ox * 0.5 + 0.5) * w, (0.5 - oy * 0.5) * h, depth};
        }
        if (depth <= 0.05) return null;
        double tan = Math.tan(Math.toRadians(fovDeg) * 0.5), aspect = w / h;
        double x = (vx * b.rx() + vy * b.ry() + vz * b.rz()) / (depth * tan * aspect);
        double y = (vx * b.ux() + vy * b.uy() + vz * b.uz()) / (depth * tan);
        return new double[] {(x * 0.5 + 0.5) * w, (0.5 - y * 0.5) * h, depth};
    }
}
