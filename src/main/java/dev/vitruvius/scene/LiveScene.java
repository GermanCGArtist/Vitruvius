package dev.vitruvius.scene;

import dev.vitruvius.editor.core.*;
import dev.vitruvius.editor.workbench.SignTextData;
import dev.vitruvius.schematic.BlockPaletteGrid;
import dev.vitruvius.schematic.SchematicRegion;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Live in-memory scene composition engine. Evaluates transforms, arrays, Booleans
 * ({@code difference} / {@code intersect}), front-order priority trims, linked assemblies,
 * and HDA procedural assemblies directly in memory with incremental {@code 16x16x16} section
 * dirty tracking — never writing derived {@code .litematic} files to disk.
 */
public final class LiveScene {
    @FunctionalInterface
    public interface BlockConsumer {
        void accept(int wx, int wy, int wz, String blockState);
    }

    private static final LiveScene SHARED = new LiveScene();

    public static LiveScene shared() {
        return SHARED;
    }

    /** A parsed sign face located inside a {@code 16x16x16} section along with its owning node ID. */
    public record SectionSign(SignTextData.Label label, UUID ownerId, String placementId) {}

    private final Map<String, LivePlacement> placements = new LinkedHashMap<>();
    private final SectionGrid grid = new SectionGrid();
    private final Map<Long, BitSet> dimmedSections = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<Long, Set<UUID>> sectionOwners = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<Long, UUID[]> sectionVoxelOwners = new java.util.concurrent.ConcurrentHashMap<>();
    private Set<UUID> foregroundOwners;
    private final Set<Long> pendingEmphasis = new LinkedHashSet<>();

    public synchronized boolean visibleSign(SectionSign sign) {
        var p = placements.get(sign.placementId());
        return p != null && p.enabled() && p.render() && componentVisible(p.id())
                && Objects.equals(sign.ownerId(),p.ownerId());
    }
    // Keep component meshes resident even while hidden. Only grouped sections need an ownership array.
    private final Set<String> components=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Set<String> hiddenComponents=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Map<Long,String[]> sectionComponents=new java.util.concurrent.ConcurrentHashMap<>();
    private final AtomicLong visibilityVersion=new AtomicLong();

    public long visibilityVersion(){return visibilityVersion.get();}
    public boolean hasHiddenComponents(){return !hiddenComponents.isEmpty();}
    public boolean componentVisible(String id){return id==null || !hiddenComponents.contains(id);}
    public synchronized void component(String id,boolean visible){
        boolean added=components.add(id);
        boolean changed=visible?hiddenComponents.remove(id):hiddenComponents.add(id);
        if(added && placements.containsKey(id)){
            reevaluateBox(placements.get(id).worldBox());
            gridDirty(placements.get(id).worldBox());
        }
        if(changed || added){
            visibilityVersion.incrementAndGet();
            version.incrementAndGet();
        }
    }

    private void gridDirty(Box b){
        for(int x=b.min().x()>>4;x<=(b.maxExclusive().x()-1)>>4;x++)
            for(int y=b.min().y()>>4;y<=(b.maxExclusive().y()-1)>>4;y++)
                for(int z=b.min().z()>>4;z<=(b.maxExclusive().z()-1)>>4;z++)
                    grid.markDirty(sectionKey(x,y,z));
    }

    public Set<String> componentsIn(long key){
        var ids=sectionComponents.get(key);
        if(ids==null) return Set.of();
        var result=new HashSet<String>();
        for(String id:ids) if(id!=null) result.add(id);
        return result;
    }

    private String componentAt(int x,int y,int z){
        var ids=sectionComponents.get(sectionKey(x>>4,y>>4,z>>4));
        return ids==null?null:ids[((y&15)<<8)|((z&15)<<4)|(x&15)];
    }

