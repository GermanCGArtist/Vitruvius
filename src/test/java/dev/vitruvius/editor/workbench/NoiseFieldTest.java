package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import org.junit.jupiter.api.Test;
import java.util.*;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static org.junit.jupiter.api.Assertions.*;

class NoiseFieldTest {
    private static GraphEvaluator eval(AssemblyGraph g) {
        return new GraphEvaluator(g, path -> { throw new IllegalArgumentException("Missing source " + path); });
    }
    private static Field field(AssemblyGraph g, Node n) { return (Field) eval(g).evaluate(n.id); }
    private static AssemblyGraph graph() {
        var g = new AssemblyGraph();
        g.output = g.add(Op.OUTPUT, "Output").id;
        return g;
    }
    /** A 16 x 16 floor of stone at y = 0 and the upward surface above it. */
    private static Node floorSurface(AssemblyGraph g) {
        var stone = g.add(Op.BLOCK, "Stone"); stone.block = "minecraft:stone";
        var row = g.add(Op.ARRAY, "Row").wire("geometry", stone); row.vector = new Vec3d(1, 0, 0); row.count = 16;
        var floor = g.add(Op.ARRAY, "Floor").wire("geometry", row); floor.vector = new Vec3d(0, 0, 1); floor.count = 16;
        var surface = g.add(Op.SURFACE, "Top").wire("geometry", floor);
        surface.axis = 1; surface.value = 1;
        return surface;
    }

    @Test void everyNoiseKindStaysInRangeVariesAndRepeatsPerSeed() {
        for (Noise.Kind kind : Noise.Kind.values()) {
            var g = graph();
            var noise = g.add(Op.NOISE, "Noise"); noise.noise = kind; noise.noiseScale = 8; noise.seed = 3;
            Field a = field(g, noise), again = field(g, noise);
            noise.seed = 4;
            Field other = field(g, noise);
            double min = 1, max = 0;
            int differs = 0;
            for (int x = -20; x < 20; x++) for (int z = -20; z < 20; z++) {
                double v = a.at(x, 5, z);
                assertTrue(v >= 0 && v <= 1, kind + " gives " + v);
                assertEquals(v, again.at(x, 5, z), kind + " is not deterministic");
                if (other.at(x, 5, z) != v) differs++;
                min = Math.min(min, v); max = Math.max(max, v);
            }
            assertTrue(max - min > 0.3, kind + " barely varies: " + min + ".." + max);
            assertTrue(differs > 800, kind + ": a new seed should give a new pattern");
        }
    }

    @Test void flatNoiseIsTheSameOnEveryLayerAndScaleSetsFeatureSize() {
        var g = graph();
        var noise = g.add(Op.NOISE, "Noise"); noise.noiseFlat = true;
        Field flat = field(g, noise);
        for (int x = 0; x < 30; x++) assertEquals(flat.at(x, 0, 7), flat.at(x, 40, 7));
        noise.noiseFlat = false;
        Field volume = field(g, noise);
        int differs = 0;
        for (int x = 0; x < 30; x++) if (volume.at(x, 0, 7) != volume.at(x, 40, 7)) differs++;
        assertTrue(differs > 20);
        // a larger scale changes less from one block to the next
        noise.octaves = 1; noise.noiseScale = 4;
        double fine = roughness(field(g, noise));
        noise.noiseScale = 32;
        double coarse = roughness(field(g, noise));
        assertTrue(coarse < fine / 3, "fine " + fine + " coarse " + coarse);
    }
    private static double roughness(Field f) {
        double sum = 0;
        for (int x = 0; x < 200; x++) sum += Math.abs(f.at(x + 1, 0, 3) - f.at(x, 0, 3));
        return sum;
    }

