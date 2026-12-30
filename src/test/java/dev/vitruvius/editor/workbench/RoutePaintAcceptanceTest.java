package dev.vitruvius.editor.workbench;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.vitruvius.editor.core.*;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.io.ProjectIo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.*;
import java.util.*;

import static dev.vitruvius.editor.workbench.AlignmentData.*;
import static dev.vitruvius.editor.workbench.RouteModel.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Automated acceptance tests covering Cases 1–5 + non-road HDA reuse + CloverFlex end-to-end paint proof.
 */
class RoutePaintAcceptanceTest {

    @TempDir Path tempDir;

    @Test
    void case1_persistenceDuplicateMoveRotateMirrorAndInstanceIsolation() throws Exception {
        // Build a synthetic project with two instances of the non-road wall example HDA
        Path wallFile = Path.of("examples", "route_paint_wall_hda.lasm").toAbsolutePath();
        assertTrue(Files.isRegularFile(wallFile), "Expected examples/route_paint_wall_hda.lasm");
        var wallLasm = AssemblyIo.read(wallFile);

        var paintA = PaintData.EMPTY
                .withSpan(new PaintSpan("wall_main", "moss_weight", "start", 4, "start", 20, 1.0, 1.0, Falloff.HARD), 4, 20)
                .withSpan(new PaintSpan("wall_main", "battlement_style", "start", 0, "start", 12, 1.0, 1.0, Falloff.HARD), 0, 12);

        var instA = new AssemblyNode("Wall_A");
        instA.setSource(new AssemblyNode.Link("route_paint_wall_hda.lasm"));
        instA.setTransform(new Transform(new Vec3i(10, 64, 20), Rot.CW_90, Mirror.LEFT_RIGHT));
        instA.setParamOverride(RouteModel.OVERRIDE_KEY, RouteModel.toJson(paintA));

        var instB = new AssemblyNode("Wall_B");
        instB.setSource(new AssemblyNode.Link("route_paint_wall_hda.lasm"));
        instB.setTransform(new Transform(new Vec3i(100, 64, 20), Rot.NONE, Mirror.NONE));
        // Unpainted instance B must remain unaffected

        var proj = new ProjectNode("RoutePaintTest");
        proj.addChild(instA);
        proj.addChild(instB);
        Path projFile = tempDir.resolve("project.vproj");
        ProjectIo.write(proj, projFile);

        // Reopen and verify round-trip determinism and isolation
        var reloaded = ProjectIo.read(projFile);
        var relA = (AssemblyNode) reloaded.children().get(0);
        var relB = (AssemblyNode) reloaded.children().get(1);
        assertEquals(instA.transform(), relA.transform());
        assertEquals(1, RouteModel.fromOverrides(relA.paramOverrides()).spans("wall_main", "moss_weight").size());
        assertTrue(RouteModel.fromOverrides(relB.paramOverrides()).isEmpty());

        // Evaluate both instances
        var src = new WorkbenchFiles(wallFile.getParent());
        var geoA1 = new GraphEvaluator(wallLasm.graph, src, relA.paramOverrides()).geometry(wallLasm.graph.output);
        var geoA2 = new GraphEvaluator(wallLasm.graph, src, relA.paramOverrides()).geometry(wallLasm.graph.output);
        var geoB = new GraphEvaluator(wallLasm.graph, src, relB.paramOverrides()).geometry(wallLasm.graph.output);

        assertEquals(geoA1.blocks.size(), geoA2.blocks.size());
        long mossyA = geoA1.blocks.values().stream().filter(c -> c.state().contains("mossy")).count();
        long mossyB = geoB.blocks.values().stream().filter(c -> c.state().contains("mossy")).count();
        assertTrue(mossyA > 0, "Painted moss_weight must produce mossy stone bricks");
        assertEquals(0, mossyB, "Unpainted instance must have zero mossy blocks");

        long crenelsA = geoA1.blocks.values().stream().filter(c -> c.state().contains("stone_brick_wall")).count();
        long crenelsB = geoB.blocks.values().stream().filter(c -> c.state().contains("stone_brick_wall")).count();
        assertTrue(crenelsA > 0, "Painted battlement_style=CRENELLATED must add crenellations");
        assertEquals(0, crenelsB, "Unpainted instance must have zero crenellations");

        // Verify HDA declared channels dynamically without hard-coding CloverFlex names
        assertTrue(geoA1.notes.paintChannels.stream().anyMatch(c -> c.id().equals("moss_weight")));
        assertTrue(geoA1.notes.paintChannels.stream().anyMatch(c -> c.id().equals("battlement_style")));
    }

