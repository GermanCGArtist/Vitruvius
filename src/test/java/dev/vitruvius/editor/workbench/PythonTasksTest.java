package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import java.util.ArrayList;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PythonTasksTest {
    private static PythonNode.Result run(String code) {
        return PythonNode.run(code,null,null,0,0,0,42,null);
    }

    @Test void orderSeedsOverlapsAndGroupsAreIndependentOfScheduling() {
        String body = """
                import random
                i = task_index
                for j in range((task_count-i)*100):
                    pass
                print(i, task_seed, random.randint(0,1000000))
                geo.set(i,0,0,"stone")
                geo.set(0,1,0,"glass" if i==11 else "dirt")
                geo.add_to_group(str(i),0,1,0)
                """;
        var serial = run("# @parallel 12 workers=1\n"+body);
        var g = serial.geometry();
        assertEquals(13,g.blocks.size());
        assertEquals("minecraft:glass",g.blocks.get(new Vec3i(0,1,0)).state());
        assertEquals(1,g.groups.get("11").size());
        assertTrue(g.groups.get("0").isEmpty());
        assertTrue(serial.printed().startsWith("0 42 "));
        assertEquals(12,serial.printed().lines().count());
        for (int workers : new int[]{4,2,3,4}) {
            var other = run("# @parallel 12 workers="+workers+"\r\n"+body);
            assertEquals(serial.printed(),other.printed());
            assertEquals(new ArrayList<>(g.blocks.entrySet()),new ArrayList<>(other.geometry().blocks.entrySet()));
            assertEquals(g.groups,other.geometry().groups);
        }
    }

    @Test void inputIsOverlayBaseOnlyOnce() {
        var input=run("geo.set(0,0,0,'stone')").geometry();
        var result=PythonNode.run("# @parallel 3\nprint(geo.count(),geo1.count())\ngeo.set(task_index+1,0,0,'glass')",
                input,null,0,0,0,0,null);
        assertEquals("0 1\n".repeat(3),result.printed());
        assertEquals(4,result.geometry().blocks.size());
        assertEquals(1,input.blocks.size());
        assertEquals(1,PythonNode.run("# regular script",input,null,0,0,0,0,null).geometry().blocks.size());
    }

    @Test void rejectsBadPlansAndReportsFirstFailureInIndexOrder() {
        for (String bad : new String[]{"0","257","2 workers=0","2 workers=5","many"})
            assertThrows(IllegalArgumentException.class,()->run("# @parallel "+bad));
        var error=assertThrows(IllegalArgumentException.class,()->run("# @parallel 8\nif task_index >= 2: print(undefined)"));
        assertTrue(error.getMessage().contains("task 2"));
    }

    @Test void stopsActiveTasksWithoutPublishingPartialOutput() {
        AtomicInteger polls=new AtomicInteger();
        assertThrows(CancellationException.class,()->PythonNode.run("# @parallel 4\nwhile True: pass",
                null,null,0,0,0,0,()->polls.incrementAndGet()>12));
        assertEquals(4,run("# @parallel 4\ngeo.set(task_index,0,0,'stone')").geometry().blocks.size());
    }
}
