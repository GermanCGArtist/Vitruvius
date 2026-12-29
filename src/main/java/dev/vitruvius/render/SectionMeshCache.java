package dev.vitruvius.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import dev.vitruvius.editor.ui.LayerView;
import dev.vitruvius.scene.LiveScene;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Persistent GPU VBO ({@link GpuBuffer}) cache for {@code 16x16x16} schematic sections.
 *
 * <p>Background threads build section-local block and diff vertex buffers off-thread, prioritized
 * nearest-to-camera; the render thread uploads them within a bounded per-frame time budget into
 * persistent RenderPearl {@link GpuBuffer}s (OpenGL + Vulkan).
 */
public final class SectionMeshCache {
    private static final int FULL_BRIGHT = 0x00F000F0;
    private static final float DIFF_INFLATE = 0.003f;
    private static final long BLOCK_UPLOAD_BUDGET_NS = 4_000_000L; // 4 ms/frame
    private static final long DIFF_UPLOAD_BUDGET_NS = 2_000_000L;  // 2 ms/frame
    private static final int MAX_UPLOADS_PER_FRAME = 64;
    private static final int MAX_DIFF_DISPATCH_PER_FRAME = 16;
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();

    /** Progress snapshot for the loading HUD. */
    public record Progress(String label, int done, int total) {
        public float fraction() {
            return total <= 0 ? 0f : Math.max(0f, Math.min(1f, (float) done / total));
        }
    }

    /** Raw CPU-built vertex buffer ready for one-time GPU upload. */
    public record CpuLayer(byte[] bytes, int indexCount) {
        public static final CpuLayer EMPTY = new CpuLayer(new byte[0], 0);
        public boolean isEmpty() { return indexCount <= 0 || bytes.length == 0; }
    }

    /** Persistent GPU vertex buffer for one render layer of one section. */
    public static final class GpuLayer implements AutoCloseable {
        public final GpuBuffer vbo;
        public final int indexCount;
        public final int byteLength;
        private final java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean();

