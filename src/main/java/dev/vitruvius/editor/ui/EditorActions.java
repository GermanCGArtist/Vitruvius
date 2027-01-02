package dev.vitruvius.editor.ui;

import dev.vitruvius.editor.core.ArrayModifier;
import dev.vitruvius.editor.core.AssemblyNode;
import dev.vitruvius.editor.core.BooleanModifier;
import dev.vitruvius.editor.core.EmptyNode;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.FolderNode;
import dev.vitruvius.editor.core.LooseNode;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.ObjectNode;
import dev.vitruvius.editor.core.ProjectNode;
import dev.vitruvius.editor.core.Scene;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.ops.Command;
import dev.vitruvius.editor.ops.ConvertFolderToProject;
import dev.vitruvius.editor.ops.CreateAssembly;
import dev.vitruvius.editor.ops.Delete;
import dev.vitruvius.editor.ops.Duplicate;
import dev.vitruvius.editor.ops.LinkedDuplicate;
import dev.vitruvius.editor.ops.MakeLocal;
import dev.vitruvius.editor.ops.BreakUp;
import dev.vitruvius.editor.ops.MirrorX;
import dev.vitruvius.editor.ops.ModifierEdits;
import dev.vitruvius.editor.ops.MoveToProject;
import dev.vitruvius.editor.ops.NewFolder;
import dev.vitruvius.editor.ops.RealiseArray;
import dev.vitruvius.editor.ops.Refusal;
import dev.vitruvius.editor.ops.Rotate;
import dev.vitruvius.editor.ops.SaveAsLinked;
import dev.vitruvius.editor.ops.SetFront;
import dev.vitruvius.editor.ops.SetHidden;
import dev.vitruvius.editor.ops.UndoStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Runs menu entries, keys and buttons against the current selection. Entry ids are those of {@link MenuModel}.
 * Pure: everything that needs the game (sizes, the camera, dialogs) goes through {@link Host}.
 *
 * <p>Every refusal of a command becomes a warning toast; deleting and the like offer Undo in the toast.
 */
public final class EditorActions {
    /** What the actions need from the game side. */
    public interface Host {
        /** The enclosing size of an object's schematic, or null when unknown. */
        Vec3i sizeOf(ObjectNode o);

        /** The world box around these nodes (their visible objects), or null. */
        Box boxOf(List<UUID> ids);

        /** Frames a box with the camera; null frames everything. */
        void frame(Box box);

        void toast(ToastQueue.Level level, String text, String actionLabel, Runnable action);

        /** Starts the inline rename of a row. */
        void beginRename(UUID id);

        /** Opens the file picker for a new schematic under this parent. */
        void requestAddSchematic(UUID parentId);

        /** Opens the shape generator window; its result is added under this parent. */
        default void requestAddShape(UUID parentId) {}

        void focusFilter();

        /** Pushes a shared project to its server drive (Liskov). */
        default void syncPush(ProjectNode p) {}

        /** Shares a project on the server drive, or switches a shared one to a local copy. */
        default void syncShare(ProjectNode p) {}

        /** The block the camera orbits (where new objects of other mods are put); null when unknown. */
        default Vec3i cameraTarget() {
            return null;
        }

        /** The editor session (for windows the actions open). */
        default dev.vitruvius.editor.EditorSession session() {
            return dev.vitruvius.editor.EditorSession.get();
        }

        /** The 3D cursor, or null when it is not set. */
        default Vec3i cursor3d() {
            return null;
        }

        default void setCursor3d(Vec3i v) {}

        default boolean placeAtCursor() {
            return false;
        }

        default void setPlaceAtCursor(boolean on) {}

        /** The block the player stands in, or null. */
        default Vec3i playerBlock() {
            return null;
        }

        /** Where a new empty (or other point object) goes: the 3D cursor when placing there, else the looked-at block. */
        default Vec3i placeBlock() {
            Vec3i t = cameraTarget();
            return t == null ? Vec3i.ZERO : t;
        }

        /** Makes a project the active one. */
        void setActive(ProjectNode p);

        /** Closes a project (saves it first). */
        boolean closeProject(ProjectNode p);

        /** Opens a project folder in the system file explorer. */
        void showInExplorer(ProjectNode p);

        /** Saves every open project. */
        void saveAll();

        void toggleWindows();

        void showInTree(UUID id);

        /** The pivot block of a selection under the current pivot mode, or null to use the selection's middle block. */
        default Vec3i pivot(List<UUID> ids) {
            return null;
        }

        /** G: starts a typed move of the selection. */
        default void startMove() {}

        /** B: arms box select. */
        default void startBoxSelect() {}

        /** Toggles local view. */
        default void toggleLocalView() {}

        /** The size an array of an assembly works on (its parts' union, without its own array), or null when unknown. */
        default Vec3i sizeOfAssembly(AssemblyNode a) {
            return null;
        }

