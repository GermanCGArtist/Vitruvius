package dev.vitruvius.editor.ui;

import dev.vitruvius.editor.core.AssemblyNode;
import dev.vitruvius.editor.core.ExternalNode;
import dev.vitruvius.editor.core.FolderNode;
import dev.vitruvius.editor.core.HasFront;
import dev.vitruvius.editor.core.LooseNode;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.ObjectNode;
import dev.vitruvius.editor.core.ProjectNode;
import dev.vitruvius.editor.core.Scene;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * The flat list of rows the Scene window draws (DESIGN 7.1 to 7.3): projects first, Loose last, then folders,
 * objects, assemblies and externals, with the expansion state, the filter chip and the search text applied. Pure.
 */
public final class TreeModel {
    public enum Chip { ALL, SCHEMATICS, ASSEMBLIES, AREAS, ISSUES }

    /** What a row is, for its icon and colour. */
    public enum Kind { PROJECT, LOOSE, FOLDER, OBJECT, CUTTER, ASSEMBLY, LINKED_ASSEMBLY, AREA, EMPTY, INSTANCE }

    /**
     * One row. {@code locked}: inside a linked assembly. {@code hidden}: hidden itself or through a parent.
     * {@code ancestorOnly}: shown only to reach a match. {@code matchStart}/{@code matchLen}: the search hit in
     * the name (-1 when none). {@code projectName}: set in the flat Issues view.
     */
    public record Row(Node node, int depth, Kind kind, boolean container, boolean hasChildren, boolean open,
                      boolean locked, boolean hidden, boolean ancestorOnly, int matchStart, int matchLen,
                      String projectName, boolean missing) {
        public UUID id() {
            return node.id();
        }
    }

    /** What the tree shows besides the chip and the search: everything, the active project, the selection, the visible. */
    public enum View {
        ALL("Everything"), ACTIVE("Active project only"), SELECTED("Selected only"), VISIBLE("Visible only");

        public final String label;

        View(String label) {
            this.label = label;
        }
    }

    private final Set<UUID> open = new HashSet<>();
    private final Set<UUID> closed = new HashSet<>();
    private Chip chip = Chip.ALL;
    private String search = "";
    private Query query = Query.parse("");
    private View view = View.ALL;
    private UUID scope;                    // a project tab, or null for all projects
    private Set<UUID> selected = Set.of();

    public View view() {
        return view;
    }

    public void setView(View v) {
        view = v == null ? View.ALL : v;
    }

    /** The project tab shown (null: all projects and Loose). */
    public UUID scope() {
        return scope;
    }

    public void setScope(UUID projectId) {
        scope = projectId;
    }

    /**
     * The filter text split into its parts: {@code t:type} (object/schematic, assembly, instance, empty, capture,
     * area, array, folder, cutter, hidden, locked; several allowed, any of them matches), {@code p:project} (part of
     * a project name) and the rest, searched in the names.
     */
    public record Query(String name, List<String> types, String project) {
        public static Query parse(String text) {
            List<String> types = new ArrayList<>();
            String project = "";
            StringBuilder rest = new StringBuilder();
            for (String w : (text == null ? "" : text).strip().split("\\s+")) {
                String lw = w.toLowerCase(Locale.ROOT);
                if (lw.startsWith("t:") && lw.length() > 2) types.add(lw.substring(2));
                else if (lw.startsWith("p:") && lw.length() > 2) project = lw.substring(2);
                else if (!w.isEmpty()) rest.append(rest.isEmpty() ? "" : " ").append(w);
            }
            return new Query(rest.toString(), List.copyOf(types), project);
        }

        boolean empty() {
            return name.isEmpty() && types.isEmpty() && project.isEmpty();
        }
    }

    /** Whether a node is of a type named in a t: tag. Unknown names match nothing. */
    public static boolean ofType(Node n, String type) {
        return switch (type) {
            case "object", "objects", "schematic", "schematics", "obj" -> n instanceof ObjectNode o && !o.wire();
            case "assembly", "assemblies", "asm" -> n instanceof AssemblyNode;
            case "instance", "instances", "inst" -> n instanceof dev.vitruvius.editor.core.InstanceNode;
            case "empty", "empties" -> n instanceof dev.vitruvius.editor.core.EmptyNode;
            case "capture", "captures", "cap" -> n instanceof ExternalNode x && "vitruvius:capture".equals(x.typeId());
            case "area", "areas", "ext" -> n instanceof ExternalNode;
            case "array", "arrays" -> modsOf(n).stream().anyMatch(m -> m instanceof dev.vitruvius.editor.core.ArrayModifier a && a.enabled);
            case "folder", "folders" -> n instanceof FolderNode;
            case "cutter", "cutters", "wire" -> n instanceof ObjectNode o && o.wire();
            case "hidden" -> n.hidden();
            case "locked" -> n.locks() != 0;
            default -> false;
        };
    }

