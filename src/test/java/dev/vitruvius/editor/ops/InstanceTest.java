package dev.vitruvius.editor.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.EmptyNode;
import dev.vitruvius.editor.core.FolderNode;
import dev.vitruvius.editor.core.InstanceNode;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.ObjectNode;
import dev.vitruvius.editor.core.ProjectNode;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.io.ProjectIo;
import dev.vitruvius.editor.pick.WorldBoxes;

import java.util.List;
import org.junit.jupiter.api.Test;

class InstanceTest {
    private final Fx fx = new Fx();
    private final FolderNode house = fx.folder(fx.p, "house");
    private final ObjectNode wall = fx.obj(house, "wall", 10, 64, 10);

    private static final Vec3i SIZE = new Vec3i(4, 3, 2);

    private WorldBoxes boxes() {
        return new WorldBoxes(fx.scene, o -> SIZE);
    }

    private InstanceNode add(Vec3i at) {
        Box frame = boxes().unionOf(fx.scene, List.of(house.id()));
        AddInstance c = new AddInstance(house.id(), null, at, frame);
        fx.roundTrip(c);
        return (InstanceNode) fx.scene.byId(c.instanceId());
    }

    @Test
    void theInstanceSitsNextToTheFolderWithTheBoxCornerOnTheBlock() {
        InstanceNode in = add(new Vec3i(100, 70, 0));
        assertSame(fx.p, in.parent());
        assertSame(house, in.target());
        Box b = boxes().unionOf(fx.scene, List.of(in.id()));
        assertEquals(new Vec3i(100, 70, 0), b.min());
        assertEquals(SIZE, b.size());
    }

    @Test
    void theInstanceFollowsChangesToTheFolder() {
        InstanceNode in = add(new Vec3i(100, 70, 0));
        fx.obj(house, "roof", 10, 67, 10);
        Box b = boxes().unionOf(fx.scene, List.of(in.id()));
        assertEquals(new Vec3i(4, 6, 2), b.size(), "the new roof shows in the instance too");
    }

    @Test
    void anInstanceCannotSitInsideItsOwnFolder() {
        Box frame = boxes().unionOf(fx.scene, List.of(house.id()));
        assertNotNull(fx.refusal(new AddInstance(house.id(), house.id(), Vec3i.ZERO, frame)));
        InstanceNode loop = new InstanceNode("loop", house.id());
        house.addChild(loop);
        assertNull(loop.target(), "a hand-made loop resolves to nothing");
    }

    @Test
    void makeRealGivesAnEmptyWithCopiesAtTheSamePlace() {
        InstanceNode in = add(new Vec3i(100, 70, 0));
        Box before = boxes().unionOf(fx.scene, List.of(in.id()));
        RealiseInstance c = new RealiseInstance(in.id());
        fx.roundTrip(c);
        Node e = fx.scene.byId(c.emptyId());
        assertTrue(e instanceof EmptyNode);
        assertNull(fx.scene.byId(in.id()));
        assertEquals(1, e.children().size());
        ObjectNode copy = (ObjectNode) e.children().get(0);
        assertEquals(wall.file(), copy.file(), "the copy uses the same schematic file");
        assertEquals(before, boxes().objectBoxes(copy.id()).get(0), "the copy is where the instance showed the wall");
    }

    @Test
    void movingTheInstanceMovesItsBoxes() {
        InstanceNode in = add(new Vec3i(100, 70, 0));
        fx.roundTrip(new Move(Fx.ids(in), new Vec3i(0, 0, 5)));
        assertEquals(new Vec3i(100, 70, 5), boxes().unionOf(fx.scene, List.of(in.id())).min());
    }

    @Test
    void anInstanceRoundTripsThroughTheProjectFile() throws Exception {
        ProjectNode p = new ProjectNode("demo");
        FolderNode f = new FolderNode("f");
        p.addChild(f);
        InstanceNode in = new InstanceNode("f instance", f.id());
        in.setTransform(Fx.at(1, 2, 3));
        p.addChild(in);
        String text = ProjectIo.toJson(p);
        assertTrue(text.contains("\"type\": \"instance\""), text);
        ProjectNode back = ProjectIo.fromJson(text);
        assertTrue(p.structurallyEquals(back));
        assertSame(back.children().get(0), ((InstanceNode) back.children().get(1)).target());
    }
}
