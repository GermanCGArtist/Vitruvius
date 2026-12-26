package dev.vitruvius.render;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class GhostPreviewCacheKeyTest {
    @Test
    void mixedSectionKeyIsOrderIndependentAndCollisionFree() {
        UUID a = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID b = UUID.fromString("00000000-0000-0000-0000-000000000002");
        UUID c = UUID.fromString("00000000-0000-0000-0000-000000000003");

        Set<UUID> ab = new LinkedHashSet<>();
        ab.add(a);
        ab.add(b);
        Set<UUID> ba = new LinkedHashSet<>();
        ba.add(b);
        ba.add(a);

        assertEquals(
                GhostPreviewCache.mixedSectionKey(7L, 1, 2, 3, ab),
                GhostPreviewCache.mixedSectionKey(7L, 1, 2, 3, ba)
        );
        assertNotEquals(
                GhostPreviewCache.mixedSectionKey(7L, 1, 2, 3, ab),
                GhostPreviewCache.mixedSectionKey(7L, 1, 2, 3, Set.of(a, c))
        );
        assertNotEquals(
                GhostPreviewCache.mixedSectionKey(7L, 1, 2, 3, ab),
                GhostPreviewCache.mixedSectionKey(8L, 1, 2, 3, ab)
        );
    }
}