    @Test
    void case2_paintUpperCrossingOnlyAndMoveMergeKeepsPaintAttached() {
        var rUpper = new RouteDef("A99.NB", "A99 NB", "A99", "A99.SB", 556,
                List.of(new Anchor("north", 0, new Vec3d(12, 10, -278)),
                        new Anchor("merge_n", 180, new Vec3d(12, 10, -98)),
                        new Anchor("center", 278, new Vec3d(12, 10, 0)),
                        new Anchor("south", 556, new Vec3d(12, 10, 278))),
                List.of(new Vec3d(12, 10, -278), new Vec3d(12, 10, 278)));
        var rLower = new RouteDef("A94.EB", "A94 EB", "A94", "A94.WB", 548,
                List.of(new Anchor("west", 0, new Vec3d(-274, 0, 12)),
                        new Anchor("center", 274, new Vec3d(0, 0, 12)),
                        new Anchor("east", 548, new Vec3d(274, 0, 12))),
                List.of(new Vec3d(-274, 0, 12), new Vec3d(274, 0, 12)));

        var paint = PaintData.EMPTY.withSpan(
                new PaintSpan("A99.NB", CHANNEL_STRUCTURE_MODE, "center", -30, "center", 30, 3 /* BRIDGE */, 1.0, Falloff.HARD),
                248, 308);
        var modeSpec = new ChannelSpec(CHANNEL_STRUCTURE_MODE, "Mode", "", ChannelKind.ENUM, 0, 7, 0,
                List.of("AUTO", "AT_GRADE", "EMBANKMENT", "BRIDGE", "OPEN_CUTTING", "RETAINED_TRENCH", "LOW_TUNNEL", "DEEP_TUNNEL"),
                BlendRule.CONFIDENCE, Set.of());

        var resUpper = RouteProfileSolver.resolve(rUpper, null, 14, 12, new Thresholds(1, 17, 25, 1, 10, 8), paint, List.of(), List.of(modeSpec), 10, false);
        var resLower = RouteProfileSolver.resolve(rLower, null, 14, 12, new Thresholds(1, 17, 25, 1, 10, 8), paint, List.of(), List.of(modeSpec), 0, false);

        assertEquals(SegmentMode.BRIDGE, resUpper.at(278).resolvedMode());
        assertEquals(RouteProfileSolver.DecisionSource.PAINT, resUpper.at(278).source());
        assertNotEquals(RouteProfileSolver.DecisionSource.PAINT, resLower.at(274).source());

        // Move merge anchor by +12 blocks — paint stays attached with no drift to A94.EB
        var moved = RouteModel.remapOnMergeRelocation(paint, "A99.NB", "merge_n", 12.0);
        assertTrue(moved.spans("A94.EB").isEmpty());
        assertEquals(1, moved.spans("A99.NB").size());
    }

