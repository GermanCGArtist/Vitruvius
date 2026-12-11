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
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Persistent GPU VBO ({@link GpuBuffer}) cache for {@code 16x16x16} schematic sections.
 *
 * <p>Background threads build section-local vertex buffers ONCE whenever a section changes;
 * the render thread uploads them ONCE into persistent RenderPearl {@link GpuBuffer}s (OpenGL + Vulkan).
 * Subsequent frames issue pure GPU draw calls with zero per-frame vertex building or CPU->GPU uploads.
 */
public final class SectionMeshCache {
    private static final int FULL_BRIGHT = 0x00F000F0;
    private static final float DIFF_INFLATE = 0.003f;
    private static final int MAX_UPLOADS_PER_FRAME = 16;

    /** Raw CPU-built vertex buffer ready for one-time GPU upload. */
    public record CpuLayer(byte[] bytes, int indexCount) {
        public static final CpuLayer EMPTY = new CpuLayer(new byte[0], 0);
        public boolean isEmpty() { return indexCount <= 0 || bytes.length == 0; }
    }

    /** Persistent GPU vertex buffer for one render layer of one section. */
    public static final class GpuLayer implements AutoCloseable {
        public final GpuBuffer vbo;
        public final int indexCount;

        GpuLayer(GpuBuffer vbo, int indexCount) {
            this.vbo = vbo;
            this.indexCount = indexCount;
        }

        @Override
        public void close() {
            if (vbo != null && !vbo.isClosed()) {
                vbo.close();
            }
        }
    }

    /** Persistent GPU buffers for all layers of one {@code 16x16x16} section. */
    public static final class GpuSection implements AutoCloseable {
        public final long key;
        public final int sx, sy, sz;
        public GpuLayer solid;
        public GpuLayer cutout;
        public GpuLayer translucent;
        public GpuLayer diffs;

        GpuSection(long key, int sx, int sy, int sz) {
            this.key = key;
            this.sx = sx;
            this.sy = sy;
            this.sz = sz;
        }

        public boolean hasBlocks() {
            return solid != null || cutout != null || translucent != null;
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
        }

        void replaceDiffs(GpuLayer newDiffs) {
            closeLayer(diffs);
            this.diffs = newDiffs;
        }

        @Override
        public void close() {
            closeLayer(solid);
            closeLayer(cutout);
            closeLayer(translucent);
            closeLayer(diffs);
            solid = cutout = translucent = diffs = null;
        }

        private static void closeLayer(GpuLayer layer) {
            if (layer != null) layer.close();
        }
    }

    private record PendingBlockUpload(
            long key, int sx, int sy, int sz,
            CpuLayer solid, CpuLayer cutout, CpuLayer translucent
    ) {}

    private final Map<Long, GpuSection> sections = new ConcurrentHashMap<>();
    private final Set<Long> inFlight = ConcurrentHashMap.newKeySet();
    private final Set<Long> dirtyDiffs = ConcurrentHashMap.newKeySet();
    private final Set<Long> dirtyWorldSections = ConcurrentHashMap.newKeySet();
    private final ConcurrentLinkedQueue<PendingBlockUpload> pendingUploads = new ConcurrentLinkedQueue<>();

