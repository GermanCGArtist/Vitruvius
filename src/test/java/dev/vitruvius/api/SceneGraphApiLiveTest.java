package dev.vitruvius.api;

import com.google.gson.JsonPrimitive;
import dev.vitruvius.editor.core.*;
import dev.vitruvius.scene.LiveBlockView;
import dev.vitruvius.scene.LivePlacement;
import dev.vitruvius.scene.LiveScene;
import dev.vitruvius.schematic.BlockPaletteGrid;
import dev.vitruvius.schematic.Schematic;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

final class SceneGraphApiLiveTest {

    private static AssemblyBounds.Env fixedEnv(Vec3i size) {
        return new AssemblyBounds.Env() {
            @Override
            public Vec3i size(ObjectNode o, Path base) {
                return size;
            }

            @Override
            public AssemblyBounds.Linked linked(AssemblyNode a, Path base) {
                return null;
            }
        };
    }

    @Test
    void queryLiveBlocksExposesEvaluatedBlocksAndCounts() {
        Scene scene = new Scene();
        ProjectNode proj = new ProjectNode("Proj");
        scene.openProject(proj);

        ObjectNode obj = new ObjectNode("Wall", "wall.litematic");
        obj.setTransform(Transform.IDENTITY.withPos(new Vec3i(5, 64, 5)));
        proj.addChild(obj);

        BlockPaletteGrid.Builder b = BlockPaletteGrid.builder(2, 2, 1);
        b.set(0, 0, 0, "minecraft:stone_bricks");
        b.set(1, 0, 0, "minecraft:stone_bricks");
        b.set(0, 1, 0, "minecraft:glass");
        Schematic sch = Schematic.singleRegion("Wall", "Test", b.build());

        LiveScene live = new LiveScene();
        live.putPlacement(new LivePlacement(
                obj.id().toString(), "Wall", null, sch,
                obj.transform(), true, true, 1, obj.id(), List.of(), Set.of()));

        LiveBlockView view = SceneGraphApi.queryLiveBlocks(live, scene, fixedEnv(new Vec3i(2, 2, 1)), List.of(obj.id()));

        assertEquals("minecraft:stone_bricks", view.blockStateAt(5, 64, 5));
        assertEquals("minecraft:glass", view.blockStateAt(5, 65, 5));
        assertEquals(BlockPaletteGrid.AIR, view.blockStateAt(6, 65, 5));

        Map<String, Integer> counts = view.blockCounts();
        assertEquals(2, counts.get("minecraft:stone_bricks"));
        assertEquals(1, counts.get("minecraft:glass"));
    }

    @Test
    void assemblyParamOverridesAffectFingerprint() {
        Scene scene = new Scene();
        ProjectNode proj = new ProjectNode("Proj");
        scene.openProject(proj);

        AssemblyNode asm = new AssemblyNode("Proc");
        asm.setSource(new AssemblyNode.Link("assemblies/proc.lasm"));
        proj.addChild(asm);

        AssemblyBounds.Env env = fixedEnv(new Vec3i(1, 1, 1));
        String fp1 = SceneGraphApi.fingerprint(scene, env, asm.id());

        asm.setParamOverride("width", new JsonPrimitive(12));
        String fp2 = SceneGraphApi.fingerprint(scene, env, asm.id());

        assertNotNull(fp1);
        assertNotNull(fp2);
        assertNotEquals(fp1, fp2);
    }
}
