package dev.vitruvius.scene;

import static org.junit.jupiter.api.Assertions.*;

import dev.vitruvius.editor.core.*;
import dev.vitruvius.editor.mc.Bake;
import dev.vitruvius.editor.mc.LasmCache;
import dev.vitruvius.editor.mc.ReconcileCore;
import dev.vitruvius.editor.mc.RulesAccess;
import dev.vitruvius.editor.mc.SchematicInfo;
import dev.vitruvius.editor.mc.VitruviusPlacementPort;
import dev.vitruvius.schematic.BlockPaletteGrid;
import dev.vitruvius.schematic.LitematicCodec;
import dev.vitruvius.schematic.Schematic;
import dev.vitruvius.schematic.SchematicCache;
import dev.vitruvius.schematic.SchematicRegion;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Exports and Apply must leave out exactly the blocks the world does not show. */
class ExportSceneTest {
    @TempDir Path dir;

    private final Scene scene = new Scene();
    private final ProjectNode proj = new ProjectNode("P");
    private final LiveScene live = new LiveScene();
    private ReconcileCore core;

    @BeforeEach
    void setUp() {
        proj.setPath(dir.toString());
        proj.setWorld("w");
        proj.setDim("d");
        scene.openProject(proj);
        core = new ReconcileCore(new VitruviusPlacementPort(live), new SchematicInfo(), new LasmCache(), dir);
    }

    private static BlockPaletteGrid grid(int x, int y, int z, String block, double fill, Random rnd) {
        BlockPaletteGrid.Builder b = BlockPaletteGrid.builder(x, y, z);
        for (int j = 0; j < y; j++) for (int k = 0; k < z; k++) for (int i = 0; i < x; i++) {
            if (fill >= 1 || rnd.nextDouble() < fill) b.set(i, j, k, block);
        }
        return b.build();
    }

    private ObjectNode obj(Node parent, String name, String block, int x, int y, int z, Transform at, int front, double fill, Random rnd) throws Exception {
        Path file = dir.resolve("files/" + name + ".litematic");
        LitematicCodec.write(Schematic.singleRegion(name, "", grid(x, y, z, block, fill, rnd)), file);
        SchematicCache.shared().get(file);   // cached, so the port places it at once
        ObjectNode o = new ObjectNode(name, "files/" + name + ".litematic");
        o.setTransform(at);
        o.setFront(front);
        parent.addChild(o);
        return o;
    }

    private ObjectNode box(String name, String block, int size, int x, int front) throws Exception {
        return obj(proj, name, block, size, size, size, Transform.IDENTITY.withPos(new Vec3i(x, 0, 0)), front, 1, null);
    }

    private static void cut(ObjectNode o, BooleanModifier.Op op, Node by) {
        o.mods().add(new BooleanModifier(op, by.id()));
    }

    private void show() {
        for (int t = 1; t < 4; t++) core.reconcile(scene, "w", "d", t);
        RulesAccess.sync(live, core);
    }

    private Path file(ObjectNode o) {
        return core.fileOf(scene, o, null);
    }

    private List<BakeParts.Part> parts(Node n) {
        List<BakeParts.Part> out = BakeParts.collect(new ArrayList<>(n.children()), Transform.IDENTITY, null, core.boundsEnv(scene));
        out.removeIf(p -> p.object().wire());
        return out;
    }

    private ExportScene around(List<BakeParts.Part> parts) {
        return ExportScene.around(scene, parts, "w", "d", core.boundsEnv(scene), (o, base) -> core.fileOf(scene, o, base));
    }

    /** World position to the blocks the parts keep there. */
    private Map<Vec3i, Set<String>> kept(List<BakeParts.Part> parts) throws Exception {
        ExportScene ex = around(parts);
        Map<Vec3i, Set<String>> out = new HashMap<>();
        for (BakeParts.Part p : parts) {
            ExportScene.Removal removal = ex.cutOf(p).open();
            Schematic s = SchematicCache.shared().get(core.fileOf(scene, p.object(), p.base()));
            for (int y = 0; y < s.sizeY(); y++) for (int z = 0; z < s.sizeZ(); z++) for (int x = 0; x < s.sizeX(); x++) {
                String b = s.blockAt(x, y, z);
                Vec3i w = p.world().apply(new Vec3i(x, y, z));
                if (!BlockPaletteGrid.isAir(b) && !removal.removes(w.x(), w.y(), w.z())) out.computeIfAbsent(w, k -> new HashSet<>()).add(b);
            }
        }
        return out;
    }

    private void assertSameAsWorld(String why) throws Exception {
        show();
        Map<Vec3i, Set<String>> kept = kept(parts(proj));
        for (int y = -20; y < 45; y++) for (int z = -45; z < 45; z++) for (int x = -45; x < 60; x++) {
            String shown = live.evaluatedBlockAt(x, y, z);
            Set<String> mine = kept.getOrDefault(new Vec3i(x, y, z), Set.of());
            assertEquals(BlockPaletteGrid.isAir(shown) ? Set.of() : Set.of(shown), mine, why + " at " + x + " " + y + " " + z);
        }
    }