    public void meshBlocks(int sx,int sy,int sz,String component,BlockConsumer consumer){
        if(!renderingEnabled) return;
        var ids=sectionComponents.get(sectionKey(sx,sy,sz));
        if(ids==null && component==null){grid.forEachBlock(sx,sy,sz,consumer);return;}
        if(ids!=null) grid.forEachBlock(sx,sy,sz,(x,y,z,b)->{
            if(Objects.equals(component,ids[((y&15)<<8)|((z&15)<<4)|(x&15)])) consumer.accept(x,y,z,b);
        });
    }

    /** Restricts emphasis in the editor while keeping the composed world and surface queries intact. */
    public synchronized void emphasizeOwners(Set<UUID> owners) {
        if (Objects.equals(foregroundOwners, owners)) return;
        var before = foregroundOwners;
        foregroundOwners = owners == null ? null : Set.copyOf(owners);
        sectionOwners.forEach((key,ids) -> {
            for (var id : ids) {
                if ((before == null || before.contains(id)) != (owners == null || owners.contains(id))) {
                    pendingEmphasis.add(key);
                    break;
                }
            }
        });
        drainEmphasis();
    }

    public synchronized void drainEmphasis() {
        if (pendingEmphasis.isEmpty()) return;
        List<LivePlacement> active = null;
        var it = pendingEmphasis.iterator();
        for (int i=0; i<16 && it.hasNext(); i++) {
            long key = it.next();
            it.remove();
            var ids = sectionOwners.get(key);
            if (ids == null) continue;
            int x=SectionGrid.sectionX(key), y=SectionGrid.sectionY(key), z=SectionGrid.sectionZ(key);
            if (ids.size()==1) {
                if (foregroundOwners==null || foregroundOwners.containsAll(ids)) dimmedSections.remove(key);
                else {
                    BitSet bits = new BitSet(4096);
                    grid.forEachBlock(x,y,z,(wx,wy,wz,state)->bits.set(SectionGrid.localIndex(wx,wy,wz)));
                    dimmedSections.put(key,bits);
                }
            } else {
                if (active==null) active=activePlacements();
                evaluateSection(x,y,z,active);
            }
            grid.markDirty(key);
        }
        version.incrementAndGet();
    }

    public boolean dimmedAt(int x, int y, int z) {
        BitSet bits = dimmedSections.get(SectionGrid.sectionKey(x >> 4, y >> 4, z >> 4));
        return bits != null && bits.get(SectionGrid.localIndex(x, y, z));
    }

    public BitSet dimmedBlocks(int sx, int sy, int sz) {
        BitSet bits = dimmedSections.get(SectionGrid.sectionKey(sx, sy, sz));
        return bits == null ? new BitSet() : (BitSet) bits.clone();
    }

    /** Returns the immutable set of {@code ownerId}s contributing at least one non-air block to section {@code (sx,sy,sz)}. */
    public Set<UUID> ownerIdsInSection(int sx, int sy, int sz) {
        Set<UUID> owners = sectionOwners.get(SectionGrid.sectionKey(sx, sy, sz));
        return owners == null ? Set.of() : owners;
    }

    /** Returns the exact owning node UUID of the winning non-air voxel at {@code (x,y,z)}, or null if air/empty. */
    public UUID ownerIdAt(int x, int y, int z) {
        if (BlockPaletteGrid.isAir(blockStateAt(x, y, z))) return null;
        long key = SectionGrid.sectionKey(x >> 4, y >> 4, z >> 4);
        Set<UUID> owners = sectionOwners.get(key);
        if (owners == null || owners.isEmpty()) return null;
        if (owners.size() == 1) return owners.iterator().next();
        UUID[] voxelOwners = sectionVoxelOwners.get(key);
        return voxelOwners == null ? null : voxelOwners[SectionGrid.localIndex(x, y, z)];
    }

