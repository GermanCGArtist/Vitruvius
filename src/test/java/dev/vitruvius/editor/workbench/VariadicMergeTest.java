package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.io.AssemblyIo;
import org.junit.jupiter.api.Test;

import java.util.*;

import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static dev.vitruvius.editor.workbench.GraphEvaluator.*;
import static org.junit.jupiter.api.Assertions.*;

class VariadicMergeTest {
    private static GraphEvaluator eval(AssemblyGraph g) {
        return new GraphEvaluator(g, path -> { throw new IllegalArgumentException("Missing source " + path); });
    }

    private static Node blockAt(AssemblyGraph g, String name, String block, int x, int y, int z) {
        Node b = g.add(Op.BLOCK, name);
        b.block = block;
        if (x == 0 && y == 0 && z == 0) return b;
        Node t = g.add(Op.TRANSFORM, name + " move").wire("geometry", b);
        t.vector = new Vec3d(x, y, z);
        return t;
    }

    @Test void legacyBinaryMergeAndJsonDeserializationStayCompatible() throws Exception {
        String legacyJson = """
                {
                  "format": 2,
                  "name": "Legacy",
                  "graph": {
                    "version": 1,
                    "nodes": [
                      {"id": "a", "op": "BLOCK", "name": "Base", "block": "minecraft:stone", "inputs": {}},
                      {"id": "b", "op": "BLOCK", "name": "Top", "block": "minecraft:gold_block", "inputs": {}},
                      {"id": "m", "op": "MERGE", "name": "Merge", "inputs": {"lower": "a", "upper": "b"}},
                      {"id": "o", "op": "OUTPUT", "name": "Output", "inputs": {"geometry": "m"}}
                    ],
                    "output": "o"
                  },
                  "nodes": []
                }
                """;
        AssemblyIo.Lasm doc = AssemblyIo.fromJson(legacyJson);
        Node merge = doc.graph.find("m");
        assertEquals(0, merge.mergeInputs);
        assertEquals(List.of("upper", "lower", "mask"), merge.sockets());
        Geometry geo = eval(doc.graph).geometry(doc.graph.output);
        assertEquals("minecraft:gold_block", geo.blocks.get(Vec3i.ZERO).state());
        assertEquals(1, geo.overlaps);
        assertEquals(Map.of(Vec3i.ZERO, "Top"), geo.winners);

        String dumped = GraphScript.dump(doc.graph);
        assertFalse(dumped.contains("mergeInputs"), dumped);
        assertTrue(dumped.contains("upper=") && dumped.contains("lower="), dumped);
        assertFalse(GraphScript.dump(Examples.find("tower").graph()).contains("mergeInputs"));
    }

