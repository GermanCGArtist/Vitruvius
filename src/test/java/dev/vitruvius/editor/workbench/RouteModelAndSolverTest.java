package dev.vitruvius.editor.workbench;

import com.google.gson.JsonElement;
import dev.vitruvius.editor.core.Vec3i;
import org.junit.jupiter.api.Test;

import java.util.*;

import static dev.vitruvius.editor.workbench.AlignmentData.*;
import static dev.vitruvius.editor.workbench.RouteModel.*;
import static org.junit.jupiter.api.Assertions.*;

class RouteModelAndSolverTest {

    private static RouteDef straightRoute(String id, int length, double deckY) {
        return new RouteDef(
                id, id, "axis", "", length,
                List.of(
                        new Anchor("start", 0, new Vec3d(0, deckY, 0), "end"),
                        new Anchor("mid", length / 2.0, new Vec3d(length / 2.0, deckY, 0), "junction"),
                        new Anchor("end", length, new Vec3d(length, deckY, 0), "end")
                ),
                List.of(new Vec3d(0, deckY, 0), new Vec3d(length, deckY, 0))
        );
    }

    @Test
    void reproducesAndFixesPlacementWorldSurfaceBug() {
        // World surface Y56:
        // Instance at Y14 -> local fallback = 42
        // Instance at Y39 -> local fallback = 17
        assertEquals(42, TerrainProfile.worldToLocalY(56, 14));
        assertEquals(17, TerrainProfile.worldToLocalY(56, 39));

        var cloverThresholds = new Thresholds(1, 17, 25, 1, 10, 8);
        var paint = PaintData.EMPTY.withFallbackWorldY(56, true);
        var lower = straightRoute("A94.EB", 40, 0);
        var upper = straightRoute("A99.NB", 40, 10);

        // At instance Y39 with world surface Y56 -> local fallback is 17:
        // lower deck (local 0) has cover 17 -> LOW_TUNNEL (cut-and-cover)
        // upper deck (local 10) has cover 7 -> OPEN_CUTTING (NOT tunnel!)
        var resLower = RouteProfileSolver.resolve(lower, null, 39, 42, cloverThresholds, paint, List.of(), List.of(), 0, false);
        var resUpper = RouteProfileSolver.resolve(upper, null, 39, 42, cloverThresholds, paint, List.of(), List.of(), 10, false);
        assertEquals(17, resLower.at(20).cover());
        assertEquals(SegmentMode.LOW_TUNNEL, resLower.at(20).resolvedMode());
        assertEquals(7, resUpper.at(20).cover());
        assertEquals(SegmentMode.OPEN_CUTTING, resUpper.at(20).resolvedMode());

        // Legacy instance with world fallback OFF keeps local 42 unchanged.
        var resLegacy = RouteProfileSolver.resolve(lower, null, 39, 42, cloverThresholds, PaintData.EMPTY, List.of(), List.of(), 0, false);
        assertEquals(42, resLegacy.at(20).cover());
        assertEquals(SegmentMode.DEEP_TUNNEL, resLegacy.at(20).resolvedMode());
    }

    @Test
    void inclusiveDepthBoundaries16_17_24_25() {
        var t = new Thresholds(1, 17, 25, 1, 10, 1);
        var r = straightRoute("R", 10, 0);
        int[] depths = {16, 17, 24, 25};
        SegmentMode[] expected = {
                SegmentMode.OPEN_CUTTING,
                SegmentMode.LOW_TUNNEL,
                SegmentMode.LOW_TUNNEL,
                SegmentMode.DEEP_TUNNEL
        };
        for (int i = 0; i < depths.length; i++) {
            var cols = new HashMap<Long, TerrainProfile.Column>();
            for (int x = 0; x <= 10; x++) cols.put(TerrainProfile.key(x, 0), new TerrainProfile.Column(depths[i], depths[i], TerrainProfile.NONE, true));
            var tp = new TerrainProfile(1, "minecraft:overworld", 0, 1, cols, new Vec3i(0, 0, 0), null);
            var res = RouteProfileSolver.resolve(r, tp, 0, 0, t, PaintData.EMPTY, List.of(), List.of(), 0, false);
            assertEquals(expected[i], res.at(5).resolvedMode(), "depth=" + depths[i]);
            assertEquals(depths[i], res.at(5).cover());
        }
    }