    /**
     * Extracts all visible signs with text located inside section {@code (sx,sy,sz)}, using the
     * evaluated transformed block state so rotated and mirrored signs face the right direction.
     */
    public synchronized List<SectionSign> signLabelsInSection(int sx, int sy, int sz) {
        if (!renderingEnabled) return List.of();
        int baseX = sx << 4, baseY = sy << 4, baseZ = sz << 4;
        Box secBox = new Box(new Vec3i(baseX, baseY, baseZ), new Vec3i(baseX + 16, baseY + 16, baseZ + 16));
        List<LivePlacement> activeSorted = activePlacements();
        List<SectionSign> out = null;
        Set<Vec3i> seen = null;
        for (LivePlacement p : activeSorted) {
            if (!p.worldBox().intersect(secBox).isPresent()) continue;
            for (SchematicRegion region : p.schematic().regions().values()) {
                if (p.disabledRegions().contains(region.name())) continue;
                List<CompoundTag> bes = region.blockEntities();
                if (bes.isEmpty()) continue;
                for (CompoundTag be : bes) {
                    int lx = be.getIntOr("x", 0) + region.posX();
                    int ly = be.getIntOr("y", 0) + region.posY();
                    int lz = be.getIntOr("z", 0) + region.posZ();
                    Vec3i w = p.transform().apply(new Vec3i(lx, ly, lz));
                    if ((w.x() >> 4) != sx || (w.y() >> 4) != sy || (w.z() >> 4) != sz) continue;
                    if (seen != null && seen.contains(w)) continue;
                    if (isCutByBooleans(w.x(), w.y(), w.z(), p)) continue;
                    String state = p.rawBlockAt(w.x(), w.y(), w.z());
                    if (BlockPaletteGrid.isAir(state)) continue;
                    SignTextData.Label label = SignTextData.extract(w, state, be);
                    if (label == null) continue;
                    if (seen == null) seen = new HashSet<>();
                    seen.add(w);
                    if (out == null) out = new ArrayList<>();
                    out.add(new SectionSign(label, p.ownerId(), p.id()));
                }
            }
        }
        return out == null ? List.of() : List.copyOf(out);
    }
    private final AtomicLong version = new AtomicLong(1L);
    private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
    private volatile boolean renderingEnabled = true;

    public LiveScene() {}

    public long version() {
        return version.get();
    }

    public boolean isRenderingEnabled() {
        return renderingEnabled;
    }

    public void setRenderingEnabled(boolean enabled) {
        if (this.renderingEnabled == enabled) return;
        this.renderingEnabled = enabled;
        synchronized (this) {
            for (long key : grid.populatedSections()) {
                grid.markDirty(key);
            }
            version.incrementAndGet();
        }
        notifyListeners();
    }

    public void addChangeListener(Runnable listener) {
        if (listener != null) listeners.addIfAbsent(listener);
    }

    public void removeChangeListener(Runnable listener) {
        listeners.remove(listener);
    }

    public static long sectionKey(int sx, int sy, int sz) {
        return SectionGrid.sectionKey(sx, sy, sz);
    }

    public Set<Long> dirtySections() {
        return grid.dirtySections();
    }

    public void clearDirtySection(long sectionKey) {
        grid.clearDirty(sectionKey);
    }

    public Set<Long> populatedSections() {
        if (!renderingEnabled) return Set.of();
        return grid.populatedSections();
    }

    public String blockStateAt(int x, int y, int z) {
        if (!renderingEnabled) return BlockPaletteGrid.AIR;
        return hiddenComponents.isEmpty() || componentVisible(componentAt(x,y,z))?grid.get(x,y,z):BlockPaletteGrid.AIR;
    }

    /** The evaluated block, also while the blocks are not drawn ({@link #blockStateAt} says air then). */
    public String evaluatedBlockAt(int x, int y, int z) {
        return hiddenComponents.isEmpty() || componentVisible(componentAt(x,y,z))?grid.get(x,y,z):BlockPaletteGrid.AIR;
    }

    public void forEachBlockInSection(int sx, int sy, int sz, BlockConsumer consumer) {
        if (!renderingEnabled || consumer == null) return;
        if(hiddenComponents.isEmpty()) grid.forEachBlock(sx,sy,sz,consumer);
        else grid.forEachBlock(sx,sy,sz,(x,y,z,b)->{
            if(componentVisible(componentAt(x,y,z))) consumer.accept(x,y,z,b);
        });
    }