    @Test void fieldMathRemapAndSampleCompute() {
        var g = graph();
        var noise = g.add(Op.NOISE, "Noise");
        var math = g.add(Op.FIELD_MATH, "Math").wire("field", noise);
        math.fieldCombine = Field.Combine.MULTIPLY; math.mathC = 0.5;
        var remap = g.add(Op.FIELD_REMAP, "Remap").wire("field", noise);
        remap.fieldRemap = Field.Remap.THRESHOLD; remap.mathA = 0.5;
        Field n = field(g, noise), half = field(g, math), mask = field(g, remap);
        for (int x = 0; x < 50; x++) {
            assertEquals(n.at(x, 0, 0) * 0.5, half.at(x, 0, 0), 1e-12);
            assertEquals(n.at(x, 0, 0) >= 0.5 ? 1.0 : 0.0, mask.at(x, 0, 0));
        }
        var mix = g.add(Op.FIELD_MATH, "Mix").wire("field", noise);
        mix.fieldCombine = Field.Combine.MIX; mix.mathC = 1; mix.value = 0.25;
        assertTrue(mix.sockets().contains("factor"));
        assertFalse(math.sockets().contains("factor"));
        assertEquals(n.at(3, 0, 3) * 0.75 + 0.25, field(g, mix).at(3, 0, 3), 1e-12);
        var sample = g.add(Op.SAMPLE_FIELD, "Sample").wire("field", noise);
        sample.vector = new Vec3d(3.7, 0.2, 9.9);
        assertEquals(n.at(3, 0, 9), (double) eval(g).evaluate(sample.id), 1e-12);
        var invert = g.add(Op.FIELD_REMAP, "Invert").wire("field", noise);
        invert.mathA = 0; invert.mathC = 1; invert.fieldInvert = true;
        assertEquals(1 - n.at(5, 0, 5), field(g, invert).at(5, 0, 5), 1e-12);
    }

    @Test void scatterWithoutDensityKeepsItsOldPicks() {
        var g = graph();
        var surface = floorSurface(g);
        var scatter = g.add(Op.SCATTER, "Scatter").wire("surface", surface); scatter.count = 10; scatter.seed = 7;
        List<Vec3i> all = new ArrayList<>(((GraphEvaluator.Locations) eval(g).evaluate(surface.id)).points());
        Collections.shuffle(all, new Random(7));
        assertEquals(all.subList(0, 10), ((GraphEvaluator.Locations) eval(g).evaluate(scatter.id)).points());
    }

    @Test void scatterDensityNeverPicksWhereTheFieldIsZeroAndFavoursHighValues() {
        var g = graph();
        var surface = floorSurface(g);
        var noise = g.add(Op.NOISE, "Noise"); noise.noiseScale = 6; noise.noiseFlat = true;
        var mask = g.add(Op.FIELD_REMAP, "Mask").wire("field", noise);
        mask.fieldRemap = Field.Remap.THRESHOLD; mask.mathA = 0.5;
        var scatter = g.add(Op.SCATTER, "Scatter").wire("surface", surface).wire("density", mask);
        scatter.count = 1000;
        Field m = field(g, mask);
        List<Vec3i> picked = ((GraphEvaluator.Locations) eval(g).evaluate(scatter.id)).points();
        assertFalse(picked.isEmpty());
        long allowed = ((GraphEvaluator.Locations) eval(g).evaluate(surface.id)).points().stream()
                .filter(p -> m.at(p.x(), p.y(), p.z()) > 0).count();
        assertEquals(allowed, picked.size(), "count above the allowed points takes all of them");
        for (Vec3i p : picked) assertEquals(1.0, m.at(p.x(), p.y(), p.z()));
        // smooth density: the picks sit higher on the field than the surface does on average
        scatter.wire("density", noise); scatter.count = 40;
        Field n = field(g, noise);
        double pickedMean = ((GraphEvaluator.Locations) eval(g).evaluate(scatter.id)).points().stream()
                .mapToDouble(p -> n.at(p.x(), p.y(), p.z())).average().orElseThrow();
        double allMean = ((GraphEvaluator.Locations) eval(g).evaluate(surface.id)).points().stream()
                .mapToDouble(p -> n.at(p.x(), p.y(), p.z())).average().orElseThrow();
        assertTrue(pickedMean > allMean, pickedMean + " vs " + allMean);
    }

