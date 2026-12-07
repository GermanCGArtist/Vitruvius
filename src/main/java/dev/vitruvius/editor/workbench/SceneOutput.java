package dev.vitruvius.editor.workbench;

import com.google.gson.JsonElement;
import dev.vitruvius.editor.core.ExternalNode;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.ObjectNode;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.schematic.Schematic;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;

/**
 * Evaluates procedural {@code .lasm} assemblies in memory into {@link Schematic}s without
 * writing {@code .workbench/*.litematic} disk artifacts.
 */
public final class SceneOutput {
    private SceneOutput() {}

    /**
     * Evaluates a procedural assembly graph in memory with optional per-instance parameter overrides.
     */
    public static Schematic evaluateToSchematic(
            Path file,
            AssemblyIo.Lasm assembly,
            Map<String, JsonElement> paramOverrides) throws IOException {
        Path baseDir = file != null ? file.getParent() : null;
        GraphEvaluator.Sources sources = baseDir != null ? new WorkbenchFiles(baseDir) : path -> {
            throw new IllegalArgumentException("No base directory for source: " + path);
        };
        GraphEvaluator.Geometry result = new GraphEvaluator(assembly.graph, sources, paramOverrides)
                .geometry(assembly.graph.output);
        if (result.blocks.isEmpty()) return null;
        return WorkbenchFiles.toSchematic(result, assembly.name, "Vitruvius");
    }

    public static List<Node> parts(Path file, Path base, AssemblyIo.Lasm assembly) throws IOException {
        var sources = new WorkbenchFiles(file.getParent());
        var result = new GraphEvaluator(assembly.graph, sources).geometry(assembly.graph.output);
        List<Node> parts = new ArrayList<>();
        if (!result.regions.isEmpty()) {
            var heavy = new ExternalNode(stableId(file, "regions"), assembly.name + " regions", "heavymatica:heavymatic");
            var spec = new GraphEvaluator.Geometry();
            spec.regions.addAll(result.regions);
            heavy.data().addProperty("spec", WorkbenchFiles.regionsJson(spec, assembly.name));
            heavy.data().addProperty("cutaway", "WIREFRAME");
            heavy.setTransform(Transform.IDENTITY.withPos(spec.bounds().min()));
            parts.add(heavy);
        }
        if (result.blocks.isEmpty()) return List.copyOf(parts);
        Schematic evaluated = WorkbenchFiles.toSchematic(result, assembly.name, "Vitruvius");
        ObjectNode part = new ObjectNode(stableId(file, "blocks"), assembly.name);
        // Register in-memory schematic directly in LiveScene without writing .workbench/*.litematic
        dev.vitruvius.editor.mc.VitruviusPlacementPort.shared().putInMemory(
                part.id().toString(),
                evaluated,
                dev.vitruvius.editor.core.Vec3i.ZERO,
                dev.vitruvius.editor.core.Rot.NONE,
                dev.vitruvius.editor.core.Mirror.NONE,
                assembly.name,
                true,
                true);
        parts.add(part);
        return List.copyOf(parts);
    }

    private static UUID stableId(Path file, String kind) {
        return UUID.nameUUIDFromBytes((file.toAbsolutePath().normalize() + "#" + kind).getBytes(StandardCharsets.UTF_8));
    }
}
