package dev.vitruvius.editor.mc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import dev.vitruvius.editor.core.Mirror;
import dev.vitruvius.editor.core.ObjectNode;
import dev.vitruvius.editor.core.Rot;
import dev.vitruvius.editor.core.Scene;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.scene.LiveScene;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class VitruviusPlacementPortTest {
    @TempDir
    Path dir;

    private ReconcileCore core(VitruviusPlacementPort port) {
        return new ReconcileCore(port, f -> new Vec3i(4, 4, 4), new LasmCache(), dir);
    }

    @Test
    void aLooseObjectIsPlacedAgainAfterARestart() {
        ObjectNode o = new ObjectNode("tower", dir.resolve("tower.litematic").toString());
        o.setTransform(new Transform(new Vec3i(7, 64, 9), Rot.CW_90, Mirror.NONE));
        Scene scene = new Scene();
        scene.loose().addChild(o);
        core(new VitruviusPlacementPort(new LiveScene())).reconcile(scene, "w", "d", 1);
        String id = o.placementIds().get(ObjectNode.BASE_CELL);

        VitruviusPlacementPort fresh = new VitruviusPlacementPort(new LiveScene());   // the list lives in memory only
        assertEquals(1, core(fresh).reconcile(scene, "w", "d", 1).created());
        assertFalse(o.missing());
        assertEquals(id, o.placementIds().get(ObjectNode.BASE_CELL), "the same id is used again");
        assertEquals(new Vec3i(7, 64, 9), fresh.read(id).origin());
        assertEquals(Rot.CW_90, fresh.read(id).rot());
    }
}
