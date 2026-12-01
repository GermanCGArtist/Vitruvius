package dev.vitruvius.editor.assets;

import java.util.List;

/**
 * Draws a schematic as shaded block cubes into an ARGB image, without Minecraft or GPU types, so thumbnails are made on
 * a background thread and unit-tested. The view is orthographic from {@code yaw} (around Y) and {@code pitch} (down),
 * fitted so the whole grid fills the image; every visible face is two triangles in a depth buffer, lit by a fixed
 * light (tops brightest), with a thin darker edge so single blocks stay readable.
 */
public final class ThumbnailRaster {
    private ThumbnailRaster() {}

    /** One cube in grid cells: its colour and which faces can be seen (bits as LitematicReader: +X -X +Y -Y +Z -Z). */
    public record Cube(int x, int y, int z, int argb, int faces) {}

    public static final int FACE_POS_X = 1, FACE_NEG_X = 2, FACE_POS_Y = 4, FACE_NEG_Y = 8, FACE_POS_Z = 16, FACE_NEG_Z = 32;

    /**
     * @param gx gy gz the grid size in cells (the cubes lie inside it)
     * @param bg the background colour (ARGB); 0 for transparent
     * @return {@code w * h} ARGB pixels, row by row from the top
     */
    public static int[] render(List<Cube> cubes, int gx, int gy, int gz, int w, int h, double yaw, double pitch, int bg) {
        int[] color = new int[w * h];
        float[] depth = new float[w * h];
        java.util.Arrays.fill(color, bg);
        java.util.Arrays.fill(depth, Float.NEGATIVE_INFINITY);
        if (cubes.isEmpty() || gx <= 0 || gy <= 0 || gz <= 0) return color;

        double cy = Math.cos(yaw), sy = Math.sin(yaw), cp = Math.cos(pitch), sp = Math.sin(pitch);
        // view basis: right (rx, 0, rz), up and towards-viewer from yaw/pitch; the camera looks down at pitch
        double rx = cy, rz = -sy;
        double ux = -sy * sp, uy = cp, uz = -cy * sp;
        double fx = sy * cp, fy = sp, fz = cy * cp;                   // towards the viewer (bigger = nearer)
        // fit the grid's 8 corners
        double minU = Double.MAX_VALUE, maxU = -Double.MAX_VALUE, minV = Double.MAX_VALUE, maxV = -Double.MAX_VALUE;
        for (int i = 0; i < 8; i++) {
            double x = (i & 1) == 0 ? 0 : gx, y = (i & 2) == 0 ? 0 : gy, z = (i & 4) == 0 ? 0 : gz;
            double u = x * rx + z * rz, v = x * ux + y * uy + z * uz;
            minU = Math.min(minU, u);
            maxU = Math.max(maxU, u);
            minV = Math.min(minV, v);
            maxV = Math.max(maxV, v);
        }
        double margin = 0.06;
        double scale = Math.min(w * (1 - 2 * margin) / Math.max(1e-6, maxU - minU), h * (1 - 2 * margin) / Math.max(1e-6, maxV - minV));
        double offU = (w - (maxU - minU) * scale) * 0.5 - minU * scale, offV = (h - (maxV - minV) * scale) * 0.5 + maxV * scale;
        Proj p = new Proj(rx, rz, ux, uy, uz, fx, fy, fz, scale, offU, offV);

        // faces that point away from the viewer are never drawn
        boolean seePX = fx > 0, seeNX = fx < 0, seePY = fy > 0, seeNY = fy < 0, seePZ = fz > 0, seeNZ = fz < 0;
        for (Cube c : cubes) {
            int x = c.x(), y = c.y(), z = c.z(), f = c.faces();
            if (seePY && (f & FACE_POS_Y) != 0) quad(color, depth, w, h, p, shade(c.argb(), 1.0f), x, y + 1, z, x + 1, y + 1, z, x + 1, y + 1, z + 1, x, y + 1, z + 1);
            if (seeNY && (f & FACE_NEG_Y) != 0) quad(color, depth, w, h, p, shade(c.argb(), 0.45f), x, y, z, x + 1, y, z, x + 1, y, z + 1, x, y, z + 1);
            if (seePX && (f & FACE_POS_X) != 0) quad(color, depth, w, h, p, shade(c.argb(), 0.78f), x + 1, y, z, x + 1, y + 1, z, x + 1, y + 1, z + 1, x + 1, y, z + 1);
            if (seeNX && (f & FACE_NEG_X) != 0) quad(color, depth, w, h, p, shade(c.argb(), 0.62f), x, y, z, x, y + 1, z, x, y + 1, z + 1, x, y, z + 1);
            if (seePZ && (f & FACE_POS_Z) != 0) quad(color, depth, w, h, p, shade(c.argb(), 0.66f), x, y, z + 1, x + 1, y, z + 1, x + 1, y + 1, z + 1, x, y + 1, z + 1);
            if (seeNZ && (f & FACE_NEG_Z) != 0) quad(color, depth, w, h, p, shade(c.argb(), 0.84f), x, y, z, x + 1, y, z, x + 1, y + 1, z, x, y + 1, z);
        }
        return color;
    }

