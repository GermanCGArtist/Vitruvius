package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.io.AssemblyIo;
import org.junit.jupiter.api.Test;
import java.util.*;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static org.junit.jupiter.api.Assertions.*;

class GraphEditsTest {
    private static GraphEvaluator eval(AssemblyGraph g) {
        return new GraphEvaluator(g,path->{throw new IllegalArgumentException("Missing source "+path);});
    }
    private static Node named(AssemblyGraph g,String name) {
        return g.nodes.stream().filter(n->n.name.equals(name)).findFirst().orElseThrow();
    }
    private static AssemblyGraph chain() {
        var g=new AssemblyGraph();
        var block=g.add(Op.BLOCK,"Block");
        var array=g.add(Op.ARRAY,"Array").wire("geometry",block); array.vector=new Vec3d(1,0,0); array.count=4;
        var move=g.add(Op.TRANSFORM,"Move").wire("geometry",array); move.vector=new Vec3d(0,2,0);
        g.output=g.add(Op.OUTPUT,"Output").wire("geometry",move).id;
        return g;
    }

    @Test void exposedPythonChoicesAndTogglesKeepTheirDefaultsThroughGroupPorts() {
        var root = new AssemblyGraph();
        var group = root.add(AssemblyGraph.Op.ASSEMBLY, "Tree group");
        var python = group.assembly.add(AssemblyGraph.Op.PYTHON, "Tree");
        python.code = """
                # @param species choice "Species" Oak "Pale Oak" Birch
                # @param details bool "Details" true
                """;
        python.pyParams.put("species", "Pale Oak");

        var species = GraphEdits.expose(group.assembly, python, "species");
        var details = GraphEdits.expose(group.assembly, python, "details");
        var rootSpecies = GraphEdits.expose(root, group, species.id);
        var rootDetails = GraphEdits.expose(root, group, details.id);

        assertEquals(1.0, rootSpecies.value);
        assertEquals(1.0, rootDetails.value);
        assertEquals(java.util.List.of("Oak", "Pale Oak", "Birch"), PythonNode.exposedControl(root, rootSpecies).choices());
        assertEquals(PythonNode.ParamType.BOOL, PythonNode.exposedControl(root, rootDetails).type());
    }

    @Test void driverNodesKeepDefaultsAndCanDriveSeveralInputs() throws Exception {
        var graph = chain();
        var array = named(graph,"Array");
        var move = named(graph,"Move");
        var block = named(graph,"Block");
        var before = eval(graph).geometry(graph.output).blocks;

        var count = GraphEdits.drive(graph,array,"count");
        var offset = GraphEdits.drive(graph,move,"offset");
        var material = GraphEdits.drive(graph,block,"block");
        assertEquals(Op.NUMBER,count.op);
        assertEquals(4,count.value);
        assertEquals(new Vec3d(0,2,0),offset.vector);
        assertEquals(block.block,material.block);
        assertEquals(before,eval(graph).geometry(graph.output).blocks);
        assertThrows(IllegalArgumentException.class,()->GraphEdits.drive(graph,array,"count"));

        count.value = 6;
        offset.wire("z",count);
        material.block = "minecraft:stone";
        var doc = new AssemblyIo.Lasm("Driven array");
        doc.graph = graph;
        var saved = AssemblyIo.fromJson(AssemblyIo.toJson(doc)).graph;
        var result = eval(saved).geometry(saved.output);
        assertEquals(6,result.blocks.size());
        assertEquals("minecraft:stone",result.blocks.get(new Vec3i(5,2,6)).state());
    }

    @Test void driverCanChangeAnAxisThatUsedToBeInspectorOnly() {
        var graph = chain();
        var vector = graph.add(Op.VECTOR,"Vector");
        vector.vector = new Vec3d(3,5,7);
        var component = graph.add(Op.COMPONENT,"Axis value").wire("vector",vector);
        var driver = GraphEdits.drive(graph,component,"axis");
        assertEquals(5.0,(double)eval(graph).evaluate(component.id),1e-9);
        driver.value = 2;
        assertEquals(7.0,(double)eval(graph).evaluate(component.id),1e-9);
    }