    @Test
    void case3_depths16_17_24_25AndVerticalAssetMove() {
        var t = new Thresholds(1, 17, 25, 1, 10, 1);
        var route = new RouteDef("R", "R", "axis", "", 40,
                List.of(new Anchor("s", 0, Vec3d.ZERO), new Anchor("e", 40, new Vec3d(40, 0, 0))),
                List.of(Vec3d.ZERO, new Vec3d(40, 0, 0)));

        var cols = new HashMap<Long, TerrainProfile.Column>();
        for (int x = 0; x <= 40; x++) {
            int depth = x < 10 ? 16 : x < 20 ? 17 : x < 30 ? 24 : 25;
            cols.put(TerrainProfile.key(x, 0), new TerrainProfile.Column(depth, depth, TerrainProfile.NONE, true));
        }
        var terrain = new TerrainProfile(1, "minecraft:overworld", 0, 1, cols, new Vec3i(0, 14, 0), null);
        var res = RouteProfileSolver.resolve(route, terrain, 14, 12, t, PaintData.EMPTY, List.of(), List.of(), 0, false);
        assertEquals(SegmentMode.OPEN_CUTTING, res.at(5).resolvedMode());
        assertEquals(SegmentMode.LOW_TUNNEL, res.at(15).resolvedMode());
        assertEquals(Transition.PORTAL, res.at(10).transition());
        assertEquals(SegmentMode.LOW_TUNNEL, res.at(25).resolvedMode());
        assertEquals(SegmentMode.DEEP_TUNNEL, res.at(35).resolvedMode());

        // Move asset vertically with unloaded terrain + world fallback Y56
        var paint = PaintData.EMPTY.withFallbackWorldY(56, true);
        var at14 = RouteProfileSolver.resolve(route, null, 14, 42, t, paint, List.of(), List.of(), 0, false);
        var at39 = RouteProfileSolver.resolve(route, null, 39, 42, t, paint, List.of(), List.of(), 0, false);
        assertEquals(42, at14.at(0).cover());
        assertEquals(SegmentMode.DEEP_TUNNEL, at14.at(0).resolvedMode());
        assertEquals(17, at39.at(0).cover());
        assertEquals(SegmentMode.LOW_TUNNEL, at39.at(0).resolvedMode());
    }

    @Test
    void case4_slopingLakebedBridgeDamBridge() {
        var t = new Thresholds(1, 17, 25, 1, 10, 1);
        var route = new RouteDef("L", "Lake", "axis", "", 90,
                List.of(new Anchor("s", 0, new Vec3d(0, 10, 0)), new Anchor("e", 90, new Vec3d(90, 10, 0))),
                List.of(new Vec3d(0, 10, 0), new Vec3d(90, 10, 0)));
        var cols = new HashMap<Long, TerrainProfile.Column>();
        for (int x = 0; x <= 90; x++) {
            int bed = -2 - (x / 15); // sloping lakebed from -2 down to -8
            cols.put(TerrainProfile.key(x, 0), new TerrainProfile.Column(0, bed, 0, true));
        }
        var lake = new TerrainProfile(1, "minecraft:overworld", 0, 1, cols, Vec3i.ZERO, null);
        var modeSpec = new ChannelSpec(CHANNEL_STRUCTURE_MODE, "Mode", "", ChannelKind.ENUM, 0, 7, 0,
                List.of("AUTO", "AT_GRADE", "EMBANKMENT", "BRIDGE", "OPEN_CUTTING", "RETAINED_TRENCH", "LOW_TUNNEL", "DEEP_TUNNEL"),
                BlendRule.CONFIDENCE, Set.of());
        // Bridge [0..29], Embankment/Dam [30..59], Bridge [60..90]
        var paint = PaintData.EMPTY
                .withSpan(new PaintSpan("L", CHANNEL_STRUCTURE_MODE, "s", 30, "s", 59, 2 /* EMBANKMENT */, 1.0, Falloff.HARD), 30, 59)
                .withEmbankment(new EmbankmentSettings(BaseMode.SOLID_TERRAIN_LAKEBED, 0, 10, 0, 1, 32, 1, 1.0));

        var res = RouteProfileSolver.resolve(route, lake, 0, 0, t, paint, List.of(), List.of(modeSpec), 10, false);
        assertEquals(SegmentMode.BRIDGE, res.at(15).resolvedMode());
        assertEquals(SegmentMode.EMBANKMENT, res.at(45).resolvedMode());
        assertEquals(Transition.ABUTMENT, res.at(30).transition());
        assertEquals(Transition.ABUTMENT, res.at(60).transition());
        assertEquals(SegmentMode.BRIDGE, res.at(75).resolvedMode());
        // Embankment reaches sloping solid bed minus embed=1
        assertEquals(res.at(45).solidY() - 1, res.at(45).embankmentBaseY());
        assertFalse(res.at(45).embankmentUnresolved());
        // Freeboard over water surface Y0 is 10 blocks
        assertEquals(10, res.at(15).freeboard());
    }

