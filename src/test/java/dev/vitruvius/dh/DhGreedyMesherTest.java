package dev.vitruvius.dh;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DhGreedyMesherTest {

    @Test
    void mergesSolidCubeIntoSingleBox() {
        int[] grid = new int[DhGreedyMesher.SECTION_VOLUME];
        int stone = 0xFF7F7F7F;
        for (int y = 2; y < 6; y++) {
            for (int z = 1; z < 5; z++) {
                for (int x = 3; x < 9; x++) {
                    grid[DhGreedyMesher.index(x, y, z)] = stone;
                }
            }
        }

        List<DhGreedyMesher.Box> boxes = DhGreedyMesher.mesh(16, 64, -32, grid);
        assertEquals(1, boxes.size());
        DhGreedyMesher.Box box = boxes.get(0);
        assertEquals(new DhGreedyMesher.Box(16 + 3, 64 + 2, -32 + 1, 16 + 9, 64 + 6, -32 + 5, stone), box);
        assertEquals(6 * 4 * 4, box.volume());
    }

    @Test
    void separatesDifferentColorsAndPreservesTotalVolume() {
        int[] grid = new int[DhGreedyMesher.SECTION_VOLUME];
        int red = 0xFFFF0000;
        int blue = 0xFF0000FF;

        // 4x2x2 red slab
        for (int y = 0; y < 2; y++) {
            for (int z = 0; z < 2; z++) {
                for (int x = 0; x < 4; x++) {
                    grid[DhGreedyMesher.index(x, y, z)] = red;
                }
            }
        }
        // Adjacent 2x2x2 blue cube at x=[4..6)
        for (int y = 0; y < 2; y++) {
            for (int z = 0; z < 2; z++) {
                for (int x = 4; x < 6; x++) {
                    grid[DhGreedyMesher.index(x, y, z)] = blue;
                }
            }
        }

        List<DhGreedyMesher.Box> boxes = DhGreedyMesher.mesh(0, 0, 0, grid);
        assertEquals(2, boxes.size());
        assertEquals(16, boxes.stream().filter(b -> b.argb() == red).mapToInt(DhGreedyMesher.Box::volume).sum());
        assertEquals(8, boxes.stream().filter(b -> b.argb() == blue).mapToInt(DhGreedyMesher.Box::volume).sum());
    }

    @Test
    void emptyGridProducesNoBoxes() {
        int[] grid = new int[DhGreedyMesher.SECTION_VOLUME];
        assertTrue(DhGreedyMesher.mesh(0, 0, 0, grid).isEmpty());
    }
}
