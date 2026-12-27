package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import java.util.*;

/**
 * Pure node-editor edits on one graph level: layout, linking, delete, dissolve, duplicate, group, ungroup, and boxes.
 * Nodes flow top to bottom: inputs sit on a node's top edge, outputs sit on the bottom edge.
 */
public final class GraphEdits {
    private GraphEdits() {}

    /** Compact Houdini-style pill geometry and layout spacing, in canvas units. */
    public static final float PILL_H = 26, PILL_H_COLLAPSED = 20, PILL_MIN_W = 84, PORT_STEP = 18, FLAG_W = 12;
    public static final float COLUMN = 220, ROW = 76, LABEL_CLEARANCE = 135;
    /** Kept for legacy hit-test / layout callers. */
    public static final float SOCKET_ROW = 12;

    /** Canvas size of a compact node pill. Geometry nodes reserve FLAG_W on the right for the display-flag bar. */
    public static float width(Node n) {
        return width(n, n.sockets().size());
    }

    static float width(Node n, int inputs) {
        if (n.op == Op.DOT) return DOT;
        int ports = Math.max(inputs, outputCount(n));
        float base = Math.max(PILL_MIN_W, 20 + ports * PORT_STEP);
        return previewable(n.type()) ? base + FLAG_W : base;
    }

    /** Types the 3D view can show: geometry, curves as guide lines and fields as images. These nodes get a display-flag bar. */
    public static boolean previewable(Type type) {
        return type == Type.GEOMETRY || type == Type.CURVE || type == Type.FIELD;
    }

    /** A dot's canvas size: a small circle that only reroutes a wire. */
    public static final float DOT = 14;

    public static float height(Node n) {
        if (n.op == Op.DOT) return DOT;
        return n.collapsed ? PILL_H_COLLAPSED : PILL_H;
    }

    private static float bodyWidth(Node n) {
        if (n.op == Op.DOT) return DOT;
        return width(n) - (previewable(n.type()) ? FLAG_W : 0);
    }

    /** Canvas position of an input socket (top edge) and of the output (bottom edge). */
    public static float inputX(Node n, int index) {
        return inputX(n, index, n.sockets().size());
    }

    static float inputX(Node n, int index, int inputs) {
        float body = width(n, inputs) - (n.op != Op.DOT && previewable(n.type()) ? FLAG_W : 0);
        return n.canvasX + body * (index + .5f) / Math.max(1, inputs);
    }

    public static float outputX(Node n) {
        return n.canvasX + bodyWidth(n) / 2;
    }

    public static float outputX(Node n, String wire) {
        return n.canvasX + bodyWidth(n) * (sourceIndex(wire) + .5f) / Math.max(1, outputCount(n));
    }

    public static float outputY(Node n) {
        return n.canvasY + height(n);
    }

    /** Every level of this graph, its subnets included, laid out top to bottom. */
    public static void arrangeAll(AssemblyGraph g) {
        arrange(g);
        for (Node n : g.nodes) if (n.assembly != null) arrangeAll(n.assembly);
    }

    /** Houdini-style Sugiyama layout across the entire graph, centered at X=0, Y=0. */
    public static void arrange(AssemblyGraph g) {
        if (!g.nodes.isEmpty()) layoutSubgraph(g, g.nodes, 0f, 0f, false);
        g.layout = "vertical";
    }

    /**
     * Houdini-style Sugiyama layout strictly over the selected nodes (2+ required).
     * Leaves unselected nodes untouched and anchors the arranged cluster at the selection's top-center.
     * Returns the number of arranged nodes (0 when fewer than 2 nodes were selected).
     */
    public static int arrangeSelected(AssemblyGraph g, Collection<Node> selected) {
        if (selected == null || selected.size() < 2) return 0;
        Set<Node> graphSet = Collections.newSetFromMap(new IdentityHashMap<>());
        graphSet.addAll(g.nodes);
        List<Node> selList = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Node n : selected) {
            if (n != null && graphSet.contains(n) && seen.add(n.id)) selList.add(n);
        }
        if (selList.size() < 2) return 0;