    @Test void filterPointsByThresholdAndByChance() {
        var g = graph();
        var surface = floorSurface(g);
        var scatter = g.add(Op.SCATTER, "All").wire("surface", surface); scatter.count = 256;
        var noise = g.add(Op.NOISE, "Noise"); noise.noiseScale = 5;
        var filter = g.add(Op.FILTER_POINTS, "Filter").wire("points", scatter).wire("field", noise);
        filter.value = 0.5;
        Field n = field(g, noise);
        List<Vec3i> kept = ((GraphEvaluator.Locations) eval(g).evaluate(filter.id)).points();
        assertTrue(kept.size() > 0 && kept.size() < 256);
        for (Vec3i p : kept) assertTrue(n.at(p.x(), p.y(), p.z()) >= 0.5);
        var quarter = g.add(Op.FIELD_MATH, "Quarter").wire("field", noise);     // mixed all the way to B: a constant 0.25
        quarter.fieldCombine = Field.Combine.MIX; quarter.mathC = 0.25; quarter.value = 1;
        filter.wire("field", quarter); filter.fieldChance = true;
        int count = ((GraphEvaluator.Locations) eval(g).evaluate(filter.id)).points().size();
        assertTrue(count > 30 && count < 100, "about a quarter of 256, got " + count);
    }
    private static Node named(AssemblyGraph g, String name) {
        return g.nodes.stream().filter(n -> n.name.equals(name)).findFirst().orElseThrow();
    }

    @Test void paintByFieldTexturesBlocksAndBlankKeepsThem() {
        var g = graph();
        var surface = floorSurface(g);
        var floor = named(g, "Floor");
        var noise = g.add(Op.NOISE, "Noise"); noise.noiseScale = 4;
        var paint = g.add(Op.PAINT_BY_FIELD, "Paint").wire("geometry", floor).wire("field", noise);
        paint.paint = new ArrayList<>(List.of(new PaintStop(0.6, "minecraft:mossy_cobblestone"), new PaintStop(0, ""),
                new PaintStop(0.4, "minecraft:cobblestone")));
        Field n = field(g, noise);
        var blocks = eval(g).geometry(paint.id).blocks;
        assertEquals(256, blocks.size());
        Set<String> seen = new HashSet<>();
        for (var e : blocks.entrySet()) {
            Vec3i p = e.getKey();
            double v = n.at(p.x(), p.y(), p.z());
            String want = v >= 0.6 ? "minecraft:mossy_cobblestone" : v >= 0.4 ? "minecraft:cobblestone" : "minecraft:stone";
            assertEquals(want, e.getValue().state(), "at " + p + " value " + v);
            seen.add(want);
        }
        assertEquals(3, seen.size(), "the test floor should hit every palette entry");
        assertNotNull(surface);
    }

    @Test void fieldsSurviveSavingAndGiveThumbnails() {
        var g = graph();
        var noise = g.add(Op.NOISE, "Noise"); noise.noise = Noise.Kind.VORONOI; noise.noiseRidged = true;
        noise.previewSize = 24; noise.previewX = -4;
        var paint = g.add(Op.PAINT_BY_FIELD, "Paint").wire("field", noise).wire("geometry", g.add(Op.BLOCK, "Block"));
        g.find(g.output).wire("geometry", paint);
        var saved = AssemblyGraph.JSON.fromJson(AssemblyGraph.JSON.toJson(g), AssemblyGraph.class);
        saved.validate();
        Node loaded = saved.find(noise.id);
        assertEquals(Noise.Kind.VORONOI, loaded.noise);
        assertTrue(loaded.noiseRidged);
        assertEquals(paint.paint, saved.find(paint.id).paint);
        var evaluator = eval(saved).withFieldImages();
        evaluator.evaluate(saved.output);
        Field.Image image = evaluator.fieldImages().get(noise.id);
        assertNotNull(image);
        assertEquals(24, image.size());
        assertEquals(-4, image.originX());
        assertEquals(((Field) eval(saved).evaluate(noise.id)).at(-4, 0, 0), image.values()[0], 1e-6);
        assertTrue(eval(saved).fieldImages().isEmpty(), "no sampling unless asked for");
    }

    @Test void fieldsPassThroughAssemblyInputsAndSwitches() {
        var g = graph();
        var noise = g.add(Op.NOISE, "Noise");
        var sw = g.add(Op.SWITCH, "Switch"); sw.switchType = Type.FIELD; sw.value = 1;
        sw.wire("in1", noise);
        assertEquals(Type.FIELD, sw.inputType("in0"));
        Field picked = field(g, sw), direct = field(g, noise);
        assertEquals(direct.at(1, 2, 3), picked.at(1, 2, 3));
        sw.value = 0;
        assertEquals(0.0, field(g, sw).at(1, 2, 3), "an unwired field input is 0");
        assertTrue(GraphEdits.previewable(Type.FIELD));
    }
}
