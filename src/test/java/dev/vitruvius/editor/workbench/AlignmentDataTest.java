package dev.vitruvius.editor.workbench;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AlignmentDataTest {
    @Test void roundTrip(){
        var d=new Curve.OverrideData(List.of(Vec3d.ZERO,new Vec3d(16,2,0),new Vec3d(16,2,5)),false,false,null,new AlignmentData.Settings());
        assertEquals(d,Curve.parseOverride(Curve.toOverrideJson(d)));
        var s=AlignmentData.stations(new Curve(d.points(),false),null,d.alignment());
        assertEquals(22,s.size());
        assertEquals(1,s.get(8).deckY());
        assertEquals(1,s.get(16).dz());
    }
}
