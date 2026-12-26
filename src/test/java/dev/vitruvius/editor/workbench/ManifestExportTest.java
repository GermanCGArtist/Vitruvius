package dev.vitruvius.editor.workbench;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.workbench.AssemblyGraph.Node;
import dev.vitruvius.editor.workbench.AssemblyGraph.Op;
import dev.vitruvius.editor.workbench.GraphEvaluator.Cell;
import dev.vitruvius.editor.workbench.GraphEvaluator.Geometry;
import dev.vitruvius.heavymatica.core.RegionRole;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ManifestExportTest {
    private static AssemblyGraph buildScaledBaseGraph(int storyCount) {
        AssemblyGraph g = new AssemblyGraph();
        Node hda = g.add(Op.ASSEMBLY, "Bot_Base_HDA");
        AssemblyGraph sub = hda.assembly;

        Node stories = sub.add(Op.NUMBER_INPUT, "Dump_Stories");
        stories.integer = true;
        stories.value = storyCount;
        stories.paramUi.min = 1.0;
        stories.paramUi.max = 10.0;
        stories.paramUi.step = 1.0;
        stories.paramUi.folder = "Capacity";
        stories.paramUi.unit = "stories";
        stories.paramUi.tooltip = "Number of storage & bunk stories";

        Node totalSlots = sub.add(Op.NUMBER_INPUT, "Total_Slots_Preview");
        totalSlots.integer = true;
        totalSlots.refs.put(NodeRefs.VALUE, "=ch(\"Dump_Stories/value\") * 108");
        totalSlots.paramUi.readOnly = true;
        totalSlots.paramUi.folder = "Capacity";
        totalSlots.paramUi.unit = "slots";

        Node wallMat = sub.add(Op.BLOCK_STATE_INPUT, "Wall_Block");
        wallMat.block = "minecraft:stone_bricks";
        wallMat.paramUi.folder = "Materials";

        // Per story: 2 double chests (4 chest blocks -> 108 slots -> 6912 capacity) + 2 beds (4 bed blocks) + 1 ender chest + 1 dynamic sign
        Node chestNL = sub.add(Op.BLOCK, "ChestNL");
        chestNL.block = "minecraft:chest[facing=north,type=left]";
        Node chestNR = sub.add(Op.BLOCK, "ChestNR");
        chestNR.block = "minecraft:chest[facing=north,type=right]";
        Node chestNRP = sub.add(Op.TRANSFORM, "ChestNRP").wire("geometry", chestNR);
        chestNRP.vector = new Vec3d(1, 0, 0);
        Node dcNorth = sub.add(Op.MERGE, "DC_North").wire("lower", chestNL).wire("upper", chestNRP);

        Node chestSR = sub.add(Op.BLOCK, "ChestSR");
        chestSR.block = "minecraft:chest[facing=south,type=right]";
        Node chestSL = sub.add(Op.BLOCK, "ChestSL");
        chestSL.block = "minecraft:chest[facing=south,type=left]";
        Node chestSLP = sub.add(Op.TRANSFORM, "ChestSLP").wire("geometry", chestSL);
        chestSLP.vector = new Vec3d(1, 0, 0);
        Node dcSouth = sub.add(Op.MERGE, "DC_South").wire("lower", chestSR).wire("upper", chestSLP);
        Node dcSouthPos = sub.add(Op.TRANSFORM, "DC_SouthPos").wire("geometry", dcSouth);
        dcSouthPos.vector = new Vec3d(0, 0, 2);

        Node bed1F = sub.add(Op.BLOCK, "Bed1Foot");
        bed1F.block = "minecraft:red_bed[facing=east,part=foot]";
        bed1F.completeBeds = false;
        Node bed1H = sub.add(Op.BLOCK, "Bed1Head");
        bed1H.block = "minecraft:red_bed[facing=east,part=head]";
        bed1H.completeBeds = false;
        Node bed1HP = sub.add(Op.TRANSFORM, "Bed1HP").wire("geometry", bed1H);
        bed1HP.vector = new Vec3d(1, 0, 0);
        Node bed1 = sub.add(Op.MERGE, "Bed1").wire("lower", bed1F).wire("upper", bed1HP);
        Node bed1Pos = sub.add(Op.TRANSFORM, "Bed1Pos").wire("geometry", bed1);
        bed1Pos.vector = new Vec3d(4, 0, 0);

        Node bed2F = sub.add(Op.BLOCK, "Bed2Foot");
        bed2F.block = "minecraft:blue_bed[facing=east,part=foot]";
        bed2F.completeBeds = false;
        Node bed2Pos = sub.add(Op.TRANSFORM, "Bed2Pos").wire("geometry", bed2F);
        bed2Pos.vector = new Vec3d(4, 0, 2);

        Node ender = sub.add(Op.BLOCK, "EnderChest");
        ender.block = "minecraft:ender_chest[facing=north]";
        Node enderPos = sub.add(Op.TRANSFORM, "EnderPos").wire("geometry", ender);
        enderPos.vector = new Vec3d(3, 0, 0);

        Node sign = sub.add(Op.BLOCK, "StorySign");
        sign.block = "minecraft:oak_wall_sign[facing=east]";
        sign.signText = "STORIES: {ch(\"Dump_Stories/value\")}\nSLOTS: {ch(\"Dump_Stories/value\") * 108}";
        sign.signColor = "white";
        sign.signGlow = true;
        Node signPos = sub.add(Op.TRANSFORM, "SignPos").wire("geometry", sign);
        signPos.vector = new Vec3d(0, 1, 0);

        Node m1 = sub.add(Op.MERGE, "M1").wire("lower", dcNorth).wire("upper", dcSouthPos);
        Node m2 = sub.add(Op.MERGE, "M2").wire("lower", m1).wire("upper", bed1Pos);
        Node m3 = sub.add(Op.MERGE, "M3").wire("lower", m2).wire("upper", bed2Pos);
        Node m4 = sub.add(Op.MERGE, "M4").wire("lower", m3).wire("upper", enderPos);
        Node storyUnit = sub.add(Op.MERGE, "StoryUnit").wire("lower", m4).wire("upper", signPos);

        Node stacked = sub.add(Op.ARRAY, "StackedStories").wire("geometry", storyUnit).wire("count", stories);
        stacked.vector = new Vec3d(0, 4, 0);

        // Assign roles via Python or ASSIGN_ROLE nodes merged in
        Node dumpMask = sub.add(Op.SHAPE, "DumpBoxShape");
        dumpMask.vector = new Vec3d(2, 1, 1);
        Node dumpRole = sub.add(Op.ASSIGN_ROLE, "dumpAreas").wire("geometry", dumpMask);
        dumpRole.role = RegionRole.DIG;
        Node dumpArray = sub.add(Op.ARRAY, "DumpArray").wire("geometry", dumpRole).wire("count", stories);
        dumpArray.vector = new Vec3d(0, 4, 0);

        Node supplyMask = sub.add(Op.SHAPE, "SupplyBoxShape");
        supplyMask.vector = new Vec3d(2, 1, 1);
        Node supplyRole = sub.add(Op.ASSIGN_ROLE, "supply").wire("geometry", supplyMask);
        supplyRole.role = RegionRole.PROTECT;
        Node supplyPos = sub.add(Op.TRANSFORM, "SupplyPos").wire("geometry", supplyRole);
        supplyPos.vector = new Vec3d(0, 0, 2);

        Node r1 = sub.add(Op.MERGE, "R1").wire("lower", stacked).wire("upper", dumpArray);
        Node r2 = sub.add(Op.MERGE, "R2").wire("lower", r1).wire("upper", supplyPos);
        sub.find(sub.output).wire("geometry", r2);

        g.output = g.add(Op.OUTPUT, "Assembly Output").wire("geometry", hda).id;
        return g;
    }

    private static GraphEvaluator.Sources headlessSignSources() {
        return new GraphEvaluator.Sources() {
            @Override public Geometry load(String path) { return new Geometry(); }
            @Override public Object blockEntity(String state, String signText, String signColor, boolean signGlow) {
                String id = GraphEvaluator.blockId(state);
                if (id == null || !id.endsWith("_sign")) return null;
                return SignTextData.toTag(id.endsWith("_hanging_sign"), signText, signColor, signGlow);
            }
        };
    }

    @Test void companionPathDerivationIsConsistent() {
        assertEquals(Path.of("out/base.manifest.json"), ManifestExport.companionPath(Path.of("out/base.litematic")));
        assertEquals(Path.of("out/base.manifest.json"), ManifestExport.companionPath(Path.of("out/base.heavymatic")));
        assertEquals(Path.of("out/base.manifest.json"), ManifestExport.companionPath(Path.of("out/base.lasm")));
        assertEquals(Path.of("out/base.manifest.json"), ManifestExport.companionPath(Path.of("out/base.manifest.json")));
        assertEquals(Path.of("out/base.manifest.json"), ManifestExport.companionPath(Path.of("out/base")));
    }

    @Test void serializesScaledCountsRegionsSignsAndExposedParameters() {
        AssemblyGraph g1 = buildScaledBaseGraph(1);
        Geometry geo1 = new GraphEvaluator(g1, headlessSignSources()).geometry(g1.output);
        JsonObject m1 = JsonParser.parseString(ManifestExport.toJson(geo1, "BotBase", g1)).getAsJsonObject();

        assertEquals(1, m1.get("version").getAsInt());
        assertEquals("BotBase", m1.get("name").getAsString());
        assertEquals(9, m1.get("block_count").getAsInt());

        JsonObject c1 = m1.getAsJsonObject("counts");
        assertEquals(2, c1.get("beds").getAsInt());
        assertEquals(3, c1.get("bed_blocks").getAsInt());
        assertEquals(2, c1.get("double_chests").getAsInt());
        assertEquals(0, c1.get("single_chests").getAsInt());
        assertEquals(4, c1.get("chest_blocks").getAsInt());
        assertEquals(108, c1.get("chest_slots").getAsInt());
        assertEquals(6912L, c1.get("chest_capacity").getAsLong());
        assertEquals(1, c1.get("signs").getAsInt());

        // Scale to 3 stories
        AssemblyGraph g3 = buildScaledBaseGraph(3);
        Geometry geo3 = new GraphEvaluator(g3, headlessSignSources()).geometry(g3.output);
        JsonObject m3 = JsonParser.parseString(WorkbenchFiles.manifestJson(geo3, "BotBase3", g3)).getAsJsonObject();

        assertEquals(27, m3.get("block_count").getAsInt());
        JsonObject b3 = m3.getAsJsonObject("bounds");
        assertEquals(JsonParser.parseString("[0,0,0]"), b3.get("min"));
        assertEquals(JsonParser.parseString("[5,9,2]"), b3.get("max"));
        assertEquals(JsonParser.parseString("[6,10,3]"), b3.get("size"));

        JsonObject c3 = m3.getAsJsonObject("counts");
        assertEquals(6, c3.get("beds").getAsInt());
        assertEquals(9, c3.get("bed_blocks").getAsInt());
        assertEquals(6, c3.get("double_chests").getAsInt());
        assertEquals(0, c3.get("single_chests").getAsInt());
        assertEquals(12, c3.get("chest_blocks").getAsInt());
        assertEquals(324, c3.get("chest_slots").getAsInt());
        assertEquals(20736L, c3.get("chest_capacity").getAsLong());
        assertEquals(3, c3.get("signs").getAsInt());

        // Regions grouped by ASSIGN_ROLE metadata
        JsonArray regions = m3.getAsJsonArray("regions");
        assertEquals(2, regions.size());
        Map<String, JsonObject> byName = new LinkedHashMap<>();
        for (var el : regions) {
            JsonObject r = el.getAsJsonObject();
            byName.put(r.get("name").getAsString(), r);
        }
        JsonObject dump = byName.get("dumpAreas");
        assertEquals("DIG", dump.get("role").getAsString());
        assertEquals(3, dump.get("box_count").getAsInt());
        assertEquals(6L, dump.get("volume").getAsLong());
        assertEquals(3, dump.getAsJsonArray("boxes").size());

        JsonObject supply = byName.get("supply");
        assertEquals("PROTECT", supply.get("role").getAsString());
        assertEquals(1, supply.get("box_count").getAsInt());
        assertEquals(2L, supply.get("volume").getAsLong());

        // Signs
        JsonArray signs = m3.getAsJsonArray("signs");
        assertEquals(3, signs.size());
        JsonObject firstSign = signs.get(0).getAsJsonObject();
        assertEquals("STORIES: 3\nSLOTS: 324", firstSign.get("text").getAsString());
        assertEquals("white", firstSign.get("color").getAsString());
        assertTrue(firstSign.get("glow").getAsBoolean());

        // Exposed HDA parameters + live readOnly readout
        JsonArray params = m3.getAsJsonArray("parameters");
        assertEquals(3, params.size());
        JsonObject pStories = params.get(0).getAsJsonObject();
        assertEquals("Dump_Stories", pStories.get("name").getAsString());
        assertEquals(3, pStories.get("value").getAsInt());
        assertEquals(1, pStories.get("min").getAsInt());
        assertEquals(10, pStories.get("max").getAsInt());
        assertEquals("Capacity", pStories.get("folder").getAsString());
        assertEquals("stories", pStories.get("unit").getAsString());
        assertFalse(pStories.get("read_only").getAsBoolean());

        JsonObject pReadout = params.get(1).getAsJsonObject();
        assertEquals("Total_Slots_Preview", pReadout.get("name").getAsString());
        assertEquals(324, pReadout.get("value").getAsInt());
        assertTrue(pReadout.get("read_only").getAsBoolean());
        assertEquals("slots", pReadout.get("unit").getAsString());
    }

    @Test void countsSingleAndOrphanBedsAndTrappedChests() {
        Geometry g = new Geometry();
        g.put(new Vec3i(0, 0, 0), new Cell("minecraft:trapped_chest[facing=east,type=left]", null));
        g.put(new Vec3i(0, 0, 1), new Cell("minecraft:trapped_chest[facing=east,type=right]", null));
        g.put(new Vec3i(2, 0, 0), new Cell("minecraft:chest[facing=north,type=single]", null));
        g.put(new Vec3i(4, 0, 0), new Cell("minecraft:copper_chest[facing=west,type=single]", null));
        g.put(new Vec3i(5, 0, 0), new Cell("minecraft:ender_chest[facing=north]", null));
        g.put(new Vec3i(6, 0, 0), new Cell("minecraft:white_bed[facing=south,part=head]", null));

        JsonObject counts = JsonParser.parseString(ManifestExport.toJson(g, "Mixed"))
                .getAsJsonObject().getAsJsonObject("counts");
        assertEquals(1, counts.get("double_chests").getAsInt());
        assertEquals(2, counts.get("single_chests").getAsInt());
        assertEquals(4, counts.get("chest_blocks").getAsInt());
        assertEquals(108, counts.get("chest_slots").getAsInt());
        assertEquals(1, counts.get("beds").getAsInt());
        assertEquals(1, counts.get("bed_blocks").getAsInt());

        // Empty geometry has safe zeroed bounds
        JsonObject empty = JsonParser.parseString(ManifestExport.toJson(new Geometry(), "Empty")).getAsJsonObject();
        assertEquals(0, empty.get("block_count").getAsInt());
        assertEquals(JsonParser.parseString("[0,0,0]"), empty.getAsJsonObject("bounds").get("size"));
        assertEquals(JsonParser.parseString("[0,0,0]"), empty.getAsJsonObject("bounds").get("max"));
    }

    @Test void writeCompanionAndCliRunAndEvalWriteManifest(@TempDir Path dir) throws Exception {
        Geometry g = new Geometry();
        g.put(Vec3i.ZERO, new Cell("minecraft:stone", null));
        g.regions.add(new GraphEvaluator.Region(GraphEvaluator.roleMetadata("return", RegionRole.CLEAR),
                new Box(Vec3i.ZERO, new Vec3i(2, 2, 2))));

        Path litematic = dir.resolve("sample.litematic");
        dev.vitruvius.schematic.SchematicIo.writeLitematic(WorkbenchFiles.toSchematic(g, "sample", "Test"), litematic);
        assertTrue(Files.isRegularFile(litematic));
        assertFalse(Files.exists(ManifestExport.companionPath(litematic)));

        Path writtenCompanion = ManifestExport.writeCompanion(litematic, g, "sample", null);
        assertEquals(dir.resolve("sample.manifest.json"), writtenCompanion);
        assertTrue(Files.isRegularFile(writtenCompanion));

        Path explicitManifest = dir.resolve("custom.manifest.json");
        WorkbenchFiles.writeManifest(g, explicitManifest, "sample");
        assertTrue(Files.isRegularFile(explicitManifest));

        // CLI --manifest via eval
        AssemblyGraph graph = buildScaledBaseGraph(2);
        AssemblyIo.Lasm lasm = new AssemblyIo.Lasm("CliBase");
        lasm.graph = graph;
        Path lasmPath = dir.resolve("cli_base.lasm");
        AssemblyIo.write(lasm, lasmPath);

        Path cliManifest = dir.resolve("cli_eval.manifest.json");
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        int code = WorkbenchCli.run(
                new String[]{"eval", lasmPath.toString(), "--manifest", cliManifest.toString()},
                new ByteArrayInputStream(new byte[0]),
                new PrintStream(outBuf, true, StandardCharsets.UTF_8),
                new PrintStream(errBuf, true, StandardCharsets.UTF_8));
        assertEquals(0, code, errBuf.toString(StandardCharsets.UTF_8));
        assertTrue(Files.isRegularFile(cliManifest));

        JsonObject parsed = JsonParser.parseString(Files.readString(cliManifest)).getAsJsonObject();
        assertEquals(4, parsed.getAsJsonObject("counts").get("double_chests").getAsInt());
        assertEquals(216, parsed.getAsJsonObject("counts").get("chest_slots").getAsInt());
        assertEquals(2, parsed.getAsJsonArray("signs").size());
        assertEquals("STORIES: 2\nSLOTS: 216",
                parsed.getAsJsonArray("signs").get(0).getAsJsonObject().get("text").getAsString());

        // CLI --manifest via run
        Path runManifest = dir.resolve("cli_run.manifest.json");
        String runScript = """
                b = block block="minecraft:oak_wall_sign[facing=east]" signText="VAL: {1 + 2 * 3}"
                output b
                """;
        ByteArrayOutputStream runOut = new ByteArrayOutputStream();
        ByteArrayOutputStream runErr = new ByteArrayOutputStream();
        int runCode = WorkbenchCli.run(
                new String[]{"run", "-", "--manifest", runManifest.toString()},
                new ByteArrayInputStream(runScript.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(runOut, true, StandardCharsets.UTF_8),
                new PrintStream(runErr, true, StandardCharsets.UTF_8));
        assertEquals(0, runCode, runErr.toString(StandardCharsets.UTF_8));
        assertTrue(Files.isRegularFile(runManifest));
        JsonObject runParsed = JsonParser.parseString(Files.readString(runManifest)).getAsJsonObject();
        assertEquals("VAL: 7",
                runParsed.getAsJsonArray("signs").get(0).getAsJsonObject().get("text").getAsString());
    }
}
