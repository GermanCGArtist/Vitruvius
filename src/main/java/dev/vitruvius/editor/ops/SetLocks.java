package dev.vitruvius.editor.ops;

import dev.vitruvius.editor.core.LooseNode;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.ProjectNode;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Turns lock bits ({@link Node#LOCK_X} and the others) on or off for nodes. Only the nodes themselves change: their
 * children, their parents and their instances keep their own locks.
 */
public final class SetLocks extends BaseCommand {
    private final List<UUID> ids;
    private final int bits;
    private final boolean on;

    public SetLocks(Collection<UUID> ids, int bits, boolean on) {
        super(on ? "Lock" : "Unlock");
        this.ids = new ArrayList<>(ids);
        this.bits = bits & Node.LOCK_ALL;
        this.on = on;
    }

    @Override
    protected Refusal refusal(EditContext c) {
        if (bits == 0) return new Refusal("Nothing to lock");
        Nodes.Pick p = Nodes.resolve(c.scene(), ids);
        if (p.refusal() != null) return p.refusal();
        for (Node n : p.nodes()) {
            if (n instanceof ProjectNode || n instanceof LooseNode) return new Refusal("A project cannot be locked; lock the objects inside it");
            Refusal r = (bits & Node.LOCK_TRANSFORM) != 0 ? Nodes.readOnly(n) : Nodes.linkedReadOnly(n);
            if (r != null) return r;
        }
        return null;
    }

    @Override
    protected void doApply() {
        List<Node> nodes = Nodes.resolve(ctx.scene(), ids).nodes();
        describe(nodes);
        for (Node n : nodes) {
            remember(n);
            n.setLocks(on ? n.locks() | bits : n.locks() & ~bits);
        }
    }
}
