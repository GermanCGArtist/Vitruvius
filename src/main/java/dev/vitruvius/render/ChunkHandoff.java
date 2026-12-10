package dev.vitruvius.render;

/** Shared horizontal cutoff for detailed schematic meshes and distant schematic LODs. */
public record ChunkHandoff(double cameraX, double cameraZ, double radius) {
    private static final double FADE_WIDTH = 32.0;

    public boolean drawsDetail(int chunkX, int chunkZ) {
        return distanceSquared(chunkX, chunkZ) <= radius * radius;
    }

    /** World-diff markers depend on real chunk data. Fade them out before the LOD takes over. */
    public float overlayOpacity(int chunkX, int chunkZ) {
        double fadeWidth = Math.min(FADE_WIDTH, radius / 2);
        double distanceSquared = distanceSquared(chunkX, chunkZ);
        if (distanceSquared >= radius * radius) return 0f;
        double fadeStart = radius - fadeWidth;
        if (distanceSquared <= fadeStart * fadeStart) return 1f;
        double t = (radius - Math.sqrt(distanceSquared)) / fadeWidth;
        return (float) (t * t * (3 - 2 * t));
    }

    private double distanceSquared(int chunkX, int chunkZ) {
        double dx = chunkX * 16.0 + 8.0 - cameraX;
        double dz = chunkZ * 16.0 + 8.0 - cameraZ;
        return dx * dx + dz * dz;
    }
}
