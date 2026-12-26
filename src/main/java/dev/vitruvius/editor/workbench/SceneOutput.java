package dev.vitruvius.editor.workbench;

import com.google.gson.JsonElement;
import dev.vitruvius.editor.core.ExternalNode;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.ObjectNode;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.schematic.Schematic;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;

/**
 * Evaluates procedural {@code .lasm} assemblies and materializes their linked scene parts.
 */
public final class SceneOutput {
    private SceneOutput() {}

    /** The assembly evaluates, but its own checks say it must not be placed. */
    public static final class Blocked extends IOException {
        Blocked(String why) { super(why); }
    }
    /** Stops geometry with blocking validation problems on its way into the world or a file. */
    static void requirePlaceable(GraphEvaluator.Geometry geometry) throws Blocked {
        String why = Diagnostic.blockReason(geometry);
        if (why != null) throw new Blocked(why);
    }

    /**
     * Evaluates a procedural assembly graph in memory with optional per-instance parameter overrides.
     */
    public static Schematic evaluateToSchematic(
            Path file,
            AssemblyIo.Lasm assembly,
            Map<String, JsonElement> paramOverrides) throws IOException {
        Path baseDir = file != null ? file.getParent() : null;
        if (baseDir != null) ProceduralAssets.validateSources(assembly, baseDir);
        GraphEvaluator.Sources sources = baseDir != null ? new WorkbenchFiles(baseDir) : path -> {
            throw new IllegalArgumentException("No base directory for source: " + path);
        };
        GraphEvaluator.Geometry result = new GraphEvaluator(assembly.graph, sources, paramOverrides)
                .geometry(assembly.graph.output);
        requirePlaceable(result);
        if (result.blocks.isEmpty()) return null;
        return WorkbenchFiles.toSchematic(result, assembly.name, "Vitruvius");
    }

    /** Evaluated scene parts along with annotations and lightweight summary metadata. */
    public record Result(
            List<Node> parts,
            int blockCount,
            int regionCount,
            long evalNanos,
            Annotations notes,
            dev.vitruvius.editor.core.Box bounds
    ) {}

    public static List<Node> parts(Path file, Path base, AssemblyIo.Lasm assembly,
                                   Map<String, JsonElement> overrides) throws IOException {
        return evaluate(file, base, assembly, overrides).parts();
    }

    public static Result evaluate(Path file, Path base, AssemblyIo.Lasm assembly,
                                  Map<String, JsonElement> overrides) throws IOException {
        ProceduralAssets.validateSources(assembly, file.getParent());
        var sources = new WorkbenchFiles(file.getParent());
        long start = System.nanoTime();
        var result = new GraphEvaluator(assembly.graph, sources, overrides).geometry(assembly.graph.output);
        long evalNanos = System.nanoTime() - start;
        requirePlaceable(result);
        UUID id = UUID.randomUUID();
        List<Node> parts = new ArrayList<>();
        if (!result.regions.isEmpty()) {
            var heavy = new ExternalNode(id, assembly.name + " regions", "heavymatica:heavymatic");
            var spec = new GraphEvaluator.Geometry();
            spec.regions.addAll(result.regions);
            heavy.data().addProperty("spec", WorkbenchFiles.regionsJson(spec, assembly.name));
            heavy.data().addProperty("cutaway", "WIREFRAME");
            heavy.setTransform(Transform.IDENTITY.withPos(spec.bounds().min()));
            parts.add(heavy);
        }
        if (!result.blocks.isEmpty()) {
            // Use the ordinary linked-part path so picking, bounds and world export see the same output.
            Path output = base.resolve(".cache/assemblies/" + id + ".litematic");
            java.nio.file.Files.createDirectories(output.getParent());
            output.toFile().deleteOnExit();
            var schematic = WorkbenchFiles.toSchematic(result, assembly.name, "Vitruvius");
            dev.vitruvius.schematic.SchematicIo.writeLitematic(schematic, output);
            ObjectNode part = new ObjectNode(UUID.randomUUID(), assembly.name);
            part.setFile(base.relativize(output).toString().replace('\\', '/'));
            var origin = result.blocks.keySet().stream().reduce(dev.vitruvius.editor.core.Vec3i.ZERO,
                    (min, p) -> new dev.vitruvius.editor.core.Vec3i(Math.min(min.x(), p.x()),
                            Math.min(min.y(), p.y()), Math.min(min.z(), p.z())));
            part.setTransform(Transform.IDENTITY.withPos(origin));
            parts.add(part);
        }
        Annotations notes = new Annotations();
        notes.addAll(result.notes, Placement.IDENTITY);
        return new Result(List.copyOf(parts), result.blocks.size(), result.regions.size(),
                evalNanos, notes, result.bounds());
    }
}