    @Test
    void precedencePaintOverLegacyOverrideOverAutoAndEraseReveals() {
        var t = new Thresholds(1, 17, 25, 1, 10, 1);
        var r = straightRoute("A99.NB", 100, 10);
        var modeSpec = new ChannelSpec(CHANNEL_STRUCTURE_MODE, "Mode", "", ChannelKind.ENUM, 0, 8, 0,
                List.of("AUTO", "AT_GRADE", "EMBANKMENT", "BRIDGE", "OPEN_CUTTING", "RETAINED_TRENCH", "LOW_TUNNEL", "DEEP_TUNNEL"),
                BlendRule.CONFIDENCE, Set.of());
        var legacy = List.of(new SegmentOverride(20, 60, SegmentMode.EMBANKMENT, "", 0));
        var span = new PaintSpan("A99.NB", CHANNEL_STRUCTURE_MODE, "start", 30, "start", 50, 3 /* BRIDGE */, 1.0, Falloff.HARD);
        var paint = PaintData.EMPTY.withSpan(span, 30, 50);

        var res = RouteProfileSolver.resolve(r, null, 14, 0, t, paint, legacy, List.of(modeSpec), 10, false);
        assertEquals(SegmentMode.BRIDGE, res.at(10).resolvedMode());       // auto (cover=-10 -> BRIDGE)
        assertEquals(SegmentMode.EMBANKMENT, res.at(25).resolvedMode());   // legacy override
        assertEquals(SegmentMode.BRIDGE, res.at(40).resolvedMode());       // paint wins over legacy override
        assertEquals(RouteProfileSolver.DecisionSource.PAINT, res.at(40).source());
        assertEquals(Transition.ABUTMENT, res.at(30).transition());
        assertEquals(Transition.ABUTMENT, res.at(51).transition());

        // Erase reveals legacy override underneath
        var erased = paint.eraseInterval(r, CHANNEL_STRUCTURE_MODE, 30, 50);
        var resAfter = RouteProfileSolver.resolve(r, null, 14, 0, t, erased, legacy, List.of(modeSpec), 10, false);
        assertEquals(SegmentMode.EMBANKMENT, resAfter.at(40).resolvedMode());
        assertEquals(RouteProfileSolver.DecisionSource.LEGACY_OVERRIDE, resAfter.at(40).source());
    }

    @Test
    void anchorRelativeRemapReverseAndAmbiguousEditFlag() {
        var r = straightRoute("A94.EB", 100, 0);
        var span = new PaintSpan("A94.EB", CHANNEL_STRUCTURE_MODE, "mid", -10, "mid", 10, 3, 1.0, Falloff.HARD);
        var data = PaintData.EMPTY.withSpan(span, 40, 60);

        // Moving mid anchor from 50 to 70 keeps span attached to [60..80]
        var shifted = new RouteDef("A94.EB", "A94.EB", "axis", "A94.WB", 120,
                List.of(new Anchor("start", 0, Vec3d.ZERO), new Anchor("mid", 70, Vec3d.ZERO), new Anchor("end", 120, Vec3d.ZERO)),
                List.of(Vec3d.ZERO, new Vec3d(120, 0, 0)));
        var remapped = RouteModel.remapOnRouteEdit(data, r, shifted);
        assertTrue(remapped.topologyWarnings().isEmpty());
        var sp = remapped.spans("A94.EB").getFirst();
        assertEquals(60.0, shifted.resolveDistance(sp.startAnchor(), sp.startOffset()), 1e-6);
        assertEquals(80.0, shifted.resolveDistance(sp.endAnchor(), sp.endOffset()), 1e-6);

        // Removing anchor flags topology warning without moving paint to paired carriageway
        var dropped = new RouteDef("A94.EB", "A94.EB", "axis", "A94.WB", 100,
                List.of(new Anchor("start", 0, Vec3d.ZERO), new Anchor("end", 100, Vec3d.ZERO)),
                List.of(Vec3d.ZERO, new Vec3d(100, 0, 0)));
        var warned = RouteModel.remapOnRouteEdit(data, r, dropped);
        assertEquals(1, warned.topologyWarnings().size());
        assertTrue(warned.spans("A94.WB").isEmpty());
        assertEquals(1, warned.spans("A94.EB").size());

        // Reversing curve mirrors offsets around anchor
        var reversed = RouteModel.remapOnReverse(data, r);
        var rsp = reversed.spans("A94.EB").getFirst();
        assertEquals(-10.0, rsp.startOffset(), 1e-6);
        assertEquals(10.0, rsp.endOffset(), 1e-6);
    }

