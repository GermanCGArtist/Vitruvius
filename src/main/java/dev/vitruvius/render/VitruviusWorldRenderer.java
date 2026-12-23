package dev.vitruvius.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import dev.vitruvius.editor.EditorMode;
import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.world.WorldOverlay;
import dev.vitruvius.heavymatica.render.HeavymaticRender;
import dev.vitruvius.scene.LiveScene;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelTerrainRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.DynamicGpuData;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;

/**
 * Standalone persistent-VBO close-range schematic renderer for Minecraft 26.3 (OpenGL + Vulkan).
 *
 * <p>Each {@code 16x16x16} section is built off-thread and uploaded ONCE into persistent RenderPearl
 * {@link GpuBuffer}s. Each frame simply binds the pipeline/textures and issues GPU draw calls with
 * per-section {@link DynamicGpuData.Transform} offsets — zero per-frame vertex building or CPU->GPU uploads.
 */
public final class VitruviusWorldRenderer {
    private static final Matrix4f IDENTITY = new Matrix4f();
    private static final Vector3f ZERO_OFFSET = new Vector3f();
    private static final Vector4f WHITE = new Vector4f(1f, 1f, 1f, 1f);

    private static final SectionMeshCache CACHE = new SectionMeshCache();

    private static volatile boolean initialized;
    private static volatile float ghostAlpha = 0.70f;
    private static volatile boolean showDiffOverlays = true;
    private static volatile boolean showPlaceholders = true;
    private static int diffTickCounter;
    private static long lastPerfLogNs;

    private record DrawItem(SectionMeshCache.GpuLayer layer, float offX, float offY, float offZ, float opacity) {}
    private record Batch(RenderType renderType, Vector4f colorModulator, List<DrawItem> items) {}

    private VitruviusWorldRenderer() {}

    public static void init() {
        if (initialized) return;
        initialized = true;

        LevelRenderEvents.END_MAIN.register(VitruviusWorldRenderer::onEndMain);
        LevelRenderEvents.BEFORE_GIZMOS.register(VitruviusWorldRenderer::onBeforeGizmos);
        SchematicLoadingHud.init();

        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> CACHE.invalidateAll());