        /** Opens the picker of .lasm files to link under this parent. */
        default void requestAddAssembly(UUID parentId) {}

        /** Opens the picker of projects to link under this parent. */
        default void requestLinkProject(UUID parentId) {}

        /** Links the project into the parent as an assembly; false when refused (the host shows why). */
        default boolean linkProject(UUID parentId, ProjectNode project) {
            return false;
        }

        /** Reload from source: reads every linked file again. */
        default void reloadLinks() {}

        /** Open source of a linked assembly. */
        default void openSource(AssemblyNode a) {}

        /** An export: {@code kind} is "zip" (the right zip for the selection), "bake" or "litematic" (one object's file). */
        default void export(String kind, List<Node> nodes) {}

        /** Apply the Boolean modifier at {@code index} of an object (builds its file first when needed). */
        default void applyBoolean(UUID objectId, int index) {}
    }

    private final Supplier<UndoStack> stack;
    private final SelectionModel sel;
    private final Host host;

    public EditorActions(Supplier<UndoStack> stack, SelectionModel sel, Host host) {
        this.stack = stack;
        this.sel = sel;
        this.host = host;
    }

    private Scene scene() {
        return stack.get().context().scene();
    }

    private UUID propertyTarget;

    public void withPropertyTarget(UUID id, Runnable draw) {
        UUID previous = propertyTarget;
        propertyTarget = id;
        try {
            draw.run();
        } finally {
            propertyTarget = previous;
        }
    }

    private List<UUID> ids() {
        return propertyTarget == null ? sel.ids() : List.of(propertyTarget);
    }