        GpuLayer(GpuBuffer vbo, int indexCount, int byteLength) {
            this.vbo = vbo;
            this.indexCount = indexCount;
            this.byteLength = byteLength;
            if (byteLength > 0) {
                dev.vitruvius.perf.PerfMonitor.get().addCounter(dev.vitruvius.perf.PerfCounter.VRAM_BYTES, byteLength);
            }
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                if (byteLength > 0) {
                    dev.vitruvius.perf.PerfMonitor.get().addCounter(dev.vitruvius.perf.PerfCounter.VRAM_BYTES, -byteLength);
                }
                if (vbo != null && !vbo.isClosed()) {
                    vbo.close();
                }
            }
        }
    }

    /** Persistent GPU buffers for all layers of one {@code 16x16x16} section. */
    public static final class GpuSection implements AutoCloseable {
        public final long key;
        public final int sx, sy, sz;
        public final net.minecraft.world.phys.AABB bounds;
        public GpuLayer solid;
        public GpuLayer cutout;
        public GpuLayer translucent;
        public GpuLayer diffs;
        private long solidHash, cutoutHash, translucentHash, diffsHash;
        private boolean hasSolid, hasCutout, hasTranslucent, hasDiffsFlag;
        public final Map<String,GpuSection> components=new java.util.LinkedHashMap<>();
        private void clearComponents(){
            components.values().forEach(GpuSection::close);
            components.clear();
        }
        public volatile Set<UUID> ownerIds = Set.of();
        public volatile List<LiveScene.SectionSign> signs = List.of();

        GpuSection(long key, int sx, int sy, int sz) {
            this.key = key;
            this.sx = sx;
            this.sy = sy;
            this.sz = sz;
            double x0 = sx << 4;
            double y0 = sy << 4;
            double z0 = sz << 4;
            this.bounds = new net.minecraft.world.phys.AABB(x0, y0, z0, x0 + 16.0, y0 + 16.0, z0 + 16.0);
        }

        public boolean hasBlocks() {
            return !components.isEmpty() || solid != null || cutout != null || translucent != null;
        }

        public boolean hasDiffs() {
            return diffs != null;
        }

        void replaceBlocks(GpuLayer newSolid, GpuLayer newCutout, GpuLayer newTranslucent) {
            closeLayer(solid);
            closeLayer(cutout);
            closeLayer(translucent);
            this.solid = newSolid;
            this.cutout = newCutout;
            this.translucent = newTranslucent;
            this.hasSolid = newSolid != null;
            this.hasCutout = newCutout != null;
            this.hasTranslucent = newTranslucent != null;
            this.solidHash = this.cutoutHash = this.translucentHash = 0L;
        }

        void replaceBlocksFromCpu(GpuDevice device, CpuLayer sCpu, CpuLayer cCpu, CpuLayer tCpu) {
            boolean reusedAny = false;
            long sh = cpuLayerHash(sCpu);
            if (!matchesLayer(hasSolid, solidHash, sCpu, sh)) {
                closeLayer(solid);
                this.solid = uploadLayerCounted(device, "solid", sx, sy, sz, sCpu);
                this.hasSolid = this.solid != null;
                this.solidHash = sh;
            } else if (this.solid != null) {
                reusedAny = true;
            }
            long ch = cpuLayerHash(cCpu);
            if (!matchesLayer(hasCutout, cutoutHash, cCpu, ch)) {
                closeLayer(cutout);
                this.cutout = uploadLayerCounted(device, "cutout", sx, sy, sz, cCpu);
                this.hasCutout = this.cutout != null;
                this.cutoutHash = ch;
            } else if (this.cutout != null) {
                reusedAny = true;
            }
            long th = cpuLayerHash(tCpu);
            if (!matchesLayer(hasTranslucent, translucentHash, tCpu, th)) {
                closeLayer(translucent);
                this.translucent = uploadLayerCounted(device, "translucent", sx, sy, sz, tCpu);
                this.hasTranslucent = this.translucent != null;
                this.translucentHash = th;
            } else if (this.translucent != null) {
                reusedAny = true;
            }
            if (reusedAny) {
                dev.vitruvius.perf.PerfMonitor.get().incCounter(dev.vitruvius.perf.PerfCounter.MESH_SECTIONS_REUSED);
            }
        }

        void replaceDiffs(GpuLayer newDiffs) {
            closeLayer(diffs);
            this.diffs = newDiffs;
            this.hasDiffsFlag = newDiffs != null;
            this.diffsHash = 0L;
        }

        void replaceDiffsFromCpu(GpuDevice device, CpuLayer dCpu) {
            long dh = cpuLayerHash(dCpu);
            if (matchesLayer(hasDiffsFlag, diffsHash, dCpu, dh)) {
                if (this.diffs != null) {
                    dev.vitruvius.perf.PerfMonitor.get().incCounter(dev.vitruvius.perf.PerfCounter.MESH_SECTIONS_REUSED);
                }
                return;
            }
            closeLayer(diffs);
            this.diffs = uploadLayerCounted(device, "diff", sx, sy, sz, dCpu);
            this.hasDiffsFlag = this.diffs != null;
            this.diffsHash = dh;
        }

        private static boolean matchesLayer(boolean hasExisting, long existingHash, CpuLayer cpu, long cpuHash) {
            boolean cpuEmpty = cpu == null || cpu.isEmpty();
            if (cpuEmpty) return !hasExisting;
            return hasExisting && existingHash != 0L && existingHash == cpuHash;
        }

        @Override
        public void close() {
            closeLayer(solid);
            closeLayer(cutout);
            closeLayer(translucent);
            clearComponents();
            closeLayer(diffs);
            solid = cutout = translucent = diffs = null;
        }

        private static void closeLayer(GpuLayer layer) {
            if (layer != null) layer.close();
        }
    }

    private long visibilityVersion;
    private boolean lastHasHiddenComponents;
    private record Layers(CpuLayer solid,CpuLayer cutout,CpuLayer translucent){}
    private record PendingBlockUpload(
            long key, int sx, int sy, int sz,
            CpuLayer solid, CpuLayer cutout, CpuLayer translucent,
            Set<UUID> ownerIds,
            List<LiveScene.SectionSign> signs,Map<String,Layers> components
    ) {}

    private record PendingDiffUpload(long key, int sx, int sy, int sz, CpuLayer diff) {}

    private final Map<Long, GpuSection> sections = new ConcurrentHashMap<>();
    private final Set<Long> inFlight = ConcurrentHashMap.newKeySet();
    private final Set<Long> inFlightDiffs = ConcurrentHashMap.newKeySet();
    private final Set<Long> dirtyDiffs = ConcurrentHashMap.newKeySet();
    private final Set<Long> dirtyWorldSections = ConcurrentHashMap.newKeySet();
    private final ConcurrentLinkedQueue<PendingBlockUpload> pendingUploads = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<PendingDiffUpload> pendingDiffUploads = new ConcurrentLinkedQueue<>();

    private final ExecutorService executor = Executors.newFixedThreadPool(
            Math.max(2, Math.min(8, Math.max(2, Runtime.getRuntime().availableProcessors() - 2))),
            r -> {
                Thread t = new Thread(r, "vitruvius-vbo-builder");
                t.setDaemon(true);
                return t;
            }
    );

    private volatile long lastSceneVersion = -1L;
    private volatile LayerView lastLayerView;
    private volatile boolean lastShowDiffs;
    private volatile boolean pendingClear;

    private volatile int meshBatchTotal;
    private volatile int meshBatchDone;
    private volatile int diffBatchTotal;
    private volatile int diffBatchDone;

    public void invalidateAll() {
        pendingClear = true;
        dirtyDiffs.clear();
        dirtyWorldSections.clear();
        pendingUploads.clear();
        pendingDiffUploads.clear();
        meshBatchTotal = 0;
        meshBatchDone = 0;
        diffBatchTotal = 0;
        diffBatchDone = 0;
        lastSceneVersion = -1L;
        lastShowDiffs = false;
        lastHasHiddenComponents = false;
    }

    public void invalidateSection(long sectionKey) {
        dirtyDiffs.add(sectionKey);
        dirtyWorldSections.add(sectionKey);
    }

    public void onWorldBlockChanged(BlockPos pos) {
        if (pos == null) return;
        int sx = SectionPos.blockToSectionCoord(pos.getX());
        int sy = SectionPos.blockToSectionCoord(pos.getY());
        int sz = SectionPos.blockToSectionCoord(pos.getZ());
        invalidateWorldSection(sx, sy, sz);

        int lx = pos.getX() & 15;
        int ly = pos.getY() & 15;
        int lz = pos.getZ() & 15;
        if (lx == 0) invalidateDiffSection(sx - 1, sy, sz);
        else if (lx == 15) invalidateDiffSection(sx + 1, sy, sz);
        if (ly == 0) invalidateDiffSection(sx, sy - 1, sz);
        else if (ly == 15) invalidateDiffSection(sx, sy + 1, sz);
        if (lz == 0) invalidateDiffSection(sx, sy, sz - 1);
        else if (lz == 15) invalidateDiffSection(sx, sy, sz + 1);
    }

    public void invalidateWorldSection(int sx, int sy, int sz) {
        long key = LiveScene.sectionKey(sx, sy, sz);
        if (sections.containsKey(key)) {
            dirtyWorldSections.add(key);
            dirtyDiffs.add(key);
        }
    }

    public void invalidateDiffAt(BlockPos pos) {
        if (pos == null) return;
        long key = LiveScene.sectionKey(
                SectionPos.blockToSectionCoord(pos.getX()),
                SectionPos.blockToSectionCoord(pos.getY()),
                SectionPos.blockToSectionCoord(pos.getZ())
        );
        if (sections.containsKey(key)) {
            dirtyDiffs.add(key);
        }
    }

    public void invalidateDiffSection(int sx, int sy, int sz) {
        long key = LiveScene.sectionKey(sx, sy, sz);
        if (sections.containsKey(key)) {
            dirtyDiffs.add(key);
        }
    }

    /** Current meshing or diff-building progress for HUD display, or {@code null} when idle/tiny. */
    public Progress progress() {
        int mPending = inFlight.size() + pendingUploads.size();
        int mTotal = meshBatchTotal;
        if (mPending > 0 && mTotal >= 8) {
            return new Progress("Meshing schematic", Math.min(meshBatchDone, mTotal), mTotal);
        }
        int dPending = inFlightDiffs.size() + dirtyDiffs.size() + pendingDiffUploads.size();
        int dTotal = diffBatchTotal;
        if (dPending > 0 && dTotal >= 8) {
            return new Progress("Building diff overlay", Math.min(diffBatchDone, dTotal), dTotal);
        }
        return null;
    }

    public void sync(LiveScene scene, VitruviusLayerState layerState, Level level, boolean showDiffs) {
        sync(scene, layerState, level, showDiffs, 0.0, 0.0, 0.0);
    }

    /**
     * Render-thread sync: prunes removed sections, schedules off-thread block & diff VBO builds
     * prioritized nearest-to-camera, and uploads completed VBOs within per-frame time budgets.
     */
    public void sync(
            LiveScene scene,
            VitruviusLayerState layerState,
            Level level,
            boolean showDiffs,
            double camX,
            double camY,
            double camZ
    ) {
        if (pendingClear) {
            pendingClear = false;
            closeAllSections();
        }

        LayerView layers = layerState.read();
        boolean layersChanged = !layers.equals(lastLayerView);
        boolean diffsEnabledNow = showDiffs && !lastShowDiffs;
        lastShowDiffs = showDiffs;
        long sceneVer = scene.version();
        boolean hasHidden = scene.hasHiddenComponents();
        boolean hiddenModeChanged = hasHidden != lastHasHiddenComponents;
        if (hiddenModeChanged) {
            lastHasHiddenComponents = hasHidden;
        }
        if(visibilityVersion!=scene.visibilityVersion()){
            visibilityVersion=scene.visibilityVersion();
            if(showDiffs) dirtyDiffs.addAll(sections.keySet());
        }
        boolean sceneChanged = sceneVer != lastSceneVersion;

        if (diffsEnabledNow) {
            dirtyDiffs.addAll(sections.keySet());
        }

        var perf = dev.vitruvius.perf.PerfMonitor.get();
        if (layersChanged || sceneChanged || hiddenModeChanged) {
            if (layersChanged) perf.incCounter(dev.vitruvius.perf.PerfCounter.INVALIDATE_LAYER);
            else perf.incCounter(dev.vitruvius.perf.PerfCounter.INVALIDATE_SCENE);
            Set<Long> populated = scene.populatedSections();

            // Prune & close GPU buffers for sections no longer in LiveScene
            var it = sections.entrySet().iterator();
            while (it.hasNext()) {
                var e = it.next();
                if (!populated.contains(e.getKey())) {
                    e.getValue().close();
                    it.remove();
                }
            }
            dirtyDiffs.removeIf(k -> !populated.contains(k));
            dirtyWorldSections.removeIf(k -> !populated.contains(k));

            List<Long> toBuild = new ArrayList<>();
            if (layersChanged) {
                lastLayerView = layers;
                lastSceneVersion = sceneVer;
                for (long key : populated) {
                    toBuild.add(key);
                    if (showDiffs) dirtyDiffs.add(key);
                }
            } else {
                lastSceneVersion = sceneVer;
                for (long dirtyKey : scene.dirtySections()) {
                    if (populated.contains(dirtyKey)) {
                        toBuild.add(dirtyKey);
                        if (showDiffs) dirtyDiffs.add(dirtyKey);
                    }
                    scene.clearDirtySection(dirtyKey);
                }
                for (long key : populated) {
                    if (!sections.containsKey(key) || (hiddenModeChanged && !scene.componentsIn(key).isEmpty())) {
                        toBuild.add(key);
                        if (showDiffs) dirtyDiffs.add(key);
                    }
                }
            }

            if (!toBuild.isEmpty()) {
                sortNearest(toBuild, camX, camY, camZ);
                int scheduled = 0;
                for (long key : toBuild) {
                    if (scheduleRebuild(key, level)) scheduled++;
                }
                if (scheduled > 0) {
                    meshBatchTotal += scheduled;
                }
            }
        }

        // Rebuild sections whose placed world blocks changed (prioritized nearest-to-camera)
        if (!dirtyWorldSections.isEmpty()) {
            List<Long> worldList = new ArrayList<>(dirtyWorldSections);
            sortNearest(worldList, camX, camY, camZ);
            int worldBudget = 16;
            for (Long key : worldList) {
                if (worldBudget-- <= 0) break;
                if (inFlight.contains(key)) continue;
                dirtyWorldSections.remove(key);
                if (scheduleRebuild(key, level)) {
                    meshBatchTotal++;
                    perf.incCounter(dev.vitruvius.perf.PerfCounter.INVALIDATE_WORLD);
                }
            }
        }

        // Dispatch off-thread diff builds prioritized nearest-to-camera
        if (showDiffs && level != null && !dirtyDiffs.isEmpty()) {
            List<Long> diffList = new ArrayList<>(dirtyDiffs);
            sortNearest(diffList, camX, camY, camZ);
            int dispatchBudget = MAX_DIFF_DISPATCH_PER_FRAME;
            for (Long key : diffList) {
                if (dispatchBudget-- <= 0) break;
                if (!sections.containsKey(key)) {
                    dirtyDiffs.remove(key);
                    continue;
                }
                if (inFlightDiffs.contains(key)) continue;
                dirtyDiffs.remove(key);
                if (scheduleDiffRebuild(key, level)) {
                    diffBatchTotal = Math.max(diffBatchTotal, diffBatchDone + inFlightDiffs.size() + dirtyDiffs.size() + pendingDiffUploads.size());
                }
            }
        }

        // Upload completed off-thread vertex buffers to persistent GPU VBOs (time-budgeted per frame)
        GpuDevice device = RenderSystem.tryGetDevice();
        if (device != null) {
            long startNs = System.nanoTime();
            int uploads = MAX_UPLOADS_PER_FRAME;
            PendingBlockUpload pending;
            while (uploads-- > 0 && (pending = pendingUploads.poll()) != null) {
                PendingBlockUpload p = pending;
                GpuSection sec = sections.computeIfAbsent(
                        p.key(),
                        k -> new GpuSection(k, p.sx(), p.sy(), p.sz())
                );
                sec.replaceBlocksFromCpu(device, p.solid(), p.cutout(), p.translucent());
                if (p.components().isEmpty()) {
                    sec.clearComponents();
                } else {
                    // Reuse unchanged component GPU sections by layer hash; close removed components.
                    sec.components.entrySet().removeIf(e -> {
                        if (!p.components().containsKey(e.getKey())) {
                            e.getValue().close();
                            return true;
                        }
                        return false;
                    });
                    for (var entry : p.components().entrySet()) {
                        var part = sec.components.computeIfAbsent(
                                entry.getKey(),
                                k -> new GpuSection(p.key(), p.sx(), p.sy(), p.sz())
                        );
                        var cpu = entry.getValue();
                        part.replaceBlocksFromCpu(device, cpu.solid(), cpu.cutout(), cpu.translucent());
                    }
                }
                sec.ownerIds = p.ownerIds();
                sec.signs = p.signs();
                meshBatchDone++;
                if (showDiffs) {
                    dirtyDiffs.add(p.key());
                }
                if (System.nanoTime() - startNs >= BLOCK_UPLOAD_BUDGET_NS) break;
            }

            if (showDiffs && !pendingDiffUploads.isEmpty()) {
                long diffStartNs = System.nanoTime();
                int diffUploads = MAX_UPLOADS_PER_FRAME;
                PendingDiffUpload pendingDiff;
                while (diffUploads-- > 0 && (pendingDiff = pendingDiffUploads.poll()) != null) {
                    GpuSection sec = sections.get(pendingDiff.key());
                    if (sec != null) {
                        sec.replaceDiffsFromCpu(device, pendingDiff.diff());
                    }
                    diffBatchDone++;
                    if (System.nanoTime() - diffStartNs >= DIFF_UPLOAD_BUDGET_NS) break;
                }
            }
        }

        // Reset high-water progress counters when queues drain
        if (inFlight.isEmpty() && pendingUploads.isEmpty() && dirtyWorldSections.isEmpty()) {
            meshBatchTotal = 0;
            meshBatchDone = 0;
        }
        if (inFlightDiffs.isEmpty() && dirtyDiffs.isEmpty() && pendingDiffUploads.isEmpty()) {
            diffBatchTotal = 0;
            diffBatchDone = 0;
        }
        perf.setCounter(dev.vitruvius.perf.PerfCounter.MESH_QUEUE_INFLIGHT, inFlight.size());
        perf.setCounter(dev.vitruvius.perf.PerfCounter.MESH_QUEUE_UPLOAD, pendingUploads.size());
        perf.setCounter(dev.vitruvius.perf.PerfCounter.MESH_QUEUE_DIRTY_WORLD, dirtyWorldSections.size());
        perf.setCounter(dev.vitruvius.perf.PerfCounter.DIFF_QUEUE_INFLIGHT, inFlightDiffs.size());
        perf.setCounter(dev.vitruvius.perf.PerfCounter.DIFF_QUEUE_DIRTY, dirtyDiffs.size());
        perf.setCounter(dev.vitruvius.perf.PerfCounter.DIFF_QUEUE_UPLOAD, pendingDiffUploads.size());
    }

    private static void sortNearest(List<Long> keys, double camX, double camY, double camZ) {
        if (keys.size() <= 1) return;
        keys.sort(Comparator.comparingDouble(k -> {
            double dx = (SectionPos.x(k) << 4) + 8.0 - camX;
            double dy = (SectionPos.y(k) << 4) + 8.0 - camY;
            double dz = (SectionPos.z(k) << 4) + 8.0 - camZ;
            return dx * dx + dy * dy + dz * dz;
        }));
    }

    private void closeAllSections() {
        for (GpuSection sec : sections.values()) {
            sec.close();
        }
        sections.clear();
    }

    private boolean scheduleRebuild(long key, Level level) {
        if (!inFlight.add(key)) {
            dirtyWorldSections.add(key);
            return false;
        }
        int sx = SectionPos.x(key);
        int sy = SectionPos.y(key);
        int sz = SectionPos.z(key);
        BlockState[] worldSnap = snapshotWorldSection(level, sx, sy, sz);
        executor.execute(() -> {
            long tStart = System.nanoTime();
            try {
                LiveScene scene = LiveScene.shared();
                LayerView layers = VitruviusLayerState.shared().read();
                boolean separateComponents = scene.hasHiddenComponents();
                SectionMeshBuilder.SectionMesh built =
                        SectionMeshBuilder.buildLayer(sx,sy,sz,scene,layers,worldSnap,null,separateComponents);
                VertexFormat blockFormat = RenderTypes.solidMovingBlock().format();
                CpuLayer solid = packQuads(sx, sy, sz, built.solid(), blockFormat);
                CpuLayer cutout = packQuads(sx, sy, sz, built.cutout(), blockFormat);
                CpuLayer translucent = packQuads(sx, sy, sz, built.translucent(), blockFormat);
                Set<UUID> owners = scene.ownerIdsInSection(sx, sy, sz);
                List<LiveScene.SectionSign> signs = scene.signLabelsInSection(sx, sy, sz);
                Map<String,Layers> groups = separateComponents ? new java.util.LinkedHashMap<>() : Map.of();
                if (separateComponents) {
                    for(String id:scene.componentsIn(key)){
                        var part=SectionMeshBuilder.buildLayer(sx,sy,sz,scene,layers,worldSnap,id,true);
                        if(!part.isEmpty()) groups.put(id,new Layers(packQuads(sx,sy,sz,part.solid(),blockFormat),
                            packQuads(sx,sy,sz,part.cutout(),blockFormat),packQuads(sx,sy,sz,part.translucent(),blockFormat)));
                    }
                }
                pendingUploads.add(new PendingBlockUpload(key,sx,sy,sz,solid,cutout,translucent,owners,signs,groups));
                long durNs = System.nanoTime() - tStart;
                var perf = dev.vitruvius.perf.PerfMonitor.get();
                perf.incCounter(dev.vitruvius.perf.PerfCounter.SECTIONS_MESHED_TOTAL);
                if (durNs >= 500_000L || perf.isTracing()) {
                    int quads = built.solid().size() + built.cutout().size() + built.translucent().size();
                    perf.recordEvent("mesh", "section " + sx + "," + sy + "," + sz, tStart, durNs, quads);
                }
            } catch (Throwable t) {
                System.out.println("[Vitruvius] section VBO build failed: " + t);
            } finally {
                inFlight.remove(key);
            }
        });
        return true;
    }

    private boolean scheduleDiffRebuild(long key, Level level) {
        if (!inFlightDiffs.add(key)) return false;
        int sx = SectionPos.x(key);
        int sy = SectionPos.y(key);
        int sz = SectionPos.z(key);
        BlockState[] paddedWorld = snapshotWorldSectionPadded(level, sx, sy, sz);
        if (paddedWorld == null) {
            inFlightDiffs.remove(key);
            return false;
        }
        executor.execute(() -> {
            long tStart = System.nanoTime();
            try {
                LiveScene scene = LiveScene.shared();
                LayerView layers = VitruviusLayerState.shared().read();
                List<SectionMeshBuilder.DiffBox> diffs =
                        SectionMeshBuilder.buildDiffsFromSnapshot(sx, sy, sz, scene, layers, paddedWorld);
                CpuLayer diffCpu = packDiffs(sx, sy, sz, diffs);
                pendingDiffUploads.add(new PendingDiffUpload(key, sx, sy, sz, diffCpu));
                long durNs = System.nanoTime() - tStart;
                var perf = dev.vitruvius.perf.PerfMonitor.get();
                perf.incCounter(dev.vitruvius.perf.PerfCounter.DIFFS_BUILT_TOTAL);
                if (durNs >= 500_000L || perf.isTracing()) {
                    perf.recordEvent("diff", "diff " + sx + "," + sy + "," + sz, tStart, durNs, diffs.size());
                }
            } catch (Throwable t) {
                System.out.println("[Vitruvius] section diff build failed: " + t);
            } finally {
                inFlightDiffs.remove(key);
            }
        });
        return true;
    }

    private static BlockState[] snapshotWorldSection(Level level, int sx, int sy, int sz) {
        if (level == null) return null;
        int secIdx = level.getSectionIndexFromSectionY(sy);
        if (secIdx < 0 || secIdx >= level.getSectionsCount()) return null;
        LevelChunk chunk = level.getChunkSource().getChunkNow(sx, sz);
        if (chunk == null) return null;
        LevelChunkSection sec = chunk.getSection(secIdx);
        if (sec == null || sec.hasOnlyAir()) return null;
        BlockState[] snap = new BlockState[4096];
        for (int ly = 0; ly < 16; ly++) {
            for (int lz = 0; lz < 16; lz++) {
                for (int lx = 0; lx < 16; lx++) {
                    snap[(ly << 8) | (lz << 4) | lx] = sec.getBlockState(lx, ly, lz);
                }
            }
        }
        return snap;
    }

    private static BlockState[] snapshotWorldSectionPadded(Level level, int sx, int sy, int sz) {
        if (level == null) return null;
        LevelChunk center = level.getChunkSource().getChunkNow(sx, sz);
        if (center == null) return null;
        BlockState[] padded = new BlockState[18 * 18 * 18];

        int secIdx = level.getSectionIndexFromSectionY(sy);
        LevelChunkSection centerSec = (secIdx >= 0 && secIdx < level.getSectionsCount()) ? center.getSection(secIdx) : null;
        boolean centerEmpty = centerSec == null || centerSec.hasOnlyAir();

        for (int ly = 0; ly < 16; ly++) {
            for (int lz = 0; lz < 16; lz++) {
                int row = ((ly + 1) * 18 + (lz + 1)) * 18 + 1;
                for (int lx = 0; lx < 16; lx++) {
                    padded[row + lx] = centerEmpty ? AIR : centerSec.getBlockState(lx, ly, lz);
                }
            }
        }

        // Fill 1-block neighbor border for accurate diff face culling
        fillBorderFace(level, sx, sy, sz, -1, 0, 0, padded);
        fillBorderFace(level, sx, sy, sz, 1, 0, 0, padded);
        fillBorderFace(level, sx, sy, sz, 0, -1, 0, padded);
        fillBorderFace(level, sx, sy, sz, 0, 1, 0, padded);
        fillBorderFace(level, sx, sy, sz, 0, 0, -1, padded);
        fillBorderFace(level, sx, sy, sz, 0, 0, 1, padded);
        return padded;
    }

    private static void fillBorderFace(Level level, int sx, int sy, int sz, int dx, int dy, int dz, BlockState[] padded) {
        int nSecIdx = level.getSectionIndexFromSectionY(sy + dy);
        if (nSecIdx < 0 || nSecIdx >= level.getSectionsCount()) return;
        LevelChunk nChunk = level.getChunkSource().getChunkNow(sx + dx, sz + dz);
        if (nChunk == null) return;
        LevelChunkSection nSec = nChunk.getSection(nSecIdx);
        boolean empty = nSec == null || nSec.hasOnlyAir();

        if (dx != 0) {
            int srcX = dx < 0 ? 15 : 0;
            int dstX = dx < 0 ? 0 : 17;
            for (int ly = 0; ly < 16; ly++) {
                for (int lz = 0; lz < 16; lz++) {
                    padded[((ly + 1) * 18 + (lz + 1)) * 18 + dstX] = empty ? AIR : nSec.getBlockState(srcX, ly, lz);
                }
            }
        } else if (dy != 0) {
            int srcY = dy < 0 ? 15 : 0;
            int dstY = dy < 0 ? 0 : 17;
            for (int lz = 0; lz < 16; lz++) {
                for (int lx = 0; lx < 16; lx++) {
                    padded[(dstY * 18 + (lz + 1)) * 18 + (lx + 1)] = empty ? AIR : nSec.getBlockState(lx, srcY, lz);
                }
            }
        } else if (dz != 0) {
            int srcZ = dz < 0 ? 15 : 0;
            int dstZ = dz < 0 ? 0 : 17;
            for (int ly = 0; ly < 16; ly++) {
                for (int lx = 0; lx < 16; lx++) {
                    padded[((ly + 1) * 18 + dstZ) * 18 + (lx + 1)] = empty ? AIR : nSec.getBlockState(lx, ly, srcZ);
                }
            }
        }
    }

    static CpuLayer packQuads(int sx, int sy, int sz, List<SectionMeshBuilder.Quad> quads, VertexFormat format) {
        if (quads.isEmpty()) return CpuLayer.EMPTY;
        float ox = sx << 4;
        float oy = sy << 4;
        float oz = sz << 4;
        int initialBytes = Math.max(1024, quads.size() * 4 * format.getVertexSize());
        try (ByteBufferBuilder allocator = new ByteBufferBuilder(initialBytes)) {
            BufferBuilder bb = new BufferBuilder(allocator, PrimitiveTopology.QUADS, format);
            for (int i = 0, n = quads.size(); i < n; i++) {
                SectionMeshBuilder.Quad q = quads.get(i);
                int r = Math.min(255, Math.round(((q.rgb() >> 16) & 0xFF) * q.shade()));
                int g = Math.min(255, Math.round(((q.rgb() >> 8) & 0xFF) * q.shade()));
                int b = Math.min(255, Math.round((q.rgb() & 0xFF) * q.shade()));
                int argb = 0xFF000000 | (r << 16) | (g << 8) | b;

                float bx = q.applyInwardBias() ? -q.nx() * 0.0015f : 0f;
                float by = q.applyInwardBias() ? -q.ny() * 0.0015f : 0f;
                float bz = q.applyInwardBias() ? -q.nz() * 0.0015f : 0f;

                bb.addVertex(q.x0() - ox + bx, q.y0() - oy + by, q.z0() - oz + bz)
                        .setColor(argb).setUv(q.u0(), q.v0()).setOverlay(OverlayTexture.NO_OVERLAY)
                        .setLight(FULL_BRIGHT).setNormal(q.nx(), q.ny(), q.nz());
                bb.addVertex(q.x1() - ox + bx, q.y1() - oy + by, q.z1() - oz + bz)
                        .setColor(argb).setUv(q.u1(), q.v1()).setOverlay(OverlayTexture.NO_OVERLAY)
                        .setLight(FULL_BRIGHT).setNormal(q.nx(), q.ny(), q.nz());
                bb.addVertex(q.x2() - ox + bx, q.y2() - oy + by, q.z2() - oz + bz)
                        .setColor(argb).setUv(q.u2(), q.v2()).setOverlay(OverlayTexture.NO_OVERLAY)
                        .setLight(FULL_BRIGHT).setNormal(q.nx(), q.ny(), q.nz());
                bb.addVertex(q.x3() - ox + bx, q.y3() - oy + by, q.z3() - oz + bz)
                        .setColor(argb).setUv(q.u3(), q.v3()).setOverlay(OverlayTexture.NO_OVERLAY)
                        .setLight(FULL_BRIGHT).setNormal(q.nx(), q.ny(), q.nz());
            }
            try (MeshData mesh = bb.build()) {
                if (mesh == null) return CpuLayer.EMPTY;
                ByteBuffer vb = mesh.vertexBuffer();
                byte[] bytes = new byte[vb.remaining()];
                vb.get(bytes);
                return new CpuLayer(bytes, mesh.drawState().indexCount());
            }
        }
    }

    private static CpuLayer packDiffs(int sx, int sy, int sz, List<SectionMeshBuilder.DiffBox> diffs) {
        if (diffs.isEmpty()) return CpuLayer.EMPTY;
        float ox = sx << 4;
        float oy = sy << 4;
        float oz = sz << 4;
        VertexFormat format = DefaultVertexFormat.POSITION_COLOR;
        int initialBytes = Math.max(1024, diffs.size() * 6 * 4 * format.getVertexSize());
        try (ByteBufferBuilder allocator = new ByteBufferBuilder(initialBytes)) {
            BufferBuilder bb = new BufferBuilder(allocator, PrimitiveTopology.QUADS, format);
            for (int i = 0, n = diffs.size(); i < n; i++) {
                SectionMeshBuilder.DiffBox box = diffs.get(i);
                float x0 = box.x() - ox + box.minX() - DIFF_INFLATE;
                float y0 = box.y() - oy + box.minY() - DIFF_INFLATE;
                float z0 = box.z() - oz + box.minZ() - DIFF_INFLATE;
                float x1 = box.x() - ox + box.maxX() + DIFF_INFLATE;
                float y1 = box.y() - oy + box.maxY() + DIFF_INFLATE;
                float z1 = box.z() - oz + box.maxZ() + DIFF_INFLATE;
                int alpha = (box.argb() == SectionMeshBuilder.DIFF_MISSING) ? 0x28000000 : 0x48000000;
                int fill = alpha | (box.argb() & 0xFFFFFF);
                int mask = box.faceMask();

                if ((mask & (1 << Direction.DOWN.ordinal())) != 0) {
                    emitDiffQuad(bb, x0, y0, z1, x0, y0, z0, x1, y0, z0, x1, y0, z1, fill);
                }
                if ((mask & (1 << Direction.UP.ordinal())) != 0) {
                    emitDiffQuad(bb, x0, y1, z0, x0, y1, z1, x1, y1, z1, x1, y1, z0, fill);
                }
                if ((mask & (1 << Direction.NORTH.ordinal())) != 0) {
                    emitDiffQuad(bb, x1, y1, z0, x1, y0, z0, x0, y0, z0, x0, y1, z0, fill);
                }
                if ((mask & (1 << Direction.SOUTH.ordinal())) != 0) {
                    emitDiffQuad(bb, x0, y1, z1, x0, y0, z1, x1, y0, z1, x1, y1, z1, fill);
                }
                if ((mask & (1 << Direction.WEST.ordinal())) != 0) {
                    emitDiffQuad(bb, x0, y1, z0, x0, y0, z0, x0, y0, z1, x0, y1, z1, fill);
                }
                if ((mask & (1 << Direction.EAST.ordinal())) != 0) {
                    emitDiffQuad(bb, x1, y1, z1, x1, y0, z1, x1, y0, z0, x1, y1, z0, fill);
                }
            }
            try (MeshData mesh = bb.build()) {
                if (mesh == null) return CpuLayer.EMPTY;
                ByteBuffer vb = mesh.vertexBuffer();
                byte[] bytes = new byte[vb.remaining()];
                vb.get(bytes);
                return new CpuLayer(bytes, mesh.drawState().indexCount());
            }
        }
    }

    private static void emitDiffQuad(
            BufferBuilder bb,
            float x0, float y0, float z0,
            float x1, float y1, float z1,
            float x2, float y2, float z2,
            float x3, float y3, float z3,
            int argb
    ) {
        bb.addVertex(x0, y0, z0).setColor(argb);
        bb.addVertex(x1, y1, z1).setColor(argb);
        bb.addVertex(x2, y2, z2).setColor(argb);
        bb.addVertex(x3, y3, z3).setColor(argb);
    }

    static long cpuLayerHash(CpuLayer cpu) {
        if (cpu == null || cpu.isEmpty()) return 0L;
        byte[] bytes = cpu.bytes();
        long h = 0xcbf29ce484222325L;
        h ^= cpu.indexCount();
        h *= 0x100000001b3L;
        h ^= bytes.length;
        h *= 0x100000001b3L;
        for (int i = 0; i < bytes.length; i++) {
            h ^= (bytes[i] & 0xFFL);
            h *= 0x100000001b3L;
        }
        return h == 0L ? 1L : h;
    }

    private static GpuLayer uploadLayerCounted(GpuDevice device, String kind, int sx, int sy, int sz, CpuLayer cpu) {
        GpuLayer layer = uploadLayer(device, kind, sx, sy, sz, cpu);
        if (layer != null) {
            dev.vitruvius.perf.PerfMonitor.get().incCounter(dev.vitruvius.perf.PerfCounter.MESH_UPLOADS_TOTAL);
        }
        return layer;
    }

    static GpuLayer uploadLayer(GpuDevice device, String kind, int sx, int sy, int sz, CpuLayer cpu) {
        if (cpu == null || cpu.isEmpty()) return null;
        ByteBuffer direct = MemoryUtil.memAlloc(cpu.bytes().length);
        try {
            direct.put(cpu.bytes()).flip();
            GpuBuffer vbo = device.createBuffer(
                    () -> "vitruvius-" + kind + "-" + sx + "," + sy + "," + sz,
                    GpuBuffer.USAGE_VERTEX,
                    direct
            );
            return new GpuLayer(vbo, cpu.indexCount(), cpu.bytes().length);
        } finally {
            MemoryUtil.memFree(direct);
        }
    }

    public Collection<GpuSection> sections() {
        return sections.values();
    }
}
