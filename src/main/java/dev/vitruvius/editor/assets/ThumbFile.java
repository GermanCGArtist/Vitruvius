package dev.vitruvius.editor.assets;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * One cached thumbnail: the facts the asset browser shows on hover and the pixels, gzip-compressed in a small file of
 * our own (no image library needed off the render thread). The name of the file is a hash of the schematic's path,
 * size and modification time, so an edited schematic gets a new thumbnail by itself.
 */
public final class ThumbFile {
    private ThumbFile() {}

    private static final int MAGIC = 0x56544855;   // "VTHU"
    private static final int VERSION = 1;

    /** What the browser shows about a schematic. */
    public record Info(String name, String author, String description, int sizeX, int sizeY, int sizeZ, int blocks) {
        public String sizeText() {
            return sizeX + " x " + sizeY + " x " + sizeZ;
        }
    }

    public record Thumb(Info info, int width, int height, int[] argb) {}

    /** The cache key of a schematic or assembly file as it is now. */
    public static String key(Path file) throws IOException {
        long size = Files.size(file), mtime = Files.getLastModifiedTime(file).toMillis();
        String base = file.toAbsolutePath().normalize().toString();
        String lower = base.toLowerCase(java.util.Locale.ROOT);
        if (lower.endsWith(".lasm")) {
            String name = file.getFileName().toString();
            Path primary = file.resolveSibling(name.substring(0, name.length() - 5) + ".png");
            Path shared = file.resolveSibling("preview.png");
            String pSig = fileSig(primary);
            String sSig = fileSig(shared);
            int siblings = dev.vitruvius.editor.workbench.AssetLibraryPanel.countLasmSiblings(file.getParent());
            return key(base + "|p=" + pSig + "|s=" + sSig + "|sib=" + (siblings > 1 ? 2 : siblings), size, mtime);
        }
        return key(base, size, mtime);
    }

    private static String fileSig(Path p) {
        if (p == null || !Files.isRegularFile(p)) return "-";
        try {
            return Files.size(p) + "@" + Files.getLastModifiedTime(p).toMillis();
        } catch (IOException e) {
            return "err";
        }
    }

    static String key(String path, long size, long mtime) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            md.update((path.toLowerCase(java.util.Locale.ROOT) + "|" + size + "|" + mtime).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(md.digest()).substring(0, 24);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static void write(Path file, Thumb t) throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try (OutputStream raw = Files.newOutputStream(tmp); DataOutputStream out = new DataOutputStream(new GZIPOutputStream(raw))) {
            out.writeInt(MAGIC);
            out.writeInt(VERSION);
            Info i = t.info();
            out.writeUTF(i.name());
            out.writeUTF(i.author());
            out.writeUTF(i.description().length() > 4000 ? i.description().substring(0, 4000) : i.description());
            out.writeInt(i.sizeX());
            out.writeInt(i.sizeY());
            out.writeInt(i.sizeZ());
            out.writeInt(i.blocks());
            out.writeInt(t.width());
            out.writeInt(t.height());
            for (int v : t.argb()) out.writeInt(v);
        }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /** The cached thumbnail, or null when it is missing or not readable (it is made again then). */
    public static Thumb read(Path file) {
        if (!Files.isRegularFile(file)) return null;
        try (InputStream raw = Files.newInputStream(file); DataInputStream in = new DataInputStream(new GZIPInputStream(raw))) {
            if (in.readInt() != MAGIC || in.readInt() != VERSION) return null;
            Info i = new Info(in.readUTF(), in.readUTF(), in.readUTF(), in.readInt(), in.readInt(), in.readInt(), in.readInt());
            int w = in.readInt(), h = in.readInt();
            if (w <= 0 || h <= 0 || w > 1024 || h > 1024) return null;
            int[] px = new int[w * h];
            for (int k = 0; k < px.length; k++) px[k] = in.readInt();
            return new Thumb(i, w, h, px);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
