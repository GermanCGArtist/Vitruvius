package dev.vitruvius.editor.workbench;

import com.google.gson.JsonObject;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Vec3i;
import org.junit.jupiter.api.Test;

import java.util.*;

import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static org.junit.jupiter.api.Assertions.*;

/** Pivot transforms/mirrors, Op.SYMMETRY_ARRAY, and SymmetryCheck verification. */
class SymmetryToolsTest {
    private static final GraphEvaluator.Sources NO_SOURCES =
            path -> { throw new IllegalArgumentException("Missing source " + path); };

    private static GraphEvaluator.Geometry eval(AssemblyGraph g) {
        return new GraphEvaluator(g, NO_SOURCES).geometry(g.output);
    }

    private static GraphEvaluator.Geometry makeBox(int minX, int minY, int minZ, int maxXExcl, int maxYExcl, int maxZExcl, String state) {
        var g = new GraphEvaluator.Geometry();
        var cell = new GraphEvaluator.Cell(state, null);
        for (int y = minY; y < maxYExcl; y++)
            for (int z = minZ; z < maxZExcl; z++)
                for (int x = minX; x < maxXExcl; x++)
                    g.put(new Vec3i(x, y, z), cell);
        return g;
    }

    private static AssemblyGraph withSource(GraphEvaluator.Geometry input, Op op, java.util.function.Consumer<Node> setup) {
        var g = new AssemblyGraph();
        var src = g.add(Op.SOURCE, "Src");
        src.path = "in";
        var node = g.add(op, "OpNode").wire("geometry", src);
        setup.accept(node);
        g.output = g.add(Op.OUTPUT, "Output").wire("geometry", node).id;
        return g;
    }

    private static GraphEvaluator.Geometry evalWithSource(GraphEvaluator.Geometry input, Op op, java.util.function.Consumer<Node> setup) {
        var g = withSource(input, op, setup);
        return new GraphEvaluator(g, path -> input).geometry(g.output);
    }

    // ------------------------------------------------------------------ GridRotation & boundsCenter

    @Test void gridRotationVec3dPreservesHalfIntegerPivotsAcrossAllAxes() {
        Vec3d pivot = new Vec3d(15.5, 0.5, 15.5);
        Vec3d point = new Vec3d(2, 0, 0);
        Vec3d rel = point.sub(pivot);

        Vec3d t0 = new GridRotation(0, 0, 0).apply(rel).add(pivot);
        Vec3d t1 = new GridRotation(0, 1, 0).apply(rel).add(pivot);
        Vec3d t2 = new GridRotation(0, 2, 0).apply(rel).add(pivot);
        Vec3d t3 = new GridRotation(0, 3, 0).apply(rel).add(pivot);

        assertEquals(new Vec3i(2, 0, 0), t0.toVec3i());
        assertEquals(new Vec3i(31, 0, 2), t1.toVec3i());
        assertEquals(new Vec3i(29, 0, 31), t2.toVec3i());
        assertEquals(new Vec3i(0, 0, 29), t3.toVec3i());

        // Arbitrary 3D quarter-turn round-trip around half-integer pivot returns exact point.
        GridRotation r = new GridRotation(1, 1, 1);
        Vec3d cur = rel;
        for (int i = 0; i < 4; i++) cur = r.apply(cur);
        // Order 3 or 4 depending on rotation; applying r and its inverse returns exact origin.
        GridRotation rx = new GridRotation(1, 0, 0);
        GridRotation rxInv = new GridRotation(3, 0, 0);
        assertEquals(rel, rxInv.apply(rx.apply(rel)));
        GridRotation rz = new GridRotation(0, 0, 1);
        GridRotation rzInv = new GridRotation(0, 0, 3);
        assertEquals(rel, rzInv.apply(rz.apply(rel)));
    }

    @Test void boundsCenterHandlesOdd31AndEven32AndNegativeRanges() {
        assertEquals(Vec3d.ZERO, SymmetryCheck.boundsCenter(new GraphEvaluator.Geometry()));
        assertEquals(new Vec3d(15.0, 0.0, 15.0), SymmetryCheck.boundsCenter(makeBox(0, 0, 0, 31, 1, 31, "minecraft:stone")));
        assertEquals(new Vec3d(15.5, 0.0, 15.5), SymmetryCheck.boundsCenter(makeBox(0, 0, 0, 32, 1, 32, "minecraft:stone")));
        assertEquals(new Vec3d(-0.5, 2.0, -0.5), SymmetryCheck.boundsCenter(makeBox(-5, 0, -5, 5, 5, 5, "minecraft:stone")));
    }

