package dev.vitruvius.editor.workbench;

import dev.liskov.ui.theme.MubTheme;
import dev.vitruvius.editor.ui.CommandSearch;
import dev.vitruvius.editor.ui.Keymap;
import dev.vitruvius.editor.view.EditorIcons;
import dev.vitruvius.editor.view.Ui;
import dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.flag.*;
import imgui.type.ImString;
import java.nio.file.Path;
import java.util.*;

/**
 * The workbench's node graph, laid out top to bottom with compact Houdini-style pills,
 * network boxes, trackpad navigation, and drag-to-insert on wires.
 */
final class NodeEditor {
    private final WorkbenchWindow w;
    NodeEditor(WorkbenchWindow w) { this.w = w; }

    // view & navigation
    float panX = 60, panY = 40, zoom = 1;
    boolean trackpadNav = isMacOs();
    boolean invertTrackpadPan = true;
    /** Show block count, size and evaluation time under each evaluated node. */
    boolean showInfo = true;
    private float ox, oy, winX, winY, winW, winH, mouseGX, mouseGY;
    private boolean framePending = true;
    boolean hovered;

    // selection (ids, so undo can swap the node objects)
    final Set<String> picked = new LinkedHashSet<>();
    String selectedBox;

    private enum Mode {
        IDLE, PRESS, MOVE, BOX, BOX_ARMED, WIRE, KNIFE, KNIFE_ARMED, GRAB, RIGHT, LAZY_LINK, LAZY_MERGE,
        NETBOX_ARMED, NETBOX_DRAW, NETBOX_MOVE, NETBOX_GRAB, NETBOX_RESIZE
    }
    private Mode mode = Mode.IDLE;
    private float pressX, pressY, pressGX, pressGY;
    private boolean pressShift;
    private String pressNode;
    private final Map<String, float[]> moveStart = new HashMap<>();
    private final Map<Node, float[]> boxMoveNodes = new IdentityHashMap<>();
    private final Map<String, float[]> boxMoveChildBoxes = new HashMap<>();
    private float[] boxStart;
    private int resizeEdges;
    private String wireFrom, wireTo, wireSocket;
    private final List<float[]> knife = new ArrayList<>();
    private boolean panning, panZooming, knifeLeft;
    private float panAnchorX, panAnchorY;
    private List<Node> clipboard = List.of();
    private String choiceFrom, choiceTo;
    private boolean chooseInput;

    // menus
    private boolean openAdd, openNodeMenu, openRename, openBoxMenu, openBoxRename;
    private String addFrom, addInto, addSocket;
    private float addGX, addGY;
    private final ImString search = new ImString(64), rename = new ImString(128), boxRename = new ImString(128);

    private static final float GRID = 24;
    private static final float BOX_HEADER = 24;
    /** Width in screen pixels of the band inside a box's edge that drags the box like its title bar. */
    private static final float BOX_FRAME = 12;
    private static final int[] NETBOX_COLORS = {
            0x3B4A66, 0x2F5E5B, 0x344E78, 0x534073,
            0x6E5632, 0x355E42, 0x6E3B4A, 0x3D424D
    };

    /** Swatches for node pills: bright enough to read the dark icon on. */
    private static final int[] NODE_COLORS = {
            0xC9645A, 0xD08A4E, 0xCDB65C, 0x76AD6B,
            0x5EA8A0, 0x6A8FC9, 0x9A7BC4, 0xC47BA6
    };
    /** Undo step for the color popups: taken on the first change after the popup opened. */
    private boolean colorSnapshotTaken;

