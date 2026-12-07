package dev.vitruvius.schematic;

import net.minecraft.nbt.CompoundTag;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A named sub-region within a {@link Schematic}, normalized to a non-negative size and a
 * schematic-relative minimum corner {@code (posX, posY, posZ)}.
 */
public final class SchematicRegion {
    private final String name;
    private final int posX;
    private final int posY;
    private final int posZ;
    private final BlockPaletteGrid blocks;
    private final List<CompoundTag> blockEntities;
    private final List<CompoundTag> entities;

    public SchematicRegion(
            String name,
            int posX,
            int posY,
            int posZ,
            BlockPaletteGrid blocks,
            List<CompoundTag> blockEntities,
            List<CompoundTag> entities) {
        this.name = name == null ? "region" : name;
        this.posX = posX;
        this.posY = posY;
        this.posZ = posZ;
        this.blocks = blocks;
        if (blockEntities == null || blockEntities.isEmpty()) {
            this.blockEntities = List.of();
        } else {
            List<CompoundTag> copy = new ArrayList<>(blockEntities.size());
            for (CompoundTag t : blockEntities) if (t != null) copy.add(t.copy());
            this.blockEntities = Collections.unmodifiableList(copy);
        }
        if (entities == null || entities.isEmpty()) {
            this.entities = List.of();
        } else {
            List<CompoundTag> copy = new ArrayList<>(entities.size());
            for (CompoundTag t : entities) if (t != null) copy.add(t.copy());
            this.entities = Collections.unmodifiableList(copy);
        }
    }

    public String name() { return name; }
    public int posX() { return posX; }
    public int posY() { return posY; }
    public int posZ() { return posZ; }
    public int sizeX() { return blocks.sizeX(); }
    public int sizeY() { return blocks.sizeY(); }
    public int sizeZ() { return blocks.sizeZ(); }
    public BlockPaletteGrid blocks() { return blocks; }
    public List<CompoundTag> blockEntities() { return blockEntities; }
    public List<CompoundTag> entities() { return entities; }

    public String blockAt(int localX, int localY, int localZ) {
        return blocks.get(localX, localY, localZ);
    }
}
