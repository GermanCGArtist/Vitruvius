package dev.vitruvius.editor.mc;

import dev.vitruvius.editor.core.Node;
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
 * Reads {@code .lasm} files for linked assemblies and keeps the parts until the file changes (by modification time).
 * The parts are shared by every instance that links the file, so they are read only; instances tell their
 * placements apart by an instance-scoped id (see the reconciler). A file that cannot be read gives null, and is
 * reported once until it changes.
 */
public final class LasmCache {
    private record Entry(Path base,long mtime, long size, List<Node> parts) {}

    private final Map<Path, Entry> cache = new HashMap<>();
    private final Set<Path> reported = new HashSet<>();

    /** The parts of this .lasm, or null if it is missing or unreadable. */
    public List<Node> parts(Path file) {
        return parts(file, LinkPaths.ownerBase(file));
    }

    public List<Node> parts(Path file, Path base) {
        long mtime, size;
        try {
            mtime = Files.getLastModifiedTime(file).toMillis();
            size = Files.size(file);
        } catch (IOException e) {
            cache.remove(file);
            report(file, "cannot read " + file + ": " + e.getMessage());
            return null;
        }
        Entry e = cache.get(file);
        if (e != null && e.base.equals(base) && e.mtime == mtime && e.size == size) return e.parts;
        try {
            var assembly = AssemblyIo.read(file);
            List<Node> parts = assembly.graph == null ? List.copyOf(assembly.nodes)
                    : dev.vitruvius.editor.workbench.SceneOutput.parts(file, base, assembly);
            cache.put(file, new Entry(base,mtime, size, parts));
            reported.remove(file);
            return parts;
        } catch (IOException | RuntimeException ex) {
            cache.remove(file);
            report(file, "cannot read " + file + ": " + ex.getMessage());
            return null;
        }
    }

    public void clear() {
        cache.clear();
        reported.clear();
    }

    private void report(Path file, String msg) {
        if (reported.add(file)) System.out.println("[Vitruvius] " + msg);
    }
}