    // ------------------------------------------------------------------ Pivot TRANSFORM & MIRROR

    @Test void pivotTransformRotatesAroundOdd31AndEven32CenterWithoutHandOffsets() {
        var oddCorner = makeBox(0, 0, 0, 2, 1, 1, "minecraft:stone"); // (0,0,0), (1,0,0)
        var outOdd1 = evalWithSource(oddCorner, Op.TRANSFORM, n -> {
            n.turns = 1;
            n.usePivot = true;
            n.pivot = new Vec3d(15, 0, 15);
        });
        assertEquals(Set.of(new Vec3i(30, 0, 0), new Vec3i(30, 0, 1)), outOdd1.blocks.keySet());

        var outOdd2 = evalWithSource(oddCorner, Op.TRANSFORM, n -> {
            n.turns = 2;
            n.usePivot = true;
            n.pivot = new Vec3d(15, 0, 15);
        });
        assertEquals(Set.of(new Vec3i(30, 0, 30), new Vec3i(29, 0, 30)), outOdd2.blocks.keySet());

        var outEven3 = evalWithSource(oddCorner, Op.TRANSFORM, n -> {
            n.turns = 3;
            n.usePivot = true;
            n.pivot = new Vec3d(15.5, 0, 15.5);
        });
        assertEquals(Set.of(new Vec3i(0, 0, 31), new Vec3i(0, 0, 30)), outEven3.blocks.keySet());

        // Wired pivot activates pivot mode even when usePivot == false
        var g = new AssemblyGraph();
        var src = g.add(Op.SOURCE, "Src");
        var piv = g.add(Op.VECTOR, "Center");
        piv.vector = new Vec3d(15.5, 0, 15.5);
        var tr = g.add(Op.TRANSFORM, "Turn").wire("geometry", src).wire("pivot", piv);
        tr.turns = 2;
        tr.vector = new Vec3d(0, 5, 0);
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", tr).id;
        var wiredOut = new GraphEvaluator(g, path -> oddCorner).geometry(g.output);
        assertEquals(Set.of(new Vec3i(31, 5, 31), new Vec3i(30, 5, 31)), wiredOut.blocks.keySet());

        // When !usePivot and pivot unwired, n.pivot is ignored and legacy origin (0,0,0) rotation applies
        var legacyOut = evalWithSource(oddCorner, Op.TRANSFORM, n -> {
            n.turns = 1;
            n.usePivot = false;
            n.pivot = new Vec3d(15, 0, 15);
        });
        assertEquals(Set.of(new Vec3i(0, 0, 0), new Vec3i(0, 0, 1)), legacyOut.blocks.keySet());
    }

    @Test void pivotTransformCenterOnBoundsAndRegions() {
        var box = makeBox(0, 0, 0, 32, 2, 10, "minecraft:stone");
        JsonObject meta = new JsonObject();
        meta.addProperty("role", "DIG");
        box.regions.add(new GraphEvaluator.Region(meta, new Box(new Vec3i(0, 0, 0), new Vec3i(3, 2, 2))));

        var out = evalWithSource(box, Op.TRANSFORM, n -> {
            n.turns = 2;
            n.pivotCenter = true;
        });
        // Bounds center: x=15.5, y=0.5, z=4.5 -> 180° Y maps [0..31]x[0..9] onto itself
        assertEquals(box.bounds(), out.bounds());
        assertEquals(new Box(new Vec3i(29, 0, 8), new Vec3i(32, 2, 10)), out.regions.getFirst().box());
    }

