package dev.vitruvius.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.scene.LiveScene;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * Standalone OpenGL + Vulkan compatible close-range schematic renderer for Minecraft 26.3.
 * Uses Fabric's {@link LevelRenderEvents}, Mojang {@link RenderTypes}, {@link SubmitNodeCollector},
 * and {@link Gizmos} with zero raw OpenGL calls.
 */
public final class VitruviusWorldRenderer {
    private static final int FULL_BRIGHT = 0x00F000F0;
    private static final double DIFF_INFLATE = 0.004;

    private static final SectionMeshCache CACHE = new SectionMeshCache();

    private static volatile boolean initialized;
    private static volatile float ghostAlpha = 0.75f;
    private static volatile boolean showDiffOverlays = true;
    private static volatile boolean showPlaceholders = true;
    private static int diffTickCounter;

    private VitruviusWorldRenderer() {}

    public static void init() {
        if (initialized) return;
        initialized = true;

        LevelRenderEvents.COLLECT_SUBMITS.register(VitruviusWorldRenderer::onCollectSubmits);
        LevelRenderEvents.BEFORE_GIZMOS.register(VitruviusWorldRenderer::onBeforeGizmos);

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
            if (++diffTickCounter >= 10) {
                diffTickCounter = 0;
                int px = mc.player.getBlockX() >> 4;
                int py = mc.player.getBlockY() >> 4;
                int pz = mc.player.getBlockZ() >> 4;
                for (int dy = -2; dy <= 2; dy++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        for (int dx = -2; dx <= 2; dx++) {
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

    private static void onCollectSubmits(LevelRenderContext ctx) {
        LiveScene scene = LiveScene.shared();
        if (!scene.isRenderingEnabled()) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;

        CACHE.sync(scene, VitruviusLayerState.shared(), mc.level, showDiffOverlays);

        var camState = ctx.levelState().cameraRenderState;
        if (camState == null || camState.pos == null) return;
        Vec3 camPos = camState.pos;

        int renderDistBlocks = (mc.options.renderDistance().get() + 2) * 16;
        double maxDistSq = (double) renderDistBlocks * renderDistBlocks;

        PoseStack poseStack = ctx.poseStack();
        poseStack.pushPose();
        poseStack.translate(-camPos.x, -camPos.y, -camPos.z);

        float alphaF = ghostAlpha;
        int alphaByte = Math.round(alphaF * 255.0f);
        boolean ghosted = alphaF < 0.99f;

        SubmitNodeCollector collector = ctx.submitNodeCollector();
        for (SectionMeshBuilder.SectionMesh section : CACHE.sections()) {
            if (section.solid().isEmpty() && section.cutout().isEmpty() && section.translucent().isEmpty()) {
                continue;
            }
            double cx = (section.sx() << 4) + 8.0;
            double cy = (section.sy() << 4) + 8.0;
            double cz = (section.sz() << 4) + 8.0;
            double dx = cx - camPos.x;
            double dy = cy - camPos.y;
            double dz = cz - camPos.z;
            if (dx * dx + dy * dy + dz * dz > maxDistSq) continue;

            if (ghosted) {
                submitQuads(collector, poseStack, RenderTypes.translucentMovingBlock(), section.solid(), alphaByte);
                submitQuads(collector, poseStack, RenderTypes.translucentMovingBlock(), section.cutout(), alphaByte);
                submitQuads(collector, poseStack, RenderTypes.translucentMovingBlock(), section.translucent(), alphaByte);
            } else {
                submitQuads(collector, poseStack, RenderTypes.solidMovingBlock(), section.solid(), 255);
                submitQuads(collector, poseStack, RenderTypes.cutoutMovingBlock(), section.cutout(), 255);
                submitQuads(collector, poseStack, RenderTypes.translucentMovingBlock(), section.translucent(), 255);
            }
        }

        poseStack.popPose();
    }

    private static void submitQuads(
            SubmitNodeCollector collector,
            PoseStack poseStack,
            RenderType renderType,
            List<SectionMeshBuilder.Quad> quads,
            int alphaByte
    ) {
        if (quads.isEmpty()) return;
        collector.submitCustomGeometry(poseStack, renderType, (pose, consumer) -> {
            for (int i = 0, n = quads.size(); i < n; i++) {
                emitQuad(pose, consumer, quads.get(i), alphaByte);
            }
        });
    }

    private static void emitQuad(
            PoseStack.Pose pose,
            VertexConsumer consumer,
            SectionMeshBuilder.Quad q,
            int alphaByte
    ) {
        int r = Math.min(255, Math.round(((q.rgb() >> 16) & 0xFF) * q.shade()));
        int g = Math.min(255, Math.round(((q.rgb() >> 8) & 0xFF) * q.shade()));
        int b = Math.min(255, Math.round((q.rgb() & 0xFF) * q.shade()));
        int argb = (alphaByte << 24) | (r << 16) | (g << 8) | b;

        consumer.addVertex(pose, q.x0(), q.y0(), q.z0())
                .setColor(argb).setUv(q.u0(), q.v0()).setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(FULL_BRIGHT).setNormal(pose, q.nx(), q.ny(), q.nz());
        consumer.addVertex(pose, q.x1(), q.y1(), q.z1())
                .setColor(argb).setUv(q.u1(), q.v1()).setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(FULL_BRIGHT).setNormal(pose, q.nx(), q.ny(), q.nz());
        consumer.addVertex(pose, q.x2(), q.y2(), q.z2())
                .setColor(argb).setUv(q.u2(), q.v2()).setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(FULL_BRIGHT).setNormal(pose, q.nx(), q.ny(), q.nz());
        consumer.addVertex(pose, q.x3(), q.y3(), q.z3())
                .setColor(argb).setUv(q.u3(), q.v3()).setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(FULL_BRIGHT).setNormal(pose, q.nx(), q.ny(), q.nz());
    }

    private static void onBeforeGizmos(LevelRenderContext ctx) {
        LiveScene scene = LiveScene.shared();
        if (!scene.isRenderingEnabled()) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.levelRenderer == null || mc.level == null) return;

        var camState = ctx.levelState().cameraRenderState;
        Vec3 camPos = camState != null ? camState.pos : null;
        if (camPos == null) return;

        double maxDiffDistSq = 96.0 * 96.0;
        VitruviusLayerState layers = VitruviusLayerState.shared();

        try (var ignored = mc.levelRenderer.collectPerFrameRenderThreadGizmos()) {
            if (showDiffOverlays) {
                for (SectionMeshBuilder.SectionMesh section : CACHE.sections()) {
                    List<SectionMeshBuilder.DiffBox> diffs = section.diffs();
                    if (diffs.isEmpty()) continue;
                    double cx = (section.sx() << 4) + 8.0;
                    double cy = (section.sy() << 4) + 8.0;
                    double cz = (section.sz() << 4) + 8.0;
                    double dx = cx - camPos.x;
                    double dy = cy - camPos.y;
                    double dz = cz - camPos.z;
                    if (dx * dx + dy * dy + dz * dz > maxDiffDistSq) continue;

                    for (SectionMeshBuilder.DiffBox box : diffs) {
                        drawDiffFaces(box);
                    }
                }
            }

            if (showPlaceholders) {
                for (Box b : scene.blockEntityPlaceholders()) {
                    if (!layers.shows(b.min().x(), b.min().y(), b.min().z())) continue;
                    AABB aabb = new AABB(
                            b.min().x() + 0.05, b.min().y() + 0.05, b.min().z() + 0.05,
                            b.maxExclusive().x() - 0.05, b.maxExclusive().y() - 0.05, b.maxExclusive().z() - 0.05
                    );
                    Gizmos.cuboid(aabb, GizmoStyle.stroke(0xAA22D3EE, 1.5f));
                }
                for (Box b : scene.entityPlaceholders()) {
                    if (!layers.shows(b.min().x(), b.min().y(), b.min().z())) continue;
                    AABB aabb = new AABB(
                            b.min().x() + 0.1, b.min().y() + 0.1, b.min().z() + 0.1,
                            b.maxExclusive().x() - 0.1, b.maxExclusive().y() - 0.1, b.maxExclusive().z() - 0.1
                    );
                    Gizmos.cuboid(aabb, GizmoStyle.stroke(0xAAF472B6, 1.5f));
                }
            }
        }
    }

    private static void drawDiffFaces(SectionMeshBuilder.DiffBox box) {
        double x0 = box.x() - DIFF_INFLATE;
        double y0 = box.y() - DIFF_INFLATE;
        double z0 = box.z() - DIFF_INFLATE;
        double x1 = box.x() + 1.0 + DIFF_INFLATE;
        double y1 = box.y() + 1.0 + DIFF_INFLATE;
        double z1 = box.z() + 1.0 + DIFF_INFLATE;

        int rgb = box.argb() & 0xFFFFFF;
        int stroke = 0xCC000000 | rgb;
        int fill = 0x33000000 | rgb;
        GizmoStyle style = GizmoStyle.strokeAndFill(stroke, 1.25f, fill);

        int mask = box.faceMask();
        if ((mask & (1 << Direction.DOWN.ordinal())) != 0) {
            Gizmos.rect(new Vec3(x0, y0, z1), new Vec3(x0, y0, z0), new Vec3(x1, y0, z0), new Vec3(x1, y0, z1), style);
        }
        if ((mask & (1 << Direction.UP.ordinal())) != 0) {
            Gizmos.rect(new Vec3(x0, y1, z0), new Vec3(x0, y1, z1), new Vec3(x1, y1, z1), new Vec3(x1, y1, z0), style);
        }
        if ((mask & (1 << Direction.NORTH.ordinal())) != 0) {
            Gizmos.rect(new Vec3(x1, y1, z0), new Vec3(x1, y0, z0), new Vec3(x0, y0, z0), new Vec3(x0, y1, z0), style);
        }
        if ((mask & (1 << Direction.SOUTH.ordinal())) != 0) {
            Gizmos.rect(new Vec3(x0, y1, z1), new Vec3(x0, y0, z1), new Vec3(x1, y0, z1), new Vec3(x1, y1, z1), style);
        }
        if ((mask & (1 << Direction.WEST.ordinal())) != 0) {
            Gizmos.rect(new Vec3(x0, y1, z0), new Vec3(x0, y0, z0), new Vec3(x0, y0, z1), new Vec3(x0, y1, z1), style);
        }
        if ((mask & (1 << Direction.EAST.ordinal())) != 0) {
            Gizmos.rect(new Vec3(x1, y1, z1), new Vec3(x1, y0, z1), new Vec3(x1, y0, z0), new Vec3(x1, y1, z0), style);
        }
    }
}
