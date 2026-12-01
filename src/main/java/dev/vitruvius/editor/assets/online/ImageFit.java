package dev.vitruvius.editor.assets.online;

/** Scales an image into a square, keeping its aspect (letterboxed, transparent), by averaging source pixels. Pure. */
public final class ImageFit {
    private ImageFit() {}

    /** {@code src} is {@code w * h} ARGB; returns {@code size * size} ARGB. */
    public static int[] fit(int[] src, int w, int h, int size) {
        int[] out = new int[size * size];
        if (w <= 0 || h <= 0) return out;
        double scale = Math.min((double) size / w, (double) size / h);
        int dw = Math.max(1, (int) Math.round(w * scale)), dh = Math.max(1, (int) Math.round(h * scale));
        int ox = (size - dw) / 2, oy = (size - dh) / 2;
        for (int y = 0; y < dh; y++) {
            int sy0 = (int) (y / scale), sy1 = Math.max(sy0 + 1, Math.min(h, (int) ((y + 1) / scale)));
            for (int x = 0; x < dw; x++) {
                int sx0 = (int) (x / scale), sx1 = Math.max(sx0 + 1, Math.min(w, (int) ((x + 1) / scale)));
                long a = 0, r = 0, g = 0, b = 0, n = 0;
                for (int yy = sy0; yy < sy1 && yy < h; yy++) {
                    for (int xx = sx0; xx < sx1 && xx < w; xx++) {
                        int p = src[yy * w + xx];
                        a += p >>> 24;
                        r += (p >>> 16) & 0xFF;
                        g += (p >>> 8) & 0xFF;
                        b += p & 0xFF;
                        n++;
                    }
                }
                if (n == 0) continue;
                out[(oy + y) * size + ox + x] = (int) (a / n) << 24 | (int) (r / n) << 16 | (int) (g / n) << 8 | (int) (b / n);
            }
        }
        return out;
    }
}
