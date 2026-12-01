package dev.vitruvius.editor.ops;

import dev.vitruvius.editor.core.AssemblyNode;
import dev.vitruvius.editor.core.EmptyNode;
import dev.vitruvius.editor.core.Ids;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;

import java.util.UUID;

/** Adds an empty (Shift+A → Empty) under a project, folder, empty or local assembly, with its origin at a world block. */
public final class AddEmpty extends BaseCommand {
    private final UUID parentId;
    private final String name;
    private final Vec3i world;
    private final UUID newId = Ids.newId();

    public AddEmpty(UUID parentId, String name, Vec3i world) {
        super("Add empty");
        this.parentId = parentId;
        this.name = name == null || name.isBlank() ? "Empty" : name.strip();
        this.world = world == null ? Vec3i.ZERO : world;
    }

    /** The id the new empty gets (stable across redo). */
    public UUID emptyId() {
        return newId;
    }

    @Override
    protected Refusal refusal(EditContext c) {
        Node p = c.scene().byId(parentId);
        if (p == null) return new Refusal("The target no longer exists");
        if (!p.canContain(new EmptyNode(name))) return new Refusal(Nodes.q(p) + " cannot hold an empty");
        if (Nodes.readOnly(p) != null || (p instanceof AssemblyNode a && a.isLinked())) {
            return new Refusal(Nodes.q(p) + " is (part of) a linked assembly and read-only");
        }
        return null;
    }

    @Override
    protected void doApply() {
        Node p = ctx.scene().byId(parentId);
        remember(p);
        EmptyNode e = new EmptyNode(newId, Nodes.uniqueSiblingName(p, name));
        Transform parentWorld = ctx.scene().worldTransform(p);
        e.setTransform(Transform.IDENTITY.withPos(Nodes.inverse(parentWorld).apply(world)));
        setLabel("Add empty " + e.name());
        p.addChild(e);
        touch(e);
    }
}
