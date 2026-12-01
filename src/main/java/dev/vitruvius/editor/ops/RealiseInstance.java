package dev.vitruvius.editor.ops;

import dev.vitruvius.editor.core.EmptyNode;
import dev.vitruvius.editor.core.FolderNode;
import dev.vitruvius.editor.core.InstanceNode;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.ObjectNode;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Make real: replaces a folder instance by an empty at the instance's transform holding copies of the folder's
 * contents (same schematic files, new ids), which can then be edited on their own. Instances inside the folder are
 * copied as instances.
 */
public final class RealiseInstance extends BaseCommand {
    private final UUID id;
    private final Map<UUID, UUID> idMap = new HashMap<>();
    private final UUID emptyId = dev.vitruvius.editor.core.Ids.newId();

    public RealiseInstance(UUID id) {
        super("Make instance real");
        this.id = id;
    }

    public UUID emptyId() {
        return emptyId;
    }

    @Override
    protected Refusal refusal(EditContext c) {
        if (!(c.scene().byId(id) instanceof InstanceNode in)) return new Refusal("Not an instance");
        if (in.target() == null) return new Refusal("The instanced folder no longer exists");
        Refusal r = Nodes.readOnly(in);
        return r;
    }

    @Override
    protected void doApply() {
        InstanceNode in = (InstanceNode) ctx.scene().byId(id);
        FolderNode f = in.target();
        Node parent = in.parent();
        remember(parent);
        int at = Nodes.indexIn(parent, in);
        EmptyNode e = new EmptyNode(emptyId, in.name());
        e.setTransform(in.transform());
        e.setLocks(in.locks());
        Nodes.Copier copier = new Nodes.Copier(idMap, ObjectNode::file, false, new HashMap<>(), this::remember);
        for (Node c : f.children()) e.addChild(copier.copy(c));
        parent.removeChild(in);
        parent.addChild(Math.max(0, at), e);
        setLabel("Make real " + in.name());
        touch(e);
    }
}
