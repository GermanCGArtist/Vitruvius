package dev.vitruvius.editor.view;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class PieMenuTest {
    @Test
    void slotsFollowBlendersOrder() {
        assertEquals(0, PieMenu.slotAt(8, -100, 0, 20), "left");
        assertEquals(1, PieMenu.slotAt(8, 100, 0, 20), "right");
        assertEquals(2, PieMenu.slotAt(8, 0, 100, 20), "bottom (screen y grows down)");
        assertEquals(3, PieMenu.slotAt(8, 0, -100, 20), "top");
        assertEquals(4, PieMenu.slotAt(8, -70, -70, 20), "top left");
        assertEquals(5, PieMenu.slotAt(8, 70, -70, 20), "top right");
        assertEquals(6, PieMenu.slotAt(8, -70, 70, 20), "bottom left");
        assertEquals(7, PieMenu.slotAt(8, 70, 70, 20), "bottom right");
    }

    @Test
    void theMiddlePicksNothing() {
        assertEquals(-1, PieMenu.slotAt(8, 5, 5, 20));
    }

    @Test
    void withFewerEntriesTheNearestUsedSlotWins() {
        assertEquals(3, PieMenu.slotAt(4, 30, -100, 20), "mostly up: top");
        assertEquals(1, PieMenu.slotAt(4, 100, -30, 20), "mostly right: right");
    }
}
