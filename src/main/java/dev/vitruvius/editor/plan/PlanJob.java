package dev.vitruvius.editor.plan;

import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.mc.LitematicaAdapter;
import dev.vitruvius.editor.mc.PlacementState;
import dev.vitruvius.editor.mc.ReconcileCore;
import dev.vitruvius.editor.mc.SchematicInfo;
import fi.dy.masa.litematica.materials.MaterialListEntityInfo;
import fi.dy.masa.litematica.materials.MaterialListEntry;
import fi.dy.masa.litematica.materials.MaterialListUtils;
import fi.dy.masa.litematica.schematic.container.LitematicaBlockStateContainer;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Counts what a part of the scene needs: every placed copy (array cells, instances and the parts of linked assemblies
 * included, trimmed by the front order as placed) is read from the file Litematica places, each block is turned with
 * its copy and compared with the world. A block counts as missing unless the world has the same block there (its
 * state is not compared, so a turned stair counts as built); in an unloaded chunk it counts as missing. Litematica's
 * own {@code MaterialListUtils} turns the block counts into items, so doors, beds and slabs match its material list.
 *
 * <p>The work runs on the client thread in slices ({@link #step}), because it reads the world.
 */
public final class PlanJob {
    /** One item of the result. */
    public record Line(String id, String name, net.minecraft.world.item.ItemStack stack, long total, long missing, long mismatched, long available,
                       int stackSize) {}

    private record Task(Path file, Transform world) {}

    private final List<Task> tasks = new ArrayList<>();
    private final Object2IntOpenHashMap<BlockState> total = new Object2IntOpenHashMap<>(), missing = new Object2IntOpenHashMap<>(),
            mismatched = new Object2IntOpenHashMap<>();
    private final long volume;
    private long done, unloaded;
    private int taskIndex, regionIndex;
    private long blockIndex;
    private List<SchematicInfo.Region> regions;
    private LitematicaAdapter.Handle handle;
    private List<Line> result;
    private final Map<BlockState, BlockState> turned = new IdentityHashMap<>();

    /** The copies under {@code roots} (or whose owner is under them) as the last reconcile placed them. */
    public PlanJob(ReconcileCore core, Collection<Node> roots) {
        Set<Node> rs = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        rs.addAll(roots);
        LitematicaAdapter la = LitematicaAdapter.shared();
        long v = 0;
        for (ReconcileCore.CellRef ref : core.cellRefs()) {
            if (!under(ref.object(), rs) && !under(ref.owner(), rs)) continue;
            String id = ref.placementId();
            PlacementState st = id == null ? null : la.read(id);
            if (st == null || st.file() == null || !st.enabled()) continue;
            tasks.add(new Task(st.file(), st.transform()));
            LitematicaAdapter.Handle h = la.loadPrivate(st.file());
            Vec3i size = h == null ? null : la.size(h);
            if (size != null) v += (long) size.x() * size.y() * size.z();
        }
        volume = Math.max(1, v);
    }

    private static boolean under(Node n, Set<Node> roots) {
        for (Node x = n; x != null; x = x.parent()) if (roots.contains(x)) return true;
        return false;
    }

    public int copies() {
        return tasks.size();
    }

    public boolean finished() {
        return result != null;
    }

    /** 0..1 */
    public double progress() {
        return result != null ? 1 : Math.min(1, done / (double) volume);
    }

    /** Blocks that were in unloaded chunks (counted as missing). */
    public long unloaded() {
        return unloaded;
    }

    public List<Line> result() {
        return result;
    }

    /** Works for about {@code budgetNanos}; true when it is done. */
    public boolean step(long budgetNanos) {
        if (result != null) return true;
        Level level = Minecraft.getInstance().level;
        long end = System.nanoTime() + budgetNanos;
        LitematicaAdapter la = LitematicaAdapter.shared();
        while (taskIndex < tasks.size()) {
            Task t = tasks.get(taskIndex);
            if (handle == null) {
                handle = la.loadPrivate(t.file());
                regions = handle == null ? List.of() : SchematicInfo.regionsOf(handle.schematic());
                regionIndex = 0;
                blockIndex = 0;
            }
            if (regionIndex >= regions.size()) {
                taskIndex++;
                handle = null;
                continue;
            }
            SchematicInfo.Region r = regions.get(regionIndex);
            LitematicaBlockStateContainer c = handle.schematic().getSubRegionContainer(r.name());
            if (c == null) {
                regionIndex++;
                blockIndex = 0;
                continue;
            }
            int sx = Math.abs(c.getSize().getX()), sy = Math.abs(c.getSize().getY()), sz = Math.abs(c.getSize().getZ());
            long n = (long) sx * sy * sz;
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            while (blockIndex < n) {
                long i = blockIndex++;
                done++;
                int x = (int) (i % sx), z = (int) ((i / sx) % sz), y = (int) (i / ((long) sx * sz));
                BlockState want = c.get(x, y, z);
                if (want == null || want.isAir()) continue;
                Vec3i w = t.world().apply(new Vec3i(r.box().min().x() + x, r.box().min().y() + y, r.box().min().z() + z));
                BlockState expected = turned(want, t.world());
                total.addTo(expected, 1);
                pos.set(w.x(), w.y(), w.z());
                if (level == null || !level.hasChunkAt(pos)) {
                    unloaded++;
                    missing.addTo(expected, 1);
                    continue;
                }
                BlockState have = level.getBlockState(pos);
                if (have.getBlock() != expected.getBlock()) {
                    missing.addTo(expected, 1);
                    if (!have.isAir()) mismatched.addTo(expected, 1);
                }
                if ((blockIndex & 1023) == 0 && System.nanoTime() > end) return false;
            }
            regionIndex++;
            blockIndex = 0;
        }
        finish();
        return true;
    }

    private BlockState turned(BlockState s, Transform t) {
        if (t.rot() == dev.vitruvius.editor.core.Rot.NONE && t.mirror() == dev.vitruvius.editor.core.Mirror.NONE) return s;
        return turned.computeIfAbsent(s, k -> k.mirror(LitematicaAdapter.toMc(t.mirror())).rotate(LitematicaAdapter.toMc(t.rot())));
    }

    private void finish() {
        var player = Minecraft.getInstance().player;
        Object2IntOpenHashMap<MaterialListEntityInfo> none = new Object2IntOpenHashMap<>();
        List<MaterialListEntry> entries = MaterialListUtils.getMaterialList(total, missing, mismatched, none, none, none, player);
        if (player != null) MaterialListUtils.updateAvailableCounts(entries, player);
        List<Line> out = new ArrayList<>();
        for (MaterialListEntry e : entries) {
            var st = e.getStack();
            var key = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(st.getItem());
            out.add(new Line(key.toString(), st.getHoverName().getString(), st, e.getCountTotal(), e.getCountMissing(), e.getCountMismatched(),
                    e.getCountAvailable(), st.getMaxStackSize()));
        }
        out.sort((a, b) -> a.missing() != b.missing() ? Long.compare(b.missing(), a.missing()) : a.name().compareToIgnoreCase(b.name()));
        result = out;
        total.clear();
        missing.clear();
        mismatched.clear();
        turned.clear();
        tasks.clear();
        regions = null;
        handle = null;
    }
}
