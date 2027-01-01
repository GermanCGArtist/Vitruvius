package dev.vitruvius.editor.world;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.workbench.AssemblyGraph;
import dev.vitruvius.editor.workbench.AssemblyGraph.Op;
import dev.vitruvius.editor.workbench.Curve;
import dev.vitruvius.editor.workbench.Curve.BranchData;
import dev.vitruvius.editor.workbench.Curve.HandleData;
import dev.vitruvius.editor.workbench.Curve.HandleType;
import dev.vitruvius.editor.workbench.Curve.OverrideData;
import dev.vitruvius.editor.workbench.RouteModel;
import dev.vitruvius.editor.workbench.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AssetUpdatePreservationTest {
    private static AssemblyIo.Lasm makeAsset(String name, String curveId, String numId, String blockId) {
        AssemblyGraph g = new AssemblyGraph();
        var c = g.add(Op.CURVE_INPUT, "Road_Curve");
        c.id = curveId;
        var n = g.add(Op.NUMBER_INPUT, "Lanes_Per_Direction");
        n.id = numId;
        var b = g.add(Op.BLOCK_STATE_INPUT, "Surface_Block");
        b.id = blockId;
        var out = g.add(Op.OUTPUT, "Assembly Output");
        g.output = out.id;
        var lasm = new AssemblyIo.Lasm(name);
        lasm.graph = g;
        return lasm;
    }

    @Test void preservesOverridesWhenUuidsMatch() {
        var prev = makeAsset("SimpleRoad", "curve-1", "lanes-1", "blk-1");
        var next = makeAsset("SimpleRoad", "curve-1", "lanes-1", "blk-1");

        var curveJson = Curve.toOverrideJson(new OverrideData(
                List.of(new Vec3d(0, 0, 0), new Vec3d(20, 0, 0)), false, false, null, null,
                List.of(0.0, 5.0),
                List.of(HandleData.VECTOR, new HandleData(HandleType.AUTO, Vec3d.ZERO, Vec3d.ZERO)),
                List.of(new BranchData(List.of(new Vec3d(0, 0, 0), new Vec3d(20, 0, 0)), false, false),
                        new BranchData(List.of(new Vec3d(10, 0, 0), new Vec3d(10, 0, 15)), false, false))
        ));
        Map<String, JsonElement> existing = new LinkedHashMap<>();
        existing.put("curve-1", curveJson);
        existing.put("lanes-1", new JsonPrimitive(2));
        existing.put("blk-1", new JsonPrimitive("minecraft:deepslate"));
        existing.put(RouteModel.OVERRIDE_KEY, new JsonPrimitive("{\"painted\":true}"));

        var migrated = EditorSession.migrateOverrides(prev, next, existing);
        assertEquals(curveJson, migrated.get("curve-1"));
        assertEquals(2, migrated.get("lanes-1").getAsInt());
        assertEquals("minecraft:deepslate", migrated.get("blk-1").getAsString());
        assertTrue(migrated.containsKey(RouteModel.OVERRIDE_KEY));
    }

    @Test void migratesOverridesByNameAndOpWhenUuidsChange() {
        var prev = makeAsset("SimpleRoad", "old-curve-uuid", "old-lanes-uuid", "old-blk-uuid");
        var next = makeAsset("SimpleRoad", "new-curve-uuid", "new-lanes-uuid", "new-blk-uuid");

        var curveJson = Curve.toOverrideJson(new OverrideData(
                List.of(new Vec3d(0, 0, 0), new Vec3d(30, 4, 0), new Vec3d(30, 4, 30)), false, false, null, null,
                List.of(0.0, 8.0, 0.0), List.of(), List.of()
        ));
        Map<String, JsonElement> existing = new LinkedHashMap<>();
        existing.put("old-curve-uuid", curveJson);
        existing.put("old-lanes-uuid", new JsonPrimitive(2));
        existing.put("old-blk-uuid", new JsonPrimitive("minecraft:gray_concrete"));
        existing.put(RouteModel.OVERRIDE_KEY, new JsonPrimitive("{\"bridge\":true}"));

        var migrated = EditorSession.migrateOverrides(prev, next, existing);
        assertFalse(migrated.containsKey("old-curve-uuid"));
        assertEquals(curveJson, migrated.get("new-curve-uuid"));
        assertEquals(2, migrated.get("new-lanes-uuid").getAsInt());
        assertEquals("minecraft:gray_concrete", migrated.get("new-blk-uuid").getAsString());
        assertEquals("{\"bridge\":true}", migrated.get(RouteModel.OVERRIDE_KEY).getAsString());
    }
}
