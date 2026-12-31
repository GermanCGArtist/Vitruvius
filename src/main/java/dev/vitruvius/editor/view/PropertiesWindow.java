package dev.vitruvius.editor.view;

import dev.liskov.ui.theme.MubTheme;
import dev.liskov.ui.host.LiskovUiHost;
import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.core.ArrayCells;
import dev.vitruvius.editor.core.ArrayModifier;
import dev.vitruvius.editor.core.AssemblyNode;
import dev.vitruvius.editor.core.BooleanModifier;
import dev.vitruvius.editor.mc.DerivedFiles;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.ExternalNode;
import dev.vitruvius.editor.core.FolderNode;
import dev.vitruvius.editor.core.HasFront;
import dev.vitruvius.editor.core.LooseNode;
import dev.vitruvius.editor.core.Mirror;
import dev.vitruvius.editor.core.Modifier;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.ObjectNode;
import dev.vitruvius.editor.core.Overlaps;
import dev.vitruvius.editor.core.ProjectNode;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.mc.SchematicInfo;
import dev.vitruvius.editor.ops.ModifierEdits;
import dev.vitruvius.editor.ops.Rename;
import dev.vitruvius.editor.ui.MenuModel;
import dev.vitruvius.editor.ui.ToastQueue;
import dev.vitruvius.editor.ui.TreeModel;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiInputTextFlags;
import imgui.flag.ImGuiStyleVar;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImBoolean;
import imgui.type.ImString;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * The Properties window (DESIGN 8): shows the active item with sections per kind: header with rename, Transform
 * (Location rows with steppers, rotation segments, Mirror), Blocks, Front order, the modifier stack, and the batch
 * view for several objects. Nothing is selected: the empty state with the "From Litematica?" card. Every change is
 * a command on the undo stack; held steppers and scrubbing merge into one undo step.
 */
public final class PropertiesWindow {
    private PropertiesWindow() {}

    private static final ImBoolean OPEN = new ImBoolean(true);
    private static final ImString NAME = new ImString(128);
    private static UUID nameFor;
    private static boolean activeOnly;
    private static int positionField;
    private static int alignReference;
    private static final imgui.type.ImInt ALIGN_COORDINATE = new imgui.type.ImInt();
    private static final String[] ALIGN_OPTIONS = {"Active object", "Selection bounds", "3D cursor", "Coordinate"};
    private static final ImString[] POSITION = {new ImString(32), new ImString(32), new ImString(32)};
    private static final Set<String> COLLAPSED = new HashSet<>();
    private static final String[] ROT = {"0°", "90°", "180°", "270°"};
    private static final String[] AXES = {"X", "Y", "Z"};
    private static int axisCol(int a) { return a == 0 ? Ui.AX_X : a == 1 ? Ui.AX_Y : Ui.AX_Z; }

    public static void draw(EditorSession s) {
        float sc = Ui.s();
        var vp = ImGui.getMainViewport();
        OPEN.set(s.showProperties);
        boolean classic = s.workspaces.classic(s);
        float width = Math.min(320 * sc, vp.getSizeX() * .42f);
        float top = (classic ? 56 : 112) * sc;
        float usable = vp.getSizeY() - top - 42 * sc;
        float outline = Math.max(185 * sc, usable * .45f);
        ImGui.setNextWindowPos(vp.getPosX() + vp.getSizeX() - width - 12 * sc,
                vp.getPosY() + top + (classic ? 0 : outline + 4 * sc), imgui.flag.ImGuiCond.FirstUseEver);
        ImGui.setNextWindowSize(width, Math.max(160 * sc, classic ? usable * .58f : usable - outline - 4 * sc),
                imgui.flag.ImGuiCond.FirstUseEver);
        ImGui.setNextWindowSizeConstraints(260 * sc, 160 * sc, 4000, 4000);
        if (Ui.beginWindow(s.workspaces.window(s, "Properties", "Properties"), OPEN, 0, 0.96f)) {
            drawContent(s);
        }
        Ui.endWindow();
        s.showProperties = OPEN.get();
    }

    private static Node activeNode(EditorSession s) {
        UUID a = s.selection.active();
        return a == null ? null : s.scene().byId(a);
    }

    private static void drawContent(EditorSession s) {
        Node n = activeNode(s);
        if (n == null) {
            drawEmpty(s);
            return;
        }
        if (s.selection.size() > 1) {
            if (ImGui.radioButton("All selected", !activeOnly)) activeOnly = false;
            if (ImGui.getContentRegionAvailX() > 220 * Ui.s()) ImGui.sameLine();
            if (ImGui.radioButton("Active only", activeOnly)) activeOnly = true;
            if (!activeOnly) {
                drawBatch(s);
                return;
            }
        }
        if (s.selection.size() > 1) s.actions.withPropertyTarget(n.id(), () -> drawNodeProperties(s, n));
        else drawNodeProperties(s, n);
    }

    private static void drawNodeProperties(EditorSession s, Node n) {
        boolean locked = n.editLocked() || TreeModel.lockedPart(n);
        drawHeader(s, n, locked);
        ImGui.beginChild("##props_body", 0, 0, false, ImGuiWindowFlags.NoNavInputs);
        if (locked) lockedBanner(s, n);
        if (locked) ImGui.beginDisabled();
        if (n instanceof ProjectNode p) projectBody(s, p);
        else if (n instanceof LooseNode l) looseBody(s, l);
        else if (n instanceof FolderNode f) folderBody(s, f);
        else if (n instanceof dev.vitruvius.editor.core.EmptyNode e) transformSection(s, e, List.of(e.id()), true);
        else if (ImGui.beginTabBar("##objectProperties")) {
            if (ImGui.beginTabItem("Transform")) {
                transformSection(s, n, List.of(n.id()), true);
                ImGui.endTabItem();
            }
            String label = n instanceof ObjectNode ? "Schematic" : n instanceof AssemblyNode ? "Assembly"
                    : n instanceof ExternalNode ? "Area" : "Instance";
            if (ImGui.beginTabItem(label,null,dev.vitruvius.editor.EditorUiTest.testingHighway()
                    ? imgui.flag.ImGuiTabItemFlags.SetSelected : 0)) {
                if (n instanceof ObjectNode o) objectBody(s, o, locked);
                else if (n instanceof AssemblyNode a) assemblyBody(s, a, locked);
                else if (n instanceof ExternalNode e) areaBody(s, e, locked);
                else if (n instanceof dev.vitruvius.editor.core.InstanceNode in) instanceBody(s, in);
                ImGui.endTabItem();
            }
            ImGui.endTabBar();
        }
        if (locked) ImGui.endDisabled();
        ImGui.endChild();
    }

    // ------------------------------------------------------------------------------------------ empty state

    private static void drawEmpty(EditorSession s) {
        float sc = Ui.s();
        ImGui.dummy(0, 16 * sc);
        centeredDim("Click an object in the world or in Scene.");
        ImGui.dummy(0, 2 * sc);
        ImDrawList dl = ImGui.getWindowDrawList();
        String[][] caps = {{"Shift"}, {"Alt"}, {"B"}};
        String[] verbs = {"add", "cycle overlapping", "box select"};
        MubTheme.push(MubTheme.small());
        float total = 0;
        for (int i = 0; i < caps.length; i++) total += Ui.capWidth(caps[i][0]) + 4 * sc + ImGui.calcTextSizeX(verbs[i]) + 12 * sc;
        float x = ImGui.getCursorScreenPosX() + Math.max(0, (ImGui.getContentRegionAvailX() - total) * 0.5f), y = ImGui.getCursorScreenPosY();
        for (int i = 0; i < caps.length; i++) {
            x = Ui.keyCap(dl, x, y, caps[i][0], MubTheme.DIM) + 4 * sc;
            dl.addText(x, y + (18 * sc - ImGui.getFontSize()) * 0.5f, Ui.c(MubTheme.DIM), verbs[i]);
            x += ImGui.calcTextSizeX(verbs[i]) + 12 * sc;
        }
        ImGui.popFont();
        ImGui.dummy(0, 26 * sc);
        if (!s.flag("hideFromLitematica", false)) fromLitematicaCard(s);
    }