    private static List<dev.vitruvius.editor.core.Modifier> modsOf(Node n) {
        if (n instanceof ObjectNode o) return o.mods();
        if (n instanceof AssemblyNode a) return a.mods();
        if (n instanceof ExternalNode x) return x.mods();
        return List.of();
    }

    /** Collapses (false) or expands (true) every container of the scene; projects and Loose stay open. */
    public void setAllOpen(Scene scene, boolean value) {
        for (Node n : scene.allNodes()) {
            if (!n.isContainer() || n instanceof ProjectNode || n instanceof LooseNode) continue;
            setOpen(n, value);
        }
    }

    public Chip chip() {
        return chip;
    }

    public void setChip(Chip c) {
        chip = c;
    }

    public String search() {
        return search;
    }

    public void setSearch(String s) {
        search = s == null ? "" : s;
        query = Query.parse(search);
    }

    public boolean isFiltering() {
        return chip != Chip.ALL || !query.empty() || view == View.SELECTED || view == View.VISIBLE;
    }

    public boolean isOpen(Node n) {
        if (open.contains(n.id())) return true;
        if (closed.contains(n.id())) return false;
        if (n instanceof ProjectNode || n instanceof LooseNode) return true;
        if (n instanceof FolderNode f) return f.open();
        return false;
    }

    public void setOpen(Node n, boolean value) {
        if (value) {
            open.add(n.id());
            closed.remove(n.id());
        } else {
            closed.add(n.id());
            open.remove(n.id());
        }
    }

    /** Opens every ancestor of a node so its row is visible (selecting in the viewport). */
    public void reveal(Node n) {
        for (Node p = n.parent(); p != null; p = p.parent()) {
            if (!isOpen(p)) setOpen(p, true);
        }
    }

    public static Kind kindOf(Node n) {
        if (n instanceof ProjectNode) return Kind.PROJECT;
        if (n instanceof LooseNode) return Kind.LOOSE;
        if (n instanceof FolderNode) return Kind.FOLDER;
        if (n instanceof dev.vitruvius.editor.core.EmptyNode) return Kind.EMPTY;
        if (n instanceof dev.vitruvius.editor.core.InstanceNode) return Kind.INSTANCE;
        if (n instanceof ObjectNode o) return o.wire() ? Kind.CUTTER : Kind.OBJECT;
        if (n instanceof AssemblyNode a) return a.isLinked() ? Kind.LINKED_ASSEMBLY : Kind.ASSEMBLY;
        return Kind.AREA;
    }

    /** True when the node or an ancestor above it is hidden. */
    public static boolean effectivelyHidden(Node n) {
        for (Node x = n; x != null; x = x.parent()) if (x.hidden()) return true;
        return false;
    }

    /** True for a node inside a linked assembly (the assembly itself is not locked). */
    public static boolean lockedPart(Node n) {
        for (Node x = n.parent(); x != null; x = x.parent()) if (x instanceof AssemblyNode a && a.isLinked()) return true;
        return false;
    }

    /**
     * The rows to draw.
     *
     * @param issues ids of objects involved in an overlap or with a failure (the Issues chip lists exactly these)
     */
    public List<Row> rows(Scene scene, Set<UUID> issues) {
        return rows(scene, issues, Set.of());
    }

    /** As above; {@code selected} is what "Selected only" keeps. */
    public List<Row> rows(Scene scene, Set<UUID> issues, Set<UUID> selected) {
        this.selected = selected;
        List<Row> out = new ArrayList<>();
        if (chip == Chip.ISSUES) {
            List<Node> flat = new ArrayList<>();
            for (Node n : scene.allNodes()) if (issues.contains(n.id()) && matchIndex(n) >= 0) flat.add(n);
            flat.sort(Comparator.comparingInt((Node n) -> n instanceof HasFront f && f.front() != 0 ? f.front() : Integer.MAX_VALUE)
                    .thenComparing(Node::id));
            for (Node n : flat) {
                ProjectNode p = scene.projectOf(n);
                out.add(row(n, 0, false, matchIndex(n), p == null ? "Loose" : p.name()));
            }
            return out;
        }
        for (Node root : roots(scene)) addRows(root, 0, out);
        return out;
    }

