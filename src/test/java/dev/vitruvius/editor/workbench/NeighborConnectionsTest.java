package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.workbench.AssemblyGraph.Op;
import dev.vitruvius.editor.workbench.GraphEvaluator.Cell;
import dev.vitruvius.editor.workbench.GraphEvaluator.Geometry;
import dev.vitruvius.schematic.Schematic;
import dev.vitruvius.schematic.SchematicIo;
import dev.vitruvius.shape.mc.BlockParsing;
import net.minecraft.SharedConstants;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.StairsShape;
import net.minecraft.world.level.block.state.properties.WallSide;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class NeighborConnectionsTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static BlockState parse(String state) {
        BlockState parsed = BlockParsing.parse(state);
        assertNotNull(parsed, "Failed to parse block state: " + state);
        return parsed;
    }

    private static AssemblyIo.Lasm pythonWallAndBarsAssembly(String name) {
        var graph = new AssemblyGraph();
        var py = graph.add(Op.PYTHON, "EmitWallsAndBars");
        py.code = """
                for x in range(3):
                    geo.set(x, 0, 0, "minecraft:stone_brick_wall")
                    geo.set(x, 0, 2, "minecraft:iron_bars")
                """;
        graph.output = graph.add(Op.OUTPUT, "Output").wire("geometry", py).id;
        var lasm = new AssemblyIo.Lasm(name);
        lasm.graph = graph;
        return lasm;
    }

    @Test
    void pythonNodeWallAndBarsConnectInSceneOutputSchematic(@TempDir Path tmp) throws Exception {
        Path lasmFile = tmp.resolve("wall_bars.lasm");
        var lasm = pythonWallAndBarsAssembly("WallBars");

        Schematic schematic = SceneOutput.evaluateToSchematic(lasmFile, lasm, Map.of());
        assertNotNull(schematic);

        // Verify stone_brick_wall run along X at z=0
        BlockState wallStart = parse(schematic.blockAt(0, 0, 0));
        BlockState wallMid = parse(schematic.blockAt(1, 0, 0));
        BlockState wallEnd = parse(schematic.blockAt(2, 0, 0));
        assertEquals(WallSide.NONE, wallStart.getValue(WallBlock.WEST));
        assertEquals(WallSide.LOW, wallStart.getValue(WallBlock.EAST));
        assertTrue(wallStart.getValue(WallBlock.UP));
        assertEquals(WallSide.LOW, wallMid.getValue(WallBlock.WEST));
        assertEquals(WallSide.LOW, wallMid.getValue(WallBlock.EAST));
        assertFalse(wallMid.getValue(WallBlock.UP));
        assertEquals(WallSide.LOW, wallEnd.getValue(WallBlock.WEST));
        assertEquals(WallSide.NONE, wallEnd.getValue(WallBlock.EAST));
        assertTrue(wallEnd.getValue(WallBlock.UP));

        // Verify iron_bars run along X at z=2
        BlockState barsStart = parse(schematic.blockAt(0, 0, 2));
        BlockState barsMid = parse(schematic.blockAt(1, 0, 2));
        BlockState barsEnd = parse(schematic.blockAt(2, 0, 2));
        assertFalse(barsStart.getValue(CrossCollisionBlock.WEST));
        assertTrue(barsStart.getValue(CrossCollisionBlock.EAST));
        assertTrue(barsMid.getValue(CrossCollisionBlock.WEST));
        assertTrue(barsMid.getValue(CrossCollisionBlock.EAST));
        assertTrue(barsEnd.getValue(CrossCollisionBlock.WEST));
        assertFalse(barsEnd.getValue(CrossCollisionBlock.EAST));
    }

    @Test
    void pythonNodeWallAndBarsConnectInExportedLitematic(@TempDir Path tmp) throws Exception {
        Path lasmFile = tmp.resolve("export_wall_bars.lasm");
        var lasm = pythonWallAndBarsAssembly("ExportWallBars");

        var eval = SceneOutput.evaluate(lasmFile, tmp, lasm, Map.of());
        assertEquals(1, eval.parts().size());
        String relFile = ((dev.vitruvius.editor.core.ObjectNode) eval.parts().getFirst()).file();
        Path litematicFile = tmp.resolve(relFile);
        assertTrue(Files.isRegularFile(litematicFile), "Expected exported .litematic at " + litematicFile);

        Schematic loaded = SchematicIo.read(litematicFile);
        BlockState wallMid = parse(loaded.blockAt(1, 0, 0));
        assertEquals(WallSide.LOW, wallMid.getValue(WallBlock.WEST));
        assertEquals(WallSide.LOW, wallMid.getValue(WallBlock.EAST));
        assertFalse(wallMid.getValue(WallBlock.UP));

        BlockState barsMid = parse(loaded.blockAt(1, 0, 2));
        assertTrue(barsMid.getValue(CrossCollisionBlock.WEST));
        assertTrue(barsMid.getValue(CrossCollisionBlock.EAST));
    }

    @Test
    void optOutDisablesAutoConnection(@TempDir Path tmp) throws Exception {
        Path lasmFile = tmp.resolve("opt_out.lasm");
        var lasm = pythonWallAndBarsAssembly("OptOut");

        Schematic schematic = SceneOutput.evaluateToSchematic(lasmFile, lasm, Map.of(), false);
        assertNotNull(schematic);
        BlockState wallMid = parse(schematic.blockAt(1, 0, 0));
        assertEquals(WallSide.NONE, wallMid.getValue(WallBlock.WEST));
        assertEquals(WallSide.NONE, wallMid.getValue(WallBlock.EAST));
        assertTrue(wallMid.getValue(WallBlock.UP));

        BlockState barsMid = parse(schematic.blockAt(1, 0, 2));
        assertFalse(barsMid.getValue(CrossCollisionBlock.WEST));
        assertFalse(barsMid.getValue(CrossCollisionBlock.EAST));

        EvaluationOptions noConnect = EvaluationOptions.defaults().withConnectNeighbors(false).withWriteDisk(false);
        try (var files = new SceneOutput.OutputFiles()) {
            var detailed = SceneOutput.evaluateDetailed(lasmFile, tmp, lasm, Map.of(), null, "", files, noConnect);
            Schematic inMem = detailed.componentSchematics().get("");
            assertNotNull(inMem);
            assertEquals(WallSide.NONE, parse(inMem.blockAt(1, 0, 0)).getValue(WallBlock.EAST));
            assertFalse(parse(inMem.blockAt(1, 0, 2)).getValue(CrossCollisionBlock.EAST));
        }
    }

    @Test
    void preservesExplicitlyAuthoredNonDefaultStatesAndHandlesImmutableGeometry() {
        Geometry geo = new Geometry();
        // Middle wall has explicit tall/low/up=false override
        geo.put(new Vec3i(0, 0, 0), new Cell("minecraft:stone_brick_wall", null));
        geo.put(new Vec3i(1, 0, 0), new Cell("minecraft:stone_brick_wall[east=tall,west=none,up=false]", null));
        geo.put(new Vec3i(2, 0, 0), new Cell("minecraft:stone_brick_wall", null));
        // Middle bars has explicit north=true override
        geo.put(new Vec3i(0, 0, 2), new Cell("minecraft:iron_bars", null));
        geo.put(new Vec3i(1, 0, 2), new Cell("minecraft:iron_bars[north=true]", null));
        geo.put(new Vec3i(2, 0, 2), new Cell("minecraft:iron_bars", null));
        geo.freeze();

        Geometry connected = NeighborConnections.connected(geo, true, false);
        assertNotSame(geo, connected);

        // Bare neighbors still auto-connect
        assertEquals(WallSide.LOW, parse(connected.blocks.get(new Vec3i(0, 0, 0)).state()).getValue(WallBlock.EAST));
        assertTrue(parse(connected.blocks.get(new Vec3i(0, 0, 2)).state()).getValue(CrossCollisionBlock.EAST));

        // Explicit states are preserved
        BlockState explicitWall = parse(connected.blocks.get(new Vec3i(1, 0, 0)).state());
        assertEquals(WallSide.TALL, explicitWall.getValue(WallBlock.EAST));
        assertEquals(WallSide.NONE, explicitWall.getValue(WallBlock.WEST));
        assertFalse(explicitWall.getValue(WallBlock.UP));

        BlockState explicitBars = parse(connected.blocks.get(new Vec3i(1, 0, 2)).state());
        assertTrue(explicitBars.getValue(CrossCollisionBlock.NORTH));
        assertFalse(explicitBars.getValue(CrossCollisionBlock.EAST));
        assertFalse(explicitBars.getValue(CrossCollisionBlock.WEST));

        // Original frozen geometry remained untouched
        assertEquals(WallSide.NONE, parse(geo.blocks.get(new Vec3i(0, 0, 0)).state()).getValue(WallBlock.EAST));
    }

    @Test
    void computesOptionalStairCornerShapesAndPreservesExplicitShapes() {
        Geometry geo = new Geometry();
        // Corner stair facing north with an east-facing stair in front (north) -> OUTER_RIGHT
        geo.put(new Vec3i(0, 0, 0), new Cell("minecraft:oak_stairs[facing=north,half=bottom]", null));
        geo.put(new Vec3i(0, 0, -1), new Cell("minecraft:oak_stairs[facing=east,half=bottom]", null));

        // Explicit non-straight stair should be preserved when preserveExplicit=true
        geo.put(new Vec3i(5, 0, 0), new Cell("minecraft:oak_stairs[facing=north,half=bottom,shape=inner_left]", null));
        geo.put(new Vec3i(5, 0, -1), new Cell("minecraft:oak_stairs[facing=east,half=bottom]", null));

        // By default connectStairs is false
        NeighborConnections.connect(geo, true, false);
        assertEquals(StairsShape.STRAIGHT, parse(geo.blocks.get(new Vec3i(0, 0, 0)).state()).getValue(StairBlock.SHAPE));

        // With connectStairs=true, bare corner stair gets OUTER_RIGHT while explicit stays INNER_LEFT
        NeighborConnections.connect(geo, true, true);
        BlockState corner = parse(geo.blocks.get(new Vec3i(0, 0, 0)).state());
        assertEquals(Direction.NORTH, corner.getValue(StairBlock.FACING));
        assertEquals(Half.BOTTOM, corner.getValue(StairBlock.HALF));
        assertEquals(StairsShape.OUTER_RIGHT, corner.getValue(StairBlock.SHAPE));
        assertEquals(StairsShape.INNER_LEFT, parse(geo.blocks.get(new Vec3i(5, 0, 0)).state()).getValue(StairBlock.SHAPE));
    }

    @Test
    void connectsFenceRuns() {
        Geometry geo = new Geometry();
        geo.put(new Vec3i(0, 0, 0), new Cell("minecraft:oak_fence", null));
        geo.put(new Vec3i(1, 0, 0), new Cell("minecraft:oak_fence", null));
        NeighborConnections.connect(geo);
        assertTrue(parse(geo.blocks.get(new Vec3i(0, 0, 0)).state()).getValue(CrossCollisionBlock.EAST));
        assertTrue(parse(geo.blocks.get(new Vec3i(1, 0, 0)).state()).getValue(CrossCollisionBlock.WEST));
    }
}
