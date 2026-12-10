package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.workbench.AssemblyGraph.*;
import java.util.*;
import java.util.function.BiConsumer;

/**
 * Houdini-style parameter paths, read relative to the node that holds the expression:
 * {@code size.y} is the node's own parameter, {@code ../Wall/size.y} a sibling's, {@code ../../Wall/size.y}
 * a node beside the enclosing assembly, {@code Inner/Box/count} a node inside an assembly, and
 * {@code /Wall/size.y} a node in the top graph. A first name that is not a child is also looked up
 * among the siblings, so {@code Wall/size.y} works as a shorthand for {@code ../Wall/size.y}.
 */
public final class ParamPaths {
    private ParamPaths() {}

    /** A node and the chain of assembly nodes, from the top graph down, whose subnet holds it. A null node is the top graph. */
    public record Location(List<Node> chain, Node node) {
        public AssemblyGraph graph(AssemblyGraph root) { return chain.isEmpty() ? root : chain.getLast().assembly; }
    }

    /** What a path points at: the node, its parameter key, and the path segments that matched a node by name. */
    public record Target(Location location, String key, Map<Integer,Node> named) {}

    public static Target resolve(AssemblyGraph root, List<Node> chain, Node holder, String path) {
        if (path == null || path.isBlank()) throw new IllegalArgumentException("Empty parameter path");
        String trimmed = path.strip();
        boolean absolute = trimmed.startsWith("/");
        String[] parts = (absolute ? trimmed.substring(1) : trimmed).split("/", -1);
        String key = parts[parts.length - 1];
        if (key.isEmpty()) throw new IllegalArgumentException("Path \"" + path + "\" names no parameter");
        List<Node> at = new ArrayList<>(absolute ? List.of() : chain);
        Node node = absolute ? null : holder;
        Map<Integer,Node> named = new LinkedHashMap<>();
        for (int i = 0; i < parts.length - 1; i++) {
            String part = parts[i];
            if (part.isEmpty() || part.equals(".")) continue;
            if (part.equals("..")) {
                if (node == null) throw new IllegalArgumentException("Path \"" + path + "\" goes above the top graph");
                if (at.isEmpty()) node = null;
                else node = at.removeLast();
                continue;
            }
            Node found;
            if (node == null) found = byName(root, part, path);
            else if (node.assembly != null) { at.add(node); found = byName(node.assembly, part, path); }
            else if (i == firstName(parts)) found = byName(at.isEmpty() ? root : at.getLast().assembly, part, path);
            else throw new IllegalArgumentException("Path \"" + path + "\": " + node.name + " is not an assembly");
            named.put(i, found);
            node = found;
        }
        if (node == null) throw new IllegalArgumentException("Path \"" + path + "\" points at a graph, not a node");
        return new Target(new Location(List.copyOf(at), node), key, named);
    }

    private static int firstName(String[] parts) {
        for (int i = 0; i < parts.length - 1; i++) if (!parts[i].isEmpty() && !parts[i].equals(".")) return parts[i].equals("..") ? -1 : i;
        return -1;
    }

    private static Node byName(AssemblyGraph graph, String name, String path) {
        Node match = null;
        for (Node n : graph.nodes) if (n.name.equals(name)) {
            if (match != null) throw new IllegalArgumentException("Path \"" + path + "\": more than one node is named " + name);
            match = n;
        }
        if (match == null) throw new IllegalArgumentException("Path \"" + path + "\": no node named " + name);
        return match;
    }

    /** Where {@code node} sits under {@code root}, or empty when it is not in that tree. */
    public static Optional<Location> locate(AssemblyGraph root, Node node) {
        List<Node> chain = new ArrayList<>();
        return Optional.ofNullable(locate(root, node, chain));
    }

    private static Location locate(AssemblyGraph graph, Node node, List<Node> chain) {
        for (Node n : graph.nodes) if (n == node) return new Location(List.copyOf(chain), node);
        for (Node n : graph.nodes) if (n.assembly != null) {
            chain.add(n);
            Location found = locate(n.assembly, node, chain);
            chain.removeLast();
            if (found != null) return found;
        }
        return null;
    }

