package dev.vitruvius.schematic;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Reads Sponge Schematic {@code .schem} files (versions 2 and 3) and writes version 2 {@code .schem}.
 */
public final class SpongeSchemCodec {
    private static final int FALLBACK_DATA_VERSION = 4325;

    private SpongeSchemCodec() {}

    public static Schematic read(Path path) throws IOException {
        String baseName = stripExtension(path.getFileName().toString());
        try (InputStream in = Files.newInputStream(path)) {
            return read(in, baseName);
        }
    }

    public static Schematic read(InputStream in, String fallbackName) throws IOException {
        CompoundTag root = NbtIo.readCompressed(in, NbtAccounter.unlimitedHeap());
        return fromNbt(root, fallbackName);
    }

    public static Schematic fromNbt(CompoundTag root, String fallbackName) throws IOException {
        CompoundTag schem = root.getCompound("Schematic").orElse(root);
        int version = schem.getIntOr("Version", 2);
        if (version != 2 && version != 3) {
            throw new IOException("Unsupported Sponge .schem version: " + version);
        }

        int width = schem.getShortOr("Width", (short) 0) & 0xFFFF;
        int height = schem.getShortOr("Height", (short) 0) & 0xFFFF;
        int length = schem.getShortOr("Length", (short) 0) & 0xFFFF;

        CompoundTag paletteTag;
        byte[] blockData;
        ListTag blockEntitiesTag;

        if (version == 3) {
            CompoundTag blocks = schem.getCompoundOrEmpty("Blocks");
            paletteTag = blocks.getCompoundOrEmpty("Palette");
            blockData = blocks.getByteArray("Data").orElse(new byte[0]);
            blockEntitiesTag = blocks.getListOrEmpty("BlockEntities");
        } else {
            paletteTag = schem.getCompoundOrEmpty("Palette");
            blockData = schem.getByteArray("BlockData").orElse(new byte[0]);
            blockEntitiesTag = schem.getListOrEmpty("BlockEntities");
        }

        Map<Integer, String> idToState = new HashMap<>();
        for (String stateStr : paletteTag.keySet()) {
            int id = paletteTag.getIntOr(stateStr, -1);
            if (id >= 0) idToState.put(id, stateStr);
        }

        BlockPaletteGrid.Builder builder = BlockPaletteGrid.builder(width, height, length);
        int idx = 0;
        int total = width * height * length;
        int bytePos = 0;
        while (bytePos < blockData.length && idx < total) {
            int value = 0;
            int shift = 0;
            while (bytePos < blockData.length) {
                byte b = blockData[bytePos++];
                value |= (b & 0x7F) << shift;
                if ((b & 0x80) == 0) break;
                shift += 7;
                if (shift > 28) throw new IOException("Malformed varint in .schem BlockData");
            }
            String state = idToState.getOrDefault(value, BlockPaletteGrid.AIR);
            if (!BlockPaletteGrid.isAir(state)) {
                int y = idx / (width * length);
                int rem = idx % (width * length);
                int z = rem / width;
                int x = rem % width;
                builder.set(x, y, z, state);
            }
            idx++;
        }

        List<CompoundTag> blockEntities = new ArrayList<>();
        for (int i = 0; i < blockEntitiesTag.size(); i++) {
            CompoundTag raw = blockEntitiesTag.getCompoundOrEmpty(i);
            CompoundTag norm = new CompoundTag();
            if (raw.contains("Data")) {
                CompoundTag data = raw.getCompoundOrEmpty("Data");
                for (String k : data.keySet()) norm.put(k, data.get(k).copy());
            } else {
                for (String k : raw.keySet()) {
                    if (!"Pos".equals(k) && !"Id".equals(k)) {
                        norm.put(k, raw.get(k).copy());
                    }
                }
            }
            int[] pos = raw.getIntArray("Pos").orElse(new int[0]);
            if (pos.length >= 3) {
                norm.putInt("x", pos[0]);
                norm.putInt("y", pos[1]);
                norm.putInt("z", pos[2]);
            }
            String id = raw.getStringOr("Id", "");
            if (!id.isEmpty()) norm.putString("id", id);
            blockEntities.add(norm);
        }

        CompoundTag meta = schem.getCompoundOrEmpty("Metadata");
        String name = meta.getStringOr("Name", fallbackName == null || fallbackName.isEmpty() ? "Unnamed" : fallbackName);
        String author = meta.getStringOr("Author", "");

        return Schematic.singleRegion(name, author, builder.build(), blockEntities, List.of());
    }

    public static void write(Schematic schematic, Path path) throws IOException {
        Path parent = path.getParent();
        if (parent != null) Files.createDirectories(parent);
        try (OutputStream out = Files.newOutputStream(path)) {
            write(schematic, out);
        }
    }

    public static void write(Schematic schematic, OutputStream out) throws IOException {
        NbtIo.writeCompressed(toNbtV2(schematic), out);
    }

    public static CompoundTag toNbtV2(Schematic schematic) {
        int width = schematic.sizeX();
        int height = schematic.sizeY();
        int length = schematic.sizeZ();

        Map<String, Integer> palette = new LinkedHashMap<>();
        palette.put(BlockPaletteGrid.AIR, 0);
        ByteArrayOutputStream dataOut = new ByteArrayOutputStream(width * height * length);

        for (int y = 0; y < height; y++) {
            for (int z = 0; z < length; z++) {
                for (int x = 0; x < width; x++) {
                    String state = schematic.blockAt(x, y, z);
                    if (state == null || state.isEmpty()) state = BlockPaletteGrid.AIR;
                    Integer id = palette.get(state);
                    if (id == null) {
                        id = palette.size();
                        palette.put(state, id);
                    }
                    writeVarInt(dataOut, id);
                }
            }
        }

        CompoundTag paletteTag = new CompoundTag();
        for (Map.Entry<String, Integer> e : palette.entrySet()) {
            paletteTag.putInt(e.getKey(), e.getValue());
        }

        ListTag beList = new ListTag();
        for (SchematicRegion region : schematic.regions().values()) {
            for (CompoundTag be : region.blockEntities()) {
                CompoundTag entry = new CompoundTag();
                for (String k : be.keySet()) {
                    if (!"x".equals(k) && !"y".equals(k) && !"z".equals(k) && !"id".equals(k)) {
                        entry.put(k, be.get(k).copy());
                    }
                }
                int bx = be.getIntOr("x", 0) + region.posX();
                int by = be.getIntOr("y", 0) + region.posY();
                int bz = be.getIntOr("z", 0) + region.posZ();
                entry.putIntArray("Pos", new int[]{bx, by, bz});
                String id = be.getStringOr("id", "");
                if (!id.isEmpty()) entry.putString("Id", id);
                beList.add(entry);
            }
        }

        CompoundTag root = new CompoundTag();
        root.putInt("Version", 2);
        root.putInt("DataVersion", FALLBACK_DATA_VERSION);
        root.putShort("Width", (short) width);
        root.putShort("Height", (short) height);
        root.putShort("Length", (short) length);
        root.putInt("PaletteMax", palette.size());
        root.put("Palette", paletteTag);
        root.putByteArray("BlockData", dataOut.toByteArray());
        if (!beList.isEmpty()) root.put("BlockEntities", beList);

        CompoundTag meta = new CompoundTag();
        meta.putString("Name", schematic.name());
        if (!schematic.author().isEmpty()) meta.putString("Author", schematic.author());
        root.put("Metadata", meta);
        return root;
    }

    private static void writeVarInt(ByteArrayOutputStream out, int value) {
        int v = value;
        while ((v & ~0x7F) != 0) {
            out.write((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out.write(v);
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
