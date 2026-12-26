package dev.vitruvius.editor.workbench;

import com.google.gson.JsonObject;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.workbench.Annotations.CheckSpec.Kind;
import dev.vitruvius.editor.workbench.AssemblyGraph.*;
import dev.vitruvius.editor.workbench.GraphEvaluator.*;
import dev.vitruvius.heavymatica.core.RegionRole;
import dev.vitruvius.mcp.McpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class StructuralValidationTest {
    private static final Sources NO_SOURCES = path -> { throw new IllegalArgumentException("Missing source " + path); };

    private static Geometry eval(AssemblyGraph g) {
        return new GraphEvaluator(g.copy(), NO_SOURCES).geometry(g.output);
    }

    private static AssemblyGraph graph(String script) {
        var g = new AssemblyGraph();
        g.output = g.add(Op.OUTPUT, "Assembly Output").id;
        GraphScript.run(g, script);
        g.validate();
        return g;
    }

    private static List<Diagnostic> validateWith(Geometry input, Kind kind, double minimum) {
        var g = new AssemblyGraph();
        var src = g.add(Op.SOURCE, "Fixture");
        src.path = "fixture";
        var check = g.add(Op.VALIDATE, "Check").wire("geometry", src);
        check.check.kind = kind;
        check.value = minimum;
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", check).id;
        return new GraphEvaluator(g, path -> input).geometry(g.output).notes.diagnostics;
    }

    private static void fill(Geometry g, int x0, int y0, int z0, int x1, int y1, int z1, String state) {
        for (int x = Math.min(x0, x1); x <= Math.max(x0, x1); x++)
            for (int y = Math.min(y0, y1); y <= Math.max(y0, y1); y++)
                for (int z = Math.min(z0, z1); z <= Math.max(z0, z1); z++)
                    g.put(new Vec3i(x, y, z), new Cell(state, null));
    }

    // ------------------------------------------------------------------ CheckSpec.Kind & GraphScript / Presets

    @Test void newCheckKindsStayNonCurveAndRoundTrip() {
        List<Kind> added = List.of(Kind.HEADROOM, Kind.FLOATING_BLOCKS, Kind.MERGE_OVERLAPS, Kind.BOT_SAFETY);
        for (Kind k : added) {
            assertFalse(k.curve(), k + " must not require a curve");
            assertFalse(k.report(), k + " must not be a report node");
            assertTrue(NodePresets.ALL.stream().anyMatch(p -> p.op() == Op.VALIDATE && p.label().equals(k.label)),
                    "Missing preset for " + k);
        }

        var g = graph("""
                b = block block=minecraft:stone
                v1 = validate geometry=b check.kind=headroom minimum=3
                v2 = validate geometry=v1 check.kind=floating_blocks
                v3 = validate geometry=v2 check.kind=merge_overlaps
                v4 = validate geometry=v3 check.kind=bot_safety minimum=2
                output v4
                """);
        String dumped = GraphScript.dump(g);
        var rebuilt = graph(dumped);
        assertEquals(Kind.HEADROOM, GraphOps.require(rebuilt, "V1").check.kind);
        assertEquals(3.0, GraphOps.require(rebuilt, "V1").value);
        assertEquals(Kind.FLOATING_BLOCKS, GraphOps.require(rebuilt, "V2").check.kind);
        assertEquals(Kind.MERGE_OVERLAPS, GraphOps.require(rebuilt, "V3").check.kind);
        assertEquals(Kind.BOT_SAFETY, GraphOps.require(rebuilt, "V4").check.kind);

        var jsonRoundTrip = AssemblyGraph.JSON.fromJson(AssemblyGraph.JSON.toJson(rebuilt), AssemblyGraph.class);
        jsonRoundTrip.validate();
        assertEquals(Kind.BOT_SAFETY, GraphOps.require(jsonRoundTrip, "V4").check.kind);
    }

    // ------------------------------------------------------------------ Exact overlap coordinate recording

    @Test void overlapPositionsAndNodeNamesAreRecordedAndCapped(@TempDir Path dir) throws Exception {
        // 20x20 slab overlapping another 20x20 slab = 400 overlaps, capped at 256 positions
        var g = new AssemblyGraph();
        var lower = g.add(Op.SHAPE, "LowerSlab");
        lower.vector = new Vec3d(20, 1, 20);
        lower.block = "minecraft:stone";
        var upper = g.add(Op.SHAPE, "UpperSlab");
        upper.vector = new Vec3d(20, 1, 20);
        upper.block = "minecraft:oak_planks";
        var merge = g.add(Op.MERGE, "Merge").wire("lower", lower).wire("upper", upper);
        var move = g.add(Op.TRANSFORM, "Lift").wire("geometry", merge);
        move.vector = new Vec3d(0, 5, 0);
        var validate = g.add(Op.VALIDATE, "OverlapCheck").wire("geometry", move);
        validate.check.kind = Kind.MERGE_OVERLAPS;
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", validate).id;

        var out = eval(g);
        assertEquals(400, out.overlaps);
        assertEquals(Geometry.MAX_OVERLAP_POSITIONS, out.overlapPositions.size());
        assertEquals(256, out.overlapPositions.size());
        assertTrue(out.overlapPositions.stream().allMatch(p -> p.y() == 5), "overlaps shifted with transform");
        assertEquals("LowerSlab vs UpperSlab", out.overlapNodes.get(new Vec3i(0, 5, 0)));
        assertEquals(1, out.notes.diagnostics.size());
        assertEquals("400 merge overlaps", out.notes.diagnostics.getFirst().title());
        assertTrue(out.notes.diagnostics.getFirst().message().contains("LowerSlab vs UpperSlab"));
        assertEquals(256, out.notes.diagnostics.getFirst().positions().size());

        // Repeated collisions at the same coordinate increment overlaps count without duplicating coordinates
        var dup = graph("""
                a = block name=BaseStone block=minecraft:stone
                b = block name=MidGlass block=minecraft:glass
                c = block name=TopOak block=minecraft:oak_planks
                m1 = merge upper=b lower=a
                m2 = merge upper=c lower=m1
                output m2
                """);
        var dupOut = eval(dup);
        assertEquals(2, dupOut.overlaps);
        assertEquals(List.of(Vec3i.ZERO), dupOut.overlapPositions);
        assertEquals("MidGlass vs TopOak", dupOut.overlapNodes.get(Vec3i.ZERO));

        // MCP inspect_blocks & preview expose overlap_positions and overlap_nodes
        var host = new WorkbenchToolsTest.FakeHost();
        host.root = dup;
        host.flag = dup.output;
        var server = new McpServer("vitruvius", "test", WorkbenchTools.INSTRUCTIONS);
        new WorkbenchTools(host).register(server);
        var inspectReq = com.google.gson.JsonParser.parseString(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"inspect_blocks\",\"arguments\":{\"y\":0}}}")
                .getAsJsonObject();
        String inspectText = server.handle(inspectReq).getAsJsonObject().getAsJsonObject("result")
                .getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString();
        assertTrue(inspectText.contains("overlap_positions=[0,0,0]"), inspectText);
        assertTrue(inspectText.contains("MidGlass vs TopOak"), inspectText);

        // CLI eval prints overlaps and overlap_positions
        Path lasm = dir.resolve("overlap.lasm");
        var doc = new AssemblyIo.Lasm("Overlap");
        doc.graph = dup;
        AssemblyIo.write(doc, lasm);
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        int code = WorkbenchCli.run(new String[]{"eval", lasm.toString()},
                new ByteArrayInputStream(new byte[0]),
                new PrintStream(outBuf, true, StandardCharsets.UTF_8),
                new PrintStream(errBuf, true, StandardCharsets.UTF_8));
        assertEquals(0, code, errBuf.toString(StandardCharsets.UTF_8));
        String cliOut = outBuf.toString(StandardCharsets.UTF_8);
        assertTrue(cliOut.contains("overlaps=2"), cliOut);
        assertTrue(cliOut.contains("overlap_positions: [0,0,0 (MidGlass vs TopOak)]"), cliOut);
    }

    // ------------------------------------------------------------------ HEADROOM

    @Test void stairRampHeadroomConflictOneBlockVsFiveBlockGap() {
        // 1-block gap above stair (stair at y=1, air at y=2, ceiling at y=3) -> conflict!
        Geometry cramped = new Geometry();
        fill(cramped, 0, 0, 0, 4, 0, 2, "minecraft:stone");
        cramped.put(new Vec3i(1, 1, 1), new Cell("minecraft:stone_stairs[facing=east,half=bottom]", null));
        cramped.put(new Vec3i(2, 1, 1), new Cell("minecraft:stone", null));
        cramped.put(new Vec3i(2, 2, 1), new Cell("minecraft:stone_stairs[facing=east,half=bottom]", null));
        fill(cramped, 1, 3, 1, 1, 3, 1, "minecraft:stone"); // 1 clear block at (1, 2, 1) above stair at (1, 1, 1)

        var bad = validateWith(cramped, Kind.HEADROOM, 2);
        assertFalse(bad.isEmpty(), "1-block stair gap must be flagged");
        assertTrue(bad.stream().anyMatch(d -> d.positions().contains(new Vec3d(1, 1, 1))), bad.toString());

        // 5-block gap above stair (stair at y=1, air y=2..6, ceiling at y=7) -> clean!
        Geometry roomy = new Geometry();
        fill(roomy, 0, 0, 0, 4, 0, 2, "minecraft:stone");
        roomy.put(new Vec3i(1, 1, 1), new Cell("minecraft:stone_stairs[facing=east,half=bottom]", null));
        roomy.put(new Vec3i(2, 1, 1), new Cell("minecraft:stone", null));
        roomy.put(new Vec3i(2, 2, 1), new Cell("minecraft:stone_stairs[facing=east,half=bottom]", null));
        fill(roomy, 1, 7, 1, 2, 8, 1, "minecraft:stone"); // 5 clear blocks above (1,1,1), 4 above (2,2,1)

        var good = validateWith(roomy, Kind.HEADROOM, 2);
        assertTrue(good.isEmpty(), "5-block stair gap should pass: " + good);
        assertTrue(validateWith(roomy, Kind.BOT_SAFETY, 2).isEmpty(), "5-block stair gap should pass BOT_SAFETY");
    }

    @Test void headroomFlagsLowCeilingsAndIgnoresWallsChestsAndNonSolidDecor() {
        Geometry geo = new Geometry();
        // 3x3 floor at y=0, walls at x=0 (y=1..3), non-solid torch/sign/rail on floor, ceiling at y=3 (2 clear -> OK)
        fill(geo, 0, 0, 0, 2, 0, 2, "minecraft:stone_bricks");
        fill(geo, 0, 1, 0, 0, 3, 2, "minecraft:stone_bricks");
        fill(geo, 0, 3, 0, 2, 3, 2, "minecraft:stone_bricks");
        geo.put(new Vec3i(1, 1, 1), new Cell("minecraft:torch", null));
        geo.put(new Vec3i(2, 1, 1), new Cell("minecraft:rail", null));
        geo.put(new Vec3i(1, 2, 0), new Cell("minecraft:oak_wall_sign[facing=south]", null));
        // Decorative upside-down arch stair at y=2 under ceiling y=3
        geo.put(new Vec3i(2, 2, 2), new Cell("minecraft:stone_brick_stairs[facing=west,half=top]", null));
        // Wait: (2, 0, 2) below upside-down stair at (2, 2, 2) has only 1 clear block at (2,1,2) -> expect (2,0,2) flagged, NOT (2,2,2)!
        var archHit = validateWith(geo, Kind.HEADROOM, 2);
        assertEquals(1, archHit.size());
        assertEquals(List.of(new Vec3d(2, 0, 2)), archHit.getFirst().positions(), "floor under arch flagged, not top-half arch stair");

        geo.blocks.remove(new Vec3i(2, 2, 2));
        assertTrue(validateWith(geo, Kind.HEADROOM, 2).isEmpty(), "2 clear blocks + torch/rail/sign should pass");

        // Minimum = 3 requires 3 clear blocks -> 2 clear floor fails
        var need3 = validateWith(geo, Kind.HEADROOM, 3);
        assertEquals(1, need3.size());
        assertTrue(need3.getFirst().blocks());

        // Chest stack top (1 gap above chest) is not treated as a walkable floor
        Geometry storage = new Geometry();
        fill(storage, 0, 0, 0, 2, 0, 2, "minecraft:stone");
        fill(storage, 1, 1, 1, 1, 2, 1, "minecraft:chest[facing=south]");
        fill(storage, 0, 4, 0, 2, 4, 2, "minecraft:stone"); // 3 clear over floor, 1 over chest
        assertTrue(validateWith(storage, Kind.HEADROOM, 2).isEmpty());
    }

    // ------------------------------------------------------------------ FLOATING_BLOCKS

    @Test void torchInsideWallAndFloatingConflictTest() {
        // 1) Floating standing torch and floating wall_torch
        Geometry floating = new Geometry();
        fill(floating, 0, 0, 0, 2, 0, 2, "minecraft:stone");
        floating.put(new Vec3i(0, 2, 0), new Cell("minecraft:torch", null)); // air at y=1
        floating.put(new Vec3i(1, 2, 1), new Cell("minecraft:wall_torch[facing=east]", null)); // no wall at (0,2,1)
        floating.put(new Vec3i(2, 1, 2), new Cell("minecraft:torch", null)); // valid torch on stone (2,0,2)
        // Wall torch facing INTO wall at (2, 1, 0) instead of away -> missing support behind at (0, 1, 0)
        fill(floating, 2, 1, 0, 2, 2, 0, "minecraft:stone");
        floating.put(new Vec3i(1, 1, 0), new Cell("minecraft:wall_torch[facing=east]", null)); // wall is east, behind is west (0,1,0) air!

        var found = validateWith(floating, Kind.FLOATING_BLOCKS, 0);
        assertEquals(1, found.size());
        List<Vec3d> pts = found.getFirst().positions();
        assertTrue(pts.contains(new Vec3d(0, 2, 0)), "floating standing torch");
        assertTrue(pts.contains(new Vec3d(1, 2, 1)), "floating wall torch");
        assertTrue(pts.contains(new Vec3d(1, 1, 0)), "backwards wall torch missing support behind");
        assertFalse(pts.contains(new Vec3d(2, 1, 2)), "supported torch must not be flagged");

        // 2) Torch inside wall via merge -> MERGE_OVERLAPS + HEADROOM detect collision
        var g = graph("""
                wall = shape shape=box size=[1,3,3] block=minecraft:stone_bricks
                torch = block block=minecraft:torch
                t_pos = transform geometry=torch offset=[0,1,1]
                merged = merge upper=t_pos lower=wall
                c1 = validate geometry=merged check.kind=merge_overlaps
                c2 = validate geometry=c1 check.kind=headroom
                output c2
                """);
        var out = eval(g);
        assertEquals(1, out.overlaps);
        assertEquals(List.of(new Vec3i(0, 1, 1)), out.overlapPositions);
        assertTrue(out.notes.diagnostics.stream().anyMatch(d -> d.id().equals("merge-overlaps")
                && d.positions().contains(new Vec3d(0, 1, 1))), out.notes.diagnostics.toString());
        assertTrue(out.notes.diagnostics.stream().anyMatch(d -> d.id().equals("headroom-floor")
                && d.positions().contains(new Vec3d(0, 0, 1))), out.notes.diagnostics.toString());
    }

    @Test void floatingBlocksChecksSignsBedsChestsAndDoors() {
        Geometry valid = new Geometry();
        fill(valid, 0, 0, 0, 6, 0, 4, "minecraft:stone");
        fill(valid, 0, 1, 0, 0, 2, 4, "minecraft:stone"); // west wall at x=0
        valid.put(new Vec3i(1, 1, 1), new Cell("minecraft:oak_wall_sign[facing=east]", null)); // attaches to x=0
        valid.put(new Vec3i(2, 1, 1), new Cell("minecraft:oak_sign[rotation=0]", null));
        valid.put(new Vec3i(3, 1, 1), new Cell("minecraft:red_bed[facing=east,part=foot]", null));
        valid.put(new Vec3i(4, 1, 1), new Cell("minecraft:red_bed[facing=east,part=head]", null));
        valid.put(new Vec3i(5, 1, 1), new Cell("minecraft:chest[facing=south]", null));
        valid.put(new Vec3i(5, 2, 1), new Cell("minecraft:chest[facing=south]", null)); // stacked chest
        valid.put(new Vec3i(6, 1, 1), new Cell("minecraft:oak_wall_sign[facing=east]", null)); // sign attached to chest at x=5
        valid.put(new Vec3i(3, 1, 3), new Cell("minecraft:oak_door[facing=north,half=lower]", null));
        valid.put(new Vec3i(3, 2, 3), new Cell("minecraft:oak_door[facing=north,half=upper]", null));
        assertTrue(validateWith(valid, Kind.FLOATING_BLOCKS, 0).isEmpty(), "valid supported blocks should pass");

        Geometry broken = new Geometry();
        broken.put(new Vec3i(1, 2, 1), new Cell("minecraft:oak_wall_sign[facing=east]", null));
        broken.put(new Vec3i(2, 2, 1), new Cell("minecraft:oak_sign[rotation=0]", null));
        broken.put(new Vec3i(3, 2, 1), new Cell("minecraft:red_bed[facing=east,part=foot]", null));
        broken.put(new Vec3i(4, 2, 1), new Cell("minecraft:chest[facing=north]", null));
        broken.put(new Vec3i(5, 2, 1), new Cell("minecraft:oak_door[facing=north,half=lower]", null));
        broken.put(new Vec3i(6, 2, 1), new Cell("minecraft:oak_door[facing=north,half=upper]", null)); // missing lower half

        var found = validateWith(broken, Kind.FLOATING_BLOCKS, 0);
        assertEquals(4, found.size(), "expected sign, bed, chest, door diagnostics: " + found);
        assertTrue(found.stream().anyMatch(d -> d.id().equals("floating-sign") && d.positions().size() == 2));
        assertTrue(found.stream().anyMatch(d -> d.id().equals("floating-bed") && d.positions().size() == 1));
        assertTrue(found.stream().anyMatch(d -> d.id().equals("floating-chest") && d.positions().size() == 1));
        assertTrue(found.stream().anyMatch(d -> d.id().equals("floating-door") && d.positions().size() == 2));
    }

    // ------------------------------------------------------------------ BOT_SAFETY (Manhattan preset)

    @Test void botSafetyFlagsDoorsTrapdoorsClosedGatesSlabJumpsHazardsChestReachAndDumpAreas() {
        Geometry bad = new Geometry();
        fill(bad, 0, 0, 0, 12, 0, 6, "minecraft:stone");
        // Door
        bad.put(new Vec3i(1, 1, 1), new Cell("minecraft:oak_door[facing=north,half=lower]", null));
        bad.put(new Vec3i(1, 2, 1), new Cell("minecraft:oak_door[facing=north,half=upper]", null));
        // Trapdoor
        bad.put(new Vec3i(2, 1, 1), new Cell("minecraft:oak_trapdoor[facing=north,open=false]", null));
        // Closed fence gate
        bad.put(new Vec3i(3, 1, 1), new Cell("minecraft:oak_fence_gate[facing=north,open=false]", null));
        // 1.5-block jump: bottom slab at y=1 adjacent to full block at y=2
        bad.put(new Vec3i(4, 1, 1), new Cell("minecraft:stone_slab[type=bottom]", null));
        bad.put(new Vec3i(5, 2, 1), new Cell("minecraft:stone", null));
        // Hard hazards: lava, fire, cactus, campfire
        bad.put(new Vec3i(6, 1, 1), new Cell("minecraft:lava", null));
        bad.put(new Vec3i(7, 1, 1), new Cell("minecraft:fire", null));
        bad.put(new Vec3i(8, 1, 1), new Cell("minecraft:cactus", null));
        bad.put(new Vec3i(9, 1, 1), new Cell("minecraft:campfire", null));
        // 5-high chest stack -> top chest reach 4.5 > 3.5 blocks
        fill(bad, 10, 1, 1, 10, 5, 1, "minecraft:chest[facing=south]");
        // Oversized dumpAreas region: 32 x 65 x 32 = 66,560 > 65,536
        JsonObject dumpMeta = new JsonObject();
        dumpMeta.addProperty("name", "dumpAreas");
        dumpMeta.addProperty("role", RegionRole.FILL.name());
        bad.regions.add(new Region(dumpMeta, new Box(new Vec3i(0, 0, 0), new Vec3i(32, 65, 32))));

        var found = validateWith(bad, Kind.BOT_SAFETY, 2);
        Set<String> ids = new HashSet<>();
        for (Diagnostic d : found) ids.add(d.id());
        assertTrue(ids.contains("bot-doors"), ids.toString());
        assertTrue(ids.contains("bot-trapdoors"), ids.toString());
        assertTrue(ids.contains("bot-closed-gates"), ids.toString());
        assertTrue(ids.contains("bot-slab-jumps"), ids.toString());
        assertTrue(ids.contains("bot-hazards"), ids.toString());
        assertTrue(ids.contains("bot-chest-reach"), ids.toString());
        assertTrue(ids.contains("bot-dump-area-0"), ids.toString());

        var hazardDiag = found.stream().filter(d -> d.id().equals("bot-hazards")).findFirst().orElseThrow();
        assertEquals(4, hazardDiag.positions().size());
        Geometry blocked = new Geometry();
        blocked.notes.diagnostics.addAll(found);
        assertNotNull(Diagnostic.blockReason(blocked));

        // 4-high chest stack on a 1-block pedestal adjacent to floor at y=0 (feet at y=1, top chest center y=5.5 -> reach 4.5 > 3.5)
        Geometry pedestal = new Geometry();
        fill(pedestal, 0, 0, 0, 3, 0, 2, "minecraft:stone");
        pedestal.put(new Vec3i(2, 1, 1), new Cell("minecraft:stone", null));
        fill(pedestal, 2, 2, 1, 2, 5, 1, "minecraft:chest[facing=west]");
        assertTrue(validateWith(pedestal, Kind.BOT_SAFETY, 2).stream().anyMatch(d -> d.id().equals("bot-chest-reach")));
    }

    @Test void botSafetyNegativeCasesPassCleanly() {
        Geometry safe = new Geometry();
        // Clean 12x1x8 floor at y=0
        fill(safe, 0, 0, 0, 11, 0, 7, "minecraft:stone_bricks");
        // Open fence gate (allowed)
        safe.put(new Vec3i(1, 1, 1), new Cell("minecraft:oak_fence_gate[facing=north,open=true]", null));
        // Bottom slab -> same-Y full block (0.5-block step, allowed)
        safe.put(new Vec3i(2, 1, 1), new Cell("minecraft:stone_slab[type=bottom]", null));
        safe.put(new Vec3i(3, 1, 1), new Cell("minecraft:stone", null));
        // Top slab -> +1 full block (1.0-block jump, allowed)
        safe.put(new Vec3i(4, 1, 1), new Cell("minecraft:stone_slab[type=top]", null));
        fill(safe, 5, 1, 1, 5, 2, 1, "minecraft:stone");
        // Bottom slab next to a 2-high wall (separated from (5,2,1); wall, not a jumpable step)
        safe.put(new Vec3i(8, 1, 1), new Cell("minecraft:stone_slab[type=bottom]", null));
        fill(safe, 9, 1, 1, 9, 3, 1, "minecraft:stone");
        // 4-high chest stack -> vertical reach = 3.5 <= 3.5 (allowed) with 2-wide open aisle in front
        fill(safe, 1, 1, 4, 2, 4, 4, "minecraft:chest[facing=south]");
        // Exact limit dumpAreas: 32 x 64 x 32 = 65,536 (allowed)
        JsonObject dumpMeta = new JsonObject();
        dumpMeta.addProperty("name", "dumpAreas");
        dumpMeta.addProperty("role", RegionRole.FILL.name());
        safe.regions.add(new Region(dumpMeta, new Box(new Vec3i(0, 0, 0), new Vec3i(32, 64, 32))));
        // Non-dump DIG region > 65,536 (not a dumpArea)
        JsonObject digMeta = new JsonObject();
        digMeta.addProperty("name", "Quarry");
        digMeta.addProperty("role", RegionRole.DIG.name());
        safe.regions.add(new Region(digMeta, new Box(new Vec3i(0, 0, 0), new Vec3i(40, 60, 40))));

        // Open-top courtyard perimeter wall (4 high) around a safe floor must not be flagged as drop hazard
        Geometry walled = new Geometry();
        fill(walled, 0, 0, 0, 5, 0, 5, "minecraft:stone_bricks");
        for (int i = 0; i <= 5; i++) {
            fill(walled, i, 1, 0, i, 4, 0, "minecraft:stone_bricks");
            fill(walled, i, 1, 5, i, 4, 5, "minecraft:stone_bricks");
            fill(walled, 0, 1, i, 0, 4, i, "minecraft:stone_bricks");
            fill(walled, 5, 1, i, 5, 4, i, "minecraft:stone_bricks");
        }
        assertTrue(validateWith(walled, Kind.BOT_SAFETY, 2).isEmpty(), "Open-top courtyard walls must pass: " + validateWith(walled, Kind.BOT_SAFETY, 2));

        var found = validateWith(safe, Kind.BOT_SAFETY, 2);
        assertTrue(found.isEmpty(), "Clean bot-safe build must produce 0 diagnostics, got: " + found);
    }

    @Test void botSafetyChecksStairHeadroomDropHazardsAislesAndRespectsSeverityGate() {
        Geometry g = new Geometry();
        // Upper floor at y=6 with unguarded hole over lower floor at y=0 (drop = 6 >= 4)
        fill(g, 0, 0, 0, 6, 0, 6, "minecraft:stone");
        fill(g, 2, 6, 0, 6, 6, 6, "minecraft:stone");
        g.blocks.remove(new Vec3i(4, 6, 3));
        // Stair at x=1 with 2 clear blocks (fails BOT_SAFETY >= 3, passes HEADROOM minimum=2)
        g.put(new Vec3i(1, 1, 1), new Cell("minecraft:stone_stairs[facing=east,half=bottom]", null));
        g.put(new Vec3i(1, 4, 1), new Cell("minecraft:stone", null)); // clear = 2 (y=2, 3)
        // Pinched 1-wide chest aisle at z=3 between facing chests at z=2 and z=4
        g.put(new Vec3i(5, 1, 2), new Cell("minecraft:chest[facing=south]", null));
        g.put(new Vec3i(5, 1, 4), new Cell("minecraft:chest[facing=north]", null));

        assertTrue(validateWith(g, Kind.HEADROOM, 2).isEmpty(), "2 clear blocks passes HEADROOM=2");
        var bot = validateWith(g, Kind.BOT_SAFETY, 2);
        Set<String> ids = new HashSet<>();
        for (Diagnostic d : bot) ids.add(d.id());
        assertTrue(ids.contains("headroom-stairs"), ids.toString());
        assertTrue(ids.contains("bot-drops"), ids.toString());
        assertTrue(ids.contains("bot-aisles"), ids.toString());

        // Check severity=WARNING & Validation Gate NEVER allow placement
        var graph = new AssemblyGraph();
        var src = graph.add(Op.SOURCE, "Fixture");
        src.path = "fixture";
        var check = graph.add(Op.VALIDATE, "BotCheck").wire("geometry", src);
        check.check.kind = Kind.BOT_SAFETY;
        check.check.severity = Diagnostic.Severity.WARNING;
        var gate = graph.add(Op.VALIDATION_GATE, "Gate").wire("geometry", check);
        graph.output = graph.add(Op.OUTPUT, "Out").wire("geometry", gate).id;
        Geometry warned = new GraphEvaluator(graph, path -> g).geometry(graph.output);
        assertFalse(warned.notes.diagnostics.isEmpty());
        assertTrue(warned.notes.diagnostics.stream().allMatch(d -> d.severity() == Diagnostic.Severity.WARNING));
        assertNull(Diagnostic.blockReason(warned), "warnings should not block placement when gate=ERRORS");
    }
}
