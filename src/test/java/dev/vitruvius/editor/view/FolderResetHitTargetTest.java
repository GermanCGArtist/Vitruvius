package dev.vitruvius.editor.view;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FolderResetHitTargetTest {
    @Test
    void reproducesOverlapAndVerifiesDisjointHeaderAndResetHitTargets() {
        float x = 10f, y = 20f, availW = 280f, h = 24f, resetW = 48f, gap = 4f;

        // Reproduce old bug: full-width header overlaps right-aligned Reset button
        var oldHeader = new FolderHeaderLayout.Rect(x, y, availW, h);
        var oldReset = new FolderHeaderLayout.Rect(x + availW - resetW, y, resetW, h);
        assertTrue(oldHeader.overlaps(oldReset), "Old layout had overlapping collapsingHeader and Reset button hit targets");

        // Fixed layout: header stops before gap + Reset button
        var fixed = FolderHeaderLayout.compute(x, y, availW, h, resetW, gap, true);
        assertFalse(fixed.headerRect().overlaps(fixed.resetRect()), "Header and Reset rects must be strictly disjoint");
        assertEquals(FolderHeaderLayout.Hit.HEADER, fixed.hitTest(x + 20f, y + h * 0.5f));
        assertEquals(FolderHeaderLayout.Hit.RESET, fixed.hitTest(fixed.resetRect().x() + 10f, y + h * 0.5f));
        assertEquals(FolderHeaderLayout.Hit.NONE, fixed.hitTest(fixed.headerRect().right() + gap * 0.5f, y + h * 0.5f));

        // When no reset button is needed, header spans full available width
        var noReset = FolderHeaderLayout.compute(x, y, availW, h, resetW, gap, false);
        assertEquals(availW, noReset.headerRect().w(), 1e-4f);
        assertNull(noReset.resetRect());
    }
}
