package dev.vitruvius.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import dev.vitruvius.editor.EditorMode;
import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Mirror;
import dev.vitruvius.editor.core.Rot;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.SignTextData;
import dev.vitruvius.editor.workbench.Vec3d;
import dev.vitruvius.editor.world.Gizmo;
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
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.font.TextRenderable;
import net.minecraft.client.renderer.DynamicGpuData;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;

/**
 * Standalone persistent-VBO close-range schematic renderer for Minecraft 26.3 (OpenGL + Vulkan).
 *
 * <p>Each {@code 16x16x16} section is built off-thread and uploaded ONCE into persistent RenderPearl
 * {@link GpuBuffer}s. Each frame simply binds the pipeline/textures and issues GPU draw calls with
 * per-section {@link DynamicGpuData.Transform} matrices — zero per-frame vertex building or CPU->GPU
 * uploads, including live ghost previews for asset drag/placement and {@code G}/{@code R}/{@code Ctrl+M}
 * transforms.
 *
 * <p>Cached {@link SignTextData.Label} lists per section are also rendered in {@code END_MAIN} with
 * distance &amp; backface culling, respecting active ghost transforms and opacity.
 */
public final class VitruviusWorldRenderer {
    private static final Matrix4f IDENTITY = new Matrix4f();
    private static final Vector3f ZERO_OFFSET = new Vector3f();
    private static final Vector4f WHITE = new Vector4f(1f, 1f, 1f, 1f);
    private static final int FULL_BRIGHT = 0x00F000F0;

    private static final float ANCHOR_ALPHA = 0.20f;
    private static final double SIGN_CULL_DIST_SQ = 48.0 * 48.0;
    private static final float SIGN_NORMAL_NUDGE = 0.008f;
    private static final float MAX_SIGN_SCALE = 0.014f;

    private static final SectionMeshCache CACHE = new SectionMeshCache();

    private static volatile boolean initialized;
    private static volatile float ghostAlpha = 0.70f;
    private static volatile boolean showDiffOverlays = true;
    private static volatile boolean showPlaceholders = true;
    private static int diffTickCounter;
    private static long lastPerfLogNs;

    // Cached reversed-winding index buffer for mirrored (det < 0) ghost previews (OpenGL + Vulkan + Metal safe)
    private static GpuBuffer reversedIndexBuffer;
    private static int reversedIndexCapacity;

    // Reusable per-RenderType GPU vertex buffers for sign text (grown as needed, closed on disconnect)
    private static final Map<RenderType, GpuBuffer> SIGN_VBOS = new HashMap<>();

    // Prepared off-pass frame data (built in BEFORE_RENDER_PASS, drawn at executeSolid RETURN before water)
    private static PreparedFrame pendingFrame;
    private static boolean drewThisFrame;

    private record DrawItem(SectionMeshCache.GpuLayer layer, Matrix4f modelView, float opacity) {}
    private record Batch(RenderType renderType, Vector4f colorModulator, List<DrawItem> items, boolean reversedWinding) {}
    private record SignDraw(SignTextData.Label label, GhostTransformMath.SignFrame frame, float opacity) {}
    private record SignBatch(RenderType renderType, GpuBuffer vbo, int indexCount) {}
    private record PreparedFrame(
            List<PreparedRenderType> preparedList,
            List<GpuBufferSlice[]> slicesList,
            List<List<DrawItem>> itemsList,
            List<Boolean> reversedList,
            List<SignBatch> signBatches,
            List<PreparedRenderType> signPrepared,
            GpuBufferSlice identitySlice,
            GpuBuffer normalIndexBuffer,
            IndexType normalIndexType,
            GpuBuffer revIndexBuffer,
            long syncNs,
            long prepNs,
            int drawCount,
            int signCount
    ) {}

    private VitruviusWorldRenderer() {}

