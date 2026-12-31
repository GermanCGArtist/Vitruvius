package dev.vitruvius.scene;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import dev.vitruvius.editor.core.*;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.workbench.AssemblyGraph;
import dev.vitruvius.editor.workbench.SceneOutput;
import dev.vitruvius.schematic.BlockPaletteGrid;
import dev.vitruvius.schematic.Schematic;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

final class LiveSceneTest {
    @BeforeAll static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test void batchPublishesOnlyFinalComponentAndOwnerState() {
        var scene = new LiveScene();
        var owner = UUID.randomUUID();
        int[] notifications = {0};
        scene.addChangeListener(() -> notifications[0]++);
        scene.batchUpdates(() -> {
            scene.putPlacement(new LivePlacement("road","road",null,cube("minecraft:stone",2,1,1),
                    Transform.IDENTITY,true,true,2,null,List.of(),Set.of()));
            scene.component("road",true);
            scene.putPlacement(new LivePlacement("stripe","stripe",null,cube("minecraft:white_concrete",1,1,1),
                    Transform.IDENTITY,true,true,3,null,List.of(),Set.of()));
            // Move the stripe from behind the road to the front. Nonpositive orders tie by UUID.
            scene.updatePlacementRules("stripe",1,owner,List.of());
            scene.component("stripe",true);
        });
        assertEquals(1,notifications[0]);
        assertEquals("minecraft:white_concrete",scene.blockStateAt(0,0,0));
        assertEquals("minecraft:stone",scene.blockStateAt(1,0,0));
        assertTrue(scene.ownerIdsInSection(0,0,0).contains(owner));
        scene.component("road",false);
        assertTrue(BlockPaletteGrid.isAir(scene.blockStateAt(1,0,0)));
        assertEquals("minecraft:white_concrete",scene.blockStateAt(0,0,0));
    }

    @Test void emphasisOnlyDirtiesChangedOwnersInBatches() {
        var scene = new LiveScene();
        var road = new LivePlacement("road","road",null,cube("minecraft:stone",320,1,1),
                Transform.IDENTITY,true,true,0,null,List.of(),Set.of());
        var sign = new LivePlacement("sign","sign",null,cube("minecraft:stone",1,1,1),
                Transform.IDENTITY.withPos(new Vec3i(-1,0,0)),true,true,0,null,List.of(),Set.of());
        scene.putPlacement(road);
        scene.putPlacement(sign);
        for (long key : scene.dirtySections()) scene.clearDirtySection(key);
        scene.emphasizeOwners(Set.of(sign.ownerId()));
        assertEquals(16,scene.dirtySections().size());
        scene.drainEmphasis();
        assertEquals(20,scene.dirtySections().size());
        assertTrue(scene.dimmedAt(319,0,0));
        assertFalse(scene.dimmedAt(-1,0,0));
    }

    @Test void componentVisibilityKeepsMeshAndFiltersQueries(){
        var scene=new LiveScene();
        scene.putPlacement(new LivePlacement("road","road",null,cube("minecraft:stone",2,1,1),
            Transform.IDENTITY,true,true,0,null,List.of(),Set.of()));
        scene.component("road",true);
        for(long key:List.copyOf(scene.dirtySections())) scene.clearDirtySection(key);
        scene.component("road",false);
        assertTrue(BlockPaletteGrid.isAir(scene.blockStateAt(0,0,0)));
        int[] count={0};
        scene.meshBlocks(0,0,0,"road",(x,y,z,b)->count[0]++);
        assertEquals(2,count[0]);
        scene.component("road",true);
        assertEquals("minecraft:stone",scene.blockStateAt(0,0,0));
        assertTrue(scene.dirtySections().isEmpty());
    }


    private static Schematic cube(String blockState, int sx, int sy, int sz) {
        BlockPaletteGrid.Builder b = BlockPaletteGrid.builder(sx, sy, sz);
        for (int y = 0; y < sy; y++) {
            for (int z = 0; z < sz; z++) {
                for (int x = 0; x < sx; x++) {
                    b.set(x, y, z, blockState);
                }
            }
        }
        return Schematic.singleRegion("Cube", "Test", b.build());
    }

