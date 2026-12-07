package dev.vitruvius.editor.mc;

import dev.vitruvius.editor.core.Mirror;
import dev.vitruvius.editor.core.Rot;
import dev.vitruvius.editor.core.Vec3i;
import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.data.SchematicHolder;
import fi.dy.masa.litematica.schematic.LitematicaSchematic;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacement;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacementManager;
import fi.dy.masa.litematica.schematic.placement.SubRegionPlacement;
import fi.dy.masa.malilib.gui.Message;
import fi.dy.masa.malilib.gui.interfaces.IMessageConsumer;
import fi.dy.masa.malilib.interfaces.IStringConsumer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Rotation;

import java.io.IOException;
import java.lang.ref.SoftReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The only class of the editor that touches Litematica's placement classes. It turns the model's types
 * ({@code core.Rot}, {@code core.Mirror}, {@code Vec3i}) into Litematica's and back, and keeps loaded schematics per
 * file and modification time. Render thread only.
 *
 * <p>Rotation and mirror map one to one (CLOCKWISE_90 is CW_90, and so on; LEFT_RIGHT and FRONT_BACK keep their
 * names), with Litematica's rule: mirror first, then turn.
 */
public final class LitematicaAdapter implements PlacementPort {
    /** A loaded schematic. Opaque to everything outside this class and {@link SchematicInfo}. */
    public static final class Handle {
        final LitematicaSchematic schematic;
        final Path file;
        final long mtime;

        private Handle(LitematicaSchematic schematic, Path file, long mtime) {
            this.schematic = schematic;
            this.file = file;
            this.mtime = mtime;
        }

        public Path file() {
            return file;
        }

        /** The loaded schematic (read only: it is shared through the cache). */
        public LitematicaSchematic schematic() {
            return schematic;
        }

        public long mtime() {
            return mtime;
        }
    }

    private static final IMessageConsumer QUIET = new IMessageConsumer() {
        @Override
        public void addMessage(Message.MessageType type, String key, Object... args) {}

        @Override
        public void addMessage(Message.MessageType type, int lifeTime, String key, Object... args) {}
    };
    private static final IStringConsumer QUIET_STR = s -> {};

    private static final LitematicaAdapter SHARED = new LitematicaAdapter();

    public static LitematicaAdapter shared() {
        return SHARED;
    }

    private final Map<Path, SoftReference<Handle>> loaded = new HashMap<>();
    private final Map<Path, Long> failedMtime = new HashMap<>();
    private final Map<String, SchematicPlacement> byId = new HashMap<>();

    // ------------------------------------------------------------------------------------------ schematics

    /**
     * The schematic of this file as placements use it: loaded through Litematica's holder, so placements of the same
     * file share it. The holder is only ever asked to load; nothing is removed from it (that would drop the
     * player's own placements). Known limitation: if the file is edited while Litematica holds a copy, Litematica
     * keeps showing the old copy until it reloads it itself.
     *
     * @return null when the file is missing or cannot be read
     */
    public Handle loadSchematic(Path file) {
        Path f = file.toAbsolutePath().normalize();
        long mtime;
        try {
            mtime = Files.getLastModifiedTime(f).toMillis();
        } catch (IOException e) {
            failedMtime.remove(f);
            return null;
        }
        if (Long.valueOf(mtime).equals(failedMtime.get(f))) return null;
        LitematicaSchematic s = SchematicHolder.getInstance().getOrLoad(f);
        if (s == null) {
            failedMtime.put(f, mtime);
            return null;
        }
        failedMtime.remove(f);
        return new Handle(s, f, mtime);
    }

