package dev.vitruvius.editor.workbench;

import dev.liskov.ui.theme.MubTheme;
import dev.vitruvius.editor.ui.CommandSearch;
import dev.vitruvius.editor.ui.Keymap;
import dev.vitruvius.editor.view.Ui;
import dev.vitruvius.editor.view.EditorIcons;
import dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.flag.*;
import imgui.type.ImString;
import java.nio.file.Path;
import java.util.*;

/**
 * The workbench's node graph, laid out top to bottom (inputs on a node's top edge, its output on the bottom edge),
 * with Blender's node-editor mouse and keys. The graph and its undo belong to {@link WorkbenchWindow}; this class
 * owns the view (pan, zoom), the selection and the gesture in progress.
 */
final class NodeEditor {
    private final WorkbenchWindow w;
    NodeEditor(WorkbenchWindow w) { this.w = w; }

    // view
    float panX = 60, panY = 40, zoom = 1;
    private float ox, oy, winX, winY, winW, winH, mouseGX, mouseGY;
    private boolean framePending = true;
    boolean hovered;

    // selection (ids, so undo can swap the node objects)
    final Set<String> picked = new LinkedHashSet<>();

    private enum Mode { IDLE, PRESS, MOVE, BOX, BOX_ARMED, WIRE, KNIFE, KNIFE_ARMED, GRAB, RIGHT, LAZY_LINK, LAZY_MERGE }
    private Mode mode = Mode.IDLE;
    private float pressX, pressY, pressGX, pressGY;
    private boolean pressShift;
    private String pressNode;
    private final Map<String,float[]> moveStart = new HashMap<>();
    private String wireFrom, wireTo, wireSocket;           // dragging out of an output, or out of an input
    private final List<float[]> knife = new ArrayList<>();
    private boolean panning, knifeLeft;
    private List<Node> clipboard = List.of();
    private String choiceFrom, choiceTo;
    private boolean chooseInput;
    private String insertNode;

    // menus
    private boolean openAdd, openNodeMenu, openRename;
    private String addFrom, addInto, addSocket;            // a wire dropped on empty canvas: wire the new node
    private float addGX, addGY;
    private final ImString search = new ImString(64), rename = new ImString(128);

    private static final float GRID = 24;

    // ------------------------------------------------------------------ helpers

    private float sx(float gx) { return ox + gx * zoom; }
    private float sy(float gy) { return oy + gy * zoom; }
    private AssemblyGraph g() { return w.graph(); }
    private Node node(String wire) {
        if (wire == null) return null;
        String id = sourceId(wire);
        return g().nodes.stream().filter(n -> n.id.equals(id)).findFirst().orElse(null);
    }
    List<Node> pickedNodes() {
        List<Node> out = new ArrayList<>();
        for (Node n : g().nodes) if (picked.contains(n.id)) out.add(n);
        return out;
    }
    void select(Node n) {
        picked.clear();
        if (n != null) { picked.add(n.id); w.setActive(n); }
    }
    void frame() { framePending = true; }

    static int typeColor(Type t) {
        return switch (t) {
            case GEOMETRY -> 0x4FC3A1;
            case BLOCK_STATE -> 0xE3A86F;
            case NUMBER -> 0xA3A3A3;
            case VECTOR -> 0x7D8CE0;
            case SURFACE -> 0xE0B84F;
            case POINTS -> 0xD9739B;
        };
    }

    /** Node draw order: picked nodes over the rest, the active node on top. */
    private List<Node> drawOrder() {
        List<Node> order = new ArrayList<>(g().nodes);
        Node active = w.active();
        order.sort(Comparator.comparingInt(n -> n == active ? 2 : picked.contains(n.id) ? 1 : 0));
        return order;
    }

    private Node nodeAt(float gx, float gy) {
        List<Node> order = drawOrder();
        for (int i = order.size() - 1; i >= 0; i--) {
            Node n = order.get(i);
            if (gx >= n.canvasX && gx <= n.canvasX + GraphEdits.width(n) && gy >= n.canvasY && gy <= n.canvasY + GraphEdits.height(n)) return n;
        }
        return null;
    }

    private String outputAt(float gx, float gy) {
        float r = 10 / Math.min(1, zoom);
        for (Node n : drawOrder().reversed()) {
            for (int i = 0; i < outputCount(n); i++) {
                String wire = outputWire(n.id,i);
                if (Math.hypot(gx - GraphEdits.outputX(n,wire), gy - GraphEdits.outputY(n)) <= r) return wire;
            }
        }
        return null;
    }