    @Test
    void transformAndBlockStateRotation() {
        LiveScene scene = new LiveScene();
        BlockPaletteGrid.Builder b = BlockPaletteGrid.builder(2, 1, 1);
        b.set(0, 0, 0, "minecraft:oak_stairs[facing=north]");
        b.set(1, 0, 0, "minecraft:stone");
        Schematic sch = Schematic.singleRegion("Stair", "Test", b.build());

        scene.putPlacement(new LivePlacement(
                "p1", "p1", null, sch,
                new Transform(new Vec3i(10, 64, 10), Rot.CW_90, Mirror.NONE),
                true, true, 1, null, List.of(), Set.of()));

        // (0,0,0) rotated CW_90 -> (0,0,0) + (10,64,10) = (10,64,10)
        // (1,0,0) rotated CW_90 -> (0,0,1) + (10,64,10) = (10,64,11)
        assertEquals("minecraft:oak_stairs[facing=east]", scene.blockStateAt(10, 64, 10));
        assertEquals("minecraft:stone", scene.blockStateAt(10, 64, 11));
        assertFalse(scene.dirtySections().isEmpty());
        assertFalse(scene.populatedSections().isEmpty());
    }

    @Test
    void booleanDifferenceAndIntersect() {
        LiveScene scene = new LiveScene();
        Schematic base = cube("minecraft:stone", 4, 4, 4);
        Schematic cutter = cube("minecraft:glass", 2, 2, 2);

        scene.putPlacement(new LivePlacement(
                "base", "base", null, base,
                Transform.IDENTITY,
                true, true, 1, null,
                List.of(new LivePlacement.BooleanRule(BooleanModifier.Op.DIFFERENCE, List.of("cutter"))),
                Set.of()));
        // Cutter is disabled for rendering? No, cutter is a wire/hidden? Wait: if cutter is active at front=2,
        // base (front=1) loses (0..1,0..1,0..1) and cutter fills it unless cutter is also cut/checked.
        // Here cutter is placed at (1,1,1) with front=2; let's verify base is cut at (1,1,1) and we check base alone or intersect!
        scene.putPlacement(new LivePlacement(
                "cutter", "cutter", null, cutter,
                Transform.IDENTITY.withPos(new Vec3i(1, 1, 1)),
                true, true, 2, null, List.of(), Set.of()));

        // At (0,0,0): base is intact
        assertEquals("minecraft:stone", scene.blockStateAt(0, 0, 0));
        // At (1,1,1): base is cut by DIFFERENCE, so cutter (front=2) shows through instead of base
        assertEquals("minecraft:glass", scene.blockStateAt(1, 1, 1));

        // Now test INTERSECT: only keep base where cutter is solid
        scene.updatePlacementRules("base", 1, UUID.randomUUID(),
                List.of(new LivePlacement.BooleanRule(BooleanModifier.Op.INTERSECT, List.of("cutter"))));
        // At (0,0,0): outside cutter, so base is cut away -> air
        assertEquals(BlockPaletteGrid.AIR, scene.blockStateAt(0, 0, 0));
        // At (1,1,1): inside cutter, so base (front=1) is kept and wins over cutter (front=2)
        assertEquals("minecraft:stone", scene.blockStateAt(1, 1, 1));
    }

    @Test
    void frontOrderPriorityTrim() {
        LiveScene scene = new LiveScene();
        Schematic a = cube("minecraft:oak_planks", 2, 2, 2);
        Schematic b = cube("minecraft:brick", 2, 2, 2);

        scene.putPlacement(new LivePlacement(
                "a", "a", null, a, Transform.IDENTITY, true, true, 2, null, List.of(), Set.of()));
        scene.putPlacement(new LivePlacement(
                "b", "b", null, b, Transform.IDENTITY, true, true, 1, null, List.of(), Set.of()));

        // front=1 beats front=2
        assertEquals("minecraft:brick", scene.blockStateAt(0, 0, 0));

        // Move 'a' to front=1, 'b' to front=2
        scene.updatePlacementRules("a", 1, UUID.randomUUID(), List.of());
        scene.updatePlacementRules("b", 2, UUID.randomUUID(), List.of());
        assertEquals("minecraft:oak_planks", scene.blockStateAt(0, 0, 0));
    }

