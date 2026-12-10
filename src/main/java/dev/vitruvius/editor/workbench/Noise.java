package dev.vitruvius.editor.workbench;

import java.util.Locale;

/**
 * Seeded coherent noise for the Noise node: Perlin, simplex, value, Voronoi distance, Voronoi cells and white noise,
 * layered as fractal (fBm) octaves. Every kind is a pure hash of position and seed (no tables), so a field is cheap
 * to make and the same seed always gives the same pattern. Results are 0 to 1.
 */
public final class Noise {
    private Noise() {}

    public enum Kind {
        PERLIN("Perlin", "Smooth rolling blobs: terrain, moss and dirt patches."),
        SIMPLEX("Simplex", "Like Perlin with fewer grid-aligned artifacts."),
        VALUE("Value", "Softer, blockier blobs from random values on a grid."),
        VORONOI("Voronoi distance", "Distance to the nearest random cell point: cracks, scales, cobble."),
        CELLS("Voronoi cells", "One flat random value per cell: patchwork, stone variants per area. Octaves and ridged do not apply."),
        WHITE("White", "An independent random value per cell of Scale blocks: speckles and dithering. Octaves and ridged do not apply.");

        public final String label, hint;
        Kind(String label, String hint) { this.label = label; this.hint = hint; }
        @Override public String toString() { return label.toLowerCase(Locale.ROOT); }
    }

    /** Settings of one Noise node, after its wires and references were read. */
    public record Settings(Kind kind, double scale, Vec3d offset, int seed, int octaves, double roughness,
                           boolean flat, boolean ridged) {
        public static final int MAX_OCTAVES = 8;
        public Settings {
            if (kind == null) kind = Kind.PERLIN;
            if (offset == null) offset = Vec3d.ZERO;
            if (!Double.isFinite(scale) || scale < 0.25) scale = 0.25;
            octaves = Math.clamp(octaves, 1, MAX_OCTAVES);
            if (!Double.isFinite(roughness)) roughness = 0.5;
            roughness = Math.clamp(roughness, 0.0, 1.0);
        }
    }

    public static Field field(Settings s) {
        double inv = 1 / s.scale();
        double ox = s.offset().x(), oy = s.offset().y(), oz = s.offset().z();
        return (x, y, z) -> {
            double px = (x + 0.5 + ox) * inv, py = ((s.flat() ? 0 : y) + 0.5 + oy) * inv, pz = (z + 0.5 + oz) * inv;
            return sample(s, px, py, pz);
        };
    }

    /** Fractal sum of octaves at a point in noise space, mapped to 0..1. */
    static double sample(Settings s, double x, double y, double z) {
        if (s.kind() == Kind.WHITE) return unit(hash((int) Math.floor(x), s.flat() ? 0 : (int) Math.floor(y), (int) Math.floor(z), s.seed()));
        if (s.kind() == Kind.CELLS)                                         // layered cells only blur the patchwork
            return Math.clamp(voronoi(x, y, z, s.seed(), s.flat(), true), 0.0, 1.0);
        double total = 0, norm = 0, amp = 1, freq = 1;
        for (int o = 0; o < s.octaves(); o++) {
            int seed = s.seed() + o * 1013;
            double n = signed(s.kind(), x * freq + o * 19.19, y * freq + o * 7.31, z * freq + o * 13.7, seed, s.flat());
            if (s.ridged()) n = 1 - 2 * Math.abs(n);                       // sharp crests where the noise crosses zero
            total += amp * n;
            norm += amp;
            amp *= s.roughness();
            freq *= 2;
            if (amp < 1e-4) break;
        }
        double v = norm == 0 ? 0 : total / norm;
        return Math.clamp(0.5 + 0.5 * v, 0.0, 1.0);
    }

    /** One octave of a kind, roughly -1..1. */
    private static double signed(Kind kind, double x, double y, double z, int seed, boolean flat) {
        return switch (kind) {
            case PERLIN -> Math.clamp(perlin(x, y, z, seed) * 1.35, -1.0, 1.0);
            case SIMPLEX -> simplex(x, y, z, seed);
            case VALUE -> value(x, y, z, seed) * 2 - 1;
            case VORONOI -> Math.min(1.0, voronoi(x, y, z, seed, flat, false)) * 2 - 1;
            case CELLS -> voronoi(x, y, z, seed, flat, true) * 2 - 1;
            case WHITE -> unit(hash((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z), seed)) * 2 - 1;
        };
    }

    // ------------------------------------------------------------------ primitives

    static int hash(int x, int y, int z, int seed) {
        long h = x * 0x9E3779B97F4A7C15L + y * 0xC2B2AE3D27D4EB4FL + z * 0x165667B19E3779F9L + seed * 0xD6E8FEB86659FD93L;
        h ^= h >>> 32; h *= 0xD6E8FEB86659FD93L;
        h ^= h >>> 32; h *= 0xD6E8FEB86659FD93L;
        h ^= h >>> 32;
        return (int) h;
    }
    /** A hash as 0 (included) to 1 (excluded). */
    static double unit(int hash) { return (hash >>> 8) / 16777216.0; }

    private static double fade(double t) { return t * t * t * (t * (t * 6 - 15) + 10); }
    private static double lerp(double t, double a, double b) { return a + t * (b - a); }
    /** Perlin's twelve cube-edge gradients (and four repeats), dotted with the offset. */
    private static double grad(int hash, double x, double y, double z) {
        int h = hash & 15;
        double u = h < 8 ? x : y, v = h < 4 ? y : h == 12 || h == 14 ? x : z;
        return ((h & 1) == 0 ? u : -u) + ((h & 2) == 0 ? v : -v);
    }

