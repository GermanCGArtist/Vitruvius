package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.heavymatica.core.HeavymaticJson;
import dev.vitruvius.heavymatica.core.RegionRole;
import java.util.HashSet;
import org.junit.jupiter.api.Test;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static org.junit.jupiter.api.Assertions.*;

class AssignRoleTest {
    private static GraphEvaluator.Geometry convert(GraphEvaluator.Geometry source) {
        var g = new AssemblyGraph();
        var input = g.add(Op.SOURCE,"Source");
        var node = g.add(Op.ASSIGN_ROLE,"Keep").wire("geometry",input);
        node.role = RegionRole.PROTECT;
        g.output = g.add(Op.OUTPUT,"Output").wire("geometry",node).id;
        var saved = JSON.fromJson(JSON.toJson(g),AssemblyGraph.class);
        var result = new GraphEvaluator(saved,path -> source).geometry(saved.output);
        assertTrue(result.blocks.isEmpty());
        String json = WorkbenchFiles.regionsJson(result,"Test");
        var spec = HeavymaticJson.read(json);
        assertEquals(RegionRole.PROTECT,spec.regions().getFirst().role());
        return WorkbenchFiles.readRegions(json);
    }

    @Test void solidBox() {
        var source = new GraphEvaluator.Geometry();
        var stone = new GraphEvaluator.Cell("minecraft:stone",null);
        for (int x=0;x<31;x++)
            for (int y=0;y<60;y++)
                for (int z=0;z<128;z++) source.blocks.put(new Vec3i(x,y,z),stone);
        var result = convert(source);
        assertEquals(1,result.regions.size());
        assertEquals(source.bounds(),result.bounds());
    }

    @Test void hollowWithDetachedBlock() {
        var source = new GraphEvaluator.Geometry();
        var stone = new GraphEvaluator.Cell("minecraft:stone",null);
        for (int x=-1;x<=1;x++)
            for (int y=-1;y<=1;y++)
                for (int z=-1;z<=1;z++) if (x!=0 || y!=0 || z!=0) source.blocks.put(new Vec3i(x,y,z),stone);
        source.blocks.put(new Vec3i(10,0,0),stone);
        var covered = new HashSet<Vec3i>();
        for (var region : convert(source).regions) {
            var a = region.box().min();
            var b = region.box().maxExclusive();
            for (int x=a.x();x<b.x();x++)
                for (int y=a.y();y<b.y();y++)
                    for (int z=a.z();z<b.z();z++) assertTrue(covered.add(new Vec3i(x,y,z)));
        }
        assertEquals(source.blocks.keySet(),covered);
    }

    private static GraphEvaluator.Geometry script(String code) {
        return PythonNode.run(code,null,null,0,0,0,0,null).geometry();
    }

    @Test void pythonRoleBoxes() {
        var g = script("""
                geo.role_box(0,0,0,30,59,127,'dig','Pit')
                geo.fill(-3,0,0,-1,0,0,'stone')
                geo.assign_role('PROTECT',name='Wall')
                """);
        assertTrue(g.blocks.isEmpty());
        var spec = HeavymaticJson.read(WorkbenchFiles.regionsJson(g,"Test"));
        assertEquals(2,spec.boxCount());
        assertEquals("Pit",spec.regions().getFirst().name());
        assertEquals(new Vec3i(31,60,128),g.regions.getFirst().box().maxExclusive());
        assertEquals(RegionRole.PROTECT,spec.regions().getLast().role());
        assertThrows(RuntimeException.class,()->script("geo.role_box(0,0,0,1,1,1,'bad')"));
        assertThrows(RuntimeException.class,()->script("geo1.role_box(0,0,0,1,1,1,'DIG')"));
    }

    @Test void pythonParallelMerge() {
        var g = script("""
                # @parallel 3 workers=2
                geo.role_box(2,0,0,0,0,0,'FILL')
                part = geo.copy()
                geo.clear_roles()
                geo.merge(part,0,task_index,0)
                """);
        assertEquals(3,g.regions.size());
        assertEquals(new Vec3i(3,3,1),g.regions.getLast().box().maxExclusive());
    }
}
