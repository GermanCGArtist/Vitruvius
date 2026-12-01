package dev.vitruvius.editor.core;

import java.util.Objects;
import java.util.UUID;

/**
 * An empty, as in Blender: a point with a transform and no blocks of its own. Whatever is parented to it (objects,
 * assemblies, folders, other empties) moves, turns and mirrors with it, while each child stays its own owner for
 * picking and front order (unlike the parts of an assembly).
 */
public final class EmptyNode extends Node {
    private Transform transform = Transform.IDENTITY;

    public EmptyNode(UUID id, String name) {
        super(id, name);
    }

    public EmptyNode(String name) {
        this(Ids.newId(), name);
    }

    @Override
    public boolean isContainer() {
        return true;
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

    @Override
    protected boolean fieldsEqual(Node other) {
        return transform.equals(((EmptyNode) other).transform);
    }
}