    static double perlin(double x, double y, double z, int seed) {
        int X = (int) Math.floor(x), Y = (int) Math.floor(y), Z = (int) Math.floor(z);
        x -= X; y -= Y; z -= Z;
        double u = fade(x), v = fade(y), w = fade(z);
        return lerp(w,
                lerp(v, lerp(u, grad(hash(X, Y, Z, seed), x, y, z), grad(hash(X + 1, Y, Z, seed), x - 1, y, z)),
                        lerp(u, grad(hash(X, Y + 1, Z, seed), x, y - 1, z), grad(hash(X + 1, Y + 1, Z, seed), x - 1, y - 1, z))),
                lerp(v, lerp(u, grad(hash(X, Y, Z + 1, seed), x, y, z - 1), grad(hash(X + 1, Y, Z + 1, seed), x - 1, y, z - 1)),
                        lerp(u, grad(hash(X, Y + 1, Z + 1, seed), x, y - 1, z - 1), grad(hash(X + 1, Y + 1, Z + 1, seed), x - 1, y - 1, z - 1))));
    }

    static double value(double x, double y, double z, int seed) {
        int X = (int) Math.floor(x), Y = (int) Math.floor(y), Z = (int) Math.floor(z);
        double u = fade(x - X), v = fade(y - Y), w = fade(z - Z);
        return lerp(w,
                lerp(v, lerp(u, unit(hash(X, Y, Z, seed)), unit(hash(X + 1, Y, Z, seed))),
                        lerp(u, unit(hash(X, Y + 1, Z, seed)), unit(hash(X + 1, Y + 1, Z, seed)))),
                lerp(v, lerp(u, unit(hash(X, Y, Z + 1, seed)), unit(hash(X + 1, Y, Z + 1, seed))),
                        lerp(u, unit(hash(X, Y + 1, Z + 1, seed)), unit(hash(X + 1, Y + 1, Z + 1, seed)))));
    }

    private static final double F3 = 1.0 / 3, G3 = 1.0 / 6;

    /** Gustavson's 3D simplex noise with hashed gradients, about -1..1. */
    static double simplex(double x, double y, double z, int seed) {
        double s = (x + y + z) * F3;
        int i = (int) Math.floor(x + s), j = (int) Math.floor(y + s), k = (int) Math.floor(z + s);
        double t = (i + j + k) * G3;
        double x0 = x - (i - t), y0 = y - (j - t), z0 = z - (k - t);
        int i1, j1, k1, i2, j2, k2;
        if (x0 >= y0) {
            if (y0 >= z0) { i1 = 1; j1 = 0; k1 = 0; i2 = 1; j2 = 1; k2 = 0; }
            else if (x0 >= z0) { i1 = 1; j1 = 0; k1 = 0; i2 = 1; j2 = 0; k2 = 1; }
            else { i1 = 0; j1 = 0; k1 = 1; i2 = 1; j2 = 0; k2 = 1; }
        } else {
            if (y0 < z0) { i1 = 0; j1 = 0; k1 = 1; i2 = 0; j2 = 1; k2 = 1; }
            else if (x0 < z0) { i1 = 0; j1 = 1; k1 = 0; i2 = 0; j2 = 1; k2 = 1; }
            else { i1 = 0; j1 = 1; k1 = 0; i2 = 1; j2 = 1; k2 = 0; }
        }
        double x1 = x0 - i1 + G3, y1 = y0 - j1 + G3, z1 = z0 - k1 + G3;
        double x2 = x0 - i2 + 2 * G3, y2 = y0 - j2 + 2 * G3, z2 = z0 - k2 + 2 * G3;
        double x3 = x0 - 1 + 3 * G3, y3 = y0 - 1 + 3 * G3, z3 = z0 - 1 + 3 * G3;
        double n = corner(hash(i, j, k, seed), x0, y0, z0)
                + corner(hash(i + i1, j + j1, k + k1, seed), x1, y1, z1)
                + corner(hash(i + i2, j + j2, k + k2, seed), x2, y2, z2)
                + corner(hash(i + 1, j + 1, k + 1, seed), x3, y3, z3);
        return Math.clamp(32 * n, -1.0, 1.0);
    }
    private static double corner(int hash, double x, double y, double z) {
        double t = 0.6 - x * x - y * y - z * z;
        if (t < 0) return 0;
        t *= t;
        return t * t * grad(hash, x, y, z);
    }

    /**
     * Worley noise: the distance to the nearest jittered cell point (about 0..1), or with {@code cells} that
     * point's own random value. Flat noise keeps the points on the sampled plane.
     */
    static double voronoi(double x, double y, double z, int seed, boolean flat, boolean cells) {
        int X = (int) Math.floor(x), Y = (int) Math.floor(y), Z = (int) Math.floor(z);
        double best = Double.MAX_VALUE;
        int bestHash = 0;
        int yr = flat ? 0 : 1;
        for (int dz = -1; dz <= 1; dz++)
            for (int dy = -yr; dy <= yr; dy++)
                for (int dx = -1; dx <= 1; dx++) {
                    int cx = X + dx, cy = Y + dy, cz = Z + dz;
                    int h = hash(cx, cy, cz, seed);
                    double fx = cx + unit(h) - x;
                    double fy = flat ? 0 : cy + unit(hash(cx, cy, cz, seed ^ 0x5bd1e995)) - y;
                    double fz = cz + unit(hash(cx, cy, cz, seed + 0x68e31da4)) - z;
                    double d = fx * fx + fy * fy + fz * fz;
                    if (d < best) { best = d; bestHash = h; }
                }
        return cells ? unit(Integer.rotateLeft(bestHash, 13) * 0x2545F491) : Math.sqrt(best);
    }
}
