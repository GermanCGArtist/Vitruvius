package dev.vitruvius.schematic;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe, mtime-aware cache of parsed {@link Schematic} objects so repeated reads of unchanged
 * schematic files do not re-parse NBT from disk.
 */
public final class SchematicCache {
    private static final SchematicCache SHARED = new SchematicCache();

    private record Entry(long mtimeMillis, long size, Schematic schematic) {}

    private final Map<Path, Entry> entries = new ConcurrentHashMap<>();

    public static SchematicCache shared() {
        return SHARED;
    }

    public Schematic get(Path path) throws IOException {
        if (path == null) throw new IOException("Path is null");
        Path norm = path.toAbsolutePath().normalize();
        long mtime = Files.getLastModifiedTime(norm).toMillis();
        long size = Files.size(norm);
        Entry existing = entries.get(norm);
        if (existing != null && existing.mtimeMillis == mtime && existing.size == size) {
            return existing.schematic;
        }
        Schematic loaded = SchematicIo.read(norm);
        entries.put(norm, new Entry(mtime, size, loaded));
        return loaded;
    }

    /** Returns the cached schematic if already parsed and up to date, without reading from disk. */
    public Schematic getIfCached(Path path) {
        if (path == null) return null;
        Path norm = path.toAbsolutePath().normalize();
        Entry existing = entries.get(norm);
        if (existing == null) return null;
        try {
            if (existing.mtimeMillis == Files.getLastModifiedTime(norm).toMillis()
                    && existing.size == Files.size(norm)) {
                return existing.schematic;
            }
        } catch (IOException ignored) {
        }
        return null;
    }

    public Schematic getOrNull(Path path) {
        if (path == null || !Files.isRegularFile(path)) return null;
        try {
            return get(path);
        } catch (IOException e) {
            return null;
        }
    }

    /** Reuse the in-memory output of a successful assembly write. */
    public void rememberWritten(Path path, Schematic schematic) throws IOException {
        var file = path.toAbsolutePath().normalize();
        entries.put(file,new Entry(Files.getLastModifiedTime(file).toMillis(),Files.size(file),schematic));
    }

    public void invalidate(Path path) {
        if (path != null) {
            entries.remove(path.toAbsolutePath().normalize());
        }
    }

    public void clear() {
        entries.clear();
    }
}
