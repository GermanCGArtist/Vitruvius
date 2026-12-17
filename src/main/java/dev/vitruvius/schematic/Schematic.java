package dev.vitruvius.schematic;

import net.minecraft.nbt.CompoundTag;

import java.util.*;

/**
 * Immutable, pure-Java representation of a loaded or generated schematic (from {@code .litematic},
 * {@code .schem}, {@code .nbt}, or procedural assembly evaluation).
 */
public final class Schematic {
    private final String name;
    private final String author;
    private final String description;
    private final long timeCreated;
    private final long timeModified;
    private final int sizeX;
    private final int sizeY;
    private final int sizeZ;
    private final Map<String, SchematicRegion> regions;
    private final int totalBlocks;
    // Offset removed when normalizing file regions for the scene renderer.
    private final int originX, originY, originZ;
    public int originX() { return originX; }
    public int originY() { return originY; }
    public int originZ() { return originZ; }
    private final long totalVolume;

    public Schematic(
            String name,
            String author,
            String description,
            long timeCreated,
            long timeModified,
            int sizeX,
            int sizeY,
            int sizeZ,
            Map<String, SchematicRegion> regions) {
        this(name, author, description, timeCreated, timeModified, sizeX, sizeY, sizeZ, regions, 0, 0, 0);
    }

    public Schematic(String name, String author, String description, long timeCreated, long timeModified,
                     int sizeX, int sizeY, int sizeZ, Map<String, SchematicRegion> regions,
                     int originX, int originY, int originZ) {
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.name = (name == null || name.isEmpty()) ? "Unnamed" : name;
        this.author = author == null ? "" : author;
        this.description = description == null ? "" : description;
        this.timeCreated = timeCreated;
        this.timeModified = timeModified;
        this.regions = regions == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(regions));

        int maxX = Math.max(0, sizeX);
        int maxY = Math.max(0, sizeY);
        int maxZ = Math.max(0, sizeZ);
        int blocks = 0;
        long vol = 0;
        for (SchematicRegion r : this.regions.values()) {
            maxX = Math.max(maxX, r.posX() + r.sizeX());
            maxY = Math.max(maxY, r.posY() + r.sizeY());
            maxZ = Math.max(maxZ, r.posZ() + r.sizeZ());
            blocks += r.blocks().nonAirCount();
            vol += r.blocks().volume();
        }
        this.sizeX = maxX;
        this.sizeY = maxY;
        this.sizeZ = maxZ;
        this.totalBlocks = blocks;
        this.totalVolume = vol;
    }

    public String name() { return name; }
    public String author() { return author; }
    public String description() { return description; }
    public long timeCreated() { return timeCreated; }
    public long timeModified() { return timeModified; }
    public int sizeX() { return sizeX; }
    public int sizeY() { return sizeY; }
    public int sizeZ() { return sizeZ; }
    public Map<String, SchematicRegion> regions() { return regions; }
    public int totalBlocks() { return totalBlocks; }
    public long totalVolume() { return totalVolume; }

    public String blockAt(int x, int y, int z) {
        for (SchematicRegion r : regions.values()) {
            int lx = x - r.posX();
            int ly = y - r.posY();
            int lz = z - r.posZ();
            if (r.blocks().inBounds(lx, ly, lz)) {
                String state = r.blocks().get(lx, ly, lz);
                if (!BlockPaletteGrid.isAir(state)) return state;
            }
        }
        return BlockPaletteGrid.AIR;
    }

    public static Schematic singleRegion(String name, String author, BlockPaletteGrid grid) {
        return singleRegion(name, author, grid, List.of(), List.of());
    }

    public static Schematic singleRegion(
            String name,
            String author,
            BlockPaletteGrid grid,
            List<CompoundTag> blockEntities,
            List<CompoundTag> entities) {
        long now = System.currentTimeMillis();
        String regionName = (name == null || name.isEmpty()) ? "Main" : name;
        SchematicRegion region = new SchematicRegion(regionName, 0, 0, 0, grid, blockEntities, entities);
        return new Schematic(
                regionName,
                author == null ? "Vitruvius" : author,
                "",
                now,
                now,
                grid.sizeX(),
                grid.sizeY(),
                grid.sizeZ(),
                Map.of(regionName, region));
    }
}
