package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import org.junit.jupiter.api.Test;
import java.util.*;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static org.junit.jupiter.api.Assertions.*;

/** Mirror, Group, Blast, Replace, Shell, Object Merge, Dot, freeze, random turns and For each piece. */
class GeometryToolsTest {
    private static final GraphEvaluator.Sources NO_SOURCES = path -> { throw new IllegalArgumentException("Missing source " + path); };
    private static GraphEvaluator eval(AssemblyGraph g) { return new GraphEvaluator(g, NO_SOURCES); }
    private static Set<Vec3i> cells(AssemblyGraph g) { return eval(g).geometry(g.output).blocks.keySet(); }

    /** A row of three stone blocks along X (0..2), through {@code last}, into the output. */
    private static AssemblyGraph row(Op op, String name) {
        var g = new AssemblyGraph();
        var block = g.add(Op.BLOCK, "Block"); block.block = "minecraft:stone";
        var array = g.add(Op.ARRAY, "Row").wire("geometry", block); array.vector = new Vec3d(1, 0, 0); array.count = 3;
        Node last = array;
        if (op != null) last = g.add(op, name).wire("geometry", array);
        g.output = g.add(Op.OUTPUT, "Output").wire("geometry", last).id;
        return g;
    }
    private static Node named(AssemblyGraph g, String name) {
        return g.nodes.stream().filter(n -> n.name.equals(name)).findFirst().orElseThrow();
    }
    private static Set<Vec3i> xs(int... x) {
        Set<Vec3i> out = new HashSet<>();
        for (int i : x) out.add(new Vec3i(i, 0, 0));
        return out;
    }

    @Test void mirrorAtTheEdgeAttachesTheCopyAndCanShareTheMiddleRow() {
        var g = row(Op.MIRROR, "Mirror");
        assertEquals(xs(0, 1, 2, 3, 4, 5), cells(g));
        named(g, "Mirror").shareMiddle = true;
        assertEquals(xs(0, 1, 2, 3, 4), cells(g));
        var m = named(g, "Mirror");
        m.atEdge = false; m.value = 0; m.keep = false;
        assertEquals(xs(-1, -2, -3), cells(g), "the plane x = 0 sits between blocks -1 and 0");
    }

    @Test void groupThenBlastDeletesOrKeepsTheGroup() {
        var g = row(Op.GROUP, "Group");
        var group = named(g, "Group");
        group.group = "middle"; group.useBox = true; group.vector = new Vec3d(1, 0, 0); group.otherVector = new Vec3d(1, 5, 0);
        var blast = g.add(Op.BLAST, "Blast").wire("geometry", group); blast.group = "middle";
        g.find(g.output).wire("geometry", blast);
        assertEquals(xs(0, 2), cells(g));
        blast.keepOnly = true;
        assertEquals(xs(1), cells(g));
        blast.group = "nothing";
        assertThrows(IllegalArgumentException.class, () -> cells(g));
    }

    @Test void groupsFollowTransformsAndMatchByBlockId() {
        var g = row(Op.GROUP, "Group");
        var group = named(g, "Group");
        group.group = "stone"; group.match = "stone";
        var move = g.add(Op.TRANSFORM, "Move").wire("geometry", group); move.vector = new Vec3d(0, 4, 0);
        var blast = g.add(Op.BLAST, "Blast").wire("geometry", move); blast.group = "stone"; blast.keepOnly = true;
        g.find(g.output).wire("geometry", blast);
        assertEquals(3, cells(g).size());
        assertTrue(cells(g).contains(new Vec3i(0, 4, 0)));
        group.match = "minecraft:dirt";
        assertTrue(cells(g).isEmpty());
    }

    @Test void randomShareIsStableAndRoughlyRight() {
        var g = new AssemblyGraph();
        var block = g.add(Op.BLOCK, "Block"); block.block = "minecraft:stone_bricks";
        var array = g.add(Op.ARRAY, "Row").wire("geometry", block); array.vector = new Vec3d(1, 0, 0); array.count = 1000;
        var replace = g.add(Op.REPLACE, "Weather").wire("geometry", array);   // stone bricks -> mossy, 30 %
        replace.value = 30;
        g.output = g.add(Op.OUTPUT, "Output").wire("geometry", replace).id;
        var first = eval(g).geometry(g.output);
        long mossy = first.blocks.values().stream().filter(c -> c.state().equals("minecraft:mossy_stone_bricks")).count();
        assertTrue(mossy > 230 && mossy < 370, "about 30 %: " + mossy);
        assertEquals(first.blocks, eval(g).geometry(g.output).blocks, "the same seed picks the same blocks");
        replace.match = "minecraft:dirt";
        assertEquals(0, eval(g).geometry(g.output).blocks.values().stream().filter(c -> c.state().contains("mossy")).count());
    }