    private final ExecutorService executor = Executors.newFixedThreadPool(
            Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)),
            r -> {
                Thread t = new Thread(r, "vitruvius-vbo-builder");
                t.setDaemon(true);
                return t;
            }
    );

    private volatile long lastSceneVersion = -1L;
    private volatile LayerView lastLayerView;
    private volatile boolean pendingClear;

    public void invalidateAll() {
        pendingClear = true;
        dirtyDiffs.clear();
        dirtyWorldSections.clear();
        pendingUploads.clear();
        lastSceneVersion = -1L;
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

    /**
     * Render-thread sync: prunes removed sections, schedules off-thread VBO builds for dirty sections,
     * uploads completed VBOs into persistent {@link GpuBuffer}s, and updates dirty diff VBOs.
     */
    public void sync(LiveScene scene, VitruviusLayerState layerState, Level level, boolean showDiffs) {
        if (pendingClear) {
            pendingClear = false;
            closeAllSections();
        }

        LayerView layers = layerState.read();
        boolean layersChanged = !layers.equals(lastLayerView);
        long sceneVer = scene.version();
        boolean sceneChanged = sceneVer != lastSceneVersion;

        if (layersChanged || sceneChanged) {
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

            if (layersChanged) {
                lastLayerView = layers;
                lastSceneVersion = sceneVer;
                for (long key : populated) {
                    scheduleRebuild(key, level);
                    dirtyDiffs.add(key);
                }
            } else {
                lastSceneVersion = sceneVer;
                for (long dirtyKey : scene.dirtySections()) {
                    if (populated.contains(dirtyKey)) {
                        scheduleRebuild(dirtyKey, level);
                        dirtyDiffs.add(dirtyKey);
                    }
                    scene.clearDirtySection(dirtyKey);
                }
                for (long key : populated) {
                    if (!sections.containsKey(key)) {
                        scheduleRebuild(key, level);
                        dirtyDiffs.add(key);
                    }
                }
            }
        }

        // Rebuild sections whose placed world blocks changed (so matching ghosts disappear immediately)
        if (!dirtyWorldSections.isEmpty()) {
            int worldBudget = 8;
            for (Long key : dirtyWorldSections) {
                if (worldBudget-- <= 0) break;
                if (inFlight.contains(key)) continue;
                dirtyWorldSections.remove(key);
                scheduleRebuild(key, level);
            }
        }

        // Upload completed off-thread vertex buffers to persistent GPU VBOs (bounded per frame)
        GpuDevice device = RenderSystem.tryGetDevice();
        if (device != null) {
            int uploads = MAX_UPLOADS_PER_FRAME;
            PendingBlockUpload pending;
            while (uploads-- > 0 && (pending = pendingUploads.poll()) != null) {
                PendingBlockUpload p = pending;
                GpuSection sec = sections.computeIfAbsent(
                        p.key(),
                        k -> new GpuSection(k, p.sx(), p.sy(), p.sz())
                );
                sec.replaceBlocks(
                        uploadLayer(device, "solid", p.sx(), p.sy(), p.sz(), p.solid()),
                        uploadLayer(device, "cutout", p.sx(), p.sy(), p.sz(), p.cutout()),
                        uploadLayer(device, "translucent", p.sx(), p.sy(), p.sz(), p.translucent())
                );
                dirtyDiffs.add(p.key());
            }

            // Rebuild & upload a bounded number of dirty diff VBOs per frame on the render thread
            if (showDiffs && level != null && !dirtyDiffs.isEmpty()) {
                int budget = 4;
                for (Long key : dirtyDiffs) {
                    if (budget-- <= 0) break;
                    dirtyDiffs.remove(key);
                    GpuSection sec = sections.get(key);
                    if (sec == null) continue;
                    List<SectionMeshBuilder.DiffBox> diffs =
                            SectionMeshBuilder.buildDiffs(sec.sx, sec.sy, sec.sz, scene, layers, level);
                    CpuLayer diffCpu = packDiffs(sec.sx, sec.sy, sec.sz, diffs);
                    sec.replaceDiffs(uploadLayer(device, "diff", sec.sx, sec.sy, sec.sz, diffCpu));
                }
            }
        }
    }

    private void closeAllSections() {
        for (GpuSection sec : sections.values()) {
            sec.close();
        }
        sections.clear();
    }

    private void scheduleRebuild(long key, Level level) {
        if (!inFlight.add(key)) {
            // A build of this section is running with older scene or world data. Dropping the request left the old
            // mesh up for good (a schematic chunk stayed missing until the layer was hidden and shown again), so
            // queue it: the world-section pass below starts it once the running build is done.
            dirtyWorldSections.add(key);
            return;
        }
        int sx = SectionPos.x(key);
        int sy = SectionPos.y(key);
        int sz = SectionPos.z(key);
        BlockState[] worldSnap = snapshotWorldSection(level, sx, sy, sz);
        executor.execute(() -> {
            try {
                LiveScene scene = LiveScene.shared();
                LayerView layers = VitruviusLayerState.shared().read();
                SectionMeshBuilder.SectionMesh built =
                        SectionMeshBuilder.buildBlocks(sx, sy, sz, scene, layers, worldSnap);
                VertexFormat blockFormat = RenderTypes.solidMovingBlock().format();
                CpuLayer solid = packQuads(sx, sy, sz, built.solid(), blockFormat);
                CpuLayer cutout = packQuads(sx, sy, sz, built.cutout(), blockFormat);
                CpuLayer translucent = packQuads(sx, sy, sz, built.translucent(), blockFormat);
                pendingUploads.add(new PendingBlockUpload(key, sx, sy, sz, solid, cutout, translucent));
            } catch (Throwable t) {
                System.out.println("[Vitruvius] section VBO build failed: " + t);
            } finally {
                inFlight.remove(key);
            }
        });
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

    private static CpuLayer packQuads(int sx, int sy, int sz, List<SectionMeshBuilder.Quad> quads, VertexFormat format) {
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

                // Tiny inward bias along face normal prevents z-fighting on full-cube outer faces;
                // non-full models (torches, rails, glass panes, stairs) keep exact coordinates.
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

    private static GpuLayer uploadLayer(GpuDevice device, String kind, int sx, int sy, int sz, CpuLayer cpu) {
        if (cpu == null || cpu.isEmpty()) return null;
        ByteBuffer direct = MemoryUtil.memAlloc(cpu.bytes().length);
        try {
            direct.put(cpu.bytes()).flip();
            GpuBuffer vbo = device.createBuffer(
                    () -> "vitruvius-" + kind + "-" + sx + "," + sy + "," + sz,
                    GpuBuffer.USAGE_VERTEX,
                    direct
            );
            return new GpuLayer(vbo, cpu.indexCount());
        } finally {
            MemoryUtil.memFree(direct);
        }
    }

    public Collection<GpuSection> sections() {
        return sections.values();
    }
}
