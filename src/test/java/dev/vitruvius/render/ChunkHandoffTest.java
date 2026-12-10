package dev.vitruvius.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChunkHandoffTest {
    @Test
    void adjacentColumnsCanSwitchIndependentlyAtTheExactCutoff() {
        var handoff = new ChunkHandoff(-8, -8, 64);
        assertTrue(handoff.drawsDetail(3, -1));
        assertFalse(handoff.drawsDetail(4, -1));
        assertTrue(handoff.drawsDetail(-5, -1));
        assertFalse(handoff.drawsDetail(-6, -1));
        assertFalse(handoff.drawsDetail(2, 2));
    }

    @Test
    void cameraMovementUpdatesTheHandoffWithinAChunk() {
        assertFalse(new ChunkHandoff(7.5, 8, 64).drawsDetail(4, 0));
        assertTrue(new ChunkHandoff(8.5, 8, 64).drawsDetail(4, 0));
    }

    @Test
    void worldDiffsFadeBeforeTheHandoffEvenAtShortRenderDistances() {
        var handoff = new ChunkHandoff(8, 8, 64);
        assertEquals(1f, handoff.overlayOpacity(2, 0));
        assertEquals(0.5f, handoff.overlayOpacity(3, 0));
        assertEquals(0f, handoff.overlayOpacity(4, 0));
        assertEquals(0f, handoff.overlayOpacity(5, 0));

        var shortRange = new ChunkHandoff(8, 8, 32);
        assertEquals(1f, shortRange.overlayOpacity(1, 0));
        assertEquals(0f, shortRange.overlayOpacity(2, 0));
    }
}