    private List<Node> nodes() {
        List<Node> out = new ArrayList<>();
        for (UUID id : ids()) {
            Node n = scene().byId(id);
            if (n != null) out.add(n);
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------ queries

    /** Which entry ids {@link #run} handles (the tests check every enabled menu entry is in it). */
    public static boolean handles(String id) {
        if (id.startsWith("move.to:") || id.startsWith("add.ext:") || id.startsWith("ext.sel:")) return true;
        return switch (id) {
            case "add.schematic", "add.shape", "add.curve_asset", "add.folder", "select.all", "select.none", "select.contents", "frame.all", "frame",
                 "show.hidden", "undo", "redo", "duplicate", "dup.linked", "rename", "t.rot.cw", "t.rot.ccw", "t.mirror",
                 "t.mirrorz", "mod.array", "mod.boolean", "mod.realise", "mod.apply", "front.front", "front.forward", "front.backward",
                 "front.back", "assembly.create", "hide", "lock", "unlock", "add.empty", "parent.set", "parent.clear", "instance.add", "instance.realise", "instance.source", "cursor.sel", "cursor.origin", "cursor.player", "cursor.view", "sel.cursor", "cursor.place", "t.clear.loc", "t.clear.rot", "select.same.file", "select.same.parent", "select.same.kind", "select.same.folder", "plan.show", "delete", "asm.makelocal", "asm.breakup", "part.select.owner",
                 "t.move", "box", "local", "local.leave",
                 "part.makelocal", "folder.toproject", "loose.toproject", "proj.active", "proj.explorer", "proj.close",
                 "add.assembly", "add.link", "proj.link", "asm.realise", "asm.reload", "asm.open", "asm.savelasm", "assembly.createlinked",
                 "export.zip", "export.bake", "export.schem", "export.manhattan", "proj.push", "proj.share" -> true;
            default -> false;
        };
    }

    /** Why this entry cannot run now (asks the command), or empty. */
    public Optional<String> refusal(String id) {
        boolean chain = (id.equals("asm.breakup") || id.equals("asm.realise")) && single(AssemblyNode.class).filter(AssemblyNode::isLinked).isPresent();
        Optional<Command> c = build(chain ? "asm.makelocal" : id);      // a linked assembly is made local first, in the same step
        if (c.isEmpty()) return Optional.empty();
        return c.get().check(stack.get().context()).map(Refusal::reason);
    }

    // ------------------------------------------------------------------------------------------ commands

    private Vec3i pivot() {
        Vec3i chosen = host.pivot(ids());
        if (chosen != null) return chosen;
        Box b = host.boxOf(ids());
        if (b == null) return Vec3i.ZERO;
        Vec3i s = b.size();
        return new Vec3i(b.min().x() + (s.x() - 1) / 2, b.min().y(), b.min().z() + (s.z() - 1) / 2);
    }

    private Vec3i dupOffset() {
        Box b = host.boxOf(ids());
        return b == null ? new Vec3i(1, 0, 0) : new Vec3i(b.size().x(), 0, 0);
    }

    /** Shift+G: selects every visible node that shares the file, parent, type or instanced folder of the active one. */
    private boolean selectGrouped(String how) {
        Node a = sel.active() == null ? null : scene().byId(sel.active());
        if (a == null) return false;
        List<UUID> out = new ArrayList<>();
        for (Node n : scene().allNodes()) {
            if (TreeModel.effectivelyHidden(n) || TreeModel.lockedPart(n) || n instanceof ProjectNode || n instanceof LooseNode) continue;
            if (host.session() != null && !host.session().inViewportScope(n.id())) continue;
            boolean match = switch (how) {
                case "file" -> n instanceof ObjectNode o && a instanceof ObjectNode ao && fileName(o.file()).equals(fileName(ao.file()));
                case "parent" -> n.parent() == a.parent();
                case "kind" -> TreeModel.kindOf(n) == TreeModel.kindOf(a);
                case "folder" -> n instanceof dev.vitruvius.editor.core.InstanceNode in && (
                        a instanceof dev.vitruvius.editor.core.InstanceNode ai ? in.folderId().equals(ai.folderId()) : in.folderId().equals(a.id()));
                default -> false;
            };
            if (match) out.add(n.id());
        }
        if (out.isEmpty()) {
            host.toast(ToastQueue.Level.INFO, "Nothing else matches", null, null);
            return false;
        }
        if (!out.contains(a.id()) && !(a instanceof FolderNode)) out.add(0, a.id());
        sel.setAll(out);
        return true;
    }

    private static String fileName(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    /**
     * Alt+G puts each node on its parent's origin (only under an empty, assembly or instance: elsewhere that origin is
     * the world's 0,0,0); Alt+R takes away its turn and mirror. Locked axes and locked turning are left alone.
     */
    private boolean clearTransform(List<Node> nodes, boolean location) {
        List<dev.vitruvius.editor.ops.Command> cs = new ArrayList<>();
        for (Node n : nodes) {
            dev.vitruvius.editor.core.Transform t = n.localTransform();
            dev.vitruvius.editor.core.Transform next;
            if (location) {
                Node p = n.parent();
                boolean hasOrigin = p instanceof EmptyNode || p instanceof AssemblyNode || p instanceof dev.vitruvius.editor.core.InstanceNode;
                if (!hasOrigin) continue;
                Vec3i keep = new Vec3i(n.locked(Node.LOCK_X) ? t.pos().x() : 0, n.locked(Node.LOCK_Y) ? t.pos().y() : 0, n.locked(Node.LOCK_Z) ? t.pos().z() : 0);
                next = t.withPos(keep);
            } else {
                if (n.locked(Node.LOCK_ROT)) continue;
                next = new dev.vitruvius.editor.core.Transform(t.pos(), dev.vitruvius.editor.core.Rot.NONE, dev.vitruvius.editor.core.Mirror.NONE);
            }
            if (!next.equals(t)) cs.add(new dev.vitruvius.editor.ops.SetTransform(n.id(), next));
        }
        if (cs.isEmpty()) {
            host.toast(ToastQueue.Level.INFO, location ? "Alt+G puts a child on the origin of its empty, assembly or instance: nothing to clear" : "Nothing to clear (no turn, or locked)", null, null);
            return false;
        }
        return cs.size() == 1 ? execute(cs.get(0)) : transaction(location ? "Clear location" : "Clear rotation", cs);
    }

    /**
     * Adds an instance of a folder with the bottom corner of the folder's box on a world block, next to the folder,
     * and selects it. Returns its id, or null when refused.
     */
    public UUID addInstance(FolderNode f, Vec3i at) {
        Box world = host.boxOf(List.of(f.id()));
        Box frame = world == null ? null : world.transformed(dev.vitruvius.editor.ops.Locks.inverseOf(scene().worldTransform(f)));
        dev.vitruvius.editor.ops.AddInstance c = new dev.vitruvius.editor.ops.AddInstance(f.id(), null, at, frame);
        if (!execute(c)) return null;
        sel.set(c.instanceId());
        return c.instanceId();
    }

    /** Whether children can be parented to the node (Shift+P): an empty, a folder or a local assembly. */
    public static boolean canParent(Node n) {
        return (n instanceof EmptyNode || n instanceof FolderNode || (n instanceof AssemblyNode a && !a.isLinked())) && !TreeModel.lockedPart(n);
    }

    /** Shift+P: the selected nodes become children of the active one, keeping their place in the world. */
    private boolean parentToActive(List<Node> nodes) {
        Node target = sel.active() == null ? null : scene().byId(sel.active());
        if (target == null || nodes.size() < 2) {
            host.toast(ToastQueue.Level.INFO, "Select the children, then the new parent last (it becomes active), then Shift+P", null, null);
            return false;
        }
        if (!canParent(target)) {
            host.toast(ToastQueue.Level.WARN, "'" + target.name() + "' cannot be a parent. Add an empty (Shift+A → Empty) and parent to it", null, null);
            return false;
        }
        List<UUID> kids = new ArrayList<>();
        for (Node n : nodes) if (n != target) kids.add(n.id());
        return execute(new dev.vitruvius.editor.ops.Reparent(kids, target.id(), -1));
    }

    /** Alt+P: each selected node leaves its empty, folder or assembly for the parent above it, keeping its place in the world. */
    private boolean clearParent(List<Node> nodes) {
        java.util.Map<Node, List<UUID>> byTarget = new java.util.LinkedHashMap<>();
        for (Node n : nodes) {
            Node p = n.parent();
            if (p == null || p.parent() == null || p instanceof ProjectNode || p instanceof LooseNode) continue;
            byTarget.computeIfAbsent(p.parent(), k -> new ArrayList<>()).add(n.id());
        }
        if (byTarget.isEmpty()) {
            host.toast(ToastQueue.Level.INFO, "Already at the top of the project", null, null);
            return false;
        }
        List<dev.vitruvius.editor.ops.Command> cs = new ArrayList<>();
        for (var e : byTarget.entrySet()) cs.add(new dev.vitruvius.editor.ops.Reparent(e.getValue(), e.getKey().id(), -1));
        return cs.size() == 1 ? execute(cs.get(0)) : transaction("Clear parent", cs);
    }

    private Node addParent() {
        List<Node> n = nodes();
        if (n.size() == 1 && (n.get(0) instanceof ProjectNode || n.get(0) instanceof FolderNode || n.get(0) instanceof EmptyNode) && !TreeModel.lockedPart(n.get(0))) return n.get(0);
        if (n.size() == 1 && n.get(0) instanceof LooseNode) return n.get(0);
        ProjectNode ap = scene().activeProject();
        return ap != null ? ap : scene().loose();
    }

    private Optional<ObjectNode> booleanTarget(Node n) {
        ProjectNode p = scene().projectOf(n);
        for (Node x : scene().allNodes()) {
            if (!(x instanceof ObjectNode o) || o == n || scene().projectOf(o) != p) continue;
            boolean inside = false;
            for (Node a = n; a != null; a = a.parent()) if (a == o) inside = true;
            for (Node a = o.parent(); a != null; a = a.parent()) if (a == n) inside = true;
            if (!inside) return Optional.of(o);
        }
        return Optional.empty();
    }

    /** The command an entry runs for the current selection; empty for entries that are not one command. */
    public Optional<Command> build(String id) {
        List<UUID> ids = ids();
        if (id.startsWith("move.to:")) {
            UUID target = UUID.fromString(id.substring("move.to:".length()));
            Node t = scene().byId(target);
            boolean same = t != null && !nodes().isEmpty() && nodes().stream().allMatch(n -> scene().projectOf(n) == scene().projectOf(t));
            return Optional.of(same ? (Command) new dev.vitruvius.editor.ops.Reparent(ids, target, -1) : (Command) new MoveToProject(ids, target, -1));
        }
        if (id.startsWith("add.ext:")) {
            dev.vitruvius.api.SceneObjectType t = dev.vitruvius.api.ObjectTypes.get(id.substring("add.ext:".length()));
            if (t == null) return Optional.empty();
            Vec3i at = host.cameraTarget();
            return Optional.of(new dev.vitruvius.editor.ops.AddExternal(addParent().id(), -1, t.id(), t.displayName(), t.create(), at == null ? Vec3i.ZERO : at));
        }
        return switch (id) {
            case "duplicate" -> Optional.of(new Duplicate(ids, dupOffset()));
            case "dup.linked" -> Optional.of(new LinkedDuplicate(ids, dupOffset()));
            case "t.rot.cw" -> Optional.of(new Rotate(ids, pivot(), 1));
            case "t.rot.ccw" -> Optional.of(new Rotate(ids, pivot(), -1));
            case "t.mirror" -> Optional.of(new MirrorX(ids, pivot()));
            case "front.front" -> Optional.of(SetFront.front(ids));
            case "front.forward" -> Optional.of(SetFront.forward(ids));
            case "front.backward" -> Optional.of(SetFront.backward(ids));
            case "front.back" -> Optional.of(SetFront.back(ids));
            case "assembly.create" -> Optional.of(new CreateAssembly(ids, "Assembly", null));
            case "hide" -> {
                boolean allHidden = !nodes().isEmpty() && nodes().stream().allMatch(Node::hidden);
                yield Optional.of(new SetHidden(ids, !allHidden));
            }
            case "show.hidden" -> Optional.of(new SetHidden(hiddenIds(), false));
            case "lock" -> Optional.of(new dev.vitruvius.editor.ops.SetLocks(ids, Node.LOCK_TRANSFORM, true));
            case "unlock" -> Optional.of(new dev.vitruvius.editor.ops.SetLocks(ids, Node.LOCK_TRANSFORM, false));
            case "delete" -> Optional.of(new Delete(ids));
            case "add.folder" -> Optional.of(new NewFolder(addParent().id(), "Folder", -1));
            case "asm.makelocal" -> single(AssemblyNode.class).map(a -> new MakeLocal(a.id()));
            case "asm.breakup" -> single(AssemblyNode.class).map(a -> new BreakUp(a.id(), sizeOfNode(a)));
            case "asm.realise" -> single(AssemblyNode.class).map(a -> new BreakUp(a.id(), sizeOfNode(a), true));
            case "asm.savelasm" -> single(AssemblyNode.class).map(a -> new SaveAsLinked(a.id(), null));
            case "part.makelocal" -> single(Node.class).map(Node::id).map(scene()::byId).map(scene()::ownerOf).map(o -> new MakeLocal(o.id()));
            case "mod.realise" -> single(Node.class).map(n -> new RealiseArray(n.id(), sizeOfNode(n)));
            case "folder.toproject" -> single(FolderNode.class).map(f -> new ConvertFolderToProject(f.id(), null));
            case "loose.toproject" -> single(LooseNode.class).map(l -> new ConvertFolderToProject(l.id(), "Loose placements"));
            default -> Optional.empty();
        };
    }

    /** A menu entry another mod registered ({@code ext.sel:<index>}): hands it the visible copies of its objects in the selection. */
    private boolean runSelectionAction(String id, List<Node> nodes) {
        var actions = dev.vitruvius.api.VitruviusApi.selectionActions();
        int i;
        try {
            i = Integer.parseInt(id.substring("ext.sel:".length()));
        } catch (NumberFormatException e) {
            return false;
        }
        if (i < 0 || i >= actions.size()) return false;
        var a = actions.get(i);
        List<UUID> roots = new ArrayList<>();
        for (Node n : nodes) roots.add(n.id());
        List<dev.vitruvius.api.SceneObjectView> views = new ArrayList<>();
        for (var v : dev.vitruvius.api.ObjectTypes.viewsUnder(a.typeId(), roots)) if (!v.hidden()) views.add(v);
        if (views.isEmpty()) {
            host.toast(ToastQueue.Level.INFO, "Nothing for \"" + a.label() + "\" in the selection", null, null);
            return false;
        }
        try {
            a.action().accept(views);
        } catch (RuntimeException | LinkageError e) {
            host.toast(ToastQueue.Level.ERROR, a.label() + " failed: " + e, null, null);
            return false;
        }
        return true;
    }

    private <T extends Node> Optional<T> single(Class<T> type) {
        List<Node> n = nodes();
        if (n.size() != 1 || !type.isInstance(n.get(0))) return Optional.empty();
        return Optional.of(type.cast(n.get(0)));
    }

    private Vec3i sizeOfNode(Node n) {
        if (n instanceof ObjectNode o) {
            Vec3i s = host.sizeOf(o);
            return s == null ? new Vec3i(1, 1, 1) : s;
        }
        if (n instanceof AssemblyNode a) {
            Vec3i s = host.sizeOfAssembly(a);
            if (s != null) return s;
        }
        // objects of other mods (heavymatics): the size of one copy. boxOf is the union of every array copy, which
        // made Realise array shift each copy by the whole array's extent.
        if (n instanceof dev.vitruvius.editor.core.ExternalNode x) return dev.vitruvius.api.ObjectTypes.sizeOf(x);
        Box b = host.boxOf(List.of(n.id()));
        return b == null ? new Vec3i(1, 1, 1) : b.size();
    }

    private List<UUID> hiddenIds() {
        List<UUID> out = new ArrayList<>();
        for (Node n : scene().allNodes()) if (n.hidden()) out.add(n.id());
        return out;
    }

    // ------------------------------------------------------------------------------------------ running

    /** Executes a command, shows a refusal as a toast. Returns true when it ran. */
    public boolean execute(Command c) {
        UndoStack s = stack.get();
        Optional<Refusal> r;
        try {
            r = s.execute(c);
        } catch (RuntimeException e) {
            // the command rolled itself back; an exception here would escape mid-frame and break the ImGui stack
            failed(e);
            return false;
        }
        if (r.isPresent()) {
            host.toast(ToastQueue.Level.WARN, r.get().reason(), null, null);
            return false;
        }
        return true;
    }

    /** Runs a group of commands as one undo step; a refusal rolls the group back and is shown as a toast. */
    public boolean transaction(String label, List<Command> commands) {
        UndoStack s = stack.get();
        s.begin(label);
        for (Command c : commands) {
            Optional<Refusal> r;
            try {
                r = s.execute(c);
            } catch (RuntimeException e) {
                s.rollback();
                failed(e);
                return false;
            }
            if (r.isPresent()) {
                s.rollback();
                host.toast(ToastQueue.Level.WARN, r.get().reason(), null, null);
                return false;
            }
        }
        s.commit();
        return true;
    }

    private void failed(RuntimeException e) {
        org.slf4j.LoggerFactory.getLogger("vitruvius").error("Editor command failed", e);
        String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        host.toast(ToastQueue.Level.ERROR, "That did not work: " + msg, null, null);
    }

    /** Runs one entry or shortcut action. Returns true when something happened. */
    public boolean run(String id) {
        if (!handles(id)) {
            host.toast(ToastQueue.Level.INFO, MenuModel.LATER, null, null);
            return false;
        }
        Scene scene = scene();
        List<Node> nodes = nodes();
        if (id.startsWith("ext.sel:")) return runSelectionAction(id, nodes);
        switch (id) {
            case "undo":
                return undo();
            case "redo":
                return redo();
            case "select.all": {
                List<UUID> all = new ArrayList<>();
                for (Node n : scene.allNodes()) {
                    if ((n instanceof ObjectNode || n instanceof AssemblyNode || n instanceof EmptyNode) && scene.ownerOf(n) == n && !TreeModel.effectivelyHidden(n)
                            && (host.session() == null || host.session().inViewportScope(n.id()))) all.add(n.id());
                }
                sel.setAll(all);
                return true;
            }
            case "select.none":
                sel.clear();
                return true;
            case "select.contents": {
                List<UUID> all = new ArrayList<>();
                for (Node n : nodes) for (Node x : n.subtree()) if (x != n && (x instanceof ObjectNode || x instanceof AssemblyNode || x instanceof EmptyNode) && scene.ownerOf(x) == x) all.add(x.id());
                if (!all.isEmpty()) sel.setAll(all);
                return true;
            }
            case "frame": {
                Box b = host.boxOf(ids());
                if (b == null && !nodes.isEmpty()) {
                    for (Node n : nodes) {
                        Vec3i p = scene.worldTransform(n).pos();
                        Box nb = new Box(p, p.add(new Vec3i(1, 1, 1)));
                        b = b == null ? nb : b.union(nb);
                    }
                }
                host.frame(b);
                return true;
            }
            case "frame.all":
                host.frame(null);
                return true;
            case "rename":
                if (sel.active() != null) host.beginRename(sel.active());
                return sel.active() != null;
            case "t.move":
                host.startMove();
                return true;
            case "box":
                host.startBoxSelect();
                return true;
            case "local":
            case "local.leave":
                host.toggleLocalView();
                return true;
            case "add.empty": {
                dev.vitruvius.editor.ops.AddEmpty c = new dev.vitruvius.editor.ops.AddEmpty(addParent().id(), "Empty", host.placeBlock());
                if (!execute(c)) return false;
                sel.set(c.emptyId());
                return true;
            }
            case "cursor.sel": {
                if (ids().isEmpty()) return false;
                host.setCursor3d(pivot());
                return true;
            }
            case "cursor.origin":
                host.setCursor3d(Vec3i.ZERO);
                return true;
            case "cursor.player": {
                Vec3i p = host.playerBlock();
                if (p == null) return false;
                host.setCursor3d(p);
                return true;
            }
            case "cursor.view": {
                Vec3i t = host.cameraTarget();
                if (t == null) return false;
                host.setCursor3d(t);
                return true;
            }
            case "cursor.place":
                host.setPlaceAtCursor(!host.placeAtCursor());
                return true;
            case "sel.cursor": {
                Vec3i c = host.cursor3d();
                if (c == null || ids().isEmpty()) {
                    host.toast(ToastQueue.Level.INFO, "Set the 3D cursor first (Shift + right click)", null, null);
                    return false;
                }
                Vec3i d = c.sub(pivot());
                return !d.equals(Vec3i.ZERO) && move(d);
            }
            case "plan.show":
                if (nodes.isEmpty()) return false;
                dev.vitruvius.editor.plan.PlanningWindow.open(host.session(), nodes);
                return true;
            case "select.same.file":
            case "select.same.parent":
            case "select.same.kind":
            case "select.same.folder":
                return selectGrouped(id.substring("select.same.".length()));
            case "t.clear.loc":
                return clearTransform(nodes, true);
            case "t.clear.rot":
                return clearTransform(nodes, false);
            case "instance.add": {
                if (nodes.size() != 1 || !(nodes.get(0) instanceof FolderNode f)) return false;
                return addInstance(f, host.placeBlock()) != null;
            }
            case "instance.realise": {
                if (nodes.size() != 1 || !(nodes.get(0) instanceof dev.vitruvius.editor.core.InstanceNode in)) return false;
                dev.vitruvius.editor.ops.RealiseInstance c = new dev.vitruvius.editor.ops.RealiseInstance(in.id());
                if (!execute(c)) return false;
                sel.set(c.emptyId());
                return true;
            }
            case "instance.source": {
                if (nodes.size() != 1 || !(nodes.get(0) instanceof dev.vitruvius.editor.core.InstanceNode in) || in.target() == null) return false;
                sel.set(in.target().id());
                return true;
            }
            case "parent.set":
                return parentToActive(nodes);
            case "parent.clear":
                return clearParent(nodes);
            case "add.assembly":
                host.requestAddAssembly(addParent().id());
                return true;
            case "add.link":
                host.requestLinkProject(addParent().id());
                return true;
            case "proj.link": {
                ProjectNode active = scene.activeProject();
                if (active == null) {
                    host.toast(ToastQueue.Level.WARN, "There is no active project to link into", null, null);
                    return false;
                }
                return single(ProjectNode.class).map(p -> host.linkProject(active.id(), p)).orElse(false);
            }
            case "asm.reload":
                host.reloadLinks();
                host.toast(ToastQueue.Level.INFO, "Reloaded the linked files", null, null);
                return true;
            case "asm.open":
                return single(AssemblyNode.class).map(a -> {
                    host.openSource(a);
                    return true;
                }).orElse(false);
            case "export.zip":
                host.export("zip", nodes);
                return true;
            case "export.bake":
                host.export("bake", nodes);
                return true;
            case "export.schem":
                host.export("litematic", nodes);
                return true;
            case "export.manhattan":
                host.export("manhattan", nodes);
                return true;
            case "add.schematic":
                host.requestAddSchematic(addParent().id());
                return true;
            case "add.shape":
                host.requestAddShape(addParent().id());
                return true;
            case "add.curve_asset":
                if (host.session() != null) host.session().curveEdit.startCreateAsset(host.session());
                return true;
            case "proj.push":
                return single(ProjectNode.class).map(p -> {
                    host.syncPush(p);
                    return true;
                }).orElse(false);
            case "proj.share":
                return single(ProjectNode.class).map(p -> {
                    host.syncShare(p);
                    return true;
                }).orElse(false);
            case "part.select.owner": {
                if (nodes.size() == 1) {
                    Node owner = scene.ownerOf(nodes.get(0));
                    sel.set(owner.id());
                    host.showInTree(owner.id());
                }
                return true;
            }
            case "proj.active":
                return single(ProjectNode.class).map(p -> {
                    host.setActive(p);
                    return true;
                }).orElse(false);
            case "proj.explorer":
                return single(ProjectNode.class).map(p -> {
                    host.showInExplorer(p);
                    return true;
                }).orElse(false);
            case "proj.close":
                return single(ProjectNode.class).map(p -> {
                    boolean ok = host.closeProject(p);
                    if (ok) sel.clear();
                    return ok;
                }).orElse(false);
            default:
                break;
        }
        return runCommand(id, nodes);
    }

    private boolean runCommand(String id, List<Node> nodes) {
        UndoStack s = stack.get();
        switch (id) {
            case "asm.breakup":
            case "asm.realise": {
                Optional<AssemblyNode> asm = single(AssemblyNode.class);
                if (asm.isEmpty() || !asm.get().isLinked()) break;          // a local assembly is one command (below)
                AssemblyNode a = asm.get();
                boolean realise = id.equals("asm.realise");
                // a linked assembly: make it local (its files are copied into the project, so they are its own), then break it up
                boolean ok = transaction((realise ? "Realise " : "Break up ") + a.name(),
                        List.of(new MakeLocal(a.id()), new BreakUp(a.id(), sizeOfNode(a), false)));
                if (ok) host.toast(ToastQueue.Level.INFO, (realise ? "Realised " : "Broke up ") + "\"" + a.name() + "\"", "Undo", this::undo);
                return ok;
            }
            case "assembly.createlinked": {
                CreateAssembly create = new CreateAssembly(ids(), "Assembly", null);
                Optional<Refusal> first = create.check(s.context());
                if (first.isPresent()) {
                    host.toast(ToastQueue.Level.WARN, first.get().reason(), null, null);
                    return false;
                }
                SaveAsLinked save = new SaveAsLinked(create.assemblyId(), null);
                boolean ok = transaction("Create linked assembly", List.of(create, save));
                if (ok) {
                    sel.set(create.assemblyId());
                    host.showInTree(create.assemblyId());
                    host.toast(ToastQueue.Level.INFO, "Saved as " + save.lasmPath() + " and linked", "Undo", this::undo);
                }
                return ok;
            }
            case "t.mirrorz": {
                Vec3i p = pivot();
                return transaction("Mirror Z", List.of(new MirrorX(ids(), p), new Rotate(ids(), p, 2)));
            }
            case "mod.array": {
                List<Command> cs = new ArrayList<>();
                for (Node n : nodes) {
                    cs.add(new ModifierEdits.AddModifier(n.id(), new ArrayModifier(), -1));
                }
                return runEach("Add Array", cs);
            }
            case "mod.apply": {
                if (nodes.size() != 1 || !(nodes.get(0) instanceof ObjectNode o)) return false;
                for (int i = 0; i < o.mods().size(); i++) {
                    if (o.mods().get(i) instanceof BooleanModifier) {
                        host.applyBoolean(o.id(), i);
                        return true;
                    }
                }
                host.toast(ToastQueue.Level.WARN, "\"" + o.name() + "\" has no Boolean to apply", null, null);
                return false;
            }
            case "mod.boolean": {
                List<Command> cs = new ArrayList<>();
                for (Node n : nodes) {
                    Optional<ObjectNode> t = booleanTarget(n);
                    if (t.isEmpty()) {
                        host.toast(ToastQueue.Level.WARN, "There is no other object in this project to cut with", null, null);
                        return false;
                    }
                    cs.add(new ModifierEdits.AddModifier(n.id(), new BooleanModifier(BooleanModifier.Op.DIFFERENCE, t.get().id()), -1));
                }
                return runEach("Add Boolean", cs);
            }
            default:
                break;
        }
        Optional<Command> c = build(id);
        if (c.isEmpty()) return false;
        boolean ok;
        Command cmd = c.get();
        if (cmd instanceof Duplicate d) {
            ok = execute(d);
            if (ok) {
                List<UUID> created = d.createdIds();
                if (!created.isEmpty()) {
                    sel.setAll(created);
                    host.showInTree(created.get(created.size() - 1));
                }
            }
            return ok;
        }
        if (cmd instanceof Delete) {
            String what = nodes.size() == 1 ? "\"" + nodes.get(0).name() + "\"" : nodes.size() + " nodes";
            ok = execute(cmd);
            if (ok) {
                sel.clear();
                host.toast(ToastQueue.Level.INFO, "Deleted " + what, "Undo", this::undo);
            }
            return ok;
        }
        if (cmd instanceof dev.vitruvius.editor.ops.AddExternal ae) {
            ok = execute(ae);
            if (ok) {
                sel.set(ae.nodeId());
                host.showInTree(ae.nodeId());
            }
            return ok;
        }
        if (cmd instanceof NewFolder nf) {
            ok = execute(nf);
            if (ok) {
                sel.set(nf.folderId());
                host.showInTree(nf.folderId());
                host.beginRename(nf.folderId());
            }
            return ok;
        }
        if (cmd instanceof ConvertFolderToProject cp) {
            ok = execute(cp);
            if (ok) {
                sel.set(cp.projectId());
                host.toast(ToastQueue.Level.INFO, "Converted to a project", "Undo", this::undo);
            }
            return ok;
        }
        if (cmd instanceof MoveToProject) {
            ok = execute(cmd);
            if (ok) host.toast(ToastQueue.Level.INFO, "Moved. Files are moved, or copied when other objects still use them", "Undo", this::undo);
            return ok;
        }
        if (cmd instanceof RealiseArray || cmd instanceof BreakUp || cmd instanceof MakeLocal || cmd instanceof SaveAsLinked) {
            ok = execute(cmd);
            if (ok) host.toast(ToastQueue.Level.INFO, cmd instanceof SaveAsLinked sv ? "Saved as " + sv.lasmPath() + " and linked" : cmd.label(), "Undo", this::undo);
            return ok;
        }
        return execute(cmd);
    }

    private boolean runEach(String label, List<Command> cs) {
        if (cs.isEmpty()) return false;
        if (cs.size() == 1) return execute(cs.get(0));
        return transaction(label, cs);
    }

    /** Turns the selection by quarter turns about its centre (the rotation segments in Properties). */
    public boolean rotate(int quarterTurns) {
        return execute(new Rotate(ids(), pivot(), quarterTurns));
    }

    /** Moves the selection by a delta (Location fields and steppers; consecutive moves merge into one undo step). */
    public boolean move(Vec3i delta) {
        return execute(new dev.vitruvius.editor.ops.Move(ids(), delta));
    }

    /** Undo; a toast says there is nothing to undo when the stack is empty. */
    public boolean undo() {
        UndoStack s = stack.get();
        if (!s.undo()) {
            host.toast(ToastQueue.Level.INFO, "Nothing to undo", null, null);
            return false;
        }
        sel.prune(id -> scene().byId(id) != null);
        return true;
    }

    public boolean redo() {
        UndoStack s = stack.get();
        if (!s.redo()) {
            host.toast(ToastQueue.Level.INFO, "Nothing to redo", null, null);
            return false;
        }
        sel.prune(id -> scene().byId(id) != null);
        return true;
    }
}
