package dev.vitruvius.editor.workbench;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.Annotations.CheckSpec.Kind;
import dev.vitruvius.editor.workbench.AssemblyGraph.Node;
import dev.vitruvius.editor.workbench.AssemblyGraph.Op;
import dev.vitruvius.editor.workbench.AssemblyGraph.SymmetryMode;
import dev.vitruvius.editor.workbench.GraphEvaluator.Geometry;
import dev.vitruvius.mcp.McpServer;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** End-to-end tests verifying Wave-2 synergies across Tracks A-F. */
class CrossTrackSynergyTest {
    private static final GraphEvaluator.Sources SIGN_SOURCES = new GraphEvaluator.Sources() {
        @Override public Geometry load(String path) {
            throw new IllegalArgumentException("Missing source " + path);
        }

        @Override public Object blockEntity(String state, String signText, String signColor, boolean signGlow) {
            if (signText == null || signText.isBlank()) return null;
            String id = GraphEvaluator.blockId(state);
            if (id == null || !id.endsWith("_sign")) return null;
            return SignTextData.toTag(id.endsWith("_hanging_sign"), signText, signColor, signGlow);
        }
    };

    private static Geometry eval(AssemblyGraph g) {
        return new GraphEvaluator(g, SIGN_SOURCES).geometry(g.output);
    }

    @Test void variadicMergeRecordsOverlapPositionsAndDisjointPriorNodeNames() {
        var g = new AssemblyGraph();
        var a = g.add(Op.BLOCK, "BaseStone"); a.block = "minecraft:stone";

        var b = g.add(Op.BLOCK, "MidPlank"); b.block = "minecraft:oak_planks";
        var bMove = g.add(Op.TRANSFORM, "MidMove").wire("geometry", b);
        bMove.vector = new Vec3d(5, 0, 0);

        var c = g.add(Op.BLOCK, "TopGlass"); c.block = "minecraft:glass";
        var cMove = g.add(Op.TRANSFORM, "TopMove").wire("geometry", c);
        cMove.vector = new Vec3d(5, 0, 0);

        var merge = g.add(Op.MERGE, "Variadic3");
        merge.mergeInputs = 3;
        merge.wire("in0", a).wire("in1", bMove).wire("in2", cMove);

        var check = g.add(Op.VALIDATE, "OverlapCheck").wire("geometry", merge);
        check.check.kind = Kind.MERGE_OVERLAPS;
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", check).id;

        Geometry geo = eval(g);
        assertEquals(1, geo.overlaps);
        assertEquals(List.of(new Vec3i(5, 0, 0)), geo.overlapPositions);
        assertEquals("MidMove vs TopMove", geo.overlapNodes.get(new Vec3i(5, 0, 0)));
        assertEquals(1, geo.notes.diagnostics.size());
        assertTrue(geo.notes.diagnostics.getFirst().message().contains("MidMove vs TopMove"));
    }

    @Test void symmetryArrayAndMirrorKeepRecordOverlapPositionsAndNodes() {
        // 2x1 bar rotated 4x around (0,0,0) overlaps at (0,0,0) across all 4 copies
        var g = new AssemblyGraph();
        var bar = g.add(Op.SHAPE, "Arm");
        bar.vector = new Vec3d(2, 1, 1);
        bar.block = "minecraft:stone_bricks";
        var sym = g.add(Op.SYMMETRY_ARRAY, "Radial4").wire("geometry", bar);
        sym.symmetryMode = SymmetryMode.ROTATE_4;
        sym.usePivot = true;
        sym.pivot = Vec3d.ZERO;
        var lift = g.add(Op.TRANSFORM, "Lift").wire("geometry", sym);
        lift.vector = new Vec3d(0, 3, 0);
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", lift).id;

        Geometry symGeo = eval(g);
        assertEquals(3, symGeo.overlaps);
        assertEquals(List.of(new Vec3i(0, 3, 0)), symGeo.overlapPositions);
        assertEquals("Radial4", symGeo.overlapNodes.get(new Vec3i(0, 3, 0)));

        // Mirror with keep=true around pivot x=0 overlaps at (0,0,0)
        var mg = new AssemblyGraph();
        var mb = mg.add(Op.SHAPE, "WallWing");
        mb.vector = new Vec3d(2, 1, 1);
        mb.block = "minecraft:stone";
        var mir = mg.add(Op.MIRROR, "MirrorX").wire("geometry", mb);
        mir.axis = 0;
        mir.keep = true;
        mir.usePivot = true;
        mir.pivot = Vec3d.ZERO;
        mg.output = mg.add(Op.OUTPUT, "Out").wire("geometry", mir).id;

        Geometry mirGeo = eval(mg);
        assertEquals(1, mirGeo.overlaps);
        assertEquals(List.of(Vec3i.ZERO), mirGeo.overlapPositions);
        assertEquals("WallWing vs MirrorX", mirGeo.overlapNodes.get(Vec3i.ZERO));
    }