    public static void init() {
        if (initialized) return;
        initialized = true;

        LevelRenderEvents.BEFORE_RENDER_PASS.register(VitruviusWorldRenderer::onBeforeRenderPass);
        LevelRenderEvents.END_MAIN.register(VitruviusWorldRenderer::onEndMain);
        LevelRenderEvents.BEFORE_GIZMOS.register(VitruviusWorldRenderer::onBeforeGizmos);
        SchematicLoadingHud.init();

        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            CACHE.invalidateAll();
            GhostPreviewCache.shared().invalidateAll();
            closeDynamicBuffers();
        });

        ClientChunkEvents.CHUNK_LOAD.register((level, chunk) -> {
            int cx = chunk.getPos().x();
            int cz = chunk.getPos().z();
            int minSec = level.getMinSectionY();
            int maxSec = level.getMaxSectionY();
            for (int sy = minSec; sy <= maxSec; sy++) {
                CACHE.invalidateWorldSection(cx, sy, cz);
                // Neighbor sections need border-face diff culling refreshed once this chunk loads.
                CACHE.invalidateDiffSection(cx - 1, sy, cz);
                CACHE.invalidateDiffSection(cx + 1, sy, cz);
                CACHE.invalidateDiffSection(cx, sy, cz - 1);
                CACHE.invalidateDiffSection(cx, sy, cz + 1);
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

    private static void closeDynamicBuffers() {
        pendingFrame = null;
        drewThisFrame = false;
        if (reversedIndexBuffer != null && !reversedIndexBuffer.isClosed()) {
            reversedIndexBuffer.close();
        }
        reversedIndexBuffer = null;
        reversedIndexCapacity = 0;
        for (GpuBuffer buf : SIGN_VBOS.values()) {
            if (buf != null && !buf.isClosed()) buf.close();
        }
        SIGN_VBOS.clear();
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
        GhostPreviewCache.shared().invalidateAll();
    }

    public static SectionMeshCache.Progress meshProgress() {
        return CACHE.progress();
    }

    private static void onBeforeRenderPass(LevelTerrainRenderContext ctx) {
        pendingFrame = null;
        drewThisFrame = false;
        dev.vitruvius.perf.PerfMonitor.get().beginFrame();
        pendingFrame = prepareFrame(ctx.levelState().cameraRenderState);
    }

    /**
     * Draws prepared schematic/ghost/diff/sign geometry into Minecraft's live main {@link RenderPass}
     * right after {@code executeSolid} finishes and before translucent water renders (Classic + OIT).
     */
    public static void renderPreparedIntoPass(RenderPass pass) {
        PreparedFrame frame = pendingFrame;
        pendingFrame = null;
        if (frame == null || pass == null) return;
        drewThisFrame = true;

        var perf = dev.vitruvius.perf.PerfMonitor.get();
        long tDraw0 = System.nanoTime();
        executePrepared(pass, frame);
        long tDraw1 = System.nanoTime();
        perf.record(dev.vitruvius.perf.PerfSlot.RENDER_DRAW, tDraw1 - tDraw0, tDraw0);
        long total = frame.syncNs() + frame.prepNs() + (tDraw1 - tDraw0);
        if (total >= 16_000_000L) {
            perf.incCounter(dev.vitruvius.perf.PerfCounter.RENDER_STALLS);
        }
        if (total > 8_000_000L && tDraw1 - lastPerfLogNs > 3_000_000_000L) {
            lastPerfLogNs = tDraw1;
            System.out.printf("[Vitruvius perf] sync=%.2fms prep=%.2fms draw=%.2fms draws=%d cachedSections=%d signs=%d%n",
                    frame.syncNs() / 1e6, frame.prepNs() / 1e6, (tDraw1 - tDraw0) / 1e6,
                    frame.drawCount(), CACHE.sections().size(), frame.signCount());
        }
    }

    private static void onEndMain(LevelRenderContext ctx) {
        if (drewThisFrame) {
            pendingFrame = null;
            drewThisFrame = false;
            return;
        }
        PreparedFrame frame = pendingFrame;
        pendingFrame = null;
        if (frame == null) {
            frame = prepareFrame(ctx.levelState().cameraRenderState);
        }
        if (frame == null) return;

        Minecraft mc = Minecraft.getInstance();
        GpuDevice device = RenderSystem.tryGetDevice();
        if (device == null) return;
        RenderTarget target = mc.gameRenderer.mainRenderTarget();
        if (target == null || target.getColorTextureView() == null) return;

        var perf = dev.vitruvius.perf.PerfMonitor.get();
        long tDraw0 = System.nanoTime();
        CommandEncoder encoder = device.createCommandEncoder();
        try (RenderPass pass = target.getDepthTextureView() != null
                ? encoder.createRenderPass(() -> "vitruvius-sections",
                        target.getColorTextureView(), Optional.empty(),
                        target.getDepthTextureView(), OptionalDouble.empty())
                : encoder.createRenderPass(() -> "vitruvius-sections",
                        target.getColorTextureView(), Optional.empty())) {
            executePrepared(pass, frame);
        }
        long tDraw1 = System.nanoTime();
        perf.record(dev.vitruvius.perf.PerfSlot.RENDER_DRAW, tDraw1 - tDraw0, tDraw0);
        perf.incCounter(dev.vitruvius.perf.PerfCounter.FALLBACK_DRAWS);
        long total = frame.syncNs() + frame.prepNs() + (tDraw1 - tDraw0);
        if (total >= 16_000_000L) {
            perf.incCounter(dev.vitruvius.perf.PerfCounter.RENDER_STALLS);
        }
        if (total > 8_000_000L && tDraw1 - lastPerfLogNs > 3_000_000_000L) {
            lastPerfLogNs = tDraw1;
            System.out.printf("[Vitruvius perf] fallback sync=%.2fms prep=%.2fms draw=%.2fms draws=%d cachedSections=%d signs=%d%n",
                    frame.syncNs() / 1e6, frame.prepNs() / 1e6, (tDraw1 - tDraw0) / 1e6,
                    frame.drawCount(), CACHE.sections().size(), frame.signCount());
        }
    }

    private static PreparedFrame prepareFrame(net.minecraft.client.renderer.state.level.CameraRenderState camState) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return null;

        if (camState == null || camState.pos == null || camState.viewRotationMatrix == null) return null;
        Vec3 camPos = camState.pos;
        var frustum = camState.cullFrustum;
        Matrix4f modelView = camState.viewRotationMatrix;

        LiveScene scene = LiveScene.shared();
        boolean renderScene = scene.isRenderingEnabled();

        // Active editor state (optional — works cleanly outside editor mode too)
        EditorSession session = EditorMode.isActive() ? EditorSession.get() : null;
        Gizmo.Preview gizmoPreview = session != null ? session.gizmo.preview() : null;
        Gizmo.GhostTransform activeGhost = gizmoPreview != null ? gizmoPreview.ghost() : null;
        boolean copyPreview = gizmoPreview != null && gizmoPreview.copy();
        Set<UUID> movingOwners = activeGhost != null ? activeGhost.ownerIds() : Set.of();

        var perf = dev.vitruvius.perf.PerfMonitor.get();
        long t0 = System.nanoTime();
        if (renderScene) {
            CACHE.sync(scene, VitruviusLayerState.shared(), mc.level, showDiffOverlays, camPos.x, camPos.y, camPos.z);
        }
        long t1 = System.nanoTime();
        perf.record(dev.vitruvius.perf.PerfSlot.RENDER_SYNC, t1 - t0, t0);
        int cachedSections = CACHE.sections().size();
        int drawnSections = 0;
        int culledSections = 0;

        float alpha = ghostAlpha;
        boolean ghosted = usesGhostTint(alpha);

        List<DrawItem> solids = new ArrayList<>(Math.min(cachedSections, 512));
        List<DrawItem> cutouts = new ArrayList<>();
        List<DrawItem> translucents = new ArrayList<>();
        List<DrawItem> ghostBlocks = new ArrayList<>();
        List<DrawItem> ghostBlocksMirrored = new ArrayList<>();
        List<DrawItem> diffs = new ArrayList<>();
        List<SignDraw> signDraws = new ArrayList<>();
        int maxNormalIndices = 0;
        int maxMirroredIndices = 0;

        if (renderScene) {
            ChunkHandoff handoff = chunkHandoff(mc, camPos);
            record VisibleSection(SectionMeshCache.GpuSection sec, double distSq, float ox, float oy, float oz) {}
            List<VisibleSection> visible = new ArrayList<>(Math.min(cachedSections, 1024));

            for (SectionMeshCache.GpuSection sec : CACHE.sections()) {
                boolean wantBlocks = sec.hasBlocks() || !sec.signs.isEmpty();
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

                boolean isMoving = !movingOwners.isEmpty() && !Collections.disjoint(sec.ownerIds, movingOwners);
                // Don't frustum-cull moving sections by their static bounds since their preview can swing into view
                if (!isMoving && frustum != null && !isInFrustum(frustum, sec)) {
                    culledSections++;
                    continue;
                }

                float ox = (float) ((sec.sx << 4) - camPos.x);
                float oy = (float) ((sec.sy << 4) - camPos.y);
                float oz = (float) ((sec.sz << 4) - camPos.z);
                visible.add(new VisibleSection(sec, distSq, ox, oy, oz));
            }
            drawnSections = visible.size();

            // Back-to-front for translucent ghost blending; front-to-back for opaque early-Z rejection.
            if (ghosted) {
                visible.sort((a, b) -> Double.compare(b.distSq(), a.distSq()));
            } else {
                visible.sort((a, b) -> Double.compare(a.distSq(), b.distSq()));
            }

            for (VisibleSection vs : visible) {
                SectionMeshCache.GpuSection sec = vs.sec();
                float ox = vs.ox(), oy = vs.oy(), oz = vs.oz();
                Matrix4f sectionMv = new Matrix4f(modelView).translate(ox, oy, oz);

                boolean anyMoving = !movingOwners.isEmpty() && !Collections.disjoint(sec.ownerIds, movingOwners);
                boolean allMoving = anyMoving && movingOwners.containsAll(sec.ownerIds);

                float staticOpacity = (allMoving && !copyPreview) ? ANCHOR_ALPHA : 1.0f;
                if (sec.solid != null) {
                    solids.add(new DrawItem(sec.solid, sectionMv, staticOpacity));
                    maxNormalIndices = Math.max(maxNormalIndices, sec.solid.indexCount);
                }
                if (sec.cutout != null) {
                    cutouts.add(new DrawItem(sec.cutout, sectionMv, staticOpacity));
                    maxNormalIndices = Math.max(maxNormalIndices, sec.cutout.indexCount);
                }
                if (sec.translucent != null) {
                    translucents.add(new DrawItem(sec.translucent, sectionMv, staticOpacity));
                    maxNormalIndices = Math.max(maxNormalIndices, sec.translucent.indexCount);
                }
                for(var entry:sec.components.entrySet()){
                    if(!scene.componentVisible(entry.getKey())) continue;
                    var part=entry.getValue();
                    if (part.solid != null) {
                        solids.add(new DrawItem(part.solid, sectionMv, staticOpacity));
                        maxNormalIndices = Math.max(maxNormalIndices, part.solid.indexCount);
                    }
                    if (part.cutout != null) {
                        cutouts.add(new DrawItem(part.cutout, sectionMv, staticOpacity));
                        maxNormalIndices = Math.max(maxNormalIndices, part.cutout.indexCount);
                    }
                    if (part.translucent != null) {
                        translucents.add(new DrawItem(part.translucent, sectionMv, staticOpacity));
                        maxNormalIndices = Math.max(maxNormalIndices, part.translucent.indexCount);
                    }
                }
                if (showDiffOverlays && sec.diffs != null && !allMoving) {
                    float opacity = handoff.overlayOpacity(sec.sx, sec.sz);
                    if (opacity > 0) {
                        diffs.add(new DrawItem(sec.diffs, sectionMv, opacity));
                        maxNormalIndices = Math.max(maxNormalIndices, sec.diffs.indexCount);
                    }
                }

                // Static signs (dimmed to ANCHOR_ALPHA for moving owners unless duplicating)
                if (!sec.signs.isEmpty()) {
                    float baseAlpha = ghosted ? alpha : 1.0f;
                    for (LiveScene.SectionSign ss : sec.signs) {
                        if (!dev.vitruvius.editor.EditorSession.selectedOwner(ss.ownerId())
                                || !LiveScene.shared().visibleSign(ss)) continue;
                        boolean signMoves = anyMoving && movingOwners.contains(ss.ownerId());
                        float sOpacity = (signMoves && !copyPreview) ? ANCHOR_ALPHA : baseAlpha;
                        collectSignIfVisible(ss.label(), camPos, sOpacity, signDraws);
                        if (signMoves && activeGhost != null) {
                            GhostTransformMath.SignFrame mf = GhostTransformMath.transformSignFrame(
                                    ss.label(), activeGhost.pivot(), activeGhost.delta(), activeGhost.rot(), activeGhost.mirror());
                            collectSignIfVisible(ss.label(), mf, camPos, alpha, signDraws);
                        }
                    }
                }

                // Live transform ghost preview (reuse ALREADY-UPLOADED persistent GPU buffers!)
                if (anyMoving && activeGhost != null) {
                    Matrix4f pivotMat = GhostTransformMath.pivotMatrix(
                            activeGhost.pivot(), activeGhost.delta(), activeGhost.rot(), activeGhost.mirror(),
                            sec.sx << 4, sec.sy << 4, sec.sz << 4,
                            camPos.x, camPos.y, camPos.z
                    );
                    boolean mirrored = GhostTransformMath.requiresFlippedWinding(pivotMat);
                    Matrix4f ghostMv = new Matrix4f(modelView).mul(pivotMat);
                    SectionMeshCache.GpuSection sourceSec = allMoving
                            ? sec
                            : GhostPreviewCache.shared().getOrRequestMixed(
                                    sec.sx, sec.sy, sec.sz, movingOwners, scene, VitruviusLayerState.shared().read());
                    if (sourceSec != null) {
                        List<DrawItem> targetList = mirrored ? ghostBlocksMirrored : ghostBlocks;
                        int maxIdx = addSectionGhost(targetList, sourceSec, ghostMv, 1.0f);
                        if (mirrored) maxMirroredIndices = Math.max(maxMirroredIndices, maxIdx);
                        else maxNormalIndices = Math.max(maxNormalIndices, maxIdx);
                    }
                }
            }
        }

        // Live asset drag / placement ghost preview (.litematic, .lasm, AssetLibraryPanel HDAs)
        if (session != null && session.hasActivePlacement()) {
            Path ghostFile = session.activeGhostFile();
            if (ghostFile != null) {
                GhostPreviewCache.PreviewAsset asset = GhostPreviewCache.shared().getOrRequest(ghostFile);
                if (asset != null && asset.ready()) {
                    Vec3i at = session.surfaceBlockAtCursor();
                    Transform tr = session.activePlacementTransform(at);
                    Rot rot = tr.rot();
                    Mirror mirror = tr.mirror();
                    boolean mirrored = GhostTransformMath.requiresFlippedWinding(rot, mirror);
                    List<DrawItem> targetList = mirrored ? ghostBlocksMirrored : ghostBlocks;
                    for (SectionMeshCache.GpuSection sec : asset.sections) {
                        Matrix4f placeMat = GhostTransformMath.placementMatrix(
                                at, rot, mirror,
                                sec.sx << 4, sec.sy << 4, sec.sz << 4,
                                camPos.x, camPos.y, camPos.z
                        );
                        Matrix4f ghostMv = new Matrix4f(modelView).mul(placeMat);
                        int maxIdx = addSectionGhost(targetList, sec, ghostMv, 1.0f);
                        if (mirrored) maxMirroredIndices = Math.max(maxMirroredIndices, maxIdx);
                        else maxNormalIndices = Math.max(maxNormalIndices, maxIdx);

                        if (!sec.signs.isEmpty()) {
                            for (LiveScene.SectionSign ss : sec.signs) {
                                GhostTransformMath.SignFrame sf = GhostTransformMath.transformSignFrame(
                                        ss.label(), Vec3i.ZERO, at, rot, mirror);
                                collectSignIfVisible(ss.label(), sf, camPos, alpha, signDraws);
                            }
                        }
                    }
                }
            }
        }

        perf.setCounter(dev.vitruvius.perf.PerfCounter.SECTIONS_CACHED, cachedSections);
        perf.setCounter(dev.vitruvius.perf.PerfCounter.SECTIONS_DRAWN, drawnSections);
        perf.setCounter(dev.vitruvius.perf.PerfCounter.SECTIONS_CULLED, culledSections);
        perf.setCounter(dev.vitruvius.perf.PerfCounter.SIGN_LABELS_DRAWN, signDraws.size());

        if (maxNormalIndices <= 0 && maxMirroredIndices <= 0 && signDraws.isEmpty()) {
            perf.record(dev.vitruvius.perf.PerfSlot.RENDER_PREP, System.nanoTime() - t1, t1);
            perf.setCounter(dev.vitruvius.perf.PerfCounter.DRAW_CALLS, 0);
            perf.setCounter(dev.vitruvius.perf.PerfCounter.PIPELINE_SWITCHES, 0);
            return null;
        }

        Vector4f blockColor = ghosted ? new Vector4f(0.90f, 0.96f, 1.0f, alpha) : WHITE;
        Vector4f previewColor = new Vector4f(0.90f, 0.96f, 1.0f, Math.min(0.85f, alpha));
        boolean useTranslucentForStatic = ghosted;
        RenderType solidRt = useTranslucentForStatic ? RenderTypes.translucentMovingBlock() : RenderTypes.solidMovingBlock();
        RenderType cutoutRt = useTranslucentForStatic ? RenderTypes.translucentMovingBlock() : RenderTypes.cutoutMovingBlock();
        Vector4f solidColor = useTranslucentForStatic ? blockColor : WHITE;

        // If any static section is dimmed to ANCHOR_ALPHA (0.20f) while solidPreview is on, draw dimmed items translucent
        List<DrawItem> dimmedStatic = null;
        if (!useTranslucentForStatic && activeGhost != null && !copyPreview) {
            dimmedStatic = new ArrayList<>();
            moveDimmed(solids, dimmedStatic);
            moveDimmed(cutouts, dimmedStatic);
        }

        int maxIdxAll = Math.max(maxNormalIndices, maxMirroredIndices);
        long tSign0 = System.nanoTime();
        List<SignBatch> signBatches = signDraws.isEmpty() ? List.of() : buildSignBatches(mc, signDraws, camPos);
        long signNs = System.nanoTime() - tSign0;
        if (!signDraws.isEmpty()) {
            perf.record(dev.vitruvius.perf.PerfSlot.RENDER_SIGNS, signNs, tSign0);
        }
        for (SignBatch sb : signBatches) {
            maxIdxAll = Math.max(maxIdxAll, sb.indexCount());
        }

        if (maxIdxAll <= 0) {
            perf.record(dev.vitruvius.perf.PerfSlot.RENDER_PREP, Math.max(0L, (System.nanoTime() - t1) - signNs), t1);
            return null;
        }

        int drawCount = solids.size() + cutouts.size() + translucents.size() + ghostBlocks.size()
                + ghostBlocksMirrored.size() + diffs.size() + signBatches.size()
                + (dimmedStatic == null ? 0 : dimmedStatic.size());

        // Pre-write ALL DynamicGpuData transforms & index buffers BEFORE the main RenderPass opens (Vulkan/Metal-safe!)
        PreparedFrame frame = buildPreparedFrame(modelView, maxNormalIndices, maxMirroredIndices, signBatches,
                t1 - t0, t1, drawCount, signDraws.size(),
                solids.isEmpty() ? null : new Batch(solidRt, solidColor, solids, false),
                cutouts.isEmpty() ? null : new Batch(cutoutRt, solidColor, cutouts, false),
                translucents.isEmpty() ? null : new Batch(RenderTypes.translucentMovingBlock(), blockColor, translucents, false),
                dimmedStatic == null || dimmedStatic.isEmpty() ? null : new Batch(RenderTypes.translucentMovingBlock(), WHITE, dimmedStatic, false),
                ghostBlocks.isEmpty() ? null : new Batch(RenderTypes.translucentMovingBlock(), previewColor, ghostBlocks, false),
                ghostBlocksMirrored.isEmpty() ? null : new Batch(RenderTypes.translucentMovingBlock(), previewColor, ghostBlocksMirrored, true),
                diffs.isEmpty() ? null : new Batch(RenderTypes.debugQuads(), WHITE, diffs, false));
        perf.record(dev.vitruvius.perf.PerfSlot.RENDER_PREP, Math.max(0L, (System.nanoTime() - t1) - signNs), t1);
        return frame;
    }

    private static void moveDimmed(List<DrawItem> from, List<DrawItem> to) {
        var it = from.iterator();
        while (it.hasNext()) {
            DrawItem item = it.next();
            if (item.opacity() < 0.99f) {
                to.add(item);
                it.remove();
            }
        }
    }

    private static int addSectionGhost(List<DrawItem> out, SectionMeshCache.GpuSection sec, Matrix4f mv, float opacity) {
        int max = 0;
        for(var entry:sec.components.entrySet()){
            if(LiveScene.shared().componentVisible(entry.getKey()))
                max=Math.max(max,addSectionGhost(out,entry.getValue(),mv,opacity));
        }
        if (sec.solid != null) {
            out.add(new DrawItem(sec.solid, mv, opacity));
            max = Math.max(max, sec.solid.indexCount);
        }
        if (sec.cutout != null) {
            out.add(new DrawItem(sec.cutout, mv, opacity));
            max = Math.max(max, sec.cutout.indexCount);
        }
        if (sec.translucent != null) {
            out.add(new DrawItem(sec.translucent, mv, opacity));
            max = Math.max(max, sec.translucent.indexCount);
        }
        return max;
    }

    private static void collectSignIfVisible(SignTextData.Label label, Vec3 camPos, float opacity, List<SignDraw> out) {
        GhostTransformMath.SignFrame frame = new GhostTransformMath.SignFrame(label.center(), label.normal(), label.right());
        collectSignIfVisible(label, frame, camPos, opacity, out);
    }

    private static void collectSignIfVisible(
            SignTextData.Label label,
            GhostTransformMath.SignFrame frame,
            Vec3 camPos,
            float opacity,
            List<SignDraw> out
    ) {
        if (opacity < 0.05f) return;
        Vec3d c = frame.center();
        double dx = camPos.x - c.x();
        double dy = camPos.y - c.y();
        double dz = camPos.z - c.z();
        double distSq = dx * dx + dy * dy + dz * dz;
        if (distSq > SIGN_CULL_DIST_SQ) return;
        Vec3d n = frame.normal();
        if (dx * n.x() + dy * n.y() + dz * n.z() <= 0.0) return;
        out.add(new SignDraw(label, frame, opacity));
    }

    private static List<SignBatch> buildSignBatches(Minecraft mc, List<SignDraw> draws, Vec3 camPos) {
        GpuDevice device = RenderSystem.tryGetDevice();
        if (device == null) return List.of();
        Font font = mc.font;
        if (font == null) return List.of();

        record PendingText(TextRenderable renderable, Matrix4f matrix, boolean glow) {}
        Map<RenderType, List<PendingText>> grouped = new HashMap<>();

        for (SignDraw sd : draws) {
            SignTextData.Label label = sd.label();
            String[] lines = label.lines();
            int maxLinePx = 0;
            for (String line : lines) {
                if (line != null && !line.isEmpty()) {
                    maxLinePx = Math.max(maxLinePx, font.width(line));
                }
            }
            if (maxLinePx <= 0) continue;

            float lineH = Math.max(8, font.lineHeight);
            float scaleX = (float) label.plateWidth() / Math.max(40f, maxLinePx + 6f);
            float scaleY = (float) label.plateHeight() / (4f * lineH + 2f);
            float scale = Math.min(MAX_SIGN_SCALE, Math.min(scaleX, scaleY));
            Matrix4f mat = GhostTransformMath.signTextMatrix(
                    sd.frame(), camPos.x, camPos.y, camPos.z, scale, SIGN_NORMAL_NUDGE);

            int alpha = Math.max(0, Math.min(255, Math.round(sd.opacity() * 255f)));
            int rgb = label.rgb() & 0xFFFFFF;
            int color = (alpha << 24) | rgb;
            int outlineColor = (alpha << 24) | (rgb == 0x101010 ? 0xD8FFE8 : 0x101010);

            for (int i = 0; i < 4; i++) {
                String line = lines[i];
                if (line == null || line.isEmpty()) continue;
                float lx = -font.width(line) * 0.5f;
                float ly = (i - 2f) * lineH + 0.5f;

                if (label.glow()) {
                    FormattedCharSequence seq = FormattedCharSequence.forward(line, Style.EMPTY);
                    Font.PreparedText outline = font.prepare8xTextOutline(seq, lx, ly, outlineColor);
                    outline.visit(new Font.GlyphVisitor() {
                        @Override
                        public void acceptGlyph(TextRenderable.Styled glyph) {
                            RenderType rt = glyph.renderType(Font.DisplayMode.POLYGON_OFFSET);
                            grouped.computeIfAbsent(rt, k -> new ArrayList<>()).add(new PendingText(glyph, mat, true));
                        }
                    });
                }

                Font.PreparedText prepared = font.prepareText(line, lx, ly, color, false, 0);
                prepared.visit(new Font.GlyphVisitor() {
                    @Override
                    public void acceptGlyph(TextRenderable.Styled glyph) {
                        RenderType rt = glyph.renderType(Font.DisplayMode.POLYGON_OFFSET);
                        grouped.computeIfAbsent(rt, k -> new ArrayList<>()).add(new PendingText(glyph, mat, false));
                    }
                });
            }
        }

        if (grouped.isEmpty()) return List.of();

        List<SignBatch> out = new ArrayList<>(grouped.size());
        CommandEncoder encoder = device.createCommandEncoder();
        for (var e : grouped.entrySet()) {
            RenderType rt = e.getKey();
            List<PendingText> texts = e.getValue();
            if (texts.isEmpty()) continue;
            VertexFormat format = rt.format();
            int initialBytes = Math.max(1024, texts.size() * 4 * format.getVertexSize());
            try (ByteBufferBuilder allocator = new ByteBufferBuilder(initialBytes)) {
                BufferBuilder bb = new BufferBuilder(allocator, PrimitiveTopology.QUADS, format);
                for (PendingText pt : texts) {
                    pt.renderable().render(pt.matrix(), bb, FULL_BRIGHT, false);
                }
                try (MeshData mesh = bb.build()) {
                    if (mesh == null) continue;
                    ByteBuffer vb = mesh.vertexBuffer();
                    int size = vb.remaining();
                    if (size <= 0) continue;
                    GpuBuffer gpu = SIGN_VBOS.get(rt);
                    if (gpu == null || gpu.isClosed() || gpu.size() < size) {
                        if (gpu != null && !gpu.isClosed()) gpu.close();
                        long cap = Math.max(4096L, (long) size * 2L);
                        gpu = device.createBuffer(() -> "vitruvius-signs-" + rt.toString(),
                                GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, cap);
                        SIGN_VBOS.put(rt, gpu);
                    }
                    encoder.writeToBuffer(gpu.slice(0, size), vb);
                    out.add(new SignBatch(rt, gpu, mesh.drawState().indexCount()));
                }
            }
        }
        return out;
    }

    private static GpuBuffer getReversedIndexBuffer(GpuDevice device, int requiredIndices) {
        if (reversedIndexBuffer != null && !reversedIndexBuffer.isClosed() && reversedIndexCapacity >= requiredIndices) {
            return reversedIndexBuffer;
        }
        if (reversedIndexBuffer != null && !reversedIndexBuffer.isClosed()) {
            reversedIndexBuffer.close();
        }
        int quadCount = Math.max(256, (requiredIndices + 5) / 6);
        // Round up to avoid repeated reallocations
        int capQuads = 1;
        while (capQuads < quadCount) capQuads <<= 1;
        int[] indices = GhostTransformMath.quadIndices(capQuads, true);
        ByteBuffer direct = MemoryUtil.memAlloc(indices.length * Integer.BYTES);
        try {
            IntBuffer ib = direct.asIntBuffer();
            ib.put(indices).flip();
            direct.limit(indices.length * Integer.BYTES);
            reversedIndexBuffer = device.createBuffer(
                    () -> "vitruvius-reversed-quad-indices",
                    GpuBuffer.USAGE_INDEX,
                    direct
            );
            reversedIndexCapacity = indices.length;
            return reversedIndexBuffer;
        } finally {
            MemoryUtil.memFree(direct);
        }
    }

    private static PreparedFrame buildPreparedFrame(
            Matrix4f camModelView,
            int maxNormalIndices,
            int maxMirroredIndices,
            List<SignBatch> signBatches,
            long syncNs,
            long prepStartNs,
            int drawCount,
            int signCount,
            Batch... batches
    ) {
        GpuDevice device = RenderSystem.tryGetDevice();
        if (device == null) return null;

        // Pre-write all DynamicGpuData transforms BEFORE opening the RenderPass (Vulkan-safe!)
        List<PreparedRenderType> preparedList = new ArrayList<>(batches.length);
        List<GpuBufferSlice[]> slicesList = new ArrayList<>(batches.length);
        List<List<DrawItem>> itemsList = new ArrayList<>(batches.length);
        List<Boolean> reversedList = new ArrayList<>(batches.length);

        for (Batch b : batches) {
            if (b == null || b.items().isEmpty()) continue;
            PreparedRenderType prepared = b.renderType().prepare();
            DynamicGpuData.Transform[] transforms = new DynamicGpuData.Transform[b.items().size()];
            for (int i = 0; i < b.items().size(); i++) {
                DrawItem item = b.items().get(i);
                transforms[i] = new DynamicGpuData.Transform(
                        item.modelView(),
                        item.opacity() == 1f ? b.colorModulator()
                                : new Vector4f(b.colorModulator()).mul(1f, 1f, 1f, item.opacity()),
                        ZERO_OFFSET,
                        IDENTITY
                );
            }
            GpuBufferSlice[] slices = RenderSystem.getDynamicUniforms().writeTransforms(transforms);
            preparedList.add(prepared);
            slicesList.add(slices);
            itemsList.add(b.items());
            reversedList.add(b.reversedWinding());
        }

        List<PreparedRenderType> signPrepared = new ArrayList<>(signBatches.size());
        GpuBufferSlice identitySlice = null;
        int maxSignIndices = 0;
        if (!signBatches.isEmpty()) {
            identitySlice = RenderSystem.getDynamicUniforms().writeTransforms(
                    new DynamicGpuData.Transform(new Matrix4f(camModelView), WHITE, ZERO_OFFSET, IDENTITY))[0];
            for (SignBatch sb : signBatches) {
                signPrepared.add(sb.renderType().prepare());
                maxSignIndices = Math.max(maxSignIndices, sb.indexCount());
            }
        }

        if (preparedList.isEmpty() && signBatches.isEmpty()) return null;

        int seqMax = Math.max(maxNormalIndices, maxSignIndices);
        RenderSystem.AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        GpuBuffer normalIndexBuffer = seqMax > 0 ? seq.getBuffer(seqMax) : null;
        IndexType normalIndexType = seq.type();
        GpuBuffer revIndexBuffer = maxMirroredIndices > 0 ? getReversedIndexBuffer(device, maxMirroredIndices) : null;

        return new PreparedFrame(
                preparedList, slicesList, itemsList, reversedList,
                signBatches, signPrepared, identitySlice,
                normalIndexBuffer, normalIndexType, revIndexBuffer,
                syncNs, System.nanoTime() - prepStartNs, drawCount, signCount
        );
    }

    private static void executePrepared(RenderPass pass, PreparedFrame frame) {
        GpuBuffer normalIndexBuffer = frame.normalIndexBuffer();
        IndexType normalIndexType = frame.normalIndexType();
        GpuBuffer revIndexBuffer = frame.revIndexBuffer();
        List<PreparedRenderType> preparedList = frame.preparedList();
        List<GpuBufferSlice[]> slicesList = frame.slicesList();
        List<List<DrawItem>> itemsList = frame.itemsList();
        List<Boolean> reversedList = frame.reversedList();
        List<SignBatch> signBatches = frame.signBatches();
        List<PreparedRenderType> signPrepared = frame.signPrepared();
        GpuBufferSlice identitySlice = frame.identitySlice();

        boolean boundReversed = false;
        if (normalIndexBuffer != null) {
            pass.setIndexBuffer(normalIndexBuffer, normalIndexType);
        } else if (revIndexBuffer != null) {
            pass.setIndexBuffer(revIndexBuffer, IndexType.INT);
            boundReversed = true;
        }

        int actualDraws = 0;
        int pipelineSwitches = 0;
        for (int bIdx = 0; bIdx < preparedList.size(); bIdx++) {
            boolean wantReversed = reversedList.get(bIdx);
            if (wantReversed && !boundReversed && revIndexBuffer != null) {
                pass.setIndexBuffer(revIndexBuffer, IndexType.INT);
                boundReversed = true;
            } else if (!wantReversed && boundReversed && normalIndexBuffer != null) {
                pass.setIndexBuffer(normalIndexBuffer, normalIndexType);
                boundReversed = false;
            }

            PreparedRenderType prepared = preparedList.get(bIdx);
            GpuBufferSlice[] slices = slicesList.get(bIdx);
            List<DrawItem> items = itemsList.get(bIdx);

            pass.setPipeline(RenderSystem.getCompiledPipeline(prepared.pipeline()));
            pipelineSwitches++;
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
                actualDraws++;
            }
        }

        // Sign text pass (after translucent block quads, normal CCW index buffer)
        if (!signBatches.isEmpty() && normalIndexBuffer != null) {
            if (boundReversed) {
                pass.setIndexBuffer(normalIndexBuffer, normalIndexType);
            }
            for (int i = 0; i < signBatches.size(); i++) {
                SignBatch sb = signBatches.get(i);
                if (sb.vbo().isClosed()) continue;
                PreparedRenderType prepared = signPrepared.get(i);
                pass.setPipeline(RenderSystem.getCompiledPipeline(prepared.pipeline()));
                pipelineSwitches++;
                RenderSystem.bindDefaultUniforms(pass);
                for (PreparedRenderType.Texture tex : prepared.textures()) {
                    pass.setUniform(tex.name(), tex.textureView(), tex.sampler());
                }
                pass.setUniform("DynamicTransforms", identitySlice);
                pass.setVertexBuffer(0, sb.vbo().slice());
                pass.drawIndexed(sb.indexCount(), 1, 0, 0, 0);
                actualDraws++;
            }
        }
        var perf = dev.vitruvius.perf.PerfMonitor.get();
        perf.setCounter(dev.vitruvius.perf.PerfCounter.DRAW_CALLS, actualDraws);
        perf.setCounter(dev.vitruvius.perf.PerfCounter.PIPELINE_SWITCHES, pipelineSwitches);
    }

    private static boolean isInFrustum(net.minecraft.client.renderer.culling.Frustum frustum, SectionMeshCache.GpuSection sec) {
        return frustum.isVisible(sec.bounds);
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

        var perf = dev.vitruvius.perf.PerfMonitor.get();
        long tGiz0 = System.nanoTime();
        long heavyNs = 0L;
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
                long tH0 = System.nanoTime();
                HeavymaticRender.renderGizmos(camPos, frustum, maxWireframeDistSq);
                heavyNs = System.nanoTime() - tH0;
                perf.record(dev.vitruvius.perf.PerfSlot.RENDER_HEAVYMATICA, heavyNs, tH0);
            }
            if (hasEditor) {
                WorldOverlay.renderOutlinesIntoGizmos(mc);
            }
        }
        perf.record(dev.vitruvius.perf.PerfSlot.RENDER_GIZMOS, Math.max(0L, (System.nanoTime() - tGiz0) - heavyNs), tGiz0);
    }
}