    @Test
    void randomScenesKeepExactlyTheBlocksTheWorldShows() throws Exception {
        String[] blocks = {"minecraft:stone", "minecraft:dirt", "minecraft:glass", "minecraft:sand", "minecraft:clay", "minecraft:bricks"};
        int cuts = 0;
        for (int seed = 0; seed < 40; seed++) {
            Random rnd = new Random(seed);
            for (Node n : new ArrayList<>(proj.children())) proj.removeChild(n);
            FolderNode folder = new FolderNode("f");
            proj.addChild(folder);
            List<ObjectNode> all = new ArrayList<>();
            for (int i = 0; i < blocks.length; i++) {
                Transform at = new Transform(new Vec3i(rnd.nextInt(9), rnd.nextInt(5), rnd.nextInt(9)),
                        Rot.values()[rnd.nextInt(4)], Mirror.values()[rnd.nextInt(3)]);
                Node parent = i < 2 ? folder : proj;
                all.add(obj(parent, "o" + seed + "_" + i, blocks[i], 3 + rnd.nextInt(6), 3 + rnd.nextInt(4), 3 + rnd.nextInt(6), at, i + 1, 0.7, rnd));
            }
            if (rnd.nextBoolean()) all.get(4).setWire(true);
            if (rnd.nextInt(4) == 0) all.get(5).setHidden(true);
            for (int i = 0; i < 4; i++) {
                if (rnd.nextInt(3) > 0) {
                    cut(all.get(i), rnd.nextInt(3) == 0 ? BooleanModifier.Op.INTERSECT : BooleanModifier.Op.DIFFERENCE, all.get(4 + rnd.nextInt(2)));
                    cuts++;
                }
            }
            ArrayModifier array = new ArrayModifier();
            array.count = 3;
            array.relative = new double[]{1, 0, 0};
            all.get(2 + rnd.nextInt(3)).mods().add(array);
            if (rnd.nextBoolean()) {
                InstanceNode in = new InstanceNode("copy", folder.id());
                in.setTransform(new Transform(new Vec3i(rnd.nextInt(12), 0, rnd.nextInt(12)), Rot.CW_90, Mirror.NONE));
                proj.addChild(in);
                all.get(1).setHidden(true);   // two objects of one instance have one owner: no order between them
            }
            assertSameAsWorld("seed " + seed);
        }
        assertTrue(cuts > 50);
    }

    @Test
    void aCutterShownAsWireStillCutsInTheWorldAndInExports() throws Exception {
        ObjectNode wall = box("wall", "minecraft:stone", 4, 0, 1), hole = box("hole", "minecraft:glass", 2, 1, 2);
        cut(wall, BooleanModifier.Op.DIFFERENCE, hole);
        hole.setWire(true);
        show();
        assertEquals(BlockPaletteGrid.AIR, live.evaluatedBlockAt(1, 0, 0), "cut, and the cutter itself is not shown");
        assertEquals("minecraft:stone", live.evaluatedBlockAt(3, 0, 0));
        assertSameAsWorld("wire");
        hole.setTransform(Transform.IDENTITY.withPos(new Vec3i(2, 0, 0)));   // moving it moves the hole
        assertSameAsWorld("moved");
        assertEquals("minecraft:stone", live.evaluatedBlockAt(1, 0, 0));
    }

    @Test
    void anObjectBehindAHoleInTheFrontOneKeepsItsBlocksThere() throws Exception {
        ObjectNode front = box("front", "minecraft:stone", 4, 0, 1), hole = box("cutter", "minecraft:glass", 2, 0, 9);
        box("back", "minecraft:dirt", 4, 0, 2);
        cut(front, BooleanModifier.Op.DIFFERENCE, hole);
        hole.setWire(true);
        assertSameAsWorld("hole");
        assertEquals("minecraft:dirt", live.evaluatedBlockAt(0, 0, 0));
    }

    @Test
    void objectsInAnotherDimensionAreCutWithoutBeingPlacedAndLeaveThisOneAlone() throws Exception {
        ObjectNode wall = box("wall", "minecraft:stone", 4, 0, 5), hole = box("hole", "minecraft:glass", 2, 1, 6);
        cut(wall, BooleanModifier.Op.DIFFERENCE, hole);
        proj.setDim("nether");
        ProjectNode other = new ProjectNode("O");
        other.setPath(dir.toString());
        other.setWorld("w");
        other.setDim("d");
        scene.openProject(other);
        obj(other, "cover", "minecraft:dirt", 4, 4, 4, Transform.IDENTITY, 1, 1, null);
        BakeParts.Part p = new BakeParts.Part(wall, "", null, Transform.IDENTITY, null);
        assertEquals(8, ExportScene.writeCut(file(wall), Transform.IDENTITY, around(List.of(p)).cutOf(p).open(), dir.resolve("out.litematic")));
    }

