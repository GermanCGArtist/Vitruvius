package dev.vitruvius.editor.workbench;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TerrainProfileTest {
    @Test void roundTrip(){
        var p=new TerrainProfile(1,"world",1,1,Map.of(TerrainProfile.key(-2,3),new TerrainProfile.Column(8,4,7,true)));
        assertEquals(p,TerrainProfile.fromJson(p.toJson()));
        assertEquals(7,p.stats(-2,3,0,3).maxWater());
        assertFalse(p.at(0,0).loaded());
    }
}