    @Test void eightInputVariadicMergePrecedenceOverlapsCutsAndTopLayerMask() {
        var g = new AssemblyGraph();
        var n0 = g.add(Op.BLOCK, "N0"); n0.block = "minecraft:stone";
        var n1 = blockAt(g, "N1", "minecraft:oak_planks", 1, 0, 0);
        var n2 = g.add(Op.BLOCK, "N2"); n2.block = "minecraft:dirt";
        var n3 = g.add(Op.EDIT, "N3");
        n3.edits.add(new Stroke(new Vec3i(1, 0, 0), ""));
        n3.edits.add(new Stroke(new Vec3i(2, 0, 0), "minecraft:bricks"));
        var n4 = blockAt(g, "N4", "minecraft:glass", 3, 0, 0);
        var n5 = g.add(Op.BLOCK, "N5"); n5.block = "minecraft:iron_block";
        var n6 = blockAt(g, "N6", "minecraft:cobblestone", 2, 0, 0);
        var n7 = g.add(Op.ARRAY, "N7").wire("geometry", blockAt(g, "TopSrc", "minecraft:diamond_block", 0, 0, 0));
        n7.count = 2; n7.vector = new Vec3d(2, 0, 0); // (0,0,0) and (2,0,0)
        n7.name = "N7";
        var mask = blockAt(g, "Mask", "minecraft:white_wool", 2, 0, 0); // only (2,0,0) allowed for topmost layer

        var merge = g.add(Op.MERGE, "Variadic8");
        merge.mergeInputs = 8;
        merge.wire("in0", n0).wire("in1", n1).wire("in2", n2).wire("in3", n3)
                .wire("in4", n4).wire("in5", n5).wire("in6", n6).wire("in7", n7)
                .wire("mask", mask);
        g.output = g.add(Op.OUTPUT, "Output").wire("geometry", merge).id;

        Geometry geo = eval(g).geometry(g.output);
        // (0,0,0): N0(stone) -> N2(dirt) -> N5(iron_block); N7 is blocked by mask at (0,0,0)
        assertEquals("minecraft:iron_block", geo.blocks.get(Vec3i.ZERO).state());
        assertEquals("N5", geo.winners.get(Vec3i.ZERO));
        // (1,0,0): N1 placed, then N3 erased it -> cut survives
        assertNull(geo.blocks.get(new Vec3i(1, 0, 0)));
        assertTrue(geo.cuts.contains(new Vec3i(1, 0, 0)));
        // (2,0,0): N3(bricks) -> N6(cobblestone) -> N7(diamond_block, allowed by mask)
        assertEquals("minecraft:diamond_block", geo.blocks.get(new Vec3i(2, 0, 0)).state());
        assertEquals("N7", geo.winners.get(new Vec3i(2, 0, 0)));
        // (3,0,0): N4(glass) uncontested
        assertEquals("minecraft:glass", geo.blocks.get(new Vec3i(3, 0, 0)).state());
        assertNull(geo.winners.get(new Vec3i(3, 0, 0)));
        // Overlaps: N2@0 (1), N5@0 (2), N6@2 (3), N7@2 (4)
        assertEquals(4, geo.overlaps);

        // Invert mask: N7 now applies at (0,0,0) and is skipped at (2,0,0)
        merge.invertMask = true;
        Geometry inv = eval(g).geometry(g.output);
        assertEquals("minecraft:diamond_block", inv.blocks.get(Vec3i.ZERO).state());
        assertEquals("N7", inv.winners.get(Vec3i.ZERO));
        assertEquals("minecraft:cobblestone", inv.blocks.get(new Vec3i(2, 0, 0)).state());
        assertEquals("N6 move", inv.winners.get(new Vec3i(2, 0, 0)));
    }

    @Test void skipsUnwiredSlotsAndMapsMaskToTopmostWiredLayer() {
        var g = new AssemblyGraph();
        var b0 = g.add(Op.BLOCK, "B0"); b0.block = "minecraft:stone";
        var b2 = g.add(Op.BLOCK, "B2"); b2.block = "minecraft:emerald_block";
        var mask = blockAt(g, "Mask", "minecraft:glass", 5, 0, 0); // does NOT contain (0,0,0)
        var merge = g.add(Op.MERGE, "Sparse");
        merge.mergeInputs = 5;
        merge.wire("in1", b0).wire("in3", b2).wire("mask", mask); // in0, in2, in4 unwired
        g.output = g.add(Op.OUTPUT, "Output").wire("geometry", merge).id;

        Geometry geo = eval(g).geometry(g.output);
        assertEquals("minecraft:stone", geo.blocks.get(Vec3i.ZERO).state());
        assertEquals(0, geo.overlaps);
    }