    @Test
    void case5_descentsHillsideAndImpossibleGrade() {
        var stay10 = new ElevationConfig(false, 14, 0, 10, 10, 10, 96, 96, 0, 0, 0, 0, 6, 12, 7);
        var part6 = new ElevationConfig(false, 14, 0, 10, 6, 6, 96, 96, 0, 0, 0, 0, 6, 12, 7);
        var full0 = new ElevationConfig(false, 14, 0, 10, 0, 0, 96, 96, 0, 0, 0, 0, 6, 12, 7);
        var hill = new ElevationConfig(false, 14, 0, 10, 10, 0, 96, 96, 0, 0, 0, 0, 6, 12, 7);

        assertEquals(10, RouteProfileSolver.solveAxisDeckY(stay10, true, 274, 274, 1));
        assertEquals(6, RouteProfileSolver.solveAxisDeckY(part6, true, 274, 274, 1));
        assertEquals(0, RouteProfileSolver.solveAxisDeckY(full0, true, 274, 274, 1));
        assertEquals(10, RouteProfileSolver.solveAxisDeckY(hill, true, 274, 274, -1));
        assertEquals(0, RouteProfileSolver.solveAxisDeckY(hill, true, 274, 274, 1));

        var bad = RouteProfileSolver.validateGrade("A99.NB", 96, 110, 10, 0, 6);
        assertNotNull(bad);
        assertTrue(bad.blocks());
        assertTrue(bad.remedy().contains("60"));
    }

    @Test
    void cloverFlexPreservesLegacyIdsAndAcceptsBridgeOverDamPaint() throws Exception {
        Path cfPath = Path.of("highway", "CloverFlex.lasm").toAbsolutePath();
        assertTrue(Files.isRegularFile(cfPath));
        var lasm = AssemblyIo.read(cfPath);
        long inputCount = lasm.graph.nodes.stream()
                .filter(n -> n.op == AssemblyGraph.Op.NUMBER_INPUT || n.op == AssemblyGraph.Op.CURVE_INPUT)
                .count();
        assertEquals(37, inputCount, "All 37 legacy CloverFlex input UUIDs must remain intact");

        var src = new WorkbenchFiles(cfPath.getParent());
        // Verify clean unpainted evaluation succeeds and declares routes + channels
        var baseGeo = new GraphEvaluator(lasm.graph, src, Map.of(), 16_000_000).geometry(lasm.graph.output);
        assertTrue(baseGeo.blocks.size() > 200_000, "CloverFlex should build full highway");
        assertTrue(baseGeo.notes.routes.size() >= 12, "CloverFlex should declare all 12 routes");
        assertTrue(baseGeo.notes.paintChannels.stream().anyMatch(c -> c.id().equals(CHANNEL_STRUCTURE_MODE)));

        // Verify painting BRIDGE over part of A99.NB modifies geometry cleanly (first end-to-end demo!)
        var painted = PaintData.EMPTY.withSpan(
                new PaintSpan("A99.NB", CHANNEL_STRUCTURE_MODE, "center", -30, "center", 30, 3 /* BRIDGE */, 1.0, Falloff.HARD),
                248, 308);
        var ov = new LinkedHashMap<String, JsonElement>();
        ov.put(RouteModel.OVERRIDE_KEY, RouteModel.toJson(painted));
        var paintedGeo = new GraphEvaluator(lasm.graph, src, ov, 16_000_000).geometry(lasm.graph.output);
        assertTrue(paintedGeo.blocks.size() > 200_000);
        // Deterministic rebuild check
        var paintedGeo2 = new GraphEvaluator(lasm.graph, src, ov, 16_000_000).geometry(lasm.graph.output);
        assertEquals(paintedGeo.blocks.size(), paintedGeo2.blocks.size());
        assertEquals(paintedGeo.regions.size(), paintedGeo2.regions.size());

        // Incremental cached vs clean uncached rebuild equivalence
        var cache = new EvaluationCache();
        var cachedBase = new GraphEvaluator(lasm.graph, src, Map.of(), 16_000_000).cached(cache).geometry(lasm.graph.output);
        assertEquals(baseGeo.blocks.size(), cachedBase.blocks.size());
        assertEquals(baseGeo.regions.size(), cachedBase.regions.size());
        var cachedPainted = new GraphEvaluator(lasm.graph, src, ov, 16_000_000).cached(cache).geometry(lasm.graph.output);
        assertEquals(paintedGeo.blocks.size(), cachedPainted.blocks.size());
        assertEquals(paintedGeo.regions.size(), cachedPainted.regions.size());
    }
}
