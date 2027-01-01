package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.GraphEvaluator.Cell;
import dev.vitruvius.editor.workbench.GraphEvaluator.Geometry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AssetQaLinterTest {
    private static void put(Geometry g, int x, int y, int z, String state) {
        g.blocks.put(new Vec3i(x, y, z), new Cell(state, null));
    }

    @Test
    void flagsBareAndIsolatedWallsAndTorchOnRailing() {
        Geometry g = new Geometry();
        // Outer corners establish bounds so (5,1,5) is strictly interior.
        put(g, 0, 0, 0, "minecraft:stone");
        put(g, 10, 0, 10, "minecraft:stone");
        // Bare isolated interior wall with a torch sitting on top of it.
        put(g, 5, 1, 5, "minecraft:stone_brick_wall");
        put(g, 5, 2, 5, "minecraft:torch");

        AssetQaLinter.Report r = AssetQaLinter.lint(g);
        assertEquals(1, r.countsByKind().get("bare-wall"));
        assertEquals(1, r.countsByKind().get("isolated-wall"));
        assertEquals(1, r.countsByKind().get("torch-on-railing"));
        assertTrue(r.warnings() >= 3);
        assertEquals(0, r.errors());
    }

    @Test
    void acceptsConnectedWallPairAndConnectedRailRun() {
        Geometry g = new Geometry();
        put(g, 0, 0, 0, "minecraft:stone");
        put(g, 10, 0, 10, "minecraft:stone");
        put(g, 4, 1, 5, "minecraft:stone_brick_wall[east=low,north=none,south=none,up=true,waterlogged=false,west=none]");
        put(g, 5, 1, 5, "minecraft:stone_brick_wall[east=none,north=none,south=none,up=true,waterlogged=false,west=low]");
        put(g, 2, 1, 2, "minecraft:rail");
        put(g, 3, 1, 2, "minecraft:rail");

        AssetQaLinter.Report r = AssetQaLinter.lint(g);
        assertEquals(0, r.warnings());
        assertEquals(0, r.errors());
        assertTrue(r.diagnostics().isEmpty());
    }

    @Test
    void flagsBareIronBarsAndUnpairedRail() {
        Geometry g = new Geometry();
        put(g, 0, 0, 0, "minecraft:stone");
        put(g, 10, 0, 10, "minecraft:stone");
        put(g, 4, 1, 4, "minecraft:iron_bars");
        put(g, 5, 1, 4, "minecraft:stone");
        put(g, 8, 1, 8, "minecraft:powered_rail");

        AssetQaLinter.Report r = AssetQaLinter.lint(g);
        assertEquals(1, r.countsByKind().get("bare-connector"));
        assertEquals(1, r.countsByKind().get("unpaired-rail"));
    }

    @Test
    void jsonOutputContainsExpectedFields() {
        Geometry g = new Geometry();
        put(g, 0, 0, 0, "minecraft:stone_brick_wall");
        AssetQaLinter.Report r = AssetQaLinter.lint(g);
        var json = r.toJson();
        assertEquals(1, json.get("blocks").getAsInt());
        assertTrue(json.has("volume"));
        assertTrue(json.has("counts_by_kind"));
        assertTrue(json.getAsJsonArray("diagnostics").size() >= 1);
    }

    @Test
    void mergesEvaluatorDiagnosticsFromGeometryNotes() {
        Geometry g = new Geometry();
        put(g, 0, 0, 0, "minecraft:stone");
        g.notes.diagnostics.add(new Diagnostic(
                "py-check", Diagnostic.Severity.ERROR, "Bad span", "Span exceeds limit",
                new Origin(java.util.List.of(), "n1"), null,
                java.util.List.of(), java.util.List.of(), java.util.List.of(),
                java.util.List.of(Vec3d.of(new Vec3i(0, 0, 0))), null,
                "Shorten the span.", java.util.List.of(), true, Placement.IDENTITY));

        AssetQaLinter.Report r = AssetQaLinter.lint(g);
        assertEquals(1, r.errors());
        assertEquals(1, r.countsByKind().get("eval:py-check"));
    }
}
