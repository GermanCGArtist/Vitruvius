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
