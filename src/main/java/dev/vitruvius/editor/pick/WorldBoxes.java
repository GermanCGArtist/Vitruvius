package dev.vitruvius.editor.pick;

import dev.vitruvius.editor.core.ArrayCells;
import dev.vitruvius.editor.core.ArrayModifier;
import dev.vitruvius.editor.core.AssemblyBounds;
import dev.vitruvius.editor.core.AssemblyNode;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.EmptyNode;
import dev.vitruvius.editor.core.InstanceNode;
import dev.vitruvius.editor.core.ExternalNode;
import dev.vitruvius.editor.core.Modifier;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.ObjectNode;
import dev.vitruvius.editor.core.Overlaps;
import dev.vitruvius.editor.core.Scene;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.ui.TreeModel;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * The boxes of the scene in world blocks, for picking, outlines, overlaps and framing. An object has one box for
 * its base placement and one per array cell; an owner (an object, or the topmost assembly above it) has all the
 * boxes of what it holds. Pure: sizes come from a function. Objects with an unknown size are left out.
 */
public final class WorldBoxes {
    /** The boxes of one owner: the owner node, its boxes, and the box around all of them. */
    public record Owned(Node owner, List<Box> boxes, Box union) {}

    private final Map<UUID, Owned> owners = new LinkedHashMap<>();
    private final Map<UUID, List<Box>> objects = new LinkedHashMap<>();

    private final Map<UUID, List<Box>> cells = new LinkedHashMap<>();

    /** Computes the boxes of every visible, present object of the scene. */
    public WorldBoxes(Scene scene, Function<ObjectNode, Vec3i> sizeOf) {
        this(scene, sizeOf, null);
    }

    /**
     * As above; with an {@code env} the assemblies are measured with {@link AssemblyBounds}, so a linked assembly
     * (whose parts are not in the scene) has boxes, and the array copies of an assembly are boxes too.
     */
    public WorldBoxes(Scene scene, Function<ObjectNode, Vec3i> sizeOf, AssemblyBounds.Env env) {
        Map<UUID, List<Box>> lists = new LinkedHashMap<>();
        Map<UUID, Node> nodes = new LinkedHashMap<>();
        AssemblyBounds.Env sizes = env != null ? env : new AssemblyBounds.Env() {
            @Override
            public Vec3i size(ObjectNode o, java.nio.file.Path base) {
                return sizeOf.apply(o);
            }

            @Override
            public AssemblyBounds.Linked linked(AssemblyNode a, java.nio.file.Path base) {
                return null;
            }
        };
        for (Node n : scene.allNodes()) {
            if (n instanceof InstanceNode in) {         // a folder instance: the folder's boxes at the instance
                if (TreeModel.effectivelyHidden(in)) continue;
                Transform pw = in.parent() == null ? Transform.IDENTITY : scene.worldTransform(in.parent());
                List<Box> mine = new ArrayList<>();
                for (Box b : AssemblyBounds.boxesIn(in, null, sizes)) mine.add(b.transformed(pw));
                if (mine.isEmpty()) mine.add(Box.ofSize(new Vec3i(1, 1, 1)).transformed(scene.worldTransform(in)));
                objects.put(in.id(), mine);
                Node owner = scene.ownerOf(in);
                lists.computeIfAbsent(owner.id(), k -> new ArrayList<>()).addAll(mine);
                nodes.put(owner.id(), owner);
                continue;
            }
            if (n instanceof EmptyNode e) {             // an empty: the block at its origin, so it can be clicked and framed
                if (TreeModel.effectivelyHidden(e)) continue;
                List<Box> mine = List.of(Box.ofSize(new Vec3i(1, 1, 1)).transformed(scene.worldTransform(e)));
                objects.put(e.id(), mine);
                Node owner = scene.ownerOf(e);
                lists.computeIfAbsent(owner.id(), k -> new ArrayList<>()).addAll(mine);
                nodes.put(owner.id(), owner);
                continue;
            }
            if (n instanceof ExternalNode x) {          // objects of other mods: boxes from their type, a block when it is missing
                if (TreeModel.effectivelyHidden(x)) continue;
                List<Box> mine = dev.vitruvius.api.ObjectTypes.worldBoxes(scene, x);
                objects.put(x.id(), mine);
                Node owner = scene.ownerOf(x);
                lists.computeIfAbsent(owner.id(), k -> new ArrayList<>()).addAll(mine);
                nodes.put(owner.id(), owner);
                continue;
            }
            if (!(n instanceof ObjectNode o) || o.missing() || TreeModel.effectivelyHidden(o)) continue;
            Vec3i size = sizeOf.apply(o);
            if (size == null || size.x() <= 0 || size.y() <= 0 || size.z() <= 0) continue;
            Node owner = scene.ownerOf(o);
            List<Box> mine = boxesOf(scene, o, size);
            objects.put(o.id(), mine);
            lists.computeIfAbsent(owner.id(), k -> new ArrayList<>()).addAll(mine);
            nodes.put(owner.id(), owner);
        }
        for (var e : lists.entrySet()) {
            List<Box> bs = e.getValue();
            Box u = bs.get(0);
            for (Box b : bs) u = u.union(b);
            owners.put(e.getKey(), new Owned(nodes.get(e.getKey()), bs, u));
        }
        if (env != null) {
            for (Node n : scene.allNodes()) {
                if (!(n instanceof AssemblyNode a) || scene.ownerOf(a) != a || TreeModel.effectivelyHidden(a) || !needsBounds(a)) continue;
                Transform pw = a.parent() == null ? Transform.IDENTITY : scene.worldTransform(a.parent());
                Transform aw = scene.worldTransform(a);
                AssemblyBounds.Frame f = AssemblyBounds.frame(a, null, env);
                List<Box> raw = AssemblyBounds.boxesIn(a, null, env);
                List<Box> all = pw.equals(Transform.IDENTITY) ? raw : raw.stream().map(b -> b.transformed(pw)).toList();
                Box u = AssemblyBounds.union(all);
                if (u == null) continue;
                owners.put(a.id(), new Owned(a, all, u));
                cells.put(a.id(), AssemblyBounds.cellUnions(f, aw));
            }
        }
    }

