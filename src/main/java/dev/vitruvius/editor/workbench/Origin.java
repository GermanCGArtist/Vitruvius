package dev.vitruvius.editor.workbench;

import java.util.List;

/**
 * A node instance in an open document: the assembly nodes to enter from the root, then the node's ID. IDs survive renames,
 * and two instances of the same assembly have different paths, so an edit reaches exactly the instance it was made on.
 */
public record Origin(List<String> path, String node) {
    public Origin { path = List.copyOf(path); }

    /** The node this names, or null when it is gone. */
    public AssemblyGraph.Node find(AssemblyGraph root) {
        AssemblyGraph g = graph(root);
        return g == null ? null : g.nodes.stream().filter(n -> n.id.equals(node)).findFirst().orElse(null);
    }

    /** The graph level that holds the node, or null when an assembly on the way is gone. */
    public AssemblyGraph graph(AssemblyGraph root) {
        AssemblyGraph g = root;
        for (String id : path) {
            AssemblyGraph.Node n = g.nodes.stream().filter(x -> x.id.equals(id)).findFirst().orElse(null);
            if (n == null || n.assembly == null) return null;
            g = n.assembly;
        }
        return g;
    }
}