    @Test void promotesGrowsReordersTrimsAndCapsAtMaxInputs() {
        var g = new AssemblyGraph();
        var a = g.add(Op.BLOCK, "A"); a.block = "minecraft:stone";
        var b = g.add(Op.BLOCK, "B"); b.block = "minecraft:oak_planks";
        var c = g.add(Op.BLOCK, "C"); c.block = "minecraft:gold_block";
        var d = g.add(Op.BLOCK, "D"); d.block = "minecraft:iron_block";
        var merge = g.add(Op.MERGE, "Merge").wire("lower", a).wire("upper", b);

        // Side-effect-free socketFor check on full binary MERGE
        assertEquals("in2", GraphEdits.socketFor(merge, Type.GEOMETRY));
        assertEquals(0, merge.mergeInputs);
        assertTrue(merge.inputs.containsKey("lower"));
        assertTrue(merge.inputs.containsKey("upper"));

        // GraphEdits.link promotes lower->in0, upper->in1, new->in2
        assertTrue(GraphEdits.link(g, c, merge));
        assertEquals(3, merge.mergeInputs);
        assertEquals(a.id, merge.inputs.get("in0"));
        assertEquals(b.id, merge.inputs.get("in1"));
        assertEquals(c.id, merge.inputs.get("in2"));
        assertFalse(merge.inputs.containsKey("lower"));
        assertFalse(merge.inputs.containsKey("upper"));

        // GraphOps.wire with null grows to in3; targeting "Input 5" grows to 6
        assertEquals("in3", GraphOps.wire(g, d, 0, merge, null));
        assertEquals(4, merge.mergeInputs);
        var f = g.add(Op.BLOCK, "F");
        assertEquals("in5", GraphOps.wire(g, f, 0, merge, "Input 5"));
        assertEquals(6, merge.mergeInputs);
        assertEquals("Input 5", merge.socketLabel("in5"));

        // Removing F cleanly trims trailing unused in4 and in5 -> back to 4
        GraphEdits.remove(g, List.of(f));
        assertEquals(4, merge.mergeInputs);

        // Reorder up/down
        assertFalse(MergeInputs.moveInput(merge, 0, -1));
        assertFalse(MergeInputs.moveInput(merge, 3, 1));
        assertTrue(MergeInputs.moveInput(merge, 3, -1)); // swap in2 (c) and in3 (d)
        assertEquals(d.id, merge.inputs.get("in2"));
        assertEquals(c.id, merge.inputs.get("in3"));

        // Cap at MAX_MERGE_INPUTS = 32
        for (int i = 4; i < MAX_MERGE_INPUTS; i++) {
            var layer = blockAt(g, "L" + i, "minecraft:stone", i, 0, 0);
            assertEquals("in" + i, GraphOps.wire(g, layer, 0, merge, null));
        }
        assertEquals(MAX_MERGE_INPUTS, merge.mergeInputs);
        assertEquals(MAX_MERGE_INPUTS + 1, merge.sockets().size());
        assertNull(GraphEdits.socketFor(merge, Type.GEOMETRY));
        var extra = g.add(Op.BLOCK, "Extra");
        assertFalse(GraphEdits.link(g, extra, merge));
        assertThrows(IllegalArgumentException.class, () -> GraphOps.wire(g, extra, 0, merge, null));
        assertThrows(IllegalArgumentException.class, () -> GraphOps.wire(g, extra, 0, merge, "in32"));

        g.output = g.add(Op.OUTPUT, "Output").wire("geometry", merge).id;
        g.validate();
        assertEquals(MAX_MERGE_INPUTS - 3, eval(g).geometry(g.output).blocks.size());
    }

    @Test void graphScriptSupportsPositionalListAndExplicitVariadicSyntaxAndRoundTrips() {
        AssemblyGraph g = new AssemblyGraph();
        g.output = g.add(Op.OUTPUT, "Assembly Output").id;
        GraphScript.run(g, """
                b0 = block block=minecraft:stone
                b1 = block block=minecraft:oak_planks
                b2 = block block=minecraft:dirt
                b3 = block block=minecraft:bricks
                b4 = block block=minecraft:glass
                b5 = block block=minecraft:iron_block
                b6 = block block=minecraft:gold_block
                b7 = block block=minecraft:diamond_block
                msk = transform geometry=b0 offset=[1,0,0]
                m_pos = merge name="X" b0 b1 b2 b3
                m_list = merge name="List Merge" inputs=[b0, b1, b2, b3, b4, b5, b6, b7] mask=msk invertMask=true
                m_legacy = merge upper=b1 lower=b0
                set m_legacy in2=b2
                outer = merge inputs=[m_pos, m_list, m_legacy]
                output outer
                """);
        g.validate();
        Node mPos = GraphOps.require(g, "X");
        assertEquals(4, mPos.mergeInputs);
        assertEquals("minecraft:bricks", eval(g).geometry(mPos.id).blocks.get(Vec3i.ZERO).state());

        Node mList = GraphOps.require(g, "List Merge");
        assertEquals(8, mList.mergeInputs);
        assertTrue(mList.invertMask);
        assertEquals("minecraft:diamond_block", eval(g).geometry(mList.id).blocks.get(Vec3i.ZERO).state());

        Node mLegacyPromoted = GraphOps.require(g, "M legacy");
        assertEquals(3, mLegacyPromoted.mergeInputs);
        assertEquals("minecraft:dirt", eval(g).geometry(mLegacyPromoted.id).blocks.get(Vec3i.ZERO).state());

        // Round-trip through GraphScript.dump()
        String dumped = GraphScript.dump(g, g.output);
        assertTrue(dumped.contains("mergeInputs=8"), dumped);
        AssemblyGraph rebuilt = new AssemblyGraph();
        rebuilt.output = rebuilt.add(Op.OUTPUT, "Assembly Output").id;
        GraphScript.run(rebuilt, dumped);
        rebuilt.validate();

        Geometry expected = eval(g).geometry(g.output);
        Geometry actual = eval(rebuilt).geometry(rebuilt.output);
        assertEquals(expected.blocks, actual.blocks, "Dumped:\n" + dumped);
        assertEquals(expected.winners, actual.winners, "Dumped:\n" + dumped);
        assertEquals(expected.overlaps, actual.overlaps, "Dumped:\n" + dumped);
        assertEquals(expected.cuts, actual.cuts, "Dumped:\n" + dumped);

        String redumped = GraphScript.dump(rebuilt, rebuilt.output);
        assertEquals(dumped, redumped);
    }