    /**
     * A private copy of the file for reading (sizes, regions, block counts), loaded with Litematica's own file
     * loader and kept outside the holder: no placement can see it and none is affected. Cached per file and
     * modification time.
     *
     * @return null when the file is missing or cannot be read
     */
    public Handle loadPrivate(Path file) {
        Path f = file.toAbsolutePath().normalize();
        long mtime;
        try {
            mtime = Files.getLastModifiedTime(f).toMillis();
        } catch (IOException e) {
            loaded.remove(f);
            failedMtime.remove(f);
            return null;
        }
        if (Long.valueOf(mtime).equals(failedMtime.get(f))) return null;
        SoftReference<Handle> ref = loaded.get(f);
        Handle h = ref == null ? null : ref.get();
        if (h != null && h.mtime == mtime) return h;
        Path dir = f.getParent();
        LitematicaSchematic s = dir == null ? null : LitematicaSchematic.createFromFile(dir, f.getFileName().toString());
        if (s == null) {
            loaded.remove(f);
            failedMtime.put(f, mtime);
            return null;
        }
        failedMtime.remove(f);
        h = new Handle(s, f, mtime);
        if (loaded.size() > 256) loaded.values().removeIf(r -> r.get() == null);
        loaded.put(f, new SoftReference<>(h));
        return h;
    }

    /** Clears the private schematic cache (e.g. on world disconnect). */
    public void clearPrivateCache() {
        loaded.clear();
        failedMtime.clear();
    }

    /** The description stored in the file's metadata ("" when none), read through the private cache; null when unreadable. */
    public String description(Path file) {
        Handle h = loadPrivate(file);
        if (h == null) return null;
        String d = h.schematic.getMetadata().getDescription();
        return d == null ? "" : d;
    }

    /**
     * The non-air blocks of a schematic by block id ({@code stone}, or {@code namespace:id} outside minecraft), over all
     * sub-regions. Reads only the loaded schematic, so it may run off the client thread once the handle is loaded.
     */
    public static java.util.Map<String, Long> blockCounts(Handle h) {
        return blockCounts(h.schematic);
    }

    /**
     * The non-air blocks of a schematic by block id ({@code stone}, or {@code namespace:id} outside minecraft), over all
     * sub-regions. Reads only the loaded schematic, so it may run off the client thread.
     */
    public static java.util.Map<String, Long> blockCounts(LitematicaSchematic s) {
        java.util.Map<String, Long> out = new java.util.HashMap<>();
        for (SchematicInfo.Region r : regionsOf(s)) {
            fi.dy.masa.litematica.schematic.container.LitematicaBlockStateContainer c = s.getSubRegionContainer(r.name());
            if (c == null) continue;
            net.minecraft.core.Vec3i sz = c.getSize();
            long volume = (long) Math.abs(sz.getX()) * Math.abs(sz.getY()) * Math.abs(sz.getZ());
            fi.dy.masa.litematica.schematic.container.LitematicaBitArray arr = c.getArray();
            fi.dy.masa.litematica.schematic.container.ILitematicaBlockStatePalette pal = c.getPalette();
            long[] counts = new long[Math.max(pal.getPaletteSize(), 1) + 1];
            for (long i = 0; i < volume; i++) {
                int id = arr.getAt(i);
                if (id >= 0 && id < counts.length) counts[id]++;
            }
            java.util.Map<net.minecraft.world.level.block.Block, long[]> n = new java.util.HashMap<>();
            for (int id = 0; id < counts.length; id++) {
                if (counts[id] == 0) continue;
                net.minecraft.world.level.block.state.BlockState st = pal.getBlockState(id);
                if (st == null || st.isAir()) continue;
                n.computeIfAbsent(st.getBlock(), k -> new long[1])[0] += counts[id];
            }
            for (var e : n.entrySet()) {
                var key = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(e.getKey());
                String id = "minecraft".equals(key.getNamespace()) ? key.getPath() : key.toString();
                out.merge(id, e.getValue()[0], Long::sum);
            }
        }
        return out;
    }

