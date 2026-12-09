package dev.vitruvius.heavymatica.ui;

import dev.vitruvius.heavymatica.ui.ProxySync.Visibility;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ProxySyncVisibilityTest {
    @Test
    void agreementNeedsNothing() {
        assertEquals(Visibility.KEEP, ProxySync.settle(true, true, null, null));
        assertEquals(Visibility.KEEP, ProxySync.settle(false, false, true, true));
    }

    @Test
    void shownInTheHeavymaticaWindowReachesTheEditor() {
        // both were hidden at the last sync; the placement was switched to Shown while the editor was closed
        assertEquals(Visibility.PLACEMENT_TO_NODE, ProxySync.settle(false, true, false, false));
    }

    @Test
    void hiddenInTheEditorReachesThePlacement() {
        assertEquals(Visibility.NODE_TO_PLACEMENT, ProxySync.settle(false, true, true, true));
    }

    @Test
    void theEditorWinsATieAndUnknownHistory() {
        assertEquals(Visibility.NODE_TO_PLACEMENT, ProxySync.settle(true, false, false, true));
        // objects saved before the "shown" stamp existed: the editor's state wins, as before
        assertEquals(Visibility.NODE_TO_PLACEMENT, ProxySync.settle(false, true, null, null));
    }

    @Test
    void aHiddenFolderDoesNotFlipThePlacementBack() {
        // the placement was shown on purpose earlier; the object stays hidden by a folder: leave both alone
        assertEquals(Visibility.KEEP, ProxySync.settle(false, true, false, true));
    }
}
