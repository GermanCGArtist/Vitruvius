package dev.vitruvius.editor.ui;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.vitruvius.editor.ui.LayerView.Mode;
import org.junit.jupiter.api.Test;

class LayerViewTest {
    private final LayerView base = new LayerView(Mode.SINGLE, 1, 64, 70, 60, 50, 55);

    @Test
    void eachModeShowsItsSlab() {
        assertArrayEquals(new int[] {64, 64}, base.slab(-64, 319));
        assertArrayEquals(new int[] {70, 319}, base.withMode(Mode.ABOVE).slab(-64, 319));
        assertArrayEquals(new int[] {-64, 60}, base.withMode(Mode.BELOW).slab(-64, 319));
        assertArrayEquals(new int[] {50, 55}, base.withMode(Mode.RANGE).slab(-64, 319));
        assertNull(base.withMode(Mode.ALL).slab(-64, 319));
    }

    @Test
    void containsFollowsTheAxis() {
        LayerView x = base.withAxis(0);
        assertTrue(x.contains(64, 0, 0));
        assertFalse(x.contains(63, 64, 64));
        assertTrue(base.withMode(Mode.ALL).contains(1, 2, 3));
    }

    @Test
    void steppingMovesTheModesOwnValueAndARangeAsAWhole() {
        assertEquals(65, base.stepped(1).single());
        assertEquals(69, base.withMode(Mode.ABOVE).stepped(-1).above());
        LayerView r = base.withMode(Mode.RANGE).stepped(3);
        assertEquals(53, r.min());
        assertEquals(58, r.max());
        assertEquals(base.withMode(Mode.ALL), base.withMode(Mode.ALL).stepped(5));
    }

    @Test
    void atKeepsTheThicknessOfARange() {
        LayerView r = base.withMode(Mode.RANGE).at(100);
        assertEquals(100, r.min());
        assertEquals(105, r.max());
        assertEquals(12, base.at(12).single());
    }

    @Test
    void aRangeIsAlwaysOrdered() {
        LayerView r = base.withRange(9, 3);
        assertEquals(3, r.min());
        assertEquals(9, r.max());
    }

    @Test
    void labels() {
        assertEquals("Y = 64", base.label());
        assertEquals("X 50 to 55", base.withAxis(0).withMode(Mode.RANGE).label());
        assertEquals("Z ≥ 70", base.withAxis(2).withMode(Mode.ABOVE).label());
        assertEquals("All layers", base.withMode(Mode.ALL).label());
    }
}