    @Test
    void hdaProceduralAssemblyEvaluatesInMemoryWithZeroDerivedFiles(@TempDir Path tmp) throws IOException {
        AssemblyGraph graph = new AssemblyGraph();
        AssemblyGraph.Node sizeIn = new AssemblyGraph.Node(AssemblyGraph.Op.VECTOR_INPUT, "Size");
        sizeIn.id = "size_in";
        sizeIn.vector = new dev.vitruvius.editor.workbench.Vec3d(2, 2, 2);

        AssemblyGraph.Node blockIn = new AssemblyGraph.Node(AssemblyGraph.Op.BLOCK_STATE_INPUT, "Material");
        blockIn.id = "block_in";
        blockIn.block = "minecraft:stone";

        AssemblyGraph.Node shape = new AssemblyGraph.Node(AssemblyGraph.Op.SHAPE, "Box");
        shape.id = "shape_1";
        shape.shape = dev.vitruvius.shape.ShapeType.values()[0];
        shape.inputs.put("size", "size_in");
        shape.inputs.put("block", "block_in");

        AssemblyGraph.Node outNode = new AssemblyGraph.Node(AssemblyGraph.Op.OUTPUT, "Output");
        outNode.id = "out_1";
        outNode.inputs.put("geometry", "shape_1");

        graph.nodes.add(sizeIn);
        graph.nodes.add(blockIn);
        graph.nodes.add(shape);
        graph.nodes.add(outNode);
        graph.output = "out_1";

        Path lasmFile = tmp.resolve("procedural.lasm");
        AssemblyIo.Lasm lasm = new AssemblyIo.Lasm("ProcBox");
        lasm.graph = graph;

        JsonArray sizeOverride = new JsonArray();
        sizeOverride.add(3);
        sizeOverride.add(2);
        sizeOverride.add(4);
        Map<String, JsonElement> overrides = Map.of(
                "size_in", sizeOverride,
                "block_in", new JsonPrimitive("minecraft:quartz_block"));

        Schematic evaluated = SceneOutput.evaluateToSchematic(lasmFile, lasm, overrides);
        assertNotNull(evaluated);
        assertEquals(3, evaluated.sizeX());
        assertEquals(2, evaluated.sizeY());
        assertEquals(4, evaluated.sizeZ());
        assertEquals("minecraft:quartz_block", evaluated.blockAt(0, 0, 0));

        // Verify zero derived/workbench files were created on disk
        assertFalse(Files.exists(tmp.resolve(".workbench")));
        assertFalse(Files.exists(tmp.resolve(".cache")));

        LiveScene scene = new LiveScene();
        scene.putPlacement(new LivePlacement(
                "hda-1", "ProcBox", null, evaluated, Transform.IDENTITY, true, true, 1, null, List.of(), Set.of()));
        assertEquals("minecraft:quartz_block", scene.blockStateAt(2, 1, 3));
    }

    @Test
    void ownerIdAtTracksExactVoxelOwnerInOverlappingSections() {
        LiveScene scene = new LiveScene();
        UUID frontOwner = new UUID(0, 1);
        UUID backOwner = new UUID(0, 2);

        // frontOwner has a block at (0,0,0) and air at (1,0,0) inside a 2x1x1 box.
        BlockPaletteGrid.Builder frontGrid = BlockPaletteGrid.builder(2, 1, 1);
        frontGrid.set(0, 0, 0, "minecraft:stone");
        Schematic frontSch = Schematic.singleRegion("Front", "Test", frontGrid.build());

        // backOwner fills both (0,0,0) and (1,0,0) with a higher (rear) front order.
        Schematic backSch = cube("minecraft:oak_planks", 2, 1, 1);

        scene.putPlacement(new LivePlacement("front", "front", null, frontSch,
                Transform.IDENTITY, true, true, 1, frontOwner, List.of(), Set.of()));
        scene.putPlacement(new LivePlacement("back", "back", null, backSch,
                Transform.IDENTITY, true, true, 2, backOwner, List.of(), Set.of()));

        assertEquals(frontOwner, scene.ownerIdAt(0, 0, 0));
        assertEquals(backOwner, scene.ownerIdAt(1, 0, 0));
        assertNull(scene.ownerIdAt(2, 0, 0));
    }
}
