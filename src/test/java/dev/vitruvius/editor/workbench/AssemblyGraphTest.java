package dev.vitruvius.editor.workbench;

import com.google.gson.JsonObject;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.io.AssemblyIo;
import org.junit.jupiter.api.Test;
import java.util.*;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static dev.vitruvius.editor.workbench.GraphEvaluator.*;
import static org.junit.jupiter.api.Assertions.*;

class AssemblyGraphTest {
    private static GraphEvaluator eval(AssemblyGraph g) {
        return new GraphEvaluator(g,path->{throw new IllegalArgumentException("Missing source "+path);});
    }
    private static Node named(AssemblyGraph g,String name) {
        return g.nodes.stream().filter(n->n.name.equals(name)).findFirst().orElseThrow();
    }
    @Test void mathAndSeparateXyzDriveGeometryAfterSaveAndGroupEdits() {
        var g = new AssemblyGraph();
        var offset = g.add(Op.VECTOR,"Offset"); offset.vector = new Vec3d(5,3,-4);
        var math = g.add(Op.VECTOR_MATH,"Scale").wire("vector",offset);
        math.vectorMath = NodeMath.Vector.SCALE;
        math.value = 2;
        var separate = g.add(Op.SEPARATE_XYZ,"Separate XYZ").wire("vector",math);
        var difference = g.add(Op.MATH,"Difference").wire("a",separate,2).wire("b",separate,1);
        difference.math = NodeMath.Scalar.SUBTRACT;
        var combined = g.add(Op.VECTOR,"Combine XYZ").wire("x",difference).wire("y",separate).wire("z",separate,2);
        var block = g.add(Op.BLOCK,"Block");
        var move = g.add(Op.TRANSFORM,"Move").wire("geometry",block).wire("offset",combined);
        g.output = g.add(Op.OUTPUT,"Output").wire("geometry",move).id;
        var expected = Set.of(new Vec3i(-14,10,-8));
        var saved = AssemblyGraph.JSON.fromJson(AssemblyGraph.JSON.toJson(g),AssemblyGraph.class);
        assertEquals(expected,eval(saved).geometry(g.output).blocks.keySet());
        var copies = GraphEdits.duplicate(g,List.of(offset,math,separate,difference,combined));
        assertEquals(new Vec3d(-14,10,-8),eval(g).evaluate(copies.getLast().id));
        var group = GraphEdits.group(g,List.of(difference,combined,block,move));
        assertEquals(3,group.inputs.size());
        assertEquals(expected,eval(g.copy()).geometry(g.output).blocks.keySet());
        GraphEdits.ungroup(g,group);
        assertEquals(expected,eval(g.copy()).geometry(g.output).blocks.keySet());
        GraphEdits.remove(g,List.of(separate));
        g.validate();
    }

    @Test void graphSnapshotsKeepNestedNodesWiresAndStrokesIndependent() {
        var original = AssemblyGraph.shelf();
        var copy = original.copy();
        assertEquals(AssemblyGraph.JSON.toJson(original),AssemblyGraph.JSON.toJson(copy));

        var originalRow = named(original,"Shelf Row");
        var copyRow = named(copy,"Shelf Row");
        copyRow.inputs.clear();
        named(copyRow.assembly,"Shelf").count = 9;
        named(copy,"Paint").edits.add(new Stroke(Vec3i.ZERO,"minecraft:stone"));
        copy.nodes.remove(copyRow);

        assertEquals(1,originalRow.inputs.size());
        assertEquals(5,named(originalRow.assembly,"Shelf").count);
        assertTrue(named(original,"Paint").edits.isEmpty());
        assertTrue(original.nodes.contains(originalRow));
    }

