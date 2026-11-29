package dev.vitruvius;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TransparentOverlayHelperTest {
    @Test
    void zeroAndNegativeAlphaStayZero() {
        assertEquals(0f, TransparentOverlayHelper.attenuateQuadAlpha(0f));
        assertEquals(0f, TransparentOverlayHelper.attenuateQuadAlpha(-0.5f));
    }

    @Test
    void alreadyFaintAlphaIsNotIncreased() {
        assertEquals(0.02f, TransparentOverlayHelper.attenuateQuadAlpha(0.02f), 1e-6f);
        assertEquals(0.04f, TransparentOverlayHelper.attenuateQuadAlpha(0.04f), 1e-6f);
    }

    @Test
    void typicalOverlayAlphaIsAttenuatedButVisible() {
        assertEquals(0.075f, TransparentOverlayHelper.attenuateQuadAlpha(0.25f), 1e-6f);
        assertEquals(0.105f, TransparentOverlayHelper.attenuateQuadAlpha(0.35f), 1e-6f);
        float faintResult = TransparentOverlayHelper.attenuateQuadAlpha(0.10f);
        assertTrue(faintResult >= 0.04f && faintResult < 0.10f);
    }

    @Test
    void highAlphaIsCappedForSeeThroughReadability() {
        assertEquals(0.12f, TransparentOverlayHelper.attenuateQuadAlpha(0.50f), 1e-6f);
        assertEquals(0.12f, TransparentOverlayHelper.attenuateQuadAlpha(1.00f), 1e-6f);
    }
}
