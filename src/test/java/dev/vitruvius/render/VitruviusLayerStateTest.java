package dev.vitruvius.render;

import dev.vitruvius.editor.ui.LayerView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class VitruviusLayerStateTest {

    @Test
    void defaultsAndPersistsRoundTrip(@TempDir Path tempDir) {
        Path file = tempDir.resolve("layers.properties");
        VitruviusLayerState state = new VitruviusLayerState(file);

        assertEquals(LayerView.all(), state.read());
        assertTrue(state.shows(0, 64, 0));
        assertTrue(state.shows(100, -50, 200));

        LayerView updated = new LayerView(LayerView.Mode.RANGE, 1, 64, 64, 64, 10, 20);
        AtomicInteger calls = new AtomicInteger();
        state.addListener(calls::incrementAndGet);

        state.write(updated);
        assertEquals(1, calls.get());
        assertEquals(updated, state.read());
        assertTrue(state.shows(0, 10, 0));
        assertTrue(state.shows(0, 20, 0));
        assertFalse(state.shows(0, 9, 0));
        assertFalse(state.shows(0, 21, 0));

        // Writing the exact same view is a no-op
        state.write(updated);
        assertEquals(1, calls.get());

        // Reloading from disk preserves state
        VitruviusLayerState reloaded = new VitruviusLayerState(file);
        assertEquals(updated, reloaded.read());
    }

    @Test
    void cycleModeAndStepLayer(@TempDir Path tempDir) {
        VitruviusLayerState state = new VitruviusLayerState(tempDir.resolve("layers.properties"));
        assertEquals(LayerView.Mode.ALL, state.read().mode());

        state.cycleMode();
        assertEquals(LayerView.Mode.SINGLE, state.read().mode());
        int base = state.read().single();
        assertTrue(state.shows(5, base, -3));
        assertFalse(state.shows(5, base + 1, -3));

        state.stepLayer(2);
        assertEquals(base + 2, state.read().single());
        assertTrue(state.shows(5, base + 2, -3));

        state.cycleMode();
        assertEquals(LayerView.Mode.RANGE, state.read().mode());
        state.cycleMode();
        assertEquals(LayerView.Mode.BELOW, state.read().mode());
        state.cycleMode();
        assertEquals(LayerView.Mode.ABOVE, state.read().mode());
        state.cycleMode();
        assertEquals(LayerView.Mode.ALL, state.read().mode());
    }
}