    @Test void arrangeFlowsTopToBottom() {
        var g=AssemblyGraph.shelf();
        assertEquals("vertical",g.layout);
        for (Node n:g.nodes) for (String src:n.inputs.values())
            assertTrue(g.find(src).canvasY<n.canvasY,n.name+" must sit below "+g.find(src).name);
        Node out=g.find(g.output);
        assertTrue(g.nodes.stream().allMatch(n->n.canvasY<=out.canvasY),"the output is lowest");
        assertEquals("vertical",named(g,"Shelf Row").assembly.layout);
    }

    @Test void legacyGraphsKeepNullLayoutUntilArranged() throws Exception {
        var doc=new AssemblyIo.Lasm("Legacy"); doc.graph=chain(); doc.graph.layout=null;
        var reopened=AssemblyIo.fromJson(AssemblyIo.toJson(doc));
        assertNull(reopened.graph.layout);
        GraphEdits.arrangeAll(reopened.graph);
        assertEquals("vertical",reopened.graph.layout);
    }

    @Test void groupKeepsResultAndUngroupRestoresIt() {
        var g=chain();
        var before=eval(g).geometry(g.output).blocks.keySet();
        Node group=GraphEdits.group(g,List.of(named(g,"Array"),named(g,"Move")));
        assertEquals(3,g.nodes.size());
        assertEquals(1,group.inputs.size(),"the block feeds the group through one input");
        assertEquals(group.id,g.find(g.output).inputs.get("geometry"));
        g.validate();
        assertEquals(before,eval(g).geometry(g.output).blocks.keySet());

        GraphEdits.ungroup(g,group);
        g.validate();
        assertEquals(4,g.nodes.size());
        assertEquals(before,eval(g).geometry(g.output).blocks.keySet());
    }

    @Test void groupRefusesTwoPublishedNodes() {
        var g=chain();
        var extra=g.add(Op.BOUNDS,"Size").wire("geometry",named(g,"Array"));
        var ex=assertThrows(IllegalArgumentException.class,()->GraphEdits.group(g,List.of(named(g,"Array"),named(g,"Move"))));
        assertTrue(ex.getMessage().contains("one geometry"));
        assertTrue(g.nodes.contains(extra),"nothing changed");
    }

    @Test void dissolveJoinsTheChain() {
        var g=chain();
        GraphEdits.dissolve(g,List.of(named(g,"Move")));
        assertEquals(named(g,"Array").id,g.find(g.output).inputs.get("geometry"));
        g.validate();
        assertEquals(4,eval(g).geometry(g.output).blocks.size());
    }

    @Test void duplicateKeepsInnerWiresOnly() {
        var g=chain();
        var copies=GraphEdits.duplicate(g,List.of(named(g,"Array"),named(g,"Move")));
        assertEquals(2,copies.size());
        Node arrayCopy=copies.get(0), moveCopy=copies.get(1);
        assertTrue(arrayCopy.inputs.isEmpty(),"the wire from the block is left out");
        assertEquals(arrayCopy.id,moveCopy.inputs.get("geometry"));
        assertNotEquals(named(g,"Array").id,arrayCopy.id);
        g.validate();
    }

    @Test void linkChainAndDeleteNeverTouchOutput() {
        var g=new AssemblyGraph();
        var a=g.add(Op.BLOCK,"A"); var t=g.add(Op.TRANSFORM,"T"); var out=g.add(Op.OUTPUT,"Out"); g.output=out.id;
        a.canvasY=0; t.canvasY=100; out.canvasY=200;
        assertEquals(2,GraphEdits.linkChain(g,List.of(out,t,a)));
        assertEquals(a.id,t.inputs.get("geometry"));
        assertEquals(t.id,out.inputs.get("geometry"));
        GraphEdits.remove(g,List.of(t,out));
        assertTrue(g.nodes.contains(out));
        assertTrue(out.inputs.isEmpty());
    }

