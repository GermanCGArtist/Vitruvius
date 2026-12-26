package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.workbench.AssemblyGraph.Node;
import dev.vitruvius.editor.workbench.AssemblyGraph.Op;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Pure helper for loading {@code .vgs} GraphScript files into validated {@link AssemblyGraph} documents
 * and atomically replacing an open graph level in a single undoable step.
 */
public final class VgsReload {
    private VgsReload() {}

    /** Result of loading a {@code .vgs} script into a fresh graph. */
    public record Loaded(AssemblyGraph graph, GraphScript.Outcome outcome) {}

    public static boolean isVgs(Path path) {
        if (path == null || path.getFileName() == null) return false;
        return path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".vgs");
    }

    public static boolean isLasm(Path path) {
        if (path == null || path.getFileName() == null) return false;
        return path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".lasm");
    }

    public static boolean isAssemblyFile(Path path) {
        return isLasm(path) || isVgs(path);
    }

    public static String stripExtension(String filename) {
        if (filename == null || filename.isBlank()) return "Assembly";
        String lower = filename.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".lasm")) return filename.substring(0, filename.length() - 5);
        if (lower.endsWith(".vgs")) return filename.substring(0, filename.length() - 4);
        return filename;
    }

    /** Reads {@code file} as UTF-8 GraphScript and builds a laid-out, validated graph. */
    public static Loaded load(Path file) throws IOException {
        Objects.requireNonNull(file, "file");
        return fromScript(Files.readString(file, StandardCharsets.UTF_8));
    }

    /** Executes {@code script} on a fresh graph, arranges all levels, and validates the result. */
    public static Loaded fromScript(String script) {
        Objects.requireNonNull(script, "script");
        AssemblyGraph graph = new AssemblyGraph();
        graph.output = graph.add(Op.OUTPUT, "Assembly Output").id;
        GraphScript.Outcome outcome = GraphScript.run(graph, script);
        GraphEdits.arrangeAll(graph);
        graph.validate();
        return new Loaded(graph, outcome);
    }

    /**
     * Builds a replacement graph from {@code script} in a scratch graph and, only once valid, replaces
     * {@code level}'s nodes, boxes, output, and layout in place so callers capture one atomic undo step.
     */
    public static GraphScript.Outcome replaceLevel(AssemblyGraph level, String script) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(script, "script");
        AssemblyGraph scratch = new AssemblyGraph();
        Node existingOut = level.output == null ? null : level.nodes.stream()
                .filter(n -> n.id.equals(level.output) && n.op == Op.OUTPUT)
                .findFirst().orElse(null);
        Node scratchOut = scratch.add(Op.OUTPUT, existingOut != null ? existingOut.name : "Assembly Output");
        if (existingOut != null) scratchOut.id = existingOut.id;
        scratch.output = scratchOut.id;

        GraphScript.Outcome outcome = GraphScript.run(scratch, script);
        GraphEdits.arrangeAll(scratch);
        scratch.validate();

        level.version = scratch.version;
        level.layout = scratch.layout;
        level.nodes.clear();
        level.nodes.addAll(scratch.nodes);
        level.boxes.clear();
        level.boxes.addAll(scratch.boxes);
        level.output = scratch.output;
        return outcome;
    }

    /** Lists regular {@code .vgs} files under {@code root} (skipping dotfiles), sorted by path. */
    public static List<Path> listVgs(Path root, int depth) {
        if (root == null || !Files.isDirectory(root)) return List.of();
        List<Path> out = new ArrayList<>();
        try (var stream = Files.walk(root, depth)) {
            stream.filter(p -> Files.isRegularFile(p) && isVgs(p))
                    .filter(p -> {
                        String rel = root.relativize(p).toString().replace('\\', '/');
                        return !rel.startsWith(".") && !rel.contains("/.");
                    })
                    .sorted(Comparator.comparing(p -> p.toString().toLowerCase(Locale.ROOT)))
                    .forEach(p -> out.add(p.toAbsolutePath().normalize()));
        } catch (IOException | RuntimeException ignored) {
            // Unreadable directories simply yield fewer entries.
        }
        return out;
    }
}
