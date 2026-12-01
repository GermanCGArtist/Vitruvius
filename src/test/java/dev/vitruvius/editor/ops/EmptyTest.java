package dev.vitruvius.editor.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.vitruvius.editor.core.EmptyNode;
import dev.vitruvius.editor.core.Mirror;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.ObjectNode;
import dev.vitruvius.editor.core.ProjectNode;
import dev.vitruvius.editor.core.Rot;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.io.ProjectIo;

import org.junit.jupiter.api.Test;

class EmptyTest {
    private final Fx fx = new Fx();

    private EmptyNode empty(Node parent, int x, int y, int z) {
        EmptyNode e = new EmptyNode("Empty");
        e.setTransform(Fx.at(x, y, z));
        parent.addChild(e);
        return e;
    }

    @Test
    void addEmptyPutsItsOriginOnTheWorldBlock() {
        AddEmpty c = new AddEmpty(fx.p.id(), "Pivot", new Vec3i(4, 64, -2));
        fx.roundTrip(c);
        Node n = fx.scene.byId(c.emptyId());
        assertTrue(n instanceof EmptyNode);
        assertEquals(new Vec3i(4, 64, -2), fx.world(n));
    }

    @Test
    void addEmptyInsideATurnedEmptyStillLandsOnTheBlock() {
        EmptyNode parent = empty(fx.p, 10, 0, 0);
        parent.setTransform(new Transform(new Vec3i(10, 0, 0), Rot.CW_90, Mirror.NONE));
        AddEmpty c = new AddEmpty(parent.id(), "Child", new Vec3i(12, 5, 3));
        fx.roundTrip(c);
        assertEquals(new Vec3i(12, 5, 3), fx.world(fx.scene.byId(c.emptyId())));
    }

    @Test
    void movingAnEmptyCarriesItsChildren() {
        EmptyNode e = empty(fx.p, 0, 0, 0);
        ObjectNode a = fx.obj(e, "a", 3, 0, 0);
        fx.roundTrip(new Move(Fx.ids(e), new Vec3i(0, 10, 0)));
        assertEquals(new Vec3i(3, 10, 0), fx.world(a));
        assertEquals(new Vec3i(3, 0, 0), fx.pos(a), "the child keeps its local transform");
    }

    @Test
    void turningAnEmptyTurnsItsChildrenAroundTheEmpty() {
        EmptyNode e = empty(fx.p, 0, 0, 0);
        ObjectNode a = fx.obj(e, "a", 3, 0, 0);
        fx.roundTrip(new Rotate(Fx.ids(e), Vec3i.ZERO, 1));
        assertEquals(new Vec3i(0, 0, 3), fx.world(a));
    }

    @Test
    void parentingKeepsTheWorldPlaceAndClearingItToo() {
        EmptyNode e = empty(fx.p, 5, 0, 5);
        e.setTransform(new Transform(new Vec3i(5, 0, 5), Rot.CW_180, Mirror.NONE));
        ObjectNode a = fx.obj(fx.p, "a", 20, 1, 2);
        fx.roundTrip(new Reparent(Fx.ids(a), e.id(), -1));
        assertSame(e, a.parent());
        assertEquals(new Vec3i(20, 1, 2), fx.world(a));
        fx.roundTrip(new Reparent(Fx.ids(a), fx.p.id(), -1));
        assertSame(fx.p, a.parent());
        assertEquals(new Vec3i(20, 1, 2), fx.world(a));
    }

    @Test
    void aMovedEmptyKeepsALockedChildRidingAlong() {
        EmptyNode e = empty(fx.p, 0, 0, 0);
        ObjectNode a = fx.obj(e, "a", 1, 0, 0);
        a.setLocks(Node.LOCK_TRANSFORM);
        fx.roundTrip(new Move(Fx.ids(e), new Vec3i(7, 0, 0)));
        assertEquals(new Vec3i(8, 0, 0), fx.world(a));
        assertNotNull(fx.refusal(new Move(Fx.ids(a), new Vec3i(1, 0, 0))), "the child alone stays locked");
    }

    @Test
    void duplicateCopiesTheEmptyWithItsChildren() {
        EmptyNode e = empty(fx.p, 0, 0, 0);
        fx.obj(e, "a", 1, 0, 0);
        Duplicate d = new Duplicate(Fx.ids(e), new Vec3i(10, 0, 0));
        fx.roundTrip(d);
        Node copy = fx.scene.byId(d.createdIds().get(0));
        assertTrue(copy instanceof EmptyNode);
        assertEquals(1, copy.children().size());
        assertEquals(new Vec3i(11, 0, 0), fx.world(copy.children().get(0)));
    }

    @Test
    void anEmptyRoundTripsThroughTheProjectFile() throws Exception {
        ProjectNode p = new ProjectNode("demo");
        EmptyNode e = new EmptyNode("Rig");
        e.setTransform(new Transform(new Vec3i(1, 2, 3), Rot.CW_90, Mirror.FRONT_BACK));
        ObjectNode child = new ObjectNode("tower", "files/tower.litematic");
        e.addChild(child);
        p.addChild(e);
        String text = ProjectIo.toJson(p);
        assertTrue(text.contains("\"type\": \"empty\""), text);
        assertTrue(p.structurallyEquals(ProjectIo.fromJson(text)));
    }
}
