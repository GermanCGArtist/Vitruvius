package dev.vitruvius.editor.mc;

import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.AssemblyNode;
import com.google.gson.JsonElement;
import java.util.UUID;
import dev.vitruvius.editor.io.AssemblyIo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Caches read-only linked parts until the source or its instance overrides change.
 * Unmodified instances share the default evaluation.
 */
public final class LasmCache {
    private static final LasmCache SHARED = new LasmCache();

    public static LasmCache shared() { return SHARED; }

    /** Cached evaluation metadata for a linked procedural assembly (annotations, counts, timing). */
    public record Metadata(
            int blockCount,
            int regionCount,
            long evalNanos,
            dev.vitruvius.editor.workbench.Annotations notes,
            dev.vitruvius.editor.core.Box bounds
    ) {}

    private record Key(Path file, UUID instance) {}
    private record Entry(Path base, long mtime, long size, Map<String, JsonElement> overrides, List<Node> parts, Metadata meta) {}
    private record FailedEntry(Path base, long mtime, long size, Map<String, JsonElement> overrides, String message) {}

    private final Map<Key, Entry> cache = new HashMap<>();
    private final Map<Key, FailedEntry> failures = new HashMap<>();
    private final Set<Path> reported = new HashSet<>();
    /** Why the last read of a file (or one instance of it) gave no parts. */
    private final Map<Key, String> problems = new HashMap<>();

    /** Why {@link #parts} returned null for this file and instance, or null. */
    public String problem(Path file, AssemblyNode instance) {
        String own = instance == null ? null : problems.get(new Key(file, instance.id()));
        return own != null ? own : problems.get(new Key(file, null));
    }

    /** Already-cached evaluation metadata for this file and instance, or null (never triggers evaluation). */
    public Metadata metadata(Path file, AssemblyNode instance) {
        if (file == null) return null;
        boolean hasOverrides = instance != null && !instance.paramOverrides().isEmpty();
        Entry e = cache.get(new Key(file, hasOverrides ? instance.id() : null));
        return e == null ? null : e.meta();
    }

    /** The parts of this .lasm, or null if it is missing or unreadable. */
    public List<Node> parts(Path file) {
        return parts(file, LinkPaths.ownerBase(file));
    }

    public List<Node> parts(Path file, Path base) {
        return parts(file, base, null);
    }

    public List<Node> parts(Path file, Path base, AssemblyNode instance) {
        Map<String, JsonElement> overrides = instance == null ? Map.of() : Map.copyOf(instance.paramOverrides());
        Key key = new Key(file, overrides.isEmpty() ? null : instance.id());
        long mtime, size;
        try {
            mtime = Files.getLastModifiedTime(file).toMillis();
            size = Files.size(file);
        } catch (IOException e) {
            cache.remove(key);
            failures.remove(key);
            report(file, "cannot read " + file + ": " + e.getMessage());
            return null;
        }
        Entry e = cache.get(key);
        if (e != null && e.base.equals(base) && e.mtime == mtime && e.size == size && e.overrides.equals(overrides)) return e.parts;
        FailedEntry f = failures.get(key);
        if (f != null && f.base.equals(base) && f.mtime == mtime && f.size == size && f.overrides.equals(overrides)) {
            return null;
        }
        try {
            var assembly = AssemblyIo.read(file);
            List<Node> parts;
            Metadata meta;
            if (assembly.graph == null) {
                parts = List.copyOf(assembly.nodes);
                meta = null;
            } else {
                var eval = dev.vitruvius.editor.workbench.SceneOutput.evaluate(file, base, assembly, overrides);
                parts = eval.parts();
                meta = new Metadata(eval.blockCount(), eval.regionCount(), eval.evalNanos(), eval.notes(), eval.bounds());
            }
            cache.put(key, new Entry(base, mtime, size, overrides, parts, meta));
            failures.remove(key);
            reported.remove(file);
            problems.remove(key);
            return parts;
        } catch (IOException | RuntimeException ex) {
            cache.remove(key);
            boolean blocked = ex instanceof dev.vitruvius.editor.workbench.SceneOutput.Blocked;
            String message = blocked ? ex.getMessage() : "file unreadable: " + ex.getMessage();
            failures.put(key, new FailedEntry(base, mtime, size, overrides, message));
            problems.put(key, message);
            report(file, (blocked ? "not placed, " : "cannot read ") + file + ": " + ex.getMessage());
            return null;
        }
    }

    public void invalidate(Path file) {
        if (file == null) return;
        cache.keySet().removeIf(k -> k.file().equals(file));
        failures.keySet().removeIf(k -> k.file().equals(file));
        problems.keySet().removeIf(k -> k.file().equals(file));
        reported.remove(file);
    }

    public void clear() {
        cache.clear();
        failures.clear();
        problems.clear();
        reported.clear();
    }

    private void report(Path file, String msg) {
        if (reported.add(file)) System.out.println("[Vitruvius] " + msg);
    }
}