        float minX = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, minY = Float.MAX_VALUE;
        for (Node n : selList) {
            minX = Math.min(minX, n.canvasX);
            maxX = Math.max(maxX, n.canvasX + width(n));
            minY = Math.min(minY, n.canvasY);
        }
        layoutSubgraph(g, selList, (minX + maxX) * 0.5f, minY, true);
        return selList.size();
    }

    private static final class LayoutItem {
        final Node node;
        final float footprint;
        final int layer;
        float centerX;
        float targetX;
        final List<LayoutItem> parents = new ArrayList<>();
        final List<LayoutItem> children = new ArrayList<>();
        final int socketBias; // tie-breaker for socket ordering

        LayoutItem(Node node, float footprint, int layer, float initialCenter, int socketBias) {
            this.node = node;
            this.footprint = footprint;
            this.layer = layer;
            this.centerX = initialCenter;
            this.targetX = initialCenter;
            this.socketBias = socketBias;
        }
    }

    private static void layoutSubgraph(AssemblyGraph g, Collection<Node> targets, float anchorCenterX, float anchorTopY, boolean selectedOnly) {
        List<Node> selList = new ArrayList<>(targets);
        if (selList.isEmpty()) return;
        Map<String, Node> selById = new LinkedHashMap<>();
        for (Node n : selList) selById.put(n.id, n);

        // 1. Longest-path topological layering on internal edges
        Map<String, Integer> layer = new HashMap<>();
        for (Node n : selList) layerOf(selById, n, layer, new HashSet<>());
        int maxLayer = layer.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        if (g.output != null && layer.containsKey(g.output)) {
            layer.put(g.output, Math.max(maxLayer, layer.get(g.output)));
            maxLayer = Math.max(maxLayer, layer.get(g.output));
        }

        // 2. Reverse sink pull-down (ALAP): pull upstream nodes right above their consumers
        Map<String, List<Node>> internalChildren = new HashMap<>();
        for (Node n : selList) internalChildren.put(n.id, new ArrayList<>());
        for (Node n : selList) {
            for (String src : n.inputs.values()) {
                Node p = selById.get(sourceId(src));
                if (p != null && p != n) internalChildren.get(p.id).add(n);
            }
        }
        List<Node> byLayerDesc = new ArrayList<>(selList);
        byLayerDesc.sort(Comparator.comparingInt((Node n) -> layer.get(n.id)).reversed());
        for (Node n : byLayerDesc) {
            List<Node> kids = internalChildren.get(n.id);
            if (!kids.isEmpty()) {
                int minChild = kids.stream().mapToInt(c -> layer.get(c.id)).min().orElse(layer.get(n.id) + 1);
                if (minChild - 1 > layer.get(n.id)) layer.put(n.id, minChild - 1);
            }
        }
        int minLayer = layer.values().stream().mapToInt(Integer::intValue).min().orElse(0);
        if (minLayer != 0) layer.replaceAll((id, l) -> l - minLayer);
        int rows = layer.values().stream().mapToInt(Integer::intValue).max().orElse(0) + 1;

        // 3. Build layered items + virtual dummy nodes for edges spanning > 1 layer
        List<List<LayoutItem>> layers = new ArrayList<>(rows);
        for (int r = 0; r < rows; r++) layers.add(new ArrayList<>());
        Map<String, LayoutItem> realItems = new HashMap<>();
        for (Node n : selList) {
            int l = layer.get(n.id);
            LayoutItem item = new LayoutItem(n, width(n) + LABEL_CLEARANCE, l, n.canvasX + width(n) * 0.5f, 0);
            realItems.put(n.id, item);
            layers.get(l).add(item);
        }

        for (Node dst : selList) {
            LayoutItem dstItem = realItems.get(dst.id);
            List<String> sockets = dst.sockets();
            for (var link : dst.inputs.entrySet()) {
                Node src = selById.get(sourceId(link.getValue()));
                if (src == null || src == dst) continue;
                LayoutItem srcItem = realItems.get(src.id);
                if (srcItem.layer >= dstItem.layer) continue; // cycle fallback
                int sockIdx = Math.max(0, sockets.indexOf(link.getKey()));
                LayoutItem prev = srcItem;
                for (int r = srcItem.layer + 1; r < dstItem.layer; r++) {
                    float t = (float) (r - srcItem.layer) / (dstItem.layer - srcItem.layer);
                    float initX = srcItem.centerX + (dstItem.centerX - srcItem.centerX) * t;
                    LayoutItem dummy = new LayoutItem(null, 34f, r, initX, sockIdx);
                    layers.get(r).add(dummy);
                    prev.children.add(dummy);
                    dummy.parents.add(prev);
                    prev = dummy;
                }
                prev.children.add(dstItem);
                dstItem.parents.add(prev);
            }
        }

        // Initial horizontal order per layer
        for (var row : layers) row.sort(Comparator.comparingDouble(i -> i.centerX));

        // 4. Crossing minimization: 4 alternating top-down and bottom-up barycenter sweeps
        Map<String, Node> allById = new HashMap<>(g.nodes.size());
        for (Node n : g.nodes) allById.put(n.id, n);

        for (int pass = 0; pass < 4; pass++) {
            for (int r = 1; r < rows; r++) {
                Map<LayoutItem, Float> rank = rankMap(layers.get(r - 1));
                for (LayoutItem item : layers.get(r)) {
                    item.targetX = barycenter(item, item.parents, rank, selectedOnly ? allById : null, selById, true);
                }
                layers.get(r).sort(Comparator.comparingDouble((LayoutItem i) -> i.targetX).thenComparingInt(i -> i.socketBias));
            }
            for (int r = rows - 2; r >= 0; r--) {
                Map<LayoutItem, Float> rank = rankMap(layers.get(r + 1));
                for (LayoutItem item : layers.get(r)) {
                    item.targetX = barycenter(item, item.children, rank, selectedOnly ? allById : null, selById, false);
                }
                layers.get(r).sort(Comparator.comparingDouble((LayoutItem i) -> i.targetX).thenComparingInt(i -> i.socketBias));
            }
        }

        // 5. Coordinate assignment: pack with label clearance, then align spines
        for (int r = 0; r < rows; r++) packRow(layers.get(r), 0f, false);
        for (int iter = 0; iter < 3; iter++) {
            for (int r = 1; r < rows; r++) {
                for (LayoutItem item : layers.get(r)) {
                    if (!item.parents.isEmpty()) item.targetX = avgCenter(item.parents);
                }
                packRow(layers.get(r), 0f, true);
            }
            for (int r = rows - 2; r >= 0; r--) {
                for (LayoutItem item : layers.get(r)) {
                    if (!item.children.isEmpty()) item.targetX = avgCenter(item.children);
                }
                packRow(layers.get(r), 0f, true);
            }
        }

        // Apply coordinates and anchor to target (anchorCenterX, anchorTopY)
        float newMinX = Float.MAX_VALUE, newMaxX = -Float.MAX_VALUE;
        for (Node n : selList) {
            LayoutItem item = realItems.get(n.id);
            float pillLeft = item.centerX - item.footprint * 0.5f;
            n.canvasX = pillLeft;
            n.canvasY = item.layer * ROW;
            newMinX = Math.min(newMinX, n.canvasX);
            newMaxX = Math.max(newMaxX, n.canvasX + width(n));
        }
        float shiftX = anchorCenterX - (newMinX + newMaxX) * 0.5f;
        float shiftY = anchorTopY;
        for (Node n : selList) {
            n.canvasX += shiftX;
            n.canvasY += shiftY;
        }
    }

    private static int layerOf(Map<String, Node> selById, Node n, Map<String, Integer> memo, Set<String> visiting) {
        Integer known = memo.get(n.id);
        if (known != null) return known;
        if (!visiting.add(n.id)) return 0;
        int l = 0;
        for (String src : n.inputs.values()) {
            Node s = selById.get(sourceId(src));
            if (s != null) l = Math.max(l, layerOf(selById, s, memo, visiting) + 1);
        }
        visiting.remove(n.id);
        memo.put(n.id, l);
        return l;
    }

    private static Map<LayoutItem, Float> rankMap(List<LayoutItem> row) {
        Map<LayoutItem, Float> map = new HashMap<>(row.size());
        for (int i = 0; i < row.size(); i++) map.put(row.get(i), (float) i);
        return map;
    }

    private static float barycenter(LayoutItem item, List<LayoutItem> neighbors, Map<LayoutItem, Float> neighborRank,
                                    Map<String, Node> allById, Map<String, Node> selById, boolean upward) {
        if (!neighbors.isEmpty()) {
            float sum = 0;
            int count = 0;
            for (LayoutItem nb : neighbors) {
                Float r = neighborRank.get(nb);
                if (r != null) { sum += r; count++; }
            }
            if (count > 0) return sum / count;
        }
        // When laying out a selection, bias disconnected items by external unselected neighbor positions
        if (allById != null && item.node != null) {
            float sum = 0;
            int count = 0;
            if (upward) {
                for (String src : item.node.inputs.values()) {
                    Node ext = allById.get(sourceId(src));
                    if (ext != null && !selById.containsKey(ext.id)) { sum += ext.canvasX; count++; }
                }
            } else {
                for (Node ext : allById.values()) {
                    if (selById.containsKey(ext.id)) continue;
                    for (String src : ext.inputs.values()) {
                        if (sourceId(src).equals(item.node.id)) { sum += ext.canvasX; count++; }
                    }
                }
            }
            if (count > 0) return (sum / count) * 0.01f;
        }
        return item.centerX * 0.01f;
    }

    private static float avgCenter(List<LayoutItem> items) {
        float sum = 0;
        for (LayoutItem item : items) sum += item.centerX;
        return sum / items.size();
    }

    private static void packRow(List<LayoutItem> row, float originX, boolean useTargets) {
        if (row.isEmpty()) return;
        float gap = 24f;
        if (!useTargets) {
            float total = 0;
            for (int i = 0; i < row.size(); i++) {
                total += row.get(i).footprint;
                if (i > 0) total += gap;
            }
            float cursor = originX - total * 0.5f;
            for (LayoutItem item : row) {
                item.centerX = cursor + item.footprint * 0.5f;
                cursor += item.footprint + gap;
            }
            return;
        }
        // Place each item as close to targetX as possible while keeping order & minimum spacing
        for (int i = 0; i < row.size(); i++) {
            LayoutItem item = row.get(i);
            float desired = item.targetX;
            if (i > 0) {
                LayoutItem prev = row.get(i - 1);
                float minCenter = prev.centerX + prev.footprint * 0.5f + gap + item.footprint * 0.5f;
                if (desired < minCenter) desired = minCenter;
            }
            item.centerX = desired;
        }
        // Pull items backward slightly if shifting left reduces gap to target without violating neighbors
        for (int i = row.size() - 2; i >= 0; i--) {
            LayoutItem item = row.get(i);
            LayoutItem next = row.get(i + 1);
            float maxCenter = next.centerX - next.footprint * 0.5f - gap - item.footprint * 0.5f;
            if (item.centerX > maxCenter) item.centerX = maxCenter;
        }
    }

    /** Marks every level as laid out vertically (new graphs). */
    public static void markVertical(AssemblyGraph g) {
        g.layout = "vertical";
        for (Node n : g.nodes) if (n.assembly != null) markVertical(n.assembly);
    }

    /** The output type of a node. */
    public static Type type(Node n) { return n.type(); }

    /** True if any node in {@code g} consumes {@code n}'s output. */
    public static boolean hasOutgoingWires(AssemblyGraph g, Node n) {
        if (n == null) return false;
        for (Node other : g.nodes) {
            if (other == n) continue;
            for (String wire : other.inputs.values()) {
                if (sourceId(wire).equals(n.id)) return true;
            }
        }
        return false;
    }

    /** All nodes whose pill center lies inside {@code box}. */
    public static List<Node> nodesInside(AssemblyGraph g, NetworkBox box) {
        List<Node> inside = new ArrayList<>();
        if (box == null) return inside;
        for (Node n : g.nodes) {
            float cx = n.canvasX + width(n) * 0.5f;
            float cy = n.canvasY + height(n) * 0.5f;
            if (cx >= box.x && cx <= box.x + box.width && cy >= box.y && cy <= box.y + box.height) {
                inside.add(n);
            }
        }
        return inside;
    }

    /** The nodes {@code box} owns, in graph order. Missing IDs (deleted or grouped nodes) are skipped. */
    public static List<Node> members(AssemblyGraph g, NetworkBox box) {
        List<Node> out = new ArrayList<>();
        if (box == null || box.members == null || box.members.isEmpty()) return out;
        Set<String> ids = new HashSet<>(box.members);
        for (Node n : g.nodes) if (ids.contains(n.id)) out.add(n);
        return out;
    }

    /** The network box that owns {@code n}, or null. */
    public static NetworkBox ownerBox(AssemblyGraph g, Node n) {
        if (g.boxes == null || n == null) return null;
        for (NetworkBox b : g.boxes) if (b.members != null && b.members.contains(n.id)) return b;
        return null;
    }

    /** Makes {@code box} the only owner of {@code nodes}. */
    public static void claim(AssemblyGraph g, NetworkBox box, Collection<Node> nodes) {
        if (box.members == null) box.members = new ArrayList<>();
        for (Node n : nodes) {
            if (g.boxes != null) for (NetworkBox other : g.boxes) if (other != box && other.members != null) other.members.remove(n.id);
            if (!box.members.contains(n.id)) box.members.add(n.id);
        }
    }

    /** Smallest box whose rectangle contains the graph point, or null. */
    public static NetworkBox innermostBoxAt(AssemblyGraph g, float gx, float gy) {
        NetworkBox best = null;
        if (g.boxes == null) return null;
        for (NetworkBox b : g.boxes) {
            if (gx < b.x || gx > b.x + b.width || gy < b.y || gy > b.y + b.height) continue;
            if (best == null || b.width * b.height < best.width * best.height) best = b;
        }
        return best;
    }

    /** True if the pill of {@code n} overlaps the rectangle of {@code box} at all. */
    public static boolean overlaps(NetworkBox box, Node n) {
        return n.canvasX < box.x + box.width && n.canvasX + width(n) > box.x
                && n.canvasY < box.y + box.height && n.canvasY + height(n) > box.y;
    }

    /** Boxes whose center lies inside {@code box} (nested boxes that travel with it), excluding {@code box}. */
    public static List<NetworkBox> nestedBoxes(AssemblyGraph g, NetworkBox box) {
        List<NetworkBox> out = new ArrayList<>();
        if (g.boxes == null) return out;
        for (NetworkBox other : g.boxes) {
            if (other == box || other.width * other.height >= box.width * box.height) continue;
            float cx = other.x + other.width * 0.5f, cy = other.y + other.height * 0.5f;
            if (cx >= box.x && cx <= box.x + box.width && cy >= box.y && cy <= box.y + box.height) out.add(other);
        }
        return out;
    }

    /** Grows {@code box} (never shrinks it) until every member node fits inside with the usual padding. */
    public static void growToFit(AssemblyGraph g, NetworkBox box) {
        List<Node> inside = members(g, box);
        if (inside.isEmpty()) return;
        NetworkBox fit = wrapSelection(inside, box.title);
        float x0 = Math.min(box.x, fit.x), y0 = Math.min(box.y, fit.y);
        float x1 = Math.max(box.x + box.width, fit.x + fit.width), y1 = Math.max(box.y + box.height, fit.y + fit.height);
        box.x = x0; box.y = y0; box.width = x1 - x0; box.height = y1 - y0;
    }

    /**
     * Houdini-style membership after nodes were dropped: a node dropped inside a smaller box joins it,
     * a node still touching its own box stays (and the box grows to hold it), and a node dragged fully out leaves.
     */
    public static void updateMembership(AssemblyGraph g, Collection<Node> moved) {
        if (g.boxes == null || g.boxes.isEmpty()) return;
        Set<NetworkBox> grow = new LinkedHashSet<>();
        for (Node n : moved) {
            NetworkBox current = ownerBox(g, n);
            NetworkBox target = innermostBoxAt(g, n.canvasX + width(n) * 0.5f, n.canvasY + height(n) * 0.5f);
            if (target != null && target != current
                    && (current == null || target.width * target.height < current.width * current.height || !overlaps(current, n))) {
                claim(g, target, List.of(n));
                grow.add(target);
            } else if (current != null && overlaps(current, n)) {
                grow.add(current);
            } else if (current != null) {
                current.members.remove(n.id);
            }
        }
        for (NetworkBox b : grow) growToFit(g, b);
    }

    /** After a box was resized: members fully outside leave, free nodes centred inside join. */
    public static void refreshAfterResize(AssemblyGraph g, NetworkBox box) {
        if (box.members == null) box.members = new ArrayList<>();
        for (Node n : members(g, box)) if (!overlaps(box, n)) box.members.remove(n.id);
        List<Node> joined = new ArrayList<>();
        for (Node n : nodesInside(g, box)) if (ownerBox(g, n) == null) joined.add(n);
        claim(g, box, joined);
    }

    /** Creates a NetworkBox comfortably wrapping the given nodes and their external right-side labels. */
    public static NetworkBox wrapSelection(Collection<Node> nodes, String title) {
        if (nodes == null || nodes.isEmpty()) return new NetworkBox(title, -160, -110, 320, 220);
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (Node n : nodes) {
            minX = Math.min(minX, n.canvasX);
            minY = Math.min(minY, n.canvasY);
            maxX = Math.max(maxX, n.canvasX + width(n) + LABEL_CLEARANCE * 0.85f);
            maxY = Math.max(maxY, n.canvasY + height(n));
        }
        float padX = 28f, padTop = 44f, padBot = 26f;
        return new NetworkBox(
                title == null || title.isBlank() ? "Group" : title,
                minX - padX, minY - padTop,
                Math.max(180f, (maxX - minX) + padX * 2f),
                Math.max(110f, (maxY - minY) + padTop + padBot));
    }

    /** The socket of {@code to} a {@code type} output should go to: the first free compatible one, else the first compatible (or next variadic slot for full {@link Op#MERGE}). */
    public static String socketFor(Node to, Type type) {
        if (to.op == Op.MERGE && type == Type.GEOMETRY) return MergeInputs.nextFreeOrGrowSocket(to);
        String any = null;
        for (String s : to.sockets()) if (to.inputType(s) == type) {
            if (!to.inputs.containsKey(s)) return s;
            if (any == null) any = s;
        }
        return any;
    }

    /** Whether a node made by {@code op} could take a {@code type} input. */
    public static boolean accepts(Op op, Type type) {
        if (op == Op.ASSEMBLY) return type == Type.GEOMETRY;
        if (op == Op.SWITCH || op == Op.NULL || op == Op.DOT) return true;
        if (op == Op.REPEAT) return type == Type.GEOMETRY || type == Type.NUMBER;
        return op.sockets.stream().anyMatch(s -> op.input(s) == type);
    }

    /** Wires {@code from}'s output into {@code to}; false when no socket takes it or it would make a cycle. */
    public static boolean link(AssemblyGraph g, Node from, Node to) {
        if (from == to || from.op == Op.OUTPUT || g.dependsOn(from, to.id)) return false;
        String socket = socketFor(to, from.type());
        if (socket == null) return false;
        MergeInputs.prepareSocket(to, socket);
        to.wire(socket, from);
        return true;
    }

    /** Blender's F: links the nodes top to bottom, each into the next one below it that takes it. */
    public static int linkChain(AssemblyGraph g, Collection<Node> nodes) {
        List<Node> order = new ArrayList<>(nodes);
        order.sort(Comparator.comparingDouble((Node n) -> n.canvasY).thenComparingDouble(n -> n.canvasX));
        int made = 0;
        for (int i = 0; i + 1 < order.size(); i++) {
            for (int j = i + 1; j < order.size(); j++) if (link(g, order.get(i), order.get(j))) { made++; break; }
        }
        return made;
    }

    /** Removes the nodes (never the output) and every wire that came from them. */
    public static void remove(AssemblyGraph g, Collection<Node> nodes) {
        Set<String> ids = new HashSet<>();
        for (Node n : nodes) if (n.op != Op.OUTPUT) ids.add(n.id);
        g.nodes.removeIf(n -> ids.contains(n.id));
        for (Node n : g.nodes) {
            if (n.inputs.values().removeIf(wire -> ids.contains(sourceId(wire)))) {
                MergeInputs.trimTrailingUnused(n);
            }
        }
    }

    /** Blender's Ctrl X: removes the nodes and joins what fed them to what they fed, where the types allow. */
    public static void dissolve(AssemblyGraph g, Collection<Node> nodes) {
        for (Node n : nodes) {
            if (n.op == Op.OUTPUT || !g.nodes.contains(n)) continue;
            for (Node o : g.nodes) for (var wire : o.inputs.entrySet()) {
                if (!sourceId(wire.getValue()).equals(n.id)) continue;
                Type need = o.inputType(wire.getKey());
                String through = null;
                for (String src : n.inputs.values()) if (g.find(src).type() == need) { through = src; break; }
                wire.setValue(through == null ? "" : through);
            }
            for (Node o : g.nodes) o.inputs.values().removeIf(String::isEmpty);
            remove(g, List.of(n));
        }
    }

    /** Blender's Shift D: copies of the nodes with the wires between them; wires from other nodes are left out. */
    public static List<Node> duplicate(AssemblyGraph g, Collection<Node> nodes) {
        Map<String,String> ids = new HashMap<>();
        List<Node> copies = new ArrayList<>();
        for (Node n : nodes) {
            if (n.op == Op.OUTPUT) continue;
            Node copy = n.copy();
            copy.id = UUID.randomUUID().toString();
            ids.put(n.id, copy.id);
            copies.add(copy);
        }
        for (Node copy : copies) {
            Map<String,String> wires = new LinkedHashMap<>();
            for (var wire : copy.inputs.entrySet()) {
                String original = wire.getValue();
                String replacement = ids.get(sourceId(original));
                if (replacement != null) wires.put(wire.getKey(),outputWire(replacement,sourceIndex(original)));
            }
            copy.inputs = wires;
            // a handle copied together with what it edits edits the copy
            if (copy.handle != null) copy.handle.binds.replaceAll(b -> {
                int slash = b.path().indexOf('/');
                String other = slash < 0 ? null : ids.get(b.path().substring(0, slash));
                return other == null ? b : new Handle.Binding(b.channel(), other + b.path().substring(slash), b.mapping());
            });
            g.nodes.add(copy);
        }
        return copies;
    }

    static boolean canPromote(Node node) {
        return node.inputs.isEmpty() && switch (node.op) {
            case NUMBER, VECTOR, BLOCK_STATE -> true;
            default -> false;
        };
    }

    /** Turns a constant into a group input without changing its ID, defaults or outgoing wires. */
    static void promote(Node node) {
        if (!canPromote(node)) throw new IllegalArgumentException("Select an unwired constant");
        node.op = parameterOp(node.type());
        if (ParamUiSpec.supports(node.op) && node.paramUi == null) node.paramUi = new ParamUiSpec();
    }

    /** Sockets that only take whole numbers: a Value made for them is an Integer, like Houdini's int parameters. */
    static boolean wholeNumber(Node target, String socket) {
        if (target.bodySocket(socket)) return target.assembly.find(socket).integer;
        return switch (socket) {
            case "count", "seed", "turns", "turnsX", "turnsZ", "thickness", "param1", "param2", "axis", "index", "clearance", "octaves", "steps", "width" -> true;
            default -> false;
        };
    }

    static boolean canDrive(Type type) {
        return type == Type.NUMBER || type == Type.VECTOR || type == Type.BLOCK_STATE;
    }

    /** Creates a local driver with the socket's current default and wires it in one edit. */
    static Node drive(AssemblyGraph graph, Node target, String socket) {
        Op op = switch (target.inputType(socket)) {
            case NUMBER -> Op.NUMBER;
            case VECTOR -> Op.VECTOR;
            case BLOCK_STATE -> Op.BLOCK_STATE;
            default -> throw new IllegalArgumentException("Only a value, vector, or block state can be turned into a driver");
        };
        return addInputNode(graph,target,socket,op);
    }

    /** Exposes a socket with the same fallback the operator had before it was wired. */
    static Node expose(AssemblyGraph graph, Node target, String socket) {
        return addInputNode(graph,target,socket,parameterOp(target.inputType(socket)));
    }

    private static Node addInputNode(AssemblyGraph graph, Node target, String socket, Op op) {
        if (!target.sockets().contains(socket)) throw new IllegalArgumentException("Unknown input " + socket);
        if (target.inputs.containsKey(socket)) throw new IllegalArgumentException("Disconnect the socket first");
        String label = target.socketLabel(socket);
        if (op == Op.NUMBER || op == Op.VECTOR || op == Op.BLOCK_STATE) {
            label = switch (socket) {
                case "turns" -> target.op == Op.TRANSFORM ? "Y rotation" : label;
                case "turnsX" -> target.op == Op.TRANSFORM ? "X rotation" : label;
                case "turnsZ" -> target.op == Op.TRANSFORM ? "Z rotation" : label;
                default -> label;
            };
            if (!target.bodySocket(socket) && !label.isEmpty()) label = label.substring(0,1).toUpperCase(Locale.ROOT) + label.substring(1);
        }
        Node port = graph.add(op,label);
        Type type = target.inputType(socket);
        if (target.bodySocket(socket)) {
            Node original = target.assembly.find(socket);
            port.value = original.value;
            port.vector = original.vector;
            port.block = original.block;
            port.integer = original.integer;
        } else if (type == Type.NUMBER) {
            var control = PythonNode.socketControl(target, socket);
            if (control != null) {
                String stored = target.pyParams == null ? null : target.pyParams.get(socket);
                port.value = PythonNode.paramDouble(control, stored);
                port.integer = control.type() != PythonNode.ParamType.FLOAT;
            } else {
                port.value = ((Number) GraphEvaluator.localValue(target, socket)).doubleValue();
                port.integer = wholeNumber(target, socket);
            }
        } else if (type == Type.VECTOR) {
            port.vector = (Vec3d) GraphEvaluator.localValue(target, socket);
        } else if (type == Type.BLOCK_STATE) {
            var control = PythonNode.socketControl(target, socket);
            port.block = control != null
                    ? (target.pyParams == null ? control.defaultValue() : target.pyParams.getOrDefault(socket, control.defaultValue()))
                    : (String) GraphEvaluator.localValue(target, socket);
        }
        // A reference on the socket moves onto the new node's value, so the driver still follows it.
        String ref = target.refs.remove(socket);
        if (ref != null && NodeRefs.hasValue(port)) port.refs.put(NodeRefs.VALUE, ref);
        port.canvasX = target.canvasX;
        port.canvasY = target.canvasY - ROW;
        var neighbors = graph.nodes.stream().filter(n -> n != port
                && n.canvasY < port.canvasY + height(port) && n.canvasY + height(n) > port.canvasY)
                .sorted(Comparator.comparingDouble(n -> n.canvasX)).toList();
        for (Node neighbor : neighbors) {
            if (port.canvasX < neighbor.canvasX + width(neighbor) + LABEL_CLEARANCE
                    && port.canvasX + width(port) + LABEL_CLEARANCE > neighbor.canvasX)
                port.canvasX = neighbor.canvasX + width(neighbor) + LABEL_CLEARANCE;
        }
        target.wire(socket, port);
        return port;
    }

    private static Op parameterOp(Type type) {
        return switch (type) {
            case GEOMETRY -> Op.GEOMETRY_INPUT;
            case NUMBER -> Op.NUMBER_INPUT;
            case VECTOR -> Op.VECTOR_INPUT;
            case SURFACE -> Op.SURFACE_INPUT;
            case POINTS -> Op.POINTS_INPUT;
            case BLOCK_STATE -> Op.BLOCK_STATE_INPUT;
            case CURVE -> Op.CURVE_INPUT;
            case FIELD -> Op.FIELD_INPUT;
        };
    }

    // ------------------------------------------------------------------ relative references across group edits

    /** One reference path held by a node: a plain reference, or one {@code ch()} of an expression (start..end in its text). */
    private record Held(Node holder, String key, String[] steps, int escapes, int depth, Node top, int start, int end) {
        String rebuilt(int escapes, List<String> rest) {
            List<String> out = new ArrayList<>(Collections.nCopies(escapes, ".."));
            out.addAll(rest);
            return String.join("/", out);
        }
        List<String> rest() { return Arrays.asList(steps).subList(this.escapes, steps.length); }
    }

    /** Every reference held in {@code g} and the subnets below it, with how far it climbs and how deep its holder sits. */
    private static List<Held> held(AssemblyGraph g) {
        List<Held> out = new ArrayList<>();
        walk(g, 0, null, out);
        return out;
    }

    /** The key of a handle's binding among held paths, followed by its place in the list. */
    private static final String BIND = "#bind:";

    private static void walk(AssemblyGraph level, int depth, Node top, List<Held> out) {
        for (Node n : level.nodes) {
            Node t = top == null ? n : top;
            if (n.refs != null) for (var ref : n.refs.entrySet()) {
                if (!NodeRefs.isExpression(ref.getValue())) {
                    add(out, n, ref.getKey(), ref.getValue(), depth, t, -1, -1);
                    continue;
                }
                List<Expression.Reference> paths;
                try { paths = Expression.parse(NodeRefs.expressionText(ref.getValue())).references(); }
                catch (IllegalArgumentException e) { continue; }
                int offset = NodeRefs.EXPRESSION.length();
                for (var path : paths) add(out, n, ref.getKey(), path.path(), depth, t, path.start() + offset, path.end() + offset);
            }
            if (n.handle != null) for (int i = 0; i < n.handle.binds.size(); i++) add(out, n, BIND + i, n.handle.binds.get(i).path(), depth, t, -1, -1);
            if (n.assembly != null) walk(n.assembly, depth + 1, t, out);
        }
    }

    private static void add(List<Held> out, Node holder, String key, String path, int depth, Node top, int start, int end) {
        String[] steps = path.split("/");
        if (steps.length < 2) return;                                           // a node's own parameter needs no rebasing
        int up = 0;
        while (up < steps.length - 2 && steps[up].equals("..")) up++;
        out.add(new Held(holder, key, steps, up, depth, top, start, end));
    }

    /** Writes rebased paths back: a plain reference is replaced, an expression has each moved {@code ch()} path swapped in place. */
    private static void apply(Map<Held,String> rebased) {
        List<Map.Entry<Held,String>> edits = new ArrayList<>(rebased.entrySet());
        edits.sort(Comparator.comparingInt((Map.Entry<Held,String> e) -> e.getKey().start()).reversed());
        for (var e : edits) {
            Held h = e.getKey();
            if (h.key().startsWith(BIND)) {
                int i = Integer.parseInt(h.key().substring(BIND.length()));
                var b = h.holder().handle.binds.get(i);
                h.holder().handle.binds.set(i, new Handle.Binding(b.channel(), e.getValue(), b.mapping()));
                continue;
            }
            if (h.start() < 0) { h.holder().refs.put(h.key(), e.getValue()); continue; }
            String text = h.holder().refs.get(h.key());
            h.holder().refs.put(h.key(), text.substring(0, h.start()) + NodeRefs.quote(e.getValue()) + text.substring(h.end()));
        }
    }

    /** Before Ctrl G: references keep pointing at the same parameters once the nodes sit one level down. */
    private static void rebaseRefsForGroup(AssemblyGraph g, Set<String> moved, String groupId) {
        Map<Held,String> rebased = new LinkedHashMap<>();
        for (Held h : held(g)) {
            boolean inside = moved.contains(h.top.id);
            if (h.escapes < h.depth) continue;                                  // stays inside its own subnet
            Node landing = h.escapes == h.depth ? NodeRefs.find(g, h.steps[h.escapes]) : null;
            boolean toMoved = landing != null && moved.contains(landing.id);
            String path = null;
            if (inside && (h.escapes > h.depth || !toMoved)) path = h.rebuilt(h.escapes + 1, h.rest());
            else if (!inside && toMoved) {
                List<String> rest = new ArrayList<>(List.of(groupId));
                rest.addAll(h.rest());
                path = h.rebuilt(h.escapes, rest);
            }
            if (path != null) rebased.put(h, path);
        }
        apply(rebased);
    }

    /** Before Ctrl Alt G: references follow the nodes up one level and onto their new IDs. */
    private static void rebaseRefsForUngroup(AssemblyGraph g, Node group, Map<String,String> ids) {
        Map<Held,String> rebased = new LinkedHashMap<>();
        for (Held h : held(g)) {
            String path = null;
            if (h.top != group) {
                if (h.escapes == h.depth && h.steps.length - h.escapes >= 3 && NodeRefs.find(g, h.steps[h.escapes]) == group) {
                    Node inner = NodeRefs.find(group.assembly, h.steps[h.escapes + 1]);
                    String renamed = inner == null ? null : ids.get(inner.id);
                    if (renamed != null) {
                        List<String> rest = new ArrayList<>(List.of(renamed));
                        rest.addAll(h.rest().subList(2, h.rest().size()));
                        path = h.rebuilt(h.escapes, rest);
                    }
                }
            } else if (h.holder != group) {
                if (h.escapes >= h.depth) path = h.rebuilt(h.escapes - 1, h.rest());
                else if (h.escapes == h.depth - 1) {
                    Node sibling = NodeRefs.find(group.assembly, h.steps[h.escapes]);
                    String renamed = sibling == null ? null : ids.get(sibling.id);
                    if (renamed != null) {
                        List<String> rest = new ArrayList<>(h.rest());
                        rest.set(0, renamed);
                        path = h.rebuilt(h.escapes, rest);
                    }
                }
            }
            if (path != null) rebased.put(h, path);
        }
        apply(rebased);
    }

    /**
     * Blender's Ctrl G: moves the nodes into a new assembly node. Each outside node that fed them becomes an input of
     * the assembly; the one node the rest of the graph used becomes its output (it must make geometry).
     */
    public static Node group(AssemblyGraph g, Collection<Node> nodes) {
        if (nodes.isEmpty()) throw new IllegalArgumentException("Select the nodes to group");
        Set<String> ids = new LinkedHashSet<>();
        for (Node n : nodes) {
            if (n.op == Op.OUTPUT || n.parameter()) throw new IllegalArgumentException("The output and assembly inputs stay outside a group");
            ids.add(n.id);
        }
        Set<String> used = new LinkedHashSet<>();
        for (Node o : g.nodes) if (!ids.contains(o.id)) for (String src : o.inputs.values()) if (ids.contains(sourceId(src))) used.add(src);
        if (used.size() > 1) throw new IllegalArgumentException("A group publishes one geometry, but " + used.size() + " of these nodes feed the rest of the graph");
        String published = used.isEmpty() ? lowestUnused(g, nodes, ids) : used.iterator().next();
        if (published == null || g.find(published).type() != Type.GEOMETRY)
            throw new IllegalArgumentException("A group publishes geometry: the node that leaves it must make geometry");

        Node group = new Node(Op.ASSEMBLY, "Group");
        AssemblyGraph sub = group.assembly = new AssemblyGraph();
        rebaseRefsForGroup(g, ids, group.id);
        float cx = 0, cy = 0;
        for (Node n : nodes) { cx += n.canvasX + width(n) / 2; cy += n.canvasY; }
        group.canvasX = cx / nodes.size() - width(group) / 2;
        group.canvasY = cy / nodes.size();

        g.nodes.removeIf(n -> ids.contains(n.id));
        Map<String,Node> parameters = new LinkedHashMap<>();
        for (Node n : nodes) {
            sub.nodes.add(n);
            for (var wire : n.inputs.entrySet()) {
                String src = wire.getValue();
                if (ids.contains(sourceId(src))) continue;
                Node outside = g.find(src);
                Node p = parameters.computeIfAbsent(src, k -> {
                    Node param = new Node(parameterOp(outside.type()), outputLabel(outside,src));
                    sub.nodes.add(param);
                    group.inputs.put(param.id, k);
                    return param;
                });
                wire.setValue(p.id);
            }
        }
        Node output = new Node(Op.OUTPUT, "Assembly Output");
        output.wire("geometry", sub.find(published));
        sub.nodes.add(output);
        sub.output = output.id;
        arrange(sub);
        for (Node o : g.nodes) o.inputs.replaceAll((socket, src) -> src.equals(published) ? group.id : src);
        g.nodes.add(group);
        return group;
    }

    private static String lowestUnused(AssemblyGraph g, Collection<Node> nodes, Set<String> ids) {
        Set<String> consumed = new HashSet<>();
        for (Node n : nodes) for (String src : n.inputs.values()) if (ids.contains(sourceId(src))) consumed.add(sourceId(src));
        return nodes.stream().filter(n -> !consumed.contains(n.id) && n.type() == Type.GEOMETRY)
                .max(Comparator.comparingDouble(n -> n.canvasY)).map(n -> n.id).orElse(null);
    }

    /** Blender's Ctrl Alt G: puts an assembly node's insides back into this graph, wired as they were. */
    public static List<Node> ungroup(AssemblyGraph g, Node group) {
        if (group.assembly == null || group.op != Op.ASSEMBLY) throw new IllegalArgumentException("Only an assembly node can be ungrouped");
        AssemblyGraph sub = group.assembly;
        Map<String,String> ids = new HashMap<>();
        List<Node> moved = new ArrayList<>();
        for (Node n : sub.nodes) if (!n.parameter() && n.op != Op.OUTPUT) {
            ids.put(n.id, UUID.randomUUID().toString());
            moved.add(n);
        }
        rebaseRefsForUngroup(g, group, ids);
        Map<String,String> defaults = new HashMap<>();
        java.util.function.Function<String,String> outside = src -> {
            if (src == null) return null;
            String replacement = ids.get(sourceId(src));
            if (replacement != null) return outputWire(replacement,sourceIndex(src));
            Node inner = sub.nodes.stream().filter(n -> n.id.equals(src)).findFirst().orElse(null);
            if (inner == null || !inner.parameter()) return null;
            if (group.inputs.containsKey(src)) return group.inputs.get(src);
            return defaults.computeIfAbsent(src, key -> {
                Op op = switch (inner.op) {
                    case NUMBER_INPUT -> Op.NUMBER;
                    case VECTOR_INPUT -> Op.VECTOR;
                    case BLOCK_STATE_INPUT -> Op.BLOCK_STATE;
                    case GEOMETRY_INPUT -> Op.EDIT;
                    default -> null;
                };
                if (op == null) return null;
                Node node = g.add(op, inner.name);
                node.value = inner.value;
                node.vector = inner.vector;
                node.block = inner.block;
                node.integer = inner.integer;
                node.refs = new LinkedHashMap<>(inner.refs);
                node.canvasX = group.canvasX;
                node.canvasY = group.canvasY - ROW;
                return node.id;
            });
        };
        String published = outside.apply(sub.find(sub.output).inputs.get("geometry"));
        float cx = 0, cy = 0;
        for (Node n : moved) { cx += n.canvasX; cy += n.canvasY; }
        float dx = moved.isEmpty() ? 0 : group.canvasX - cx / moved.size(), dy = moved.isEmpty() ? 0 : group.canvasY - cy / moved.size();
        for (Node n : moved) {
            Map<String,String> wires = new LinkedHashMap<>();
            for (var wire : n.inputs.entrySet()) {
                String src = outside.apply(wire.getValue());
                if (src != null) wires.put(wire.getKey(), src);
            }
            n.inputs = wires;
            n.id = ids.get(n.id);
            n.canvasX += dx;
            n.canvasY += dy;
        }
        g.nodes.remove(group);
        for (Node o : g.nodes) {
            if (published == null) o.inputs.values().removeIf(group.id::equals);
            else o.inputs.replaceAll((socket, src) -> src.equals(group.id) ? published : src);
        }
        g.nodes.addAll(moved);
        return moved;
    }

    /** The name of an operator in menus, such as "shape generator". */
    public static String label(Op op) {
        return switch (op) {
            case SHAPE -> "shape generator";
            case ALIGN_TOP -> "align to side";
            case VECTOR -> "combine xyz";
            case NUMBER -> "value";
            case RANDOM -> "random value";
            case REPLACE -> "replace blocks";
            case SHELL -> "hollow / fill";
            case CLIP -> "clip";
            case CURVE_INSTANCE -> "instance on curve";
            case CURVE_POINTS -> "curve to points";
            case CURVE_BLOCKS -> "curve to blocks";
            case MASK -> "block mask";
            case PYTHON -> "python";
            case CURVE_MEASURE -> "measure curve";
            case CURVE_SAMPLE -> "sample curve";
            case CURVE_TRIM -> "trim curve";
            default -> op.name().replace('_',' ').toLowerCase(Locale.ROOT);
        };
    }
    /** A new node's name, such as "Align to side" or "Geometry input". */
    public static String title(Op op) { String l=label(op); return Character.toUpperCase(l.charAt(0))+l.substring(1); }
}