    @Test void repairsClampsAndRejectsInvalidMergeGraphs() {
        var g = new AssemblyGraph();
        var a = g.add(Op.BLOCK, "A");
        var b = g.add(Op.BLOCK, "B");
        var m = g.add(Op.MERGE, "M").wire("lower", a).wire("upper", b);
        m.mergeInputs = 1; // invalid variadic count -> repaired to 2 and migrated
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", m).id;
        g.validate();
        assertEquals(2, m.mergeInputs);
        assertEquals(a.id, m.inputs.get("in0"));
        assertEquals(b.id, m.inputs.get("in1"));

        m.mergeInputs = 99;
        g.validate();
        assertEquals(MAX_MERGE_INPUTS, m.mergeInputs);

        // Invalid wire index above cap still fails validation
        m.inputs.put("in32", a.id);
        assertThrows(IllegalArgumentException.class, g::validate);
    }

    @Test void appendSlotDuplicateDissolveAndLasmJsonRoundTrip() throws Exception {
        var g = new AssemblyGraph();
        var a = g.add(Op.BLOCK, "Block A"); a.block = "minecraft:stone";
        var b = g.add(Op.BLOCK, "Block B"); b.block = "minecraft:oak_planks";
        var c = g.add(Op.BLOCK, "Block C"); c.block = "minecraft:gold_block";
        var merge = g.add(Op.MERGE, "Merge");

        assertEquals("lower", MergeInputs.appendSlotKey(merge));
        merge.wire("lower", a);
        assertEquals("upper", MergeInputs.appendSlotKey(merge));
        merge.wire("upper", b);
        assertEquals("in2", MergeInputs.appendSlotKey(merge));
        MergeInputs.prepareSocket(merge, "in2");
        merge.wire("in2", c);
        assertEquals(3, merge.mergeInputs);
        assertEquals("in3", MergeInputs.appendSlotKey(merge));

        MergeInputs.addInput(merge); // now mergeInputs=4, in3 is empty
        assertEquals(4, merge.mergeInputs);
        assertEquals("in3", MergeInputs.appendSlotKey(merge));
        assertTrue(MergeInputs.trimTrailingUnused(merge));
        assertEquals(3, merge.mergeInputs);

        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", merge).id;

        // JSON .lasm round-trip
        var doc = new AssemblyIo.Lasm("Variadic");
        doc.graph = g;
        var reopened = AssemblyIo.fromJson(AssemblyIo.toJson(doc));
        assertTrue(reopened.structurallyEquals(doc));
        assertEquals(3, reopened.graph.find(merge.id).mergeInputs);
        assertEquals(eval(g).geometry(g.output).blocks, eval(reopened.graph).geometry(reopened.graph.output).blocks);

        // GraphEdits.duplicate preserves mergeInputs and inner wires
        var copies = GraphEdits.duplicate(g, List.of(a, b, c, merge));
        Node dupMerge = copies.stream().filter(n -> n.op == Op.MERGE).findFirst().orElseThrow();
        assertEquals(3, dupMerge.mergeInputs);
        assertEquals(3, dupMerge.inputs.size());
        g.validate();

        // GraphScript with spaces in node names and MCP run_script / get_graph
        var host = new WorkbenchToolsTest.FakeHost();
        var server = new dev.vitruvius.mcp.McpServer("vitruvius", "test", WorkbenchTools.INSTRUCTIONS);
        new WorkbenchTools(host).register(server);
        var call = server.handle(com.google.gson.JsonParser.parseString(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"run_script\",\"arguments\":{\"script\":\"a = block name=\\\"Stone Layer\\\" block=minecraft:stone\\nb = block name=\\\"Brick Layer\\\" block=minecraft:bricks\\nc = block block=minecraft:glass\\nd = block block=minecraft:emerald_block\\nm = merge name=\\\"X\\\" @\\\"Stone Layer\\\" @\\\"Brick Layer\\\" c d\\noutput m\"}}}"))
                .getAsJsonObject().getAsJsonObject("result");
        assertFalse(call.get("isError").getAsBoolean(), call.toString());
        assertEquals(4, GraphOps.require(host.root, "X").mergeInputs);
    }
}
