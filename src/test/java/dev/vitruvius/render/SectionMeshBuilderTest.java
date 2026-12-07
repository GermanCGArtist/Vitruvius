package dev.vitruvius.render;

import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SectionMeshBuilderTest {

    private static boolean[] dirs(Direction... active) {
        boolean[] flags = new boolean[Direction.values().length];
        for (Direction d : active) {
            flags[d.ordinal()] = true;
        }
        return flags;
    }

    @Test
    void torchOnSolidFloorSurroundedByAirKeepsAllFiveNonBottomFaces() {
        boolean[] blockedBySameFull = new boolean[6];
        boolean[] blockedBySolidWorld = dirs(Direction.DOWN);

        int mask = SectionMeshBuilder.computeSubBoxFaceMask(
                0.375, 0.0, 0.375,
                0.625, 0.625, 0.625,
                blockedBySameFull,
                blockedBySolidWorld
        );

        int expected = (1 << Direction.UP.ordinal())
                | (1 << Direction.NORTH.ordinal())
                | (1 << Direction.SOUTH.ordinal())
                | (1 << Direction.WEST.ordinal())
                | (1 << Direction.EAST.ordinal());
        assertEquals(expected, mask);
    }

    @Test
    void nonFlushSideFaceIsNeverCulledByAdjacentSolidWall() {
        boolean[] blockedBySameFull = dirs(Direction.WEST, Direction.EAST);
        boolean[] blockedBySolidWorld = dirs(Direction.NORTH, Direction.SOUTH, Direction.UP);

        // Torch is inset from X and Z block boundaries and stops at Y=0.625; none of those faces are flush
        int mask = SectionMeshBuilder.computeSubBoxFaceMask(
                0.375, 0.0, 0.375,
                0.625, 0.625, 0.625,
                blockedBySameFull,
                blockedBySolidWorld
        );

        int expected = 0b111111; // all 6 faces preserved
        assertEquals(expected, mask);
    }

    @Test
    void bottomSlabFlushWestIsCulledButHalfTopFaceIsPreserved() {
        boolean[] blockedBySameFull = new boolean[6];
        boolean[] blockedBySolidWorld = dirs(Direction.DOWN, Direction.WEST, Direction.UP);

        int mask = SectionMeshBuilder.computeSubBoxFaceMask(
                0.0, 0.0, 0.0,
                1.0, 0.5, 1.0,
                blockedBySameFull,
                blockedBySolidWorld
        );

        int expected = (1 << Direction.UP.ordinal())
                | (1 << Direction.NORTH.ordinal())
                | (1 << Direction.SOUTH.ordinal())
                | (1 << Direction.EAST.ordinal());
        assertEquals(expected, mask);
    }

    @Test
    void fullCubeCullsSameFullDiffAndSolidWorldFaces() {
        boolean[] blockedBySameFull = dirs(Direction.EAST);
        boolean[] blockedBySolidWorld = dirs(Direction.DOWN);

        int mask = SectionMeshBuilder.computeFullBoxFaceMask(blockedBySameFull, blockedBySolidWorld);

        int expected = (1 << Direction.UP.ordinal())
                | (1 << Direction.NORTH.ordinal())
                | (1 << Direction.SOUTH.ordinal())
                | (1 << Direction.WEST.ordinal());
        assertEquals(expected, mask);
    }
}