    @Test void groupAssetRetainsExposedShapeDefaultsAcrossSaveAndUngroup() throws Exception {
        var g=new AssemblyGraph();
        var shape=g.add(Op.SHAPE,"Shape");
        shape.vector=new Vec3d(3,3,3);
        shape.fill="";
        g.output=g.add(Op.OUTPUT,"Output").wire("geometry",shape).id;
        assertEquals(26,eval(g).geometry(g.output).blocks.size());

        var group=GraphEdits.group(g,List.of(shape));
        var port=GraphEdits.expose(group.assembly,shape,"size");
        assertEquals(new Vec3d(3,3,3),port.vector);
        assertEquals(26,eval(g).geometry(g.output).blocks.size());
        var asset=new AssemblyIo.Lasm("Hollow shape");
        asset.graph=group.assembly;
        var imported=AssemblyIo.fromJson(AssemblyIo.toJson(asset)).graph;
        assertEquals(26,eval(imported).geometry(imported.output).blocks.size());
        group.assembly=imported;
        imported.find(port.id).vector=new Vec3d(4,3,3);
        assertEquals(34,eval(g).geometry(g.output).blocks.size());

        GraphEdits.ungroup(g,group);
        assertEquals(34,eval(g).geometry(g.output).blocks.size());
    }

    @Test void exposedMaterialsKeepDefaultsAndAcceptWiredOverrides() throws Exception {
        var g = new AssemblyGraph();
        var shape = g.add(Op.SHAPE, "Shape");
        shape.vector = new Vec3d(3, 3, 3);
        shape.fill = "";
        g.output = g.add(Op.OUTPUT, "Output").wire("geometry", shape).id;
        var group = GraphEdits.group(g, List.of(shape));
        var fill = GraphEdits.expose(group.assembly, shape, "fill");
        assertEquals("Fill block", fill.name);
        assertEquals("", fill.block);
        assertEquals(26, eval(g).geometry(g.output).blocks.size());

        var material = g.add(Op.BLOCK_STATE, "Fill material");
        material.block = "minecraft:stone";
        group.wire(fill.id, material);
        var doc = new AssemblyIo.Lasm("Shape");
        doc.graph = g;
        var reopened = AssemblyIo.fromJson(AssemblyIo.toJson(doc)).graph;
        assertEquals("minecraft:stone", eval(reopened).geometry(reopened.output).blocks.get(new Vec3i(1, 1, 1)).state());

        group.inputs.remove(fill.id);
        fill.block = "minecraft:bricks";
        GraphEdits.ungroup(g, group);
        assertEquals("minecraft:bricks", eval(g).geometry(g.output).blocks.get(new Vec3i(1, 1, 1)).state());
    }

    @Test void promotingConstantPreservesFanOutAndKeepsGroupCopiesIndependent() {
        var g = chain();
        var array = named(g, "Array");
        var move = named(g, "Move");
        var count = g.add(Op.NUMBER, "Repetitions");
        count.value = 6;
        array.wire("count", count);
        move.wire("turns", count);
        var group = GraphEdits.group(g, List.of(count, array, move));
        var before = eval(g).geometry(g.output).blocks.keySet();

        GraphEdits.promote(count);
        assertEquals(Op.NUMBER_INPUT, count.op);
        assertEquals(count.id, array.inputs.get("count"));
        assertEquals(count.id, move.inputs.get("turns"));
        assertEquals(before, eval(g).geometry(g.output).blocks.keySet());

        var duplicate = GraphEdits.duplicate(g, List.of(group)).getFirst();
        duplicate.inputs.putAll(group.inputs);
        duplicate.assembly.find(count.id).value = 2;
        assertEquals(2, eval(g).geometry(duplicate.id).blocks.size());
        assertEquals(6, eval(g).geometry(group.id).blocks.size());
    }

