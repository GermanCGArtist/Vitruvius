package dev.vitruvius.editor.view;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class BlockCatalogTest {
    private static List<BlockCatalog.Entry> sample() {
        return List.of(
                new BlockCatalog.Entry("minecraft:oak_stairs", "Oak Stairs",
                        "minecraft:oak_stairs oak stairs #minecraft:stairs #stairs #minecraft:wooden_stairs #wooden_stairs",
                        BlockCatalog.Category.BUILDING, Set.of("minecraft:stairs", "minecraft:wooden_stairs")),
                new BlockCatalog.Entry("minecraft:oak_log", "Oak Log",
                        "minecraft:oak_log oak log #minecraft:logs #logs #minecraft:oak_logs #oak_logs",
                        BlockCatalog.Category.WOOD, Set.of("minecraft:logs", "minecraft:oak_logs")),
                new BlockCatalog.Entry("minecraft:stone_bricks", "Stone Bricks",
                        "minecraft:stone_bricks stone bricks #minecraft:stone_bricks #stone_bricks",
                        BlockCatalog.Category.BUILDING, Set.of("minecraft:stone_bricks")),
                new BlockCatalog.Entry("minecraft:deepslate_brick_stairs", "Deepslate Brick Stairs",
                        "minecraft:deepslate_brick_stairs deepslate brick stairs #minecraft:stairs #stairs",
                        BlockCatalog.Category.BUILDING, Set.of("minecraft:stairs")),
                new BlockCatalog.Entry("minecraft:tinted_glass", "Tinted Glass",
                        "minecraft:tinted_glass tinted glass",
                        BlockCatalog.Category.GLASS, Set.of())
        );
    }

    @Test void filtersByTagWildcardAndCategory() {
        var list = sample();
        assertEquals(2, BlockCatalog.filter(list, "#stairs", BlockCatalog.Category.ALL).size());
        assertEquals(1, BlockCatalog.filter(list, "#logs", BlockCatalog.Category.ALL).size());
        assertEquals(2, BlockCatalog.filter(list, "*_stairs", BlockCatalog.Category.ALL).size());
        assertEquals(1, BlockCatalog.filter(list, "oak_*", BlockCatalog.Category.WOOD).size());
        assertEquals(1, BlockCatalog.filter(list, "minecraft:deepslate_*", BlockCatalog.Category.ALL).size());
        assertEquals(1, BlockCatalog.filter(list, "#stairs deepslate", BlockCatalog.Category.ALL).size());
        assertEquals(1, BlockCatalog.filter(list, "", BlockCatalog.Category.GLASS).size());
        assertTrue(BlockCatalog.matchesWildcard("stone_bricks", "*_bricks"));
        assertTrue(BlockCatalog.matchesWildcard("oak_log", "o?k_log"));
        assertFalse(BlockCatalog.matchesWildcard("oak_log", "*_planks"));
    }

    @Test void prefsRoundTripFavoritesAndRecents() {
        BlockCatalog.loadPrefs("minecraft:oak_log,stone_bricks|minecraft:tinted_glass,minecraft:oak_stairs");
        assertTrue(BlockCatalog.isFavorite("oak_log"));
        assertTrue(BlockCatalog.isFavorite("minecraft:stone_bricks[axis=y]"));
        assertFalse(BlockCatalog.isFavorite("minecraft:tinted_glass"));
        BlockCatalog.recordRecent("minecraft:deepslate_brick_stairs[facing=east]");
        assertEquals("minecraft:deepslate_brick_stairs", BlockCatalog.recents().getFirst());
        BlockCatalog.toggleFavorite("minecraft:oak_log");
        assertFalse(BlockCatalog.isFavorite("minecraft:oak_log"));
        String saved = BlockCatalog.serializePrefs();
        assertTrue(saved.contains("minecraft:stone_bricks"));
        assertTrue(saved.contains("minecraft:deepslate_brick_stairs"));
    }
}
