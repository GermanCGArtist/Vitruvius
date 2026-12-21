package dev.vitruvius.editor.plan;

import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.mc.PlacementState;
import dev.vitruvius.editor.mc.ReconcileCore;
import dev.vitruvius.editor.mc.VitruviusPlacementPort;
import dev.vitruvius.scene.BlockStateTransform;
import dev.vitruvius.scene.LivePlacement;
import dev.vitruvius.scene.LiveScene;
import dev.vitruvius.schematic.BlockPaletteGrid;
import dev.vitruvius.schematic.Schematic;
import dev.vitruvius.schematic.SchematicCache;
import dev.vitruvius.schematic.SchematicRegion;
import dev.vitruvius.shape.mc.BlockParsing;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.SlabType;

import java.nio.file.Path;
import java.util.*;

/**
 * Counts required materials for a selection in {@link LiveScene} compared against the client world.
 */
public final class PlanJob {
    public record Line(String id, String name, ItemStack stack, long total, long missing, long mismatched, long available,
                       int stackSize, long unknown, long corrections) {
        public long gathering(boolean includeUnknown) { return missing + (includeUnknown ? unknown : 0); }
    }

    public enum Discrepancy { MISSING, WRONG_BLOCK, WRONG_STATE }
    public record Issue(Discrepancy type, String material, Vec3i location) {}

    private record Task(Schematic schematic, Path file, Transform world) {}

    private final List<Task> tasks = new ArrayList<>();
    private final Object2IntOpenHashMap<Item> total = new Object2IntOpenHashMap<>();
    private final Object2IntOpenHashMap<Item> missing = new Object2IntOpenHashMap<>();
    private final Object2IntOpenHashMap<Item> mismatched = new Object2IntOpenHashMap<>();
    private final Object2IntOpenHashMap<Item> unknown = new Object2IntOpenHashMap<>();
    private final Object2IntOpenHashMap<Item> corrections = new Object2IntOpenHashMap<>();
    private final Set<Issue> issues = new java.util.LinkedHashSet<>();
    private final boolean verify;
    private final Map<String, BlockState> parsedCache = new HashMap<>();
    private final long volume;
    private long done, unloaded;
    private int taskIndex, regionIndex;
    private long blockIndex;
    private List<SchematicRegion> regions;
    private Schematic currentSchematic;
    private List<Line> result;

    public PlanJob(ReconcileCore core, Collection<Node> roots) {
        this(core, roots, false);
    }

    public PlanJob(ReconcileCore core, Collection<Node> roots, boolean verify) {
        this.verify = verify;
        Set<Node> rs = Collections.newSetFromMap(new IdentityHashMap<>());
        rs.addAll(roots);
        VitruviusPlacementPort port = VitruviusPlacementPort.shared();
        LiveScene live = LiveScene.shared();
        long v = 0;
        for (ReconcileCore.CellRef ref : core.cellRefs()) {
            if (!under(ref.object(), rs) && !under(ref.owner(), rs)) continue;
            String id = ref.placementId();
            if (id == null) continue;
            PlacementState st = port.read(id);
            LivePlacement lp = live.placement(id);
            Schematic sch = lp != null ? lp.schematic() : (st != null && st.file() != null ? SchematicCache.shared().getOrNull(st.file()) : null);
            if (st == null || !st.enabled() || sch == null) continue;
            tasks.add(new Task(sch, st.file(), st.transform()));
            v += (long) sch.sizeX() * sch.sizeY() * sch.sizeZ();
        }
        volume = Math.max(1, v);
    }

    private static boolean under(Node n, Set<Node> roots) {
        for (Node x = n; x != null; x = x.parent()) if (roots.contains(x)) return true;
        return false;
    }

    public int copies() { return tasks.size(); }
    public boolean finished() { return result != null; }
    public double progress() { return result != null ? 1 : Math.min(1, done / (double) volume); }
    public long unloaded() { return unloaded; }
    public List<Line> result() { return result; }
    public Set<Issue> issues() { return Collections.unmodifiableSet(issues); }

