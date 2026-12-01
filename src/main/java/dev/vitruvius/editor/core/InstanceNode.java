package dev.vitruvius.editor.core;

import java.util.Objects;
import java.util.UUID;

/**
 * A folder instance, as Blender's collection instance: shows what a folder of the same project holds once more, at
 * its own transform, and follows every change made to that folder. It has no children of its own; the folder's
 * contents are placed as runtime placements (like the parts of a linked assembly) and are never saved twice.
 *
 * <p>The folder's contents are taken in the folder's own frame: a node directly in the folder lands at
 * {@code instanceWorld.then(node.localTransform())}. Instances inside the instanced folder are not expanded again.
 */
public final class InstanceNode extends Node {
    private Transform transform = Transform.IDENTITY;
    private UUID folderId;

    public InstanceNode(UUID id, String name, UUID folderId) {
        super(id, name);
        this.folderId = Objects.requireNonNull(folderId, "folderId");
    }

    public InstanceNode(String name, UUID folderId) {
        this(Ids.newId(), name, folderId);
    }

    public Transform transform() {
        return transform;
    }

    public void setTransform(Transform t) {
        this.transform = Objects.requireNonNull(t);
    }

    @Override
    public Transform localTransform() {
        return transform;
    }

    public UUID folderId() {
        return folderId;
    }

    public void setFolderId(UUID folderId) {
        this.folderId = Objects.requireNonNull(folderId);
    }

    /**
     * The instanced folder, looked up in the tree this instance belongs to (its project); null when it was deleted,
     * moved to another project, or when it contains this instance (that would repeat itself without end).
     */
    public FolderNode target() {
        Node root = this;
        while (root.parent() != null) root = root.parent();
        for (Node n : root.subtree()) {
            if (n instanceof FolderNode f && f.id().equals(folderId)) {
                for (Node x = this; x != null; x = x.parent()) if (x == f) return null;
                return f;
            }
        }
        return null;
    }

    @Override
    protected boolean fieldsEqual(Node other) {
        InstanceNode o = (InstanceNode) other;
        return transform.equals(o.transform) && folderId.equals(o.folderId);
    }
}