    /** The base box of an object, then one box per array cell. */
    public static List<Box> boxesOf(Scene scene, ObjectNode o, Vec3i size) {
        Transform world = scene.worldTransform(o);
        Box base = Box.ofSize(size);
        List<Box> out = new ArrayList<>();
        out.add(base.transformed(world));
        List<ArrayModifier> arrays = new ArrayList<>();
        for (Modifier m : o.mods()) if (m instanceof ArrayModifier am) arrays.add(am);
        for (Vec3i off : ArrayCells.cells(arrays, size).values()) {
            out.add(base.transformed(new Transform(world.apply(off), world.rot(), world.mirror())));
        }
        return out;
    }

    /** An assembly needs the full measuring when it is linked, or it or something inside it is linked or has an array. */
    private static boolean needsBounds(AssemblyNode a) {
        if (a.isLinked()) return true;
        for (Node x : a.subtree()) if (x instanceof AssemblyNode y && (y.isLinked() || AssemblyBounds.hasEnabledArray(y))) return true;
        return false;
    }

    /**
     * The box of every cell of an assembly with an array (the original first, then each copy), in the world; empty
     * for an assembly without one (or one that was not measured).
     */
    public List<Box> cellBoxes(UUID assemblyId) {
        List<Box> c = cells.getOrDefault(assemblyId, List.of());
        return c.size() > 1 ? c : List.of();
    }

    /** The owners that can be picked, by id. */
    public Map<UUID, Owned> owners() {
        return owners;
    }

    public Owned ownerBoxes(UUID ownerId) {
        return owners.get(ownerId);
    }

    /** Picking candidates in the order of the scene; owners with picking locked (or under a node that has) are left out. */
    public List<PickMath.Candidate> candidates() {
        List<PickMath.Candidate> out = new ArrayList<>();
        for (Owned o : owners.values()) {
            if (pickLocked(o.owner())) continue;
            int front = o.owner() instanceof dev.vitruvius.editor.core.HasFront f ? f.front() : 0;
            out.add(new PickMath.Candidate(o.owner().id(), front, o.boxes()));
        }
        return out;
    }

    /** Whether the node or an ancestor has {@link Node#LOCK_SELECT}: it is chosen in the Scene window only. */
    public static boolean pickLocked(Node n) {
        for (Node x = n; x != null; x = x.parent()) if (x.locked(Node.LOCK_SELECT)) return true;
        return false;
    }

    /** The overlap items of the owners that take part in the front order. */
    public List<Overlaps.Item> overlapItems() {
        List<Overlaps.Item> out = new ArrayList<>();
        for (Owned o : owners.values()) {
            if (o.owner() instanceof ObjectNode || o.owner() instanceof AssemblyNode) out.add(Overlaps.Item.of(o.owner(), o.boxes()));
        }
        return out;
    }

    /** The boxes (base and array cells) of one visible object, or an empty list. */
    public List<Box> objectBoxes(UUID objectId) {
        return objects.getOrDefault(objectId, List.of());
    }

    /** The union of the boxes of the objects below these node ids (the nodes themselves included), or null. */
    public Box unionOf(Scene scene, List<UUID> ids) {
        Box u = null;
        for (UUID id : ids) {
            Node n = scene.byId(id);
            if (n == null) continue;
            for (Node x : n.subtree()) {
                for (Box b : objectBoxes(x.id())) u = u == null ? b : u.union(b);
                if (x instanceof AssemblyNode && cells.containsKey(x.id())) {      // an assembly with an array or links: all its cells
                    Box ou = owners.get(x.id()).union();
                    u = u == null ? ou : u.union(ou);
                }
            }
        }
        return u;
    }
}
