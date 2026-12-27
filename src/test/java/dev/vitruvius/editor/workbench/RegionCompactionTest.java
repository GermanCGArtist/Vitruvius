package dev.vitruvius.editor.workbench;

import java.util.*;
import dev.vitruvius.editor.core.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RegionCompactionTest {
    @Test void verify(){
        var g=new GraphEvaluator.Geometry();
        for(int x=0;x<96;x++) for(int z=0;z<2;z++) for(int y=0;y<2;y++)
            g.regions.add(new GraphEvaluator.Region(new com.google.gson.JsonObject(),
                new Box(new Vec3i(x,y,z),new Vec3i(x+1,y+1,z+1))));
        var merged=GraphEvaluator.compactRegions(g.regions);
        assertEquals(1,merged.size());
        assertEquals(new Vec3i(96,2,2),merged.getFirst().box().maxExclusive());
    }
}
