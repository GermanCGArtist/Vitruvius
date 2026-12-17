package dev.vitruvius.schematic;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Reads and writes Litematica {@code .litematic} files (versions 5, 6, and 7) using pure NBT.
 */
public final class LitematicCodec {
    private static final int WRITE_VERSION = 7;
    private static final int WRITE_SUB_VERSION = 1;
    private static final int FALLBACK_DATA_VERSION = 4325;

    private LitematicCodec() {}

    public static Schematic read(Path path) throws IOException {
        try (InputStream in = Files.newInputStream(path)) {
            return read(in);
        }
    }

    public static Schematic read(InputStream in) throws IOException {
        CompoundTag root = NbtIo.readCompressed(in, NbtAccounter.unlimitedHeap());
        return fromNbt(root);
    }

    public static Schematic fromNbt(CompoundTag root) throws IOException {
        int version = root.getIntOr("Version", 0);
        if (version != 5 && version != 6 && version != 7) {
            throw new IOException("Unsupported .litematic version: " + version);
        }

        CompoundTag meta = root.getCompoundOrEmpty("Metadata");
        String name = meta.getStringOr("Name", "Unnamed");
        String author = meta.getStringOr("Author", "");
        String description = meta.getStringOr("Description", "");
        long timeCreated = meta.getLongOr("TimeCreated", 0L);
        long timeModified = meta.getLongOr("TimeModified", 0L);

        CompoundTag regionsTag = root.getCompoundOrEmpty("Regions");
        if (regionsTag.isEmpty()) {
            return new Schematic(name, author, description, timeCreated, timeModified, 0, 0, 0, Map.of());
        }

        record RawRegion(
                String name,
                int minX, int minY, int minZ,
                BlockPaletteGrid grid,
                List<CompoundTag> blockEntities,
                List<CompoundTag> entities) {}

        List<RawRegion> rawRegions = new ArrayList<>();
        int globalMinX = Integer.MAX_VALUE;
        int globalMinY = Integer.MAX_VALUE;
        int globalMinZ = Integer.MAX_VALUE;

        for (String regionName : regionsTag.keySet()) {
            CompoundTag r = regionsTag.getCompoundOrEmpty(regionName);
            CompoundTag pos = r.getCompoundOrEmpty("Position");
            CompoundTag size = r.getCompoundOrEmpty("Size");

            int px = pos.getIntOr("x", 0);
            int py = pos.getIntOr("y", 0);
            int pz = pos.getIntOr("z", 0);
            int sx = size.getIntOr("x", 0);
            int sy = size.getIntOr("y", 0);
            int sz = size.getIntOr("z", 0);

            int absX = Math.abs(sx);
            int absY = Math.abs(sy);
            int absZ = Math.abs(sz);

            int minX = sx < 0 ? px + sx + 1 : px;
            int minY = sy < 0 ? py + sy + 1 : py;
            int minZ = sz < 0 ? pz + sz + 1 : pz;

            globalMinX = Math.min(globalMinX, minX);
            globalMinY = Math.min(globalMinY, minY);
            globalMinZ = Math.min(globalMinZ, minZ);

            ListTag paletteList = r.getListOrEmpty("BlockStatePalette");
            List<String> palette = new ArrayList<>(Math.max(1, paletteList.size()));
            for (int i = 0; i < paletteList.size(); i++) {
                palette.add(BlockPaletteGrid.toCanonicalString(paletteList.getCompoundOrEmpty(i)));
            }
            if (palette.isEmpty()) {
                palette.add(BlockPaletteGrid.AIR);
            }

            int bits = BlockPaletteGrid.bitsForPaletteSize(palette.size());
            long[] packed = r.getLongArray("BlockStates").orElse(new long[0]);
            BlockPaletteGrid grid = new BlockPaletteGrid(absX, absY, absZ, palette, bits, packed);

            List<CompoundTag> blockEntities = readTagList(r.getListOrEmpty("TileEntities"));
            List<CompoundTag> entities = readTagList(r.getListOrEmpty("Entities"));

            rawRegions.add(new RawRegion(regionName, minX, minY, minZ, grid, blockEntities, entities));
        }

        if (globalMinX == Integer.MAX_VALUE) {
            globalMinX = 0;
            globalMinY = 0;
            globalMinZ = 0;
        }

        Map<String, SchematicRegion> regions = new LinkedHashMap<>();
        int maxX = 0;
        int maxY = 0;
        int maxZ = 0;
        for (RawRegion rr : rawRegions) {
            int ox = rr.minX - globalMinX;
            int oy = rr.minY - globalMinY;
            int oz = rr.minZ - globalMinZ;
            SchematicRegion region = new SchematicRegion(rr.name, ox, oy, oz, rr.grid, rr.blockEntities, rr.entities);
            regions.put(rr.name, region);
            maxX = Math.max(maxX, ox + rr.grid.sizeX());
            maxY = Math.max(maxY, oy + rr.grid.sizeY());
            maxZ = Math.max(maxZ, oz + rr.grid.sizeZ());
        }

        return new Schematic(name, author, description, timeCreated, timeModified, maxX, maxY, maxZ, regions, globalMinX, globalMinY, globalMinZ);
    }