    public synchronized LivePlacement placement(String id) {
        return placements.get(id);
    }

    public synchronized Collection<LivePlacement> placements() {
        return List.copyOf(placements.values());
    }

    public synchronized Set<String> placementIds() {
        return Set.copyOf(placements.keySet());
    }

    public void putPlacement(LivePlacement placement) {
        Objects.requireNonNull(placement, "placement");
        synchronized (this) {
            LivePlacement prev = placements.get(placement.id());
            if (prev != null && sameEffectivePlacement(prev, placement)) {
                dev.vitruvius.perf.PerfMonitor.get().incCounter(dev.vitruvius.perf.PerfCounter.MESH_SECTIONS_REUSED);
                return;
            }
            placements.put(placement.id(), placement);
            Box affected = prev == null ? placement.worldBox() : prev.worldBox().union(placement.worldBox());
            reevaluateBox(affected);
            version.incrementAndGet();
        }
        notifyListeners();
    }

    private static boolean sameEffectivePlacement(LivePlacement a, LivePlacement b) {
        if (a == b) return true;
        if (a.isDraft() != b.isDraft()) return false;
        boolean sameContent = a.schematic() == b.schematic()
                || (a.contentFingerprint() != null && a.contentFingerprint().equals(b.contentFingerprint()));
        return sameContent
                && a.transform().equals(b.transform())
                && a.enabled() == b.enabled()
                && a.render() == b.render()
                && a.frontOrder() == b.frontOrder()
                && Objects.equals(a.ownerId(), b.ownerId())
                && a.booleans().equals(b.booleans())
                && a.disabledRegions().equals(b.disabledRegions());
    }

    public void removePlacement(String id) {
        if (id == null) return;
        synchronized (this) {
            components.remove(id);
            hiddenComponents.remove(id);
            LivePlacement prev = placements.remove(id);
            if (prev == null) return;
            reevaluateBox(prev.worldBox());
            version.incrementAndGet();
        }
        notifyListeners();
    }

    public void clear() {
        synchronized (this) {
            placements.clear();
            grid.clear();
            components.clear();
            hiddenComponents.clear();
            sectionComponents.clear();
            dimmedSections.clear();
            sectionOwners.clear();
            sectionVoxelOwners.clear();
            pendingEmphasis.clear();
            foregroundOwners = null;
            version.incrementAndGet();
        }
        notifyListeners();
    }

    /**
     * Atomically replaces all placements (used by {@code Scene} / {@code Reconciler} sync)
     * and only marks/re-evaluates sections whose bounds changed or whose placements changed.
     */
    public void replaceAll(Collection<LivePlacement> nextPlacements) {
        synchronized (this) {
            Box affected = new Box(Vec3i.ZERO, Vec3i.ZERO);
            for (LivePlacement p : placements.values()) {
                affected = affected.union(p.worldBox());
            }
            placements.clear();
            if (nextPlacements != null) {
                for (LivePlacement p : nextPlacements) {
                    placements.put(p.id(), p);
                    affected = affected.union(p.worldBox());
                }
            }
            reevaluateBox(affected);
            version.incrementAndGet();
        }
        notifyListeners();
    }

    /**
     * Updates Boolean/front-order rules for an existing placement and re-evaluates its box.
     */
    public void updatePlacementRules(String id, int frontOrder, UUID ownerId, List<LivePlacement.BooleanRule> booleans) {
        synchronized (this) {
            LivePlacement prev = placements.get(id);
            if (prev == null) return;
            LivePlacement next = prev.withRules(frontOrder, ownerId, booleans);
            placements.put(id, next);
            reevaluateBox(next.worldBox());
            version.incrementAndGet();
        }
        notifyListeners();
    }

