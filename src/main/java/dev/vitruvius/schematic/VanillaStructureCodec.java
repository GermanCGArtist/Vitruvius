package dev.vitruvius.schematic;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads Vanilla Structure {@code .nbt} files ({@code size}, {@code palette}, {@code blocks}, {@code entities}).
 */
public final class VanillaStructureCodec {
    private VanillaStructureCodec() {}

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

    public static Schematic fromNbt(CompoundTag root, String fallbackName) {
        ListTag sizeTag = root.getListOrEmpty("size");
        int sx = sizeTag.size() >= 1 ? sizeTag.getIntOr(0, 0) : 0;
        int sy = sizeTag.size() >= 2 ? sizeTag.getIntOr(1, 0) : 0;
        int sz = sizeTag.size() >= 3 ? sizeTag.getIntOr(2, 0) : 0;

        ListTag paletteTag = root.getListOrEmpty("palette");
        List<String> palette = new ArrayList<>(paletteTag.size());
        for (int i = 0; i < paletteTag.size(); i++) {
            palette.add(BlockPaletteGrid.toCanonicalString(paletteTag.getCompoundOrEmpty(i)));
        }

        BlockPaletteGrid.Builder builder = BlockPaletteGrid.builder(Math.max(0, sx), Math.max(0, sy), Math.max(0, sz));
        List<CompoundTag> blockEntities = new ArrayList<>();

        ListTag blocksTag = root.getListOrEmpty("blocks");
        for (int i = 0; i < blocksTag.size(); i++) {
            CompoundTag b = blocksTag.getCompoundOrEmpty(i);
            ListTag pos = b.getListOrEmpty("pos");
            if (pos.size() < 3) continue;
            int x = pos.getIntOr(0, 0);
            int y = pos.getIntOr(1, 0);
            int z = pos.getIntOr(2, 0);
            int stateIdx = b.getIntOr("state", -1);
            if (stateIdx >= 0 && stateIdx < palette.size()) {
                String state = palette.get(stateIdx);
                if (!BlockPaletteGrid.isAir(state)) {
                    builder.set(x, y, z, state);
                }
            }
            b.getCompound("nbt").ifPresent(nbt -> {
                CompoundTag copy = nbt.copy();
                copy.putInt("x", x);
                copy.putInt("y", y);
                copy.putInt("z", z);
                blockEntities.add(copy);
            });
        }

        List<CompoundTag> entities = new ArrayList<>();
        ListTag entitiesTag = root.getListOrEmpty("entities");
        for (int i = 0; i < entitiesTag.size(); i++) {
            CompoundTag e = entitiesTag.getCompoundOrEmpty(i);
            e.getCompound("nbt").ifPresent(nbt -> entities.add(nbt.copy()));
        }

        String name = (fallbackName == null || fallbackName.isEmpty()) ? "Structure" : fallbackName;
        String author = root.getStringOr("author", "");
        return Schematic.singleRegion(name, author, builder.build(), blockEntities, entities);
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
