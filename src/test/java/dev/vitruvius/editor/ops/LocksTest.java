package dev.vitruvius.editor.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.vitruvius.editor.core.AssemblyNode;
import dev.vitruvius.editor.core.Mirror;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.ObjectNode;
import dev.vitruvius.editor.core.Rot;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;

import org.junit.jupiter.api.Test;

class LocksTest {
    private final Fx fx = new Fx();
    private final ObjectNode a = fx.obj(fx.p, "a", 10, 0, 0);
    private final ObjectNode b = fx.obj(fx.p, "b", 20, 0, 0);

    @Test
    void setLocksIsUndoable() {
        fx.roundTrip(new SetLocks(Fx.ids(a), Node.LOCK_X | Node.LOCK_ROT, true));
        assertEquals(Node.LOCK_X | Node.LOCK_ROT, a.locks());
        fx.roundTrip(new SetLocks(Fx.ids(a), Node.LOCK_X, false));
        assertEquals(Node.LOCK_ROT, a.locks());
    }

    @Test
    void aLockedAxisDoesNotMoveButTheOthersDo() {
        a.setLocks(Node.LOCK_X);
        fx.roundTrip(new Move(Fx.ids(a), new Vec3i(3, 2, 1)));
        assertEquals(new Vec3i(10, 2, 1), fx.pos(a));
    }

    @Test
    void aMoveOnlyAlongLockedAxesIsRefused() {
        a.setLocks(Node.LOCK_MOVE);
        Refusal r = fx.refusal(new Move(Fx.ids(a), new Vec3i(1, 0, 0)));
        assertNotNull(r);
        assertTrue(r.reason().contains("locked"), r.reason());
    }

    @Test
    void inAMixedSelectionTheUnlockedNodesStillMove() {
        a.setLocks(Node.LOCK_MOVE);
        fx.roundTrip(new Move(Fx.ids(a, b), new Vec3i(5, 0, 0)));
        assertEquals(new Vec3i(10, 0, 0), fx.pos(a));
        assertEquals(new Vec3i(25, 0, 0), fx.pos(b));
    }

    @Test
    void aLockedPartStillMovesWithItsParent() {
        AssemblyNode asm = fx.asm(fx.p, "asm", 0, 0, 0);
        ObjectNode part = fx.obj(asm, "part", 1, 0, 0);
        part.setLocks(Node.LOCK_TRANSFORM);
        fx.roundTrip(new Move(Fx.ids(asm), new Vec3i(4, 0, 0)));
        assertEquals(new Vec3i(5, 0, 0), fx.world(part));
        assertEquals(new Vec3i(1, 0, 0), fx.pos(part), "its own transform is unchanged");
    }

    @Test
    void locksAreInTheParentsAxes() {
        AssemblyNode asm = fx.asm(fx.p, "asm", 0, 0, 0);
        asm.setTransform(new Transform(Vec3i.ZERO, Rot.CW_90, Mirror.NONE));
        ObjectNode part = fx.obj(asm, "part", 1, 0, 0);
        part.setLocks(Node.LOCK_X);                          // the assembly's X is the world's Z
        assertEquals(Node.LOCK_Z, Locks.worldMoveMask(fx.scene, part));
        fx.roundTrip(new Move(Fx.ids(part), new Vec3i(3, 0, 0)));
        assertEquals(new Vec3i(3, 0, 1), fx.world(part));
        assertEquals(Node.LOCK_Z, Locks.commonWorldMoveMask(fx.scene, Fx.ids(part)));
    }

    @Test
    void theCommonMaskOnlyHasAxesEveryNodeLocks() {
        a.setLocks(Node.LOCK_X | Node.LOCK_Y);
        b.setLocks(Node.LOCK_Y);
        assertEquals(Node.LOCK_Y, Locks.commonWorldMoveMask(fx.scene, Fx.ids(a, b)));
    }

    @Test
    void rotationLockSkipsTheNodeAndRefusesWhenAllAreLocked() {
        a.setLocks(Node.LOCK_ROT);
        assertNotNull(fx.refusal(new Rotate(Fx.ids(a), Vec3i.ZERO, 1)));
        assertNotNull(fx.refusal(new MirrorX(Fx.ids(a), Vec3i.ZERO)));
        fx.roundTrip(new Rotate(Fx.ids(a, b), new Vec3i(20, 0, 0), 1));
        assertEquals(Rot.NONE, a.transform().rot());
        assertEquals(Rot.CW_90, b.transform().rot());
        assertTrue(Locks.allRotationLocked(fx.scene, Fx.ids(a)));
        assertFalse(Locks.allRotationLocked(fx.scene, Fx.ids(a, b)));
    }

    @Test
    void aDuplicateKeepsItsLocks() {
        a.setLocks(Node.LOCK_X | Node.LOCK_SELECT);
        Duplicate d = new Duplicate(Fx.ids(a), new Vec3i(0, 0, 5));
        fx.roundTrip(d);
        assertEquals(Node.LOCK_X | Node.LOCK_SELECT, fx.scene.byId(d.createdIds().get(0)).locks());
    }

    @Test
    void editLocksSkipDirectMovesAndBlockDeletionButCarryWithParent() {
        AssemblyNode parent = fx.asm(fx.p, "parent", 0, 0, 0);
        ObjectNode part = fx.obj(parent, "part", 1, 0, 0);
        part.setLocks(Node.LOCK_EDIT);
        assertEquals(Fx.ids(b), Locks.editableTransforms(fx.scene, Fx.ids(part, b)));
        fx.roundTrip(new Move(Fx.ids(part, b), new Vec3i(3, 0, 0)));
        assertEquals(new Vec3i(1, 0, 0), fx.world(part));
        assertEquals(new Vec3i(23, 0, 0), fx.world(b));
        assertNotNull(fx.refusal(new Delete(Fx.ids(parent))));
        assertNotNull(fx.refusal(new Rename(part.id(), "new name")));
        fx.roundTrip(new Move(Fx.ids(parent, part), new Vec3i(4, 0, 0)));
        assertEquals(new Vec3i(5, 0, 0), fx.world(part));
        assertEquals(new Vec3i(1, 0, 0), fx.pos(part));
    }

    @Test
    void inheritedEditLocksPreserveTheChildSetting() {
        AssemblyNode parent = fx.asm(fx.p, "parent", 0, 0, 0);
        ObjectNode tower = fx.obj(parent, "tower", 1, 0, 0);
        ObjectNode gate = fx.obj(parent, "gate", 2, 0, 0);
        tower.setLocks(Node.LOCK_EDIT);
        fx.roundTrip(new SetLocks(Fx.ids(parent), Node.LOCK_EDIT, true));
        assertTrue(gate.editLocked());
        fx.roundTrip(new SetLocks(Fx.ids(parent), Node.LOCK_EDIT, false));
        assertFalse(gate.editLocked());
        assertTrue(tower.editLocked());
    }

    @Test
    void clampZeroesLockedComponents() {
        assertEquals(new Vec3i(0, 2, 0), Locks.clamp(Node.LOCK_X | Node.LOCK_Z, new Vec3i(1, 2, 3)));
    }
}
