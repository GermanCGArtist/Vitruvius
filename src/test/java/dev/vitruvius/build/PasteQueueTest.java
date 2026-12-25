package dev.vitruvius.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class PasteQueueTest {
    private final Object overworld = new Object(), nether = new Object();
    private final PasteQueue queue = new PasteQueue();

    @Test
    void sendsInOrderWhileInTheSameLevel() {
        queue.start(overworld, List.of("a", "b"));
        assertEquals(0, queue.dropUnless(overworld));
        assertEquals("a", queue.poll());
        assertEquals("b", queue.poll());
        assertTrue(queue.isEmpty());
        assertNull(queue.poll());
    }

    @Test
    void anotherLevelDropsTheRestForGood() {
        queue.start(overworld, List.of("a", "b", "c"));
        queue.poll();
        assertEquals(2, queue.dropUnless(nether));
        assertEquals(0, queue.dropUnless(overworld));
        assertNull(queue.poll(), "coming back does not resume it");
    }

    @Test
    void leavingTheWorldDropsIt() {
        queue.start(overworld, List.of("a"));
        assertEquals(1, queue.dropUnless(null));
        assertTrue(queue.isEmpty());
    }
}