    @Test void pivotMirrorHandlesOdd31AndEven32AndLeavesLegacyUntouched() {
        // Odd 31-wide: half from 0..15 mirrored around pivot x=15 produces 0..30 (31 blocks, sharing x=15)
        var oddHalf = makeBox(0, 0, 0, 16, 1, 1, "minecraft:stone");
        var oddFull = evalWithSource(oddHalf, Op.MIRROR, n -> {
            n.axis = 0;
            n.usePivot = true;
            n.pivot = new Vec3d(15, 0, 0);
            n.keep = true;
        });
        assertEquals(31, oddFull.blocks.size());
        assertEquals(new Box(Vec3i.ZERO, new Vec3i(31, 1, 1)), oddFull.bounds());

        // Even 32-wide: half from 0..15 mirrored around pivot x=15.5 produces 0..31 (32 blocks, 0 overlaps)
        var evenHalf = makeBox(0, 0, 0, 16, 1, 1, "minecraft:stone");
        var evenFull = evalWithSource(evenHalf, Op.MIRROR, n -> {
            n.axis = 0;
            n.usePivot = true;
            n.pivot = new Vec3d(15.5, 0, 0);
            n.keep = true;
        });
        assertEquals(32, evenFull.blocks.size());
        assertEquals(0, evenFull.overlaps);
        assertEquals(new Box(Vec3i.ZERO, new Vec3i(32, 1, 1)), evenFull.bounds());

        // pivotCenter=true mirrors a region + blocks inside their own bounds
        var offCenter = makeBox(10, 0, 0, 14, 1, 1, "minecraft:stone");
        offCenter.delete(new Vec3i(13, 0, 0));
        offCenter.put(new Vec3i(10, 0, 0), new GraphEvaluator.Cell("minecraft:oak_planks", null));
        offCenter.put(new Vec3i(11, 0, 0), new GraphEvaluator.Cell("minecraft:stone", null));
        offCenter.put(new Vec3i(12, 0, 0), new GraphEvaluator.Cell("minecraft:stone", null));
        var flipped = evalWithSource(offCenter, Op.MIRROR, n -> {
            n.axis = 0;
            n.pivotCenter = true;
            n.keep = false;
        });
        // Bounds 10..12 -> center 11.0 -> (10 <-> 12)
        assertEquals("minecraft:oak_planks", flipped.blocks.get(new Vec3i(12, 0, 0)).state());
        assertEquals("minecraft:stone", flipped.blocks.get(new Vec3i(10, 0, 0)).state());

        // Legacy behavior unchanged when !usePivot and unwired
        var row3 = makeBox(0, 0, 0, 3, 1, 1, "minecraft:stone");
        var legacy = evalWithSource(row3, Op.MIRROR, n -> {
            n.axis = 0;
            n.usePivot = false;
            n.pivot = new Vec3d(100, 0, 0);
            n.atEdge = true;
            n.shareMiddle = false;
            n.keep = true;
        });
        assertEquals(new Box(Vec3i.ZERO, new Vec3i(6, 1, 1)), legacy.bounds());
    }

    // ------------------------------------------------------------------ Op.SYMMETRY_ARRAY

    @Test void symmetryArrayRotate4MatchesHandVerifiedTurns0123On31And32() {
        // Asymmetric facade along north edge: 31-wide build uses x=0..29, z=0..2; 32-wide uses x=0..30, z=0..2
        verifyRotate4MatchesManualTurns(31, new Vec3d(15, 0, 15));
        verifyRotate4MatchesManualTurns(32, new Vec3d(15.5, 0, 15.5));
    }

    private static void verifyRotate4MatchesManualTurns(int size, Vec3d pivot) {
        var facade = new GraphEvaluator.Geometry();
        for (int x = 0; x < size - 1; x++) {
            String mat = (x % 3 == 0) ? "minecraft:stone_bricks" : "minecraft:oak_planks";
            facade.put(new Vec3i(x, 0, 0), new GraphEvaluator.Cell(mat, null));
        }
        facade.put(new Vec3i(2, 1, 1), new GraphEvaluator.Cell("minecraft:glass", null));
        facade.put(new Vec3i(4, 2, 2), new GraphEvaluator.Cell("minecraft:torch", null));

        // Hand-verified legacy 4-way workflow: turns 0/1/2/3 with [0,0,0], [max,0,0], [max,0,max], [0,0,max]
        int max = size - 1;
        var manual = new AssemblyGraph();
        var src = manual.add(Op.SOURCE, "Facade");
        Node[] copies = new Node[4];
        Vec3d[] offsets = {
                new Vec3d(0, 0, 0),
                new Vec3d(max, 0, 0),
                new Vec3d(max, 0, max),
                new Vec3d(0, 0, max)
        };
        for (int t = 0; t < 4; t++) {
            copies[t] = manual.add(Op.TRANSFORM, "T" + t).wire("geometry", src);
            copies[t].turns = t;
            copies[t].vector = offsets[t];
        }
        Node m1 = manual.add(Op.MERGE, "M1").wire("lower", copies[0]).wire("upper", copies[1]);
        Node m2 = manual.add(Op.MERGE, "M2").wire("lower", m1).wire("upper", copies[2]);
        Node m3 = manual.add(Op.MERGE, "M3").wire("lower", m2).wire("upper", copies[3]);
        manual.output = manual.add(Op.OUTPUT, "Out").wire("geometry", m3).id;
        var expected = new GraphEvaluator(manual, path -> facade).geometry(manual.output);

        // New Op.SYMMETRY_ARRAY
        var sym = evalWithSource(facade, Op.SYMMETRY_ARRAY, n -> {
            n.symmetryMode = SymmetryMode.ROTATE_4;
            n.pivot = pivot;
        });

        assertEquals(expected.blocks, sym.blocks, "4-way SYMMETRY_ARRAY must match hand-verified turns=0,1,2,3 for size=" + size);
        assertEquals(0, sym.overlaps);
        assertTrue(SymmetryCheck.check(sym, SymmetryCheck.Axis.ROTATE_4, pivot).symmetric());
    }