    /** The top rows after the project tab, "Active project only" and a p: tag. */
    List<Node> roots(Scene scene) {
        List<Node> out = new ArrayList<>();
        ProjectNode active = scene.activeProject();
        if (scope != null && scene.projects().stream().noneMatch(p -> p.id().equals(scope))) scope = null;   // its tab closed
        for (Node r : scene.roots()) {
            if (scope != null && !r.id().equals(scope)) continue;
            if (view == View.ACTIVE && r != active) continue;
            if (!query.project().isEmpty() && (!(r instanceof ProjectNode) || !r.name().toLowerCase(Locale.ROOT).contains(query.project()))) continue;
            out.add(r);
        }
        return out;
    }

    private boolean addRows(Node n, int depth, List<Row> out) {
        if (!isFiltering()) {
            out.add(row(n, depth, false, -1, null));
            if (isOpen(n)) for (Node c : n.children()) addRows(c, depth + 1, out);
            return true;
        }
        // filtering: a node shows when it matches or has a matching descendant; containers expand to the matches
        boolean self = matchesChip(n) && matchIndex(n) >= 0 && matchesQuery(n) && (!isStructural(n) || typeWantsStructural(n));
        int mark = out.size();
        out.add(null);
        boolean any = false;
        for (Node c : n.children()) any |= addRows(c, depth + 1, out);
        if (self || any) {
            out.set(mark, row(n, depth, !self, self ? matchIndex(n) : -1, null));
            return true;
        }
        out.remove(mark);
        return false;
    }

    private static boolean isStructural(Node n) {
        return n instanceof ProjectNode || n instanceof FolderNode || n instanceof LooseNode;
    }

    private Row row(Node n, int depth, boolean ancestorOnly, int matchStart, String projectName) {
        boolean has = !n.children().isEmpty();
        boolean isOpen = isFiltering() ? has : has && isOpen(n);
        boolean missing = n instanceof ObjectNode o && o.missing()
                || n instanceof ExternalNode x && dev.vitruvius.api.ObjectTypes.get(x.typeId()) == null;   // the mod is not installed
        boolean searching = !query.name().isBlank() && matchStart >= 0;
        return new Row(n, depth, kindOf(n), n.isContainer(), has, isOpen, lockedPart(n), effectivelyHidden(n), ancestorOnly,
                searching ? matchStart : -1, searching ? query.name().strip().length() : -1, projectName, missing);
    }

    /** The t: tags (any of them), "Selected only" and "Visible only". */
    private boolean matchesQuery(Node n) {
        if (!query.types().isEmpty() && query.types().stream().noneMatch(ty -> ofType(n, ty))) return false;
        if (view == View.SELECTED && !selected.contains(n.id())) return false;
        return view != View.VISIBLE || !effectivelyHidden(n);
    }

    /** A folder is a match of its own only for t:folder (and selected or visible folders for those views). */
    private boolean typeWantsStructural(Node n) {
        if (!(n instanceof FolderNode)) return false;
        if (!query.types().isEmpty()) return query.types().stream().anyMatch(ty -> ofType(n, ty));
        return view == View.SELECTED && selected.contains(n.id());
    }

    private boolean matchesChip(Node n) {
        return switch (chip) {
            case ALL, ISSUES -> true;
            case SCHEMATICS -> n instanceof ObjectNode;
            case ASSEMBLIES -> n instanceof AssemblyNode;
            case AREAS -> n instanceof ExternalNode;
        };
    }

    /** Index of the search text in the node's name, 0 for no search, -1 for no match. */
    private int matchIndex(Node n) {
        String s = query.name().strip();
        if (s.isEmpty()) return 0;
        return n.name().toLowerCase(Locale.ROOT).indexOf(s.toLowerCase(Locale.ROOT));
    }

    /** The ids of the rows in order (for range selection). */
    public static List<UUID> order(List<Row> rows) {
        List<UUID> ids = new ArrayList<>();
        for (Row r : rows) ids.add(r.id());
        return ids;
    }
}