    /** The node with this id under {@code root}, with where it sits. */
    public static Optional<Location> locate(AssemblyGraph root, String id) {
        Location[] found = {null};
        forEach(root, (location, n) -> { if (found[0] == null && n.id.equals(id)) found[0] = location; });
        return Optional.ofNullable(found[0]);
    }

    /** The path from the top graph, such as {@code /Group/Row/count}. */
    public static String absolute(Location to, String key) {
        StringBuilder path = new StringBuilder("/");
        for (Node n : to.chain()) path.append(segment(n)).append('/');
        return path.append(segment(to.node())).append('/').append(key).toString();
    }

    /** The relative path from the node {@code from} to parameter {@code key} on {@code to}, the way Houdini pastes it. */
    public static String relative(Location from, Location to, String key) {
        if (from.node() == to.node()) return key;
        int common = 0;
        while (common < from.chain().size() && common < to.chain().size() && from.chain().get(common) == to.chain().get(common)) common++;
        StringBuilder path = new StringBuilder("../");
        path.append("../".repeat(from.chain().size() - common));
        for (int i = common; i < to.chain().size(); i++) path.append(segment(to.chain().get(i))).append('/');
        return path.append(segment(to.node())).append('/').append(key).toString();
    }

    private static String segment(Node n) {
        if (n.name.contains("/") || n.name.equals("..") || n.name.equals(".") || n.name.isEmpty())
            throw new IllegalArgumentException("A node named \"" + n.name + "\" cannot be referenced; rename it first");
        return n.name;
    }

    /** Visits every node of the tree with its location. */
    public static void forEach(AssemblyGraph root, BiConsumer<Location,Node> visit) {
        forEach(root, new ArrayList<>(), visit);
    }

    private static void forEach(AssemblyGraph graph, List<Node> chain, BiConsumer<Location,Node> visit) {
        for (Node n : graph.nodes) {
            visit.accept(new Location(List.copyOf(chain), n), n);
            if (n.assembly != null) {
                chain.add(n);
                forEach(n.assembly, chain, visit);
                chain.removeLast();
            }
        }
    }

    /**
     * Rewrites every reference that reaches {@code renamed} by name so it keeps working once the node is called
     * {@code newName}. Call it before changing the name. Returns how many expressions changed.
     */
    public static int rename(AssemblyGraph root, Node renamed, String newName) {
        if (renamed.name.equals(newName) || newName.contains("/")) return 0;
        int[] changed = {0};
        forEach(root, (location, holder) -> {
            for (var entry : holder.expressions.entrySet()) {
                String source = entry.getValue();
                Expression expression;
                try { expression = Expression.parse(source); } catch (IllegalArgumentException e) { continue; }
                StringBuilder out = new StringBuilder(source);
                boolean edited = false;
                var refs = new ArrayList<>(expression.references());
                Collections.reverse(refs);
                for (var ref : refs) {
                    Target target;
                    try { target = resolve(root, location.chain(), holder, ref.path()); } catch (IllegalArgumentException e) { continue; }
                    if (!target.named().containsValue(renamed)) continue;
                    boolean absolute = ref.path().strip().startsWith("/");
                    String[] parts = (absolute ? ref.path().strip().substring(1) : ref.path().strip()).split("/", -1);
                    for (var hop : target.named().entrySet()) if (hop.getValue() == renamed) parts[hop.getKey()] = newName;
                    String path = (absolute ? "/" : "") + String.join("/", parts);
                    out.replace(ref.start(), ref.end(), path.replace("\\", "\\\\").replace("\"", "\\\"").replace("'", "\\'"));
                    edited = true;
                }
                if (edited) { entry.setValue(out.toString()); changed[0]++; }
            }
        });
        return changed[0];
    }
}
