package dev.vitruvius.editor.workbench;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ViewScaleTest {
    @Test void resizingAcrossAspectRatiosIsReversible() {
        double smaller = ViewScale.resize(20, 800, 600, 300, 600);
        assertEquals(10, smaller);
        assertEquals(20, ViewScale.resize(smaller, 300, 600, 800, 600));
    }

    @Test void wheelRespectsDirectionAfterFit() {
        assertEquals(.11, ViewScale.zoom(.1, 1), 1e-9);
        assertEquals(.1, ViewScale.zoom(.11, -1), 1e-9);
        assertEquals(500, ViewScale.zoom(500, 1));
        assertEquals(400, ViewScale.zoom(390, 1));
    }
}