    public static void write(Schematic schematic, Path path) throws IOException {
        Path parent = path.getParent();
        if (parent != null) Files.createDirectories(parent);
        try (OutputStream out = Files.newOutputStream(path)) {
            write(schematic, out);
        }
    }

    public static void write(Schematic schematic, OutputStream out) throws IOException {
        NbtIo.writeCompressed(toNbt(schematic), out);
    }

    public static CompoundTag toNbt(Schematic schematic) {
        CompoundTag root = new CompoundTag();
        root.putInt("Version", WRITE_VERSION);
        root.putInt("SubVersion", WRITE_SUB_VERSION);
        root.putInt("MinecraftDataVersion", FALLBACK_DATA_VERSION);

        CompoundTag meta = new CompoundTag();
        meta.putString("Name", schematic.name());
        meta.putString("Author", schematic.author());
        meta.putString("Description", schematic.description());
        meta.putInt("RegionCount", schematic.regions().size());
        meta.putLong("TimeCreated", schematic.timeCreated());
        meta.putLong("TimeModified", schematic.timeModified());
        meta.putInt("TotalBlocks", schematic.totalBlocks());
        meta.putLong("TotalVolume", schematic.totalVolume());

        CompoundTag enclosing = new CompoundTag();
        enclosing.putInt("x", schematic.sizeX());
        enclosing.putInt("y", schematic.sizeY());
        enclosing.putInt("z", schematic.sizeZ());
        meta.put("EnclosingSize", enclosing);
        root.put("Metadata", meta);

        CompoundTag regionsTag = new CompoundTag();
        for (SchematicRegion region : schematic.regions().values()) {
            CompoundTag r = new CompoundTag();
            CompoundTag pos = new CompoundTag();
            pos.putInt("x", region.posX() + schematic.originX());
            pos.putInt("y", region.posY() + schematic.originY());
            pos.putInt("z", region.posZ() + schematic.originZ());
            r.put("Position", pos);

            CompoundTag size = new CompoundTag();
            size.putInt("x", region.sizeX());
            size.putInt("y", region.sizeY());
            size.putInt("z", region.sizeZ());
            r.put("Size", size);

            ListTag paletteList = new ListTag();
            for (String state : region.blocks().palette()) {
                paletteList.add(BlockPaletteGrid.toNbtTag(state));
            }
            r.put("BlockStatePalette", paletteList);
            r.putLongArray("BlockStates", region.blocks().packedDataCopy());

            ListTag tileEntities = new ListTag();
            for (CompoundTag be : region.blockEntities()) {
                tileEntities.add(be.copy());
            }
            r.put("TileEntities", tileEntities);

            ListTag entities = new ListTag();
            for (CompoundTag e : region.entities()) {
                entities.add(e.copy());
            }
            r.put("Entities", entities);
            r.put("PendingBlockTicks", new ListTag());
            r.put("PendingFluidTicks", new ListTag());

            regionsTag.put(region.name(), r);
        }
        root.put("Regions", regionsTag);
        return root;
    }

    private static List<CompoundTag> readTagList(ListTag list) {
        if (list == null || list.isEmpty()) return List.of();
        List<CompoundTag> out = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            list.getCompound(i).ifPresent(t -> out.add(t.copy()));
        }
        return out;
    }
}
