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
import dev.vitruvius.editor.core.Box;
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
    private static volatile float ghostAlpha = 1.0f;
    private static volatile boolean showDiffOverlays = true;
    private static volatile boolean showPlaceholders = true;
    private static int diffTickCounter;

    private record DrawItem(SectionMeshCache.GpuLayer layer, float offX, float offY, float offZ) {}

    private VitruviusWorldRenderer() {}

    public static void init() {
        if (initialized) return;
        initialized = true;

        LevelRenderEvents.AFTER_OPAQUE_TERRAIN.register(VitruviusWorldRenderer::onAfterOpaqueTerrain);
        LevelRenderEvents.AFTER_TRANSLUCENT_TERRAIN.register(VitruviusWorldRenderer::onAfterTranslucentTerrain);
        LevelRenderEvents.BEFORE_GIZMOS.register(VitruviusWorldRenderer::onBeforeGizmos);

        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> CACHE.invalidateAll());

        ClientChunkEvents.CHUNK_LOAD.register((level, chunk) -> {
            int cx = chunk.getPos().x();
            int cz = chunk.getPos().z();
            int minSec = level.getMinSectionY();
            int maxSec = level.getMaxSectionY();
            for (int sy = minSec; sy <= maxSec; sy++) {
                CACHE.invalidateDiffSection(cx, sy, cz);
            }
        });

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (mc.level == null || mc.player == null) return;
            if (!LiveScene.shared().isRenderingEnabled() || !showDiffOverlays) return;
            if (++diffTickCounter >= 20) {
                diffTickCounter = 0;
                int px = mc.player.getBlockX() >> 4;
                int py = mc.player.getBlockY() >> 4;
                int pz = mc.player.getBlockZ() >> 4;
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        for (int dx = -1; dx <= 1; dx++) {
                            CACHE.invalidateDiffSection(px + dx, py + dy, pz + dz);
                        }
                    }
                }
            }
        });
    }

    public static float ghostAlpha() {
        return ghostAlpha;
    }

    public static void setGhostAlpha(float alpha) {
        ghostAlpha = Math.max(0.1f, Math.min(1.0f, alpha));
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
        CACHE.invalidateDiffAt(pos);
    }

    public static void invalidateAll() {
        CACHE.invalidateAll();
    }

    private static void onAfterOpaqueTerrain(LevelTerrainRenderContext ctx) {
        LiveScene scene = LiveScene.shared();
        if (!scene.isRenderingEnabled()) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;

        CACHE.sync(scene, VitruviusLayerState.shared(), mc.level, showDiffOverlays);

        if (ghostAlpha < 0.99f) {
            // Ghosted mode draws all layers in the translucent pass instead
            return;
        }

        var camState = ctx.levelState().cameraRenderState;
        if (camState == null || camState.pos == null || camState.viewRotationMatrix == null) return;
        Vec3 camPos = camState.pos;
        var frustum = camState.cullFrustum;

        int renderDistBlocks = (mc.options.renderDistance().get() + 1) * 16;
        double maxDistSq = (double) renderDistBlocks * renderDistBlocks;

        List<DrawItem> solids = new ArrayList<>();
        List<DrawItem> cutouts = new ArrayList<>();
        int maxIndices = 0;

        for (SectionMeshCache.GpuSection sec : CACHE.sections()) {
            if (sec.solid == null && sec.cutout == null) continue;
            if (!isSectionVisible(sec, camPos, frustum, maxDistSq)) continue;

            float ox = (float) ((sec.sx << 4) - camPos.x);
            float oy = (float) ((sec.sy << 4) - camPos.y);
            float oz = (float) ((sec.sz << 4) - camPos.z);

            if (sec.solid != null) {
                solids.add(new DrawItem(sec.solid, ox, oy, oz));
                maxIndices = Math.max(maxIndices, sec.solid.indexCount);
            }
            if (sec.cutout != null) {
                cutouts.add(new DrawItem(sec.cutout, ox, oy, oz));
                maxIndices = Math.max(maxIndices, sec.cutout.indexCount);
            }
        }

        if (solids.isEmpty() && cutouts.isEmpty()) return;

        drawBatches(mc, camState.viewRotationMatrix, WHITE, maxIndices,
                solids.isEmpty() ? null : new Batch(RenderTypes.solidMovingBlock(), solids),
                cutouts.isEmpty() ? null : new Batch(RenderTypes.cutoutMovingBlock(), cutouts));
    }

    private static void onAfterTranslucentTerrain(LevelTerrainRenderContext ctx) {
        LiveScene scene = LiveScene.shared();
        if (!scene.isRenderingEnabled()) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;

        var camState = ctx.levelState().cameraRenderState;
        if (camState == null || camState.pos == null || camState.viewRotationMatrix == null) return;
        Vec3 camPos = camState.pos;
        var frustum = camState.cullFrustum;

        int renderDistBlocks = (mc.options.renderDistance().get() + 1) * 16;
        double maxDistSq = (double) renderDistBlocks * renderDistBlocks;
        double maxDiffDistSq = 64.0 * 64.0;

        float alpha = ghostAlpha;
        boolean ghosted = alpha < 0.99f;

        List<DrawItem> translucents = new ArrayList<>();
        List<DrawItem> diffs = new ArrayList<>();
        int maxIndices = 0;

        for (SectionMeshCache.GpuSection sec : CACHE.sections()) {
            boolean wantBlocks = ghosted ? sec.hasBlocks() : sec.translucent != null;
            boolean wantDiffs = showDiffOverlays && sec.diffs != null;
            if (!wantBlocks && !wantDiffs) continue;

            double cx = (sec.sx << 4) + 8.0;
            double cy = (sec.sy << 4) + 8.0;
            double cz = (sec.sz << 4) + 8.0;
            double dx = cx - camPos.x;
            double dy = cy - camPos.y;
            double dz = cz - camPos.z;
            double distSq = dx * dx + dy * dy + dz * dz;
            if (distSq > maxDistSq) continue;
            if (frustum != null && !isInFrustum(frustum, sec)) continue;

            float ox = (float) ((sec.sx << 4) - camPos.x);
            float oy = (float) ((sec.sy << 4) - camPos.y);
            float oz = (float) ((sec.sz << 4) - camPos.z);

            if (ghosted) {
                if (sec.solid != null) {
                    translucents.add(new DrawItem(sec.solid, ox, oy, oz));
                    maxIndices = Math.max(maxIndices, sec.solid.indexCount);
                }
                if (sec.cutout != null) {
                    translucents.add(new DrawItem(sec.cutout, ox, oy, oz));
                    maxIndices = Math.max(maxIndices, sec.cutout.indexCount);
                }
                if (sec.translucent != null) {
                    translucents.add(new DrawItem(sec.translucent, ox, oy, oz));
                    maxIndices = Math.max(maxIndices, sec.translucent.indexCount);
                }
            } else if (sec.translucent != null) {
                translucents.add(new DrawItem(sec.translucent, ox, oy, oz));
                maxIndices = Math.max(maxIndices, sec.translucent.indexCount);
            }

            if (wantDiffs && distSq <= maxDiffDistSq) {
                diffs.add(new DrawItem(sec.diffs, ox, oy, oz));
                maxIndices = Math.max(maxIndices, sec.diffs.indexCount);
            }
        }

        if (translucents.isEmpty() && diffs.isEmpty()) return;

        Matrix4f modelView = camState.viewRotationMatrix;
        Vector4f blockColor = ghosted ? new Vector4f(1f, 1f, 1f, alpha) : WHITE;
        if (!translucents.isEmpty()) {
            drawBatches(mc, modelView, blockColor, maxIndices,
                    new Batch(RenderTypes.translucentMovingBlock(), translucents));
        }
        if (!diffs.isEmpty()) {
            drawBatches(mc, modelView, WHITE, maxIndices,
                    new Batch(RenderTypes.debugQuads(), diffs));
        }
    }

    private record Batch(RenderType renderType, List<DrawItem> items) {}

    private static void drawBatches(
            Minecraft mc,
            Matrix4f modelView,
            Vector4f colorModulator,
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
                        colorModulator,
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
        if (!showPlaceholders) return;
        LiveScene scene = LiveScene.shared();
        if (!scene.isRenderingEnabled()) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.levelRenderer == null || mc.level == null) return;

        List<Box> blockEntities = scene.blockEntityPlaceholders();
        List<Box> entities = scene.entityPlaceholders();
        if (blockEntities.isEmpty() && entities.isEmpty()) return;

        var camState = ctx.levelState().cameraRenderState;
        Vec3 camPos = camState != null ? camState.pos : null;
        if (camPos == null) return;

        double maxDistSq = 64.0 * 64.0;
        VitruviusLayerState layers = VitruviusLayerState.shared();

        try (var ignored = mc.levelRenderer.collectPerFrameRenderThreadGizmos()) {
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
    }
}