    public boolean step(long budgetNanos) {
        if (result != null) return true;
        ClientLevel level = Minecraft.getInstance().level;
        long end = System.nanoTime() + budgetNanos;
        while (taskIndex < tasks.size()) {
            Task t = tasks.get(taskIndex);
            if (currentSchematic == null) {
                currentSchematic = t.schematic() != null ? t.schematic() : SchematicCache.shared().getOrNull(t.file());
                regions = currentSchematic == null ? List.of() : new ArrayList<>(currentSchematic.regions().values());
                regionIndex = 0;
                blockIndex = 0;
            }
            if (regionIndex >= regions.size()) {
                taskIndex++;
                currentSchematic = null;
                continue;
            }
            SchematicRegion r = regions.get(regionIndex);
            BlockPaletteGrid grid = r.blocks();
            int sx = grid.sizeX(), sy = grid.sizeY(), sz = grid.sizeZ();
            long n = (long) sx * sy * sz;
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            while (blockIndex < n) {
                if ((blockIndex & 255) == 0 && System.nanoTime() > end) return false;
                long i = blockIndex++;
                done++;
                int x = (int) (i % sx), z = (int) ((i / sx) % sz), y = (int) (i / ((long) sx * sz));
                String raw = grid.get(x, y, z);
                if (BlockPaletteGrid.isAir(raw)) continue;
                String transformedStr = BlockStateTransform.transform(raw, t.world().rot(), t.world().mirror());
                BlockState expected = parseCached(transformedStr);
                if (expected == null || expected.isAir()) continue;
                Item item = itemFor(expected);
                if (item == Items.AIR) continue;
                int itemCount = countMultiplier(expected);
                if (itemCount <= 0) continue;

                total.addTo(item, itemCount);
                Vec3i w = t.world().apply(new Vec3i(r.posX() + x, r.posY() + y, r.posZ() + z));
                pos.set(w.x(), w.y(), w.z());
                if (level == null || level.getChunkSource().getChunk(w.x() >> 4, w.z() >> 4, ChunkStatus.FULL, false) == null) {
                    unloaded++;
                    unknown.addTo(item, itemCount);
                    continue;
                }
                BlockState have = level.getBlockState(pos);
                if (have.getBlock() != expected.getBlock()) {
                    missing.addTo(item, itemCount);
                    if (!have.isAir()) mismatched.addTo(item, itemCount);
                    if (verify) issues.add(new Issue(have.isAir() ? Discrepancy.MISSING : Discrepancy.WRONG_BLOCK,
                            BuiltInRegistries.ITEM.getKey(item).toString(), w));
                } else if (!have.equals(expected)) {
                    corrections.addTo(item, 1);
                    if (verify) issues.add(new Issue(Discrepancy.WRONG_STATE,
                            BuiltInRegistries.ITEM.getKey(item).toString(), w));
                }
            }
            regionIndex++;
            blockIndex = 0;
        }
        finish();
        return true;
    }

    private BlockState parseCached(String stateStr) {
        if (parsedCache.containsKey(stateStr)) return parsedCache.get(stateStr);
        BlockState parsed = BlockParsing.parse(stateStr);
        parsedCache.put(stateStr, parsed);
        return parsed;
    }

    private static Item itemFor(BlockState state) {
        return state.getBlock().asItem();
    }

    private static int countMultiplier(BlockState state) {
        if (state.getBlock() instanceof DoorBlock && state.hasProperty(DoorBlock.HALF)
                && state.getValue(DoorBlock.HALF) == DoubleBlockHalf.UPPER) {
            return 0;
        }
        if (state.getBlock() instanceof BedBlock && state.hasProperty(BedBlock.PART)
                && state.getValue(BedBlock.PART) == BedPart.HEAD) {
            return 0;
        }
        if (state.getBlock() instanceof SlabBlock && state.hasProperty(SlabBlock.TYPE)
                && state.getValue(SlabBlock.TYPE) == SlabType.DOUBLE) {
            return 2;
        }
        return 1;
    }

    private void finish() {
        var player = Minecraft.getInstance().player;
        Map<Item, Long> availableCounts = new HashMap<>();
        if (player != null) {
            Inventory inv = player.getInventory();
            for (int i = 0; i < inv.getContainerSize(); i++) {
                ItemStack st = inv.getItem(i);
                if (!st.isEmpty()) {
                    availableCounts.merge(st.getItem(), (long) st.getCount(), Long::sum);
                }
            }
        }
        List<Line> out = new ArrayList<>();
        for (Item item : total.keySet()) {
            ItemStack st = new ItemStack(item);
            var key = BuiltInRegistries.ITEM.getKey(item);
            out.add(new Line(
                    key.toString(),
                    st.getHoverName().getString(),
                    st,
                    total.getInt(item),
                    missing.getInt(item),
                    mismatched.getInt(item),
                    availableCounts.getOrDefault(item, 0L),
                    st.getMaxStackSize(), unknown.getInt(item), corrections.getInt(item)));
        }
        out.sort((a, b) -> a.missing() != b.missing() ? Long.compare(b.missing(), a.missing()) : a.name().compareToIgnoreCase(b.name()));
        result = out;
        total.clear();
        missing.clear();
        mismatched.clear();
        parsedCache.clear();
        tasks.clear();
        regions = null;
        currentSchematic = null;
    }
}