    private static boolean isMacOs() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
    }

    // ------------------------------------------------------------------ helpers

    private float sx(float gx) { return ox + gx * zoom; }
    private float sy(float gy) { return oy + gy * zoom; }
    private AssemblyGraph g() { return w.graph(); }
    private Node node(String wire) {
        if (wire == null) return null;
        String id = sourceId(wire);
        return g().nodes.stream().filter(n -> n.id.equals(id)).findFirst().orElse(null);
    }
    private NetworkBox box(String id) {
        if (id == null || g().boxes == null) return null;
        for (NetworkBox b : g().boxes) if (b.id.equals(id)) return b;
        return null;
    }
    List<Node> pickedNodes() {
        List<Node> out = new ArrayList<>();
        for (Node n : g().nodes) if (picked.contains(n.id)) out.add(n);
        return out;
    }
    void select(Node n) {
        picked.clear();
        if (n != null) { picked.add(n.id); w.setActive(n); selectedBox = null; }
    }
    void frame() { framePending = true; }

    static int typeColor(Type t) {
        return switch (t) {
            case GEOMETRY -> 0x4FC3A1;
            case BLOCK_STATE -> 0xE3A86F;
            case NUMBER -> 0xB0B8C4;
            case VECTOR -> 0x7D8CE0;
            case SURFACE -> 0xE0B84F;
            case POINTS -> 0xD9739B;
            case CURVE -> 0x9CCC65;
            case FIELD -> 0x5FC8E8;
        };
    }

    /** High-contrast Houdini-inspired muted-bright fill for each node pill category. */
    private static int pillColor(Op op) {
        return switch (op) {
            case BLOCK, SHAPE, SOURCE, STAIR_FLIGHT -> 0x6E9F94;
            case TRANSFORM, ARRAY, ALIGN_TOP, MERGE, CUT, CLIP, EDIT, INSTANCE -> 0x7A90AD;
            case ASSEMBLY -> 0xC7AE7A;
            case REPEAT -> 0xB79BD0;
            case RANDOM -> 0xA9B48C;
            case OUTPUT -> 0x5EA885;
            case NUMBER, MATH, ADD, SUBTRACT, MULTIPLY, DIVIDE -> 0x9BA3B0;
            case VECTOR, VECTOR_MATH, VECTOR_MEASURE, SEPARATE_XYZ, COMPONENT, BOUNDS -> 0x8B96C9;
            case SURFACE, MASK -> 0xBA9372;
            case SCATTER -> 0xBA7E96;
            case BLOCK_STATE -> 0xC9986B;
            case SWITCH -> 0xA88BC9;
            case NULL, DOT, OBJECT_MERGE -> 0x8E949E;
            case ASSIGN_ROLE, MIRROR, SYMMETRY_ARRAY, REPLACE, SHELL, SET_PROPERTY -> 0x7A90AD;
            case GROUP, BLAST -> 0xC98B6B;
            case CURVE, CURVE_LINE, CURVE_CIRCLE -> 0x8FB86A;
            case CURVE_POINTS -> 0xBA7E96;
            case CURVE_INSTANCE, CURVE_BLOCKS -> 0x7A90AD;
            case GEOMETRY_INPUT, NUMBER_INPUT, VECTOR_INPUT, SURFACE_INPUT, POINTS_INPUT, BLOCK_STATE_INPUT, CURVE_INPUT, FIELD_INPUT -> 0xB5A170;
            case NOISE, FIELD_MATH, FIELD_REMAP, SAMPLE_FIELD -> 0x72AFC4;
            case FILTER_POINTS -> 0xBA7E96;
            case PAINT_BY_FIELD -> 0x7A90AD;
            case PYTHON -> 0xC9B458;
            case GUIDE, HANDLE, HANDLE_OUTPUT -> 0x5FC2A0;
            case VALIDATE, VALIDATION_GATE -> 0xD19A5B;
            case CURVE_MEASURE -> 0x9BA3B0;
            case CURVE_SAMPLE -> 0x8B96C9;
            case CURVE_TRIM -> 0x8FB86A;
        };
    }

    /** Houdini's bypass yellow. */
    private static final int BYPASS = 0xE8C547;

    /** Houdini's bypass flag (Q): bypasses the picked nodes, or enables them all again when every one is bypassed. */
    private void toggleBypass() {
        List<Node> nodes = pickedNodes().stream().filter(Node::bypassable).toList();
        if (nodes.isEmpty()) return;
        boolean bypass = nodes.stream().anyMatch(n -> !n.bypassed);
        w.edit(bypass ? "Bypass" : "Enable", () -> nodes.forEach(n -> n.bypassed = bypass));
    }

    /** Node draw order: picked nodes over the rest, the active node on top. Built once a frame (hit tests reuse it). */
    private List<Node> drawOrder() {
        int frame = ImGui.getFrameCount();
        AssemblyGraph graph = g();
        if (orderCache != null && orderFrame == frame && orderGraph == graph && orderCache.size() == graph.nodes.size()) return orderCache;
        Node active = w.active();
        List<Node> order = new ArrayList<>(graph.nodes.size());
        for (Node n : graph.nodes) if (n != active && !picked.contains(n.id)) order.add(n);
        for (Node n : graph.nodes) if (n != active && picked.contains(n.id)) order.add(n);
        if (active != null && graph.nodes.contains(active)) order.add(active);
        orderCache = order; orderFrame = frame; orderGraph = graph;
        return order;
    }
    private List<Node> orderCache;
    private int orderFrame = -1;
    private AssemblyGraph orderGraph;
    /** Nodes upstream and downstream of the node being dragged, so splice tests need no graph search per wire. */
    private Set<String> insertUpstream = Set.of(), insertDownstream = Set.of();
    private String insertFor;
    private int insertFrame = -1;

    private Node nodeAt(float gx, float gy) {
        List<Node> order = drawOrder();
        for (int i = order.size() - 1; i >= 0; i--) {
            Node n = order.get(i);
            float h = GraphEdits.height(n);
            float pad = Math.max(0f, (12f - h * zoom) * 0.5f / zoom);
            if (gy >= n.canvasY - pad && gy <= n.canvasY + h + pad
                    && gx >= n.canvasX - pad && gx <= n.canvasX + GraphEdits.width(n) + pad) {
                return n;
            }
        }
        return null;
    }

    private Node flagStripAt(float gx, float gy) {
        if (zoom < 0.45f) return null;
        List<Node> order = drawOrder();
        for (int i = order.size() - 1; i >= 0; i--) {
            Node n = order.get(i);
            if (gy < n.canvasY || gy > n.canvasY + GraphEdits.height(n) || !GraphEdits.previewable(n.type())) continue;
            float w = GraphEdits.width(n), h = GraphEdits.height(n);
            if (gx >= n.canvasX + w - GraphEdits.FLAG_W && gx <= n.canvasX + w
                    && gy >= n.canvasY && gy <= n.canvasY + h) {
                return n;
            }
        }
        return null;
    }

    private String outputAt(float gx, float gy) {
        if (zoom < 0.45f) return null;
        float r = Math.min(7.5f / zoom, GraphEdits.PILL_H * 0.30f);
        for (Node n : drawOrder().reversed()) {
            if (Math.abs(gy - GraphEdits.outputY(n)) > r) continue;
            for (int i = 0; i < outputCount(n); i++) {
                String wire = outputWire(n.id, i);
                if (Math.hypot(gx - GraphEdits.outputX(n, wire), gy - GraphEdits.outputY(n)) <= r) return wire;
            }
        }
        return null;
    }

    /** The input socket under the pointer (dot along top edge; capped when zoomed out). */
    private String[] inputAt(float gx, float gy) {
        if (zoom < 0.45f) return null;
        float r = Math.min(7.5f / zoom, GraphEdits.PILL_H * 0.30f);
        for (Node n : drawOrder().reversed()) {
            if (Math.abs(gy - n.canvasY) > r) continue;
            List<String> sockets = n.sockets();
            if (sockets.isEmpty()) continue;
            for (int i = 0; i < sockets.size(); i++) {
                float cx = GraphEdits.inputX(n, i, sockets.size());
                if (Math.hypot(gx - cx, gy - n.canvasY) <= r) return new String[]{n.id, sockets.get(i)};
            }
        }
        return null;
    }

    private NetworkBox boxHeaderAt(float gx, float gy) {
        if (g().boxes == null) return null;
        float hdr = BOX_HEADER / Math.max(0.5f, zoom) * (zoom < 0.5f ? 0.5f : 1f);
        hdr = Math.max(BOX_HEADER, hdr);
        for (int i = g().boxes.size() - 1; i >= 0; i--) {
            NetworkBox b = g().boxes.get(i);
            if (gx >= b.x && gx <= b.x + b.width && gy >= b.y && gy <= b.y + Math.min(b.height, hdr)) return b;
        }
        return null;
    }

    /** Box under a screen point on its title bar or its inner frame band, the parts that drag the box. */
    private NetworkBox boxGrabAt(float mx, float my) {
        NetworkBox hdr = boxHeaderAt((mx - ox) / zoom, (my - oy) / zoom);
        if (hdr != null) return hdr;
        if (g().boxes == null) return null;
        for (int i = g().boxes.size() - 1; i >= 0; i--) {
            NetworkBox b = g().boxes.get(i);
            float x0 = sx(b.x), y0 = sy(b.y), x1 = sx(b.x + b.width), y1 = sy(b.y + b.height);
            if (mx < x0 || mx > x1 || my < y0 || my > y1) continue;
            if (b.note != null) return b;                                  // a note drags from anywhere on it
            float edge = Math.min(Math.min(mx - x0, x1 - mx), Math.min(my - y0, y1 - my));
            if (edge <= BOX_FRAME) return b;
        }
        return null;
    }

    private int boxResizeMask(NetworkBox b, float mx, float my) {
        float x0 = sx(b.x), y0 = sy(b.y), x1 = sx(b.x + b.width), y1 = sy(b.y + b.height);
        // Resize on a thin band across the edge (mostly outside); the band just inside the edge drags the box.
        float out = 7f, in = 3f;
        if (mx < x0 - out || mx > x1 + out || my < y0 - out || my > y1 + out) return 0;
        int mask = 0;
        if (mx >= x0 - out && mx <= x0 + in) mask |= 1;
        else if (mx >= x1 - in && mx <= x1 + out) mask |= 2;
        if (my >= y0 - out && my <= y0 + in) mask |= 4;
        else if (my >= y1 - in && my <= y1 + out) mask |= 8;
        // Also allow bottom-right corner triangle easily
        if (mx >= x1 - 14 && mx <= x1 + 4 && my >= y1 - 14 && my <= y1 + 4) mask = 2 | 8;
        return mask;
    }

    // ------------------------------------------------------------------ actions

    void arrangeSelected() {
        List<Node> nodes = pickedNodes();
        if (nodes.size() < 2) {
            w.message("Select 2 or more nodes to arrange");
            return;
        }
        w.layoutEdit(() -> GraphEdits.arrangeSelected(g(), nodes));
    }

    /** Splits text into lines no wider than {@code width} at the current font size, breaking at spaces. */
    private static List<String> wrap(String text, float width) {
        List<String> out = new ArrayList<>();
        for (String paragraph : text.split("\n", -1)) {
            StringBuilder line = new StringBuilder();
            for (String word : paragraph.split(" ")) {
                String next = line.isEmpty() ? word : line + " " + word;
                if (!line.isEmpty() && ImGui.calcTextSizeX(next) > width) { out.add(line.toString()); line = new StringBuilder(word); }
                else line = new StringBuilder(next);
            }
            out.add(line.toString());
        }
        return out;
    }

    private final ImString noteText = new ImString(4096);
    private boolean openNote;
    private void openNoteEditor(NetworkBox b) { selectedBox = b.id; picked.clear(); noteText.set(b.note); openNote = true; }

    /** Houdini's sticky note: a yellow box with text, at the add point. */
    private void addNote() {
        float gx = addGX, gy = addGY;
        w.layoutEdit(() -> {
            if (g().boxes == null) g().boxes = new ArrayList<>();
            NetworkBox note = new NetworkBox("Note", gx - 110, gy - 50, 220, 100);
            note.note = "";
            note.color = 0xC9B458;
            g().boxes.add(note);
            selectedBox = note.id;
            picked.clear();
        });
        NetworkBox b = box(selectedBox);
        if (b != null) openNoteEditor(b);
    }

    void triggerNetworkBox() {
        List<Node> nodes = pickedNodes();
        if (!nodes.isEmpty()) {
            w.layoutEdit(() -> {
                if (g().boxes == null) g().boxes = new ArrayList<>();
                NetworkBox created = GraphEdits.wrapSelection(nodes, "Group");
                g().boxes.add(created);
                GraphEdits.claim(g(), created, nodes);
                picked.clear();
                selectedBox = created.id;
            });
        } else {
            mode = Mode.NETBOX_ARMED;
        }
    }

    // ------------------------------------------------------------------ keys

    /** Graph keys, Blender's node editor. Returns false when the key is not one of ours. */
    boolean key(int key, int mods, Keymap.Lookup keys) {
        boolean esc = key == 256, enter = key == 257 || key == 335;
        if (mode == Mode.GRAB) {
            if (esc) cancelMove();
            else if (enter) confirmMove();
            return true;
        }
        if (mode == Mode.NETBOX_GRAB) {
            if (esc) cancelBoxMove();
            else if (enter) mode = Mode.IDLE;
            return true;
        }
        if (esc) {
            if (mode != Mode.IDLE) {
                if (mode == Mode.MOVE) cancelMove();
                mode = Mode.IDLE;
                return true;
            }
            return false;
        }
        if (is(keys, key, mods, "node.copy")) {
            clipboard = pickedNodes().stream().filter(n -> n.op != Op.OUTPUT)
                    .map(Node::copy).toList();
            return true;
        }
        if (is(keys, key, mods, "node.paste")) {
            if (!clipboard.isEmpty()) paste();
            return true;
        }
        if (is(keys, key, mods, "node.preview")) { if (w.active() != null) w.preview(w.active()); return true; }
        if (is(keys, key, mods, "node.knife")) { mode = Mode.KNIFE_ARMED; return true; }
        if (is(keys, key, mods, "node.arrange")) { arrangeSelected(); return true; }
        if (is(keys, key, mods, "node.netbox")) { triggerNetworkBox(); return true; }
        if (is(keys, key, mods, "add.menu")) { addMenu(null, null, null); return true; }
        if (is(keys, key, mods, "node.dissolve")) { w.edit("Dissolve", () -> GraphEdits.dissolve(g(), pickedNodes())); keepPicked(); return true; }
        if (is(keys, key, mods, "delete") || is(keys, key, mods, "delete.alt")) {
            if (!picked.isEmpty()) { w.removeNodes(pickedNodes()); keepPicked(); }
            else if (selectedBox != null) removeSelectedBox();
            return true;
        }
        if (is(keys, key, mods, "duplicate")) { duplicate(); return true; }
        if (is(keys, key, mods, "tool.move")) {
            if (!picked.isEmpty()) beginMove(Mode.GRAB, true);
            else if (box(selectedBox) != null) beginBoxMove(box(selectedBox), Mode.NETBOX_GRAB);
            return true;
        }
        if (is(keys, key, mods, "select.all")) { for (Node n : g().nodes) picked.add(n.id); selectedBox = null; return true; }
        if (is(keys, key, mods, "select.none")) { picked.clear(); selectedBox = null; return true; }
        if (is(keys, key, mods, "box")) { mode = Mode.BOX_ARMED; return true; }
        if (is(keys, key, mods, "frame.all")) { frameNodes(g().nodes); return true; }
        if (is(keys, key, mods, "frame.alt")) { frameNodes(picked.isEmpty() ? g().nodes : pickedNodes()); return true; }
        if (is(keys, key, mods, "node.link")) {
            List<Node> nodes = pickedNodes();
            w.edit("Make links", () -> { if (GraphEdits.linkChain(g(), nodes) == 0) throw new IllegalArgumentException("No compatible sockets to link"); });
            return true;
        }
        if (is(keys, key, mods, "node.bypass")) { toggleBypass(); return true; }
        if (is(keys, key, mods, "node.collapse")) {
            List<Node> nodes = pickedNodes();
            boolean collapse = nodes.stream().anyMatch(n -> !n.collapsed);
            w.layoutEdit(() -> nodes.forEach(n -> n.collapsed = collapse));
            return true;
        }
        if (is(keys, key, mods, "rename")) {
            if (selectedBox != null && picked.isEmpty()) {
                NetworkBox b = box(selectedBox);
                if (b != null && b.note != null) openNoteEditor(b);
                else if (b != null) { boxRename.set(b.title); openBoxRename = true; }
            } else if (w.active() != null) {
                rename.set(w.active().name);
                openRename = true;
            }
            return true;
        }
        if (is(keys, key, mods, "assembly.create")) {
            List<Node> nodes = pickedNodes();
            w.edit("Group", () -> select(GraphEdits.group(g(), nodes)));
            return true;
        }
        if (is(keys, key, mods, "node.ungroup")) {
            Node n = w.active();
            if (n != null && n.op == Op.ASSEMBLY) w.edit("Ungroup", () -> {
                List<Node> moved = GraphEdits.ungroup(g(), n);
                picked.clear();
                moved.forEach(m -> picked.add(m.id));
                if (!moved.isEmpty()) w.setActive(moved.getFirst());
            });
            return true;
        }
        if (is(keys, key, mods, "node.group.edit")) {
            if (w.inSubnet() || w.active() != null && (w.active().assembly != null || w.active().op == Op.CURVE)) w.toggleGroup();
            else addMenu(null, null, null);
            return true;
        }
        if (is(keys, key, mods, "node.group.exit")) { w.leaveGroup(); return true; }
        return false;
    }

    private void removeSelectedBox() {
        NetworkBox b = box(selectedBox);
        if (b == null) return;
        w.layoutEdit(() -> g().boxes.remove(b));
        selectedBox = null;
    }

    private static boolean is(Keymap.Lookup keys, int key, int mods, String id) { return keys.matches(id, key, mods); }

    private void keepPicked() { picked.removeIf(id -> node(id) == null); }

    void resetDocument() {
        clipboard = List.of();
        selectedBox = null;
        mode = Mode.IDLE;
    }

    private void paste() {
        w.edit("Paste nodes", () -> {
            List<Node> copies = GraphEdits.duplicate(g(), clipboard);
            float x = copies.getFirst().canvasX, y = copies.getFirst().canvasY;
            picked.clear();
            for (Node copy : copies) {
                copy.canvasX += mouseGX - x;
                copy.canvasY += mouseGY - y;
                picked.add(copy.id);
            }
            w.setActive(copies.getFirst());
        });
        beginMove(Mode.GRAB, false);
    }

    private void duplicate() {
        List<Node> nodes = pickedNodes();
        if (nodes.isEmpty()) return;
        w.edit("Duplicate", () -> {
            List<Node> copies = GraphEdits.duplicate(g(), nodes);
            picked.clear();
            copies.forEach(c -> picked.add(c.id));
            if (!copies.isEmpty()) w.setActive(copies.getFirst());
        });
        beginMove(Mode.GRAB, false);
    }

    // ------------------------------------------------------------------ moving & insert-on-link

    private boolean positionOnly;

    private void beginMove(Mode m, boolean snapshot) {
        positionOnly = snapshot; // A grab after paste or duplicate also changes topology.
        if (snapshot) w.snapshotMove();
        moveStart.clear();
        for (Node n : pickedNodes()) moveStart.put(n.id, new float[]{n.canvasX, n.canvasY});
        pressGX = mouseGX;
        pressGY = mouseGY;
        mode = m;
    }

    /** Starts moving {@code b} with its member nodes and nested boxes: a mouse drag (NETBOX_MOVE) or G grab (NETBOX_GRAB). */
    private void beginBoxMove(NetworkBox b, Mode m) {
        w.snapshot();
        selectedBox = b.id;
        boxStart = new float[]{b.x, b.y, b.width, b.height};
        boxMoveNodes.clear();
        boxMoveChildBoxes.clear();
        List<NetworkBox> carried = new ArrayList<>(List.of(b));
        for (NetworkBox child : GraphEdits.nestedBoxes(g(), b)) {
            carried.add(child);
            boxMoveChildBoxes.put(child.id, new float[]{child.x, child.y});
        }
        for (NetworkBox carry : carried)
            for (Node inside : GraphEdits.members(g(), carry))
                boxMoveNodes.put(inside, new float[]{inside.canvasX, inside.canvasY});
        pressGX = mouseGX;
        pressGY = mouseGY;
        mode = m;
    }

    private void applyBoxMove(boolean snap) {
        NetworkBox b = box(selectedBox);
        if (b == null || boxStart == null) return;
        float dx = mouseGX - pressGX, dy = mouseGY - pressGY;
        if (snap) { dx = Math.round(dx / GRID) * GRID; dy = Math.round(dy / GRID) * GRID; }
        b.x = boxStart[0] + dx;
        b.y = boxStart[1] + dy;
        for (var e : boxMoveNodes.entrySet()) {
            Node n = e.getKey();
            if (n != null) { n.canvasX = e.getValue()[0] + dx; n.canvasY = e.getValue()[1] + dy; }
        }
        for (var e : boxMoveChildBoxes.entrySet()) {
            NetworkBox cb = box(e.getKey());
            if (cb != null) { cb.x = e.getValue()[0] + dx; cb.y = e.getValue()[1] + dy; }
        }
    }

    /** Puts a grabbed box, its nodes and nested boxes back where they started. */
    private void cancelBoxMove() {
        float x = mouseGX, y = mouseGY;
        mouseGX = pressGX; mouseGY = pressGY;
        applyBoxMove(false);
        mouseGX = x; mouseGY = y;
        mode = Mode.IDLE;
    }

    private void cancelMove() {
        for (var e : moveStart.entrySet()) {
            Node n = node(e.getKey());
            if (n != null) { n.canvasX = e.getValue()[0]; n.canvasY = e.getValue()[1]; }
        }
        mode = Mode.IDLE;
    }

    private record WireHit(Node source, String fromWire, Node to, String input, String newInput) {}

    /** Single dragged node with no outgoing wires and at least one free compatible input. */
    private Node activeInsertCandidate() {
        if ((mode != Mode.MOVE && mode != Mode.GRAB) || moveStart.size() != 1) return null;
        String id = moveStart.keySet().iterator().next();
        Node n = node(id);
        if (n == null || n.op == Op.OUTPUT || GraphEdits.hasOutgoingWires(g(), n)) return null;
        return n;
    }

    /** Fills the upstream/downstream sets of {@code inserted} in one pass over the wires. */
    private void insertReach(Node inserted) {
        int frame = ImGui.getFrameCount();
        if (inserted.id.equals(insertFor) && insertFrame == frame) return;
        Map<String, List<String>> feeds = new HashMap<>(), fedBy = new HashMap<>();
        for (Node n : g().nodes) for (String wire : n.inputs.values()) {
            String src = sourceId(wire);
            feeds.computeIfAbsent(src, k -> new ArrayList<>()).add(n.id);
            fedBy.computeIfAbsent(n.id, k -> new ArrayList<>()).add(src);
        }
        insertUpstream = reach(inserted.id, fedBy);
        insertDownstream = reach(inserted.id, feeds);
        insertFor = inserted.id;
        insertFrame = frame;
    }

    private static Set<String> reach(String start, Map<String, List<String>> next) {
        Set<String> seen = new HashSet<>();
        Deque<String> pending = new ArrayDeque<>(List.of(start));
        while (!pending.isEmpty()) {
            for (String n : next.getOrDefault(pending.pop(), List.of())) if (seen.add(n)) pending.add(n);
        }
        return seen;
    }

    private WireHit insertTarget(Node inserted) {
        Map<String, Node> byId = HashMap.newHashMap(g().nodes.size());
        for (Node n : g().nodes) byId.put(n.id, n);
        return insertTarget(inserted, byId);
    }

    private WireHit insertTarget(Node inserted, Map<String, Node> byId) {
        WireHit closest = null;
        float distance = 20f;
        boolean checkedReach = false;
        float left = sx(inserted.canvasX), top = sy(inserted.canvasY);
        float right = sx(inserted.canvasX + GraphEdits.width(inserted)), bottom = sy(inserted.canvasY + GraphEdits.height(inserted));
        for (Node target : g().nodes) {
            if (target == inserted) continue;
            List<String> targetSockets = null;
            for (var link : target.inputs.entrySet()) {
                Node source = byId.get(sourceId(link.getValue()));
                if (source == null || source == inserted
                        || target.inputType(link.getKey()) != inserted.type()) continue;
                if (!wireRowsVisible(sy(GraphEdits.outputY(source)), sy(target.canvasY), zoom,
                        top - distance, bottom + distance)) continue;
                float ax = sx(GraphEdits.outputX(source, link.getValue())), ay = sy(GraphEdits.outputY(source));
                if (targetSockets == null) targetSockets = target.sockets();
                int sockIdx = targetSockets.indexOf(link.getKey());
                if (sockIdx < 0) continue;
                float bx = sx(GraphEdits.inputX(target, sockIdx, targetSockets.size())), by = sy(target.canvasY);
                float bend = Math.max(24 * zoom, Math.abs(by - ay) * .5f);
                // The cubic stays inside its control points' bounds.
                if (Math.max(ax, bx) < left - distance || Math.min(ax, bx) > right + distance
                        || Math.max(ay + bend, by) < top - distance || Math.min(ay, by - bend) > bottom + distance) continue;
                String input = GraphEdits.socketFor(inserted, source.type());
                if (input == null || inserted.inputs.containsKey(input)) continue;
                if (!checkedReach) {
                    insertReach(inserted);
                    checkedReach = true;
                }
                if (insertUpstream.contains(target.id) || insertDownstream.contains(source.id)) continue;
                for (int step = 0; step <= 24; step++) {
                    float[] point = bezier(ax, ay, bx, by, bend, step / 24f);
                    float dx = Math.max(0f, Math.max(left - point[0], point[0] - right));
                    float dy = Math.max(0f, Math.max(top - point[1], point[1] - bottom));
                    float gap = (float) Math.hypot(dx, dy);
                    if (gap < distance) {
                        distance = gap;
                        closest = new WireHit(source, link.getValue(), target, link.getKey(), input);
                        if (gap == 0) return closest;
                    }
                }
            }
        }
        return closest;
    }

    private void confirmMove() {
        List<Node> moved = new ArrayList<>();
        for (Node n : g().nodes) if (moveStart.containsKey(n.id)) moved.add(n);
        GraphEdits.updateMembership(g(), moved);
        Node inserted = activeInsertCandidate();
        if (inserted != null) {
            WireHit wire = insertTarget(inserted);
            if (wire != null) {
                MergeInputs.prepareSocket(inserted, wire.newInput);
                inserted.inputs.put(wire.newInput, wire.fromWire);
                wire.to.wire(wire.input, inserted);
                positionOnly = false;
                w.graphUpdated();
            }
        }
        if (positionOnly) w.finishMove(moveStart.keySet());
        mode = Mode.IDLE;
    }

    private void applyMove() {
        float dx = mouseGX - pressGX, dy = mouseGY - pressGY;
        if (ImGui.getIO().getKeyCtrl()) { dx = Math.round(dx / GRID) * GRID; dy = Math.round(dy / GRID) * GRID; }
        for (Node n : g().nodes) {
            float[] start = moveStart.get(n.id);
            if (start != null) { n.canvasX = start[0] + dx; n.canvasY = start[1] + dy; }
        }
    }

    // ------------------------------------------------------------------ framing & zoom

    private void frameNodes(Collection<Node> nodes) {
        if (nodes.isEmpty() || winW <= 0) return;
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (Node n : nodes) {
            minX = Math.min(minX, n.canvasX); minY = Math.min(minY, n.canvasY);
            maxX = Math.max(maxX, n.canvasX + GraphEdits.width(n) + GraphEdits.LABEL_CLEARANCE * 0.7f);
            maxY = Math.max(maxY, n.canvasY + GraphEdits.height(n));
        }
        float bw = maxX - minX + 80, bh = maxY - minY + 80;
        float canvasHeight = winH - hintBarHeight();
        zoom = Math.clamp(Math.min(winW / bw, canvasHeight / bh), .15f, 1.25f);
        panX = winW / 2 - (minX + maxX) / 2 * zoom;
        panY = bh * .15f <= canvasHeight ? canvasHeight / 2 - (minY + maxY) / 2 * zoom : 40 - minY * zoom;
    }

    private void zoomAt(float mx, float my, float factor) {
        float next = Math.clamp(zoom * factor, .15f, 2.5f);
        float gx = (mx - ox) / zoom, gy = (my - oy) / zoom;
        zoom = next;
        panX = mx - winX - gx * zoom;
        panY = my - winY - gy * zoom;
    }

    // ------------------------------------------------------------------ drawing

    boolean testCanvas(int frame, boolean drag) {
        Node target = g().nodes.get(g().nodes.size() > 500 ? 333 : 2);
        var io = ImGui.getIO();
        float x = winX + winW*.5f, y = winY + winH*.5f;
        if (frame < 20) {
            zoom = .55f;
            panX = winW*.5f - (target.canvasX + GraphEdits.width(target)*.40f)*zoom;
            panY = winH*.5f - (target.canvasY + GraphEdits.height(target)*.50f)*zoom;
        }
        int tick = Math.max(0,frame-80);
        io.addMousePosEvent(x+120*(float)Math.sin(tick*.053), y+90*(float)Math.sin(tick*.077));
        if (frame==80 || frame==260) io.addMouseButtonEvent(drag ? 0 : 2,frame==80);
        return drag ? mode == Mode.MOVE : panning;
    }

    void draw(float width, float height) {
        ImGui.beginChild("##graph", width, height, true, ImGuiWindowFlags.NoScrollbar | ImGuiWindowFlags.NoScrollWithMouse | ImGuiWindowFlags.NoMove);
        winX = ImGui.getWindowPosX(); winY = ImGui.getWindowPosY(); winW = ImGui.getWindowWidth(); winH = ImGui.getWindowHeight();
        if (framePending) { frameNodes(g().nodes); framePending = false; }
        ImGui.setCursorScreenPos(winX, winY);
        ImGui.invisibleButton("##graph-canvas", Math.max(1, winW), Math.max(1, winH),
                ImGuiButtonFlags.MouseButtonLeft | ImGuiButtonFlags.MouseButtonRight | ImGuiButtonFlags.MouseButtonMiddle);
        hovered = ImGui.isItemHovered();
        ox = winX + panX; oy = winY + panY;
        float mx = ImGui.getMousePosX(), my = ImGui.getMousePosY();
        mouseGX = (mx - ox) / zoom; mouseGY = (my - oy) / zoom;
        if (ImGui.beginDragDropTarget()) {
            Object group = ImGui.acceptDragDropPayload("ASSEMBLY_GROUP");
            Object source = ImGui.acceptDragDropPayload("ASSEMBLY_SOURCE");
            Node dropped = group instanceof String groupPath ? w.addGroup(Path.of(groupPath))
                    : source instanceof String sourcePath ? w.addSource(Path.of(sourcePath)) : null;
            if (dropped != null) {
                dropped.canvasX = mouseGX - GraphEdits.width(dropped) / 2;
                dropped.canvasY = mouseGY - GraphEdits.height(dropped) / 2;
                select(dropped);
                WireHit wire = insertTarget(dropped);
                if (wire != null) {
                    dropped.inputs.put(wire.newInput, wire.fromWire);
                    wire.to.wire(wire.input, dropped);
                    w.graphUpdated();
                }
            }
            ImGui.endDragDropTarget();
        }
        mouse(mx, my);
        ox = winX + panX; oy = winY + panY;

        ImDrawList dl = ImGui.getWindowDrawList();
        dl.pushClipRect(winX, winY, winX + winW, winY + winH, true);
        grid(dl);
        drawNetworkBoxes(dl, mx, my);

        Map<String, Node> byId = HashMap.newHashMap(g().nodes.size());
        for (Node n : g().nodes) byId.put(n.id, n);
        picked.retainAll(byId.keySet());
        if (selectedBox != null && box(selectedBox) == null) selectedBox = null;

        Node insertCand = activeInsertCandidate();
        WireHit liveInsert = insertCand != null ? insertTarget(insertCand, byId) : null;

        for (Node n : g().nodes) {
            if (n.inputs.isEmpty()) continue;
            List<String> sockets = null;
            float targetY = sy(n.canvasY);
            for (var link : n.inputs.entrySet()) {
                String source = link.getValue();
                Node src = byId.get(sourceId(source));
                if (src == null) continue;
                // Reject the entire Bezier hull before computing dynamic ports and labels.
                float sourceY = sy(GraphEdits.outputY(src));
                if (!wireRowsVisible(sourceY, targetY, zoom, winY, winY + winH)) continue;
                if (sx(Math.min(src.canvasX, n.canvasX)) > winX + winW + 4 * zoom + 4) continue;
                if (sockets == null) sockets = n.sockets();
                int index = sockets.indexOf(link.getKey());
                if (index < 0) continue;
                boolean splitTarget = liveInsert != null && liveInsert.to == n && liveInsert.input.equals(link.getKey());
                boolean lit = picked.contains(n.id) || picked.contains(src.id);
                float alpha = splitTarget ? 0.22f : lit ? 1f : 0.65f;
                wire(dl, sx(GraphEdits.outputX(src, source)), sourceY, sx(GraphEdits.inputX(n, index, sockets.size())),
                        targetY, Ui.c(typeColor(src.type()), alpha), lit ? 2.5f : 1.7f);
            }
        }

        // Houdini draws channel references as dotted lines: from the referenced node to the parameter that follows it
        for (Node n : g().nodes) {
            if (n.refs.isEmpty()) continue;
            List<String> sockets = null;
            for (var ref : n.refs.entrySet()) for (String path : NodeRefs.paths(ref.getValue())) {
                String[] steps = path.split("/");
                if (steps.length != 2) continue;
                Node t = byId.get(steps[0]);
                if (t == null) t = NodeRefs.find(g(), steps[0]);
                if (t == null || t == n) continue;
                if (sockets == null) sockets = n.sockets();
                int idx = sockets.indexOf(ref.getKey());
                float bx = sx(idx >= 0 ? GraphEdits.inputX(n, idx, sockets.size()) : n.canvasX + GraphEdits.width(n) / 2), by = sy(n.canvasY);
                boolean lit = picked.contains(n.id) || picked.contains(t.id);
                dashed(dl, sx(t.canvasX + GraphEdits.width(t) / 2), sy(t.canvasY + GraphEdits.height(t) / 2), bx, by,
                        Ui.c(MubTheme.ACCENT, lit ? .9f : .38f), lit ? 1.8f : 1.2f);
            }
        }

        if (liveInsert != null) {
            int inIdx = insertCand.sockets().indexOf(liveInsert.newInput);
            if (inIdx < 0 && insertCand.op == Op.MERGE) inIdx = Math.max(0, insertCand.sockets().size() - 2);
            int toIdx = liveInsert.to.sockets().indexOf(liveInsert.input);
            if (inIdx >= 0 && toIdx >= 0) {
                float sx0 = sx(GraphEdits.outputX(liveInsert.source, liveInsert.fromWire));
                float sy0 = sy(GraphEdits.outputY(liveInsert.source));
                float ix = sx(GraphEdits.inputX(insertCand, inIdx));
                float iy = sy(insertCand.canvasY);
                float ox0 = sx(GraphEdits.outputX(insertCand));
                float oy0 = sy(GraphEdits.outputY(insertCand));
                float tx = sx(GraphEdits.inputX(liveInsert.to, toIdx));
                float ty = sy(liveInsert.to.canvasY);
                int hi = Ui.c(MubTheme.ACCENT);
                int glow = Ui.c(MubTheme.ACCENT, 0.35f);
                wire(dl, sx0, sy0, ix, iy, glow, 6.5f);
                wire(dl, sx0, sy0, ix, iy, hi, 2.8f);
                wire(dl, ox0, oy0, tx, ty, glow, 6.5f);
                wire(dl, ox0, oy0, tx, ty, hi, 2.8f);
                dl.addCircle(ix, iy, 6.5f * zoom, hi, 16, 2f);
                dl.addCircle(ox0, oy0, 6.5f * zoom, hi, 16, 2f);
            }
        }

        if (mode == Mode.WIRE) {
            if (wireFrom != null) {
                Node src = node(wireFrom);
                if (src != null) wire(dl, sx(GraphEdits.outputX(src, wireFrom)), sy(GraphEdits.outputY(src)), mx, my, Ui.c(typeColor(src.type())), 2.4f);
            } else {
                Node dst = node(wireTo);
                if (dst != null) {
                    int index = dst.sockets().indexOf(wireSocket);
                    if (index >= 0)
                        wire(dl, mx, my, sx(GraphEdits.inputX(dst, index)), sy(dst.canvasY), Ui.c(typeColor(dst.inputType(wireSocket))), 2.4f);
                }
            }
        }
        if (mode == Mode.LAZY_LINK || mode == Mode.LAZY_MERGE)
            wire(dl, pressX, pressY, mx, my, Ui.c(MubTheme.ACCENT), 2.4f);

        errorTip = null;
        for (Node n : drawOrder()) node(dl, n, mx, my);

        if (errorTip != null) {
            drawTip(dl, mx, my, errorTip, MubTheme.ERR);
        } else if (hovered && zoom >= 0.45f && mode != Mode.BOX && mode != Mode.NETBOX_DRAW && mode != Mode.KNIFE) {
            drawSocketTooltip(dl, mx, my);
        }

        if (mode == Mode.BOX || mode == Mode.NETBOX_DRAW) {
            float x0 = sx(pressGX), y0 = sy(pressGY);
            int col = mode == Mode.NETBOX_DRAW ? NETBOX_COLORS[0] : MubTheme.ACCENT;
            dl.addRectFilled(Math.min(x0, mx), Math.min(y0, my), Math.max(x0, mx), Math.max(y0, my), Ui.c(col, .16f));
            dl.addRect(Math.min(x0, mx), Math.min(y0, my), Math.max(x0, mx), Math.max(y0, my), Ui.c(col, .85f));
        }
        if (mode == Mode.KNIFE) for (int i = 1; i < knife.size(); i++)
            dl.addLine(knife.get(i - 1)[0], knife.get(i - 1)[1], knife.get(i)[0], knife.get(i)[1], Ui.c(MubTheme.ERR), 2);

        String hint = switch (mode) {
            case GRAB -> liveInsert != null
                    ? "Drop to insert into link   LMB/Enter confirm   RMB/Esc cancel"
                    : "Move: LMB or Enter confirm   RMB or Esc cancel   Ctrl snap";
            case NETBOX_GRAB -> "Move box: LMB or Enter confirm   RMB or Esc cancel   Ctrl snap";
            case MOVE -> liveInsert != null
                    ? "Release to splice into highlighted link"
                    : "Dragging nodes   Ctrl snap";
            case BOX_ARMED -> "Box select: drag a rectangle";
            case NETBOX_ARMED, NETBOX_DRAW -> "Network box: drag a rectangle around nodes";
            case KNIFE -> "Cut links: release to cut the wires the line crosses";
            case WIRE -> "Drop on a socket or node to wire it; on empty canvas to add a node";
            case KNIFE_ARMED -> "Drag across wires to cut";
            case LAZY_LINK -> "Drag to a node to connect";
            case LAZY_MERGE -> "Drag to a node to combine outputs";
            default -> trackpadNav
                    ? "2-finger pan   Cmd/Ctrl+scroll zoom   Shift A add   Shift O box   L arrange selected"
                    : "Shift A add   Shift O box   L arrange selected   Alt RMB connect   Ctrl RMB cut   R preview";
        };
        float bar = hintBarHeight();
        dl.addRectFilled(winX, winY + winH - bar, winX + winW, winY + winH, Ui.c(MubTheme.BG, .92f));
        dl.addText(winX + 8, winY + winH - bar + 5, Ui.c(MubTheme.DIM, .9f), Ui.fitEnd(hint, winW - 16));
        dl.popClipRect();
        menus();
        ImGui.endChild();
    }

    private static float hintBarHeight() { return ImGui.getFontSize() + 10; }

    private void drawNetworkBoxes(ImDrawList dl, float mx, float my) {
        if (g().boxes == null) return;
        for (NetworkBox b : g().boxes) {
            float x0 = sx(b.x), y0 = sy(b.y), x1 = sx(b.x + b.width), y1 = sy(b.y + b.height);
            if (!visible(x0, y0, x1, y1, 8)) continue;
            boolean sel = b.id.equals(selectedBox);
            float r = 6 * Math.min(1f, zoom);
            float hdrH = Math.min(y1 - y0, BOX_HEADER * Math.max(0.55f, zoom));
            if (b.note != null) {                    // sticky note: one paper-coloured sheet with wrapped text
                dl.addRectFilled(x0, y0, x1, y1, Ui.c(b.color, 0.85f), r);
                dl.addRect(x0, y0, x1, y1, sel ? Ui.c(MubTheme.ACCENT) : Ui.c(0x11151E, 0.5f), r, ImDrawFlags.None, sel ? 2f : 1f);
                if (zoom >= 0.25f) {
                    int fontSize = Math.max(9, Math.round(ImGui.getFontSize() * Math.min(1.1f, zoom)));
                    float pad = 8 * Math.max(0.6f, zoom);
                    dl.pushClipRect(x0 + 2, y0 + 2, x1 - 2, y1 - 2, true);
                    float scale = fontSize / ImGui.getFontSize(), lineY = y0 + pad;
                    for (String line : wrap(b.note.isEmpty() ? "Double-click to write" : b.note, ((x1 - x0) - 2 * pad) / scale)) {
                        if (lineY > y1) break;
                        dl.addText(ImGui.getFont(), fontSize, x0 + pad, lineY, Ui.c(0x161B26, 0.95f), line);
                        lineY += fontSize * 1.15f;
                    }
                    dl.popClipRect();
                }
                float gs = Math.min(9f, (x1 - x0) * 0.2f);
                dl.addTriangleFilled(x1 - gs, y1, x1, y1, x1, y1 - gs, Ui.c(0x161B26, 0.45f));
                if (hovered && mode == Mode.IDLE) {
                    int mask = boxResizeMask(b, mx, my);
                    if (mask != 0) applyResizeCursor(mask);
                }
                continue;
            }
            dl.addRectFilled(x0, y0, x1, y1, Ui.c(b.color, 0.16f), r);
            dl.addRectFilled(x0, y0, x1, y0 + hdrH, Ui.c(b.color, sel ? 0.56f : 0.40f), r, ImDrawFlags.RoundCornersTop);
            int border = sel ? Ui.c(MubTheme.ACCENT) : Ui.c(b.color, 0.78f);
            dl.addRect(x0, y0, x1, y1, border, r, ImDrawFlags.None, sel ? 2f : 1.2f);
            if (zoom >= 0.25f) {
                int fontSize = Math.max(10, Math.round(ImGui.getFontSize() * Math.min(1.05f, zoom)));
                dl.pushClipRect(x0 + 6, y0, x1 - 6, y0 + hdrH, true);
                dl.addText(ImGui.getFont(), fontSize, x0 + 8 * Math.max(0.6f, zoom), y0 + (hdrH - fontSize) * 0.5f,
                        Ui.c(MubTheme.FG, 0.95f), b.title);
                dl.popClipRect();
            }
            // subtle corner resize indicator
            float gSize = Math.min(9f, (x1 - x0) * 0.2f);
            dl.addTriangleFilled(x1 - gSize, y1, x1, y1, x1, y1 - gSize, Ui.c(b.color, 0.7f));
            if (hovered && mode == Mode.IDLE) {
                int mask = boxResizeMask(b, mx, my);
                if (mask != 0) applyResizeCursor(mask);
                else if (nodeAt((mx - ox) / zoom, (my - oy) / zoom) == null && boxGrabAt(mx, my) == b) ImGui.setMouseCursor(ImGuiMouseCursor.ResizeAll);
            }
        }
    }

    private static void applyResizeCursor(int mask) {
        boolean lr = (mask & 3) != 0, tb = (mask & 12) != 0;
        if (lr && tb) {
            boolean nwse = mask == (1 | 4) || mask == (2 | 8);
            ImGui.setMouseCursor(nwse ? ImGuiMouseCursor.ResizeNWSE : ImGuiMouseCursor.ResizeNESW);
        } else if (lr) {
            ImGui.setMouseCursor(ImGuiMouseCursor.ResizeEW);
        } else if (tb) {
            ImGui.setMouseCursor(ImGuiMouseCursor.ResizeNS);
        }
    }

    private void drawSocketTooltip(ImDrawList dl, float mx, float my) {
        String label = null;
        int col = MubTheme.ACCENT;
        String[] in = inputAt(mouseGX, mouseGY);
        if (in != null) {
            Node dst = node(in[0]);
            if (dst != null) {
                label = dst.socketLabel(in[1]);
                col = typeColor(dst.inputType(in[1]));
                GraphEvaluator.NodeError err = w.nodeError(dst);
                if (err != null && in[1].equals(err.socket)) { label = err.reason; col = MubTheme.ERR; }
            }
        } else {
            String out = outputAt(mouseGX, mouseGY);
            if (out != null) {
                Node src = node(out);
                if (src != null) {
                    label = src.op == Op.SEPARATE_XYZ ? String.valueOf("XYZ".charAt(sourceIndex(out))) : "Output";
                    col = typeColor(src.type());
                }
            } else if (mode == Mode.WIRE) {
                Node hoverNode = nodeAt(mouseGX, mouseGY);
                if (hoverNode != null && wireFrom != null) {
                    Node from = node(wireFrom);
                    if (from != null && hoverNode != from) {
                        String s = GraphEdits.socketFor(hoverNode, from.type());
                        if (s != null) {
                            label = "-> " + hoverNode.socketLabel(s);
                            col = typeColor(hoverNode.inputType(s));
                        }
                    }
                }
            }
        }
        if (label == null || label.isEmpty()) return;
        drawTip(dl, mx, my, label, col);
    }

    private void drawTip(ImDrawList dl, float mx, float my, String label, int col) {
        float padX = 7f, padY = 4f;
        float tw = ImGui.calcTextSize(label).x;
        float th = ImGui.getFontSize();
        float x0 = mx + 12f, y0 = my - th - 12f;
        dl.addRectFilled(x0, y0, x0 + tw + padX * 2, y0 + th + padY * 2, Ui.c(MubTheme.PANEL2, 0.96f), 4f);
        dl.addRect(x0, y0, x0 + tw + padX * 2, y0 + th + padY * 2, Ui.c(col, 0.9f), 4f);
        dl.addText(x0 + padX, y0 + padY, Ui.c(MubTheme.FG), label);
    }

    private void grid(ImDrawList dl) {
        float step = GRID * zoom;
        while (step < 10) step *= 4;
        int faint = Ui.c(MubTheme.LINE, .22f);
        float startX = winX + ((ox - winX) % step + step) % step, startY = winY + ((oy - winY) % step + step) % step;
        for (float x = startX; x < winX + winW; x += step) dl.addLine(x, winY, x, winY + winH, faint);
        for (float y = startY; y < winY + winH; y += step) dl.addLine(winX, y, winX + winW, y, faint);
    }

    /** A wire leaves an output downwards and enters an input from above. */
    static boolean wireRowsVisible(float ay, float by, float zoom, float top, float bottom) {
        float d = Math.max(24 * zoom, Math.abs(by - ay) * .5f);
        float pad = 4 * zoom + 4;
        return Math.max(ay + d, by) + pad >= top && Math.min(ay, by - d) - pad <= bottom;
    }

    private void wire(ImDrawList dl, float ax, float ay, float bx, float by, int color, float thickness) {
        float d = Math.max(24 * zoom, Math.abs(by - ay) * .5f);
        if (!visible(Math.min(ax, bx), Math.min(ay, by - d), Math.max(ax, bx), Math.max(ay + d, by), 4 * zoom + 4)) return;
        // Trim fully hidden halves of long wires before ImGui tessellates them.
        // De Casteljau subdivision preserves the exact curve, including upward loops.
        float cx = ax, cy = ay + d, dx = bx, dy = by - d;
        float pad = 4 * zoom + 4;
        for (int i = 0; i < 6 && (Math.abs(bx - ax) > 400 || Math.abs(by - ay) > 400); i++) {
            float ex = (ax + cx) / 2, ey = (ay + cy) / 2;
            float fx = (cx + dx) / 2, fy = (cy + dy) / 2;
            float gx = (dx + bx) / 2, gy = (dy + by) / 2;
            float hx = (ex + fx) / 2, hy = (ey + fy) / 2;
            float ix = (fx + gx) / 2, iy = (fy + gy) / 2;
            float mx = (hx + ix) / 2, my = (hy + iy) / 2;
            // X is monotone. Y can turn, so include both interior controls.
            boolean first = visible(Math.min(ax, mx), Math.min(Math.min(ay, ey), Math.min(hy, my)),
                    Math.max(ax, mx), Math.max(Math.max(ay, ey), Math.max(hy, my)), pad);
            boolean last = visible(Math.min(mx, bx), Math.min(Math.min(my, iy), Math.min(gy, by)),
                    Math.max(mx, bx), Math.max(Math.max(my, iy), Math.max(gy, by)), pad);
            if (first && last) break;
            if (!first && !last) return;
            if (first) {
                cx = ex; cy = ey; dx = hx; dy = hy; bx = mx; by = my;
            } else {
                ax = mx; ay = my; cx = ix; cy = iy; dx = gx; dy = gy;
            }
        }
        dl.addBezierCubic(ax, ay, cx, cy, dx, dy, bx, by, color, thickness * Math.max(.65f, zoom));
    }

    private void dashed(ImDrawList dl, float ax, float ay, float bx, float by, int color, float thickness) {
        if (!visible(Math.min(ax, bx), Math.min(ay, by), Math.max(ax, bx), Math.max(ay, by), 4)) return;
        float len = (float) Math.hypot(bx - ax, by - ay);
        float dash = Math.max(3f, 6f * zoom);
        int count = Math.min(400, (int) (len / dash));
        for (int i = 0; i < count; i += 2) {
            float t0 = (float) i / Math.max(1, count), t1 = (float) Math.min(i + 1, count) / Math.max(1, count);
            dl.addLine(ax + (bx - ax) * t0, ay + (by - ay) * t0, ax + (bx - ax) * t1, ay + (by - ay) * t1, color, thickness);
        }
    }

    private boolean visible(float left, float top, float right, float bottom, float padding) {
        return right + padding >= winX && bottom + padding >= winY
                && left - padding <= winX + winW && top - padding <= winY + winH;
    }

    private static float[] bezier(float ax, float ay, float bx, float by, float d, float t) {
        float u = 1 - t;
        float x = u * u * u * ax + 3 * u * u * t * ax + 3 * u * t * t * bx + t * t * t * bx;
        float y = u * u * u * ay + 3 * u * u * t * (ay + d) + 3 * u * t * t * (by - d) + t * t * t * by;
        return new float[]{x, y};
    }

    /** Hover text of the error badge under the pointer this frame, drawn after every node. */
    private String errorTip;

    private void node(ImDrawList dl, Node n, float mx, float my) {
        float x = sx(n.canvasX), y = sy(n.canvasY), H = GraphEdits.height(n) * zoom;
        // Width needs the dynamic socket list. Reject rows and the right edge first.
        float pad = 8 * zoom + 4;
        if (y + H + pad < winY || y - pad > winY + winH || x - pad > winX + winW) return;
        List<String> sockets = n.sockets();
        float W = GraphEdits.width(n, sockets.size()) * zoom;
        if (x + W + GraphEdits.LABEL_CLEARANCE * zoom + pad < winX) return;
        boolean isPicked = picked.contains(n.id), active = n == w.active(), flagged = w.flagged(n);
        if (n.op == Op.DOT) {                                              // a dot: a small circle in its type's colour
            float cx = x + W * 0.5f, cy = y + H * 0.5f, rad = W * 0.5f;
            dl.addCircleFilled(cx, cy, rad, Ui.c(typeColor(n.type()), n.bypassed ? 0.4f : 0.95f), 16);
            int ring = active ? Ui.c(MubTheme.ACCENT) : isPicked ? Ui.c(MubTheme.FG, .95f) : flagged ? Ui.c(0x28D7B0) : Ui.c(0x141822, 0.85f);
            dl.addCircle(cx, cy, rad, ring, 16, active || isPicked || flagged ? 2.2f : 1.1f);
            return;
        }
        boolean isGeo = GraphEdits.previewable(n.type());
        float flagW = isGeo ? GraphEdits.FLAG_W * zoom : 0f;
        float bodyW = W - flagW;
        float r = 6f * zoom;
        int fill = n.color != null ? n.color : pillColor(n.op);

        if (n.assembly != null) {
            dl.addRectFilled(x + 3.5f * zoom, y + 3.5f * zoom, x + W + 3.5f * zoom, y + H + 3.5f * zoom, Ui.c(fill, .45f), r);
        }
        dl.addRectFilled(x, y, x + W, y + H, Ui.c(fill, n.bypassed ? 0.32f : 0.96f), r);
        if (n.bypassed) {                    // Houdini's bypass flag: a yellow bar on the left of a faded node
            dl.addRectFilled(x, y, x + Math.max(3f, 4.5f * zoom), y + H, Ui.c(BYPASS), r, ImDrawFlags.RoundCornersLeft);
        }

        // Right-edge clickable display flag strip on geometry nodes
        if (isGeo) {
            boolean flagHover = hovered && zoom >= 0.45f && mx >= x + bodyW && mx <= x + W && my >= y && my <= y + H;
            int flagCol = flagged ? Ui.c(0x28D7B0, 0.98f)
                    : flagHover ? Ui.c(0x28D7B0, 0.45f)
                    : Ui.c(0x161B26, 0.35f);
            dl.addRectFilled(x + bodyW, y, x + W, y + H, flagCol, r, ImDrawFlags.RoundCornersRight);
            dl.addLine(x + bodyW, y + 1, x + bodyW, y + H - 1, Ui.c(0x11151E, 0.45f), 1f);
            if (flagged) {
                dl.addCircleFilled(x + bodyW + flagW * 0.5f, y + H * 0.5f, Math.min(3f * zoom, flagW * 0.28f), Ui.c(0x0B1519));
            }
        }

        int border = active ? Ui.c(MubTheme.ACCENT) : isPicked ? Ui.c(MubTheme.FG, .95f) : flagged ? Ui.c(0x28D7B0)
                : n.bypassed ? Ui.c(BYPASS, 0.9f) : Ui.c(0x141822, 0.85f);
        float borderThick = active || isPicked ? 2.2f : flagged ? 1.8f : 1.1f;
        dl.addRect(x, y, x + W, y + H, border, r, ImDrawFlags.None, borderThick);
        GraphEvaluator.NodeError err = w.nodeError(n);
        if (err != null) {
            float halo = Math.max(2f, 3f * zoom);
            dl.addRect(x - halo, y - halo, x + W + halo, y + H + halo, Ui.c(MubTheme.ERR, 0.9f), r + halo, ImDrawFlags.None, 2f);
        }

        if (zoom < 0.22f) return; // Overview keeps selection, flags and errors.

        // Crisp dark Lucide icon centered inside pill body
        if (zoom >= 0.22f) {
            float iconR = Math.min(H * 0.36f, bodyW * 0.26f);
            int ink = luminance(fill) < 0.42f ? Ui.c(0xF2F4F8, 0.95f) : Ui.c(0x11151E, 0.92f);
            EditorIcons.draw(dl, icon(n.op), x + bodyW * 0.5f, y + H * 0.5f, iconR, ink);
        }

        // Socket dots along top and bottom edges
        float dotR = Math.max(2f, 3.6f * zoom);
        for (int i = 0; i < sockets.size(); i++) {
            String s = sockets.get(i);
            float cx = x + bodyW * (i + .5f) / sockets.size();
            int c = Ui.c(typeColor(n.inputType(s)));
            if (n.inputs.containsKey(s)) {
                dl.addCircleFilled(cx, y, dotR, c);
            } else if (n.refs.containsKey(s)) {
                // A relative reference stands in for a wire: a diamond in the accent colour
                float d = dotR * 1.35f;
                dl.addQuadFilled(cx, y - d, cx + d, y, cx, y + d, cx - d, y, Ui.c(MubTheme.ACCENT));
            } else {
                dl.addCircleFilled(cx, y, dotR, Ui.c(MubTheme.BG));
                dl.addCircle(cx, y, dotR, c, 12, Math.max(1f, 1.4f * zoom));
            }
            if (err != null && s.equals(err.socket)) {                     // the input to blame
                float ring = dotR + Math.max(2.5f, 3f * zoom);
                dl.addCircleFilled(cx, y, ring, Ui.c(MubTheme.ERR, 0.28f), 16);
                dl.addCircle(cx, y, ring, Ui.c(MubTheme.ERR), 16, 2f);
            }
        }

        // Error badge on the top-right corner; hover it for the message
        if (err != null) {
            float br = Math.max(7f, 8f * zoom), bx = x + W, by = y;
            dl.addCircleFilled(bx, by, br + 1.5f, Ui.c(MubTheme.BG), 20);
            dl.addCircleFilled(bx, by, br, Ui.c(MubTheme.ERR), 20);
            int fs = Math.max(9, Math.round(br * 1.5f));
            float tw = ImGui.calcTextSize("!").x * fs / ImGui.getFontSize();
            dl.addText(ImGui.getFont(), fs, bx - tw * 0.5f, by - fs * 0.5f, Ui.c(0xFFFFFF), "!");
            if (hovered && Math.hypot(mx - bx, my - by) <= br + 2f) errorTip = err.getMessage();
        }
        float font = ImGui.getFontSize() * zoom;
        for (int i = 0; i < outputCount(n); i++) {
            float cx = x + bodyW * (i + .5f) / outputCount(n), cy = y + H;
            dl.addCircleFilled(cx, cy, dotR + 0.8f * zoom, Ui.c(MubTheme.BG));
            dl.addCircleFilled(cx, cy, dotR, Ui.c(typeColor(n.type())));
            if (n.op == Op.SEPARATE_XYZ && zoom >= 0.55f && !n.collapsed) {
                String axis = "XYZ".substring(i, i + 1);
                int sz = Math.max(8, Math.round(font * .75f));
                dl.addText(ImGui.getFont(), sz, cx - sz * .28f, cy + 4 * zoom, Ui.c(MubTheme.DIM), axis);
            }
        }

        // Field nodes: a thumbnail of the field left of the pill, from the last evaluation
        if (n.type() == Type.FIELD && !n.collapsed && zoom >= 0.3f) {
            Field.Image image = w.fieldImage(n);
            if (image != null) {
                float ts = 54f * zoom, tx = x - ts - 8f * zoom, ty = y + H * 0.5f - ts * 0.5f;
                FieldPreview.draw(dl, tx, ty, ts, image, 32, w.statsStale() ? 0.5f : 0.95f);
                dl.addRect(tx, ty, tx + ts, ty + ts, flagged ? Ui.c(0x28D7B0) : Ui.c(0x141822, 0.9f), 2f * zoom, ImDrawFlags.None,
                        flagged ? 1.8f : 1.1f);
            }
        }

        // External type + name labels placed to the right of the pill (Houdini style)
        if (zoom >= 0.25f) {
            float lx = x + W + 8f * zoom;
            int nameSz = Math.max(9, Math.round(font * 0.92f));
            int metaSz = Math.max(8, Math.round(font * 0.78f));
            GraphEvaluator.NodeStats stats = showInfo ? w.stats(n) : null;
            if (n.collapsed) {
                dl.addText(ImGui.getFont(), nameSz, lx, y + (H - nameSz) * 0.5f,
                        Ui.c(flagged ? MubTheme.OK : n.bypassed ? MubTheme.DIM : MubTheme.FG), n.name);
            } else {
                String meta = n.bypassed ? "bypassed · " + summary(n) : summary(n);
                float totalTextH = metaSz + nameSz + 1f * zoom;
                float ty = y + (H - totalTextH) * 0.5f;
                dl.addText(ImGui.getFont(), metaSz, lx, ty, Ui.c(MubTheme.DIM, 0.9f), meta);
                dl.addText(ImGui.getFont(), nameSz, lx, ty + metaSz + 1f * zoom,
                        Ui.c(flagged ? MubTheme.OK : n.bypassed ? MubTheme.DIM : MubTheme.FG), n.name);
                if (stats != null && showInfo && zoom >= 0.45f) {
                    float iy = ty + metaSz + nameSz + 3f * zoom;
                    float alpha = w.statsStale() ? 0.45f : 0.9f;
                    String counts = infoCounts(stats);
                    if (!counts.isEmpty()) {
                        dl.addText(ImGui.getFont(), metaSz, lx, iy, Ui.c(MubTheme.DIM, alpha), counts + "   ");
                        lx += ImGui.calcTextSizeX(counts + "   ") * metaSz / ImGui.getFontSize();
                    }
                    dl.addText(ImGui.getFont(), metaSz, lx, iy, Ui.c(timeColor(stats.nanos()), alpha), time(stats.nanos()));
                }
            }
        }
    }

    /** "1,234 blocks · 12×8×5" for geometry, "40 points" for locations, empty for values. */
    static String infoCounts(GraphEvaluator.NodeStats s) {
        if (s.geometry()) {
            String text = String.format(Locale.ROOT, "%,d %s", s.blocks(), s.blocks() == 1 ? "block" : "blocks");
            if (s.bounds() != null) {
                var size = s.bounds().size();
                text += " · " + size.x() + "×" + size.y() + "×" + size.z();
            }
            return text;
        }
        if (s.points() >= 0) return String.format(Locale.ROOT, "%,d %s", s.points(), s.points() == 1 ? "point" : "points");
        return "";
    }

    static String time(long nanos) {
        double ms = nanos / 1e6;
        if (ms < 0.1) return "<0.1 ms";
        if (ms < 10) return String.format(Locale.ROOT, "%.1f ms", ms);
        if (ms < 1000) return String.format(Locale.ROOT, "%.0f ms", ms);
        return String.format(Locale.ROOT, "%.2f s", ms / 1000);
    }

    /** Dim when cheap, amber from 50 ms, red from 250 ms, so the slow node stands out. */
    private static int timeColor(long nanos) {
        long ms = nanos / 1_000_000;
        return ms >= 250 ? MubTheme.ERR : ms >= 50 ? 0xE0A040 : MubTheme.DIM;
    }


    private static float luminance(int rgb) {
        return (0.2126f * ((rgb >> 16) & 255) + 0.7152f * ((rgb >> 8) & 255) + 0.0722f * (rgb & 255)) / 255f;
    }

    private static float[] rgb(int c) {
        return new float[]{((c >> 16) & 255) / 255f, ((c >> 8) & 255) / 255f, (c & 255) / 255f};
    }

    private static int packed(float[] c) {
        int r = Math.round(Math.max(0, Math.min(1, c[0])) * 255), gr = Math.round(Math.max(0, Math.min(1, c[1])) * 255),
                b = Math.round(Math.max(0, Math.min(1, c[2])) * 255);
        return (r << 16) | (gr << 8) | b;
    }

    /** Records one undo step for a run of color changes made from the same popup. */
    private void colorChange(Runnable change) {
        if (!colorSnapshotTaken) { w.snapshot(); colorSnapshotTaken = true; }
        change.run();
    }

    /**
     * Swatch row plus a full picker with hex entry. Returns the chosen color, or null when nothing changed.
     * {@code reset} adds a button returning -1 to restore the default.
     */
    private Integer colorChooser(String id, int[] swatches, int current, String reset) {
        Integer chosen = null;
        for (int i = 0; i < swatches.length; i++) {
            if (i > 0) ImGui.sameLine();
            if (ImGui.colorButton("##" + id + i, new float[]{rgb(swatches[i])[0], rgb(swatches[i])[1], rgb(swatches[i])[2], 1f},
                    ImGuiColorEditFlags.NoTooltip, 18, 18)) chosen = swatches[i];
        }
        float[] col = rgb(current);
        ImGui.setNextItemWidth(200);
        if (ImGui.colorPicker3("##" + id + "-picker", col,
                ImGuiColorEditFlags.NoSidePreview | ImGuiColorEditFlags.DisplayHex | ImGuiColorEditFlags.PickerHueBar)) chosen = packed(col);
        if (reset != null && ImGui.button(reset + "##" + id + "-reset")) chosen = -1;
        return chosen;
    }

    private static String icon(Op op) {
        return switch (op) {
            case SHAPE, STAIR_FLIGHT -> "shape";
            case BLOCK, BLOCK_STATE -> "object";
            case ASSEMBLY -> "assembly";
            case REPEAT -> "sync";
            case RANDOM -> "explode";
            case GEOMETRY_INPUT, NUMBER_INPUT, VECTOR_INPUT, SURFACE_INPUT, POINTS_INPUT, BLOCK_STATE_INPUT -> "input";
            case OUTPUT -> "flag";
            case NUMBER -> "number";
            case ADD -> "plus";
            case SUBTRACT -> "minus";
            case MULTIPLY -> "close";
            case DIVIDE -> "divide";
            case MATH -> "math";
            case TRANSFORM, VECTOR, COMPONENT -> "move";
            case VECTOR_MATH, VECTOR_MEASURE -> "vector";
            case SEPARATE_XYZ -> "separate";
            case SOURCE -> "folder";
            case EDIT -> "brush";
            case ARRAY -> "array";
            case ALIGN_TOP -> "align";
            case MERGE -> "combine";
            case CUT -> "cutter";
            case CLIP -> "clip";
            case BOUNDS, SURFACE, MASK -> "areas";
            case SCATTER -> "loose";
            case INSTANCE, CURVE_INSTANCE -> "instance";
            case CURVE_INPUT -> "input";
            case SWITCH -> "separate";
            case NULL, DOT -> "input";
            case OBJECT_MERGE -> "link";
            case MIRROR -> "mirror";
            case SYMMETRY_ARRAY -> "rotate";
            case GROUP -> "group";
            case BLAST -> "trash";
            case REPLACE, SET_PROPERTY -> "brush";
            case ASSIGN_ROLE, SHELL -> "box";
            case CURVE, CURVE_LINE, CURVE_CIRCLE -> "shape";
            case CURVE_POINTS -> "loose";
            case CURVE_BLOCKS -> "brush";
            case NOISE -> "map";
            case FIELD_MATH -> "math";
            case FIELD_REMAP -> "arrange";
            case SAMPLE_FIELD -> "cursor";
            case FILTER_POINTS -> "loose";
            case PAINT_BY_FIELD -> "brush";
            case FIELD_INPUT -> "input";
            case PYTHON -> "python";
            case GUIDE -> "arrange";
            case HANDLE, HANDLE_OUTPUT -> "cursor";
            case VALIDATE, VALIDATION_GATE -> "flag";
            case CURVE_MEASURE -> "number";
            case CURVE_SAMPLE -> "vector";
            case CURVE_TRIM -> "clip";
        };
    }

    private static String summary(Node n) {
        String op = WorkbenchWindow.label(n.op);
        String detail = switch (n.op) {
            case SHAPE -> n.shape.displayName;
            case BLOCK, BLOCK_STATE, BLOCK_STATE_INPUT -> n.inputs.containsKey("block") ? "" : n.block.replace("minecraft:", "");
            case SOURCE -> Path.of(n.path.isEmpty() ? "?" : n.path).getFileName().toString();
            case ARRAY -> n.count + " x " + n.vector.format();
            case TRANSFORM -> transformSummary(n);
            case ALIGN_TOP -> (n.alignmentSide == null ? AlignmentSide.TOP : n.alignmentSide).label;
            case MERGE -> n.mergeInputs >= 2 ? n.mergeInputs + " inputs" : "";
            case CLIP -> (n.clipMode == null ? ClipMode.AXES : n.clipMode).label;
            case MATH -> NodeMath.label(n.math);
            case VECTOR_MATH -> NodeMath.label(n.vectorMath);
            case VECTOR_MEASURE -> NodeMath.label(n.vectorMeasure);
            case NUMBER, NUMBER_INPUT -> (n.integer ? "int " : "") + (n.refs.containsKey(NodeRefs.VALUE) ? (NodeRefs.isExpression(n.refs.get(NodeRefs.VALUE)) ? "expr" : "ref") : Vec3d.fmt(n.integer ? Math.rint(n.value) : n.value));
            case ADD, SUBTRACT, MULTIPLY, DIVIDE -> n.inputs.size() < 2 ? Vec3d.fmt(n.value) : "";
            case GROUP -> n.group + (n.match.isBlank() ? "" : " · " + n.match.replace("minecraft:", "")) + (n.value < 100 ? " · " + Vec3d.fmt(n.value) + "%" : "");
            case BLAST -> (n.keepOnly ? "keep " : "delete ") + (n.group.isBlank() ? "all" : n.group);
            case REPLACE -> (n.match.isBlank() ? "all" : n.match.replace("minecraft:", "")) + " → "
                    + (n.inputs.containsKey("block") ? "" : n.block.replace("minecraft:", "")) + (n.value < 100 ? " · " + Vec3d.fmt(n.value) + "%" : "");
            case MIRROR -> "xyz".charAt(Math.clamp(n.axis, 0, 2)) + (n.keep ? "" : " · copy only")
                    + (n.pivotCenter ? " @ center" : n.usePivot ? " @ " + n.pivot.format() : "");
            case SYMMETRY_ARRAY -> (n.symmetryMode == null ? SymmetryMode.ROTATE_4 : n.symmetryMode).label
                    + (n.pivotCenter ? " @ center" : n.inputs.containsKey("pivot") || n.refs.containsKey("pivot") ? "" : " @ " + n.pivot.format());
            case ASSIGN_ROLE -> n.role.name();
            case SHELL -> n.fillInside ? "fill" : "hollow " + n.thickness;
            case OBJECT_MERGE -> n.path.isBlank() ? "?" : n.path;
            case NULL -> n.switchType == Type.GEOMETRY ? "" : n.switchType.name().toLowerCase(Locale.ROOT).replace('_', ' ');
            case SWITCH -> n.switchType.name().toLowerCase(Locale.ROOT).replace('_', ' ')
                    + (n.inputs.containsKey("index") || n.refs.containsKey("index") ? "" : " · " + (int) Math.round(n.value));
            case CURVE -> n.curvePoints.size() + " points" + (n.curveSmooth ? " smooth" : "") + (n.curveClosed ? " closed" : "");
            case CURVE_CIRCLE -> "r " + Vec3d.fmt(n.value) + (Math.abs(n.mathC) < 360 ? " · " + Vec3d.fmt(n.mathC) + "°" : "");
            case CURVE_POINTS, CURVE_INSTANCE -> "every " + Vec3d.fmt(n.value);
            case CURVE_BLOCKS -> n.inputs.containsKey("block") ? "" : n.block.replace("minecraft:", "");
            case VECTOR -> n.vector.format();
            case BOUNDS -> n.measure;
            case COMPONENT, SURFACE -> "xyz".charAt(Math.clamp(n.axis, 0, 2)) + "";
            case SCATTER -> n.count + " points" + (n.inputs.containsKey("spacing") || n.refs.containsKey("spacing") || n.value <= 1 ? "" : " · " + Vec3d.fmt(n.value) + " apart")
                    + (n.inputs.containsKey("density") ? " · density" : "");
            case MASK -> maskSummary(n);
            case NOISE -> n.noise.label.toLowerCase(Locale.ROOT) + (n.inputs.containsKey("scale") ? "" : " · " + Vec3d.fmt(n.noiseScale))
                    + (n.noiseRidged ? " ridged" : "") + (n.noiseFlat ? " flat" : "");
            case FIELD_MATH -> n.fieldCombine.label.toLowerCase(Locale.ROOT);
            case FIELD_REMAP -> n.fieldRemap.label.toLowerCase(Locale.ROOT) + (n.fieldInvert ? " inverted" : "");
            case FILTER_POINTS -> n.fieldChance ? "chance" : n.inputs.containsKey("threshold") ? "" : "≥ " + Vec3d.fmt(n.value);
            case PAINT_BY_FIELD -> n.paint.size() + " entries";
            case PYTHON -> PythonNode.summary(n.code);
            case GUIDE -> n.guide == null ? "" : n.guide.kind.label.toLowerCase(Locale.ROOT);
            case HANDLE -> n.handle == null ? "" : n.handle.kind.label.toLowerCase(Locale.ROOT)
                    + (n.handle.binds.isEmpty() && n.handle.kind != Handle.Kind.CURVE && n.handle.kind != Handle.Kind.CONNECTION ? " · not bound" : "");
            case VALIDATE -> n.check == null ? "" : n.check.kind.label.toLowerCase(Locale.ROOT);
            case VALIDATION_GATE -> n.check == null ? "" : "stops on " + n.check.gate.label.toLowerCase(Locale.ROOT);
            case CURVE_MEASURE, CURVE_SAMPLE -> n.measure.replace('_', ' ');
            case EDIT -> n.edits.size() + " strokes";
            case ASSEMBLY -> n.assembly.nodes.size() + " nodes";
            case REPEAT -> (n.inputs.containsKey("count") ? "" : n.count + " x ") + (n.feedback ? "feedback" : "merged");
            case RANDOM -> n.inputs.containsKey("min") || n.inputs.containsKey("max") ? ""
                    : Vec3d.fmt(n.mathA) + " to " + Vec3d.fmt(n.value) + (n.randomInteger ? " int" : "");
            case SET_PROPERTY -> {
                String id = n.inputs.containsKey("block") || n.block.isBlank() ? "" : "→ " + n.block.replace("minecraft:", "");
                String props = n.properties == null || n.properties.isBlank() ? "" : n.properties;
                yield id.isEmpty() ? props : props.isEmpty() ? id : id + " · " + props;
            }
            case STAIR_FLIGHT -> n.stairSteps + " x " + n.stairWidth + " · "
                    + (n.stairFacing == null || n.stairFacing.isBlank() ? "east" : n.stairFacing)
                    + (n.stairSolid ? "" : " · open");
            default -> "";
        };
        return detail.isEmpty() ? op : op + " · " + detail;
    }

    private static String maskSummary(Node n) {
        String blocks = n.pattern == null || n.pattern.isBlank() ? "any block" : n.pattern.replace("minecraft:", "");
        if (blocks.length() > 24) blocks = blocks.substring(0, 23) + "…";
        String faces = BlockMask.facesLabel(n.faces);
        boolean clearanceWired = n.inputs.containsKey("clearance") || n.refs.containsKey("clearance");
        return (n.invertMask ? "not " : "") + blocks + " · " + faces
                + (clearanceWired ? "" : " · " + (int) Math.round(n.value) + " clear");
    }

    private static String transformSummary(Node n) {
        String offset = n.vector.format();
        var rotation = new GridRotation(n.turnsX, n.turns, n.turnsZ);
        String base = rotation.equals(GridRotation.NONE) ? offset
                : offset + " / " + rotation.x() * 90 + "° " + rotation.y() * 90 + "° " + rotation.z() * 90 + "°";
        if (n.pivotCenter) return base + " @ center";
        if (n.usePivot || n.inputs.containsKey("pivot") || n.refs.containsKey("pivot")) return base + " @ " + n.pivot.format();
        return base;
    }

    // ------------------------------------------------------------------ mouse

    private void mouse(float mx, float my) {
        var io = ImGui.getIO();
        boolean ctrl = io.getKeyCtrl(), shift = io.getKeyShift(), alt = io.getKeyAlt();
        boolean zoomMod = ctrl || io.getKeySuper();

        float wheelY = io.getMouseWheel();
        float wheelX = io.getMouseWheelH();
        if (hovered && (wheelY != 0 || wheelX != 0)) {
            if (trackpadNav) {
                if (zoomMod && wheelY != 0) {
                    zoomAt(mx, my, (float) Math.pow(1.12, wheelY));
                } else {
                    float dir = invertTrackpadPan ? -1f : 1f;
                    panX += wheelX * 48f * dir;
                    panY += wheelY * 48f * dir;
                }
            } else {
                if (ctrl && wheelY != 0) panX += wheelY * 60f;
                else if (shift && wheelY != 0) panY += wheelY * 60f;
                else if (wheelY != 0) zoomAt(mx, my, (float) Math.pow(1.15, wheelY));
                if (wheelX != 0) panX += wheelX * 48f;
            }
        }

        if (ImGui.isMouseDown(2) && (panning || panZooming || hovered && ImGui.isMouseClicked(2))) {
            if (ImGui.isMouseClicked(2)) {
                panAnchorX = mx;
                panAnchorY = my;
                panZooming = zoomMod;
                panning = !zoomMod;
            }
            if (panZooming) {
                if (io.getMouseDelta().y != 0) zoomAt(panAnchorX, panAnchorY, (float) Math.pow(1.01, -io.getMouseDelta().y));
            } else {
                panX += io.getMouseDelta().x;
                panY += io.getMouseDelta().y;
            }
        } else {
            panning = false;
            panZooming = false;
        }

        switch (mode) {
            case GRAB -> {
                applyMove();
                if (ImGui.isMouseClicked(0)) confirmMove();
                else if (ImGui.isMouseClicked(1)) cancelMove();
            }
            case IDLE, BOX_ARMED, NETBOX_ARMED -> {
                if (hovered && ImGui.isMouseClicked(0)) leftPress(mx, my, ctrl, shift, alt);
                else if (hovered && ImGui.isMouseClicked(1)) {
                    pressX = mx; pressY = my; pressGX = mouseGX; pressGY = mouseGY;
                    Node start = nodeAt(mouseGX, mouseGY);
                    if (start != null && (alt || ctrl && shift)) {
                        pressNode = start.id;
                        pressShift = shift;
                        mode = alt ? Mode.LAZY_LINK : Mode.LAZY_MERGE;
                    } else if (ctrl) beginKnife(mx, my, false);
                    else mode = Mode.RIGHT;
                }
            }
            case KNIFE_ARMED -> { if (hovered && ImGui.isMouseClicked(0)) beginKnife(mx, my, true); }
            case LAZY_LINK, LAZY_MERGE -> {
                if (!ImGui.isMouseDown(1)) {
                    Node from = node(pressNode), to = nodeAt(mouseGX, mouseGY);
                    if (hovered && from != null && to != null && from != to) {
                        if (mode == Mode.LAZY_MERGE) merge(from, to);
                        else if (pressShift) { choiceFrom = from.id; choiceTo = to.id; chooseInput = true; }
                        else connect(from, to, GraphEdits.socketFor(to, from.type()));
                    }
                    mode = Mode.IDLE;
                }
            }
            case PRESS -> {
                if (!ImGui.isMouseDown(0)) {
                    Node n = node(pressNode);
                    if (n != null && !pressShift && picked.size() > 1) select(n);
                    mode = Mode.IDLE;
                } else if (Math.hypot(mx - pressX, my - pressY) > 4) {
                    float gx = mouseGX, gy = mouseGY;
                    mouseGX = pressGX; mouseGY = pressGY;
                    beginMove(Mode.MOVE, true);
                    mouseGX = gx; mouseGY = gy;
                }
            }
            case MOVE -> {
                applyMove();
                if (!ImGui.isMouseDown(0)) confirmMove();
            }
            case NETBOX_MOVE -> {
                applyBoxMove(ctrl);
                if (!ImGui.isMouseDown(0)) mode = Mode.IDLE;
            }
            case NETBOX_GRAB -> {
                applyBoxMove(ctrl);
                if (ImGui.isMouseClicked(0)) mode = Mode.IDLE;
                else if (ImGui.isMouseClicked(1)) cancelBoxMove();
            }
            case NETBOX_RESIZE -> {
                NetworkBox b = box(selectedBox);
                if (b != null && boxStart != null) {
                    float dx = mouseGX - pressGX, dy = mouseGY - pressGY;
                    float x0 = boxStart[0], y0 = boxStart[1], x1 = x0 + boxStart[2], y1 = y0 + boxStart[3];
                    float minW = 140f, minH = 90f;
                    if ((resizeEdges & 1) != 0) x0 = Math.min(x1 - minW, x0 + dx);
                    if ((resizeEdges & 2) != 0) x1 = Math.max(x0 + minW, x1 + dx);
                    if ((resizeEdges & 4) != 0) y0 = Math.min(y1 - minH, y0 + dy);
                    if ((resizeEdges & 8) != 0) y1 = Math.max(y0 + minH, y1 + dy);
                    b.x = x0; b.y = y0; b.width = x1 - x0; b.height = y1 - y0;
                }
                if (!ImGui.isMouseDown(0)) {
                    if (b != null) GraphEdits.refreshAfterResize(g(), b);
                    mode = Mode.IDLE;
                }
            }
            case NETBOX_DRAW -> {
                if (!ImGui.isMouseDown(0)) {
                    float x0 = Math.min(pressGX, mouseGX), x1 = Math.max(pressGX, mouseGX);
                    float y0 = Math.min(pressGY, mouseGY), y1 = Math.max(pressGY, mouseGY);
                    if (x1 - x0 >= 60f && y1 - y0 >= 40f) {
                        w.layoutEdit(() -> {
                            if (g().boxes == null) g().boxes = new ArrayList<>();
                            NetworkBox b = new NetworkBox("Group", x0, y0, x1 - x0, y1 - y0);
                            g().boxes.add(b);
                            List<Node> taken = new ArrayList<>();
                            for (Node inside : GraphEdits.nodesInside(g(), b)) {
                                NetworkBox owner = GraphEdits.ownerBox(g(), inside);
                                if (owner == null || owner.width * owner.height > b.width * b.height) taken.add(inside);
                            }
                            GraphEdits.claim(g(), b, taken);
                            selectedBox = b.id;
                            picked.clear();
                        });
                    }
                    mode = Mode.IDLE;
                }
            }
            case BOX -> {
                if (!ImGui.isMouseDown(0)) {
                    float x0 = Math.min(pressGX, mouseGX), x1 = Math.max(pressGX, mouseGX), y0 = Math.min(pressGY, mouseGY), y1 = Math.max(pressGY, mouseGY);
                    boolean drag = Math.hypot(mx - pressX, my - pressY) > 4;
                    if (!pressShift && !ctrl) { picked.clear(); selectedBox = null; }
                    if (drag) for (Node n : g().nodes) {
                        boolean inside = n.canvasX < x1 && n.canvasX + GraphEdits.width(n) > x0 && n.canvasY < y1 && n.canvasY + GraphEdits.height(n) > y0;
                        if (!inside) continue;
                        if (ctrl) picked.remove(n.id); else picked.add(n.id);
                    }
                    if (!picked.isEmpty() && (w.active() == null || !picked.contains(w.active().id))) w.setActive(node(picked.iterator().next()));
                    mode = Mode.IDLE;
                }
            }
            case WIRE -> { if (!ImGui.isMouseDown(0)) dropWire(); }
            case KNIFE -> {
                float[] last = knife.getLast();
                if (Math.hypot(mx - last[0], my - last[1]) > 6) knife.add(new float[]{mx, my});
                if (!ImGui.isMouseDown(knifeLeft ? 0 : 1)) { cut(); mode = Mode.IDLE; }
            }
            case RIGHT -> {
                if (!ImGui.isMouseDown(1)) {
                    mode = Mode.IDLE;
                    if (Math.hypot(mx - pressX, my - pressY) <= 5) {
                        Node n = nodeAt(pressGX, pressGY);
                        if (n != null) {
                            if (!picked.contains(n.id)) select(n); else w.setActive(n);
                            openNodeMenu = true;
                        } else {
                            NetworkBox hdr = boxGrabAt(pressX, pressY);
                            if (hdr != null) {
                                selectedBox = hdr.id;
                                picked.clear();
                                openBoxMenu = true;
                            } else {
                                addMenu(null, null, null);
                            }
                        }
                    }
                }
            }
        }
    }

    private void beginKnife(float x, float y, boolean leftButton) {
        knife.clear();
        knife.add(new float[]{x, y});
        knifeLeft = leftButton;
        mode = Mode.KNIFE;
    }

    private void merge(Node from, Node to) {
        if (from.op == Op.OUTPUT || to.op == Op.OUTPUT || from.type() != to.type()
                || from.type() != Type.GEOMETRY && from.type() != Type.NUMBER) {
            w.message("Combine two geometry or two number outputs");
            return;
        }
        if (from.type() == Type.GEOMETRY && to.op == Op.MERGE) {
            if (g().dependsOn(from, to.id)) { w.message("That wire would create a cycle."); return; }
            String slot = MergeInputs.appendSlotKey(to);
            if (slot == null) { w.message(to.name + " already has " + MAX_MERGE_INPUTS + " inputs"); return; }
            w.edit("Add merge input", () -> {
                MergeInputs.prepareSocket(to, slot);
                to.wire(slot, from);
                select(to);
            });
            return;
        }
        boolean geometry = from.type() == Type.GEOMETRY;
        w.edit(geometry ? "Merge geometry" : "Add numbers", () -> {
            Node combined = g().add(geometry ? Op.MERGE : Op.ADD, geometry ? "Merge" : "Add");
            combined.wire(geometry ? "upper" : "a", from).wire(geometry ? "lower" : "b", to);
            combined.canvasX = (GraphEdits.outputX(from) + GraphEdits.outputX(to) - GraphEdits.width(combined)) / 2;
            combined.canvasY = Math.max(GraphEdits.outputY(from), GraphEdits.outputY(to)) + 42;
            select(combined);
        });
    }

    private void leftPress(float mx, float my, boolean ctrl, boolean shift, boolean alt) {
        pressX = mx; pressY = my; pressGX = mouseGX; pressGY = mouseGY; pressShift = shift;
        if (mode == Mode.BOX_ARMED) { mode = Mode.BOX; return; }
        if (mode == Mode.NETBOX_ARMED) { mode = Mode.NETBOX_DRAW; return; }

        Node flagHit = flagStripAt(mouseGX, mouseGY);
        if (flagHit != null && !ctrl && !shift && !alt) {
            select(flagHit);
            w.preview(flagHit);
            return;
        }

        Node hit = nodeAt(mouseGX, mouseGY);
        if (ctrl && shift && hit != null) {
            select(hit);
            w.preview(hit);
            return;
        }
        if (alt && hit == null && insertDot(mx, my)) return;
        String out = outputAt(mouseGX, mouseGY);
        if (out != null) { wireFrom = out; wireTo = null; mode = Mode.WIRE; return; }
        String[] in = inputAt(mouseGX, mouseGY);
        if (in != null) {
            Node dst = node(in[0]);
            String src = dst.inputs.get(in[1]);
            if (src != null) {
                w.edit("Disconnect", () -> {
                    dst.inputs.remove(in[1]);
                    MergeInputs.trimTrailingUnused(dst);
                });
                wireFrom = src; wireTo = null;
            } else { wireFrom = null; wireTo = in[0]; wireSocket = in[1]; }
            mode = Mode.WIRE;
            return;
        }
        if (hit != null) {
            selectedBox = null;
            if (shift) {
                if (picked.contains(hit.id) && hit == w.active()) picked.remove(hit.id);
                else { picked.add(hit.id); w.setActive(hit); }
            } else {
                if (!picked.contains(hit.id)) select(hit);
                w.setActive(hit);
            }
            if (ImGui.isMouseDoubleClicked(0)) { w.openNode(hit); return; }
            pressNode = hit.id;
            mode = Mode.PRESS;
            return;
        }

        // Check network box resize edges first, then header drag
        if (g().boxes != null) {
            for (int i = g().boxes.size() - 1; i >= 0; i--) {
                NetworkBox b = g().boxes.get(i);
                int mask = boxResizeMask(b, mx, my);
                if (mask != 0) {
                    w.snapshot();
                    selectedBox = b.id;
                    picked.clear();
                    boxStart = new float[]{b.x, b.y, b.width, b.height};
                    resizeEdges = mask;
                    mode = Mode.NETBOX_RESIZE;
                    return;
                }
            }
            NetworkBox hdr = boxGrabAt(mx, my);
            if (hdr != null) {
                selectedBox = hdr.id;
                picked.clear();
                if (ImGui.isMouseDoubleClicked(0)) {
                    if (hdr.note != null) openNoteEditor(hdr);
                    else { boxRename.set(hdr.title); openBoxRename = true; }
                    return;
                }
                beginBoxMove(hdr, Mode.NETBOX_MOVE);
                return;
            }
        }

        selectedBox = null;
        mode = Mode.BOX;
    }

    private void dropWire() {
        mode = Mode.IDLE;
        if (wireFrom != null) {
            Node from = node(wireFrom);
            if (from == null) return;
            String[] in = inputAt(mouseGX, mouseGY);
            Node target = in != null ? node(in[0]) : nodeAt(mouseGX, mouseGY);
            if (target == null) {
                if (hovered) addMenu(wireFrom, null, null);
                return;
            }
            if (target == from) return;
            String socket = in != null ? in[1] : GraphEdits.socketFor(target, from.type());
            connect(wireFrom, target, socket);
        } else {
            Node to = node(wireTo);
            if (to == null) return;
            String wire = outputAt(mouseGX, mouseGY);
            Node from = wire == null ? nodeAt(mouseGX, mouseGY) : node(wire);
            if (from == null) {
                if (hovered) addMenu(null, to.id, wireSocket);
                return;
            }
            if (from != to) connect(wire == null ? from.id : wire, to, wireSocket);
        }
    }

    private void connect(Node from, Node to, String socket) {
        connect(from.id, to, socket);
    }

    private void connect(String wire, Node to, String socket) {
        Node from = node(wire);
        if (socket == null) {
            if (to.op == Op.MERGE && from.type() == Type.GEOMETRY && to.mergeInputs >= MAX_MERGE_INPUTS)
                w.message(to.name + " already has all " + MAX_MERGE_INPUTS + " geometry inputs");
            else w.message("No input of " + to.name + " takes " + from.type().name().toLowerCase(Locale.ROOT));
            return;
        }
        if (from.op == Op.OUTPUT) { w.message("The assembly output has no output socket"); return; }
        if (g().dependsOn(from, to.id)) { w.message("That wire would create a cycle."); return; }
        if (from.type() != to.inputType(socket)) { w.message(to.socketLabel(socket) + " needs " + to.inputType(socket).name().toLowerCase(Locale.ROOT)); return; }
        w.edit("Connect", () -> {
            MergeInputs.prepareSocket(to, socket);
            to.inputs.put(socket, wire);
        });
    }

    /** Ctrl right drag: removes every wire the stroke crosses. */
    /** Houdini's Alt click on a wire: puts a dot on it there, to reroute the wire. False when no wire is near. */
    private boolean insertDot(float mx, float my) {
        Node bestTo = null; String bestSocket = null; float best = 6f;
        for (Node n : g().nodes) for (var wire : n.inputs.entrySet()) {
            Node src = node(wire.getValue());
            int index = n.sockets().indexOf(wire.getKey());
            if (src == null || index < 0) continue;
            float ax = sx(GraphEdits.outputX(src, wire.getValue())), ay = sy(GraphEdits.outputY(src)), bx = sx(GraphEdits.inputX(n, index)), by = sy(n.canvasY);
            float d = Math.max(24 * zoom, Math.abs(by - ay) * .5f);
            for (int s = 0; s <= 32; s++) {
                float[] p = bezier(ax, ay, bx, by, d, s / 32f);
                float gap = (float) Math.hypot(p[0] - mx, p[1] - my);
                if (gap < best) { best = gap; bestTo = n; bestSocket = wire.getKey(); }
            }
        }
        if (bestTo == null) return false;
        Node to = bestTo; String socket = bestSocket, from = to.inputs.get(socket);
        float gx = mouseGX, gy = mouseGY;
        w.edit("Add dot", () -> {
            Node source = node(from);
            Node dot = g().add(Op.DOT, "Dot");
            dot.switchType = source.type();
            dot.canvasX = gx - GraphEdits.DOT / 2; dot.canvasY = gy - GraphEdits.DOT / 2;
            dot.inputs.put("input", from);
            to.inputs.put(socket, dot.id);
            select(dot);
        });
        return true;
    }

    private void cut() {
        Map<Node, List<String>> cuts = new LinkedHashMap<>();
        for (Node n : g().nodes) for (var wire : n.inputs.entrySet()) {
            Node src = node(wire.getValue());
            int index = n.sockets().indexOf(wire.getKey());
            if (src == null || index < 0) continue;
            float ax = sx(GraphEdits.outputX(src, wire.getValue())), ay = sy(GraphEdits.outputY(src)), bx = sx(GraphEdits.inputX(n, index)), by = sy(n.canvasY);
            float d = Math.max(24 * zoom, Math.abs(by - ay) * .5f);
            float[] prev = bezier(ax, ay, bx, by, d, 0);
            outer:
            for (int s = 1; s <= 24; s++) {
                float[] p = bezier(ax, ay, bx, by, d, s / 24f);
                for (int k = 1; k < knife.size(); k++)
                    if (crosses(prev, p, knife.get(k - 1), knife.get(k))) { cuts.computeIfAbsent(n, x -> new ArrayList<>()).add(wire.getKey()); break outer; }
                prev = p;
            }
        }
        if (!cuts.isEmpty()) w.edit("Cut links", () -> cuts.forEach((n, sockets) -> {
            sockets.forEach(n.inputs::remove);
            MergeInputs.trimTrailingUnused(n);
        }));
    }

    private static boolean crosses(float[] a, float[] b, float[] c, float[] d) {
        float d1 = cross(c, d, a), d2 = cross(c, d, b), d3 = cross(a, b, c), d4 = cross(a, b, d);
        return (d1 > 0) != (d2 > 0) && (d3 > 0) != (d4 > 0);
    }
    private static float cross(float[] o, float[] a, float[] b) { return (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0]); }

    // ------------------------------------------------------------------ menus

    private void addMenu(String from, String into, String socket) {
        addFrom = from; addInto = into; addSocket = socket;
        addGX = mouseGX; addGY = mouseGY;
        openAdd = true;
    }

    private static final List<Map.Entry<String, List<Op>>> CATEGORIES = List.of(
            Map.entry("Generate", List.of(Op.BLOCK, Op.SHAPE, Op.STAIR_FLIGHT)),
            Map.entry("Input", List.of(Op.NUMBER, Op.BLOCK_STATE)),
            Map.entry("Geometry", List.of(Op.EDIT, Op.TRANSFORM, Op.MIRROR, Op.SYMMETRY_ARRAY, Op.ARRAY, Op.ALIGN_TOP, Op.MERGE, Op.CUT, Op.CLIP, Op.ASSIGN_ROLE, Op.SHELL, Op.INSTANCE)),
            Map.entry("Measure", List.of(Op.BOUNDS)),
            Map.entry("Math", List.of(Op.MATH, Op.ADD, Op.SUBTRACT, Op.MULTIPLY, Op.DIVIDE, Op.RANDOM)),
            Map.entry("Vector", List.of(Op.VECTOR_MATH, Op.VECTOR_MEASURE, Op.SEPARATE_XYZ, Op.VECTOR, Op.COMPONENT)),
            Map.entry("Points", List.of(Op.SURFACE, Op.MASK, Op.SCATTER, Op.FILTER_POINTS)),
            Map.entry("Field", List.of(Op.NOISE, Op.FIELD_MATH, Op.FIELD_REMAP, Op.SAMPLE_FIELD, Op.PAINT_BY_FIELD)),
            Map.entry("Curve", List.of(Op.CURVE, Op.CURVE_LINE, Op.CURVE_CIRCLE, Op.CURVE_INSTANCE, Op.CURVE_POINTS, Op.CURVE_BLOCKS, Op.CURVE_TRIM, Op.CURVE_MEASURE, Op.CURVE_SAMPLE)),
            Map.entry("Groups", List.of(Op.GROUP, Op.BLAST, Op.REPLACE, Op.SET_PROPERTY)),
            Map.entry("Utility", List.of(Op.SWITCH, Op.NULL, Op.OBJECT_MERGE, Op.DOT, Op.PYTHON)),
            Map.entry("Assembly", List.of(Op.ASSEMBLY, Op.REPEAT, Op.GEOMETRY_INPUT, Op.NUMBER_INPUT, Op.VECTOR_INPUT, Op.SURFACE_INPUT, Op.POINTS_INPUT, Op.BLOCK_STATE_INPUT, Op.CURVE_INPUT, Op.FIELD_INPUT)));

    private boolean offered(Op op) {
        if (op.name().endsWith("_INPUT") && !w.inSubnet()
                && op != Op.NUMBER_INPUT && op != Op.VECTOR_INPUT && op != Op.BLOCK_STATE_INPUT) return false;
        if (addFrom != null) { Node from = node(addFrom); return from != null && GraphEdits.accepts(op, from.type()); }
        if (addInto != null) { Node to = node(addInto); return to != null && (op == Op.SWITCH || op == Op.NULL || op == Op.DOT || op.type == to.inputType(addSocket)) && op != Op.OUTPUT; }
        return true;
    }

    private void presetItems(String category) {
        for (NodePresets p : NodePresets.in(category)) if (offered(p.op()) && ImGui.menuItem(p.label())) add(p.op(), p::apply);
    }

    private void addPopup() {
        ImGui.textDisabled(addFrom != null || addInto != null ? "Add and wire" : "Add");
        if (ImGui.isWindowAppearing()) ImGui.setKeyboardFocusHere();
        ImGui.setNextItemWidth(250 * Ui.s());
        ImGui.inputTextWithHint("##wb-search", "Search nodes, math ops…", search);
        boolean submit = (ImGui.isItemActive() || ImGui.isItemDeactivated())
                && (ImGui.isKeyPressed(ImGuiKey.Enter) || ImGui.isKeyPressed(ImGuiKey.KeypadEnter));
        String query = search.get().strip();
        boolean showAssets = addFrom == null && addInto == null;
        if (query.isEmpty()) {
            for (var category : CATEGORIES) {
                var options = category.getValue().stream().filter(this::offered).toList();
                if (options.isEmpty() || !ImGui.beginMenu(category.getKey())) continue;
                for (Op op : options) {
                    if (ImGui.menuItem(WorkbenchWindow.title(op))) add(op, null);
                    // Houdini offers Integer next to Float: the same node with whole values
                    if ((op == Op.NUMBER || op == Op.NUMBER_INPUT) && ImGui.menuItem(op == Op.NUMBER ? "Integer" : "Integer input"))
                        add(op, n -> { n.integer = true; n.name = op == Op.NUMBER ? "Integer" : "Integer input"; });
                }
                presetItems(category.getKey());
                ImGui.endMenu();
            }
            for (String category : NodePresets.categories()) {
                if (NodePresets.in(category).stream().noneMatch(p -> offered(p.op())) || !ImGui.beginMenu(category)) continue;
                presetItems(category);
                ImGui.endMenu();
            }
            if (showAssets && ImGui.menuItem("Sticky note")) addNote();
            if (showAssets && ImGui.beginMenu("Assets")) {
                if (ImGui.menuItem("Asset library...")) w.showLibrary();
                ImGui.endMenu();
            }
            return;
        }

        var entries = new ArrayList<CommandSearch.Entry>();
        for (var category : CATEGORIES) {
            for (Op op : category.getValue()) if (offered(op)) {
                String searchContext = op == Op.NUMBER ? category.getKey() + " Number" : category.getKey();
                entries.add(new CommandSearch.Entry(WorkbenchWindow.title(op), searchContext, "", () -> add(op, null)));
            }
        }
        for (NodePresets p : NodePresets.ALL) if (offered(p.op())) entries.add(new CommandSearch.Entry(p.label(), p.category(), "", () -> add(p.op(), p::apply)));
        for (Op op : List.of(Op.NUMBER, Op.NUMBER_INPUT)) if (offered(op)) {
            String lbl = op == Op.NUMBER ? "Integer" : "Integer input";
            entries.add(new CommandSearch.Entry(lbl, "Input Int Whole number", "", () -> add(op, n -> { n.integer = true; n.name = lbl; })));
        }
        if (offered(Op.SWITCH)) for (Type t : List.of(Type.NUMBER, Type.VECTOR, Type.BLOCK_STATE, Type.CURVE, Type.FIELD)) {
            String lbl = "Switch · " + t.name().charAt(0) + t.name().substring(1).toLowerCase(Locale.ROOT).replace('_', ' ');
            entries.add(new CommandSearch.Entry(lbl, "Utility Switch", "", () -> add(Op.SWITCH, n -> { n.switchType = t; n.name = "Switch"; })));
        }
        if (offered(Op.NULL)) for (Type t : List.of(Type.NUMBER, Type.VECTOR, Type.BLOCK_STATE, Type.CURVE)) {
            String lbl = "Null · " + t.name().charAt(0) + t.name().substring(1).toLowerCase(Locale.ROOT).replace('_', ' ');
            entries.add(new CommandSearch.Entry(lbl, "Utility Null OUT", "", () -> add(Op.NULL, n -> { n.switchType = t; n.name = "Null"; })));
        }
        if (offered(Op.MATH)) {
            for (NodeMath.Scalar s : NodeMath.Scalar.values()) {
                String lbl = NodeMath.label(s);
                entries.add(new CommandSearch.Entry("Math · " + lbl, "Math " + s.category.label, "", () -> add(Op.MATH, n -> {
                    n.math = s;
                    n.name = lbl;
                })));
            }
        }
        if (offered(Op.VECTOR_MATH)) {
            for (NodeMath.Vector v : NodeMath.Vector.values()) {
                String lbl = NodeMath.label(v);
                entries.add(new CommandSearch.Entry("Vector · " + lbl, "Vector Math", "", () -> add(Op.VECTOR_MATH, n -> {
                    n.vectorMath = v;
                    n.name = lbl;
                })));
            }
        }
        if (showAssets) entries.add(new CommandSearch.Entry("Asset library...", "Assets", "", w::showLibrary));
        if (showAssets) entries.add(new CommandSearch.Entry("Sticky note", "Layout Note Comment", "", this::addNote));
        var matches = CommandSearch.rank(query, entries, 12);
        if (matches.isEmpty()) ImGui.textDisabled("No matching nodes");
        CommandSearch.Entry chosen = submit && !matches.isEmpty() ? matches.getFirst() : null;
        for (var match : matches) {
            if (ImGui.selectable(match.label(), match == matches.getFirst())) chosen = match;
        }
        if (chosen != null) {
            chosen.run().run();
            ImGui.closeCurrentPopup();
        }
    }

    private void menus() {
        if (chooseInput) { ImGui.openPopup("Choose input"); chooseInput = false; }
        if (ImGui.beginPopup("Choose input")) {
            Node from = node(choiceFrom), to = node(choiceTo);
            if (from != null && to != null) {
                var compatible = to.sockets().stream().filter(socket -> to.inputType(socket) == from.type()).toList();
                if (compatible.isEmpty()) ImGui.textDisabled("No compatible inputs");
                for (String socket : compatible)
                    if (ImGui.menuItem(to.socketLabel(socket) + "##" + socket)) connect(from, to, socket);
                if (to.op == Op.MERGE && from.type() == Type.GEOMETRY) {
                    String next = MergeInputs.nextFreeOrGrowSocket(to);
                    if (next != null && !compatible.contains(next)) {
                        if (ImGui.menuItem("Add " + to.socketLabel(next) + "##add-" + next)) connect(from, to, next);
                    }
                }
            }
            ImGui.endPopup();
        }
        if (openAdd) { ImGui.openPopup("##wb-add"); search.set(""); openAdd = false; }
        if (openNodeMenu) { ImGui.openPopup("##wb-node"); openNodeMenu = false; }
        if (openRename) { ImGui.openPopup("##wb-rename"); openRename = false; }
        if (openBoxMenu) { ImGui.openPopup("##wb-box"); openBoxMenu = false; }
        if (openBoxRename) { ImGui.openPopup("##wb-box-rename"); openBoxRename = false; }

        if (ImGui.beginPopup("##wb-add")) {
            addPopup();
            ImGui.endPopup();
        }
        if (ImGui.beginPopup("##wb-node")) {
            if (ImGui.isWindowAppearing()) colorSnapshotTaken = false;
            Node n = w.active();
            if (n == null) ImGui.closeCurrentPopup();
            else {
                ImGui.textDisabled(n.name);
                if (ImGui.menuItem("Rename", "F2")) { rename.set(n.name); openRename = true; }
                if (GraphEdits.previewable(n.type()) && ImGui.menuItem("Preview", "Ctrl Shift click")) w.preview(n);
                if (n.type() == Type.GEOMETRY && ImGui.menuItem("Bake this node...")) w.bake(n);
                if ((n.assembly != null || n.path.endsWith(".lasm")) && ImGui.menuItem("Enter assembly", "Tab")) w.openNode(n);
                ImGui.separator();
                if (ImGui.menuItem("Move", "G")) beginMove(Mode.GRAB, true);
                if (ImGui.menuItem("Duplicate", "Shift D")) duplicate();
                if (n.bypassable() && ImGui.menuItem(n.bypassed ? "Enable" : "Bypass", "Q")) toggleBypass();
                if (n.type() == Type.GEOMETRY && ImGui.menuItem("Template (ghost in preview)", "", n.template)) {
                    boolean t = !n.template; List<Node> nodes = pickedNodes();
                    w.edit(t ? "Template" : "Untemplate", () -> nodes.stream().filter(o -> o.type() == Type.GEOMETRY).forEach(o -> o.template = t));
                }
                if (n.bypassable() && ImGui.menuItem("Freeze result", "", n.frozen)) {
                    boolean f = !n.frozen; List<Node> nodes = pickedNodes();
                    w.edit(f ? "Freeze" : "Unfreeze", () -> nodes.stream().filter(Node::bypassable).forEach(o -> o.frozen = f));
                }
                if (ImGui.menuItem(n.collapsed ? "Expand" : "Collapse", "H")) { boolean c = !n.collapsed; w.layoutEdit(() -> pickedNodes().forEach(o -> o.collapsed = c)); }
                if (picked.size() >= 2 && ImGui.menuItem("Arrange selected", "L")) arrangeSelected();
                if (ImGui.menuItem("Wrap in network box", "Shift O")) triggerNetworkBox();
                NetworkBox owner = GraphEdits.ownerBox(g(), n);
                if (owner != null && ImGui.menuItem("Remove from network box")) {
                    List<Node> nodes = pickedNodes();
                    w.layoutEdit(() -> { for (NetworkBox b : g().boxes) if (b.members != null) nodes.forEach(o -> b.members.remove(o.id)); });
                }
                if (ImGui.beginMenu("Color")) {
                    Integer c = colorChooser("nodecol", NODE_COLORS, n.color != null ? n.color : pillColor(n.op), "Default color");
                    if (c != null) {
                        List<Node> nodes = pickedNodes();
                        Integer value = c == -1 ? null : c;
                        colorChange(() -> nodes.forEach(o -> o.color = value));
                    }
                    ImGui.endMenu();
                }
                if (ImGui.menuItem("Make links", "F")) { List<Node> nodes = pickedNodes(); w.edit("Make links", () -> GraphEdits.linkChain(g(), nodes)); }
                if (ImGui.menuItem("Group", "Ctrl G")) { List<Node> nodes = pickedNodes(); w.edit("Group", () -> select(GraphEdits.group(g(), nodes))); }
                if (n.op == Op.ASSEMBLY && ImGui.menuItem("Ungroup", "Ctrl Alt G")) w.edit("Ungroup", () -> {
                    List<Node> moved = GraphEdits.ungroup(g(), n);
                    picked.clear(); moved.forEach(m -> picked.add(m.id));
                });
                ImGui.separator();
                if (ImGui.menuItem("Dissolve", "Ctrl X")) { List<Node> nodes = pickedNodes(); w.edit("Dissolve", () -> GraphEdits.dissolve(g(), nodes)); keepPicked(); }
                if (ImGui.menuItem("Delete", "X")) { w.removeNodes(pickedNodes()); keepPicked(); }
            }
            ImGui.endPopup();
        }
        if (ImGui.beginPopup("##wb-rename")) {
            Node n = w.active();
            if (ImGui.isWindowAppearing()) ImGui.setKeyboardFocusHere();
            if (ImGui.inputText("##wb-rename-field", rename, ImGuiInputTextFlags.EnterReturnsTrue | ImGuiInputTextFlags.AutoSelectAll)) {
                String name = rename.get().trim();
                if (n != null && !name.isEmpty()) w.edit("Rename", () -> n.name = name);
                ImGui.closeCurrentPopup();
            }
            ImGui.endPopup();
        }
        if (ImGui.beginPopup("##wb-box")) {
            if (ImGui.isWindowAppearing()) colorSnapshotTaken = false;
            NetworkBox b = box(selectedBox);
            if (b == null) ImGui.closeCurrentPopup();
            else {
                ImGui.textDisabled(b.note != null ? "Sticky note" : b.title);
                if (b.note != null) { if (ImGui.menuItem("Edit text", "Double-click")) openNoteEditor(b); }
                else if (ImGui.menuItem("Rename", "F2")) { boxRename.set(b.title); openBoxRename = true; }
                if (ImGui.menuItem("Move", "G")) beginBoxMove(b, Mode.NETBOX_GRAB);
                if (ImGui.menuItem("Select contained nodes")) {
                    picked.clear();
                    for (Node inside : GraphEdits.members(g(), b)) picked.add(inside.id);
                    if (!picked.isEmpty()) w.setActive(node(picked.iterator().next()));
                }
                if (ImGui.menuItem("Fit box to its nodes")) {
                    List<Node> inside = GraphEdits.members(g(), b);
                    if (!inside.isEmpty()) w.layoutEdit(() -> {
                        NetworkBox fit = GraphEdits.wrapSelection(inside, b.title);
                        b.x = fit.x; b.y = fit.y; b.width = fit.width; b.height = fit.height;
                    });
                }
                ImGui.separator();
                if (ImGui.beginMenu("Color")) {
                    Integer c = colorChooser("boxcol", NETBOX_COLORS, b.color, "Default color");
                    if (c != null) {
                        int value = c == -1 ? NETBOX_COLORS[0] : c;
                        colorChange(() -> b.color = value);
                    }
                    ImGui.endMenu();
                }
                ImGui.separator();
                if (ImGui.menuItem(b.note != null ? "Delete note" : "Delete box (keep nodes)", "X")) removeSelectedBox();
            }
            ImGui.endPopup();
        }
        if (openNote) { ImGui.openPopup("##wb-note"); openNote = false; }
        if (ImGui.beginPopup("##wb-note")) {
            NetworkBox b = box(selectedBox);
            if (b == null || b.note == null) ImGui.closeCurrentPopup();
            else {
                if (ImGui.isWindowAppearing()) ImGui.setKeyboardFocusHere();
                ImGui.inputTextMultiline("##wb-note-text", noteText, 320 * Ui.s(), 140 * Ui.s());
                if (ImGui.button("Done") || ImGui.isKeyPressed(ImGuiKey.Escape)) {
                    String text = noteText.get();
                    if (!text.equals(b.note)) w.layoutEdit(() -> b.note = text);
                    ImGui.closeCurrentPopup();
                }
            }
            ImGui.endPopup();
        }
        if (ImGui.beginPopup("##wb-box-rename")) {
            NetworkBox b = box(selectedBox);
            if (ImGui.isWindowAppearing()) ImGui.setKeyboardFocusHere();
            if (ImGui.inputText("##wb-box-rename-field", boxRename, ImGuiInputTextFlags.EnterReturnsTrue | ImGuiInputTextFlags.AutoSelectAll)) {
                String title = boxRename.get().trim();
                if (b != null && !title.isEmpty()) w.layoutEdit(() -> b.title = title);
                ImGui.closeCurrentPopup();
            }
            ImGui.endPopup();
        }
    }

    private void add(Op op, java.util.function.Consumer<Node> configure) {
        String from = addFrom, into = addInto, socket = addSocket;
        float gx = addGX, gy = addGY;
        w.edit("Add " + WorkbenchWindow.label(op), () -> {
            Node n = g().add(op, WorkbenchWindow.title(op));
            if (configure != null) configure.accept(n);
            if ((op == Op.SWITCH || op == Op.NULL || op == Op.DOT) && configure == null) {
                Node src = node(from), dst = node(into);
                if (src != null) n.switchType = src.type();
                else if (dst != null) n.switchType = dst.inputType(socket);
            }
            n.canvasX = gx - GraphEdits.width(n) / 2;
            n.canvasY = gy - GraphEdits.height(n) / 2;
            if (from != null) {
                Node src = node(from);
                if (src != null) {
                    if (op == Op.VECTOR_MATH && src.type() == Type.NUMBER) n.vectorMath = NodeMath.Vector.SCALE;
                    String newInput = GraphEdits.socketFor(n, src.type());
                    if (newInput != null) n.inputs.put(newInput, from);
                }
            }
            if (into != null) { Node dst = node(into); if (dst != null) dst.wire(socket, n); }
            select(n);
        });
        mouseGX = addGX; mouseGY = addGY;
        if (from == null && into == null) {
            beginMove(Mode.GRAB, false);
        }
    }
}