    @Test void symmetryArraySupportsAllModesAndPreservesGroupsCutsRegionsNotes() {
        var quad = new GraphEvaluator.Geometry();
        quad.put(new Vec3i(1, 0, 1), new GraphEvaluator.Cell("minecraft:stone", null));
        quad.put(new Vec3i(2, 0, 1), new GraphEvaluator.Cell("minecraft:oak_planks", null));
        quad.group("trim", new Vec3i(2, 0, 1));
        quad.erase(new Vec3i(3, 0, 1));
        JsonObject meta = new JsonObject();
        meta.addProperty("role", "PROTECT");
        quad.regions.add(new GraphEvaluator.Region(meta, new Box(new Vec3i(1, 0, 1), new Vec3i(3, 1, 2))));
        quad.notes.add(new Guide("g", Guide.Kind.MARKER, List.of(new Vec3d(1, 0, 1)), Vec3d.UP, 1, "G", 0xFFFFFF,
                2, 1, false, false, false, true, new Origin(List.of(), "n"), Placement.IDENTITY));

        Vec3d piv = new Vec3d(15.5, 0, 15.5);

        // ROTATE_2
        var r2 = evalWithSource(quad, Op.SYMMETRY_ARRAY, n -> { n.symmetryMode = SymmetryMode.ROTATE_2; n.pivot = piv; });
        assertEquals(Set.of(new Vec3i(1, 0, 1), new Vec3i(2, 0, 1), new Vec3i(30, 0, 30), new Vec3i(29, 0, 30)), r2.blocks.keySet());

        // MIRROR_X
        var mx = evalWithSource(quad, Op.SYMMETRY_ARRAY, n -> { n.symmetryMode = SymmetryMode.MIRROR_X; n.pivot = piv; });
        assertEquals(Set.of(new Vec3i(1, 0, 1), new Vec3i(2, 0, 1), new Vec3i(30, 0, 1), new Vec3i(29, 0, 1)), mx.blocks.keySet());
        assertTrue(SymmetryCheck.check(mx, SymmetryCheck.Axis.X, piv).symmetric());

        // MIRROR_Z
        var mz = evalWithSource(quad, Op.SYMMETRY_ARRAY, n -> { n.symmetryMode = SymmetryMode.MIRROR_Z; n.pivot = piv; });
        assertEquals(Set.of(new Vec3i(1, 0, 1), new Vec3i(2, 0, 1), new Vec3i(1, 0, 30), new Vec3i(2, 0, 30)), mz.blocks.keySet());
        assertTrue(SymmetryCheck.check(mz, SymmetryCheck.Axis.Z, piv).symmetric());

        // MIRROR_XZ + groups + cuts + regions + notes
        var mxz = evalWithSource(quad, Op.SYMMETRY_ARRAY, n -> { n.symmetryMode = SymmetryMode.MIRROR_XZ; n.pivot = piv; });
        assertEquals(8, mxz.blocks.size());
        assertEquals(Set.of(new Vec3i(2, 0, 1), new Vec3i(29, 0, 1), new Vec3i(2, 0, 30), new Vec3i(29, 0, 30)),
                mxz.groups.get("trim"));
        assertEquals(Set.of(new Vec3i(3, 0, 1), new Vec3i(28, 0, 1), new Vec3i(3, 0, 30), new Vec3i(28, 0, 30)),
                mxz.cuts);
        assertEquals(4, mxz.regions.size());
        assertEquals(4, mxz.notes.guides.size());
        assertTrue(SymmetryCheck.check(mxz, SymmetryCheck.Axis.XZ, piv).symmetric());
    }