    @Test
    void terrainProfileStaleAndUnknownNeverZero() {
        var cols = Map.of(TerrainProfile.key(5, 0), TerrainProfile.UNKNOWN);
        var tp = new TerrainProfile(100, "minecraft:overworld", 0, 1, cols, new Vec3i(0, 14, 0), 56);
        assertFalse(tp.isStale(new Vec3i(0, 14, 0)));
        assertTrue(tp.isStale(new Vec3i(0, 39, 0)));
        assertEquals(1, tp.countUnknown());
        assertEquals(0, tp.countLoaded());

        var rt = TerrainProfile.fromJson(tp.toJson());
        assertEquals(tp.worldOrigin(), rt.worldOrigin());
        assertEquals(tp.fallbackWorldY(), rt.fallbackWorldY());

        // Unloaded column uses fallback datum, NOT Y=0!
        var r = straightRoute("R", 10, 0);
        var res = RouteProfileSolver.resolve(r, tp, 39, 42, new Thresholds(1, 17, 25, 1, 10, 1),
                PaintData.EMPTY, List.of(), List.of(), 0, false);
        assertEquals(RouteProfileSolver.TerrainSource.FALLBACK_WORLD, res.at(5).terrainSource());
        assertEquals(17, res.at(5).cover());
        assertEquals(SegmentMode.LOW_TUNNEL, res.at(5).resolvedMode());
    }

    @Test
    void jsonRoundTripAndPythonNonRoadChannelReuse() {
        var data = PaintData.EMPTY
                .withFallbackWorldY(56, true)
                .withEmbankment(new EmbankmentSettings(BaseMode.SOLID_TERRAIN_LAKEBED, 20, 12, 2, 1, 40, 2, 1.5))
                .withElevation(new ElevationConfig(false, 14, 0, 10, 6, 0, 80, 90, 0, 0, 0, 0, 6, 12, 7))
                .withSpan(new PaintSpan("wall_main", "moss_weight", "start", 5, "start", 25, 0.8, 1.0, Falloff.SMOOTH), 5, 25);
        var roundTrip = RouteModel.fromJson(RouteModel.toJson(data));
        assertEquals(data.fallbackWorldY(), roundTrip.fallbackWorldY());
        assertEquals(data.embankment(), roundTrip.embankment());
        assertEquals(data.elevation(), roundTrip.elevation());
        assertEquals(1, roundTrip.spans("wall_main", "moss_weight").size());

        // Sandboxed Python can declare and sample a non-road channel cleanly
        String code = """
                routes.declare_channel("moss_weight", "Moss Weight", "SCALAR", units="ratio", min=0.0, max=1.0, default=0.0)
                v = routes.value("wall_main", "moss_weight", 15.0, 0.0)
                if v > 0.5:
                    geo.set(0, 0, 0, "minecraft:mossy_stone_bricks")
                else:
                    geo.set(0, 0, 0, "minecraft:stone_bricks")
                """;
        var ctx = new PythonNode.Context(Curve.EMPTY, new Origin(List.of(), "p"), null, null, 1000, roundTrip, 39);
        var res = PythonNode.run(code, new GraphEvaluator.Geometry(), new GraphEvaluator.Geometry(), 0, 0, 0, 0,
                Map.of(), () -> false, "test", ctx);
        assertEquals("minecraft:mossy_stone_bricks", res.geometry().blocks.get(new Vec3i(0, 0, 0)).state());
        assertEquals(1, res.geometry().notes.paintChannels.size());
        assertEquals("moss_weight", res.geometry().notes.paintChannels.getFirst().id());
    }

    @Test
    void elevationSolverAndImpossibleGradeDiagnostic() {
        var cfg = new ElevationConfig(false, 14, 0, 10, 10, 0, 90, 90, 0, 0, 0, 0, 6, 12, 7);
        assertEquals(10, RouteProfileSolver.solveAxisDeckY(cfg, true, 0, 274, 1));
        assertEquals(10, RouteProfileSolver.solveAxisDeckY(cfg, true, 274, 274, -1)); // ends at +10
        assertEquals(0, RouteProfileSolver.solveAxisDeckY(cfg, true, 274, 274, 1));   // ends at 0

        var cfg6 = new ElevationConfig(false, 14, 0, 10, 6, 6, 90, 90, 0, 0, 0, 0, 6, 12, 7);
        assertEquals(6, RouteProfileSolver.solveAxisDeckY(cfg6, true, 274, 274, 1));  // ends at +6

        var bad = RouteProfileSolver.validateGrade("Loop_NW", 0, 20, 0, 10, 6);
        assertNotNull(bad);
        assertTrue(bad.blocks());
        assertTrue(bad.remedy().contains("60"));

        var ok = RouteProfileSolver.validateGrade("Loop_NW", 0, 80, 0, 10, 6);
        assertNull(ok);
    }

    @Test
    void thresholdOrderingValidation() {
        assertTrue(new Thresholds(1, 17, 25, 1, 10, 8).validOrdering());
        assertFalse(new Thresholds(20, 17, 25, 1, 10, 8).validOrdering());
        assertFalse(new Thresholds(1, 30, 25, 1, 10, 8).validOrdering());
        assertFalse(new Thresholds(1, 17, 25, 12, 10, 8).validOrdering());
    }
}