    @Test void inspectBlocksBoundsAndCountsStrictlyFilterOverlapPositionsInsideScope() {
        var host = new WorkbenchToolsTest.FakeHost();
        var server = new McpServer("vitruvius", "test", WorkbenchTools.INSTRUCTIONS);
        new WorkbenchTools(host).register(server);

        String script = """
                a = block name=WallBase block=minecraft:stone
                b = block name=WallCap block=minecraft:gold_block
                ov = merge upper=b lower=a
                ov_pos = transform geometry=ov offset=[10,0,10]
                ok = block name=CleanBlock block=minecraft:oak_planks
                all = merge upper=ok lower=ov_pos
                output all
                """;
        var setupReq = JsonParser.parseString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"run_script\",\"arguments\":"
                + new com.google.gson.Gson().toJson(java.util.Map.of("script", script, "replace", true)) + "}}").getAsJsonObject();
        var setupRes = server.handle(setupReq).getAsJsonObject().getAsJsonObject("result");
        assertFalse(setupRes.get("isError").getAsBoolean());

        // Scope excluding (10,0,10): must report overlaps=0 and no overlap_positions
        var cleanReq = JsonParser.parseString(
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"inspect_blocks\",\"arguments\":{\"mode\":\"bounds\",\"min\":[0,0,0],\"max\":[5,5,5]}}}")
                .getAsJsonObject();
        String cleanText = server.handle(cleanReq).getAsJsonObject().getAsJsonObject("result")
                .getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString();
        assertTrue(cleanText.contains("blocks=1"), cleanText);
        assertTrue(cleanText.contains("overlaps=0"), cleanText);
        assertFalse(cleanText.contains("overlap_positions"), cleanText);

        // Scope including (10,0,10): must report overlaps=1, overlap_positions, and overlap_nodes
        var hitReq = JsonParser.parseString(
                "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"inspect_blocks\",\"arguments\":{\"mode\":\"counts\",\"min\":[9,0,9],\"max\":[11,1,11]}}}")
                .getAsJsonObject();
        String hitText = server.handle(hitReq).getAsJsonObject().getAsJsonObject("result")
                .getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString();
        assertTrue(hitText.contains("blocks=1"), hitText);
        assertTrue(hitText.contains("overlaps=1"), hitText);
        assertTrue(hitText.contains("overlap_positions=[10,0,10]"), hitText);
        assertTrue(hitText.contains("WallBase vs WallCap"), hitText);
    }

    @Test void dynamicSignTextRendersInPreviewImageAndExportsInManifest() throws Exception {
        var g = new AssemblyGraph();
        var stories = g.add(Op.NUMBER, "Stories");
        stories.value = 3;
        stories.integer = true;
        var wall = g.add(Op.SHAPE, "Wall");
        wall.vector = new Vec3d(3, 3, 1);
        wall.block = "minecraft:stone_bricks";
        var sign = g.add(Op.BLOCK, "DynamicSign");
        sign.block = "minecraft:oak_wall_sign[facing=south]";
        sign.signText = "LEVELS: {ch(\"Stories/value\")}\nTOTAL: {ch(\"Stories/value\") * 2}";
        var signPos = g.add(Op.TRANSFORM, "SignPos").wire("geometry", sign);
        signPos.vector = new Vec3d(1, 1, 1);
        var roof = g.add(Op.SHAPE, "Roof");
        roof.vector = new Vec3d(3, 1, 3);
        roof.block = "minecraft:oak_planks";
        var roofPos = g.add(Op.TRANSFORM, "RoofPos").wire("geometry", roof);
        roofPos.vector = new Vec3d(0, 4, 0);

        var merge = g.add(Op.MERGE, "All");
        merge.mergeInputs = 3;
        merge.wire("in0", wall).wire("in1", signPos).wire("in2", roofPos);
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", merge).id;

        Geometry geo = eval(g);
        JsonObject manifest = JsonParser.parseString(ManifestExport.toJson(geo, "DynamicTest", g)).getAsJsonObject();
        JsonArray signs = manifest.getAsJsonArray("signs");
        assertEquals(1, signs.size());
        assertTrue(signs.get(0).getAsJsonObject().get("text").getAsString().contains("LEVELS: 3\nTOTAL: 6"));

        byte[] frontWithSign = PreviewImage.render(geo, PreviewImage.View.FRONT, 384,
                new PreviewImage.Options(null, null, 2, true));
        byte[] frontNoSign = PreviewImage.render(geo, PreviewImage.View.FRONT, 384,
                new PreviewImage.Options(null, null, 2, false));
        BufferedImage imgOn = ImageIO.read(new ByteArrayInputStream(frontWithSign));
        BufferedImage imgOff = ImageIO.read(new ByteArrayInputStream(frontNoSign));
        assertNotNull(imgOn);
        assertNotNull(imgOff);
        int[] pxOn = imgOn.getRGB(0, 0, imgOn.getWidth(), imgOn.getHeight(), null, 0, imgOn.getWidth());
        int[] pxOff = imgOff.getRGB(0, 0, imgOff.getWidth(), imgOff.getHeight(), null, 0, imgOff.getWidth());
        assertFalse(Arrays.equals(pxOn, pxOff), "Dynamic sign text must render in cutaway preview PNG");
    }
}
