package dev.vitruvius.editor.core;

import dev.vitruvius.editor.io.ProjectIo;
import dev.vitruvius.editor.workbench.GraphEvaluator;
import dev.vitruvius.editor.workbench.SceneOutput;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class ComponentGroupingModeTest {
    private static GraphEvaluator.Geometry stairsFixture() {
        GraphEvaluator.Geometry g = new GraphEvaluator.Geometry();
        Vec3i p1 = new Vec3i(0, 0, 0);
        Vec3i p2 = new Vec3i(1, 0, 0);
        Vec3i p3 = new Vec3i(2, 0, 0);
        g.put(p1, new GraphEvaluator.Cell("minecraft:stone_brick_stairs[facing=north,half=bottom]", null));
        g.put(p2, new GraphEvaluator.Cell("minecraft:stone_brick_stairs[facing=south,half=bottom]", null));
        g.put(p3, new GraphEvaluator.Cell("minecraft:basalt[axis=y]", null));
        // Authored hierarchy with overlapping membership + empty group
        g.groups.put("Stairs/main", new LinkedHashSet<>(List.of(p1, p2)));
        g.groups.put("LegacyFlat", new LinkedHashSet<>(List.of(p1, p3)));
        g.groups.put("Roadway/basalt", new LinkedHashSet<>(List.of(p3)));
        g.groups.put("Empty/group", new LinkedHashSet<>());
        return g;
    }

    @Test
    void authoredBlockIdAndFullStateGroupingPreserveAllBlocksWithoutDuplication() {
        var geo = stairsFixture();

        // AUTHORED: hierarchical wins over flat; empty group produces no duplicate or crash
        var authored = SceneOutput.assignGroups(geo, ComponentGroups.GroupingMode.AUTHORED);
        assertEquals(3, authored.size());
        assertEquals("Stairs/main", authored.get(new Vec3i(0, 0, 0)));
        assertEquals("Stairs/main", authored.get(new Vec3i(1, 0, 0)));
        assertEquals("Roadway/basalt", authored.get(new Vec3i(2, 0, 0)));

        // BLOCK_ID: groups both stairs orientations together under Blocks/stone_brick_stairs
        var byId = SceneOutput.assignGroups(geo, ComponentGroups.GroupingMode.BLOCK_ID);
        assertEquals("Blocks/stone_brick_stairs", byId.get(new Vec3i(0, 0, 0)));
        assertEquals("Blocks/stone_brick_stairs", byId.get(new Vec3i(1, 0, 0)));
        assertEquals("Blocks/basalt", byId.get(new Vec3i(2, 0, 0)));

        // FULL_STATE: separates facing=north and facing=south into distinct leaves
        var byState = SceneOutput.assignGroups(geo, ComponentGroups.GroupingMode.FULL_STATE);
        assertNotEquals(byState.get(new Vec3i(0, 0, 0)), byState.get(new Vec3i(1, 0, 0)));
        assertTrue(byState.get(new Vec3i(0, 0, 0)).contains("facing=north"));
        assertTrue(byState.get(new Vec3i(1, 0, 0)).contains("facing=south"));
        assertEquals(3, new HashSet<>(byState.values()).size());
    }

    @Test
    void groupingModePersistsAndVisibilitySurvivesRebuildWithMaterialTotals() throws Exception {
        ProjectNode proj = new ProjectNode("Test");
        AssemblyNode asm = new AssemblyNode("Asm");
        asm.setGroupingMode(ComponentGroups.GroupingMode.BLOCK_ID);
        asm.setComponentVisibility(new ComponentGroups.ComponentVisibility(Set.of("Blocks/basalt"), Set.of(), Set.of()));
        proj.addChild(asm);

        String json = ProjectIo.toJson(proj);
        ProjectNode reloaded = ProjectIo.fromJson(json);
        AssemblyNode rAsm = (AssemblyNode) reloaded.children().getFirst();
        assertEquals(ComponentGroups.GroupingMode.BLOCK_ID, rAsm.groupingMode());
        assertFalse(ComponentGroups.isVisible(rAsm, "Blocks/basalt"));
        assertTrue(ComponentGroups.isVisible(rAsm, "Blocks/stone_brick_stairs"));

        var totals = ComponentGroups.materialTotals(stairsFixture());
        assertEquals(2, totals.get("minecraft:stone_brick_stairs"));
        assertEquals(1, totals.get("minecraft:basalt"));
    }
}