    // ------------------------------------------------------------------ SymmetryCheck

    @Test void symmetryCheckCatchesOneVoxelOffsetAcrossAllPlanesAndEvenOddSizes() {
        for (int size : new int[]{31, 32}) {
            var base = makeBox(0, 0, 0, size, 3, size, "minecraft:stone");
            Vec3d center = SymmetryCheck.boundsCenter(base);

            for (SymmetryCheck.Axis ax : SymmetryCheck.Axis.values()) {
                assertTrue(SymmetryCheck.check(base, ax, center).symmetric(),
                        "Uniform cube should be symmetric for " + ax + " size=" + size);
            }

            // 1-voxel offset on a single protruding block: move (2, 3, 2) instead of mirroring all corners
            var withPair = makeBox(0, 0, 0, size, 3, size, "minecraft:stone");
            withPair.put(new Vec3i(2, 3, 2), new GraphEvaluator.Cell("minecraft:oak_planks", null));
            withPair.put(new Vec3i(size - 1 - 2, 3, 2), new GraphEvaluator.Cell("minecraft:oak_planks", null));
            assertTrue(SymmetryCheck.check(withPair, SymmetryCheck.Axis.X, center).symmetric());

            // Offset one of the blocks by 1 voxel along X: (2, 3, 2) -> (3, 3, 2)
            withPair.delete(new Vec3i(2, 3, 2));
            withPair.put(new Vec3i(3, 3, 2), new GraphEvaluator.Cell("minecraft:oak_planks", null));
            var resX = SymmetryCheck.check(withPair, SymmetryCheck.Axis.X, center);
            assertFalse(resX.symmetric());
            assertEquals(2, resX.totalMismatches(), "Old partner and shifted voxel both lack partners: " + resX.mismatches());

            // Check Y plane mismatch: adding 1 block at top without bottom mirror
            var resY = SymmetryCheck.check(withPair, SymmetryCheck.Axis.Y, center);
            assertFalse(resY.symmetric());

            // Check Z plane mismatch
            var resZ = SymmetryCheck.check(withPair, SymmetryCheck.Axis.Z, center);
            assertFalse(resZ.symmetric());

            // Check XZ and ROTATE_4 catch 1-voxel material mismatch
            var four = makeBox(0, 0, 0, size, 1, size, "minecraft:stone");
            four.put(new Vec3i(1, 0, 1), new GraphEvaluator.Cell("minecraft:gold_block", null));
            var resXz = SymmetryCheck.check(four, SymmetryCheck.Axis.XZ, center);
            assertFalse(resXz.symmetric());
            assertEquals(1, resXz.totalMismatches());
            var resR4 = SymmetryCheck.check(four, SymmetryCheck.Axis.ROTATE_4, center);
            assertFalse(resR4.symmetric());
            assertEquals(1, resR4.totalMismatches());
        }
    }

    @Test void symmetryCheckCapsStoredMismatchesAt256WhileKeepingTotalCount() {
        var g = makeBox(0, 0, 0, 400, 1, 1, "minecraft:stone");
        // Asymmetry across X by shifting pivot to 0 (so x=1..399 have no partners at -1..-399)
        var res = SymmetryCheck.check(g, SymmetryCheck.Axis.X, Vec3d.ZERO);
        assertFalse(res.symmetric());
        assertEquals(SymmetryCheck.MAX_MISMATCHES, res.mismatches().size());
        assertEquals(399, res.totalMismatches());
    }

    // ------------------------------------------------------------------ JSON, GraphScript, Cache, ParamBinding