    /** The enclosing size of the schematic: its total size, else the box around its sub-regions. */
    public Vec3i size(Handle h) {
        net.minecraft.core.Vec3i t = h.schematic.getTotalSize();
        if (t != null && t.getX() != 0 && t.getY() != 0 && t.getZ() != 0) return new Vec3i(Math.abs(t.getX()), Math.abs(t.getY()), Math.abs(t.getZ()));
        int[] min = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE}, max = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        for (SchematicInfo.Region r : regionsOf(h.schematic)) {
            min[0] = Math.min(min[0], r.box().min().x()); max[0] = Math.max(max[0], r.box().maxExclusive().x());
            min[1] = Math.min(min[1], r.box().min().y()); max[1] = Math.max(max[1], r.box().maxExclusive().y());
            min[2] = Math.min(min[2], r.box().min().z()); max[2] = Math.max(max[2], r.box().maxExclusive().z());
        }
        if (min[0] == Integer.MAX_VALUE) return new Vec3i(1, 1, 1);
        return new Vec3i(max[0] - min[0], max[1] - min[1], max[2] - min[2]);
    }

    public static java.util.List<SchematicInfo.Region> regionsOf(LitematicaSchematic s) {
        if (s == null) return java.util.List.of();
        java.util.List<SchematicInfo.Region> out = new java.util.ArrayList<>();
        Map<String, BlockPos> sizes = s.getAreaSizes();
        for (var a : s.getAreaPositions().entrySet()) {
            BlockPos p = a.getValue(), sz = sizes.get(a.getKey());
            if (sz == null) continue;
            int[] pp = {p.getX(), p.getY(), p.getZ()}, ss = {sz.getX(), sz.getY(), sz.getZ()};
            int[] lo = new int[3], hi = new int[3];
            for (int i = 0; i < 3; i++) {
                int end = ss[i] >= 0 ? pp[i] + ss[i] - 1 : pp[i] + ss[i] + 1;
                lo[i] = Math.min(pp[i], end);
                hi[i] = Math.max(pp[i], end) + 1;
            }
            out.add(new SchematicInfo.Region(a.getKey(), new dev.vitruvius.editor.core.Box(new Vec3i(lo[0], lo[1], lo[2]), new Vec3i(hi[0], hi[1], hi[2]))));
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------ placements

    @Override
    public String create(Path file, Vec3i origin, Rot rot, Mirror mirror, String name, boolean enabled, boolean render, String preferredId) {
        Handle h = loadSchematic(file);
        if (h == null) return null;
        UUID id = null;
        if (preferredId != null) {
            try {
                UUID u = UUID.fromString(preferredId);
                if (!byId.containsKey(u.toString()) && find(u.toString()) == null) id = u;
            } catch (IllegalArgumentException e) {
                // not a UUID: a fresh one is used
            }
        }
        if (id == null) id = UUID.randomUUID();
        SchematicPlacementManager mgr = DataManager.getSchematicPlacementManager();
        SchematicPlacement p = SchematicPlacement.createFor(h.schematic, new BlockPos(origin.x(), origin.y(), origin.z()), name, enabled, render, id);
        p.setRotation(toMc(rot), QUIET);
        p.setMirror(toMc(mirror), QUIET);
        SchematicPlacement selected = mgr.getSelectedSchematicPlacement();
        mgr.addSchematicPlacement(p, false);
        // adding selects the new placement when none was selected; the editor must not take the selection
        if (mgr.getSelectedSchematicPlacement() != selected) mgr.setSelectedSchematicPlacement(selected);
        byId.put(id.toString(), p);
        return id.toString();
    }

    /** The Litematica {@code SchematicPlacement} behind a hash id (opaque for callers that drive other mods by reflection), or null. */
    public Object placementObject(String hashId) {
        return find(hashId);
    }

    /** The already-loaded {@code LitematicaSchematic} of a placement, or null. */
    public LitematicaSchematic placementSchematic(String hashId) {
        SchematicPlacement p = find(hashId);
        return p == null ? null : p.getSchematic();
    }

    @Override
    public void update(String hashId, Vec3i origin, Rot rot, Mirror mirror, boolean enabled, boolean render) {
        SchematicPlacement p = find(hashId);
        if (p == null) return;
        Rotation r = toMc(rot);
        net.minecraft.world.level.block.Mirror m = toMc(mirror);
        BlockPos at = new BlockPos(origin.x(), origin.y(), origin.z());
        // Litematica ignores a move or turn of a locked placement. Syncmatica locks every placement it shares or renders, so
        // after a share the editor's moves would silently do nothing and the object would jump back. The lock is lifted for
        // the change and put back (Syncmatica's own updates do the same).
        boolean locked = p.isLocked();
        if (locked) p.toggleLocked();
        try {
            if (p.getRotation() != r) p.setRotation(r, QUIET);
            if (p.getMirror() != m) p.setMirror(m, QUIET);
            if (!p.getOrigin().equals(at)) p.setOrigin(at, QUIET_STR);
        } finally {
            if (locked && !p.isLocked()) p.toggleLocked();
        }
        if (p.isEnabled() != enabled) p.setEnabled(enabled);
        if (p.isRenderingEnabled() != render) p.setRenderSchematic(render);
    }

    @Override
    public void remove(String hashId) {
        SchematicPlacement p = byId.remove(hashId);
        if (p == null) p = find(hashId);
        if (p == null) return;
        DataManager.getSchematicPlacementManager().removeSchematicPlacement(p, false);
    }

    @Override
    public PlacementState read(String hashId) {
        SchematicPlacement p = find(hashId);
        if (p == null) return null;
        BlockPos o = p.getOrigin();
        Path file = p.getSchematicFile();
        return new PlacementState(file == null ? null : file.toAbsolutePath().normalize(), new Vec3i(o.getX(), o.getY(), o.getZ()),
                fromMc(p.getRotation()), fromMc(p.getMirror()), p.isEnabled(), p.isRenderingEnabled(), p.getName());
    }

    @Override
    public Set<String> allHashIds() {
        byId.clear();
        Set<String> out = new HashSet<>();
        for (SchematicPlacement p : DataManager.getSchematicPlacementManager().getAllSchematicsPlacements()) {
            String id = p.getHashId().toString();
            byId.put(id, p);
            out.add(id);
        }
        return out;
    }

    @Override
    public void markRebuild(String hashId) {
        SchematicPlacement p = find(hashId);
        if (p != null) DataManager.getSchematicPlacementManager().markChunksForRebuild(p);
    }

    @Override
    public void copySubRegions(String fromId, String toId) {
        SchematicPlacement from = find(fromId), to = find(toId);
        if (from == null || to == null) return;
        Map<String, Boolean> states = new HashMap<>();
        for (SubRegionPlacement s : from.getAllSubRegionsPlacements()) states.put(s.getName(), s.isEnabled());
        for (SubRegionPlacement s : to.getAllSubRegionsPlacements()) {
            Boolean on = states.get(s.getName());
            if (on != null && on != s.isEnabled()) to.toggleSubRegionEnabled(s.getName(), QUIET);
        }
    }

    private SchematicPlacement find(String hashId) {
        SchematicPlacement p = byId.get(hashId);
        if (p != null) return p;
        for (SchematicPlacement q : DataManager.getSchematicPlacementManager().getAllSchematicsPlacements()) {
            if (q.getHashId().toString().equals(hashId)) {
                byId.put(hashId, q);
                return q;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------------------------------ mapping

    public static Rotation toMc(Rot r) {
        return dev.vitruvius.Compat.blockRotation(r);
    }

    static Rot fromMc(Rotation r) {
        return switch (r) {
            case NONE -> Rot.NONE;
            case CLOCKWISE_90 -> Rot.CW_90;
            case CLOCKWISE_180 -> Rot.CW_180;
            case COUNTERCLOCKWISE_90 -> Rot.CCW_90;
        };
    }

    public static net.minecraft.world.level.block.Mirror toMc(Mirror m) {
        return switch (m) {
            case NONE -> net.minecraft.world.level.block.Mirror.NONE;
            case LEFT_RIGHT -> net.minecraft.world.level.block.Mirror.LEFT_RIGHT;
            case FRONT_BACK -> net.minecraft.world.level.block.Mirror.FRONT_BACK;
        };
    }

    static Mirror fromMc(net.minecraft.world.level.block.Mirror m) {
        return switch (m) {
            case NONE -> Mirror.NONE;
            case LEFT_RIGHT -> Mirror.LEFT_RIGHT;
            case FRONT_BACK -> Mirror.FRONT_BACK;
        };
    }
}
