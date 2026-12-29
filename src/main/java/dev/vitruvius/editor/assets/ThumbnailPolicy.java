package dev.vitruvius.editor.assets;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;

/**
 * Shared thumbnail size, validation, and bounded-downsampling policy used by both writers
 * ({@code ProceduralAssets.save}, {@code WorkbenchWindow}, {@code PreviewRegenerator}) and
 * readers ({@code AssetLibraryPanel}, {@code ThumbnailCache}).
 */
public final class ThumbnailPolicy {
    private ThumbnailPolicy() {}

    /** Maximum width or height emitted/cached after optional downsampling. */
    public static final int TARGET_MAX_DIM = 384;
    /** Hard pre-decode dimension limit (allows legacy 400/512 and up to 1024 px before refusing). */
    public static final int MAX_INPUT_DIM = 1024;
    /** Hard file byte limit checked before opening ImageIO. */
    public static final int MAX_FILE_BYTES = 2_000_000;
    /** Hard total pixel count limit checked before decoding the raster. */
    public static final long MAX_INPUT_PIXELS = 1024L * 1024L;

    /** Result of attempting to load and validate a PNG thumbnail. */
    public record ReadResult(ThumbFile.Thumb thumb, String reason) {
        public boolean ok() { return thumb != null; }
        public static ReadResult failure(String reason) { return new ReadResult(null, reason); }
        public static ReadResult success(ThumbFile.Thumb thumb) { return new ReadResult(thumb, null); }
    }

    /** Reads, validates dimensions/bytes before decoding, and bounded-downsamples a PNG file. */
    public static ReadResult readPng(Path png) {
        return readPng(png, png == null ? "" : png.getFileName().toString());
    }

    public static ReadResult readPng(Path png, String displayName) {
        if (png == null || !Files.isRegularFile(png)) {
            return ReadResult.failure("Missing preview PNG");
        }
        try {
            long size = Files.size(png);
            if (size <= 0) return ReadResult.failure("Empty preview PNG (0 bytes)");
            if (size > MAX_FILE_BYTES) {
                return ReadResult.failure("Preview PNG too large (" + size + " bytes > " + MAX_FILE_BYTES + " bytes limit)");
            }
            try (ImageInputStream input = ImageIO.createImageInputStream(png.toFile())) {
                return decodeStream(input, displayName);
            }
        } catch (IOException | RuntimeException e) {
            return ReadResult.failure("Unreadable preview PNG: " + e.getMessage());
        }
    }

    /** Validates and optionally downsamples raw PNG bytes for writers so output satisfies reader policy. */
    public static byte[] normalizeForWrite(byte[] pngBytes) throws IOException {
        if (pngBytes == null || pngBytes.length == 0) throw new IOException("Empty preview PNG");
        if (pngBytes.length > MAX_FILE_BYTES) {
            throw new IOException("Preview PNG exceeds " + MAX_FILE_BYTES + " bytes");
        }
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(pngBytes))) {
            if (input == null) throw new IOException("Invalid PNG stream");
            Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName("png");
            if (!readers.hasNext()) throw new IOException("No PNG reader available");
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int w = reader.getWidth(0);
                int h = reader.getHeight(0);
                validateDimensions(w, h);
                if (w <= TARGET_MAX_DIM && h <= TARGET_MAX_DIM) return pngBytes;
                BufferedImage src = reader.read(0);
                BufferedImage scaled = downsample(src, w, h, TARGET_MAX_DIM);
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                if (!ImageIO.write(scaled, "png", out)) throw new IOException("Failed to encode downsampled PNG");
                byte[] res = out.toByteArray();
                if (res.length > MAX_FILE_BYTES) throw new IOException("Downsampled PNG still exceeds " + MAX_FILE_BYTES + " bytes");
                return res;
            } finally {
                reader.dispose();
            }
        }
    }

    private static ReadResult decodeStream(ImageInputStream input, String displayName) {
        if (input == null) return ReadResult.failure("Corrupt preview PNG (cannot open stream)");
        Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName("png");
        if (!readers.hasNext()) return ReadResult.failure("No PNG decoder available");
        ImageReader reader = readers.next();
        try {
            reader.setInput(input, true, true);
            int w = reader.getWidth(0);
            int h = reader.getHeight(0);
            String dimErr = checkDimensions(w, h);
            if (dimErr != null) return ReadResult.failure(dimErr);
            BufferedImage image = reader.read(0);
            if (image == null) return ReadResult.failure("Corrupt preview PNG (decoded null image)");
            if (w > TARGET_MAX_DIM || h > TARGET_MAX_DIM) {
                image = downsample(image, w, h, TARGET_MAX_DIM);
                w = image.getWidth();
                h = image.getHeight();
            }
            int[] pixels = image.getRGB(0, 0, w, h, null, 0, w);
            return ReadResult.success(new ThumbFile.Thumb(new ThumbFile.Info(displayName, "", "", 0, 0, 0, 0), w, h, pixels));
        } catch (IOException | RuntimeException e) {
            return ReadResult.failure("Corrupt preview PNG: " + e.getMessage());
        } finally {
            reader.dispose();
        }
    }

    private static String checkDimensions(int w, int h) {
        if (w < 1 || h < 1) return "Invalid PNG dimensions (" + w + "×" + h + ")";
        if (w > MAX_INPUT_DIM || h > MAX_INPUT_DIM) {
            return "PNG dimensions " + w + "×" + h + " exceed hard limit " + MAX_INPUT_DIM + "×" + MAX_INPUT_DIM;
        }
        if ((long) w * h > MAX_INPUT_PIXELS) {
            return "PNG pixel count " + ((long) w * h) + " exceeds limit " + MAX_INPUT_PIXELS;
        }
        return null;
    }

    private static void validateDimensions(int w, int h) throws IOException {
        String err = checkDimensions(w, h);
        if (err != null) throw new IOException(err);
    }

    private static BufferedImage downsample(BufferedImage src, int w, int h, int maxDim) {
        double scale = Math.min((double) maxDim / w, (double) maxDim / h);
        int nw = Math.max(1, (int) Math.round(w * scale));
        int nh = Math.max(1, (int) Math.round(h * scale));
        BufferedImage dst = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = dst.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.drawImage(src, 0, 0, nw, nh, null);
        g.dispose();
        return dst;
    }
}