    @Test
    void anUnnumberedLooseObjectTrimsNothing() throws Exception {
        ObjectNode wall = box("wall", "minecraft:stone", 2, 0, 0);
        ObjectNode loose = obj(scene.loose(), "loose", "minecraft:dirt", 2, 2, 2, Transform.IDENTITY, 0, 1, null);
        BakeParts.Part p = new BakeParts.Part(wall, "", null, Transform.IDENTITY, null);
        assertFalse(around(List.of(p)).cutOf(p).open().removes(0, 0, 0));
        loose.setFront(1);
        assertTrue(around(List.of(p)).cutOf(p).open().removes(0, 0, 0));
    }

    @Test
    void applyWritesOnlyTheChosenBooleanAndKeepsRegionsOriginAndOtherBlockEntities() throws Exception {
        CompoundTag in = new CompoundTag(), out = new CompoundTag();
        in.putInt("x", 0);
        out.putInt("x", 2);
        Path file = dir.resolve("files/chest.litematic");
        LitematicCodec.write(new Schematic("chest", "me", "", 0, 0, 4, 1, 1, Map.of(
                "a", new SchematicRegion("a", 0, 0, 0, grid(3, 1, 1, "minecraft:chest[facing=north]", 1, null), List.of(in, out), List.of()),
                "b", new SchematicRegion("b", 3, 0, 0, grid(1, 1, 1, "minecraft:glass", 1, null), List.of(), List.of())), -5, 2, 7), file);
        ObjectNode o = new ObjectNode("chest", "files/chest.litematic");
        o.setFront(9);
        proj.addChild(o);
        cut(o, BooleanModifier.Op.DIFFERENCE, box("one", "minecraft:stone", 1, 0, 1));
        cut(o, BooleanModifier.Op.DIFFERENCE, box("two", "minecraft:stone", 1, 1, 2));
        BakeParts.Part p = new BakeParts.Part(o, "", null, Transform.IDENTITY, null);
        Path target = dir.resolve(".cache/derived/x.litematic");
        assertEquals(1, ExportScene.writeCut(file, p.world(), around(List.of(p)).cutOf(p, 0).open(), target));
        Schematic s = LitematicCodec.read(target);
        assertEquals(BlockPaletteGrid.AIR, s.blockAt(0, 0, 0));
        assertEquals("minecraft:chest[facing=north]", s.blockAt(1, 0, 0), "the other Boolean and the front order are not baked in");
        assertEquals(Set.of("a", "b"), s.regions().keySet());
        assertEquals(List.of(-5, 2, 7), List.of(s.originX(), s.originY(), s.originZ()));
        assertEquals(1, s.regions().get("a").blockEntities().size());
        assertEquals(2, s.regions().get("a").blockEntities().get(0).getIntOr("x", -1));
        assertFalse(Files.exists(dir.resolve(".cache/derived/x.litematic.part")));
    }

    @Test
    void nothingIsWrittenWhenNothingIsCut() throws Exception {
        ObjectNode wall = box("wall", "minecraft:stone", 2, 0, 1), far = box("far", "minecraft:glass", 2, 30, 2);
        cut(wall, BooleanModifier.Op.DIFFERENCE, far);
        BakeParts.Part p = new BakeParts.Part(wall, "", null, Transform.IDENTITY, null);
        Path target = dir.resolve("none.litematic");
        assertEquals(0, ExportScene.writeCut(file(wall), p.world(), around(List.of(p)).cutOf(p, 0).open(), target));
        assertFalse(Files.exists(target));
        ((BooleanModifier) wall.mods().get(0)).op = BooleanModifier.Op.INTERSECT;
        assertEquals(8, ExportScene.writeCut(file(wall), p.world(), around(List.of(p)).cutOf(p, 0).open(), target), "nothing of it lies in the target");
        far.setHidden(true);
        assertEquals(0, ExportScene.writeCut(file(wall), p.world(), around(List.of(p)).cutOf(p, 0).open(), dir.resolve("h.litematic")), "a hidden target is ignored");
    }

    @Test
    void aBakeAndTheBuildJobCountsMatchTheWorld() throws Exception {
        ObjectNode wall = box("wall", "minecraft:stone", 4, 0, 2), hole = box("hole", "minecraft:glass", 2, 0, 9);
        box("front", "minecraft:dirt", 4, 3, 1);
        cut(wall, BooleanModifier.Op.DIFFERENCE, hole);
        hole.setWire(true);
        show();
        List<BakeParts.Part> parts = parts(proj);
        ExportScene ex = around(parts);
        Bake.Result r = Bake.bake(parts, p -> file(p.object()), p -> ex.cutOf(p).open(), dir, "baked", "me");
        assertTrue(r.ok(), r.error());
        assertEquals(8 + 16, r.cut());
        assertEquals(64 - 24 + 64, r.blocks());
        Schematic s = LitematicCodec.read(r.file());
        for (int y = 0; y < 4; y++) for (int z = 0; z < 4; z++) for (int x = 0; x < 7; x++) {
            assertEquals(live.evaluatedBlockAt(x, y, z), s.blockAt(x, y, z), x + " " + y + " " + z);
        }
        LivePlacement lp = live.placement(wall.placementIds().get(ObjectNode.BASE_CELL));
        assertEquals(Map.of("minecraft:stone", 40L), BuildFiles.shownBlocks(live, lp));
    }
}
