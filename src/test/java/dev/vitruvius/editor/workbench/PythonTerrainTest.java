package dev.vitruvius.editor.workbench;

import java.util.*;
import dev.vitruvius.editor.core.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PythonTerrainTest {
    @Test void verify(){
        var p=new PythonTerrain(new TerrainProfile(1,"world",0,1,Map.of(0L,new TerrainProfile.Column(8,4,7,true))));
        assertEquals(4L,((PyScript.Builtin)p.attribute("solid_y")).call(List.of(0L,0L),Map.of()));
        assertNull(((PyScript.Builtin)p.attribute("water_y")).call(List.of(1L,0L),Map.of()));
    }
}