    public LiveBlockView view(Box bounds) {
        Box b = bounds == null ? new Box(Vec3i.ZERO, Vec3i.ZERO) : bounds;
        long ver = version();
        return new LiveBlockView() {
            @Override
            public String blockStateAt(int x, int y, int z) {
                return LiveScene.this.blockStateAt(x, y, z);
            }

            @Override
            public Box bounds() {
                return b;
            }

            @Override
            public long version() {
                return ver;
            }
        };
    }

    public synchronized List<Box> blockEntityPlaceholders() {
        if (!renderingEnabled) return List.of();
        List<Box> out = new ArrayList<>();
        for (LivePlacement p : placements.values()) {
            if (!p.isActive()) continue;
            for (SchematicRegion region : p.schematic().regions().values()) {
                if (p.disabledRegions().contains(region.name())) continue;
                for (CompoundTag be : region.blockEntities()) {
                    int lx = be.getIntOr("x", 0) + region.posX();
                    int ly = be.getIntOr("y", 0) + region.posY();
                    int lz = be.getIntOr("z", 0) + region.posZ();
                    Vec3i w = p.transform().apply(new Vec3i(lx, ly, lz));
                    out.add(new Box(w, w.add(new Vec3i(1, 1, 1))));
                }
            }
        }
        return out;
    }

    public synchronized List<Box> entityPlaceholders() {
        if (!renderingEnabled) return List.of();
        List<Box> out = new ArrayList<>();
        for (LivePlacement p : placements.values()) {
            if (!p.isActive()) continue;
            for (SchematicRegion region : p.schematic().regions().values()) {
                if (p.disabledRegions().contains(region.name())) continue;
                for (CompoundTag entity : region.entities()) {
                    ListTag pos = entity.getListOrEmpty("Pos");
                    if (pos.size() < 3) continue;
                    int lx = (int) Math.floor(pos.getDoubleOr(0, 0.0)) + region.posX();
                    int ly = (int) Math.floor(pos.getDoubleOr(1, 0.0)) + region.posY();
                    int lz = (int) Math.floor(pos.getDoubleOr(2, 0.0)) + region.posZ();
                    Vec3i w = p.transform().apply(new Vec3i(lx, ly, lz));
                    out.add(new Box(w, w.add(new Vec3i(1, 1, 1))));
                }
            }
        }
        return out;
    }

    private final ThreadLocal<Set<Long>> batch = new ThreadLocal<>();

    /** Coalesce the client tick's removals, creations and rule changes. Background loads
     * still publish independently, without holding the scene lock during file resolution. */
    public void batchUpdates(Runnable changes) {
        if (batch.get() != null) {
            changes.run();
            return;
        }
        Set<Long> dirty = new LinkedHashSet<>();
        batch.set(dirty);
        try {
            changes.run();
        } finally {
            batch.remove();
            if (!dirty.isEmpty()) {
                synchronized (this) {
                    var active = activePlacements();
                    for (long key : dirty)
                        evaluateSection(SectionGrid.sectionX(key),SectionGrid.sectionY(key),SectionGrid.sectionZ(key),active);
                    version.incrementAndGet();
                }
                notifyListeners();
            }
        }
    }

    private void reevaluateBox(Box box) {
        if (box == null || box.volume() <= 0) return;
        int minSx = Math.floorDiv(box.min().x(), 16);
        int minSy = Math.floorDiv(box.min().y(), 16);
        int minSz = Math.floorDiv(box.min().z(), 16);
        int maxSx = Math.floorDiv(box.maxExclusive().x() - 1, 16);
        int maxSy = Math.floorDiv(box.maxExclusive().y() - 1, 16);
        int maxSz = Math.floorDiv(box.maxExclusive().z() - 1, 16);

        var dirty = batch.get();
        List<LivePlacement> activeSorted = dirty == null ? activePlacements() : null;

        for (int sy = minSy; sy <= maxSy; sy++) {
            for (int sz = minSz; sz <= maxSz; sz++) {
                for (int sx = minSx; sx <= maxSx; sx++) {
                    if (dirty != null) dirty.add(sectionKey(sx,sy,sz));
                    else evaluateSection(sx, sy, sz, activeSorted);
                }
            }
        }
    }