    @Test void vectorMeasuresAndScalarModesUseFloatingPointWithRounding() {
        var g = AssemblyGraph.shelf();
        var measure = g.add(Op.VECTOR_MEASURE,"Measure");
        measure.vector = new Vec3d(3,4,0);
        measure.otherVector = new Vec3d(2,0,9);
        assertEquals(6.0,(double)eval(g).evaluate(measure.id),1e-9);
        measure.vectorMeasure = NodeMath.Measure.LENGTH;
        assertEquals(5.0,(double)eval(g).evaluate(measure.id),1e-9);
        measure.vectorMeasure = NodeMath.Measure.DISTANCE;
        assertEquals(Math.hypot(1,Math.hypot(4,9)),(double)eval(g).evaluate(measure.id),1e-9);
        var cross = g.add(Op.VECTOR_MATH,"Cross");
        cross.vectorMath = NodeMath.Vector.CROSS_PRODUCT;
        cross.vector = new Vec3d(2,0,0);
        cross.otherVector = new Vec3d(0,3,0);
        assertEquals(new Vec3d(0,0,6),eval(g).evaluate(cross.id));
        var math = g.add(Op.MATH,"Math");
        math.mathA = -3; math.value = 2;
        math.math = NodeMath.Scalar.DIVIDE;
        assertEquals(-1.5,(double)eval(g).evaluate(math.id),1e-9);
        math.math = NodeMath.Scalar.FLOOR_DIVIDE;
        assertEquals(-2.0,(double)eval(g).evaluate(math.id),1e-9);
        math.value = 0;
        assertThrows(IllegalArgumentException.class,()->eval(g).evaluate(math.id));
    }
    @Test void blenderRoundingScalarAndVectorMathModesWorkAndClamp() {
        var g = new AssemblyGraph();
        var val = g.add(Op.NUMBER,"Val"); val.value = 2.5;
        var rnd = g.add(Op.MATH,"Round").wire("a",val);
        g.output = g.add(Op.OUTPUT,"Out").wire("geometry",g.add(Op.BLOCK,"B")).id;

        rnd.math = NodeMath.Scalar.ROUND;
        assertEquals(3.0,(double)eval(g).evaluate(rnd.id),1e-9);
        rnd.math = NodeMath.Scalar.FLOOR;
        assertEquals(2.0,(double)eval(g).evaluate(rnd.id),1e-9);
        rnd.math = NodeMath.Scalar.CEIL;
        assertEquals(3.0,(double)eval(g).evaluate(rnd.id),1e-9);
        rnd.math = NodeMath.Scalar.TRUNC;
        assertEquals(2.0,(double)eval(g).evaluate(rnd.id),1e-9);

        val.value = -2.3;
        rnd.math = NodeMath.Scalar.ROUND;
        assertEquals(-2.0,(double)eval(g).evaluate(rnd.id),1e-9);
        rnd.math = NodeMath.Scalar.FLOOR;
        assertEquals(-3.0,(double)eval(g).evaluate(rnd.id),1e-9);
        rnd.math = NodeMath.Scalar.CEIL;
        assertEquals(-2.0,(double)eval(g).evaluate(rnd.id),1e-9);
        rnd.math = NodeMath.Scalar.TRUNC;
        assertEquals(-2.0,(double)eval(g).evaluate(rnd.id),1e-9);

        rnd.mathClamp = true;
        rnd.math = NodeMath.Scalar.ADD;
        val.value = 5.0; rnd.value = 2.0;
        assertEquals(1.0,(double)eval(g).evaluate(rnd.id),1e-9);
        rnd.mathClamp = false;

        // Trig, conversion, snap, wrap, pingpong, fract, log, smooth min
        rnd.math = NodeMath.Scalar.RADIANS; val.value = 180.0;
        assertEquals(Math.PI,(double)eval(g).evaluate(rnd.id),1e-9);
        rnd.math = NodeMath.Scalar.SINE; val.value = Math.PI / 2.0;
        assertEquals(1.0,(double)eval(g).evaluate(rnd.id),1e-9);
        rnd.math = NodeMath.Scalar.FRACT; val.value = 3.75;
        assertEquals(0.75,(double)eval(g).evaluate(rnd.id),1e-9);
        rnd.math = NodeMath.Scalar.SNAP; val.value = 7.4; rnd.value = 2.5;
        assertEquals(5.0,(double)eval(g).evaluate(rnd.id),1e-9);
        rnd.math = NodeMath.Scalar.WRAP; val.value = 12.0; rnd.value = 10.0; rnd.mathC = 2.0;
        assertEquals(4.0,(double)eval(g).evaluate(rnd.id),1e-9);
        rnd.math = NodeMath.Scalar.LOGARITHM; val.value = 8.0; rnd.value = 2.0;
        assertEquals(3.0,(double)eval(g).evaluate(rnd.id),1e-9);

        // Vector Math: normalize, multiply_add, reflect, round
        var vm = g.add(Op.VECTOR_MATH,"VecMath");
        vm.vectorMath = NodeMath.Vector.NORMALIZE;
        vm.vector = new Vec3d(3,0,4);
        Vec3d norm = (Vec3d)eval(g).evaluate(vm.id);
        assertEquals(0.6,norm.x(),1e-9);
        assertEquals(0.8,norm.z(),1e-9);

        vm.vectorMath = NodeMath.Vector.MULTIPLY_ADD;
        vm.vector = new Vec3d(2,3,4);
        vm.otherVector = new Vec3d(10,10,10);
        vm.thirdVector = new Vec3d(1,-2,3);
        assertEquals(new Vec3d(21,28,43),eval(g).evaluate(vm.id));

        vm.vectorMath = NodeMath.Vector.ROUND;
        vm.vector = new Vec3d(1.2,2.6,-1.7);
        assertEquals(new Vec3d(1,3,-2),eval(g).evaluate(vm.id));
    }
    @Test void clipNodeSlicesAxesAndPlaneWithBoundsOrAbsoluteOrigin() {
        var g = new AssemblyGraph();
        var block = g.add(Op.BLOCK,"Block");
        // Build a 4x4x2 block slab from (0,0,0) to (3,3,1)
        var row = g.add(Op.ARRAY,"X").wire("geometry",block);
        row.count = 4; row.vector = new Vec3d(1,0,0);
        var wall = g.add(Op.ARRAY,"Y").wire("geometry",row);
        wall.count = 4; wall.vector = new Vec3d(0,1,0);
        var slab = g.add(Op.ARRAY,"Z").wire("geometry",wall);
        slab.count = 2; slab.vector = new Vec3d(0,0,1);

        var clip = g.add(Op.CLIP,"Clip").wire("geometry",slab);
        g.output = g.add(Op.OUTPUT,"Out").wire("geometry",clip).id;

        // Axes mode relative to bounds center (2,2,1): keep +X (x>=2) and -Y (y<2) -> 2*2*2 = 8 blocks
        clip.clipMode = ClipMode.AXES;
        clip.clipRelativeToBounds = true;
        clip.clipX = ClipSide.KEEP_POSITIVE;
        clip.clipY = ClipSide.KEEP_NEGATIVE;
        clip.clipZ = ClipSide.OFF;
        var axesOut = eval(g).geometry(g.output);
        assertEquals(8,axesOut.blocks.size());
        assertTrue(axesOut.blocks.keySet().stream().allMatch(p -> p.x() >= 2 && p.y() < 2));

        // Plane mode: normal (1,1,0), origin at bounds center (2,2,1), distance 0, keep positive
        clip.clipMode = ClipMode.PLANE;
        clip.otherVector = new Vec3d(1,1,0);
        clip.value = 0;
        clip.clipKeepPositive = true;
        var planeOut = eval(g).geometry(g.output);
        assertFalse(planeOut.blocks.isEmpty());
        assertTrue(planeOut.blocks.keySet().stream().allMatch(p -> (p.x() + 0.5 - 2.0) + (p.y() + 0.5 - 2.0) >= -1e-9));

        // Absolute mode clips from explicit center without bounds offset
        clip.clipMode = ClipMode.AXES;
        clip.clipRelativeToBounds = false;
        clip.vector = new Vec3d(1,0,0);
        clip.clipX = ClipSide.KEEP_NEGATIVE;
        clip.clipY = ClipSide.OFF;
        clip.clipZ = ClipSide.OFF;
        var absOut = eval(g).geometry(g.output);
        assertEquals(8,absOut.blocks.size());
        assertTrue(absOut.blocks.keySet().stream().allMatch(p -> p.x() == 0));
    }
    @Test void legacyIntegerLasmJsonDeserializesCleanly() throws Exception {
        String legacy = """
                {
                  "format": 2,
                  "name": "Legacy",
                  "nodes": [],
                  "graph": {
                    "version": 1,
                    "output": "out",
                    "nodes": [
                      {"id":"b","op":"BLOCK","name":"B","block":"minecraft:stone","vector":{"x":0,"y":0,"z":0},"inputs":{},"edits":[]},
                      {"id":"t","op":"TRANSFORM","name":"Move","block":"minecraft:oak_planks","path":"","vector":{"x":3,"y":2,"z":-1},"inputs":{"geometry":"b"},"edits":[]},
                      {"id":"out","op":"OUTPUT","name":"Out","block":"minecraft:oak_planks","path":"","vector":{"x":0,"y":0,"z":0},"inputs":{"geometry":"t"},"edits":[]}
                    ]
                  }
                }
                """;
        var lasm = AssemblyIo.fromJson(legacy);
        assertNotNull(lasm.graph.boxes);
        var out = eval(lasm.graph).geometry(lasm.graph.output);
        assertEquals(Set.of(new Vec3i(3,2,-1)),out.blocks.keySet());
    }
    @Test void nestedShelfSurvivesReopenAndBranchPreview() throws Exception {
        var g=AssemblyGraph.shelf();
        named(g,"Rows").count=5;
        var doc=new AssemblyIo.Lasm("Shelving");doc.graph=g;
        var reopened=AssemblyIo.fromJson(AssemblyIo.toJson(doc));
        assertTrue(reopened.structurallyEquals(doc));
        var e=eval(reopened.graph);
        assertEquals(6,e.geometry(named(g,"Shelf Row").id).blocks.size());
        var output=e.geometry(g.output);
        assertEquals(30,output.blocks.size());
        assertEquals(new Vec3i(5,14,1),output.bounds().size());
        for (int i=0;i<5;i++) assertEquals("minecraft:barrel",output.blocks.get(new Vec3i(2,1+i*3,0)).state());
    }
    @Test void highestLayerAndExplicitEraseWin() {
        var g=new AssemblyGraph();
        var a=g.add(Op.BLOCK,"Bottom");var b=g.add(Op.BLOCK,"Top"); b.block="minecraft:iron_block";
        var m=g.add(Op.MERGE,"Merge").wire("lower",a).wire("upper",b);
        var edit=g.add(Op.EDIT,"Erase");
        edit.edits.add(new Stroke(Vec3i.ZERO,""));
        var out=g.add(Op.OUTPUT,"Output").wire("geometry",m);g.output=out.id;
        assertEquals(b.block,eval(g).geometry(g.output).blocks.get(Vec3i.ZERO).state());
        assertEquals(1,eval(g).geometry(m.id).overlaps);
        m.wire("upper",edit);assertTrue(eval(g).geometry(g.output).blocks.isEmpty());
        edit.edits.clear();assertEquals(1,eval(g).geometry(g.output).blocks.size());
    }
    @Test void sourceMaskClipsUpperBlocksAndErasuresInAssemblyCoordinates() {
        var g = new AssemblyGraph();
        var lower = g.add(Op.SOURCE,"Lower schematic"); lower.path = "lower";
        var upper = g.add(Op.EDIT,"Upper edits");
        var mask = g.add(Op.SOURCE,"Mask schematic"); mask.path = "mask";
        var merge = g.add(Op.MERGE,"Merge").wire("lower",lower).wire("upper",upper).wire("mask",mask);
        g.output = g.add(Op.OUTPUT,"Output").wire("geometry",merge).id;
        var foundation = new Geometry();
        var stencil = new Geometry();
        var lowerCell = new Cell("minecraft:stone",null);
        var inside = new Vec3i(-1,0,0);
        var outside = new Vec3i(1,0,0);
        var eraseInside = Vec3i.ZERO;
        var eraseOutside = new Vec3i(2,0,0);
        for (var p : List.of(inside,outside,eraseInside,eraseOutside)) foundation.put(p,lowerCell);
        stencil.put(inside,new Cell("minecraft:glass",null));
        stencil.put(eraseInside,new Cell("minecraft:glass",null));
        upper.edits.add(new Stroke(inside,"minecraft:gold_block"));
        upper.edits.add(new Stroke(outside,"minecraft:gold_block"));
        upper.edits.add(new Stroke(eraseInside,""));
        upper.edits.add(new Stroke(eraseOutside,""));
        var output = new GraphEvaluator(g.copy(),path -> path.equals("mask") ? stencil : foundation).geometry(g.output);
        assertEquals("minecraft:gold_block",output.blocks.get(inside).state());
        assertEquals(lowerCell,output.blocks.get(outside));
        assertEquals(lowerCell,output.blocks.get(eraseOutside));
        assertEquals(Set.of(eraseInside),output.cuts);
        assertEquals(Map.of(inside,"Upper edits"),output.winners);
        assertEquals(1,output.overlaps);

        merge.invertMask = true;
        var inverted = new GraphEvaluator(g.copy(),path -> path.equals("mask") ? stencil : foundation).geometry(g.output);
        assertEquals(lowerCell,inverted.blocks.get(inside));
        assertEquals("minecraft:gold_block",inverted.blocks.get(outside).state());
        assertEquals(lowerCell,inverted.blocks.get(eraseInside));
        assertEquals(Set.of(eraseOutside),inverted.cuts);
        assertEquals(Map.of(outside,"Upper edits"),inverted.winners);
        assertEquals(1,inverted.overlaps);

        merge.inputs.remove("mask");
        var disconnected = new GraphEvaluator(g.copy(),path -> foundation).geometry(g.output);
        assertEquals(Set.of(eraseInside,eraseOutside),disconnected.cuts);
        assertEquals(2,disconnected.overlaps);
    }
    @Test void offsetAlignmentKeepsTileAndRegionRole() {
        var g=new AssemblyGraph();var asset=g.add(Op.SOURCE,"Capture");var support=g.add(Op.BLOCK,"Shelf");
        var align=g.add(Op.ALIGN_TOP,"Align").wire("asset",asset).wire("support",support);
        g.output=g.add(Op.OUTPUT,"Output").wire("geometry",align).id;
        Object tile=new Object();Vec3i p=new Vec3i(-7,-3,8);
        var original=new Geometry();original.put(p,new Cell("minecraft:chest",tile));
        JsonObject meta=new JsonObject();meta.addProperty("role","DIG");
        original.regions.add(new Region(meta,new Box(p,p.add(ONE))));
        var moved=new GraphEvaluator(g,path->original).geometry(g.output);
        assertSame(tile,moved.blocks.get(new Vec3i(0,1,0)).blockEntity());
        assertEquals(new Vec3i(0,1,0),moved.regions.getFirst().box().min());
        assertTrue(original.blocks.containsKey(p));
    }
    @Test void alignsFlushAndCentersOnAllSixSides() {
        var g = new AssemblyGraph();
        var asset = g.add(Op.SOURCE,"Asset"); asset.path = "asset";
        var support = g.add(Op.SOURCE,"Support"); support.path = "support";
        var align = g.add(Op.ALIGN_TOP,"Align").wire("asset",asset).wire("support",support);
        g.output = g.add(Op.OUTPUT,"Output").wire("geometry",align).id;
        var assetGeometry = new Geometry();
        var supportGeometry = new Geometry();
        var metadata = new JsonObject();
        var size = new Vec3i(4,3,2);
        assetGeometry.regions.add(new Region(metadata,new Box(new Vec3i(-3,2,4),new Vec3i(1,5,6))));
        supportGeometry.regions.add(new Region(metadata,new Box(new Vec3i(7,-2,-5),new Vec3i(10,4,0))));
        var expected = Map.of(
                AlignmentSide.TOP,new Vec3i(6,4,-4),
                AlignmentSide.BOTTOM,new Vec3i(6,-5,-4),
                AlignmentSide.EAST,new Vec3i(10,-1,-4),
                AlignmentSide.WEST,new Vec3i(3,-1,-4),
                AlignmentSide.SOUTH,new Vec3i(6,-1,0),
                AlignmentSide.NORTH,new Vec3i(6,-1,-7));
        Sources sources = path -> path.equals("asset") ? assetGeometry : supportGeometry;
        for (var entry : expected.entrySet()) {
            align.alignmentSide = entry.getKey();
            Box bounds = new GraphEvaluator(g.copy(),sources).geometry(g.output).bounds();
            assertEquals(new Box(entry.getValue(),entry.getValue().add(size)),bounds,entry.getKey().name());
        }
        align.alignmentSide = null; // older files have no side field
        var legacy = AssemblyGraph.JSON.fromJson(AssemblyGraph.JSON.toJson(g),AssemblyGraph.class);
        assertEquals(expected.get(AlignmentSide.TOP),new GraphEvaluator(legacy,sources).geometry(g.output).bounds().min());
    }
    @Test void threeAxisTransformMovesBlocksCutsAndRegionBoundsBeforeOffset() {
        var g = new AssemblyGraph();
        var source = g.add(Op.SOURCE,"Source");
        var turn = g.add(Op.TRANSFORM,"Turn").wire("geometry",source);
        turn.turnsX = 1;
        turn.turns = 1;
        turn.turnsZ = 1;
        turn.vector = new Vec3d(5,6,7);
        g.output = g.add(Op.OUTPUT,"Output").wire("geometry",turn).id;
        var input = new Geometry();
        var block = new Cell("minecraft:stone",null);
        input.put(new Vec3i(1,2,3),block);
        input.erase(new Vec3i(-1,4,0));
        JsonObject metadata = new JsonObject();
        input.regions.add(new Region(metadata,new Box(Vec3i.ZERO,new Vec3i(2,3,4))));
        var output = new GraphEvaluator(g.copy(),path->input).geometry(g.output);
        assertEquals(Map.of(new Vec3i(8,4,8),block),output.blocks);
        assertEquals(Set.of(new Vec3i(5,2,6)),output.cuts);
        assertEquals(new Box(new Vec3i(5,4,7),new Vec3i(9,7,9)),output.regions.getFirst().box());
    }
    @Test void wiredScatterReproducesWithoutReplacement() {
        var g=AssemblyGraph.shelf();var block=named(g,"Payload");
        var surface=g.add(Op.SURFACE,"Faces").wire("geometry",named(g,"Rows"));
        var points=g.add(Op.SCATTER,"Scatter").wire("surface",surface);points.seed=42;points.count=4;
        var instances=g.add(Op.INSTANCE,"Instances").wire("asset",block).wire("points",points);
        var a=eval(g).geometry(instances.id);
        assertEquals(4,a.blocks.size());
        assertEquals(a.blocks,eval(g.copy()).geometry(instances.id).blocks);
        points.seed=31;assertNotEquals(a.blocks,eval(g).geometry(instances.id).blocks);
    }
    @Test void cyclesAndMissingSourcesIdentifyNode() {
        var g=AssemblyGraph.shelf();named(g,"Paint").wire("geometry",g.find(g.output));
        assertTrue(assertThrows(IllegalArgumentException.class,()->eval(g).geometry(g.output)).getMessage().contains("Cycle"));
        var source=g.add(Op.SOURCE,"Roof capture");source.path="absent.litematic";
        assertTrue(assertThrows(IllegalArgumentException.class,()->eval(g).geometry(source.id)).getMessage().contains("Roof capture"));
    }
}