    /** The input socket under the pointer: its dot, or its labelled slot along the top edge. */
    private String[] inputAt(float gx, float gy) {
        float r = 10 / Math.min(1, zoom);
        for (Node n : drawOrder().reversed()) {
            List<String> sockets = n.sockets();
            if (sockets.isEmpty()) continue;
            float slot = GraphEdits.width(n) / sockets.size();
            float bottom = n.canvasY + (n.collapsed ? 4 : GraphEdits.SOCKET_ROW);
            for (int i = 0; i < sockets.size(); i++) {
                float cx = GraphEdits.inputX(n, i);
                boolean dot = Math.hypot(gx - cx, gy - n.canvasY) <= r;
                boolean label = Math.abs(gx - cx) <= slot / 2 && gy >= n.canvasY && gy <= bottom;
                if (dot || label) return new String[]{n.id, sockets.get(i)};
            }
        }
        return null;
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
        if (esc) {
            if (mode != Mode.IDLE) { if (mode == Mode.MOVE) cancelMove(); mode = Mode.IDLE; return true; }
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
        if (is(keys, key, mods, "node.arrange")) { w.layoutEdit(() -> GraphEdits.arrange(g())); frame(); return true; }
        if (is(keys, key, mods, "add.menu")) { addMenu(null, null, null); return true; }
        if (is(keys, key, mods, "node.dissolve")) { w.edit("Dissolve", () -> GraphEdits.dissolve(g(), pickedNodes())); keepPicked(); return true; }
        if (is(keys, key, mods, "delete") || is(keys, key, mods, "delete.alt")) { w.removeNodes(pickedNodes()); keepPicked(); return true; }
        if (is(keys, key, mods, "duplicate")) { duplicate(); return true; }
        if (is(keys, key, mods, "tool.move")) { if (!picked.isEmpty()) beginMove(Mode.GRAB, true); return true; }
        if (is(keys, key, mods, "select.all")) { for (Node n : g().nodes) picked.add(n.id); return true; }
        if (is(keys, key, mods, "select.none")) { picked.clear(); return true; }
        if (is(keys, key, mods, "box")) { mode = Mode.BOX_ARMED; return true; }
        if (is(keys, key, mods, "frame.all")) { frameNodes(g().nodes); return true; }
        if (is(keys, key, mods, "frame.alt")) { frameNodes(picked.isEmpty() ? g().nodes : pickedNodes()); return true; }
        if (is(keys, key, mods, "node.link")) {
            List<Node> nodes = pickedNodes();
            w.edit("Make links", () -> { if (GraphEdits.linkChain(g(), nodes) == 0) throw new IllegalArgumentException("No compatible sockets to link"); });
            return true;
        }
        if (is(keys, key, mods, "node.collapse")) {
            List<Node> nodes = pickedNodes();
            boolean collapse = nodes.stream().anyMatch(n -> !n.collapsed);
            w.layoutEdit(() -> nodes.forEach(n -> n.collapsed = collapse));
            return true;
        }
        if (is(keys, key, mods, "rename")) { if (w.active() != null) { rename.set(w.active().name); openRename = true; } return true; }
        if (is(keys, key, mods, "assembly.create")) {
            List<Node> nodes = pickedNodes();
            w.edit("Group", () -> select(GraphEdits.group(g(), nodes)));
            return true;
        }
        if (is(keys, key, mods, "node.ungroup")) {
            Node n = w.active();
            if (n != null && n.assembly != null) w.edit("Ungroup", () -> {
                List<Node> moved = GraphEdits.ungroup(g(), n);
                picked.clear();
                moved.forEach(m -> picked.add(m.id));
                if (!moved.isEmpty()) w.setActive(moved.getFirst());
            });
            return true;
        }
        if (is(keys, key, mods, "node.group.edit")) {
            if (w.inSubnet() || w.active() != null && w.active().assembly != null) w.toggleGroup();
            else addMenu(null, null, null);
            return true;
        }
        if (is(keys, key, mods, "node.group.exit")) { w.leaveGroup(); return true; }
        return false;
    }

    private static boolean is(Keymap.Lookup keys, int key, int mods, String id) { return keys.matches(id, key, mods); }

    private void keepPicked() { picked.removeIf(id -> node(id) == null); }

    void resetDocument() {
        clipboard = List.of();
        insertNode = null;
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
        beginMove(Mode.GRAB, false);                                         // Blender: the copies follow the pointer
    }

    // ------------------------------------------------------------------ moving

    private void beginMove(Mode m, boolean snapshot) {
        if (snapshot) w.snapshot();
        moveStart.clear();
        for (Node n : pickedNodes()) moveStart.put(n.id, new float[]{n.canvasX, n.canvasY});
        pressGX = mouseGX;
        pressGY = mouseGY;
        mode = m;
    }

    private void cancelMove() {
        for (var e : moveStart.entrySet()) {
            Node n = node(e.getKey());
            if (n != null) { n.canvasX = e.getValue()[0]; n.canvasY = e.getValue()[1]; }
        }
        insertNode = null;
        mode = Mode.IDLE;
    }

    private record WireHit(String from, Node to, String input, String newInput) {}

    private WireHit insertTarget(Node inserted) {
        WireHit closest = null;
        float distance = 12;
        float mx = sx(mouseGX), my = sy(mouseGY);
        for (Node target : g().nodes) {
            if (target == inserted || g().dependsOn(inserted, target.id)) continue;
            for (var link : target.inputs.entrySet()) {
                Node source = node(link.getValue());
                if (source == null || source == inserted || g().dependsOn(source, inserted.id)
                        || target.inputType(link.getKey()) != inserted.op.type) continue;
                String input = GraphEdits.socketFor(inserted, source.op.type);
                if (input == null || inserted.inputs.containsKey(input)) continue;
                float ax = sx(GraphEdits.outputX(source,link.getValue())), ay = sy(GraphEdits.outputY(source));
                float bx = sx(GraphEdits.inputX(target, target.sockets().indexOf(link.getKey()))), by = sy(target.canvasY);
                float bend = Math.max(30 * zoom, Math.abs(by - ay) * .5f);
                for (int step = 0; step <= 24; step++) {
                    float[] point = bezier(ax, ay, bx, by, bend, step / 24f);
                    float gap = (float) Math.hypot(point[0] - mx, point[1] - my);
                    if (gap < distance) {
                        distance = gap;
                        closest = new WireHit(link.getValue(), target, link.getKey(), input);
                    }
                }
            }
        }
        return closest;
    }

    private void confirmMove() {
        Node inserted = node(insertNode);
        if (inserted != null) {
            WireHit wire = insertTarget(inserted);
            if (wire != null) {
                inserted.inputs.put(wire.newInput, wire.from);
                wire.to.wire(wire.input, inserted);
                w.graphUpdated();
            }
        }
        insertNode = null;
        mode = Mode.IDLE;
    }

    private void applyMove() {
        float dx = mouseGX - pressGX, dy = mouseGY - pressGY;
        if (ImGui.getIO().getKeyCtrl()) { dx = Math.round(dx / GRID) * GRID; dy = Math.round(dy / GRID) * GRID; }   // Ctrl snaps to the grid
        for (Node n : g().nodes) {
            float[] start = moveStart.get(n.id);
            if (start != null) { n.canvasX = start[0] + dx; n.canvasY = start[1] + dy; }
        }
    }

    // ------------------------------------------------------------------ framing

    private void frameNodes(Collection<Node> nodes) {
        if (nodes.isEmpty() || winW <= 0) return;
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (Node n : nodes) {
            minX = Math.min(minX, n.canvasX); minY = Math.min(minY, n.canvasY);
            maxX = Math.max(maxX, n.canvasX + GraphEdits.width(n)); maxY = Math.max(maxY, n.canvasY + GraphEdits.height(n));
        }
        float bw = maxX - minX + 80, bh = maxY - minY + 80;
        zoom = Math.clamp(Math.min(winW / bw, (winH - 20) / bh), .25f, 1.25f);
        panX = winW / 2 - (minX + maxX) / 2 * zoom;
        panY = bh * zoom <= winH - 20 ? (winH - 20) / 2 - (minY + maxY) / 2 * zoom : 40 - minY * zoom;
    }

    private void zoomAt(float mx, float my, float factor) {
        float next = Math.clamp(zoom * factor, .25f, 2.5f);
        float gx = (mx - ox) / zoom, gy = (my - oy) / zoom;
        zoom = next;
        panX = mx - winX - gx * zoom;
        panY = my - winY - gy * zoom;
    }

    // ------------------------------------------------------------------ drawing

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
                dropped.canvasY = mouseGY - 10;
                select(dropped);
                insertNode = dropped.id;
                confirmMove();
            }
            ImGui.endDragDropTarget();
        }
        mouse(mx, my);
        ox = winX + panX; oy = winY + panY;                                  // the pan may have changed

        ImDrawList dl = ImGui.getWindowDrawList();
        dl.pushClipRect(winX, winY, winX + winW, winY + winH, true);
        grid(dl);
        Map<String,Node> byId = HashMap.newHashMap(g().nodes.size());
        for (Node n : g().nodes) byId.put(n.id,n);
        picked.retainAll(byId.keySet());
        for (Node n : g().nodes) {
            if (n.inputs.isEmpty()) continue;
            var sockets = n.sockets();
            for (var link : n.inputs.entrySet()) {
                String source = link.getValue();
                Node src = byId.get(sourceId(source));
                int index = sockets.indexOf(link.getKey());
                if (src == null || index < 0) continue;
                boolean lit = picked.contains(n.id) || picked.contains(src.id);
                wire(dl, sx(GraphEdits.outputX(src,source)), sy(GraphEdits.outputY(src)), sx(GraphEdits.inputX(n,index)),
                        sy(n.canvasY), Ui.c(typeColor(src.op.type), lit ? 1f : .6f), lit ? 2.6f : 1.8f);
            }
        }
        if (mode == Mode.WIRE) {
            if (wireFrom != null) {
                Node src = node(wireFrom);
                if (src != null) wire(dl, sx(GraphEdits.outputX(src,wireFrom)), sy(GraphEdits.outputY(src)), mx, my, Ui.c(typeColor(src.op.type)), 2.4f);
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
        for (Node n : drawOrder()) node(dl, n);
        if (mode == Mode.BOX) {
            float x0 = sx(pressGX), y0 = sy(pressGY);
            dl.addRectFilled(Math.min(x0, mx), Math.min(y0, my), Math.max(x0, mx), Math.max(y0, my), Ui.c(MubTheme.ACCENT, .12f));
            dl.addRect(Math.min(x0, mx), Math.min(y0, my), Math.max(x0, mx), Math.max(y0, my), Ui.c(MubTheme.ACCENT, .8f));
        }
        if (mode == Mode.KNIFE) for (int i = 1; i < knife.size(); i++)
            dl.addLine(knife.get(i - 1)[0], knife.get(i - 1)[1], knife.get(i)[0], knife.get(i)[1], Ui.c(MubTheme.ERR), 2);
        String hint = switch (mode) {
            case GRAB -> "Move: LMB or Enter confirm   RMB or Esc cancel   Ctrl snap";
            case BOX_ARMED -> "Box select: drag a rectangle";
            case KNIFE -> "Cut links: release to cut the wires the line crosses";
            case WIRE -> "Drop on a socket or node to wire it; on empty canvas to add a node";
            case KNIFE_ARMED -> "Drag across wires to cut";
            case LAZY_LINK -> "Drag to a node to connect";
            case LAZY_MERGE -> "Drag to a node to combine outputs";
            default -> "Shift A add   Alt RMB connect   Ctrl RMB cut   R preview   Home frame";
        };
        float bar = ImGui.getFontSize() + 10;
        dl.addRectFilled(winX, winY + winH - bar, winX + winW, winY + winH, Ui.c(MubTheme.BG, .92f));
        dl.addText(winX + 8, winY + winH - bar + 5, Ui.c(MubTheme.DIM, .9f), hint);
        dl.popClipRect();
        menus();
        ImGui.endChild();
    }

    private void grid(ImDrawList dl) {
        float step = GRID * zoom;
        if (step < 8) step *= 4;
        int faint = Ui.c(MubTheme.LINE, .25f);
        float startX = winX + ((ox - winX) % step + step) % step, startY = winY + ((oy - winY) % step + step) % step;
        for (float x = startX; x < winX + winW; x += step) dl.addLine(x, winY, x, winY + winH, faint);
        for (float y = startY; y < winY + winH; y += step) dl.addLine(winX, y, winX + winW, y, faint);
    }

    /** A wire leaves an output downwards and enters an input from above. */
    private void wire(ImDrawList dl, float ax, float ay, float bx, float by, int color, float thickness) {
        float d = Math.max(30 * zoom, Math.abs(by - ay) * .5f);
        if (!visible(Math.min(ax,bx),Math.min(ay,by-d),Math.max(ax,bx),Math.max(ay+d,by),4*zoom+2)) return;
        dl.addBezierCubic(ax, ay, ax, ay + d, bx, by - d, bx, by, color, thickness * Math.max(.6f, zoom));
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

    private void node(ImDrawList dl, Node n) {
        float x = sx(n.canvasX), y = sy(n.canvasY), W = GraphEdits.width(n) * zoom, H = GraphEdits.height(n) * zoom;
        if (!visible(x,y,x+W,y+H,6*zoom+2)) return;
        boolean isPicked = picked.contains(n.id), active = n == w.active(), flagged = w.flagged(n);
        float r = 5 * zoom;
        int type = typeColor(n.op.type);
        if (n.assembly != null) dl.addRectFilled(x + 4 * zoom, y + 4 * zoom, x + W + 4 * zoom, y + H + 4 * zoom, Ui.c(MubTheme.PANEL2, .7f), r);
        dl.addRectFilled(x, y, x + W, y + H, Ui.c(MubTheme.PANEL2, .97f), r);
        dl.addRectFilled(x, y, x + 4 * zoom, y + H, Ui.c(type, n.op == Op.OUTPUT ? 1f : .85f), r, ImDrawFlags.RoundCornersLeft);
        int border = active ? Ui.c(MubTheme.ACCENT) : isPicked ? Ui.c(MubTheme.FG, .85f) : flagged ? Ui.c(MubTheme.OK, .8f) : Ui.c(MubTheme.LINE);
        dl.addRect(x, y, x + W, y + H, border, r, ImDrawFlags.None, active || isPicked ? 2 : 1);

        float font = ImGui.getFontSize() * zoom;
        boolean text = zoom >= .35f;
        List<String> sockets = n.sockets();
        float top = n.collapsed ? 0 : sockets.isEmpty() ? 0 : GraphEdits.SOCKET_ROW * zoom;
        for (int i = 0; i < sockets.size(); i++) {
            String s = sockets.get(i);
            float cx = sx(GraphEdits.inputX(n, i));
            int c = Ui.c(typeColor(n.inputType(s)));
            if (!n.collapsed && text) {
                float slot = W / sockets.size();
                float left = x + slot * i;
                dl.pushClipRect(left + 2, y, left + slot - 2, y + top, true);
                String label = n.socketLabel(s);
                float tw = ImGui.calcTextSize(label).x * zoom;
                dl.addText(ImGui.getFont(), Math.round(font * .85f), cx - Math.min(tw * .85f, slot - 6) / 2, y + 3 * zoom, Ui.c(MubTheme.DIM), label);
                dl.popClipRect();
            }
            if (n.inputs.containsKey(s)) dl.addCircleFilled(cx, y, 4.5f * zoom, c);
            else { dl.addCircleFilled(cx, y, 4.5f * zoom, Ui.c(MubTheme.PANEL2)); dl.addCircle(cx, y, 4.5f * zoom, c, 12, 1.5f); }
        }
        if (text) {
            dl.pushClipRect(x + 6 * zoom, y + top, x + W - 18 * zoom, y + H, true);
            EditorIcons.draw(dl, icon(n.op), x + 17 * zoom, y + top + 14 * zoom, 14 * zoom, Ui.c(type));
            dl.addText(ImGui.getFont(), Math.round(font), x + 30 * zoom, y + top + (n.collapsed ? 7 : 6) * zoom, Ui.c(flagged ? MubTheme.OK : MubTheme.FG), n.name);
            if (!n.collapsed) dl.addText(ImGui.getFont(), Math.round(font * .85f), x + 10 * zoom, y + top + 26 * zoom, Ui.c(MubTheme.DIM), summary(n));
            dl.popClipRect();
        }
        if (flagged) dl.addCircleFilled(x + W - 10 * zoom, y + top + 13 * zoom, 4 * zoom, Ui.c(MubTheme.OK));
        for (int i = 0; i < outputCount(n); i++) {
            float cx = sx(GraphEdits.outputX(n,outputWire(n.id,i))), cy = sy(GraphEdits.outputY(n));
            dl.addCircleFilled(cx, cy, 5.5f * zoom, Ui.c(MubTheme.BG));
            dl.addCircleFilled(cx, cy, 4.5f * zoom, Ui.c(type));
            if (n.op == Op.SEPARATE_XYZ && text && !n.collapsed) {
                String axis = "XYZ".substring(i,i+1);
                int size = Math.round(font*.85f);
                dl.addText(ImGui.getFont(),size,cx-size*.3f,cy-17*zoom,Ui.c(MubTheme.DIM),axis);
            }
        }
    }

    private static String icon(Op op) {
        return switch (op) {
            case SHAPE -> "shape";
            case BLOCK, BLOCK_STATE -> "object";
            case ASSEMBLY -> "assembly";
            case GEOMETRY_INPUT, NUMBER_INPUT, VECTOR_INPUT, SURFACE_INPUT, POINTS_INPUT, BLOCK_STATE_INPUT -> "input";
            case OUTPUT -> "export";
            case NUMBER -> "number";
            case ADD, MATH -> "plus";
            case SUBTRACT -> "minus";
            case MULTIPLY -> "close";
            case DIVIDE -> "divide";
            case TRANSFORM, VECTOR, COMPONENT, SEPARATE_XYZ, VECTOR_MATH, VECTOR_MEASURE -> "move";
            case SOURCE -> "folder";
            case EDIT -> "brush";
            case ARRAY -> "array";
            case ALIGN_TOP -> "align";
            case MERGE -> "link";
            case CUT -> "cutter";
            case BOUNDS, SURFACE -> "areas";
            case SCATTER -> "loose";
            case INSTANCE -> "instance";
        };
    }

    private static String summary(Node n) {
        String op = WorkbenchWindow.label(n.op);
        String detail = switch (n.op) {
            case SHAPE -> n.shape.displayName;
            case BLOCK, BLOCK_STATE, BLOCK_STATE_INPUT -> n.inputs.containsKey("block") ? "" : n.block.replace("minecraft:", "");
            case SOURCE -> Path.of(n.path.isEmpty() ? "?" : n.path).getFileName().toString();
            case ARRAY -> n.count + " x " + n.vector.x() + " " + n.vector.y() + " " + n.vector.z();
            case TRANSFORM -> transformSummary(n);
            case ALIGN_TOP -> (n.alignmentSide == null ? AlignmentSide.TOP : n.alignmentSide).label;
            case MATH -> NodeMath.label(n.math);
            case VECTOR_MATH -> NodeMath.label(n.vectorMath);
            case VECTOR_MEASURE -> NodeMath.label(n.vectorMeasure);
            case NUMBER, ADD, SUBTRACT, MULTIPLY, DIVIDE -> n.inputs.size() < 2 ? String.valueOf(n.value) : "";
            case VECTOR -> n.vector.x() + " " + n.vector.y() + " " + n.vector.z();
            case BOUNDS -> n.measure;
            case COMPONENT, SURFACE -> "xyz".charAt(Math.clamp(n.axis, 0, 2)) + "";
            case SCATTER -> n.count + " points";
            case EDIT -> n.edits.size() + " strokes";
            case ASSEMBLY -> n.assembly.nodes.size() + " nodes";
            default -> "";
        };
        return detail.isEmpty() ? op : op + "  ·  " + detail;
    }

    private static String transformSummary(Node n) {
        String offset = n.vector.x() + " " + n.vector.y() + " " + n.vector.z();
        var rotation = new GridRotation(n.turnsX,n.turns,n.turnsZ);
        if (rotation.equals(GridRotation.NONE)) return offset;
        return offset + "  /  " + rotation.x()*90 + "° " + rotation.y()*90 + "° " + rotation.z()*90 + "°";
    }

    // ------------------------------------------------------------------ mouse

    private void mouse(float mx, float my) {
        var io = ImGui.getIO();
        boolean ctrl = io.getKeyCtrl(), shift = io.getKeyShift(), alt = io.getKeyAlt();
        if (hovered && io.getMouseWheel() != 0) {
            if (ctrl) panX += io.getMouseWheel() * 60;                         // Blender: Ctrl wheel scrolls sideways
            else if (shift) panY += io.getMouseWheel() * 60;
            else zoomAt(mx, my, (float) Math.pow(1.15, io.getMouseWheel()));
        }
        if (ImGui.isMouseDown(2) && (panning || hovered && ImGui.isMouseClicked(2))) {
            panning = true;
            panX += io.getMouseDelta().x;
            panY += io.getMouseDelta().y;
        } else panning = false;

        switch (mode) {
            case GRAB -> {
                applyMove();
                if (ImGui.isMouseClicked(0)) confirmMove();
                else if (ImGui.isMouseClicked(1)) cancelMove();
            }
            case IDLE, BOX_ARMED -> {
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
                        else connect(from, to, GraphEdits.socketFor(to, from.op.type));
                    }
                    mode = Mode.IDLE;
                }
            }
            case PRESS -> {
                if (!ImGui.isMouseDown(0)) {
                    Node n = node(pressNode);
                    if (n != null && !pressShift && picked.size() > 1) select(n);     // a click without a drag picks just this one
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
                if (!ImGui.isMouseDown(0)) mode = Mode.IDLE;
            }
            case BOX -> {
                if (!ImGui.isMouseDown(0)) {
                    float x0 = Math.min(pressGX, mouseGX), x1 = Math.max(pressGX, mouseGX), y0 = Math.min(pressGY, mouseGY), y1 = Math.max(pressGY, mouseGY);
                    boolean drag = Math.hypot(mx - pressX, my - pressY) > 4;
                    if (!pressShift && !ctrl) picked.clear();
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
                        } else addMenu(null, null, null);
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
        if (from.op == Op.OUTPUT || to.op == Op.OUTPUT || from.op.type != to.op.type
                || from.op.type != Type.GEOMETRY && from.op.type != Type.NUMBER) {
            w.message("Combine two geometry or two number outputs");
            return;
        }
        boolean geometry = from.op.type == Type.GEOMETRY;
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
        Node hit = nodeAt(mouseGX, mouseGY);
        if (ctrl && shift && hit != null) {                                      // Node Wrangler: preview this node
            select(hit);
            w.preview(hit);
            return;
        }
        String out = outputAt(mouseGX, mouseGY);
        if (out != null) { wireFrom = out; wireTo = null; mode = Mode.WIRE; return; }
        String[] in = inputAt(mouseGX, mouseGY);
        if (in != null) {
            Node dst = node(in[0]);
            String src = dst.inputs.get(in[1]);
            if (src != null) {                                                  // Blender: pull a wire off an input to move it
                w.edit("Disconnect", () -> dst.inputs.remove(in[1]));
                wireFrom = src; wireTo = null;
            } else { wireFrom = null; wireTo = in[0]; wireSocket = in[1]; }
            mode = Mode.WIRE;
            return;
        }
        if (hit != null) {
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
            String socket = in != null ? in[1] : GraphEdits.socketFor(target, from.op.type);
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
        connect(from.id,to,socket);
    }

    private void connect(String wire, Node to, String socket) {
        Node from = node(wire);
        if (socket == null) { w.message("No input of " + to.name + " takes " + from.op.type.name().toLowerCase(Locale.ROOT)); return; }
        if (from.op == Op.OUTPUT) { w.message("The assembly output has no output socket"); return; }
        if (g().dependsOn(from, to.id)) { w.message("That wire would create a cycle."); return; }
        if (from.op.type != to.inputType(socket)) { w.message(to.socketLabel(socket) + " needs " + to.inputType(socket).name().toLowerCase(Locale.ROOT)); return; }
        w.edit("Connect", () -> to.inputs.put(socket,wire));
    }

    /** Ctrl right drag: removes every wire the stroke crosses. */
    private void cut() {
        Map<Node,List<String>> cuts = new LinkedHashMap<>();
        for (Node n : g().nodes) for (var wire : n.inputs.entrySet()) {
            Node src = node(wire.getValue());
            int index = n.sockets().indexOf(wire.getKey());
            if (src == null || index < 0) continue;
            float ax = sx(GraphEdits.outputX(src,wire.getValue())), ay = sy(GraphEdits.outputY(src)), bx = sx(GraphEdits.inputX(n, index)), by = sy(n.canvasY);
            float d = Math.max(30 * zoom, Math.abs(by - ay) * .5f);
            float[] prev = bezier(ax, ay, bx, by, d, 0);
            outer:
            for (int s = 1; s <= 24; s++) {
                float[] p = bezier(ax, ay, bx, by, d, s / 24f);
                for (int k = 1; k < knife.size(); k++)
                    if (crosses(prev, p, knife.get(k - 1), knife.get(k))) { cuts.computeIfAbsent(n, x -> new ArrayList<>()).add(wire.getKey()); break outer; }
                prev = p;
            }
        }
        if (!cuts.isEmpty()) w.edit("Cut links", () -> cuts.forEach((n, sockets) -> sockets.forEach(n.inputs::remove)));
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

    private static final List<Map.Entry<String,List<Op>>> CATEGORIES = List.of(
            Map.entry("Generate", List.of(Op.BLOCK, Op.SHAPE)),
            Map.entry("Input", List.of(Op.NUMBER, Op.BLOCK_STATE)),
            Map.entry("Geometry", List.of(Op.EDIT, Op.TRANSFORM, Op.ARRAY, Op.ALIGN_TOP, Op.MERGE, Op.CUT, Op.INSTANCE)),
            Map.entry("Measure", List.of(Op.BOUNDS)),
            Map.entry("Math", List.of(Op.MATH, Op.ADD, Op.SUBTRACT, Op.MULTIPLY, Op.DIVIDE)),
            Map.entry("Vector", List.of(Op.VECTOR_MATH, Op.VECTOR_MEASURE, Op.SEPARATE_XYZ, Op.VECTOR, Op.COMPONENT)),
            Map.entry("Points", List.of(Op.SURFACE, Op.SCATTER)),
            Map.entry("Assembly", List.of(Op.ASSEMBLY, Op.GEOMETRY_INPUT, Op.NUMBER_INPUT, Op.VECTOR_INPUT, Op.SURFACE_INPUT, Op.POINTS_INPUT, Op.BLOCK_STATE_INPUT)));

    private boolean offered(Op op) {
        if (op.name().endsWith("_INPUT") && !w.inSubnet()) return false;
        if (addFrom != null) { Node from = node(addFrom); return from != null && GraphEdits.accepts(op, from.op.type); }
        if (addInto != null) { Node to = node(addInto); return to != null && op.type == to.inputType(addSocket) && op != Op.OUTPUT; }
        return true;
    }

    private void addPopup() {
        ImGui.textDisabled(addFrom != null || addInto != null ? "Add and wire" : "Add");
        if (ImGui.isWindowAppearing()) ImGui.setKeyboardFocusHere();
        ImGui.setNextItemWidth(250 * Ui.s());
        ImGui.inputTextWithHint("##wb-search", "Search nodes…", search);
        boolean submit = (ImGui.isItemActive() || ImGui.isItemDeactivated())
                && (ImGui.isKeyPressed(ImGuiKey.Enter) || ImGui.isKeyPressed(ImGuiKey.KeypadEnter));
        String query = search.get().strip();
        boolean showAssets = addFrom == null && addInto == null;
        if (query.isEmpty()) {
            for (var category : CATEGORIES) {
                var options = category.getValue().stream().filter(this::offered).toList();
                if (options.isEmpty() || !ImGui.beginMenu(category.getKey())) continue;
                for (Op op : options) if (ImGui.menuItem(WorkbenchWindow.title(op))) add(op);
                ImGui.endMenu();
            }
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
                entries.add(new CommandSearch.Entry(WorkbenchWindow.title(op),searchContext,"",() -> add(op)));
            }
        }
        if (showAssets) entries.add(new CommandSearch.Entry("Asset library...", "Assets", "", w::showLibrary));
        var matches = CommandSearch.rank(query, entries, 10);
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
                var compatible = to.sockets().stream().filter(socket -> to.inputType(socket) == from.op.type).toList();
                if (compatible.isEmpty()) ImGui.textDisabled("No compatible inputs");
                for (String socket : compatible)
                    if (ImGui.menuItem(to.socketLabel(socket)+"##"+socket)) connect(from, to, socket);
            }
            ImGui.endPopup();
        }
        if (openAdd) { ImGui.openPopup("##wb-add"); search.set(""); openAdd = false; }
        if (openNodeMenu) { ImGui.openPopup("##wb-node"); openNodeMenu = false; }
        if (openRename) { ImGui.openPopup("##wb-rename"); openRename = false; }
        if (ImGui.beginPopup("##wb-add")) {
            addPopup();
            ImGui.endPopup();
        }
        if (ImGui.beginPopup("##wb-node")) {
            Node n = w.active();
            if (n == null) ImGui.closeCurrentPopup();
            else {
                ImGui.textDisabled(n.name);
                if (ImGui.menuItem("Rename", "F2")) { rename.set(n.name); openRename = true; }
                if (n.op.type == Type.GEOMETRY && ImGui.menuItem("Preview", "Ctrl Shift click")) w.preview(n);
                if (n.op.type == Type.GEOMETRY && ImGui.menuItem("Bake this node...")) w.bake(n);
                if ((n.assembly != null || n.path.endsWith(".lasm")) && ImGui.menuItem("Enter assembly", "Tab")) w.openNode(n);
                ImGui.separator();
                if (ImGui.menuItem("Move", "G")) beginMove(Mode.GRAB, true);
                if (ImGui.menuItem("Duplicate", "Shift D")) duplicate();
                if (ImGui.menuItem(n.collapsed ? "Expand" : "Collapse", "H")) { boolean c = !n.collapsed; w.layoutEdit(() -> pickedNodes().forEach(o -> o.collapsed = c)); }
                if (ImGui.menuItem("Make links", "F")) { List<Node> nodes = pickedNodes(); w.edit("Make links", () -> GraphEdits.linkChain(g(), nodes)); }
                if (ImGui.menuItem("Group", "Ctrl G")) { List<Node> nodes = pickedNodes(); w.edit("Group", () -> select(GraphEdits.group(g(), nodes))); }
                if (n.assembly != null && ImGui.menuItem("Ungroup", "Ctrl Alt G")) w.edit("Ungroup", () -> {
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
    }

    private void add(Op op) {
        String from = addFrom, into = addInto, socket = addSocket;
        float gx = addGX, gy = addGY;
        w.edit("Add " + WorkbenchWindow.label(op), () -> {
            Node n = g().add(op, WorkbenchWindow.title(op));
            n.canvasX = gx - GraphEdits.width(n) / 2;
            n.canvasY = gy - 12;
            if (from != null) {
                Node src = node(from);
                if (src != null) {
                    if (op == Op.VECTOR_MATH && src.op.type == Type.NUMBER) n.vectorMath = NodeMath.Vector.SCALE;
                    String newInput = GraphEdits.socketFor(n,src.op.type);
                    if (newInput != null) n.inputs.put(newInput,from);
                }
            }
            if (into != null) { Node dst = node(into); if (dst != null) dst.wire(socket, n); }
            select(n);
        });
        mouseGX = addGX; mouseGY = addGY;
        if (from == null && into == null) {
            insertNode = w.active().id;
            beginMove(Mode.GRAB, false);
        }
    }
}