    private List<LivePlacement> activePlacements() {
        List<LivePlacement> active = new ArrayList<>();
        for (LivePlacement placement : placements.values()) if (placement.isActive()) active.add(placement);
        active.sort((a, b) -> FrontOrder.compare(a.frontOrder(), a.ownerId(), b.frontOrder(), b.ownerId()));
        return active;
    }

    private void evaluateSection(int sx, int sy, int sz, List<LivePlacement> activeSorted) {
        long key = SectionGrid.sectionKey(sx, sy, sz);
        int baseX = sx << 4;
        int baseY = sy << 4;
        int baseZ = sz << 4;
        Box secBox = new Box(new Vec3i(baseX, baseY, baseZ), new Vec3i(baseX + 16, baseY + 16, baseZ + 16));

        List<LivePlacement> candidates = new ArrayList<>();
        for (LivePlacement p : activeSorted) {
            if (p.worldBox().intersect(secBox).isPresent()) {
                candidates.add(p);
            }
        }
        if (candidates.isEmpty()) {
            sectionComponents.remove(key);
            dimmedSections.remove(key);
            sectionOwners.remove(key);
            sectionVoxelOwners.remove(key);
            grid.setSection(key, null);
            return;
        }

        // Visit only occupied region extents, in front order. This also handles overlapping
        // road components without inverse-transforming each voxel for every candidate.
        if (candidates.stream().allMatch(p -> p.booleans().isEmpty()
                && p.transform().rot() == Rot.NONE && p.transform().mirror() == Mirror.NONE)) {
            evaluateUnrotatedSection(key,baseX,baseY,baseZ,candidates);
            return;
        }

        BitSet dimmed = null;
        String[] result = null;
        String[] parts=null;
        UUID[] voxelOwners = null;
        Set<UUID> owners = null;
        for (int ly = 0; ly < 16; ly++) {
            int wy = baseY + ly;
            for (int lz = 0; lz < 16; lz++) {
                int wz = baseZ + lz;
                for (int lx = 0; lx < 16; lx++) {
                    int wx = baseX + lx;
                    int voxel = (ly << 8) | (lz << 4) | lx;
                    for (LivePlacement placement : candidates) {
                        String raw = placement.rawBlockAt(wx, wy, wz);
                        if (BlockPaletteGrid.isAir(raw) || isCutByBooleans(wx, wy, wz, placement)) continue;
                        if (result == null) result = new String[4096];
                        result[voxel] = raw;
                        if (voxelOwners == null) voxelOwners = new UUID[4096];
                        voxelOwners[voxel] = placement.ownerId();
                        if(components.contains(placement.id())){
                            if(parts==null) parts=new String[4096];
                            parts[voxel]=placement.id();
                        }
                        if (owners == null) owners = new HashSet<>();
                        owners.add(placement.ownerId());
                        if (foregroundOwners != null && !foregroundOwners.contains(placement.ownerId())) {
                            if (dimmed == null) dimmed = new BitSet(4096);
                            dimmed.set(voxel);
                        }
                        break;
                    }
                }
            }
        }
        if (dimmed == null) dimmedSections.remove(key);
        else dimmedSections.put(key, dimmed);
        if(parts==null) sectionComponents.remove(key);
        else sectionComponents.put(key,parts);
        if (owners == null) {
            sectionOwners.remove(key);
            sectionVoxelOwners.remove(key);
        } else {
            sectionOwners.put(key, Set.copyOf(owners));
            if (owners.size() > 1 && voxelOwners != null) sectionVoxelOwners.put(key, voxelOwners);
            else sectionVoxelOwners.remove(key);
        }
        grid.setSection(key, result);
    }

