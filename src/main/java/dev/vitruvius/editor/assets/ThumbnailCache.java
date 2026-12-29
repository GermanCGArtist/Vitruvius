package dev.vitruvius.editor.assets;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.liskov.core.LitematicReader;
import dev.liskov.ui.host.LiskovUiHost;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.ref.SoftReference;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Thumbnails for the asset browser. A thumbnail is read from the cache ({@link ThumbFile}) or made on a background
 * thread (Liskov's {@link LitematicReader} samples the schematic, {@link ThumbnailRaster} draws it) and is uploaded as
 * an ImGui texture on the render thread when it is first drawn. At most {@link #MAX_TEXTURES} stay on the GPU; the
 * least recently drawn go first.
 */
public final class ThumbnailCache {
    private static final Logger LOG = LoggerFactory.getLogger("vitruvius-assets");
    public static final int SIZE = 128;
    private static final int MAX_TEXTURES = 320;
    private static final double YAW = Math.toRadians(225), PITCH = Math.toRadians(32);

    /** One schematic's thumbnail as far as it got. */
    public static final class Entry {
        final Path file;
        final String key;
        volatile ThumbFile.Info info;
        volatile SoftReference<ThumbFile.Thumb> thumbRef;
        volatile boolean loading;
        volatile boolean failed;
        volatile String failureReason;
        GpuTexture tex;
        GpuTextureView view;
        long texId;
        long lastDrawn;

        Entry(Path file, String key) {
            this.file = file;
            this.key = key;
        }

        public ThumbFile.Info info() {
            return info;
        }

        public boolean failed() {
            return failed;
        }

        public String failureReason() {
            return failureReason;
        }

        public boolean ready() {
            return info != null;
        }
    }

    private static final long KEY_TTL_NS = 2_000_000_000L;
    private record CachedKey(String key, long checkedNs) {}

    private final Path cacheDir;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final Map<Path, CachedKey> keyCache = new java.util.HashMap<>();
    private final ExecutorService pool = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "Vitruvius thumbnails");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    public ThumbnailCache(Path cacheDir) {
        this.cacheDir = cacheDir;
    }

    /** The entry of a file (made on first ask; the work starts in the background). Null when the file is gone. */
    public synchronized Entry get(Path file) {
        if (file == null) return null;
        long now = System.nanoTime();
        String key;
        CachedKey ck = keyCache.get(file);
        if (ck != null && (now - ck.checkedNs()) < KEY_TTL_NS) {
            key = ck.key();
        } else {
            try {
                key = ThumbFile.key(file);
            } catch (Exception e) {
                keyCache.remove(file);
                return null;
            }
            if (keyCache.size() > 4096) keyCache.clear();
            keyCache.put(file, new CachedKey(key, now));
        }
        Entry e = entries.get(key);
        if (e != null) return e;
        Entry n = new Entry(file, key);
        n.loading = true;
        pruneEntries();
        entries.put(key, n);
        pool.submit(() -> load(n));
        return n;
    }

    /**
     * The entry of a picture that is not a schematic file (an online result's image), made by {@code make} in the
     * background and kept for this game only (no cache file). It shares the texture budget with the schematics.
     */
    public synchronized Entry remote(String url, java.util.concurrent.Callable<ThumbFile.Thumb> make) {
        String key = "url:" + url;
        Entry e = entries.get(key);
        if (e != null) return e;
        Entry n = new Entry(null, key);
        n.loading = true;
        pruneEntries();
        entries.put(key, n);
        pool.submit(() -> {
            try {
                ThumbFile.Thumb t = make.call();
                if (t != null) {
                    n.info = t.info();
                    n.thumbRef = new SoftReference<>(t);
                } else {
                    n.failed = true;
                }
            } catch (Throwable ex) {
                LOG.debug("[vitruvius] no image for {}: {}", url, ex.toString());
                n.failed = true;
            } finally {
                n.loading = false;
            }
        });
        return n;
    }

    private void pruneEntries() {
        if (entries.size() > 2048) {
            entries.values().removeIf(en -> en.texId == 0 && !en.loading && (en.thumbRef == null || en.thumbRef.get() == null));
        }
    }

    /** Invalidates cached thumbnail and failure entries for a file so the next request reloads it. */
    public synchronized void invalidate(Path file) {
        if (file == null) return;
        keyCache.remove(file);
        entries.entrySet().removeIf(en -> file.equals(en.getValue().file) || en.getKey().startsWith("url:" + file + "#"));
    }

    private void load(Entry e) {
        try {
            Path cached = cacheDir.resolve(e.key + ".vthumb");
            ThumbFile.Thumb t = ThumbFile.read(cached);
            if (t == null) {
                try {
                    if (e.file.toString().toLowerCase(java.util.Locale.ROOT).endsWith(".lasm")) {
                        var res = dev.vitruvius.editor.workbench.AssetLibraryPanel.thumbnailResult(e.file);
                        if (!res.ok()) {
                            e.failureReason = res.reason();
                            e.failed = true;
                            return;
                        }
                        t = res.thumb();
                    } else {
                        t = make(e.file);
                    }
                    ThumbFile.write(cached, t);
                } catch (Throwable ex) {
                    LOG.debug("[vitruvius] no thumbnail for {}: {}", e.file, ex.toString());
                    e.failureReason = ex.getMessage();
                    e.failed = true;
                    return;
                }
            }
            e.failureReason = null;
            e.info = t.info();
            e.thumbRef = new SoftReference<>(t);
        } finally {
            e.loading = false;
        }
    }

    /** Reads and draws a schematic (background thread). */
    static ThumbFile.Thumb make(Path file) throws java.io.IOException {
        if (file.toString().toLowerCase(java.util.Locale.ROOT).endsWith(".lasm")) {
            var preview = dev.vitruvius.editor.workbench.AssetLibraryPanel.thumbnail(file);
            if (preview == null) throw new java.io.IOException("No assembly thumbnail");
            return preview;
        }
        LitematicReader.Summary s = LitematicReader.read(file);
        List<ThumbnailRaster.Cube> cubes = new ArrayList<>(s.voxels.size());
        for (LitematicReader.Voxel v : s.voxels) cubes.add(new ThumbnailRaster.Cube(v.x(), v.y(), v.z(), v.argbColor(), v.faceMask()));
        int[] px = ThumbnailRaster.render(cubes, s.gridX, s.gridY, s.gridZ, SIZE, SIZE, YAW, PITCH, 0);
        String name = s.name == null || s.name.isBlank() ? file.getFileName().toString() : s.name;
        ThumbFile.Info info = new ThumbFile.Info(name, s.author == null ? "" : s.author, s.description == null ? "" : s.description,
                s.sizeX, s.sizeY, s.sizeZ, s.totalBlocks);
        return new ThumbFile.Thumb(info, SIZE, SIZE, px);
    }

    /** The ImGui texture of a ready entry (uploaded now if needed; render thread), or 0. */
    public long texture(Entry e) {
        if (e == null) return 0;
        e.lastDrawn = System.nanoTime();
        if (e.texId != 0 && e.tex != null && !e.tex.isClosed()) return e.texId;
        ThumbFile.Thumb t = e.thumbRef == null ? null : e.thumbRef.get();
        if (t == null) {
            if (e.file != null && !e.failed && !e.loading) {
                e.loading = true;
                pool.submit(() -> load(e));
            }
            return 0;
        }
        try {
            GpuDevice dev = RenderSystem.getDevice();
            e.tex = dev.createTexture("Vitruvius thumbnail", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                    GpuFormat.RGBA8_UNORM, t.width(), t.height(), 1, 1);
            e.view = dev.createTextureView(e.tex);
            try (NativeImage img = new NativeImage(t.width(), t.height(), false)) {
                for (int y = 0; y < t.height(); y++) {
                    for (int x = 0; x < t.width(); x++) img.setPixelABGR(x, y, abgr(t.argb()[y * t.width() + x]));
                }
                CommandEncoder enc = dev.createCommandEncoder();
                enc.writeToTexture(e.tex, img);
                enc.submit();
            }
            e.texId = LiskovUiHost.registerTexture(e.view);
            evict();
            return e.texId;
        } catch (RuntimeException | LinkageError ex) {
            LOG.debug("[vitruvius] thumbnail upload failed: {}", ex.toString());
            e.failed = true;
            return 0;
        }
    }

    private synchronized void evict() {
        List<Entry> live = new ArrayList<>();
        for (Entry e : entries.values()) if (e.texId != 0) live.add(e);
        if (live.size() <= MAX_TEXTURES) return;
        live.sort((a, b) -> Long.compare(a.lastDrawn, b.lastDrawn));
        for (int i = 0; i < live.size() - MAX_TEXTURES; i++) release(live.get(i));
    }

    private static void release(Entry e) {
        if (e.texId != 0) LiskovUiHost.unregisterTexture(e.texId);
        e.texId = 0;
        if (e.view != null) e.view.close();
        if (e.tex != null) e.tex.close();
        e.view = null;
        e.tex = null;
    }

    /** Frees every texture (leaving the editor keeps the cache files). */
    public synchronized void dispose() {
        for (Entry e : entries.values()) release(e);
        keyCache.clear();
    }

    static int abgr(int argb) {
        int a = (argb >>> 24) & 0xFF, r = (argb >>> 16) & 0xFF, g = (argb >>> 8) & 0xFF, b = argb & 0xFF;
        return (a << 24) | (b << 16) | (g << 8) | r;
    }
}
