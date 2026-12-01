package dev.vitruvius.editor.ops;

import dev.vitruvius.editor.core.AssemblyNode;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.FolderNode;
import dev.vitruvius.editor.core.Ids;
import dev.vitruvius.editor.core.InstanceNode;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;

import java.util.UUID;

/**
 * Adds an instance of a folder (dragging a folder from the Scene window into the viewport). The instance goes next to
 * the folder, or under {@code parentId} when given, and its contents land with the bottom-north-west corner of the
 * folder's box on {@code world}. {@code folderBox} is that box in the folder's frame (null: the folder's origin).
 */
public final class AddInstance extends BaseCommand {
    private final UUID folderId;
    private final UUID parentId;
    private final Vec3i world;
    private final Box folderBox;
    private final UUID newId = Ids.newId();

    public AddInstance(UUID folderId, UUID parentId, Vec3i world, Box folderBox) {
        super("Add instance");
        this.folderId = folderId;
        this.parentId = parentId;
        this.world = world == null ? Vec3i.ZERO : world;
        this.folderBox = folderBox;
    }

    public UUID instanceId() {
        return newId;
    }

    private Node parent(EditContext c, FolderNode f) {
        return parentId != null ? c.scene().byId(parentId) : f.parent();
    }

    @Override
    protected Refusal refusal(EditContext c) {
        if (!(c.scene().byId(folderId) instanceof FolderNode f)) return new Refusal("Only a folder can be instanced");
        if (Nodes.readOnly(f) != null) return new Refusal(Nodes.q(f) + " is part of a linked assembly; make it local first");
        Node p = parent(c, f);
        if (p == null) return new Refusal("The target no longer exists");
        if (Nodes.isSelfOrAncestor(f, p)) return new Refusal("An instance cannot sit inside the folder it shows");
        if (Nodes.rootOf(p) != Nodes.rootOf(f)) return new Refusal("An instance must be in the same project as its folder");
        if (!p.canContain(new InstanceNode("x", folderId))) return new Refusal(Nodes.q(p) + " cannot hold an instance");
        if (Nodes.readOnly(p) != null || (p instanceof AssemblyNode a && a.isLinked())) return new Refusal(Nodes.q(p) + " is read-only");
        return null;
    }

    @Override
    protected void doApply() {
        FolderNode f = (FolderNode) ctx.scene().byId(folderId);
        Node p = parent(ctx, f);
        remember(p);
        InstanceNode in = new InstanceNode(newId, Nodes.uniqueSiblingName(p, f.name() + " instance"), folderId);
        // the instance maps the folder's frame; put the folder box's minimum corner on the target block
        Vec3i corner = folderBox == null ? Vec3i.ZERO : folderBox.min();
        Vec3i worldPos = world.sub(corner);
        Transform local = Nodes.inverse(ctx.scene().worldTransform(p)).then(Transform.IDENTITY.withPos(worldPos));
        in.setTransform(local);
        setLabel("Add instance of " + f.name());
        p.addChild(in);
        touch(in);
    }
}