    private static void centeredDim(String text) {
        ImGui.setCursorPosX(Math.max(0, (ImGui.getWindowWidth() - ImGui.calcTextSizeX(text)) * 0.5f));
        ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(MubTheme.DIM));
        ImGui.text(text);
        ImGui.popStyleColor();
    }

    private static void fromLitematicaCard(EditorSession s) {
        float sc = Ui.s();
        String[][] rows = {
                {"Placement", "Object (G move, R rotate 90°)"},
                {"Overlapping placements", "Front order (P1 keeps the blocks)"},
                {"Repeated copies", "Array modifier (stays editable)"},
                {"Camera", "MMB orbit · hold RMB + WASD fly"}};
        ImDrawList dl = ImGui.getWindowDrawList();
        float x0 = ImGui.getCursorScreenPosX(), y0 = ImGui.getCursorScreenPosY(), w = ImGui.getContentRegionAvailX();
        MubTheme.push(MubTheme.small());
        float lh = ImGui.getFontSize() + 5 * sc, pad = 10 * sc;
        float h = pad * 2 + ImGui.getFontSize() + 6 * sc + rows.length * lh;
        dl.addRectFilled(x0, y0, x0 + w, y0 + h, Ui.c(MubTheme.SURFACE), 0f);
        dl.addRect(x0, y0, x0 + w, y0 + h, Ui.c(MubTheme.BORDER_HI), 0f);
        dl.addText(x0 + pad, y0 + pad, Ui.c(MubTheme.GUTTER), "── FROM LITEMATICA?");
        float y = y0 + pad + ImGui.getFontSize() + 6 * sc;
        float leftW = 0;
        for (String[] r : rows) leftW = Math.max(leftW, ImGui.calcTextSizeX(r[0]));
        leftW = Math.min(leftW, w * 0.42f);
        for (String[] r : rows) {
            dl.pushClipRect(x0 + pad, y, x0 + pad + leftW, y + lh, true);
            dl.addText(x0 + pad, y, Ui.c(MubTheme.DIM), r[0]);
            dl.popClipRect();
            dl.pushClipRect(x0 + pad + leftW + 6 * sc, y, x0 + w - pad, y + lh, true);
            dl.addText(x0 + pad + leftW + 6 * sc, y, Ui.c(MubTheme.FG), "→ " + r[1]);
            dl.popClipRect();
            y += lh;
        }
        ImGui.popFont();
        ImGui.dummy(w, h);
        if (ImGui.smallButton("Hide this")) s.setFlag("hideFromLitematica", true);
        Ui.tooltip("The ? guide in the toolbar keeps this content");
    }

    // ------------------------------------------------------------------------------------------ header

    private static String typeIcon(Node n) {
        return switch (TreeModel.kindOf(n)) {
            case PROJECT -> "project";
            case LOOSE -> "loose";
            case FOLDER -> "folder";
            case OBJECT -> "object";
            case CUTTER -> "cutter";
            case ASSEMBLY, LINKED_ASSEMBLY -> "assembly";
            case AREA -> "areas";
            case EMPTY -> "empty";
            case INSTANCE -> "instance";
        };
    }

    private static int typeColor(Node n) {
        return switch (TreeModel.kindOf(n)) {
            case PROJECT -> MubTheme.ACCENT;
            case LOOSE -> MubTheme.GUTTER;
            case FOLDER -> Ui.T_FOLDER;
            case OBJECT, ASSEMBLY -> Ui.T_OBJECT;
            case CUTTER -> Ui.BOOL;
            case LINKED_ASSEMBLY -> Ui.LINK;
            case AREA -> Ui.AREA;
            case EMPTY -> MubTheme.FG;
            case INSTANCE -> Ui.LINK;
        };
    }

    private static void drawHeader(EditorSession s, Node n, boolean locked) {
        float sc = Ui.s();
        ImDrawList dl = ImGui.getWindowDrawList();
        float x = ImGui.getCursorScreenPosX(), y = ImGui.getCursorScreenPosY();
        EditorIcons.draw(dl, typeIcon(n), x + 8 * sc, y + 12.5f * sc, 8 * sc, Ui.c(locked ? MubTheme.GUTTER : typeColor(n)));
        ImGui.setCursorScreenPos(x + 22 * sc, y);
        ImGui.setNextItemWidth(-1);
        if (n instanceof LooseNode) {
            ImGui.alignTextToFramePadding();
            MubTheme.push(MubTheme.uiBold());
            ImGui.text("Loose placements");
            ImGui.popFont();
        } else {
            if (!n.id().equals(nameFor)) {
                nameFor = n.id();
                NAME.set(n.name());
            } else if (!ImGui.isAnyItemActive() && !NAME.get().equals(n.name())) {
                NAME.set(n.name());
            }
            if (locked) ImGui.beginDisabled();
            MubTheme.push(MubTheme.uiBold());
            boolean enter = ImGui.inputText("##name", NAME, ImGuiInputTextFlags.EnterReturnsTrue | ImGuiInputTextFlags.AutoSelectAll);
            boolean lost = ImGui.isItemDeactivatedAfterEdit();
            ImGui.popFont();
            if (locked) ImGui.endDisabled();
            if (enter || lost) {
                String t = NAME.get().strip();
                if (!t.isEmpty() && !t.equals(n.name())) s.actions.execute(new Rename(n.id(), t));
                else NAME.set(n.name());
            }
        }
        // source line
        String src = sourceLine(s, n);
        if (src != null) {
            MubTheme.push(MubTheme.monoS());
            boolean linked = n instanceof AssemblyNode a && a.isLinked();
            float tx = ImGui.getCursorScreenPosX();
            String shown = Ui.fitMiddle(src, ImGui.getContentRegionAvailX() - (linked ? 18 * sc : 0));
            ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(linked ? Ui.LINK : MubTheme.DIM));
            if (linked) {
                EditorIcons.draw(ImGui.getWindowDrawList(), "link", tx + 6 * sc, ImGui.getCursorScreenPosY() + ImGui.getFontSize() * 0.6f, 6 * sc, Ui.c(Ui.LINK));
                ImGui.setCursorScreenPos(tx + 16 * sc, ImGui.getCursorScreenPosY());
            }
            ImGui.text(shown);
            ImGui.popStyleColor();
            ImGui.popFont();
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(src);
                if (ImGui.isMouseClicked(0)) {
                    ImGui.setClipboardText(src);
                    s.toast(ToastQueue.Level.INFO, "Path copied");
                }
            }
        }
        ImGui.dummy(0, 2 * sc);
        ImGui.separator();
    }

    private static String sourceLine(EditorSession s, Node n) {
        if (n instanceof ObjectNode o) return o.file().isEmpty() ? null : o.file();
        if (n instanceof AssemblyNode a) return a.isLinked() ? ((AssemblyNode.Link) a.source()).path() : "Saved in this project";
        if (n instanceof ProjectNode p) return p.path();
        if (n instanceof ExternalNode e) return e.typeId();
        return null;
    }

    private static void lockedBanner(EditorSession s, Node part) {
        if (part.editLocked()) {
            Ui.smallDim("Editing locked. Use the padlock in the Outliner.");
            return;
        }
        float sc = Ui.s();
        Node owner = s.scene().ownerOf(part);
        String path = owner instanceof AssemblyNode a && a.isLinked() ? ((AssemblyNode.Link) a.source()).path() : "";
        ImDrawList dl = ImGui.getWindowDrawList();
        float x0 = ImGui.getCursorScreenPosX(), y0 = ImGui.getCursorScreenPosY(), w = ImGui.getContentRegionAvailX();
        String text = "Part of linked assembly " + owner.name() + " (" + path + "). Read-only here.";
        float tw = w - 36 * sc;
        float lineH = ImGui.getFontSize();
        int lines = Math.max(1, (int) Math.ceil(ImGui.calcTextSizeX(text) / tw));
        float h = lines * lineH + 16 * sc;
        dl.addRectFilled(x0, y0, x0 + w, y0 + h, Ui.c(MubTheme.SURFACE), 0f);
        dl.addRect(x0, y0, x0 + w, y0 + h, Ui.c(Ui.LINK), 0f);
        EditorIcons.draw(dl, "lock", x0 + 16 * sc, y0 + 14 * sc, 7 * sc, Ui.c(Ui.LINK));
        ImGui.setCursorScreenPos(x0 + 30 * sc, y0 + 8 * sc);
        ImGui.pushTextWrapPos(ImGui.getCursorPosX() + tw);
        ImGui.text(text);
        ImGui.popTextWrapPos();
        ImGui.setCursorScreenPos(x0, y0 + h + 6 * sc);
        if (ImGui.button("Select assembly")) s.actions.run("part.select.owner");
        ImGui.sameLine();
        if (ImGui.button("Make assembly local")) s.actions.run("part.makelocal");
        ImGui.dummy(0, 4 * sc);
    }

    // ------------------------------------------------------------------------------------------ transform

    private static Box boxOf(EditorSession s, List<UUID> ids) {
        return s.boxes().unionOf(s.scene(), ids);
    }

    private static void transformSection(EditorSession s, Node n, List<UUID> ids, boolean single) {
        float sc = Ui.s();
        Ui.section("Transform");
        Box box = boxOf(s, single ? ids : dev.vitruvius.editor.ops.Locks.editableTransforms(s.scene(), ids));
        Vec3i loc = box != null ? box.min() : s.scene().worldTransform(n).pos();
        int[] cur = {loc.x(), loc.y(), loc.z()};
        boolean narrow = ImGui.getContentRegionAvailX() < 300 * sc;
        float labelW = narrow ? 0 : 80 * sc;
        for (int a = 0; a < 3; a++) {
            ImGui.pushID(a);
            if (a == 0) {
                if (narrow) Ui.label(single ? "Location" : "Pivot location");
                else {
                    ImGui.alignTextToFramePadding();
                    ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(MubTheme.DIM));
                    ImGui.text(single ? "Location" : "Pivot");
                    ImGui.popStyleColor();
                    ImGui.sameLine(labelW);
                }
            } else if (!narrow) {
                ImGui.dummy(labelW, 0);
                ImGui.sameLine();
            }
            axisRow(s, a, cur, ids, single && lockable(n), n);
            ImGui.popID();
        }
        if (single && !(n instanceof LooseNode)) {
            Transform t = n.localTransform();
            ImGui.alignTextToFramePadding();
            ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(MubTheme.DIM));
            ImGui.text("Rotation Y");
            ImGui.popStyleColor();
            if (!narrow) ImGui.sameLine(labelW);
            boolean rl = lockable(n);
            float lockW = rl ? 25 * sc + ImGui.getStyle().getItemSpacingX() : 0;
            int hit = Ui.segmented("##rot", ROT, t.rot().steps(), ImGui.getContentRegionAvailX() - lockW, !n.locked(Node.LOCK_ROT));
            if (hit >= 0 && hit != t.rot().steps()) rotate(s, ids, hit - t.rot().steps());
            if (rl) {
                ImGui.sameLine();
                lockButton(s, ids, n, Node.LOCK_ROT, "Lock turning and mirroring");
            }
            if (lockable(n)) {
                ImGui.alignTextToFramePadding();
                ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(MubTheme.DIM));
                ImGui.text("Pick in view");
                ImGui.popStyleColor();
                if (!narrow) ImGui.sameLine(labelW);
                if (Ui.toggle("##pick", !n.locked(Node.LOCK_SELECT))) {
                    s.actions.execute(new dev.vitruvius.editor.ops.SetLocks(ids, Node.LOCK_SELECT, !n.locked(Node.LOCK_SELECT)));
                }
                Ui.tooltip("Off: a click in the viewport goes through it. Select it in the Scene window instead");
            }
            ImGui.alignTextToFramePadding();
            ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(MubTheme.DIM));
            ImGui.text("Mirror");
            ImGui.popStyleColor();
            if (!narrow) ImGui.sameLine(labelW);
            int m = Ui.segmented("##mir", new String[] {"Mirror X"}, t.mirror() != Mirror.NONE ? 0 : -1, ImGui.getContentRegionAvailX(), true);
            Ui.tooltip("Mirror Z is Mirror X + 180°; it is in the Transform menu");
            if (m >= 0) mirror(s, ids);
        } else if (!single) {
            if (ImGui.button("↺ 90°")) rotate(s, ids, -1);
            ImGui.sameLine();
            if (ImGui.button("↻ 90°")) rotate(s, ids, 1);
            ImGui.sameLine();
            if (ImGui.button("Mirror X")) mirror(s, ids);
        }
    }

    /** Whether the node has its own transform, so it can be locked (not inside a read-only linked assembly). */
    private static boolean lockable(Node n) {
        if (!(n instanceof ObjectNode || n instanceof AssemblyNode || n instanceof ExternalNode || n instanceof dev.vitruvius.editor.core.EmptyNode)) return false;
        for (Node x = n.parent(); x != null; x = x.parent()) if (x instanceof AssemblyNode a && a.isLinked()) return false;
        return true;
    }

    /** The padlock toggle for some lock bits of the node (applied to {@code ids}). */
    private static void lockButton(EditorSession s, List<UUID> ids, Node n, int bits, String tip) {
        boolean on = n.locked(bits);
        if (Ui.iconButton("##lock" + bits, "lock", 25 * Ui.s(), on, true, on ? tip + " (locked: click to unlock)" : tip)) {
            s.actions.execute(new dev.vitruvius.editor.ops.SetLocks(ids, bits, !on));
        }
    }

    /**
     * One axis row: [tag][drag field][-][+][lock]. Changes are Move commands that merge into one undo step. With
     * {@code lockIds} the row ends in the padlock of that axis, and a locked axis is greyed out.
     */
    private static Vec3i pivotOf(EditorSession s, List<UUID> ids) {
        Vec3i pivot = s.pivotOf(ids);
        if (pivot != null) return pivot;
        for (UUID id : dev.vitruvius.editor.ops.Locks.editableTransforms(s.scene(), ids)) {
            Node n = s.scene().byId(id);
            if (n != null) return s.scene().worldTransform(n).pos();
        }
        return Vec3i.ZERO;
    }

    private static void rotate(EditorSession s, List<UUID> ids, int turns) {
        s.actions.execute(new dev.vitruvius.editor.ops.Rotate(ids, pivotOf(s, ids), turns));
    }

    private static void mirror(EditorSession s, List<UUID> ids) {
        s.actions.execute(new dev.vitruvius.editor.ops.MirrorX(ids, pivotOf(s, ids)));
    }

    private static void axisRow(EditorSession s, int axis, int[] cur, List<UUID> ids, boolean showLock, Node n) {
        float sc = Ui.s();
        float btn = 25 * sc, tag = 18 * sc, gap = ImGui.getStyle().getItemSpacingX();
        int bit = axis == 0 ? Node.LOCK_X : axis == 1 ? Node.LOCK_Y : Node.LOCK_Z;
        boolean axisLocked = showLock && n.locked(bit);
        float fieldW = Math.max(60 * sc, ImGui.getContentRegionAvailX() - tag - 2 * btn - 3 * gap - (showLock ? btn + gap : 0));
        if (axisLocked) ImGui.beginDisabled();
        ImDrawList dl = ImGui.getWindowDrawList();
        float x = ImGui.getCursorScreenPosX(), y = ImGui.getCursorScreenPosY(), h = 25 * sc;
        int axRgb = axisCol(axis);
        dl.addRectFilled(x, y, x + tag, y + h, Ui.c(axRgb, 0.16f), 0f);
        dl.addRect(x, y, x + tag, y + h, Ui.c(axRgb), 0f);
        MubTheme.push(MubTheme.monoS());
        dl.addText(x + (tag - ImGui.calcTextSizeX(AXES[axis])) * 0.5f, y + (h - ImGui.getFontSize()) * 0.5f, Ui.c(axRgb), AXES[axis]);
        ImGui.popFont();
        ImGui.dummy(tag, h);
        ImGui.sameLine();
        ImGui.setNextItemWidth(fieldW);
        ImString input = POSITION[axis];
        int fieldId = ImGui.getID("##v");
        if (positionField != fieldId) input.set(Integer.toString(cur[axis]));
        MubTheme.push(MubTheme.mono());
        boolean entered = ImGui.inputText("##v", input, ImGuiInputTextFlags.EnterReturnsTrue);
        ImGui.popFont();
        if (ImGui.isItemActive()) positionField = fieldId;
        if (ImGui.isItemDeactivated()) positionField = 0;
        if (entered) {
            try {
                String value = input.get().strip();
                int amount = value.startsWith("+=") ? Integer.parseInt(value.substring(2))
                        : value.startsWith("-=") ? Math.negateExact(Integer.parseInt(value.substring(2)))
                        : Math.subtractExact(Integer.parseInt(value), cur[axis]);
                move(s, ids, delta(axis, amount));
                s.undoStack().breakMerge();
            } catch (IllegalArgumentException | ArithmeticException e) {
                s.toast(ToastQueue.Level.WARN, "Enter a block coordinate or an offset such as +=50");
            }
        }
        ImGui.sameLine();
        ImGui.pushButtonRepeat(true);
        boolean minus = ImGui.button("−", btn, 0);
        boolean minusDone = ImGui.isItemDeactivated();
        ImGui.sameLine();
        boolean plus = ImGui.button("+", btn, 0);
        boolean plusDone = ImGui.isItemDeactivated();
        ImGui.popButtonRepeat();
        int step = ImGui.getIO().getKeyShift() ? 16 : 1;
        if (minus) move(s, ids, delta(axis, -step));
        if (plus) move(s, ids, delta(axis, step));
        if (minusDone || plusDone) s.undoStack().breakMerge();
        if (axisLocked) ImGui.endDisabled();
        if (showLock) {
            ImGui.sameLine();
            lockButton(s, ids, n, bit, "Lock " + AXES[axis] + ": it cannot be moved along this axis by itself");
        }
    }

    private static void move(EditorSession s, List<UUID> ids, Vec3i delta) {
        s.actions.execute(new dev.vitruvius.editor.ops.Move(ids, delta));
    }

    private static Vec3i delta(int axis, int d) {
        return new Vec3i(axis == 0 ? d : 0, axis == 1 ? d : 0, axis == 2 ? d : 0);
    }

    // ------------------------------------------------------------------------------------------ object, assembly, area

    private static void objectBody(EditorSession s, ObjectNode o, boolean locked) {
        if(ImGui.collapsingHeader("Components")) ComponentPanel.draw(s,o,"");
        if (ImGui.button("Edit in assembly workbench")) s.workbench.editSchematic(s,s.fileOf(o));
        blocksSection(s, o);
        if (!o.wire()) frontSection(s, o);
        else cutterSection(s, o);
        modifiersSection(s, o, o.mods(), true, o.wire() ? false : true, locked);
        if (!o.wire()) {
            ImGui.dummy(0, 4 * Ui.s());
            if (ImGui.button("Build job for Manhattan / LLM")) s.actions.run("export.manhattan");
            Ui.tooltip("Copies every placement here, array copies included, with position, size and blocks: paste it to an LLM to write the Manhattan build script");
        }
    }

    private static void assemblyBody(EditorSession s, AssemblyNode a, boolean locked) {
        if(ImGui.collapsingHeader("Components")) ComponentPanel.draw(s,a,"");
        float sc = Ui.s();
        Ui.section("Assembly");
        if (a.isLinked() && ImGui.button("Open procedural workbench")) s.workbench.openFile(s.linkTarget(a,null));
        var linkedParts = a.isLinked() ? s.linkedParts(a, null) : null;
        var problemInfo = a.isLinked() ? s.linkProblemInfo(a) : null;
        String exportBlock = a.isLinked() ? s.linkExportBlockReason(a) : null;
        String partsLabel;
        if (!a.isLinked()) {
            partsLabel = String.valueOf(a.children().size());
        } else if (problemInfo != null && problemInfo.stalePreviewRetained() && linkedParts != null) {
            partsLabel = linkedParts.parts().size() + " (STALE PREVIEW)";
        } else if (linkedParts == null) {
            if (problemInfo == null) partsLabel = "(loading)";
            else partsLabel = switch (problemInfo.kind()) {
                case VALIDATION_BLOCKED, EVAL_ERROR -> "(invalid parameters)";
                case PARSE_ERROR -> "(parse error)";
                case UNREADABLE -> "(file unreadable)";
                case NONE -> "(loading)";
            };
        } else {
            partsLabel = String.valueOf(linkedParts.parts().size());
        }
        ImGui.text("Parts: " + partsLabel);
        if (problemInfo != null && problemInfo.stalePreviewRetained()) {
            ImGui.sameLine();
            Ui.colored(0xFFB020, "[STALE]");
        }
        if (a.isLinked()) {
            ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(Ui.LINK));
            ImGui.textWrapped(((AssemblyNode.Link) a.source()).path());
            ImGui.popStyleColor();
        } else {
            Ui.dim("Saved in this project");
        }
        if (a.isLinked() && ImGui.button("Make local")) s.actions.run("asm.makelocal");
        if (a.isLinked()) ImGui.sameLine();
        if (ImGui.button("Break up")) s.actions.run("asm.breakup");
        ImGui.sameLine();
        if (ImGui.button("Realise")) s.actions.run("asm.realise");
        Ui.tooltip("Break up into independent objects with their own file copies");
        if (a.isLinked()) {
            ImGui.sameLine();
            if (ImGui.button("Open source")) s.actions.run("asm.open");
            ImGui.sameLine();
            if (ImGui.button("Reload")) s.actions.run("asm.reload");
            Ui.tooltip("Read the linked file again");
            if (!locked) assemblyParametersSection(s, a);
        }
        if (!a.isLinked()) {
            ImGui.sameLine();
            if (ImGui.button("Save as linked")) s.actions.run("asm.savelasm");
            Ui.tooltip("Write the parts to files/assemblies/ as a .lasm and link it");
        }
        if (exportBlock != null) ImGui.beginDisabled();
        if (ImGui.button("Export .zip")) s.actions.run("export.zip");
        ImGui.sameLine();
        if (ImGui.button("Bake to .litematic")) s.actions.run("export.bake");
        if (exportBlock != null) {
            ImGui.endDisabled();
            Ui.tooltip("Disabled: " + exportBlock);
        }
        if (ImGui.button("Build job for Manhattan / LLM")) s.actions.run("export.manhattan");
        Ui.tooltip("Copies every placement here, array copies included, with position, size and blocks: paste it to an LLM to write the Manhattan build script");
        frontSection(s, a);
        modifiersSection(s, a, a.mods(), true, true, locked);
    }

    // A cached definition is read-only. Socket wiring changes only when it is reloaded.
    private static final java.util.Map<String,dev.vitruvius.editor.workbench.PythonNode.Param> controls =
            new java.util.HashMap<>();
    private static final long LASM_STAT_TTL_NS = 1_000_000_000L;
    private static java.nio.file.Path cachedLasmPath;
    private static long cachedLasmMtime;
    private static long cachedLasmSize;
    private static long cachedLasmCheckedNs;
    private static dev.vitruvius.editor.io.AssemblyIo.Lasm cachedLasm;
    private static UUID cachedReadoutNode;
    private static java.nio.file.Path cachedReadoutPath;
    private static long cachedReadoutMtime;
    private static java.util.Map<String, com.google.gson.JsonElement> cachedReadoutOverrides;
    private static volatile java.util.Map<String, Object> cachedReadouts = java.util.Map.of();
    private static volatile java.util.concurrent.CompletableFuture<Void> readoutTask;
    private static volatile java.util.concurrent.atomic.AtomicBoolean readoutCancel = new java.util.concurrent.atomic.AtomicBoolean();
    private static volatile long readoutGeneration;
    private static final dev.vitruvius.editor.workbench.EvaluationCache READOUT_CACHE = new dev.vitruvius.editor.workbench.EvaluationCache();
    private static final java.util.concurrent.ExecutorService READOUT_WORKER = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "vitruvius-hda-readout");
        t.setDaemon(true);
        return t;
    });
    private static final ImString HDA_PARAM_FILTER = new ImString(64);
    private static final ImString HDA_PRESET_NAME = new ImString("Preset", 64);
    private static String focusedParamId;
    private static UUID copyPreviewFor;
    private static dev.vitruvius.editor.mc.AssetWorldCopy.DiffSummary copyPreview;
    private static final String[] DYE_NAMES = {
            "White", "Orange", "Magenta", "Light blue", "Yellow", "Lime", "Pink", "Gray",
            "Light gray", "Cyan", "Purple", "Blue", "Brown", "Green", "Red", "Black"
    };
    private static final int[] DYE_COLORS = {
            0xF9FFFE, 0xF9801D, 0xC74EBD, 0x3AB3DA, 0xFED83D, 0x80C71F, 0xF38BAA, 0x474F52,
            0x9D9D97, 0x169C9C, 0x8932B8, 0x3C44AA, 0x835432, 0x5E7C16, 0xB02E26, 0x1D1D21
    };

    private static dev.vitruvius.editor.io.AssemblyIo.Lasm cachedLasm(java.nio.file.Path file) {
        if (file == null) return null;
        long now = System.nanoTime();
        if (cachedLasm != null && file.equals(cachedLasmPath) && (now - cachedLasmCheckedNs) < LASM_STAT_TTL_NS) {
            return cachedLasm;
        }
        if (!java.nio.file.Files.isRegularFile(file)) return null;
        try {
            long mtime = java.nio.file.Files.getLastModifiedTime(file).toMillis();
            long size = java.nio.file.Files.size(file);
            cachedLasmCheckedNs = now;
            if (file.equals(cachedLasmPath) && mtime == cachedLasmMtime && size == cachedLasmSize && cachedLasm != null) return cachedLasm;
            cachedLasm = dev.vitruvius.editor.io.AssemblyIo.read(file);
            controls.clear();
            cachedLasmPath = file;
            cachedLasmMtime = mtime;
            cachedLasmSize = size;
            return cachedLasm;
        } catch (java.io.IOException e) {
            return null;
        }
    }

    private static void invalidateCachedLasm() {
        cachedLasmPath = null;
        cachedLasmCheckedNs = 0L;
        cachedLasm = null;
        cachedReadoutNode = null;
        readoutCancel.set(true);
        var task = readoutTask;
        if (task != null && !task.isDone()) task.cancel(true);
        READOUT_CACHE.clear();
    }

    private static void assemblyParametersSection(EditorSession s, AssemblyNode a) {
        java.nio.file.Path file = s.linkTarget(a, null);
        var lasm = cachedLasm(file);
        if (lasm == null || lasm.graph == null) return;
        var version = dev.vitruvius.editor.workbench.ProceduralAssets.version(lasm);
        if (version != null) {
            var next = dev.vitruvius.editor.workbench.ProceduralAssets.latest(s, version);
            if (next != null && ImGui.button("Update asset")) s.updateAsset(a, next);
            if (net.minecraft.client.Minecraft.getInstance().getSingleplayerServer() != null) {
                String copyBlock = s.linkExportBlockReason(a);
                if (copyBlock != null) ImGui.beginDisabled();
                if (ImGui.button("Copy blocks into world")) {
                    copyPreviewFor = a.id();
                    copyPreview = dev.vitruvius.editor.mc.AssetWorldCopy.preview(s, a);
                    ImGui.openPopup("Copy asset blocks?");
                }
                if (copyBlock != null) {
                    ImGui.endDisabled();
                    Ui.tooltip("Disabled: " + copyBlock);
                }
                if (ImGui.beginPopupModal("Copy asset blocks?", imgui.flag.ImGuiWindowFlags.AlwaysAutoResize)) {
                    ImGui.text("This replaces world blocks occupied by the asset output.");
                    if (copyPreview != null && a.id().equals(copyPreviewFor)) {
                        if (copyPreview.error() != null) {
                            Ui.colored(MubTheme.ERR, "Preview failed: " + copyPreview.error());
                        } else {
                            ImGui.text(String.format(java.util.Locale.ROOT,
                                    "Total: %,d   ·   +%d new   ·   %d replace   ·   %d unchanged",
                                    copyPreview.total(), copyPreview.added(), copyPreview.replaced(), copyPreview.unchanged()));
                            if (copyPreview.outOfBounds() > 0) {
                                Ui.colored(MubTheme.ERR, copyPreview.outOfBounds() + " block(s) are outside loaded world bounds!");
                            }
                        }
                    }
                    boolean blocked = copyPreview != null && (copyPreview.error() != null || copyPreview.outOfBounds() > 0);
                    if (blocked) ImGui.beginDisabled();
                    if (ImGui.button("Copy blocks")) {
                        ImGui.closeCurrentPopup();
                        dev.vitruvius.editor.mc.AssetWorldCopy.commit(s, a);
                    }
                    if (blocked) ImGui.endDisabled();
                    ImGui.sameLine();
                    if (ImGui.button("Cancel")) ImGui.closeCurrentPopup();
                    ImGui.endPopup();
                }
            }
        }
        List<dev.vitruvius.editor.workbench.AssemblyGraph.Node> inputs = new java.util.ArrayList<>();
        for (var gn : lasm.graph.nodes) {
            if (dev.vitruvius.editor.workbench.ProceduralAssets.supported(gn)
                    && dev.vitruvius.editor.workbench.ProceduralAssets.exposed(lasm, gn.id)) {
                inputs.add(gn);
            }
        }
        if (inputs.isEmpty()) return;
        Ui.section("Assembly Parameters");

        // Status strip: block count, eval time, handles toggle, and cached error actions
        var meta = s.linkedMetadata(a);
        var problemInfo = s.linkProblemInfo(a);
        String exportBlock = s.linkExportBlockReason(a);
        if (meta != null) {
            double ms = meta.evalNanos() / 1_000_000.0;
            String info = String.format(java.util.Locale.ROOT, "%,d blocks%s · %.1f ms%s",
                    meta.blockCount(),
                    meta.regionCount() > 0 ? " · " + meta.regionCount() + " regions" : "",
                    ms,
                    (problemInfo != null && problemInfo.stalePreviewRetained()) ? " · STALE" : "");
            Ui.smallDim(info);
            ImGui.sameLine();
            if (ImGui.smallButton(s.handleEdit.enabled ? "Handles ✓" : "Handles")) {
                s.handleEdit.enabled = !s.handleEdit.enabled;
            }
            Ui.tooltip("Toggle in-world interactive handles and guides for this HDA.");
            boolean hasRoutes = meta.notes() != null && (!meta.notes().routes.isEmpty() || !meta.notes().paintChannels.isEmpty());
            if (hasRoutes) {
                ImGui.sameLine();
                boolean painting = s.routePaint.active && a.id().equals(s.routePaint.ownerId);
                if (ImGui.smallButton(painting ? "Route Paint ✓" : "Route Paint")) {
                    s.routePaint.toggle(s, a);
                }
                Ui.tooltip("Open Blender-style Route Paint tool to paint modes, heights, masks, and embankment slopes.");
            }
            if (meta.notes() != null && !meta.notes().diagnostics.isEmpty()) {
                var dedup = dev.vitruvius.editor.workbench.EvaluationReport.deduplicate(meta.notes().diagnostics);
                int errs = (int) dedup.stream()
                        .filter(d -> d.severity() == dev.vitruvius.editor.workbench.Diagnostic.Severity.ERROR).count();
                int warns = (int) dedup.stream()
                        .filter(d -> d.severity() == dev.vitruvius.editor.workbench.Diagnostic.Severity.WARNING).count();
                if (errs > 0 || warns > 0) {
                    ImGui.sameLine();
                    Ui.colored(errs > 0 ? MubTheme.ERR : 0xFFB020,
                            (errs > 0 ? errs + " err " : "") + (warns > 0 ? warns + " warn" : ""));
                }
            }
        }
        if (problemInfo != null) {
            String badge = switch (problemInfo.kind()) {
                case VALIDATION_BLOCKED -> problemInfo.stalePreviewRetained() ? "Invalid parameters · showing last valid preview (STALE)" : "Invalid parameters";
                case EVAL_ERROR -> problemInfo.stalePreviewRetained() ? "Evaluation error · showing last valid preview (STALE)" : "Evaluation error";
                case PARSE_ERROR -> "Parse error";
                case UNREADABLE -> "File unreadable";
                case NONE -> "";
            };
            Ui.colored(MubTheme.ERR, badge);
            var dedup = dev.vitruvius.editor.workbench.EvaluationReport.deduplicate(problemInfo.diagnostics());
            if (!dedup.isEmpty()) {
                for (var d : dedup) {
                    ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(d.severity() == dev.vitruvius.editor.workbench.Diagnostic.Severity.ERROR ? MubTheme.ERR : 0xFFB020));
                    ImGui.textWrapped(d.severity() + ": " + d.text());
                    ImGui.popStyleColor();
                }
            } else {
                ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(MubTheme.ERR));
                ImGui.textWrapped(problemInfo.summary());
                ImGui.popStyleColor();
            }
            for (String ctrlId : problemInfo.affectedControls()) {
                var cn = lasm.graph.find(ctrlId);
                String ctrlLabel = cn != null && cn.name != null && !cn.name.isBlank() ? cn.name : ctrlId;
                if (ImGui.smallButton("Focus " + ctrlLabel + "##foc_" + ctrlId)) {
                    focusedParamId = ctrlId;
                }
                if (a.paramOverrides().containsKey(ctrlId)) {
                    ImGui.sameLine();
                    if (ImGui.smallButton("Reset " + ctrlLabel + "##rst_diag_" + ctrlId)) {
                        s.setAssetControl(a, ctrlId, null);
                    }
                }
            }
            if (!a.paramOverrides().isEmpty() && ImGui.smallButton("Reset all overrides")) {
                s.actions.execute(new dev.vitruvius.editor.ops.EditAssemblyAsset(a, (AssemblyNode.Link) a.source(), java.util.Map.of()));
            }
            ImGui.sameLine();
            if (ImGui.smallButton("Reload##hda_err")) {
                invalidateCachedLasm();
                s.reloadLinks();
            }
        }
        if (exportBlock != null && net.minecraft.client.Minecraft.getInstance().getSingleplayerServer() != null) {
            Ui.smallDim("World copy & export disabled until errors are resolved.");
        }

        // Presets + copy/paste params bar
        drawHdaPresetsBar(s, a, file, lasm, inputs);
        ElevationPanel.draw(s, a);

        // Parameter search bar for larger HDAs
        String filterText = "";
        if (inputs.size() > 5) {
            ImGui.setNextItemWidth(-1);
            ImGui.inputTextWithHint("##hda_filter_" + a.id(), "Filter parameters…", HDA_PARAM_FILTER);
            filterText = HDA_PARAM_FILTER.get().strip().toLowerCase(java.util.Locale.ROOT);
        }

        java.util.Map<String, Object> readouts = resolveAssemblyReadouts(a, file, lasm, inputs);
        java.util.Map<String, Object> effective = buildEffectiveValueMap(a, lasm, inputs, readouts);

        List<dev.vitruvius.editor.workbench.AssemblyGraph.Node> ungrouped = new java.util.ArrayList<>();
        java.util.Map<String, List<dev.vitruvius.editor.workbench.AssemblyGraph.Node>> folders = new java.util.LinkedHashMap<>();
        for (var gn : inputs) {
            if (gn.paramUi != null && !dev.vitruvius.editor.workbench.ParamUiSpec.evaluateCondition(gn.paramUi.visibleWhen, effective)) {
                continue;
            }
            if (!filterText.isEmpty()) {
                String hay = ((gn.name == null ? "" : gn.name) + " "
                        + (gn.paramUi != null ? gn.paramUi.folder + " " + gn.paramUi.tooltip : "")).toLowerCase(java.util.Locale.ROOT);
                if (!hay.contains(filterText)) continue;
            }
            String folder = gn.paramUi != null ? gn.paramUi.folder.strip() : "";
            if (folder.isEmpty()) ungrouped.add(gn);
            else folders.computeIfAbsent(folder, ignored -> new java.util.ArrayList<>()).add(gn);
        }
        for (var gn : ungrouped) drawAssemblyParameter(s, a, lasm, gn, readouts, effective);
        for (var entry : folders.entrySet()) {
            String folder = entry.getKey();
            String folderKey = "hda_folder_" + a.id() + "_" + folder;
            boolean open = !COLLAPSED.contains(folderKey);
            boolean folderModified = entry.getValue().stream().anyMatch(gn -> a.paramOverrides().containsKey(gn.id));
            float availW = ImGui.getContentRegionAvailX();
            float rowH = ImGui.getFrameHeight();
            float resetW = 50f * Ui.s();
            float gap = 4f * Ui.s();
            var layout = FolderHeaderLayout.compute(ImGui.getCursorScreenPosX(), ImGui.getCursorScreenPosY(),
                    availW, rowH, resetW, gap, folderModified);
            if (ImGui.button((open ? "▼ " : "▶ ") + folder + "##hdr_" + folderKey, layout.headerRect().w(), rowH)) {
                if (open) COLLAPSED.add(folderKey);
                else COLLAPSED.remove(folderKey);
                open = !open;
            }
            if (folderModified && layout.resetRect() != null) {
                ImGui.sameLine(0, gap);
                if (ImGui.button("Reset##fld_" + folderKey, layout.resetRect().w(), rowH)) {
                    var nextOv = new java.util.LinkedHashMap<>(a.paramOverrides());
                    for (var gn : entry.getValue()) nextOv.remove(gn.id);
                    s.actions.execute(new dev.vitruvius.editor.ops.EditAssemblyAsset(a, (AssemblyNode.Link) a.source(), nextOv));
                }
                Ui.tooltip("Reset all parameters in folder \"" + folder + "\" to their defaults.");
            }
            if (open) {
                for (var gn : entry.getValue()) drawAssemblyParameter(s, a, lasm, gn, readouts, effective);
            }
        }
        drawInspectionAndPosesSection(s, a, file, lasm);
    }

    private static boolean overlayChanged, overlayBroken, overlayClearance, overlayLight;
    private static final java.util.List<dev.vitruvius.editor.workbench.InspectionOverlayData.SavedPose> savedPoses = new java.util.ArrayList<>();
    private static final ImString POSE_NAME = new ImString("Pose 1", 48);
    private static dev.vitruvius.editor.workbench.GraphEvaluator.Geometry inspectionBaseline;
    private static dev.vitruvius.editor.workbench.InspectionOverlayData inspectionData;

    private static void drawInspectionAndPosesSection(
            EditorSession s, AssemblyNode a, java.nio.file.Path file, dev.vitruvius.editor.io.AssemblyIo.Lasm lasm) {
        if (!ImGui.collapsingHeader("Inspection & Test Poses##insp_" + a.id())) return;
        boolean changed = ImGui.checkbox("Changed blocks##ov_chg", overlayChanged);
        if (changed) overlayChanged = !overlayChanged;
        ImGui.sameLine();
        if (ImGui.checkbox("Broken boundaries##ov_brk", overlayBroken)) overlayBroken = !overlayBroken;
        if (ImGui.checkbox("Clearance (<3)##ov_clr", overlayClearance)) overlayClearance = !overlayClearance;
        ImGui.sameLine();
        if (ImGui.checkbox("Light coverage##ov_lgt", overlayLight)) overlayLight = !overlayLight;
        if (overlayLight) {
            Ui.colored(0xFFB020, dev.vitruvius.editor.workbench.InspectionOverlayData.LIGHT_ESTIMATE_LABEL);
        }
        if (ImGui.smallButton("Compare / Refresh") && file != null && lasm.graph != null) {
            var cur = new dev.vitruvius.editor.workbench.GraphEvaluator(lasm.graph,
                    new dev.vitruvius.editor.workbench.WorkbenchFiles(file.getParent()), a.paramOverrides())
                    .geometry(lasm.graph.output);
            inspectionData = dev.vitruvius.editor.workbench.InspectionOverlayData.compute(cur, inspectionBaseline, 3, 7);
            dev.vitruvius.editor.world.WorldHandleEditor.setInspectionOverlay(a.id(), inspectionData,
                    overlayChanged, overlayBroken, overlayClearance, overlayLight);
        }
        ImGui.sameLine();
        if (ImGui.smallButton("Set Baseline") && file != null && lasm.graph != null) {
            inspectionBaseline = new dev.vitruvius.editor.workbench.GraphEvaluator(lasm.graph,
                    new dev.vitruvius.editor.workbench.WorkbenchFiles(file.getParent()), a.paramOverrides())
                    .geometry(lasm.graph.output);
        }
        if (inspectionData != null) Ui.smallDim(inspectionData.comparisonSummary());
        ImGui.separator();
        ImGui.setNextItemWidth(140 * Ui.s());
        ImGui.inputText("##pose_name", POSE_NAME);
        ImGui.sameLine();
        if (ImGui.smallButton("Save Pose") && !POSE_NAME.get().isBlank()) {
            savedPoses.add(new dev.vitruvius.editor.workbench.InspectionOverlayData.SavedPose(
                    POSE_NAME.get().strip(), a.paramOverrides()));
        }
        for (int i = 0; i < savedPoses.size(); i++) {
            var pose = savedPoses.get(i);
            if (ImGui.smallButton("Apply " + pose.name() + "##pose_" + i)) {
                s.actions.execute(new dev.vitruvius.editor.ops.EditAssemblyAsset(
                        a, (AssemblyNode.Link) a.source(), pose.overrides()));
            }
        }
    }

    private static java.util.Map<String, Object> buildEffectiveValueMap(
            AssemblyNode a, dev.vitruvius.editor.io.AssemblyIo.Lasm lasm,
            List<dev.vitruvius.editor.workbench.AssemblyGraph.Node> inputs,
            java.util.Map<String, Object> readouts) {
        java.util.Map<String, Object> map = new java.util.LinkedHashMap<>();
        var overrides = a.paramOverrides();
        for (var gn : inputs) {
            Object val;
            if (gn.paramUi != null && gn.paramUi.readOnly && readouts.containsKey(gn.id)) {
                val = readouts.get(gn.id);
            } else {
                var ov = overrides.get(gn.id);
                val = switch (gn.op) {
                    case NUMBER_INPUT -> (ov != null && ov.isJsonPrimitive() && ov.getAsJsonPrimitive().isNumber())
                            ? ov.getAsDouble() : gn.value;
                    case BLOCK_STATE_INPUT -> (ov != null && ov.isJsonPrimitive()) ? ov.getAsString() : gn.block;
                    case VECTOR_INPUT -> ov != null && ov.isJsonArray() ? ov.toString() : gn.vector;
                    case CURVE_INPUT -> curveData(a,gn.id,ov).points().size();
                    default -> gn.value;
                };
            }
            map.put(gn.id, val);
            if (gn.name != null && !gn.name.isBlank()) map.putIfAbsent(gn.name, val);
        }
        return map;
    }

    private static void drawHdaPresetsBar(
            EditorSession s, AssemblyNode a, java.nio.file.Path file,
            dev.vitruvius.editor.io.AssemblyIo.Lasm lasm,
            List<dev.vitruvius.editor.workbench.AssemblyGraph.Node> inputs) {
        com.google.gson.JsonObject presets = lasm.extra.has("presets") && lasm.extra.get("presets").isJsonObject()
                ? lasm.extra.getAsJsonObject("presets") : null;
        float sc = Ui.s();
        ImGui.setNextItemWidth(Math.max(90 * sc, ImGui.getContentRegionAvailX() - 122 * sc));
        String label = (presets == null || presets.isEmpty()) ? "Presets (none)" : "Apply preset…";
        if (ImGui.beginCombo("##hda_presets_" + a.id(), label)) {
            if (presets != null) {
                for (var e : presets.entrySet()) {
                    if (ImGui.selectable(e.getKey() + "##pre_" + e.getKey()) && e.getValue().isJsonObject()) {
                        java.util.Map<String, com.google.gson.JsonElement> next = new java.util.LinkedHashMap<>();
                        for (var pe : e.getValue().getAsJsonObject().entrySet()) next.put(pe.getKey(), pe.getValue().deepCopy());
                        s.actions.execute(new dev.vitruvius.editor.ops.EditAssemblyAsset(a, (AssemblyNode.Link) a.source(), next));
                    }
                }
            }
            ImGui.separator();
            ImGui.setNextItemWidth(130 * sc);
            ImGui.inputText("##new_pre", HDA_PRESET_NAME);
            ImGui.sameLine();
            if (ImGui.smallButton("Save") && file != null) {
                String name = HDA_PRESET_NAME.get().strip();
                if (!name.isEmpty()) {
                    try {
                        com.google.gson.JsonObject root = presets == null ? new com.google.gson.JsonObject() : presets.deepCopy();
                        com.google.gson.JsonObject saved = new com.google.gson.JsonObject();
                        for (var ov : a.paramOverrides().entrySet()) saved.add(ov.getKey(), ov.getValue().deepCopy());
                        root.add(name, saved);
                        lasm.extra.add("presets", root);
                        dev.vitruvius.editor.io.AssemblyIo.write(lasm, file);
                        invalidateCachedLasm();
                        s.toast(ToastQueue.Level.INFO, "Saved preset \"" + name + "\"");
                    } catch (java.io.IOException ex) {
                        s.toast(ToastQueue.Level.ERROR, "Failed to save preset: " + ex.getMessage());
                    }
                }
            }
            ImGui.endCombo();
        }
        ImGui.sameLine();
        if (ImGui.smallButton("Copy##hp")) {
            com.google.gson.JsonObject o = new com.google.gson.JsonObject();
            for (var e : a.paramOverrides().entrySet()) o.add(e.getKey(), e.getValue().deepCopy());
            ImGui.setClipboardText(o.toString());
            s.toast(ToastQueue.Level.INFO, "Copied HDA parameters");
        }
        Ui.tooltip("Copy parameter overrides to clipboard.");
        ImGui.sameLine();
        if (ImGui.smallButton("Paste##hp")) {
            try {
                var parsed = com.google.gson.JsonParser.parseString(ImGui.getClipboardText()).getAsJsonObject();
                java.util.Set<String> validIds = new java.util.HashSet<>();
                for (var gn : inputs) validIds.add(gn.id);
                var next = new java.util.LinkedHashMap<>(a.paramOverrides());
                for (var e : parsed.entrySet()) if (validIds.contains(e.getKey())) next.put(e.getKey(), e.getValue().deepCopy());
                s.actions.execute(new dev.vitruvius.editor.ops.EditAssemblyAsset(a, (AssemblyNode.Link) a.source(), next));
                s.toast(ToastQueue.Level.INFO, "Pasted HDA parameters");
            } catch (RuntimeException ex) {
                s.toast(ToastQueue.Level.WARN, "Clipboard does not hold valid HDA parameters");
            }
        }
        Ui.tooltip("Paste parameter overrides from clipboard.");
    }

    private static java.util.Map<String, Object> resolveAssemblyReadouts(
            AssemblyNode a, java.nio.file.Path file, dev.vitruvius.editor.io.AssemblyIo.Lasm lasm,
            List<dev.vitruvius.editor.workbench.AssemblyGraph.Node> inputs) {
        boolean anyReadOnly = false;
        for (var gn : inputs) {
            if (gn.paramUi != null && gn.paramUi.readOnly) { anyReadOnly = true; break; }
        }
        if (!anyReadOnly) return java.util.Map.of();
        var overrides = a.paramOverrides();
        if (a.id().equals(cachedReadoutNode) && java.util.Objects.equals(file, cachedReadoutPath)
                && cachedLasmMtime == cachedReadoutMtime && java.util.Objects.equals(overrides, cachedReadoutOverrides)) {
            return cachedReadouts;
        }
        // Snapshot immutable inputs and evaluate off the render thread so UI never stutters.
        var graphCopy = lasm.graph.copy();
        var ovCopy = new java.util.LinkedHashMap<>(overrides);
        var roIds = new java.util.ArrayList<String>();
        for (var gn : inputs) if (gn.paramUi != null && gn.paramUi.readOnly) roIds.add(gn.id);
        UUID nodeId = a.id();
        long mtime = cachedLasmMtime;
        var prevTask = readoutTask;
        if (prevTask != null && !prevTask.isDone()) {
            readoutCancel.set(true);
            prevTask.cancel(true);
        }
        var cancel = new java.util.concurrent.atomic.AtomicBoolean();
        readoutCancel = cancel;
        long gen = ++readoutGeneration;
        readoutTask = java.util.concurrent.CompletableFuture.runAsync(() -> {
            java.util.Map<String, Object> out = new java.util.HashMap<>();
            long deadline = System.nanoTime() + 1_500_000_000L;
            try {
                var dir = file != null ? file.getParent() : null;
                READOUT_CACHE.keyedBy(dir);
                dev.vitruvius.editor.workbench.GraphEvaluator.Sources src = dir != null
                        ? new dev.vitruvius.editor.workbench.WorkbenchFiles(dir)
                        : path -> new dev.vitruvius.editor.workbench.GraphEvaluator.Geometry();
                var eval = new dev.vitruvius.editor.workbench.GraphEvaluator(graphCopy, src, ovCopy)
                        .cached(READOUT_CACHE)
                        .generation(gen)
                        .cancelWhen(() -> cancel.get() || Thread.currentThread().isInterrupted() || System.nanoTime() > deadline);
                for (String roId : roIds) {
                    if (cancel.get() || gen != readoutGeneration) return;
                    try { out.put(roId, eval.evaluate(roId)); }
                    catch (java.util.concurrent.CancellationException e) { return; }
                    catch (RuntimeException ignored) { }
                }
            } catch (RuntimeException ignored) { }
            if (cancel.get() || gen != readoutGeneration) return;
            cachedReadoutNode = nodeId;
            cachedReadoutPath = file;
            cachedReadoutMtime = mtime;
            cachedReadoutOverrides = ovCopy;
            cachedReadouts = java.util.Map.copyOf(out);
        }, READOUT_WORKER);
        return a.id().equals(cachedReadoutNode) ? cachedReadouts : java.util.Map.of();
    }

    private static void commitDrag(EditorSession s, AssemblyNode a, String key, String id, int frame, com.google.gson.JsonElement edit) {
        boolean active = ImGui.isItemActive();
        boolean done = ImGui.isItemDeactivatedAfterEdit();
        java.nio.file.Path target = s.linkTarget(a, null);
        if (target != null) {
            if (active) dev.vitruvius.editor.mc.LasmCache.shared().setDragging(target, a, true);
            else if (done || ImGui.isItemDeactivated()) dev.vitruvius.editor.mc.LasmCache.shared().setDragging(target, a, false);
        }
        var result = drag.update(id,frame,edit,active,done);
        if (result != null && !result.equals(a.paramOverrides().get(key))) {
            s.undoStack().breakMerge();
            s.setAssetControl(a,key,result);
        }
    }

    private static final ParameterDrag drag = new ParameterDrag();
    private record ParsedCurve(com.google.gson.JsonElement source, dev.vitruvius.editor.workbench.Curve.OverrideData data) {}
    private static final java.util.Map<String,ParsedCurve> curves = new java.util.HashMap<>();
    private static java.util.UUID curveOwner;

    private static dev.vitruvius.editor.workbench.Curve.OverrideData curveData(
            AssemblyNode owner, String key, com.google.gson.JsonElement source) {
        if (!owner.id().equals(curveOwner)) {
            curves.clear();
            curveOwner = owner.id();
        }
        var parsed = curves.get(key);
        if (parsed == null || parsed.source() != source) {
            parsed = new ParsedCurve(source,dev.vitruvius.editor.workbench.Curve.parseOverride(source));
            curves.put(key,parsed);
        }
        return parsed.data();
    }

    private static java.util.concurrent.CompletableFuture<List<java.nio.file.Path>> geometryFiles;

    private static void geometryPicker(EditorSession s, AssemblyNode a, String key, String current) {
        var root = s.linkTarget(a,null).getParent();
        java.nio.file.Path selected = null;
        if (ImGui.button(current.isBlank() ? "Browse or drop schematic" : current + "##browse")) {
            var library = s.schematicsDir();
            geometryFiles = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                try (var files = java.nio.file.Files.walk(library)) {
                    return files.filter(p -> p.toString().endsWith(".litematic"))
                            .filter(p -> !p.toString().contains(".cache")).sorted().toList();
                } catch (java.io.IOException | java.io.UncheckedIOException ex) { return List.of(); }
            });
            ImGui.openPopup("schematics");
        }
        if (ImGui.beginDragDropTarget()) {
            if (ImGui.acceptDragDropPayload("VIT_ASSET") instanceof String path)
                selected = s.schematicsDir().resolve(path);
            ImGui.endDragDropTarget();
        }
        if (ImGui.beginPopup("schematics")) {
            var choices = geometryFiles.getNow(List.of());
            if (!geometryFiles.isDone()) ImGui.textDisabled("Loading schematics...");
            else if (choices.isEmpty()) ImGui.textDisabled("No local schematics");
            for (var path : choices) if (ImGui.selectable(s.schematicsDir().relativize(path).toString()))
                selected = path;
            ImGui.endPopup();
        }
        if (selected == null || !selected.toString().endsWith(".litematic")) return;
        try {
            var file = selected.toRealPath();
            var base = root.toRealPath();
            if (!file.startsWith(base)) {
                var folder = java.nio.file.Files.createDirectories(base.resolve("inputs")).toRealPath();
                if (!folder.startsWith(base)) throw new java.io.IOException("Invalid input folder");
                var copy = folder.resolve(file.getFileName());
                if (java.nio.file.Files.exists(copy) && java.nio.file.Files.mismatch(file,copy)!=-1)
                    copy = folder.resolve(java.util.UUID.randomUUID()+"-"+file.getFileName());
                if (!java.nio.file.Files.exists(copy)) java.nio.file.Files.copy(file,copy);
                file = copy;
            }
            s.setAssetControl(a,key,new com.google.gson.JsonPrimitive(base.relativize(file).toString().replace((char)92,'/')));
        } catch (java.io.IOException ex) {
            s.toast(dev.vitruvius.editor.ui.ToastQueue.Level.ERROR,ex.toString());
        }
    }

    private static void drawAssemblyParameter(
            EditorSession s, AssemblyNode a, dev.vitruvius.editor.io.AssemblyIo.Lasm lasm,
            dev.vitruvius.editor.workbench.AssemblyGraph.Node gn,
            java.util.Map<String, Object> readouts,
            java.util.Map<String, Object> effective) {
        String key = gn.id;
        var ui = gn.paramUi;
        String label = gn.name != null && !gn.name.isBlank() ? gn.name : key;
        String unit = ui != null ? ui.unit.strip() : "";
        String tooltip = ui != null ? ui.tooltip : "";
        com.google.gson.JsonElement ov = a.paramOverrides().get(key);
        boolean hasOverride = ov != null && !ov.isJsonNull();
        boolean enabled = ui == null || dev.vitruvius.editor.workbench.ParamUiSpec.evaluateCondition(ui.enabledWhen, effective);
        String widgetId = "hda_" + a.id() + "_" + key;
        ImGui.pushID(widgetId);
        if (key.equals(focusedParamId)) {
            ImGui.setScrollHereY(0.35f);
            focusedParamId = null;
        }
        int frame = ImGui.getFrameCount();
        var preview = drag.preview(widgetId,frame,ov);
        com.google.gson.JsonElement edit = null;

        if (ui != null && ui.readOnly) {
            ImGui.text(label);
            if (!tooltip.isBlank()) Ui.tooltip(tooltip);
            Object val = readouts.containsKey(key) ? readouts.get(key) : switch (gn.op) {
                case NUMBER_INPUT -> ui.clamp(gn.value, gn.integer);
                case VECTOR_INPUT -> ui.clamp(gn.vector);
                case BLOCK_STATE_INPUT -> gn.block;
                default -> gn.value;
            };
            String text = readoutTask != null && !readoutTask.isDone() && !readouts.containsKey(key)
                    ? "Computing…" : dev.vitruvius.editor.workbench.ParamUiSpec.formatReadout(gn, val);
            ImGui.beginDisabled();
            ImGui.setNextItemWidth(-1);
            ImString ro = new ImString(text, 256);
            ImGui.inputText("##v", ro, ImGuiInputTextFlags.ReadOnly);
            ImGui.endDisabled();
            if (!tooltip.isBlank()) Ui.tooltip(tooltip);
            ImGui.popID();
            return;
        }

        if (hasOverride) ImGui.getWindowDrawList().addCircleFilled(
                ImGui.getCursorScreenPosX()+4*Ui.s(), ImGui.getCursorScreenPosY()+ImGui.getFontSize()/2,
                3*Ui.s(), Ui.c(MubTheme.ACCENT));
        ImGui.setCursorPosX(ImGui.getCursorPosX()+12*Ui.s());
        ImGui.text(label);
        if (!tooltip.isBlank()) Ui.tooltip(tooltip);
        if (!unit.isEmpty()) {
            ImGui.sameLine();
            Ui.smallDim("(" + unit + ")");
        }
        if (hasOverride) {
            ImGui.sameLine(Math.max(80f, ImGui.getContentRegionMaxX() - 42 * Ui.s()));
            if (ImGui.smallButton("Reset##rst")) s.setAssetControl(a, key, null);
            Ui.tooltip("Reset \"" + label + "\" to default");
        }

        if (!enabled) ImGui.beginDisabled();
        switch (gn.op) {
            case NUMBER_INPUT -> {
                if (!controls.containsKey(key))
                    controls.put(key,dev.vitruvius.editor.workbench.PythonNode.exposedControl(lasm.graph,gn));
                var control = controls.get(key);
                double raw = preview != null && preview.isJsonPrimitive() && preview.getAsJsonPrimitive().isNumber()
                        ? preview.getAsDouble() : gn.value;
                var widget = ui != null && ui.widget != null ? ui.widget : dev.vitruvius.editor.workbench.ParamUiSpec.Widget.AUTO;
                List<String> choices = ui != null && ui.choices != null && !ui.choices.isEmpty()
                        ? ui.choices : (control != null ? control.choices() : List.of());
                boolean isChoice = (widget == dev.vitruvius.editor.workbench.ParamUiSpec.Widget.CHOICE && !choices.isEmpty())
                        || (widget == dev.vitruvius.editor.workbench.ParamUiSpec.Widget.AUTO && !choices.isEmpty()
                            && control != null && control.type() == dev.vitruvius.editor.workbench.PythonNode.ParamType.CHOICE);
                boolean isBool = widget == dev.vitruvius.editor.workbench.ParamUiSpec.Widget.TOGGLE
                        || (widget == dev.vitruvius.editor.workbench.ParamUiSpec.Widget.AUTO
                            && control != null && control.type() == dev.vitruvius.editor.workbench.PythonNode.ParamType.BOOL);
                boolean isColor = widget == dev.vitruvius.editor.workbench.ParamUiSpec.Widget.COLOR;
                boolean isInt = gn.integer || isColor || widget == dev.vitruvius.editor.workbench.ParamUiSpec.Widget.SEED
                        || (control != null && control.type() == dev.vitruvius.editor.workbench.PythonNode.ParamType.INT);
                boolean isSeed = widget == dev.vitruvius.editor.workbench.ParamUiSpec.Widget.SEED
                        || (widget == dev.vitruvius.editor.workbench.ParamUiSpec.Widget.AUTO && isInt
                            && label.toLowerCase(java.util.Locale.ROOT).contains("seed"));
                double value = ui != null ? ui.clamp(raw, isInt) : raw;
                Double min = ui != null && ui.min != null ? ui.min : (control != null ? control.min() : null);
                Double max = ui != null && ui.max != null ? ui.max : (control != null ? control.max() : null);
                float rollW = isSeed ? 42 * Ui.s() : 0f;
                ImGui.setNextItemWidth(-(rollW > 0 ? rollW + ImGui.getStyle().getItemSpacingX() : 1));
                if (isChoice) {
                    int current = Math.clamp((int) Math.round(value), 0, choices.size() - 1);
                    if (ImGui.beginCombo("##v", choices.get(current))) {
                        for (int i = 0; i < choices.size(); i++) {
                            if (ImGui.selectable(choices.get(i) + "##" + i, current == i))
                                s.setAssetControl(a, key, new com.google.gson.JsonPrimitive(i));
                        }
                        ImGui.endCombo();
                    }
                } else if (isColor) {
                    int current = Math.clamp((int) Math.round(value), 0, DYE_NAMES.length - 1);
                    if (ImGui.beginCombo("##v", DYE_NAMES[current])) {
                        for (int i = 0; i < DYE_NAMES.length; i++) {
                            if (ImGui.selectable("   " + DYE_NAMES[i] + "##dye" + i, current == i))
                                s.setAssetControl(a, key, new com.google.gson.JsonPrimitive(i));
                            var rmin = ImGui.getItemRectMin();
                            ImGui.getWindowDrawList().addRectFilled(rmin.x + 2, rmin.y + 3, rmin.x + 12, rmin.y + 13, Ui.c(DYE_COLORS[i]));
                        }
                        ImGui.endCombo();
                    }
                } else if (isBool) {
                    if (ImGui.checkbox("##v", value != 0))
                        s.setAssetControl(a, key, new com.google.gson.JsonPrimitive(value == 0 ? 1 : 0));
                } else if (isInt) {
                    int cur = (int) Math.round(value);
                    int[] buffer = {cur};
                    boolean edited;
                    if (!isSeed && min != null && max != null && Math.ceil(min) <= Math.floor(max)) {
                        ImGui.setNextItemWidth(-82*Ui.s());
                        edited = ImGui.sliderInt("##v", buffer, (int) Math.ceil(min), (int) Math.floor(max), "");
                        if ("Lane Width".equals(gn.name)) dev.vitruvius.editor.EditorUiTest.highwaySlider();
                    } else {
                        float speed = ui != null && ui.step > 0 ? Math.max(0.1f, (float) ui.step) : 0.2f;
                        int lo = min != null ? (int) Math.ceil(min) : Integer.MIN_VALUE;
                        int hi = max != null ? (int) Math.floor(max) : Integer.MAX_VALUE;
                        edited = ImGui.dragInt("##v", buffer, speed, lo, hi);
                    }
                    if (edited) {
                        double next = ui != null ? ui.snap(buffer[0], true) : buffer[0];
                        if (min != null) next = Math.max(Math.ceil(min), next);
                        if (max != null) next = Math.min(Math.floor(max), next);
                        int finalNext = (int) Math.round(next);
                        edit = new com.google.gson.JsonPrimitive(finalNext);
                    }
                    commitDrag(s,a,key,widgetId,frame,edit);
                    if (!isSeed && min != null && max != null && Math.ceil(min) <= Math.floor(max)) {
                        ImGui.sameLine();
                        ImGui.textUnformatted(Integer.toString(buffer[0]));
                    }
                    if (isSeed) {
                        ImGui.sameLine();
                        if (ImGui.button("Roll", rollW, 0)) {
                            int next = java.util.concurrent.ThreadLocalRandom.current().nextInt(1, 100_000);
                            s.setAssetControl(a, key, new com.google.gson.JsonPrimitive(next));
                        }
                        Ui.tooltip("Generate a random seed.");
                    }
                } else {
                    float[] buffer = {(float) value};
                    boolean edited;
                    if (min != null && max != null && min <= max) {
                        ImGui.setNextItemWidth(-82*Ui.s());
                        edited = ImGui.sliderFloat("##v", buffer, min.floatValue(), max.floatValue(), "");
                    } else {
                        float speed = ui != null && ui.step > 0 ? (float) ui.step : 0.05f;
                        float lo = min != null ? min.floatValue() : -Float.MAX_VALUE;
                        float hi = max != null ? max.floatValue() : Float.MAX_VALUE;
                        edited = ImGui.dragFloat("##v", buffer, speed, lo, hi, "%.4g");
                    }
                    if (edited && Float.isFinite(buffer[0])) {
                        double next = ui != null ? ui.snap(buffer[0], false) : buffer[0];
                        if (min != null) next = Math.max(min, next);
                        if (max != null) next = Math.min(max, next);
                        edit = new com.google.gson.JsonPrimitive(next);
                    }
                    commitDrag(s,a,key,widgetId,frame,edit);
                    if (min != null && max != null && min <= max) {
                        ImGui.sameLine();
                        ImGui.textUnformatted(String.format(java.util.Locale.ROOT,"%.4g",buffer[0]));
                    }
                }
            }
            case VECTOR_INPUT -> {
                dev.vitruvius.editor.workbench.Vec3d def = gn.vector != null ? gn.vector : dev.vitruvius.editor.workbench.Vec3d.ZERO;
                float[] buf = {(float) def.x(), (float) def.y(), (float) def.z()};
                if (preview != null && preview.isJsonArray() && preview.getAsJsonArray().size() >= 3) {
                    var arr = preview.getAsJsonArray();
                    buf[0] = arr.get(0).getAsFloat();
                    buf[1] = arr.get(1).getAsFloat();
                    buf[2] = arr.get(2).getAsFloat();
                }
                if (ui != null) {
                    buf[0] = (float) ui.clamp(buf[0], false);
                    buf[1] = (float) ui.clamp(buf[1], false);
                    buf[2] = (float) ui.clamp(buf[2], false);
                }
                float lo = ui != null && ui.min != null ? ui.min.floatValue() : -Float.MAX_VALUE;
                float hi = ui != null && ui.max != null ? ui.max.floatValue() : Float.MAX_VALUE;
                float speed = ui != null && ui.step > 0 ? (float) ui.step : 0.05f;
                ImGui.setNextItemWidth(-1);
                if (ImGui.dragFloat3("##v", buf, speed, lo, hi, "%.4g")
                        && Float.isFinite(buf[0]) && Float.isFinite(buf[1]) && Float.isFinite(buf[2])) {
                    var arr = new com.google.gson.JsonArray();
                    arr.add(ui != null ? ui.snap(buf[0], false) : (double) buf[0]);
                    arr.add(ui != null ? ui.snap(buf[1], false) : (double) buf[1]);
                    arr.add(ui != null ? ui.snap(buf[2], false) : (double) buf[2]);
                    edit = arr;
                }
                commitDrag(s,a,key,widgetId,frame,edit);
            }
            case BLOCK_STATE_INPUT -> {
                String val = hasOverride && ov.isJsonPrimitive() ? ov.getAsString() : (gn.block != null ? gn.block : "minecraft:stone");
                BlockSelector.SHARED.drawField("hda-" + a.id() + "-" + key, val, BlockSelector.Options.SINGLE,
                        chosen -> {
                            if (!chosen.equals(val)) s.setAssetControl(a, key, new com.google.gson.JsonPrimitive(chosen));
                        });
            }
            case GEOMETRY_INPUT -> {
                geometryPicker(s,a,key,hasOverride ? ov.getAsString() : "");
            }
            case CURVE_INPUT -> {
                var data=curveData(a,key,ov);
                if("Highway_Route".equals(gn.name) || data.alignment()!=null){
                    if(data.alignment()==null) data=new dev.vitruvius.editor.workbench.Curve.OverrideData(
                        data.points(),data.closed(),false,data.terrain(),new dev.vitruvius.editor.workbench.AlignmentData.Settings());
                    AlignmentProfilePanel.draw(s,a,key,data);
                }
                boolean editing = s.curveEdit.isEditing(a.id(), key);
                Ui.smallDim(String.format(java.util.Locale.ROOT, "%d points · %.1f blocks%s%s",
                        data.points().size(),
                        dev.vitruvius.editor.world.WorldCurveEditor.curveLength(data.points(), data.closed()),
                        data.smooth() ? " · smooth" : "",
                        data.closed() ? " · closed" : ""));
                if (ImGui.smallButton(editing ? "Done" : "Draw Curve")) {
                    if (editing) s.curveEdit.finish(s);
                    else s.curveEdit.startDraw(s, a, key, data);
                }
                Ui.tooltip("Click directly on Minecraft terrain or schematics to append curve points.");
                if (!data.points().isEmpty()) {
                    ImGui.sameLine();
                    if (ImGui.smallButton("Edit Pts")) s.curveEdit.startEdit(s, a, key, data);
                    ImGui.sameLine();
                    if (data.alignment()==null && ImGui.smallButton(data.smooth() ? "Smooth ✓" : "Smooth")) {
                        s.setAssetControl(a, key, dev.vitruvius.editor.workbench.Curve.toOverrideJson(
                                data.points(), data.closed(), !data.smooth()));
                    }
                    ImGui.sameLine();
                    if (ImGui.smallButton(data.closed() ? "Closed ✓" : "Closed")) {
                        s.setAssetControl(a, key, dev.vitruvius.editor.workbench.Curve.toOverrideJson(
                                new dev.vitruvius.editor.workbench.Curve.OverrideData(data.points(), !data.closed(), data.smooth(),data.terrain(),data.alignment())));
                    }
                    if (ImGui.smallButton("Drop to Terrain")) {
                        boolean wasActive = s.curveEdit.isEditing(a.id(), key);
                        if (!wasActive) s.curveEdit.startEdit(s, a, key, data);
                        s.curveEdit.conformToTerrain(s);
                        if (!wasActive) s.curveEdit.finish(s);
                    }
                    ImGui.sameLine();
                    if (ImGui.smallButton("+Y")) {
                        var raised = new java.util.ArrayList<dev.vitruvius.editor.workbench.Vec3d>(data.points().size());
                        for (var pt : data.points()) raised.add(new dev.vitruvius.editor.workbench.Vec3d(pt.x(), pt.y() + 1, pt.z()));
                        s.setAssetControl(a, key, dev.vitruvius.editor.workbench.Curve.toOverrideJson(
                                new dev.vitruvius.editor.workbench.Curve.OverrideData(raised, data.closed(), data.smooth(), data.terrain(), data.alignment())));
                    }
                    Ui.tooltip("Raise the entire curve by 1 block.");
                    ImGui.sameLine();
                    if (ImGui.smallButton("-Y")) {
                        var lowered = new java.util.ArrayList<dev.vitruvius.editor.workbench.Vec3d>(data.points().size());
                        for (var pt : data.points()) lowered.add(new dev.vitruvius.editor.workbench.Vec3d(pt.x(), pt.y() - 1, pt.z()));
                        s.setAssetControl(a, key, dev.vitruvius.editor.workbench.Curve.toOverrideJson(
                                new dev.vitruvius.editor.workbench.Curve.OverrideData(lowered, data.closed(), data.smooth(), data.terrain(), data.alignment())));
                    }
                    Ui.tooltip("Lower the entire curve by 1 block.");
                    ImGui.sameLine();
                    if (ImGui.smallButton("Reverse")) {
                        var rev = new java.util.ArrayList<>(data.points());
                        java.util.Collections.reverse(rev);
                        s.setAssetControl(a, key, dev.vitruvius.editor.workbench.Curve.toOverrideJson(new dev.vitruvius.editor.workbench.Curve.OverrideData(rev,data.closed(),data.smooth(),data.terrain(),data.alignment())));
                    }
                    ImGui.sameLine();
                    if (ImGui.smallButton("Clear")) {
                        s.setAssetControl(a, key, dev.vitruvius.editor.workbench.Curve.toOverrideJson(List.of(), false, false));
                    }
                }
            }
            default -> {}
        }
        if (!tooltip.isBlank()) Ui.tooltip(tooltip);
        if (gn.op == dev.vitruvius.editor.workbench.AssemblyGraph.Op.VECTOR_INPUT) {
            boolean picking = a.id().equals(s.assetPointOwner) && key.equals(s.assetPointControl);
            if (ImGui.smallButton(picking ? "Cancel picking" : "Pick point in viewport")) {
                s.assetPointOwner = picking ? null : a.id();
                s.assetPointControl = picking ? null : key;
            }
            if (picking) Ui.smallDim("Click a surface in the viewport.");
        }
        if (!enabled) ImGui.endDisabled();
        ImGui.popID();
    }

    private static void areaBody(EditorSession s, ExternalNode e, boolean locked) {
        var type = dev.vitruvius.api.ObjectTypes.get(e.typeId());
        Ui.section(type != null ? type.displayName() : "Missing mod");
        if (type == null) {
            Ui.colored(MubTheme.GUTTER, "The mod that provides \"" + e.typeId() + "\" is not installed.");
            Ui.smallDim("The object keeps its data and saves it unchanged. It can still be moved, hidden and deleted.");
        } else {
            com.google.gson.JsonObject work = e.data().deepCopy();
            ImPropertyUi ui = new ImPropertyUi();
            try {
                type.drawProperties(work, ui);
            } catch (RuntimeException | LinkageError ex) {
                Ui.colored(MubTheme.ERR, "The properties of " + e.typeId() + " failed: " + ex.getClass().getSimpleName());
            }
            if (ui.changed()) s.actions.execute(new dev.vitruvius.editor.ops.SetExternalData(e.id(), work));
            if (!locked && dev.vitruvius.editor.world.BoxEdit.canEdit(e)) {
                boxesSection(s, e);
            }
        }
        modifiersSection(s, e, e.mods(), true, false, locked);
        ImGui.dummy(0, 6);
        ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(Ui.AREA));
        ImGui.textWrapped("This kind of object never changes schematic blocks and takes no part in Booleans or the front order.");
        ImGui.popStyleColor();
    }

    private static void boxesSection(EditorSession s, ExternalNode e) {
        float sc = Ui.s();
        Ui.section("Boxes");
        boolean on = s.boxEdit.active();
        if (ImGui.button(on ? "Done editing boxes (E)" : "Edit boxes (E)")) {
            if (on) s.boxEdit.exit();
            else s.boxEdit.enter();
        }
        Ui.smallDim("Drag or click/hover a side in 3D and type a length (or ±delta). Shift + drag adds a box, X deletes.");
        List<Box> boxes = dev.vitruvius.editor.world.BoxEdit.boxesOf(e);
        if (boxes.isEmpty()) return;
        Transform world = s.scene().worldTransform(e);
        int activeIdx = s.boxEdit.selectedBox();
        ImDrawList dl = ImGui.getWindowDrawList();
        for (int i = 0; i < boxes.size(); i++) {
            Box local = boxes.get(i);
            Vec3i wSize = local.transformed(world).size();
            boolean isSel = on && i == activeIdx;
            ImGui.pushID("box_" + i);
            ImGui.dummy(0, 2 * sc);
            float y0 = ImGui.getCursorScreenPosY();
            float x0 = ImGui.getCursorScreenPosX();
            int rgb = dev.vitruvius.editor.world.BoxEdit.boxColor(e, i);
            dl.addCircleFilled(x0 + 6 * sc, y0 + 10 * sc, 4 * sc, Ui.c(isSel ? MubTheme.ACCENT : rgb));
            ImGui.setCursorScreenPos(x0 + 16 * sc, y0);
            String title = "Box #" + (i + 1) + "  (" + wSize.x() + "×" + wSize.y() + "×" + wSize.z() + ")";
            boolean open;
            if (boxes.size() <= 3) {
                if (isSel) ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(MubTheme.ACCENT));
                if (ImGui.selectable(title + "##hdr", isSel, 0, ImGui.getContentRegionAvailX() - (boxes.size() > 1 ? 26 * sc : 0), 20 * sc)) {
                    if (on) s.boxEdit.selectBox(i);
                }
                if (isSel) ImGui.popStyleColor();
                open = true;
            } else {
                String key = "box:" + e.id() + ":" + i;
                boolean expanded = isSel || !COLLAPSED.contains(key);
                if (isSel) ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(MubTheme.ACCENT));
                if (ImGui.selectable((expanded ? "▾ " : "▸ ") + title + "##hdr", isSel, 0, ImGui.getContentRegionAvailX() - 26 * sc, 20 * sc)) {
                    if (on) s.boxEdit.selectBox(i);
                    if (COLLAPSED.contains(key)) COLLAPSED.remove(key);
                    else COLLAPSED.add(key);
                }
                if (isSel) ImGui.popStyleColor();
                open = expanded;
            }
            if (boxes.size() > 1) {
                ImGui.sameLine();
                if (ImGui.smallButton("×")) {
                    s.boxEdit.deleteBox(e, i);
                    ImGui.popID();
                    break;
                }
                Ui.tooltip("Delete Box #" + (i + 1));
            }
            if (open) {
                int[] lens = {wSize.x(), wSize.y(), wSize.z()};
                for (int a = 0; a < 3; a++) {
                    ImGui.pushID(a);
                    int next = boxLengthRow(e.id() + ":" + i + ":" + a, a, lens[a]);
                    if (next != lens[a] && next >= 1) {
                        int[] side = dev.vitruvius.editor.gizmo.FaceEdit.localSide(world, a, 1);
                        Box resized = dev.vitruvius.editor.gizmo.FaceEdit.withLength(local, side[0], side[1], next);
                        s.boxEdit.resizeBox(e, i, resized);
                        ImGui.popID();
                        ImGui.popID();
                        return;
                    }
                    ImGui.popID();
                }
            }
            ImGui.popID();
        }
    }

    private static String boxEditKey;
    private static final imgui.type.ImInt BOX_EDIT_VAL = new imgui.type.ImInt();

    /** One side-length row: [X/Y/Z tag][typed integer field][-][+]. Commits on Enter, blur, or stepper click. */
    private static int boxLengthRow(String key, int axis, int current) {
        float sc = Ui.s();
        float btn = 25 * sc, tag = 18 * sc, gap = ImGui.getStyle().getItemSpacingX();
        float fieldW = Math.max(60 * sc, ImGui.getContentRegionAvailX() - tag - 2 * btn - 3 * gap);
        ImDrawList dl = ImGui.getWindowDrawList();
        float x = ImGui.getCursorScreenPosX(), y = ImGui.getCursorScreenPosY(), h = 25 * sc;
        int axRgb = axisCol(axis);
        dl.addRectFilled(x, y, x + tag, y + h, Ui.c(axRgb, 0.16f), 0f);
        dl.addRect(x, y, x + tag, y + h, Ui.c(axRgb), 0f);
        MubTheme.push(MubTheme.monoS());
        dl.addText(x + (tag - ImGui.calcTextSizeX(AXES[axis])) * 0.5f, y + (h - ImGui.getFontSize()) * 0.5f, Ui.c(axRgb), AXES[axis]);
        ImGui.popFont();
        ImGui.dummy(tag, h);
        ImGui.sameLine();
        ImGui.setNextItemWidth(fieldW);
        boolean editing = key.equals(boxEditKey);
        imgui.type.ImInt v = editing ? BOX_EDIT_VAL : new imgui.type.ImInt(current);
        MubTheme.push(MubTheme.mono());
        ImGui.inputInt("##len", v, 0, 0, ImGuiInputTextFlags.AutoSelectAll);
        ImGui.popFont();
        if (ImGui.isItemActivated()) {
            boxEditKey = key;
            BOX_EDIT_VAL.set(v.get());
        }
        int out = current;
        if (ImGui.isItemDeactivatedAfterEdit()) {
            out = Math.max(1, v.get());
            boxEditKey = null;
        } else if (ImGui.isItemDeactivated()) {
            boxEditKey = null;
        }
        ImGui.sameLine();
        ImGui.pushButtonRepeat(true);
        boolean minus = ImGui.button("−", btn, 0);
        ImGui.sameLine();
        boolean plus = ImGui.button("+", btn, 0);
        ImGui.popButtonRepeat();
        int step = ImGui.getIO().getKeyShift() ? 16 : 1;
        if (minus) out = Math.max(1, current - step);
        if (plus) out = current + step;
        return out;
    }

    /** The widgets of {@link dev.vitruvius.api.PropertyUi} with ImGui. */
    private static final class ImPropertyUi implements dev.vitruvius.api.PropertyUi {
        private boolean changed;

        private void labelRow(String label) {
            ImGui.alignTextToFramePadding();
            ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(MubTheme.DIM));
            ImGui.text(label);
            ImGui.popStyleColor();
            ImGui.sameLine(110 * Ui.s());
            ImGui.setNextItemWidth(-1);
        }

        @Override
        public void section(String title) {
            Ui.section(title);
        }

        @Override
        public void text(String text) {
            ImGui.textWrapped(text);
        }

        @Override
        public void note(String text) {
            Ui.smallDim(text);
        }

        @Override
        public int intField(String label, int value) {
            labelRow(label);
            int[] field = {value};
            if (ImGui.dragInt("##" + label, field, 0.2f) && field[0] != value) {
                changed = true;
                return field[0];
            }
            return value;
        }

        @Override
        public double floatField(String label, double value) {
            labelRow(label);
            imgui.type.ImDouble v = new imgui.type.ImDouble(value);
            if (ImGui.inputDouble("##" + label, v) && v.get() != value) {
                changed = true;
                return v.get();
            }
            return value;
        }

        @Override
        public boolean checkbox(String label, boolean value) {
            ImBoolean v = new ImBoolean(value);
            if (ImGui.checkbox(label, v) && v.get() != value) {
                changed = true;
                return v.get();
            }
            return value;
        }

        @Override
        public String textField(String label, String value) {
            labelRow(label);
            ImString v = new ImString(value == null ? "" : value, 256);
            if (ImGui.inputText("##" + label, v) && !v.get().equals(value)) {
                changed = true;
                return v.get();
            }
            return value;
        }

        @Override
        public int combo(String label, int index, String... options) {
            labelRow(label);
            imgui.type.ImInt v = new imgui.type.ImInt(index);
            if (ImGui.combo("##" + label, v, options) && v.get() != index) {
                changed = true;
                return v.get();
            }
            return index;
        }

        @Override
        public boolean button(String label) {
            return ImGui.button(label);
        }

        @Override
        public boolean changed() {
            return changed;
        }

        @Override
        public void markChanged() {
            changed = true;
        }
    }

    private static void blocksSection(EditorSession s, ObjectNode o) {
        Ui.section("Blocks");
        Path f = s.fileOf(o);
        SchematicInfo.Info info = null;
        if (f != null) {
            try {
                info = SchematicInfo.shared().of(f);
            } catch (RuntimeException ignored) {
                // unreadable: shown as unknown below
            }
        }
        if (o.missing()) {
            Ui.colored(MubTheme.ERR, "Placement not found in Litematica.");
            return;
        }
        if (info == null) {
            Ui.dim(f == null ? "No file" : "The file cannot be read");
            return;
        }
        MubTheme.push(MubTheme.numM());
        long blocks = info.blockCount();                 // counted on a worker: -1 until it is ready
        ImGui.text(blocks < 0 ? "…" : String.format(Locale.ROOT, "%,d", blocks));
        ImGui.popFont();
        ImGui.sameLine();
        Ui.smallDim((blocks < 0 ? "counting · " : "counted · ") + info.size().x() + "×" + info.size().y() + "×" + info.size().z());
        DerivedFiles.Info di = DerivedFiles.shared().infoOf(o.id());
        if (di != null && di.status() == DerivedFiles.Status.BUILDING) {
            Ui.smallDim("Rebuilding the trimmed file…");
        } else if (di != null && di.removed() > 0) {
            Ui.colored(MubTheme.ERR, String.format(Locale.ROOT, "−%,d removed by front objects and Booleans", di.removed()));
        }
        shapeSection(s, o);
    }

    private static final imgui.type.ImInt[] SHAPE_SIZE = {new imgui.type.ImInt(1), new imgui.type.ImInt(1), new imgui.type.ImInt(1)};
    private static String shapeKey = "";

    /** Size fields of a generated shape (the same resize the viewport handles do). */
    private static void shapeSection(EditorSession s, ObjectNode o) {
        dev.vitruvius.shape.GeneratorSettings g = dev.vitruvius.editor.world.ShapeHandles.settingsOf(s, o);
        if (g == null) return;
        float sc = Ui.s();
        Ui.section("Shape");
        Vec3i size = dev.vitruvius.editor.world.ShapeHandles.sizeOf(g);
        String key = o.id() + ":" + size + ":" + o.transform().pos();
        if (!key.equals(shapeKey)) {
            shapeKey = key;
            SHAPE_SIZE[0].set(size.x());
            SHAPE_SIZE[1].set(size.y());
            SHAPE_SIZE[2].set(size.z());
        }
        if (g.spec().type() == dev.vitruvius.shape.ShapeType.CUSTOM) {
            Ui.smallDim("Custom 2D · " + size.x() + " x " + size.y() + " x " + size.z() + ". Change it in the Shape generator's sketchpad.");
            return;
        }
        Ui.smallDim(g.spec().type().displayName + " · drag the round handles in the viewport, or type a size");
        String[] names = {"X", "Y", "Z"};
        boolean commit = false;
        for (int a = 0; a < 3; a++) {
            boolean fixed = g.spec().type() == dev.vitruvius.shape.ShapeType.PLANE && g.spec().clamped().axis().ordinal() == a;
            if (fixed) ImGui.beginDisabled();
            ImGui.setNextItemWidth(130 * sc);
            boolean edited = ImGui.inputInt(names[a] + "##shapesize" + a, SHAPE_SIZE[a], 1, 8);
            if ((edited && !ImGui.isItemActive()) || ImGui.isItemDeactivatedAfterEdit()) commit = true;
            if (fixed) ImGui.endDisabled();
        }
        if (commit) {
            Vec3i ns = new Vec3i(clampSize(SHAPE_SIZE[0].get()), clampSize(SHAPE_SIZE[1].get()), clampSize(SHAPE_SIZE[2].get()));
            if (!ns.equals(size) && !dev.vitruvius.editor.world.ShapeHandles.resize(s, o, g, ns, o.transform().pos())) shapeKey = "";
        }
    }

    private static int clampSize(int v) {
        return Math.max(1, Math.min(dev.vitruvius.shape.ShapeSpec.MAX_SIZE, v));
    }

    private static void frontSection(EditorSession s, Node n) {
        float sc = Ui.s();
        Ui.section("Front order");
        List<Overlaps.Overlap> ovs = s.overlapsOf(n.id());
        int front = n instanceof HasFront f ? f.front() : 0;
        if (!ovs.isEmpty()) {
            ImDrawList dl = ImGui.getWindowDrawList();
            Ui.badge(dl, ImGui.getCursorScreenPosX() + ImGui.getContentRegionAvailX() - 34 * sc, ImGui.getCursorScreenPosY() - 22 * sc,
                    front > 0 ? "P" + front : "P-", MubTheme.FG, 0.12f, MubTheme.FG);
        }
        float sq = 25 * sc;
        if (ImGui.button("Front")) s.actions.run("front.front");
        ImGui.sameLine();
        if (ImGui.button("↑", sq, 0)) s.actions.run("front.forward");
        ImGui.sameLine();
        if (ImGui.button("↓", sq, 0)) s.actions.run("front.backward");
        ImGui.sameLine();
        if (ImGui.button("Back")) s.actions.run("front.back");
        if (ovs.isEmpty()) {
            Ui.smallDim("No overlaps. When objects overlap, the one in front (P1) keeps the blocks.");
            return;
        }
        for (Overlaps.Overlap ov : ovs) {
            boolean loser = ov.loser().equals(n.id());
            UUID other = loser ? ov.winner() : ov.loser();
            Node on = s.scene().byId(other);
            if (on == null) continue;
            long vol = ov.box().volume();
            long real = loser ? s.lostTo(n.id(), other) : s.lostTo(other, n.id());
            String text = (loser ? "Loses " : "Wins ") + (real >= 0 ? "" : "up to ") + String.format(Locale.ROOT, "%,d", real >= 0 ? real : vol) + " blocks "
                    + (loser ? "to " : "over ");
            ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(loser ? MubTheme.ERR : MubTheme.DIM));
            ImGui.text(text);
            ImGui.popStyleColor();
            ImGui.sameLine(0, 0);
            ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(MubTheme.ACCENT));
            ImGui.text(on.name());
            ImGui.popStyleColor();
            if (ImGui.isItemHovered()) {
                LiskovUiHost.setCursor(LiskovUiHost.Cursor.HAND);
                ImGui.setTooltip("Select " + on.name() + " (the number counts the overlapping box, not non-air blocks)");
                if (ImGui.isMouseClicked(0)) {
                    s.selection.set(other);
                    s.tree.reveal(on);
                    s.scrollToRow = other;
                }
            }
        }
    }

    private static void cutterSection(EditorSession s, ObjectNode o) {
        Ui.section("Cutter");
        boolean any = false;
        for (Node x : s.scene().allNodes()) {
            List<Modifier> mods = x instanceof ObjectNode ox ? ox.mods() : x instanceof AssemblyNode ax ? ax.mods() : List.of();
            for (Modifier m : mods) {
                if (m instanceof BooleanModifier bm && o.id().equals(bm.targetId)) {
                    any = true;
                    ImGui.text("Cuts ");
                    ImGui.sameLine(0, 0);
                    ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(MubTheme.ACCENT));
                    ImGui.text(x.name());
                    ImGui.popStyleColor();
                    if (ImGui.isItemHovered() && ImGui.isMouseClicked(0)) {
                        s.selection.set(x.id());
                        s.scrollToRow = x.id();
                    }
                    ImGui.sameLine(0, 0);
                    ImGui.text(" (" + bm.op.name().charAt(0) + bm.op.name().substring(1).toLowerCase(Locale.ROOT) + ")");
                }
            }
        }
        if (!any) Ui.dim("Nothing uses it as a cutter.");
        Ui.smallDim("Its own blocks are not counted, printed or pushed.");
        if (ImGui.smallButton("Show blocks (no longer a wire cutter)##unwire")) s.actions.execute(new dev.vitruvius.editor.ops.SetWire(o.id(), false));
    }

    // ------------------------------------------------------------------------------------------ project, folder, loose

    private static void projectBody(EditorSession s, ProjectNode p) {
        float sc = Ui.s();
        int objects = 0;
        for (Node x : p.subtree()) if (x instanceof ObjectNode) objects++;
        MubTheme.push(MubTheme.numM());
        ImGui.text(String.valueOf(objects));
        ImGui.popFont();
        ImGui.sameLine();
        Ui.smallDim("objects");
        Ui.section("Project");
        ImGui.text("World: " + (p.world().isEmpty() ? "(none)" : p.world()));
        ImGui.text("Origin: " + p.origin().x() + ", " + p.origin().y() + ", " + p.origin().z());
        ImGui.text("Sharing: " + (p.sync() == ProjectNode.Sync.SHARED ? "shared on a server drive" : "local only"));
        ImGui.dummy(0, 4 * sc);
        if (p.active()) {
            Ui.colored(MubTheme.ACCENT, "Active project");
        } else if (ImGui.button("Make active")) {
            s.actions.run("proj.active");
        }
        ImGui.sameLine();
        var sync = dev.vitruvius.editor.sync.LiskovShare.get();
        if (sync.installed()) {
            boolean shared = p.sync() == ProjectNode.Sync.SHARED;
            if (shared) {
                int pend = sync.pending(p);
                if (Ui.button(pend > 0 ? "Push (" + pend + ")" : "Push", false, sync.usable() && sync.connected() && !sync.busy(),
                        0, sync.busy() ? "A push is running" : sync.reason())) s.actions.run("proj.push");
                ImGui.sameLine();
                boolean auto = sync.autoPush(p);
                if (ImGui.checkbox("Auto##syncauto", auto)) sync.setAutoPush(p, !auto);
                if (ImGui.isItemHovered()) ImGui.setTooltip("Push by itself a moment after you stop editing, and merge the changes of other players as they arrive");
                ImGui.sameLine();
            }
            if (Ui.button(shared ? "Stop sharing" : "Share", false, shared || sync.connected(), 0, sync.reason())) s.actions.run("proj.share");
        }
        ImGui.sameLine();
        if (ImGui.button("Export ▸")) ImGui.openPopup("##projexport");
        if (ImGui.beginPopup("##projexport")) {
            if (ImGui.menuItem("Project (.zip)")) s.actions.run("export.zip");
            if (ImGui.menuItem("Bake to one .litematic")) s.actions.run("export.bake");
            if (ImGui.menuItem("Build job for Manhattan / LLM")) s.actions.run("export.manhattan");
            ImGui.endPopup();
        }
        ImGui.dummy(0, 4 * sc);
        Ui.smallDim("New objects go into the active project. Linking this project into another one places it there as an assembly.");
    }

    private static void instanceBody(EditorSession s, dev.vitruvius.editor.core.InstanceNode in) {
        Ui.section("Instance");
        FolderNode f = in.target();
        ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(f == null ? MubTheme.ERR : MubTheme.DIM));
        ImGui.textWrapped(f == null ? "The instanced folder is gone (deleted, or in another project)" : "Shows the folder '" + f.name() + "'. Edit the folder and every instance follows.");
        ImGui.popStyleColor();
        float bw = (ImGui.getContentRegionAvailX() - ImGui.getStyle().getItemSpacingX()) * 0.5f;
        if (Ui.button("Select folder", false, f != null, bw, "The folder is gone")) s.actions.run("instance.source");
        ImGui.sameLine();
        if (Ui.button("Make real", true, f != null, bw, "The folder is gone")) s.actions.run("instance.realise");
    }

    private static void folderBody(EditorSession s, FolderNode f) {
        if(ImGui.collapsingHeader("Component Layers")) ComponentPanel.draw(s,f,"");
        float sc = Ui.s();
        int count = 0;
        for (Node x : f.subtree()) if (x instanceof ObjectNode) count++;
        Ui.section("Folder");
        ImGui.text("Items: " + f.children().size() + " (" + count + " objects)");
        ImGui.dummy(0, 4 * sc);
        if (ImGui.button("Make assembly")) s.actions.run("assembly.create");
        ImGui.sameLine();
        if (ImGui.button("Convert to project")) s.actions.run("folder.toproject");
        ImGui.sameLine();
        if (Ui.button("Export .zip", false, !f.children().isEmpty(), 0, "The folder is empty")) s.actions.run("export.zip");
        if (Ui.button("Build job for Manhattan / LLM", false, !f.children().isEmpty(), 0, "The folder is empty")) s.actions.run("export.manhattan");
        Ui.tooltip("Copies every placement here, array copies included, with position, size and blocks: paste it to an LLM to write the Manhattan build script");
        ImGui.dummy(0, 4 * sc);
        Ui.smallDim("Folders only organise. Front order decides which blocks count.");
    }

    private static void looseBody(EditorSession s, LooseNode l) {
        float sc = Ui.s();
        Ui.section("Loose");
        ImGui.text("Items: " + l.children().size());
        ImGui.dummy(0, 4 * sc);
        Ui.smallDim("Placements that belong to no project, as in plain Litematica. Drag them into a project, or convert this into one.");
        ImGui.dummy(0, 4 * sc);
        if (Ui.button("Convert to project…", false, !l.children().isEmpty(), 0, "Nothing is loose")) s.actions.run("loose.toproject");
    }

    // ------------------------------------------------------------------------------------------ modifiers

    private static void modifiersSection(EditorSession s, Node n, List<Modifier> mods, boolean allowArray, boolean allowBoolean, boolean locked) {
        float sc = Ui.s();
        Ui.section("Modifiers");
        for (int i = 0; i < mods.size(); i++) {
            ImGui.pushID(i);
            modifierCard(s, n, mods, i);
            ImGui.dummy(0, 2 * sc);
            ImGui.popID();
        }
        if (allowArray && ImGui.button("+ Array")) s.actions.run("mod.array");
        if (allowArray && allowBoolean) ImGui.sameLine();
        if (allowBoolean && ImGui.button("+ Boolean")) s.actions.run("mod.boolean");
        if (!allowArray && !allowBoolean) Ui.dim("None");
    }

    private static void modifierCard(EditorSession s, Node n, List<Modifier> mods, int idx) {
        float sc = Ui.s();
        Modifier m = mods.get(idx);
        boolean isArray = m instanceof ArrayModifier;
        String key = n.id() + ":" + idx;
        boolean collapsed = COLLAPSED.contains(key);
        ImDrawList dl = ImGui.getWindowDrawList();
        dl.channelsSplit(2);
        dl.channelsSetCurrent(1);
        float x0 = ImGui.getCursorScreenPosX(), y0 = ImGui.getCursorScreenPosY(), w = ImGui.getContentRegionAvailX();
        ImGui.beginGroup();
        // ---- header (30 high)
        float hh = 30 * sc;
        boolean enabled = isArray ? ((ArrayModifier) m).enabled : ((BooleanModifier) m).enabled;
        int accent = enabled ? (isArray ? MubTheme.ACCENT : Ui.BOOL) : MubTheme.GUTTER;
        ImGui.setCursorScreenPos(x0 + 6 * sc, y0);
        ImGui.invisibleButton("##hdr", w - 80 * sc, hh);
        if (ImGui.isItemClicked(0)) {
            if (collapsed) COLLAPSED.remove(key);
            else COLLAPSED.add(key);
        }
        EditorIcons.draw(dl, "grip", x0 + 12 * sc, y0 + hh * 0.5f, 5 * sc, Ui.c(MubTheme.GUTTER));
        EditorIcons.draw(dl, collapsed ? "chev" : "chevdown", x0 + 26 * sc, y0 + hh * 0.5f, 5 * sc, Ui.c(MubTheme.GUTTER));
        EditorIcons.draw(dl, isArray ? "array" : "cutter", x0 + 44 * sc, y0 + hh * 0.5f, 7.5f * sc, Ui.c(accent));
        MubTheme.push(MubTheme.uiBold());
        String title = isArray ? "Array" : "Boolean";
        dl.addText(x0 + 58 * sc, y0 + (hh - ImGui.getFontSize()) * 0.5f, Ui.c(enabled ? MubTheme.FG : MubTheme.DIM), title);
        float tw = ImGui.calcTextSizeX(title);
        ImGui.popFont();
        if (collapsed) {
            String summary = isArray ? "×" + ((ArrayModifier) m).count + " along " + axisSummary((ArrayModifier) m)
                    : cap(((BooleanModifier) m).op.name()) + " · " + targetName(s, (BooleanModifier) m);
            MubTheme.push(MubTheme.small());
            dl.addText(x0 + 58 * sc + tw + 8 * sc, y0 + (hh - ImGui.getFontSize()) * 0.5f, Ui.c(MubTheme.DIM), Ui.fitEnd(summary, w - 58 * sc - tw - 100 * sc));
            ImGui.popFont();
        }
        ImGui.setCursorScreenPos(x0 + w - 66 * sc, y0 + (hh - 20 * sc) * 0.5f);
        if (Ui.toggle("##en", enabled)) {
            s.actions.execute(new ModifierEdits.SetModifierEnabled(n.id(), idx, !enabled));
            s.undoStack().breakMerge();
        }
        Ui.tooltip("Show this modifier in the world");
        ImGui.setCursorScreenPos(x0 + w - 30 * sc, y0 + (hh - 24 * sc) * 0.5f);
        if (Ui.iconButton("##more", "kebab", 24 * sc, false, true, null)) ImGui.openPopup("##modmenu");
        if (ImGui.beginPopup("##modmenu")) {
            if (isArray) {
                if (ImGui.menuItem("Realise into objects")) s.actions.run("mod.realise");
            } else {
                if (n instanceof ObjectNode on && ImGui.menuItem("Apply → new .litematic", "", false, !s.applying(on.id()))) s.applyBoolean(on, idx);
            }
            if (ImGui.menuItem("Move up", "", false, idx > 0)) s.actions.execute(new ModifierEdits.ReorderModifier(n.id(), idx, idx - 1));
            if (ImGui.menuItem("Move down", "", false, idx < mods.size() - 1)) s.actions.execute(new ModifierEdits.ReorderModifier(n.id(), idx, idx + 1));
            if (ImGui.menuItem("Duplicate")) {
                s.actions.execute(new ModifierEdits.AddModifier(n.id(), m.copy(), idx + 1));
            }
            ImGui.separator();
            ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(MubTheme.ERR));
            if (ImGui.menuItem("Remove")) s.actions.execute(new ModifierEdits.RemoveModifier(n.id(), idx));
            ImGui.popStyleColor();
            ImGui.endPopup();
        }
        ImGui.setCursorScreenPos(x0, y0 + hh);

        // ---- body
        if (!collapsed) {
            ImGui.indent(10 * sc);
            ImGui.dummy(0, 2 * sc);
            if (isArray) arrayBody(s, n, mods, idx, (ArrayModifier) m);
            else booleanBody(s, n, idx, (BooleanModifier) m);
            ImGui.unindent(10 * sc);
            ImGui.dummy(0, 4 * sc);
        }
        ImGui.endGroup();
        float y1 = ImGui.getItemRectMaxY();
        dl.channelsSetCurrent(0);
        dl.addRectFilled(x0, y0, x0 + w, y1, Ui.c(MubTheme.SURFACE), 0f);
        dl.addRect(x0, y0, x0 + w, y1, Ui.c(MubTheme.LINE), 0f);
        dl.addRectFilled(x0, y0, x0 + 2 * sc, y1, Ui.c(accent), 0f);
        dl.channelsMerge();
        ImGui.setCursorScreenPos(x0, y1);
        ImGui.dummy(w, 0);
    }

    private static String cap(String s) {
        return s.charAt(0) + s.substring(1).toLowerCase(Locale.ROOT);
    }

    private static String axisSummary(ArrayModifier a) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 3; i++) {
            double v = a.useRelative ? Math.abs(a.relative[i]) : 0;
            double c = a.useConstant ? Math.abs(a.constant[i]) : 0;
            if (v > 0 || c > 0) sb.append(AXES[i]);
        }
        return sb.isEmpty() ? "-" : sb.toString();
    }

    private static String targetName(EditorSession s, BooleanModifier b) {
        Node t = b.targetId == null ? null : s.scene().byId(b.targetId);
        return t == null ? "no object" : t.name();
    }

    private static void arrayBody(EditorSession s, Node n, List<Modifier> mods, int idx, ArrayModifier a) {
        float sc = Ui.s();
        // count
        int[] cnt = {a.count};
        ImGui.alignTextToFramePadding();
        ImGui.text("Count");
        ImGui.sameLine(70 * sc);
        float btn = ImGui.getFrameHeight();
        float gap = ImGui.getStyle().getItemInnerSpacingX();
        ImGui.setNextItemWidth(ImGui.getContentRegionAvailX() - 10 * sc - 2 * (btn + gap));
        if (ImGui.dragInt("##count", cnt, 0.2f, 1, ArrayCells.MAX_COPIES)) {
            ArrayModifier c = a.copy();
            c.count = Math.max(1, Math.min(ArrayCells.MAX_COPIES, cnt[0]));
            s.actions.execute(new ModifierEdits.EditModifier(n.id(), idx, "count", c));
        }
        if (ImGui.isItemDeactivated()) s.undoStack().breakMerge();
        int step = 0;
        ImGui.sameLine(0, gap);
        ImGui.beginDisabled(a.count <= 1);
        if (ImGui.button("-##countdec", btn, btn)) step = -1;
        ImGui.endDisabled();
        Ui.tooltip("One copy less");
        ImGui.sameLine(0, gap);
        ImGui.beginDisabled(a.count >= ArrayCells.MAX_COPIES);
        if (ImGui.button("+##countinc", btn, btn)) step = 1;
        ImGui.endDisabled();
        Ui.tooltip("One copy more");
        if (step != 0) {
            ArrayModifier c = a.copy();
            c.count = Math.max(1, Math.min(ArrayCells.MAX_COPIES, a.count + step));
            s.actions.execute(new ModifierEdits.EditModifier(n.id(), idx, "count", c));
            s.undoStack().breakMerge();
        }
        // mode
        ImGui.alignTextToFramePadding();
        ImGui.text("Offset");
        ImGui.sameLine(70 * sc);
        int mode = Ui.segmented("##mode", new String[] {"Relative", "Blocks"}, a.useRelative && !a.useConstant ? 0 : 1, ImGui.getContentRegionAvailX() - 10 * sc, true);
        if (mode >= 0) {
            ArrayModifier c = a.copy();
            c.useRelative = mode == 0;
            c.useConstant = mode == 1;
            s.actions.execute(new ModifierEdits.EditModifier(n.id(), idx, "mode", c));
            s.undoStack().breakMerge();
        }
        boolean rel = a.useRelative && !a.useConstant;
        for (int ax = 0; ax < 3; ax++) {
            ImGui.pushID(ax);
            ImDrawList dl = ImGui.getWindowDrawList();
            float x = ImGui.getCursorScreenPosX(), y = ImGui.getCursorScreenPosY(), tag = 18 * sc, h = 25 * sc;
            int axRgb = axisCol(ax);
            dl.addRectFilled(x, y, x + tag, y + h, Ui.c(axRgb, 0.16f), 0f);
            dl.addRect(x, y, x + tag, y + h, Ui.c(axRgb), 0f);
            MubTheme.push(MubTheme.monoS());
            dl.addText(x + (tag - ImGui.calcTextSizeX(AXES[ax])) * 0.5f, y + (h - ImGui.getFontSize()) * 0.5f, Ui.c(axRgb), AXES[ax]);
            ImGui.popFont();
            ImGui.dummy(tag, h);
            ImGui.sameLine();
            ImGui.setNextItemWidth(ImGui.getContentRegionAvailX() - 10 * sc);
            MubTheme.push(MubTheme.mono());
            if (rel) {
                float[] f = {(float) a.relative[ax]};
                if (ImGui.dragFloat("##o", f, 0.02f, -64f, 64f, "%.1f")) {
                    ArrayModifier c = a.copy();
                    c.relative[ax] = Math.round(f[0] * 2.0) / 2.0;
                    s.actions.execute(new ModifierEdits.EditModifier(n.id(), idx, "relative" + ax, c));
                }
            } else {
                int[] v = {a.constant[ax]};
                if (ImGui.dragInt("##o", v, 0.25f)) {
                    ArrayModifier c = a.copy();
                    c.constant[ax] = v[0];
                    s.actions.execute(new ModifierEdits.EditModifier(n.id(), idx, "constant" + ax, c));
                }
            }
            ImGui.popFont();
            if (ImGui.isItemDeactivated()) s.undoStack().breakMerge();
            ImGui.popID();
        }
        // result line (cumulative across the modifier stack up to this modifier, Blender-style)
        Vec3i size = sizeOfNode(s, n);
        List<ArrayModifier> prefix = new java.util.ArrayList<>();
        List<ArrayModifier> allArrays = new java.util.ArrayList<>();
        for (int i = 0; i < mods.size(); i++) {
            if (mods.get(i) instanceof ArrayModifier am) {
                allArrays.add(am);
                if (i <= idx && am.enabled) prefix.add(am);
            }
        }
        if (size != null) {
            List<Vec3i> steps = a.enabled ? ArrayCells.steps(prefix, size) : ArrayCells.steps(List.of(a), size);
            Vec3i st = steps.isEmpty() ? Vec3i.ZERO : steps.get(steps.size() - 1);
            long[] min = {0, 0, 0}, max = {size.x() - 1L, size.y() - 1L, size.z() - 1L};
            if (a.enabled) {
                for (int i = 0; i < prefix.size(); i++) {
                    ArrayModifier pm = prefix.get(i);
                    Vec3i ps = steps.get(i);
                    for (int ax = 0; ax < 3; ax++) {
                        long last = (long) (Math.max(1, pm.count) - 1) * ps.get(ax);
                        min[ax] = Math.min(min[ax], min[ax] + last);
                        max[ax] = Math.max(max[ax], max[ax] + last);
                    }
                }
            } else {
                for (int ax = 0; ax < 3; ax++) {
                    long last = (long) (Math.max(1, a.count) - 1) * st.get(ax);
                    min[ax] = Math.min(min[ax], min[ax] + last);
                    max[ax] = Math.max(max[ax], max[ax] + last);
                }
            }
            Ui.smallDim("= " + st.x() + ", " + st.y() + ", " + st.z() + " blocks per copy · "
                    + (max[0] - min[0] + 1) + " × " + (max[1] - min[1] + 1) + " × " + (max[2] - min[2] + 1) + " total");
        }
        long totalObjects = ArrayCells.copyCountOf(allArrays) + 1;
        if (totalObjects > 1 && ImGui.button("Realise into " + totalObjects + " objects")) s.actions.run("mod.realise");
    }

    private static Vec3i sizeOfNode(EditorSession s, Node n) {
        if (n instanceof ObjectNode o) return s.sizeOf(o);
        if (n instanceof AssemblyNode a) return s.assemblySize(a);
        if (n instanceof dev.vitruvius.editor.core.ExternalNode x) return dev.vitruvius.api.ObjectTypes.sizeOf(x);   // one copy, not the array's union
        Box b = boxOf(s, List.of(n.id()));
        return b == null ? null : b.size();
    }

    private static void booleanBody(EditorSession s, Node n, int idx, BooleanModifier b) {
        float sc = Ui.s();
        ImGui.alignTextToFramePadding();
        ImGui.text("Operation");
        ImGui.sameLine(70 * sc);
        int op = Ui.segmented("##op", new String[] {"Difference", "Intersect"}, b.op.ordinal(), ImGui.getContentRegionAvailX() - 10 * sc, true);
        if (op >= 0 && op != b.op.ordinal()) {
            BooleanModifier c = b.copy();
            c.op = BooleanModifier.Op.values()[op];
            s.actions.execute(new ModifierEdits.EditModifier(n.id(), idx, "operation", c));
            s.undoStack().breakMerge();
        }
        ImGui.alignTextToFramePadding();
        ImGui.text("Object");
        ImGui.sameLine(70 * sc);
        ImGui.setNextItemWidth(ImGui.getContentRegionAvailX() - 40 * sc);
        if (ImGui.beginCombo("##target", targetName(s, b))) {
            ProjectNode proj = s.scene().projectOf(n);
            for (Node x : s.scene().allNodes()) {
                if (!(x instanceof ObjectNode o) || o == n || s.scene().projectOf(o) != proj) continue;
                boolean bad = false;
                for (Node a = n; a != null; a = a.parent()) if (a == o) bad = true;
                for (Node a = o.parent(); a != null; a = a.parent()) if (a == n) bad = true;
                if (bad) continue;
                if (ImGui.selectable(o.name() + "##t" + o.id(), o.id().equals(b.targetId))) {
                    BooleanModifier c = b.copy();
                    c.targetId = o.id();
                    s.actions.execute(new ModifierEdits.EditModifier(n.id(), idx, "target", c));
                    s.undoStack().breakMerge();
                }
            }
            ImGui.endCombo();
        }
        ImGui.sameLine();
        boolean armed = s.eyedropping();
        if (Ui.iconButton("##eyedrop", "capture", 25 * sc, armed, true, "Pick the cutter in the world: click an object, Esc cancels")) {
            if (armed) s.cancelEyedrop();
            else s.startEyedrop(n.id(), idx);
        }
        // status
        Node t = b.targetId == null ? null : s.scene().byId(b.targetId);
        boolean touches = true;
        if (t == null) {
            Ui.colored(MubTheme.WARN, "The cutter object is missing: nothing is removed.");
            touches = false;
        } else if (!b.enabled) {
            Ui.smallDim("Off: the cut is not shown in the world.");
        } else {
            Box own = boxOf(s, List.of(n.id())), cut = boxOf(s, List.of(t.id()));
            DerivedFiles.Info info = DerivedFiles.shared().infoOf(n.id());
            if (own != null && cut != null && own.intersect(cut).isEmpty()) {
                Ui.colored(MubTheme.WARN, "The cutter doesn't touch this object: nothing is removed.");
                touches = false;
            } else if (info != null && info.status() == DerivedFiles.Status.FAILED) {
                Ui.colored(MubTheme.ERR, "Rebuild failed" + (info.error() == null ? "" : ": " + info.error()));
                if (ImGui.smallButton("Retry")) DerivedFiles.shared().retryFailed();
            } else if (info == null) {
                Ui.smallDim("Live: the world shows the cut.");
            } else if (info.booleanRemoved() < 0) {
                Ui.smallDim("Rebuilding…");
            } else if (info.booleanRemoved() == 0) {
                Ui.colored(MubTheme.WARN, "The cutter doesn't touch this object: nothing is removed.");
                touches = false;
            } else {
                Ui.colored(MubTheme.OK, String.format(Locale.ROOT, "Removes ~%,d blocks", info.booleanRemoved()));
            }
        }
        if (t instanceof ObjectNode to && !(n instanceof AssemblyNode)) {
            String label = to.wire() ? "Show cutter blocks" : "Draw cutter as wire";
            if (ImGui.smallButton(label + "##wire")) s.actions.execute(new dev.vitruvius.editor.ops.SetWire(to.id(), !to.wire()));
            Ui.tooltip(to.wire() ? "The cutter's blocks are shown and counted again" : "Shows the cutter as a dotted outline only; its blocks are not placed, counted or trimmed");
        }
        if (n instanceof ObjectNode on) {
            boolean busy = s.applying(on.id());
            if (Ui.button(busy ? "Building…" : "Apply → new .litematic", true, !busy && t != null && touches && b.enabled,
                    0, busy ? "Building the file…" : "Needs an enabled Boolean whose cutter touches this object")) {
                s.applyBoolean(on, idx);
            }
            Ui.tooltip("Writes " + stem(on) + "_bool.litematic and replaces this object's file with it. Ctrl Z undoes.");
        }
    }

    private static String stem(ObjectNode o) {
        String f = o.file();
        int sl = Math.max(f.lastIndexOf('/'), f.lastIndexOf('\\'));
        if (sl >= 0) f = f.substring(sl + 1);
        int dot = f.lastIndexOf('.');
        return dot > 0 ? f.substring(0, dot) : f;
    }

    // ------------------------------------------------------------------------------------------ batch

    private static void drawAlignment(EditorSession s, List<UUID> ids) {
        if (!ImGui.collapsingHeader("Align position")) return;
        List<UUID> editable = dev.vitruvius.editor.ops.Locks.editableTransforms(s.scene(), ids);
        Box union = boxOf(s, editable);
        Box active = s.selection.active() == null ? null : boxOf(s, List.of(s.selection.active()));
        ImGui.setNextItemWidth(-1);
        if (ImGui.beginCombo("##alignReference", ALIGN_OPTIONS[alignReference])) {
            for (int i = 0; i < ALIGN_OPTIONS.length; i++) {
                if (ImGui.selectable(ALIGN_OPTIONS[i], i == alignReference)) alignReference = i;
            }
            ImGui.endCombo();
        }
        if (alignReference == 3) ImGui.inputInt("Coordinate", ALIGN_COORDINATE);
        Vec3i reference = switch (alignReference) {
            case 0 -> active == null ? null : active.min();
            case 1 -> union == null ? null : union.min();
            case 2 -> s.cursor3d;
            default -> new Vec3i(ALIGN_COORDINATE.get(), ALIGN_COORDINATE.get(), ALIGN_COORDINATE.get());
        };
        ImGui.beginDisabled(reference == null);
        for (int axis = 0; axis < 3; axis++) {
            if (axis > 0) ImGui.sameLine();
            if (!ImGui.button("Align " + AXES[axis]) || reference == null) continue;
            List<dev.vitruvius.editor.ops.Command> commands = new java.util.ArrayList<>();
            for (UUID id : editable) {
                Box box = boxOf(s, List.of(id));
                if (box == null) continue;
                int distance = reference.get(axis) - box.min().get(axis);
                if (distance == 0) continue;
                var command = new dev.vitruvius.editor.ops.Move(List.of(id), delta(axis, distance));
                if (command.check(s.context()).isEmpty()) commands.add(command);
            }
            if (!commands.isEmpty()) s.actions.transaction("Align " + AXES[axis], commands);
        }
        ImGui.endDisabled();
    }

    private static void drawBatch(EditorSession s) {
        float sc = Ui.s();
        List<UUID> ids = s.selection.ids();
        Box box = boxOf(s, ids);
        ImDrawList dl = ImGui.getWindowDrawList();
        MubTheme.push(MubTheme.uiBold());
        long locked = ids.stream().map(s.scene()::byId).filter(java.util.Objects::nonNull).filter(Node::editLocked).count();
        ImGui.text(ids.size() + " selected · " + (ids.size() - locked) + " editable · " + locked + " locked");
        ImGui.popFont();
        if (box != null) {
            Ui.smallDim(String.format(Locale.ROOT, "bounds %d × %d × %d", box.size().x(), box.size().y(), box.size().z()));
        }
        ImGui.separator();
        ImGui.beginChild("##props_batch", 0, 0, false, ImGuiWindowFlags.NoNavInputs);
        Node first = s.scene().byId(ids.get(0));
        transformSection(s, first == null ? s.scene().loose() : first, ids, false);
        if (ids.stream().map(s.scene()::byId).filter(java.util.Objects::nonNull)
                .map(Node::localTransform).distinct().limit(2).count() > 1) {
            Ui.smallDim("Individual transforms · Mixed");
        }
        drawAlignment(s, ids);
        Ui.section("Front order");
        float sq = 25 * sc;
        if (ImGui.button("Front")) s.actions.run("front.front");
        ImGui.sameLine();
        if (ImGui.button("↑", sq, 0)) s.actions.run("front.forward");
        ImGui.sameLine();
        if (ImGui.button("↓", sq, 0)) s.actions.run("front.backward");
        ImGui.sameLine();
        if (ImGui.button("Back")) s.actions.run("front.back");
        ImGui.dummy(0, 4 * sc);
        if (ImGui.button("Create assembly")) s.actions.run("assembly.create");
        ImGui.sameLine();
        if (ImGui.button("Hide")) s.actions.run("hide");
        ImGui.sameLine();
        ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(MubTheme.ERR));
        if (ImGui.button("Delete")) s.actions.run("delete");
        ImGui.popStyleColor();
        Ui.section("Selection");
        for (UUID id : ids) {
            Node n = s.scene().byId(id);
            if (n == null) continue;
            boolean active = id.equals(s.selection.active());
            ImGui.pushStyleColor(ImGuiCol.Text, Ui.c(active ? MubTheme.ACCENT : MubTheme.FG));
            if (ImGui.selectable(n.name() + "##sel" + id, active)) s.selection.makeActive(id);
            ImGui.popStyleColor();
        }
        ImGui.endChild();
    }
}
