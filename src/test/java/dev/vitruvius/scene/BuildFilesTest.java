package dev.vitruvius.scene;

import static org.junit.jupiter.api.Assertions.*;

import dev.vitruvius.editor.core.Mirror;
import dev.vitruvius.editor.core.Rot;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.schematic.BlockPaletteGrid;
import dev.vitruvius.schematic.LitematicCodec;
import dev.vitruvius.schematic.Schematic;
import dev.vitruvius.schematic.SchematicRegion;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The file and origin given to a builder must put every block where the scene shows it. */
class BuildFilesTest {
    @TempDir Path dir;

    private static BlockPaletteGrid grid(int x, int y, int z, String block) {
        BlockPaletteGrid.Builder b = BlockPaletteGrid.builder(x, y, z);
        for (int j = 0; j < y; j++) for (int k = 0; k < z; k++) for (int i = 0; i < x; i++) b.set(i, j, k, block);
        return b.build();
    }

    /** 3 x 1 x 2 blocks, regions "a" (2 long) and "b" (1 long), whose file starts at (-5, 2, 7). */
    private static Schematic offset() {
        return new Schematic("s", "", "", 0, 0, 3, 1, 2, Map.of(
                "a", new SchematicRegion("a", 0, 0, 0, grid(2, 1, 2, "minecraft:stone"), List.of(), List.of()),
                "b", new SchematicRegion("b", 2, 0, 0, grid(1, 1, 2, "minecraft:glass"), List.of(), List.of())), -5, 2, 7);
    }

    private LivePlacement place(String id, Path file, Schematic s, Transform t, int front, Set<String> off) {
        return new LivePlacement(id, id, file, s, t, true, true, front, UUID.nameUUIDFromBytes(id.getBytes()), List.of(), off);
    }

    /** Reads the raw file as Litematica and Manhattan do: region positions as they are, placed at the origin. */
    private static Set<String> builtFrom(BuildFiles.Ref ref, Transform t) throws Exception {
        CompoundTag regions = NbtIo.readCompressed(ref.file(), NbtAccounter.unlimitedHeap()).getCompoundOrEmpty("Regions");
        Schematic read = LitematicCodec.read(ref.file());
        Transform placed = t.withPos(ref.origin());
        Set<String> out = new TreeSet<>();
        for (SchematicRegion r : read.regions().values()) {
            CompoundTag pos = regions.getCompoundOrEmpty(r.name()).getCompoundOrEmpty("Position");
            for (int y = 0; y < r.sizeY(); y++) for (int z = 0; z < r.sizeZ(); z++) for (int x = 0; x < r.sizeX(); x++) {
                if (BlockPaletteGrid.isAir(r.blocks().get(x, y, z))) continue;
                Vec3i w = placed.apply(new Vec3i(pos.getIntOr("x", 0) + x, pos.getIntOr("y", 0) + y, pos.getIntOr("z", 0) + z));
                out.add(w.x() + "," + w.y() + "," + w.z());
            }
        }
        return out;
    }

    private static Set<String> shown(LiveScene scene, LivePlacement p, String... blocks) {
        Set<String> out = new TreeSet<>();
        var b = p.worldBox();
        for (int y = b.min().y(); y < b.maxExclusive().y(); y++)
            for (int z = b.min().z(); z < b.maxExclusive().z(); z++)
                for (int x = b.min().x(); x < b.maxExclusive().x(); x++)
                    if (List.of(blocks).contains(scene.evaluatedBlockAt(x, y, z))) out.add(x + "," + y + "," + z);
        return out;
    }

    @Test
    void aFileThatDoesNotStartAtZeroGetsACorrectedOriginInEveryPose() throws Exception {
        Path file = dir.resolve("offset.litematic");
        LitematicCodec.write(offset(), file);
        Schematic s = LitematicCodec.read(file);
        assertEquals(-5, s.originX());
        for (Rot rot : Rot.values()) for (Mirror mirror : Mirror.values()) {
            Transform t = new Transform(new Vec3i(100, 64, -30), rot, mirror).canonical();
            LiveScene scene = new LiveScene();
            LivePlacement p = place("p", file, s, t, 0, Set.of());
            scene.putPlacement(p);
            BuildFiles.Ref ref = BuildFiles.fileFor(scene, p, dir.resolve("build"));
            assertEquals(file, ref.file());
            assertFalse(ref.derived());
            Set<String> want = shown(scene, p, "minecraft:stone", "minecraft:glass");
            assertEquals(6, want.size());
            assertEquals(want, builtFrom(ref, p.transform()), rot + " " + mirror);
        }
    }

    @Test
    void overlapsAndSwitchedOffRegionsAreLeftOutEvenWhileNothingIsDrawn() throws Exception {
        Path file = dir.resolve("offset.litematic");
        LitematicCodec.write(offset(), file);
        Schematic s = LitematicCodec.read(file);
        LiveScene scene = new LiveScene();
        Transform t = new Transform(new Vec3i(10, 64, 10), Rot.CW_90, Mirror.NONE).canonical();
        LivePlacement p = place("back", file, s, t, 0, Set.of("b"));
        scene.putPlacement(p);
        Set<String> alone = shown(scene, p, "minecraft:stone");
        assertEquals(4, alone.size());
        assertEquals(alone, builtFrom(BuildFiles.fileFor(scene, p, dir.resolve("build")), p.transform()));

        String first = alone.iterator().next();
        String[] c = first.split(",");
        Transform at = Transform.IDENTITY.withPos(new Vec3i(Integer.parseInt(c[0]), Integer.parseInt(c[1]), Integer.parseInt(c[2])));
        Schematic dirt = Schematic.singleRegion("d", "", grid(1, 1, 1, "minecraft:dirt"));
        for (int front : new int[]{-5, 5}) scene.putPlacement(place("cover" + front, null, dirt, at, front, Set.of()));
        Set<String> cut = shown(scene, p, "minecraft:stone");
        assertEquals(3, cut.size());
        scene.setRenderingEnabled(false);
        BuildFiles.Ref ref = BuildFiles.fileFor(scene, p, dir.resolve("build"));
        assertTrue(ref.derived());
        assertEquals(cut, builtFrom(ref, p.transform()));
        assertEquals(ref, BuildFiles.fileFor(scene, p, dir.resolve("build")), "the same blocks give the same file");
    }

    @Test
    void schematicsInMemoryAreWrittenAndUnreadableOnesFail() throws Exception {
        Transform t = Transform.IDENTITY.withPos(new Vec3i(1, 2, 3));
        LiveScene scene = new LiveScene();
        LivePlacement p = place("Pier #1,0,0", null, offset(), t, 0, Set.of());
        scene.putPlacement(p);
        BuildFiles.Ref ref = BuildFiles.fileFor(scene, p, dir.resolve("build"));
        assertTrue(ref.derived() && Files.isRegularFile(ref.file()));
        assertEquals(shown(scene, p, "minecraft:stone", "minecraft:glass"), builtFrom(ref, t));
        assertThrows(java.io.IOException.class, () -> BuildFiles.plain(null, null, t, "x", dir));
    }
}
