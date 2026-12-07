package dev.vitruvius.dh;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java 3D greedy mesher for {@code 16x16x16} sections.
 * Merges adjacent voxels with identical ARGB colors into axis-aligned cuboids
 * for Distant Horizons LOD rendering.
 */
public final class DhGreedyMesher {
    public static final int SECTION_SIZE = 16;
    public static final int SECTION_VOLUME = SECTION_SIZE * SECTION_SIZE * SECTION_SIZE;

    private DhGreedyMesher() {}

    /**
     * Merged axis-aligned box in world coordinates with exclusive upper bounds {@code [min, max)}.
     */
    public record Box(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, int argb) {
        public int volume() {
            return (maxX - minX) * (maxY - minY) * (maxZ - minZ);
        }
    }

    /** Indexing helper: {@code (y << 8) | (z << 4) | x}. */
    public static int index(int x, int y, int z) {
        return (y << 8) | (z << 4) | x;
    }

    /**
     * Greedy-meshes a {@code 16x16x16} section of ARGB colors into merged cuboids.
     *
     * @param baseX world X of local {@code (0, 0, 0)}
     * @param baseY world Y of local {@code (0, 0, 0)}
     * @param baseZ world Z of local {@code (0, 0, 0)}
     * @param argbGrid length-4096 array indexed via {@link #index(int, int, int)}; {@code 0} means air/skipped
     */
    public static List<Box> mesh(int baseX, int baseY, int baseZ, int[] argbGrid) {
        if (argbGrid == null || argbGrid.length != SECTION_VOLUME) {
            throw new IllegalArgumentException("argbGrid must have length " + SECTION_VOLUME);
        }
        boolean[] visited = new boolean[SECTION_VOLUME];
        List<Box> out = new ArrayList<>();

        for (int y = 0; y < SECTION_SIZE; y++) {
            for (int z = 0; z < SECTION_SIZE; z++) {
                for (int x = 0; x < SECTION_SIZE; x++) {
                    int startIdx = index(x, y, z);
                    if (visited[startIdx]) continue;
                    int color = argbGrid[startIdx];
                    if (color == 0) continue;

                    // 1. Expand along +X
                    int w = 1;
                    while (x + w < SECTION_SIZE) {
                        int idx = index(x + w, y, z);
                        if (visited[idx] || argbGrid[idx] != color) break;
                        w++;
                    }

                    // 2. Expand along +Z
                    int d = 1;
                    expandZ:
                    while (z + d < SECTION_SIZE) {
                        for (int dx = 0; dx < w; dx++) {
                            int idx = index(x + dx, y, z + d);
                            if (visited[idx] || argbGrid[idx] != color) break expandZ;
                        }
                        d++;
                    }

                    // 3. Expand along +Y
                    int h = 1;
                    expandY:
                    while (y + h < SECTION_SIZE) {
                        for (int dz = 0; dz < d; dz++) {
                            for (int dx = 0; dx < w; dx++) {
                                int idx = index(x + dx, y + h, z + dz);
                                if (visited[idx] || argbGrid[idx] != color) break expandY;
                            }
                        }
                        h++;
                    }

                    // 4. Mark visited
                    for (int dy = 0; dy < h; dy++) {
                        for (int dz = 0; dz < d; dz++) {
                            for (int dx = 0; dx < w; dx++) {
                                visited[index(x + dx, y + dy, z + dz)] = true;
                            }
                        }
                    }

                    out.add(new Box(
                            baseX + x, baseY + y, baseZ + z,
                            baseX + x + w, baseY + y + h, baseZ + z + d,
                            color
                    ));
                }
            }
        }
        return out;
    }
}