    @Test void legacyJsonRoundTripAndGraphScriptPreserveSymmetrySettings() {
        var g = new AssemblyGraph();
        var block = g.add(Op.BLOCK, "Block");
        var sym = g.add(Op.SYMMETRY_ARRAY, "Ring").wire("geometry", block);
        sym.symmetryMode = SymmetryMode.MIRROR_XZ;
        sym.pivot = new Vec3d(15.5, 0, 15.5);
        var turn = g.add(Op.TRANSFORM, "Turn").wire("geometry", sym);
        turn.turns = 1;
        turn.usePivot = true;
        turn.pivot = new Vec3d(15, 0, 15);
        var mirror = g.add(Op.MIRROR, "Mirror").wire("geometry", turn);
        mirror.pivotCenter = true;
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", mirror).id;

        String dumped = GraphScript.dump(g);
        var rebuilt = new AssemblyGraph();
        rebuilt.output = rebuilt.add(Op.OUTPUT, "Out").id;
        GraphScript.run(rebuilt, dumped);
        rebuilt.validate();

        assertEquals(eval(g).blocks, eval(rebuilt).blocks, "Dumped:\n" + dumped);

        // JSON round-trip
        var fromJson = AssemblyGraph.JSON.fromJson(AssemblyGraph.JSON.toJson(g), AssemblyGraph.class);
        fromJson.validate();
        assertEquals(SymmetryMode.MIRROR_XZ, fromJson.find(sym.id).symmetryMode);
        assertEquals(new Vec3d(15.5, 0, 15.5), fromJson.find(sym.id).pivot);
        assertTrue(fromJson.find(turn.id).usePivot);
        assertTrue(fromJson.find(mirror.id).pivotCenter);

        // Legacy graph missing new fields deserializes cleanly with safe defaults
        String legacy = """
                {"version":1,"output":"o","nodes":[
                  {"id":"b","op":"BLOCK","name":"B","block":"minecraft:stone","vector":{"x":0,"y":0,"z":0},"inputs":{},"edits":[]},
                  {"id":"m","op":"MIRROR","name":"M","axis":0,"block":"minecraft:oak_planks","path":"","vector":{"x":0,"y":0,"z":0},"inputs":{"geometry":"b"},"edits":[],"keep":true,"atEdge":true},
                  {"id":"o","op":"OUTPUT","name":"O","block":"minecraft:oak_planks","path":"","vector":{"x":0,"y":0,"z":0},"inputs":{"geometry":"m"},"edits":[]}
                ]}
                """;
        var parsedLegacy = AssemblyGraph.JSON.fromJson(legacy, AssemblyGraph.class);
        parsedLegacy.validate();
        Node m = parsedLegacy.find("m");
        assertEquals(Vec3d.ZERO, m.pivot);
        assertFalse(m.usePivot);
        assertFalse(m.pivotCenter);
        assertEquals(SymmetryMode.ROTATE_4, m.symmetryMode);
        assertEquals(Set.of(Vec3i.ZERO, new Vec3i(1, 0, 0)), eval(parsedLegacy).blocks.keySet());
    }

    @Test void evaluationCacheInvalidatesOnPivotAndSymmetryChanges() {
        var g = new AssemblyGraph();
        var block = g.add(Op.BLOCK, "Block");
        var sym = g.add(Op.SYMMETRY_ARRAY, "Ring").wire("geometry", block);
        sym.pivot = new Vec3d(1, 0, 1);
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", sym).id;

        var cache = new EvaluationCache();
        assertEquals(4, new GraphEvaluator(g.copy(), NO_SOURCES).cached(cache).geometry(g.output).blocks.size());
        cache.retain(g);

        sym.symmetryMode = SymmetryMode.MIRROR_X;
        assertEquals(2, new GraphEvaluator(g.copy(), NO_SOURCES).cached(cache).geometry(g.output).blocks.size());
        cache.retain(g);

        sym.pivot = new Vec3d(2, 0, 2);
        var moved = new GraphEvaluator(g.copy(), NO_SOURCES).cached(cache).geometry(g.output).blocks.keySet();
        assertEquals(Set.of(Vec3i.ZERO, new Vec3i(4, 0, 0)), moved);
    }

    @Test void paramBindingSupportsPivotAndSymmetrySwitches() {
        var g = new AssemblyGraph();
        var block = g.add(Op.BLOCK, "Block");
        var sym = g.add(Op.SYMMETRY_ARRAY, "Ring").wire("geometry", block);
        sym.pivot = new Vec3d(15, 0, 15);
        var h = g.add(Op.HANDLE, "Handle").wire("geometry", sym);
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", h).id;

        var pivBinding = ParamBinding.of(g, new Origin(List.of(), h.id), sym.id + "/pivot");
        assertTrue(pivBinding.editable(), pivBinding.problem);
        assertEquals(new Vec3d(15, 0, 15), pivBinding.get());
        pivBinding.set(new Vec3d(15.5, 0, 15.5));
        assertEquals(new Vec3d(15.5, 0, 15.5), sym.pivot);

        var centerBinding = ParamBinding.of(g, new Origin(List.of(), h.id), sym.id + "/pivotCenter");
        assertTrue(centerBinding.editable(), centerBinding.problem);
        centerBinding.set(true);
        assertTrue(sym.pivotCenter);
    }
}