        ClientChunkEvents.CHUNK_LOAD.register((level, chunk) -> {
            int cx = chunk.getPos().x();
            int cz = chunk.getPos().z();
            int minSec = level.getMinSectionY();
            int maxSec = level.getMaxSectionY();
            for (int sy = minSec; sy <= maxSec; sy++) {
                CACHE.invalidateWorldSection(cx, sy, cz);
            }
        });

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (mc.level == null || mc.player == null) return;
            if (!LiveScene.shared().isRenderingEnabled() || !showDiffOverlays) return;
            if (++diffTickCounter >= 60) {
                diffTickCounter = 0;
                int px = mc.player.getBlockX() >> 4;
                int py = mc.player.getBlockY() >> 4;
                int pz = mc.player.getBlockZ() >> 4;
                CACHE.invalidateDiffSection(px, py, pz);
            }
        });
    }

    public static float ghostAlpha() {
        return ghostAlpha;
    }

    public static void setGhostAlpha(float alpha) {
        ghostAlpha = Math.max(0.1f, Math.min(1.0f, alpha));
    }

    public static boolean usesGhostTint(float alpha) {
        return alpha < 0.99f;
    }

    public static ChunkHandoff chunkHandoff(Minecraft mc, Vec3 camera) {
        return new ChunkHandoff(camera.x, camera.z, mc.options.getEffectiveRenderDistance() * 16.0);
    }

    public static boolean showDiffOverlays() {
        return showDiffOverlays;
    }

    public static void setShowDiffOverlays(boolean show) {
        showDiffOverlays = show;
    }

    public static boolean showPlaceholders() {
        return showPlaceholders;
    }

    public static void setShowPlaceholders(boolean show) {
        showPlaceholders = show;
    }

    public static void invalidateDiffAt(BlockPos pos) {
        CACHE.onWorldBlockChanged(pos);
    }

    public static void onWorldBlockChanged(BlockPos pos) {
        CACHE.onWorldBlockChanged(pos);
    }

    public static void onWorldSectionChanged(int sx, int sy, int sz) {
        CACHE.invalidateWorldSection(sx, sy, sz);
        CACHE.invalidateDiffSection(sx - 1, sy, sz);
        CACHE.invalidateDiffSection(sx + 1, sy, sz);
        CACHE.invalidateDiffSection(sx, sy - 1, sz);
        CACHE.invalidateDiffSection(sx, sy + 1, sz);
        CACHE.invalidateDiffSection(sx, sy, sz - 1);
        CACHE.invalidateDiffSection(sx, sy, sz + 1);
    }

    public static void invalidateAll() {
        CACHE.invalidateAll();
    }

    public static SectionMeshCache.Progress meshProgress() {
        return CACHE.progress();
    }

    private static void onEndMain(LevelRenderContext ctx) {
        LiveScene scene = LiveScene.shared();
        if (!scene.isRenderingEnabled()) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;

        var camState = ctx.levelState().cameraRenderState;
        if (camState == null || camState.pos == null || camState.viewRotationMatrix == null) return;
        Vec3 camPos = camState.pos;
        var frustum = camState.cullFrustum;

        long t0 = System.nanoTime();
        CACHE.sync(scene, VitruviusLayerState.shared(), mc.level, showDiffOverlays, camPos.x, camPos.y, camPos.z);
        long t1 = System.nanoTime();

        ChunkHandoff handoff = chunkHandoff(mc, camPos);

        float alpha = ghostAlpha;
        boolean ghosted = usesGhostTint(alpha);

        record VisibleSection(SectionMeshCache.GpuSection sec, double distSq, float ox, float oy, float oz) {}
        List<VisibleSection> visible = new ArrayList<>();

        for (SectionMeshCache.GpuSection sec : CACHE.sections()) {
            boolean wantBlocks = sec.hasBlocks();
            boolean wantDiffs = showDiffOverlays && sec.diffs != null;
            if (!wantBlocks && !wantDiffs) continue;
            if (!handoff.drawsDetail(sec.sx, sec.sz)) continue;

            double cx = (sec.sx << 4) + 8.0;
            double cy = (sec.sy << 4) + 8.0;
            double cz = (sec.sz << 4) + 8.0;
            double dx = cx - camPos.x;
            double dy = cy - camPos.y;
            double dz = cz - camPos.z;
            double distSq = dx * dx + dy * dy + dz * dz;
            if (frustum != null && !isInFrustum(frustum, sec)) continue;

            float ox = (float) ((sec.sx << 4) - camPos.x);
            float oy = (float) ((sec.sy << 4) - camPos.y);
            float oz = (float) ((sec.sz << 4) - camPos.z);
            visible.add(new VisibleSection(sec, distSq, ox, oy, oz));
        }

        if (visible.isEmpty()) return;
        visible.sort((a, b) -> Double.compare(b.distSq(), a.distSq()));

        List<DrawItem> solids = new ArrayList<>(visible.size());
        List<DrawItem> cutouts = new ArrayList<>(visible.size());
        List<DrawItem> translucents = new ArrayList<>(visible.size());
        List<DrawItem> diffs = new ArrayList<>(visible.size());
        int maxIndices = 0;

        for (VisibleSection vs : visible) {
            SectionMeshCache.GpuSection sec = vs.sec();
            float ox = vs.ox(), oy = vs.oy(), oz = vs.oz();
            if (sec.solid != null) {
                solids.add(new DrawItem(sec.solid, ox, oy, oz, 1));
                maxIndices = Math.max(maxIndices, sec.solid.indexCount);
            }
            if (sec.cutout != null) {
                cutouts.add(new DrawItem(sec.cutout, ox, oy, oz, 1));
                maxIndices = Math.max(maxIndices, sec.cutout.indexCount);
            }
            if (sec.translucent != null) {
                translucents.add(new DrawItem(sec.translucent, ox, oy, oz, 1));
                maxIndices = Math.max(maxIndices, sec.translucent.indexCount);
            }
            if (showDiffOverlays && sec.diffs != null) {
                float opacity = handoff.overlayOpacity(sec.sx, sec.sz);
                if (opacity > 0) {
                    diffs.add(new DrawItem(sec.diffs, ox, oy, oz, opacity));
                    maxIndices = Math.max(maxIndices, sec.diffs.indexCount);
                }
            }
        }

        if (maxIndices <= 0) return;

        Matrix4f modelView = camState.viewRotationMatrix;
        Vector4f blockColor = ghosted ? new Vector4f(0.90f, 0.96f, 1.0f, alpha) : WHITE;
        RenderType solidRt = ghosted ? RenderTypes.translucentMovingBlock() : RenderTypes.solidMovingBlock();
        RenderType cutoutRt = ghosted ? RenderTypes.translucentMovingBlock() : RenderTypes.cutoutMovingBlock();
        Vector4f solidColor = ghosted ? blockColor : WHITE;

        // Draw ALL batches in ONE single RenderPass (critical for Apple Silicon Metal TBDR!)
        drawBatches(mc, modelView, maxIndices,
                solids.isEmpty() ? null : new Batch(solidRt, solidColor, solids),
                cutouts.isEmpty() ? null : new Batch(cutoutRt, solidColor, cutouts),
                translucents.isEmpty() ? null : new Batch(RenderTypes.translucentMovingBlock(), blockColor, translucents),
                diffs.isEmpty() ? null : new Batch(RenderTypes.debugQuads(), WHITE, diffs));

        long t2 = System.nanoTime();
        if (t2 - t0 > 8_000_000L && t2 - lastPerfLogNs > 3_000_000_000L) {
            lastPerfLogNs = t2;
            int draws = solids.size() + cutouts.size() + translucents.size() + diffs.size();
            System.out.printf("[Vitruvius perf] sync=%.2fms draw=%.2fms draws=%d cachedSections=%d%n",
                    (t1 - t0) / 1e6, (t2 - t1) / 1e6, draws, CACHE.sections().size());
        }
    }

    private static void drawBatches(
            Minecraft mc,
            Matrix4f modelView,
            int maxIndices,
            Batch... batches
    ) {
        if (maxIndices <= 0) return;
        GpuDevice device = RenderSystem.tryGetDevice();
        if (device == null) return;
        RenderTarget target = mc.gameRenderer.mainRenderTarget();
        if (target == null || target.getColorTextureView() == null) return;

        // Pre-write all DynamicGpuData transforms BEFORE opening the RenderPass (Vulkan-safe!)
        List<PreparedRenderType> preparedList = new ArrayList<>(batches.length);
        List<GpuBufferSlice[]> slicesList = new ArrayList<>(batches.length);
        List<List<DrawItem>> itemsList = new ArrayList<>(batches.length);

        for (Batch b : batches) {
            if (b == null || b.items().isEmpty()) continue;
            PreparedRenderType prepared = b.renderType().prepare();
            DynamicGpuData.Transform[] transforms = new DynamicGpuData.Transform[b.items().size()];
            for (int i = 0; i < b.items().size(); i++) {
                DrawItem item = b.items().get(i);
                Matrix4f sectionMv = new Matrix4f(modelView).translate(item.offX(), item.offY(), item.offZ());
                transforms[i] = new DynamicGpuData.Transform(
                        sectionMv,
                        item.opacity() == 1 ? b.colorModulator()
                                : new Vector4f(b.colorModulator()).mul(1f, 1f, 1f, item.opacity()),
                        ZERO_OFFSET,
                        IDENTITY
                );
            }
            GpuBufferSlice[] slices = RenderSystem.getDynamicUniforms().writeTransforms(transforms);
            preparedList.add(prepared);
            slicesList.add(slices);
            itemsList.add(b.items());
        }

        if (preparedList.isEmpty()) return;

        RenderSystem.AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        GpuBuffer indexBuffer = seq.getBuffer(maxIndices);
        IndexType indexType = seq.type();

        CommandEncoder encoder = device.createCommandEncoder();
        try (RenderPass pass = target.getDepthTextureView() != null
                ? encoder.createRenderPass(() -> "vitruvius-sections",
                        target.getColorTextureView(), Optional.empty(),
                        target.getDepthTextureView(), OptionalDouble.empty())
                : encoder.createRenderPass(() -> "vitruvius-sections",
                        target.getColorTextureView(), Optional.empty())) {
            pass.setIndexBuffer(indexBuffer, indexType);

            for (int bIdx = 0; bIdx < preparedList.size(); bIdx++) {
                PreparedRenderType prepared = preparedList.get(bIdx);
                GpuBufferSlice[] slices = slicesList.get(bIdx);
                List<DrawItem> items = itemsList.get(bIdx);

                pass.setPipeline(RenderSystem.getCompiledPipeline(prepared.pipeline()));
                RenderSystem.bindDefaultUniforms(pass);
                for (PreparedRenderType.Texture tex : prepared.textures()) {
                    pass.setUniform(tex.name(), tex.textureView(), tex.sampler());
                }

                for (int i = 0, n = items.size(); i < n; i++) {
                    DrawItem item = items.get(i);
                    if (item.layer().vbo.isClosed()) continue;
                    pass.setUniform("DynamicTransforms", slices[i]);
                    pass.setVertexBuffer(0, item.layer().vbo.slice());
                    pass.drawIndexed(item.layer().indexCount, 1, 0, 0, 0);
                }
            }
        }
    }

    private static boolean isSectionVisible(
            SectionMeshCache.GpuSection sec,
            Vec3 camPos,
            net.minecraft.client.renderer.culling.Frustum frustum,
            double maxDistSq
    ) {
        double cx = (sec.sx << 4) + 8.0;
        double cy = (sec.sy << 4) + 8.0;
        double cz = (sec.sz << 4) + 8.0;
        double dx = cx - camPos.x;
        double dy = cy - camPos.y;
        double dz = cz - camPos.z;
        if (dx * dx + dy * dy + dz * dz > maxDistSq) return false;
        return frustum == null || isInFrustum(frustum, sec);
    }

    private static boolean isInFrustum(net.minecraft.client.renderer.culling.Frustum frustum, SectionMeshCache.GpuSection sec) {
        double x0 = sec.sx << 4;
        double y0 = sec.sy << 4;
        double z0 = sec.sz << 4;
        return frustum.isVisible(new AABB(x0, y0, z0, x0 + 16.0, y0 + 16.0, z0 + 16.0));
    }

    private static void onBeforeGizmos(LevelRenderContext ctx) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.levelRenderer == null || mc.level == null) return;

        LiveScene scene = LiveScene.shared();
        List<Box> blockEntities = showPlaceholders && scene.isRenderingEnabled() ? scene.blockEntityPlaceholders() : List.of();
        List<Box> entities = showPlaceholders && scene.isRenderingEnabled() ? scene.entityPlaceholders() : List.of();
        boolean hasPlaceholders = !blockEntities.isEmpty() || !entities.isEmpty();
        boolean hasHeavymatics = HeavymaticRender.hasGizmos();
        boolean hasEditor = EditorMode.isActive() && EditorSession.get() != null;
        if (!hasPlaceholders && !hasHeavymatics && !hasEditor) return;

        var camState = ctx.levelState().cameraRenderState;
        Vec3 camPos = camState != null ? camState.pos : (mc.player != null ? mc.player.position() : null);
        var frustum = camState != null ? camState.cullFrustum : null;

        double maxWireframeDist = Math.max(160.0, (mc.options.renderDistance().get() + 1) * 16.0);
        double maxWireframeDistSq = maxWireframeDist * maxWireframeDist;

        try (var ignored = mc.levelRenderer.collectPerFrameRenderThreadGizmos()) {
            if (hasPlaceholders && camPos != null) {
                double maxDistSq = 64.0 * 64.0;
                VitruviusLayerState layers = VitruviusLayerState.shared();
                int count = 0;
                for (Box b : blockEntities) {
                    if (count >= 256) break;
                    int x = b.min().x(), y = b.min().y(), z = b.min().z();
                    if (!layers.shows(x, y, z)) continue;
                    double dx = x - camPos.x, dy = y - camPos.y, dz = z - camPos.z;
                    if (dx * dx + dy * dy + dz * dz > maxDistSq) continue;
                    AABB aabb = new AABB(
                            x + 0.05, y + 0.05, z + 0.05,
                            b.maxExclusive().x() - 0.05, b.maxExclusive().y() - 0.05, b.maxExclusive().z() - 0.05
                    );
                    Gizmos.cuboid(aabb, GizmoStyle.stroke(0xAA22D3EE, 1.5f));
                    count++;
                }
                for (Box b : entities) {
                    if (count >= 512) break;
                    int x = b.min().x(), y = b.min().y(), z = b.min().z();
                    if (!layers.shows(x, y, z)) continue;
                    double dx = x - camPos.x, dy = y - camPos.y, dz = z - camPos.z;
                    if (dx * dx + dy * dy + dz * dz > maxDistSq) continue;
                    AABB aabb = new AABB(
                            x + 0.1, y + 0.1, z + 0.1,
                            b.maxExclusive().x() - 0.1, b.maxExclusive().y() - 0.1, b.maxExclusive().z() - 0.1
                    );
                    Gizmos.cuboid(aabb, GizmoStyle.stroke(0xAAF472B6, 1.5f));
                    count++;
                }
            }
            if (hasHeavymatics) {
                HeavymaticRender.renderGizmos(camPos, frustum, maxWireframeDistSq);
            }
            if (hasEditor) {
                WorldOverlay.renderOutlinesIntoGizmos(mc);
            }
        }
    }
}