    private void evaluateUnrotatedSection(long key, int baseX, int baseY, int baseZ, List<LivePlacement> candidates) {
        String[] result = null, parts = null;
        UUID[] voxelOwners = null;
        BitSet dimmed = null;
        Set<UUID> owners = new HashSet<>();
        for (LivePlacement p : candidates) {
            Vec3i pos = p.transform().pos();
            int ox = pos.x(), oy = pos.y(), oz = pos.z();
            boolean shouldDim = foregroundOwners != null && !foregroundOwners.contains(p.ownerId());
            boolean grouped = components.contains(p.id());
            boolean contributed = false;
            for (SchematicRegion region : p.schematic().regions().values()) {
                if (p.disabledRegions().contains(region.name())) continue;
                BlockPaletteGrid rGrid = region.blocks();
                int rBaseX = ox + region.posX();
                int rBaseY = oy + region.posY();
                int rBaseZ = oz + region.posZ();

                int startX = Math.max(baseX, rBaseX);
                int startY = Math.max(baseY, rBaseY);
                int startZ = Math.max(baseZ, rBaseZ);
                int endX = Math.min(baseX + 16, rBaseX + rGrid.sizeX());
                int endY = Math.min(baseY + 16, rBaseY + rGrid.sizeY());
                int endZ = Math.min(baseZ + 16, rBaseZ + rGrid.sizeZ());
                if (startX >= endX || startY >= endY || startZ >= endZ) continue;

                for (int wy = startY; wy < endY; wy++) {
                    int ly = wy - baseY;
                    int ry = wy - rBaseY;
                    int yOff = ly << 8;
                    for (int wz = startZ; wz < endZ; wz++) {
                        int lz = wz - baseZ;
                        int rz = wz - rBaseZ;
                        int yzOff = yOff | (lz << 4);
                        for (int wx = startX; wx < endX; wx++) {
                            int voxel = yzOff | (wx - baseX);
                            if (result != null && result[voxel] != null) continue;
                            String raw = rGrid.get(wx - rBaseX, ry, rz);
                            if (BlockPaletteGrid.isAir(raw)) continue;
                            if (result == null) result = new String[4096];
                            result[voxel] = raw;
                            if (voxelOwners == null) voxelOwners = new UUID[4096];
                            voxelOwners[voxel] = p.ownerId();
                            contributed = true;
                            if (grouped) {
                                if (parts == null) parts = new String[4096];
                                parts[voxel] = p.id();
                            }
                            if (shouldDim) {
                                if (dimmed == null) dimmed = new BitSet(4096);
                                dimmed.set(voxel);
                            }
                        }
                    }
                }
            }

            if (contributed) owners.add(p.ownerId());
        }
        if (parts == null) sectionComponents.remove(key);
        else sectionComponents.put(key,parts);
        if (dimmed == null) dimmedSections.remove(key);
        else dimmedSections.put(key, dimmed);
        if (result == null) {
            sectionOwners.remove(key);
            sectionVoxelOwners.remove(key);
        } else {
            sectionOwners.put(key, Set.copyOf(owners));
            if (owners.size() > 1 && voxelOwners != null) sectionVoxelOwners.put(key, voxelOwners);
            else sectionVoxelOwners.remove(key);
        }
        grid.setSection(key, result);
    }

    private boolean isCutByBooleans(int wx, int wy, int wz, LivePlacement p) {
        for (LivePlacement.BooleanRule rule : p.booleans()) {
            boolean hitTarget = false;
            for (String targetId : rule.targetPlacementIds()) {
                LivePlacement target = placements.get(targetId);
                if (target != null && target.solidAt(wx, wy, wz)) {
                    hitTarget = true;
                    break;
                }
            }
            if (rule.op() == BooleanModifier.Op.DIFFERENCE && hitTarget) return true;
            if (rule.op() == BooleanModifier.Op.INTERSECT && !hitTarget) return true;
        }
        return false;
    }

    private void notifyListeners() {
        if (batch.get() != null) return;
        for (Runnable r : listeners) {
            try {
                r.run();
            } catch (Throwable t) {
                System.out.println("[Vitruvius] LiveScene listener failed: " + t);
            }
        }
    }
}
