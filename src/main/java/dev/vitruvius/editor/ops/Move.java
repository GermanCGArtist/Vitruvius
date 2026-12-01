package dev.vitruvius.editor.ops;

import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Moves nodes by a world delta. A node under another selected node moves with it, a folder stands for the nodes
 * inside it, and the delta is turned into each node's own parent space (so it also works inside a turned
 * assembly). Consecutive moves of the same nodes merge into one undo step.
 */
public final class Move extends BaseCommand {
    private final List<UUID> ids;
    private Vec3i delta;

    public Move(Collection<UUID> ids, Vec3i delta) {
        super("Move");
        this.ids = new ArrayList<>(ids);
        this.delta = Objects.requireNonNull(delta);
    }

    public Vec3i delta() {
        return delta;
    }

    @Override
    protected Refusal refusal(EditContext c) {
        Nodes.Pick p = Nodes.movables(c.scene(), ids);
        if (p.refusal() != null) return p.refusal();
        if (delta.equals(Vec3i.ZERO)) return null;
        for (Node n : p.nodes()) if (!localDelta(c.scene(), n).equals(Vec3i.ZERO)) return null;
        return new Refusal(Nodes.names(p.nodes()) + (p.nodes().size() == 1 ? " is" : " are") + " locked on that axis. Unlock it in the Properties window");
    }

    /** The delta in the node's parent space, without its locked axes. */
    private Vec3i localDelta(dev.vitruvius.editor.core.Scene scene, Node n) {
        return Locks.clamp(n.locks(), Nodes.inverse(Nodes.parentWorld(scene, n)).applyVector(delta));
    }

    @Override
    protected void doApply() {
        List<Node> nodes = new ArrayList<>();
        List<Transform> next = new ArrayList<>();
        for (Node n : Nodes.movables(ctx.scene(), ids).nodes()) {
            Vec3i local = localDelta(ctx.scene(), n);
            if (local.equals(Vec3i.ZERO)) continue;                // locked on every axis of the move
            Transform t = n.localTransform();
            nodes.add(n);
            next.add(t.withPos(t.pos().add(local)));
        }
        describe(nodes);
        for (int i = 0; i < nodes.size(); i++) {
            remember(nodes.get(i));
            Nodes.setTransform(nodes.get(i), next.get(i));
        }
    }

    @Override
    public boolean mergeWith(Command other) {
        if (!(other instanceof Move m) || !new HashSet<>(ids).equals(new HashSet<>(m.ids))) return false;
        delta = delta.add(m.delta);
        return true;
    }
}
