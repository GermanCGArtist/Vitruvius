package dev.vitruvius.editor.workbench;

import java.util.*;
import dev.vitruvius.editor.core.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AlignmentChunkerTest {
    @Test void verify(){
        var cfg=new AlignmentData.Settings();
        var all=AlignmentData.stations(new Curve(List.of(Vec3d.ZERO,new Vec3d(96,0,0),new Vec3d(96,0,903)),false),null,cfg);
        var chunks=AlignmentChunker.split(all,cfg);
        assertEquals(11,chunks.size());
        assertEquals(95,chunks.get(1).before().index());
        assertEquals(all,chunks.stream().flatMap(c->c.stations().stream()).toList());
    }
}