    @Test void replaceDefaultsTo100PercentAndWarnsWhenKeepPropertiesHasBrackets() {
        var g = new AssemblyGraph();
        var block = g.add(Op.BLOCK, "Block"); block.block = "minecraft:stone_bricks";
        var array = g.add(Op.ARRAY, "Row").wire("geometry", block); array.vector = new Vec3d(1, 0, 0); array.count = 10;
        var replace = g.add(Op.REPLACE, "Replace").wire("geometry", array);
        assertEquals(100.0, replace.value);
        g.output = g.add(Op.OUTPUT, "Output").wire("geometry", replace).id;

        var full = eval(g).geometry(g.output);
        long mossy = full.blocks.values().stream().filter(c -> c.state().equals("minecraft:mossy_stone_bricks")).count();
        assertEquals(10, mossy);
        assertTrue(full.notes.diagnostics.isEmpty());

        replace.block = "minecraft:oak_stairs[facing=north]";
        var warned = eval(g).geometry(g.output);
        assertEquals(1, warned.notes.diagnostics.size());
        Diagnostic d = warned.notes.diagnostics.getFirst();
        assertEquals("replace-keep-props", d.id());
        assertEquals(Diagnostic.Severity.WARNING, d.severity());
        assertFalse(d.blocks());
        assertNull(Diagnostic.blockReason(warned));

        replace.keepProperties = false;
        assertTrue(eval(g).geometry(g.output).notes.diagnostics.isEmpty());
    }

    @Test void shellHollowsAndFills() {
        var g = new AssemblyGraph();
        var cube = g.add(Op.SHAPE, "Cube"); cube.vector = new Vec3d(5, 5, 5); cube.thickness = 0;
        var shell = g.add(Op.SHELL, "Shell").wire("geometry", cube);
        g.output = g.add(Op.OUTPUT, "Output").wire("geometry", shell).id;
        int solid = eval(g).geometry(cube.id).blocks.size();
        int hollow = cells(g).size();
        assertTrue(hollow < solid, solid + " -> " + hollow);
        assertEquals(solid - 27, hollow, "a 5 cube keeps its outer layer");
        // Fill the hollow cube back up
        var fill = g.add(Op.SHELL, "Fill").wire("geometry", shell); fill.fillInside = true;
        g.find(g.output).wire("geometry", fill);
        assertEquals(solid, cells(g).size());
    }

    @Test void objectMergeBringsInANodeByName() {
        var g = row(null, null);
        var nul = g.add(Op.NULL, "OUT_row").wire("input", named(g, "Row"));
        var merge = g.add(Op.OBJECT_MERGE, "Object merge"); merge.path = "OUT_row";
        g.find(g.output).wire("geometry", merge);
        assertEquals(xs(0, 1, 2), cells(g));
        merge.path = "missing";
        assertThrows(IllegalArgumentException.class, () -> cells(g));
        merge.path = "Object merge";
        assertThrows(IllegalArgumentException.class, () -> cells(g));
        assertNotNull(nul);
    }

    @Test void dotPassesThrough() {
        var g = row(Op.DOT, "Dot");
        named(g, "Dot").inputs.clear();
        named(g, "Dot").wire("input", named(g, "Row"));
        assertEquals(xs(0, 1, 2), cells(g));
    }

    @Test void frozenNodeKeepsItsResultUntilUnfrozen() {
        var g = row(null, null);
        var rowNode = named(g, "Row");
        rowNode.frozen = true;
        var cache = new EvaluationCache();
        assertEquals(3, new GraphEvaluator(g.copy(), NO_SOURCES).cached(cache).geometry(g.output).blocks.size());
        cache.retain(g);
        rowNode.count = 5;
        assertEquals(3, new GraphEvaluator(g.copy(), NO_SOURCES).cached(cache).geometry(g.output).blocks.size(), "frozen");
        cache.retain(g);
        rowNode.frozen = false;
        cache.retain(g);
        assertEquals(5, new GraphEvaluator(g.copy(), NO_SOURCES).cached(cache).geometry(g.output).blocks.size());
    }

    @Test void forEachPieceRunsTheBodyPerConnectedPiece() {
        var g = new AssemblyGraph();
        var block = g.add(Op.BLOCK, "Block");
        var spaced = g.add(Op.ARRAY, "Spaced").wire("geometry", block); spaced.vector = new Vec3d(2, 0, 0); spaced.count = 4;
        var repeat = g.add(Op.REPEAT, "Each");
        repeat.eachPiece = true;
        String port = repeat.sockets().stream().filter(s -> !s.equals("count")).findFirst().orElseThrow();
        repeat.wire(port, spaced);
        g.output = g.add(Op.OUTPUT, "Output").wire("geometry", repeat).id;
        // The default body moves its input one block along X per index: piece i ends at 2i + i
        assertEquals(xs(0, 3, 6, 9), cells(g));
    }

    @Test void newSettingsSurviveSaveAndCopy() {
        var g = row(Op.GROUP, "Group");
        var group = named(g, "Group"); group.group = "a"; group.match = "stone"; group.useBox = true;
        var sub = g.add(Op.ASSEMBLY, "Sub");
        sub.presets.put("Tall", new LinkedHashMap<>(Map.of("x", "3")));
        var saved = AssemblyGraph.JSON.fromJson(AssemblyGraph.JSON.toJson(g), AssemblyGraph.class);
        saved.validate();
        var again = saved.find(group.id);
        assertEquals("a", again.group); assertEquals("stone", again.match); assertTrue(again.useBox);
        assertEquals("3", saved.find(sub.id).presets.get("Tall").get("x"));
        var copy = g.copy();
        copy.find(sub.id).presets.get("Tall").put("x", "4");
        assertEquals("3", sub.presets.get("Tall").get("x"), "copies do not share presets");
    }
}
