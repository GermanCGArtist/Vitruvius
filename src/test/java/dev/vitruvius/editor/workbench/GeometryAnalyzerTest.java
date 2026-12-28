package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.*;
import dev.vitruvius.editor.workbench.GraphEvaluator.*;
import dev.vitruvius.editor.workbench.GeometryAnalyzer.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class GeometryAnalyzerTest {
    private static final Cell STONE=new Cell("minecraft:stone",null);
    private static final Cell WALL=new Cell("minecraft:stone_brick_wall",null);

    @Test void overlapClustersIncludeDistantUnsampledEventsAndMultiplicity() {
        ScopedValue.where(GraphEvaluator.INSPECT,true).run(()->{
            Geometry g=new Geometry();
            for (int i=0;i<400;i++) g.recordOverlap(new Vec3i(i,0,0),"A vs B");
            g.recordOverlap(new Vec3i(-800,0,0),"A vs B");
            g.recordOverlap(new Vec3i(-800,0,0),"A vs B");
            assertEquals(256,g.overlapPositions.size());
            var issues=new GeometryAnalyzer().scan(g);
            assertEquals(2,issues.size());
            assertEquals(400,issues.getFirst().count());
            assertEquals(2,issues.getLast().count());
            assertEquals(-800,issues.getLast().box().min().x());
        });
    }

    @Test void barrierGapsAndInterior() {
        Geometry g=new Geometry();
        g.put(Vec3i.ZERO,WALL);
        g.put(new Vec3i(1,0,1),WALL);
        g.put(new Vec3i(3,0,1),WALL);
        List<String> kinds=new GeometryAnalyzer().scan(g).stream().map(Issue::kind).toList();
        assertTrue(kinds.containsAll(List.of("isolated_post","diagonal_gap","collinear_gap","floating?")));
        for (int x=0;x<3;x++) for (int y=0;y<3;y++) for (int z=0;z<3;z++) g.put(new Vec3i(x,y,z),STONE);
        assertTrue(new Rule("interior",null,null,0,0,null).report(g,null,List.of()).contains("1/28"));
        assertTrue(new Rule("connectivity",null,null,0,0,null).report(g,null,List.of()).startsWith("PASS"));
        g.group("road",Vec3i.ZERO);
        assertTrue(new Rule("clearance","road",null,2,0,null).report(g,null,List.of()).startsWith("FAIL"));
        assertTrue(new Rule("intersection","road","absent",0,0,null).report(g,null,List.of()).contains("missing group"));
    }

    @Test void negativeCoordinatesAndStateChanges() {
        Geometry a=new Geometry(), b=new Geometry();
        Vec3i p=new Vec3i(-2,-4,-1);
        a.put(p,WALL);
        b.put(p,STONE);
        b.put(Vec3i.ZERO,STONE);
        Box one=new Box(p,p.add(GeometryAnalyzer.ONE));
        assertEquals(1,GeometryAnalyzer.diff(a,b,null).changed());
        assertEquals(0,GeometryAnalyzer.diff(a,b,one).changed());
        assertEquals(Set.of(p),Inspection.crop(b,one).blocks.keySet());
        assertEquals(2,b.blocks.size());
    }

    @Test void incrementalScanMatchesFullScanWhenGapCloses() {
        Geometry a=new Geometry(),b=new Geometry();
        for (int x:new int[]{0,3,200}) a.put(new Vec3i(x,0,0),WALL);
        b.blocks.putAll(a.blocks);
        b.put(new Vec3i(1,0,0),WALL);
        b.put(new Vec3i(2,0,0),WALL);
        GeometryAnalyzer analyzer=new GeometryAnalyzer();
        analyzer.scan(a);
        assertEquals(new HashSet<>(new GeometryAnalyzer().scan(b)),
                new HashSet<>(analyzer.scan(b,null,GeometryAnalyzer.diff(a,b,null))));
    }

    @Test void wallArmsAndSlabHalvesAreVisibleInHeadlessCloseUps() {
        Geometry g=new Geometry();
        g.put(Vec3i.ZERO,new Cell("minecraft:stone_brick_wall[north=low,south=none]",null));
        var colors=Map.of(Vec3i.ZERO,0xffffff);
        var wall=PreviewImage.shapes(g,colors);
        assertTrue(wall.containsKey(new Vec3i(1,1,0)));
        assertFalse(wall.containsKey(new Vec3i(1,1,3)));
        g.put(Vec3i.ZERO,new Cell("minecraft:stone_slab[type=top]",null));
        var slab=PreviewImage.shapes(g,colors);
        assertEquals(32,slab.size());
        assertTrue(slab.keySet().stream().allMatch(p->p.y()>=2));
    }
}
