package dev.vitruvius.editor.ops;

import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.Scene;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Transform locks ({@link Node#locks()}), as Blender's lock icons: a locked axis or rotation blocks edits of the node's
 * own transform only. The axes are the parent's (local) axes; a quarter turn of the parent maps them onto world axes,
 * which is what the gizmo needs.
 */
public final class Locks {
    private Locks() {}

    private static final Vec3i[] UNIT = {new Vec3i(1, 0, 0), new Vec3i(0, 1, 0), new Vec3i(0, 0, 1)};
    private static final int[] BIT = {Node.LOCK_X, Node.LOCK_Y, Node.LOCK_Z};

    /** {@code v} with the components of the locked axes set to zero. */
    public static Vec3i clamp(int locks, Vec3i v) {
        return new Vec3i((locks & Node.LOCK_X) != 0 ? 0 : v.x(), (locks & Node.LOCK_Y) != 0 ? 0 : v.y(), (locks & Node.LOCK_Z) != 0 ? 0 : v.z());
    }

    /** The node's move locks as world axis bits ({@code LOCK_X/Y/Z}), through the parent's turn. */
    public static int worldMoveMask(Scene scene, Node n) {
        int local = n.locks() & Node.LOCK_MOVE;
        if (local == 0) return 0;
        Transform pw = Nodes.parentWorld(scene, n);
        int out = 0;
        for (int i = 0; i < 3; i++) {
            if ((local & BIT[i]) == 0) continue;
            Vec3i w = pw.applyVector(UNIT[i]);
            out |= w.x() != 0 ? Node.LOCK_X : w.y() != 0 ? Node.LOCK_Y : Node.LOCK_Z;
        }
        return out;
    }

    /** The transform that undoes {@code t} (for callers outside this package). */
    public static Transform inverseOf(Transform t) {
        return Nodes.inverse(t);
    }

    /** The editable transform roots shared by commands and the viewport preview. */
    public static List<UUID> editableTransforms(Scene scene, Collection<UUID> ids) {
        return Nodes.movables(scene, ids).nodes().stream().map(Node::id).toList();
    }

    /** The world move bits locked for every node an edit of these ids would move; 0 when nothing can be moved. */
    public static int commonWorldMoveMask(Scene scene, Collection<UUID> ids) {
        List<Node> nodes = Nodes.movables(scene, ids).nodes();
        if (nodes.isEmpty()) return 0;
        int m = Node.LOCK_MOVE;
        for (Node n : nodes) m &= worldMoveMask(scene, n);
        return m;
    }

    /** Whether every node an edit of these ids would turn is locked against turning (false when there are none). */
    public static boolean allRotationLocked(Scene scene, Collection<UUID> ids) {
        List<Node> nodes = Nodes.movables(scene, ids).nodes();
        if (nodes.isEmpty()) return false;
        for (Node n : nodes) if (!n.locked(Node.LOCK_ROT)) return false;
        return true;
    }

}
