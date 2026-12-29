package dev.vitruvius.editor.mc;

import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.schematic.Schematic;
import dev.vitruvius.schematic.SchematicCache;
import dev.vitruvius.schematic.SchematicRegion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Enclosing size, sub-region boxes, and non-air block count for a schematic file
 * ({@code .litematic}, {@code .schem}, {@code .nbt}), cached with a 1-second mtime recheck.
 */
public final class SchematicInfo implements SizeSource {
    public record Region(String name, Box box) {}

    public static final class Info {
        private final Vec3i size;
        private final List<Region> regions;
        private final long blocks;

        private Info(Vec3i size, List<Region> regions, long blocks) {
            this.size = size;
            this.regions = regions;
            this.blocks = blocks;
        }

        public Vec3i size() {
            return size;
        }

        public List<Region> regions() {
            return regions;
        }

        public long blockCount() {
            return blocks;
        }
    }

    private record Entry(long mtime, Info info, long checkedAtMillis) {}

    private static final long RECHECK_MILLIS = 3000;
    private static final SchematicInfo SHARED = new SchematicInfo();

    public static SchematicInfo shared() {
        return SHARED;
    }

    private final Map<Path, Entry> cache = new java.util.concurrent.ConcurrentHashMap<>();

    public void invalidate(Path file) {
        if (file == null) return;
        cache.remove(file);
        cache.remove(file.toAbsolutePath().normalize());
    }

    public SchematicInfo() {}

    public Info of(Path file) {
        if (file == null) return null;
        long now = System.currentTimeMillis();
        Entry fast = cache.get(file);
        if (fast != null && now - fast.checkedAtMillis < RECHECK_MILLIS) return fast.info;

        Path f = file.toAbsolutePath().normalize();
        Entry e = cache.get(f);
        if (e != null && now - e.checkedAtMillis < RECHECK_MILLIS) {
            if (!file.equals(f)) cache.put(file, e);
            return e.info;
        }

        long mtime;
        try {
            if (!Files.isRegularFile(f)) {
                cache.remove(f);
                cache.remove(file);
                return null;
            }
            mtime = Files.getLastModifiedTime(f).toMillis();
        } catch (IOException ex) {
            cache.remove(f);
            cache.remove(file);
            return null;
        }

        if (e != null && e.mtime == mtime) {
            Entry refreshed = new Entry(e.mtime, e.info, now);
            cache.put(f, refreshed);
            if (!file.equals(f)) cache.put(file, refreshed);
            return e.info;
        }

        Schematic s = SchematicCache.shared().getOrNull(f);
        if (s == null) {
            cache.remove(f);
            cache.remove(file);
            return null;
        }
        Info info = new Info(new Vec3i(s.sizeX(), s.sizeY(), s.sizeZ()), regionsOf(s), s.totalBlocks());
        if (cache.size() > 4096) cache.clear();
        Entry added = new Entry(mtime, info, now);
        cache.put(f, added);
        if (!file.equals(f)) cache.put(file, added);
        return info;
    }

    @Override
    public Vec3i size(Path file) {
        Info i = of(file);
        return i == null ? null : i.size();
    }

    public void clear() {
        cache.clear();
    }

    public static List<Region> regionsOf(Schematic s) {
        if (s == null) return List.of();
        List<Region> out = new ArrayList<>();
        for (SchematicRegion r : s.regions().values()) {
            Vec3i lo = new Vec3i(r.posX(), r.posY(), r.posZ());
            Vec3i hi = new Vec3i(r.posX() + r.sizeX(), r.posY() + r.sizeY(), r.posZ() + r.sizeZ());
            out.add(new Region(r.name(), new Box(lo, hi)));
        }
        return out;
    }
}
