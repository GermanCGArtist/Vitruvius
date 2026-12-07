package dev.vitruvius.schematic;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class SchematicCodecsTest {

    @Test
    void litematicRoundTrip(@TempDir Path tmp) throws IOException {
        BlockPaletteGrid.Builder b = BlockPaletteGrid.builder(4, 3, 4);
        b.set(0, 0, 0, "minecraft:stone");
        b.set(3, 2, 3, "minecraft:oak_stairs[facing=north,half=bottom,shape=straight,waterlogged=false]");
        b.set(1, 1, 2, "minecraft:chest[facing=east,type=single,waterlogged=false]");

        CompoundTag chestBe = new CompoundTag();
        chestBe.putString("id", "minecraft:chest");
        chestBe.putInt("x", 1);
        chestBe.putInt("y", 1);
        chestBe.putInt("z", 2);

        Schematic original = Schematic.singleRegion("TestBuild", "Tester", b.build(), List.of(chestBe), List.of());
        Path file = tmp.resolve("test.litematic");
        SchematicIo.writeLitematic(original, file);

        Schematic loaded = SchematicIo.read(file);
        assertEquals("TestBuild", loaded.name());
        assertEquals("Tester", loaded.author());
        assertEquals(4, loaded.sizeX());
        assertEquals(3, loaded.sizeY());
        assertEquals(4, loaded.sizeZ());
        assertEquals(3, loaded.totalBlocks());
        assertEquals("minecraft:stone", loaded.blockAt(0, 0, 0));
        assertEquals("minecraft:oak_stairs[facing=north,half=bottom,shape=straight,waterlogged=false]", loaded.blockAt(3, 2, 3));
        assertEquals("minecraft:chest[facing=east,type=single,waterlogged=false]", loaded.blockAt(1, 1, 2));
        assertEquals(BlockPaletteGrid.AIR, loaded.blockAt(2, 2, 2));
        assertEquals(1, loaded.regions().values().iterator().next().blockEntities().size());
    }

    @Test
    void litematicNegativeSizeNormalized() throws IOException {
        CompoundTag root = new CompoundTag();
        root.putInt("Version", 6);
        CompoundTag meta = new CompoundTag();
        meta.putString("Name", "NegSize");
        root.put("Metadata", meta);

        CompoundTag pos = new CompoundTag();
        pos.putInt("x", 2);
        pos.putInt("y", 0);
        pos.putInt("z", 0);
        CompoundTag size = new CompoundTag();
        size.putInt("x", -3);
        size.putInt("y", 1);
        size.putInt("z", 1);

        ListTag pal = new ListTag();
        pal.add(BlockPaletteGrid.toNbtTag("minecraft:air"));
        pal.add(BlockPaletteGrid.toNbtTag("minecraft:glass"));

        BlockPaletteGrid.Builder gridBuilder = BlockPaletteGrid.builder(3, 1, 1);
        gridBuilder.set(0, 0, 0, "minecraft:glass");
        BlockPaletteGrid built = gridBuilder.build();

        CompoundTag reg = new CompoundTag();
        reg.put("Position", pos);
        reg.put("Size", size);
        reg.put("BlockStatePalette", pal);
        reg.putLongArray("BlockStates", built.packedDataCopy());

        CompoundTag regions = new CompoundTag();
        regions.put("Main", reg);
        root.put("Regions", regions);

        Schematic sch = LitematicCodec.fromNbt(root);
        assertEquals(3, sch.sizeX());
        assertEquals(1, sch.sizeY());
        assertEquals(1, sch.sizeZ());
        assertEquals("minecraft:glass", sch.blockAt(0, 0, 0));
    }

    @Test
    void spongeSchemV2RoundTripAndV3Read(@TempDir Path tmp) throws IOException {
        BlockPaletteGrid.Builder b = BlockPaletteGrid.builder(3, 2, 2);
        b.set(0, 0, 0, "minecraft:granite");
        b.set(2, 1, 1, "minecraft:oak_log[axis=x]");
        Schematic original = Schematic.singleRegion("SpongeTest", "SpongeAuthor", b.build());

        Path schemFile = tmp.resolve("sponge.schem");
        SchematicIo.writeSpongeSchem(original, schemFile);
        Schematic v2Loaded = SchematicIo.read(schemFile);
        assertEquals("SpongeTest", v2Loaded.name());
        assertEquals(2, v2Loaded.totalBlocks());
        assertEquals("minecraft:granite", v2Loaded.blockAt(0, 0, 0));
        assertEquals("minecraft:oak_log[axis=x]", v2Loaded.blockAt(2, 1, 1));

        // Test Sponge v3 reading
        CompoundTag palette = new CompoundTag();
        palette.putInt("minecraft:air", 0);
        palette.putInt("minecraft:diamond_block", 1);
        CompoundTag blocks = new CompoundTag();
        blocks.put("Palette", palette);
        blocks.putByteArray("Data", new byte[]{1, 0});

        CompoundTag schemTag = new CompoundTag();
        schemTag.putInt("Version", 3);
        schemTag.putShort("Width", (short) 2);
        schemTag.putShort("Height", (short) 1);
        schemTag.putShort("Length", (short) 1);
        schemTag.put("Blocks", blocks);

        CompoundTag v3Root = new CompoundTag();
        v3Root.put("Schematic", schemTag);

        Path v3File = tmp.resolve("v3.schem");
        NbtIo.writeCompressed(v3Root, v3File);
        Schematic v3Loaded = SchematicIo.read(v3File);
        assertEquals(1, v3Loaded.totalBlocks());
        assertEquals("minecraft:diamond_block", v3Loaded.blockAt(0, 0, 0));
    }

    @Test
    void vanillaStructureRead(@TempDir Path tmp) throws IOException {
        ListTag size = new ListTag();
        size.add(IntTag.valueOf(2));
        size.add(IntTag.valueOf(2));
        size.add(IntTag.valueOf(2));

        ListTag palette = new ListTag();
        palette.add(BlockPaletteGrid.toNbtTag("minecraft:air"));
        palette.add(BlockPaletteGrid.toNbtTag("minecraft:cobblestone"));

        ListTag blocks = new ListTag();
        CompoundTag b0 = new CompoundTag();
        ListTag p0 = new ListTag();
        p0.add(IntTag.valueOf(1));
        p0.add(IntTag.valueOf(0));
        p0.add(IntTag.valueOf(1));
        b0.put("pos", p0);
        b0.putInt("state", 1);
        blocks.add(b0);

        CompoundTag root = new CompoundTag();
        root.put("size", size);
        root.put("palette", palette);
        root.put("blocks", blocks);
        root.putString("author", "Mojang");

        Path nbtFile = tmp.resolve("struct.nbt");
        NbtIo.writeCompressed(root, nbtFile);

        Schematic loaded = SchematicIo.read(nbtFile);
        assertEquals(2, loaded.sizeX());
        assertEquals("minecraft:cobblestone", loaded.blockAt(1, 0, 1));
        assertEquals(BlockPaletteGrid.AIR, loaded.blockAt(0, 0, 0));
    }

    @Test
    void schematicCacheReloadsOnMtimeChange(@TempDir Path tmp) throws IOException {
        SchematicCache cache = new SchematicCache();
        Path file = tmp.resolve("cached.litematic");

        BlockPaletteGrid.Builder b1 = BlockPaletteGrid.builder(1, 1, 1);
        b1.set(0, 0, 0, "minecraft:stone");
        SchematicIo.writeLitematic(Schematic.singleRegion("A", "U", b1.build()), file);
        Files.setLastModifiedTime(file, FileTime.fromMillis(1_000_000L));

        Schematic s1 = cache.get(file);
        assertEquals("minecraft:stone", s1.blockAt(0, 0, 0));
        assertSame(s1, cache.get(file));

        BlockPaletteGrid.Builder b2 = BlockPaletteGrid.builder(1, 1, 1);
        b2.set(0, 0, 0, "minecraft:gold_block");
        SchematicIo.writeLitematic(Schematic.singleRegion("A", "U", b2.build()), file);
        Files.setLastModifiedTime(file, FileTime.fromMillis(2_000_000L));

        Schematic s2 = cache.get(file);
        assertEquals("minecraft:gold_block", s2.blockAt(0, 0, 0));
    }
}
