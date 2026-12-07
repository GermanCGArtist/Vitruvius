package dev.vitruvius.api;

import com.google.gson.JsonObject;
import dev.vitruvius.editor.core.ArrayModifier;
import dev.vitruvius.editor.core.AssemblyBounds;
import dev.vitruvius.editor.core.FolderNode;
import dev.vitruvius.editor.core.Mirror;
import dev.vitruvius.editor.core.ObjectNode;
import dev.vitruvius.editor.core.ProjectNode;
import dev.vitruvius.editor.core.Rot;
import dev.vitruvius.editor.core.Scene;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.core.ExternalNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SceneGraphApiTest {

    @Test
    void listTreeEnumeratesHierarchyWithoutFileIo() {
        Scene scene = new Scene();
        ProjectNode proj = new ProjectNode("Canal");
        FolderNode folder = new FolderNode("Bridge");
        ObjectNode obj = new ObjectNode("Pier", "files/pier.litematic");
        ArrayModifier arr = new ArrayModifier();
        arr.count = 2;
        obj.mods().add(arr);
        ExternalNode hv = new ExternalNode("Excavation", SceneGraphApi.HEAVYMATICA_TYPE_ID);
        folder.addChild(obj);
        folder.addChild(hv);
        proj.addChild(folder);
        scene.openProject(proj);

        List<SceneGraphApi.SceneNodeSummary> rows = SceneGraphApi.listTree(scene);
        assertEquals(5, rows.size()); // Project, Folder, Object, External, Loose
        assertEquals("PROJECT", rows.get(0).kind());
        assertEquals("FOLDER", rows.get(1).kind());
        assertEquals(proj.id(), rows.get(1).parentId());
        assertEquals("OBJECT", rows.get(2).kind());
        assertTrue(rows.get(2).hasArray());
        assertEquals("EXTERNAL", rows.get(3).kind());
        assertEquals(SceneGraphApi.HEAVYMATICA_TYPE_ID, rows.get(3).externalTypeId());
        assertEquals("LOOSE", rows.get(4).kind());
    }

    @Test
    void resolveExpandsArrayedSchematicsAndTransformsHeavymaticRegions() {
        Scene scene = new Scene();
        ProjectNode proj = new ProjectNode("Canal");
        FolderNode folder = new FolderNode("Phase1");

        ObjectNode pier = new ObjectNode("Pier", "files/pier.litematic");
        pier.setTransform(new Transform(new Vec3i(10, 64, 20), Rot.CW_90, Mirror.NONE));
        ArrayModifier pierArr = new ArrayModifier();
        pierArr.count = 2;
        pierArr.useConstant = true;
        pierArr.constant = new int[]{2, 0, 0};
        pier.mods().add(pierArr);
        folder.addChild(pier);

        ExternalNode hv = new ExternalNode("CanalCut", SceneGraphApi.HEAVYMATICA_TYPE_ID);
        hv.setTransform(new Transform(new Vec3i(100, 60, 200), Rot.NONE, Mirror.NONE));
        JsonObject data = new JsonObject();
        data.addProperty("preset", "canal_cut");
        data.addProperty("spec", """
                {
                  "version": 1,
                  "name": "canal_cut",
                  "regions": [
                    { "name": "dig_main", "role": "DIG", "color": 16711680, "boxes": [[0, 0, 0, 4, 3, 5]] },
                    { "name": "wall_safe", "role": "PROTECT", "color": 65280, "boxes": [[0, 0, 6, 4, 3, 7]] }
                  ]
                }
                """);
        hv.setData(data);
        folder.addChild(hv);

        proj.addChild(folder);
        scene.openProject(proj);

        AssemblyBounds.Env env = new AssemblyBounds.Env() {
            @Override public Vec3i size(ObjectNode o, Path base) { return new Vec3i(4, 6, 4); }
            @Override public AssemblyBounds.Linked linked(dev.vitruvius.editor.core.AssemblyNode a, Path base) { return null; }
        };

        SceneGraphApi.ResolvedBundle bundle = SceneGraphApi.resolve(
                scene,
                env,
                (o, base) -> Path.of("/schematics", o.file()),
                id -> null,
                List.of(folder.id())
        );

        assertEquals(2, bundle.schematics().size(), "Base + 1 array copy");
        assertEquals("CLOCKWISE_90", bundle.schematics().get(0).rotation());
        assertEquals(10, bundle.schematics().get(0).originX());
        assertNotNull(bundle.schematics().get(0).worldBounds());

        assertEquals(2, bundle.heavymatics().size(), "DIG + PROTECT regions");
        SceneGraphApi.ResolvedHeavymatic dig = bundle.heavymatics().stream()
                .filter(h -> "DIG".equals(h.role())).findFirst().orElseThrow();
        assertArrayEquals(new int[]{100, 60, 200, 104, 63, 205}, dig.worldBoxes().get(0));

        SceneGraphApi.ResolvedHeavymatic prot = bundle.heavymatics().stream()
                .filter(h -> "PROTECT".equals(h.role())).findFirst().orElseThrow();
        assertArrayEquals(new int[]{100, 60, 206, 104, 63, 207}, prot.worldBoxes().get(0));
    }

    @Test
    void fingerprintDetectsTransformChanges() {
        Scene scene = new Scene();
        ProjectNode proj = new ProjectNode("P");
        ObjectNode obj = new ObjectNode("Box", "files/box.litematic");
        obj.setTransform(new Transform(new Vec3i(0, 64, 0), Rot.NONE, Mirror.NONE));
        proj.addChild(obj);
        scene.openProject(proj);

        String fp1 = SceneGraphApi.fingerprint(scene, null, obj.id());
        assertNotNull(fp1);
        assertEquals(fp1, SceneGraphApi.fingerprint(scene, null, obj.id()));

        obj.setTransform(new Transform(new Vec3i(5, 64, 0), Rot.NONE, Mirror.NONE));
        String fp2 = SceneGraphApi.fingerprint(scene, null, obj.id());
        assertNotEquals(fp1, fp2);
        assertNull(SceneGraphApi.fingerprint(scene, null, UUID.randomUUID()));
    }

    @Test
    void resolveReadsPlacementLinkedHeavymaticsRespectingVisibility() {
        UUID pid = UUID.randomUUID();
        Scene scene = new Scene();
        ProjectNode proj = new ProjectNode("Linked");
        ExternalNode hv = new ExternalNode("LinkedCut", SceneGraphApi.HEAVYMATICA_TYPE_ID);
        hv.setTransform(new Transform(new Vec3i(10, 64, 20), Rot.NONE, Mirror.NONE));
        JsonObject data = new JsonObject();
        data.addProperty("placementId", pid.toString());
        hv.setData(data);
        proj.addChild(hv);
        scene.openProject(proj);

        String specJson = """
                {
                  "version": 1,
                  "name": "linked_cut",
                  "regions": [
                    { "name": "visible_dig", "role": "DIG", "color": 16711680, "boxes": [[0, 0, 0, 2, 2, 2]] },
                    { "name": "hidden_safe", "role": "PROTECT", "color": 65280, "boxes": [[0, 0, 4, 2, 2, 5]] }
                  ]
                }
                """;
        try {
            SceneGraphApi.setHeavymaticPlacementResolver(id -> pid.equals(id)
                    ? new SceneGraphApi.PlacementSpecData(specJson, true, Map.of("visible_dig", true, "hidden_safe", false))
                    : null);

            SceneGraphApi.ResolvedBundle bundle = SceneGraphApi.resolve(scene, null, null, null, List.of(proj.id()));
            assertEquals(1, bundle.heavymatics().size());
            assertEquals("visible_dig", bundle.heavymatics().get(0).regionName());
            assertArrayEquals(new int[]{10, 64, 20, 12, 66, 22}, bundle.heavymatics().get(0).worldBoxes().get(0));
            assertTrue(bundle.warnings().isEmpty());

            SceneGraphApi.setHeavymaticPlacementResolver(id -> pid.equals(id)
                    ? new SceneGraphApi.PlacementSpecData(specJson, false, Map.of())
                    : null);
            SceneGraphApi.ResolvedBundle disabledBundle = SceneGraphApi.resolve(scene, null, null, null, List.of(proj.id()));
            assertTrue(disabledBundle.heavymatics().isEmpty());
        } finally {
            SceneGraphApi.setHeavymaticPlacementResolver(null);
        }
    }
}