    private record Proj(double rx, double rz, double ux, double uy, double uz, double fx, double fy, double fz, double scale, double offU, double offV) {
        float sx(double x, double z) {
            return (float) (offU + (x * rx + z * rz) * scale);
        }

        float sy(double x, double y, double z) {
            return (float) (offV - (x * ux + y * uy + z * uz) * scale);
        }

        float d(double x, double y, double z) {
            return (float) (x * fx + y * fy + z * fz);
        }
    }

    private static void quad(int[] color, float[] depth, int w, int h, Proj p, int argb,
                             double ax, double ay, double az, double bx, double by, double bz,
                             double cx, double cy, double cz, double dx, double dy, double dz) {
        float x0 = p.sx(ax, az), y0 = p.sy(ax, ay, az), z0 = p.d(ax, ay, az);
        float x1 = p.sx(bx, bz), y1 = p.sy(bx, by, bz), z1 = p.d(bx, by, bz);
        float x2 = p.sx(cx, cz), y2 = p.sy(cx, cy, cz), z2 = p.d(cx, cy, cz);
        float x3 = p.sx(dx, dz), y3 = p.sy(dx, dy, dz), z3 = p.d(dx, dy, dz);
        int edge = shade(argb, 0.8f);
        tri(color, depth, w, h, x0, y0, z0, x1, y1, z1, x2, y2, z2, argb, edge);
        tri(color, depth, w, h, x0, y0, z0, x2, y2, z2, x3, y3, z3, argb, edge);
    }

    private static void tri(int[] color, float[] depth, int w, int h, float ax, float ay, float az, float bx, float by, float bz,
                            float cx, float cy, float cz, int argb, int edge) {
        int minX = Math.max(0, (int) Math.floor(Math.min(ax, Math.min(bx, cx))));
        int maxX = Math.min(w - 1, (int) Math.ceil(Math.max(ax, Math.max(bx, cx))));
        int minY = Math.max(0, (int) Math.floor(Math.min(ay, Math.min(by, cy))));
        int maxY = Math.min(h - 1, (int) Math.ceil(Math.max(ay, Math.max(by, cy))));
        if (minX > maxX || minY > maxY) return;
        float area = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax);
        if (Math.abs(area) < 1e-4f) return;
        float inv = 1f / area;
        for (int py = minY; py <= maxY; py++) {
            float fy = py + 0.5f;
            for (int px = minX; px <= maxX; px++) {
                float fx = px + 0.5f;
                float w0 = ((bx - fx) * (cy - fy) - (by - fy) * (cx - fx)) * inv;
                float w1 = ((cx - fx) * (ay - fy) - (cy - fy) * (ax - fx)) * inv;
                float w2 = 1f - w0 - w1;
                if (w0 < -1e-3f || w1 < -1e-3f || w2 < -1e-3f) continue;
                float d = w0 * az + w1 * bz + w2 * cz;
                int i = py * w + px;
                if (d < depth[i]) continue;
                depth[i] = d;
                // near an outer edge of the quad (w0 is the edge b-c, w1 c-a): a darker line
                boolean nearEdge = Math.min(w0, w1) < 0.06f;
                color[i] = nearEdge ? edge : argb;
            }
        }
    }

    static int shade(int argb, float f) {
        int r = Math.min(255, Math.round(((argb >>> 16) & 0xFF) * f));
        int g = Math.min(255, Math.round(((argb >>> 8) & 0xFF) * f));
        int b = Math.min(255, Math.round((argb & 0xFF) * f));
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /** Whether any pixel differs from the background (a thumbnail that shows something). */
    public static boolean anyDrawn(int[] px, int bg) {
        for (int v : px) if (v != bg) return true;
        return false;
    }
}