    @Test void saveAsAndGroupImportKeepNestedSourceTargets() {
        var g=new AssemblyGraph();
        var group=g.add(Op.ASSEMBLY,"Group");
        var source=group.assembly.add(Op.SOURCE,"Source");
        source.path="../blocks/shelf.litematic";
        var oldDir=java.nio.file.Path.of("original","assembly").toAbsolutePath().normalize();
        var groupDir=java.nio.file.Path.of("library","groups").toAbsolutePath().normalize();
        var newDir=java.nio.file.Path.of("output").toAbsolutePath().normalize();
        var expected=oldDir.resolve(source.path).normalize();

        var exported=group.assembly.copy();
        exported.rebaseSources(oldDir,groupDir);
        assertEquals(expected,groupDir.resolve(exported.find(source.id).path).normalize());
        exported.rebaseSources(groupDir,newDir);
        assertEquals(expected,newDir.resolve(exported.find(source.id).path).normalize());
        assertEquals("../blocks/shelf.litematic",source.path);
    }

    @Test void linkRefusesCycles() {
        var g=chain();
        assertFalse(GraphEdits.link(g,named(g,"Move"),named(g,"Array")));
    }

    @Test void arrangeSelectedOnlyTouchesSelectionPullsLeafInputsAndSkipsSingleNode() {
        var g = new AssemblyGraph();
        var param = g.add(Op.NUMBER, "Count");
        var block = g.add(Op.BLOCK, "Block");
        var array = g.add(Op.ARRAY, "Array").wire("geometry", block).wire("count", param);
        var move = g.add(Op.TRANSFORM, "Move").wire("geometry", array);
        var out = g.add(Op.OUTPUT, "Output").wire("geometry", move);
        g.output = out.id;

        // Position unselected nodes far away and verify they remain untouched
        block.canvasX = -500; block.canvasY = -300;
        out.canvasX = 777; out.canvasY = 888;
        // Mess up selected nodes
        param.canvasX = 320; param.canvasY = 40;
        array.canvasX = 280; array.canvasY = 60;
        move.canvasX = 300; move.canvasY = 50;

        assertEquals(0, GraphEdits.arrangeSelected(g, List.of(array)), "Single selection is a no-op");
        assertEquals(3, GraphEdits.arrangeSelected(g, List.of(param, array, move)));

        // Unselected nodes untouched
        assertEquals(-500f, block.canvasX);
        assertEquals(-300f, block.canvasY);
        assertEquals(777f, out.canvasX);
        assertEquals(888f, out.canvasY);

        // Selected nodes flow top-to-bottom with leaf param pulled directly above array
        assertTrue(param.canvasY < array.canvasY);
        assertTrue(array.canvasY < move.canvasY);
        assertEquals(array.canvasY - GraphEdits.ROW, param.canvasY, 0.01f);
        assertTrue(GraphEdits.hasOutgoingWires(g, array));
        assertFalse(GraphEdits.hasOutgoingWires(g, out));
    }

    @Test void networkBoxesWrapNodesTrackMembershipAndSurviveCopyAndJson() throws Exception {
        var g = chain();
        var array = named(g, "Array");
        var move = named(g, "Move");
        array.canvasX = 100; array.canvasY = 100;
        move.canvasX = 100; move.canvasY = 190;
        var block = named(g, "Block");
        block.canvasX = -300; block.canvasY = -200;

        NetworkBox box = GraphEdits.wrapSelection(List.of(array, move), "Transform Chain");
        g.boxes.add(box);
        var inside = GraphEdits.nodesInside(g, box);
        assertEquals(Set.of(array, move), new HashSet<>(inside));

        AssemblyGraph copy = g.copy();
        copy.boxes.getFirst().title = "Edited";
        assertEquals("Transform Chain", g.boxes.getFirst().title);

        var doc = new AssemblyIo.Lasm("Boxed");
        doc.graph = g;
        var roundTrip = AssemblyIo.fromJson(AssemblyIo.toJson(doc));
        assertEquals(1, roundTrip.graph.boxes.size());
        assertEquals("Transform Chain", roundTrip.graph.boxes.getFirst().title);
    }
}
