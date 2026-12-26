package dev.vitruvius.editor.workbench;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** The assets that ship with the workbench to show viewport handles, as {@link GraphScript} text. */
public record Examples(String id, String title, String about) {
    public static final List<Examples> ALL = List.of(
            new Examples("ice_pipe", "Ice pipe", "An item pipe along a route you draw, with elevators, flow and checks"),
            new Examples("tower", "Tower", "Height, radius, floors and roof, made of native nodes"),
            new Examples("wall", "Wall", "Drag both ends, the height and the thickness"),
            new Examples("tree", "Tree", "Trunk, canopy, branches and variants"));

    public static Examples find(String id) {
        return ALL.stream().filter(e -> e.id.equalsIgnoreCase(id.strip().replace(' ', '_')) || e.title.equalsIgnoreCase(id.strip())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No example '" + id + "'. There are " + ALL.stream().map(Examples::id).toList()));
    }
    public String script() {
        try (var in = Examples.class.getResourceAsStream("/assets/vitruvius/workbench/examples/" + id + ".vgs")) {
            if (in == null) throw new IllegalStateException("Missing example " + id);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }
    /** A new document holding the example. */
    public AssemblyGraph graph() {
        AssemblyGraph g = new AssemblyGraph();
        g.output = g.add(AssemblyGraph.Op.OUTPUT, "Assembly Output").id;
        GraphScript.run(g, script());
        GraphEdits.arrangeAll(g);
        arrangeInside(g);
        g.validate();
        return g;
    }
    private static void arrangeInside(AssemblyGraph g) {
        for (var n : g.nodes) if (n.assembly != null) { GraphEdits.arrangeAll(n.assembly); arrangeInside(n.assembly); }
    }
}
