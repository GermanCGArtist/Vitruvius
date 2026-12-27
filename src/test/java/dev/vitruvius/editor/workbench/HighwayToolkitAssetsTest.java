package dev.vitruvius.editor.workbench;

import com.google.gson.*;
import java.util.*;
import java.nio.file.*;
import dev.vitruvius.editor.core.Vec3i;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static dev.vitruvius.editor.workbench.AlignmentData.*;

class HighwayToolkitAssetsTest {
    private AssemblyGraph graph(String name) throws Exception {
        var path=Path.of("highway/highway_"+name+"_hda.vgs");
        var graph=VgsReload.fromScript(Files.readString(path)).graph();
        graph.validate();
        return graph;
    }
    private GraphEvaluator eval(AssemblyGraph graph,Curve.OverrideData d,int profile,int shoulder){
        return new GraphEvaluator(graph,p->new GraphEvaluator.Geometry(),Map.of("Highway_Route",Curve.toOverrideJson(d),
            "profile",new JsonPrimitive(profile),"outer_shoulder",new JsonPrimitive(shoulder)),16_000_000);
    }
    @Test void modules() throws Exception {
        for(String name:List.of("roadway","trench","tunnel","bridge","alignment")){
            var g=graph(name);
            assertFalse(new GraphEvaluator(g,p->new GraphEvaluator.Geometry()).geometry(g.output).blocks.isEmpty(),name);
        }
    }
    @Test void widthsAndCorner() throws Exception {
        var g=graph("roadway");
        var pts=List.of(Vec3d.ZERO,new Vec3d(32,0,0),new Vec3d(32,0,32));
        for(int[] row:new int[][]{{0,1,17},{0,1,13},{1,1,20},{2,1,50},{2,0,48}}){
            var cfg=new Settings(8,GradeMode.FULL_BLOCK_STEP,new Thresholds(),row[2]==13?
                List.of(new SegmentOverride(0,64,SegmentMode.BRIDGE,"",0)):List.of(),96);
            var d=new Curve.OverrideData(pts,false,false,null,cfg);
            var result=eval(g,d,row[0],row[1]).geometry(g.output);
            assertEquals(row[2],result.blocks.keySet().stream().filter(p->p.x()==0 && p.y()==0).count());
            if(row[0]==2){
                int first=row[1]==1?9:8;
                for(int curb:new int[]{first,first+13,first+19,first+32}){
                    var block=result.blocks.get(new Vec3i(0,0,curb-row[2]/2));
                    assertTrue(block.state().contains("stairs"),block.state());
                }
            }
            for(int x=32;x<32+row[2]/2;x++) for(int z=0;z>-row[2]/2;z--)
                assertTrue(result.blocks.containsKey(new Vec3i(x,0,z)),x+","+z);
        }
    }
    @Test void syntheticRoute() throws Exception {
        var g=graph("alignment");
        var pts=List.of(Vec3d.ZERO,new Vec3d(999,0,0));
        var columns=new HashMap<Long,TerrainProfile.Column>();
        for(int x=0;x<1000;x++){
            int y=new int[]{0,-4,-15,4,10,20}[Math.min(5,x/160)];
            for(int z=-32;z<=32;z++) columns.put(TerrainProfile.key(x,z),new TerrainProfile.Column(y,y,TerrainProfile.NONE,true));
        }
        var terrain=new TerrainProfile(0,"test",32,1,columns);
        var cfg=new Settings();
        var d=new Curve.OverrideData(pts,false,false,terrain,cfg);
        var all=stations(new Curve(pts,false),terrain,cfg);
        assertEquals(6,zones(all).size());
        var groups=new HashSet<String>();
        var roles=new HashSet<String>();
        int total=0;
        for(var slice:AlignmentChunker.split(all,cfg)){
            var result=eval(g,d,0,1).slice(slice).geometry(g.output);
            groups.addAll(result.groups.keySet());
            for(var r:result.regions) roles.add(r.metadata().get("role").getAsString());
            for(var st:slice.stations()) assertTrue(result.blocks.containsKey(new Vec3i(st.x(),0,0)));
            total+=slice.stations().size();
        }
        assertEquals(1000,total);
        assertTrue(groups.containsAll(List.of("Bridge/Piers","Embankment/Backing","Tunnel/Shell","Trench/Walls")),groups.toString());
        assertTrue(roles.containsAll(List.of("DIG","FILL","PROTECT")),roles.toString());
    }
}
