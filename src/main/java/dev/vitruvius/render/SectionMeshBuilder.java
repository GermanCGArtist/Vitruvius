package dev.vitruvius.render;

import dev.vitruvius.editor.ui.LayerView;
import dev.vitruvius.scene.LiveScene;
import dev.vitruvius.shape.mc.BlockParsing;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds {@code 16x16x16} section meshes from {@link LiveScene} using Minecraft 26.3's
 * {@link BlockStateModel} and {@link BakedQuad}s (zero raw OpenGL calls; OpenGL + Vulkan safe).
 */
public final class SectionMeshBuilder {
    private static final Direction[] DIRS = Direction.values();
    private static final float[] DIR_SHADE = {0.5f, 1.0f, 0.8f, 0.8f, 0.6f, 0.6f};

    public static final int DIFF_MISSING = 0xFF3B82F6;     // blue
    public static final int DIFF_WRONG_BLOCK = 0xFFEF4444; // red
    public static final int DIFF_WRONG_STATE = 0xFFF59E0B; // amber/orange
    public static final int DIFF_EXTRA = 0xFFA855F7;       // purple

    private static final AABB FALLBACK_NON_FULL_AABB = new AABB(0.25, 0.25, 0.25, 0.75, 0.75, 0.75);

    private SectionMeshBuilder() {}

    /** Precomputed quad in world coordinates. */
    public record Quad(
            float x0, float y0, float z0,
            float x1, float y1, float z1,
            float x2, float y2, float z2,
            float x3, float y3, float z3,
            float u0, float v0,
            float u1, float v1,
            float u2, float v2,
            float u3, float v3,
            int rgb,
            float shade,
            float nx, float ny, float nz,
            boolean applyInwardBias
    ) {}

    /** World-diff overlay box with local {@code [0..1]} bounds and a 6-bit culled face mask (bit {@code d.ordinal()}). */
    public record DiffBox(
            int x, int y, int z,
            float minX, float minY, float minZ,
            float maxX, float maxY, float maxZ,
            int argb,
            int faceMask
    ) {}

    public record SectionMesh(
            long sectionKey,
            int sx, int sy, int sz,
            List<Quad> solid,
            List<Quad> cutout,
            List<Quad> translucent,
            List<DiffBox> diffs
    ) {
        public boolean isEmpty() {
            return solid.isEmpty() && cutout.isEmpty() && translucent.isEmpty() && diffs.isEmpty();
        }
    }

    /**
     * Captures a {@code 16x16x16} section of schematic blocks and builds its model quads.
     * Safe to call off the render thread (block state parsing & baked quad extraction only).
     */
    private static BlockState parseCached(Map<String, BlockState> parseCache, String stateStr) {
        if (parseCache.containsKey(stateStr)) return parseCache.get(stateStr);
        BlockState parsed = BlockParsing.parse(stateStr);
        parseCache.put(stateStr, parsed);
        return parsed;
    }

    public static SectionMesh buildBlocks(int sx, int sy, int sz, LiveScene scene, LayerView layers) {
        return buildBlocks(sx, sy, sz, scene, layers, null);
    }

    /**
     * Captures a {@code 16x16x16} section of schematic blocks and builds its model quads,
     * optionally skipping blocks that already match {@code worldSnapshot} so ghosts are not
     * double-rendered inside placed non-full or translucent blocks.
     */
    public static SectionMesh buildBlocks(
            int sx, int sy, int sz,
            LiveScene scene,
            LayerView layers,
            BlockState[] worldSnapshot
    ) {
        return buildLayer(sx,sy,sz,scene,layers,worldSnapshot,null,false);
    }

    static SectionMesh buildLayer(int sx,int sy,int sz,LiveScene scene,LayerView layers,
                                  BlockState[] worldSnapshot,String component,boolean separate){
        int baseX = sx << 4;
        int baseY = sy << 4;
        int baseZ = sz << 4;

        BlockState[] grid = new BlockState[4096];
        Map<String, BlockState> parseCache = new HashMap<>();
        boolean[] any = {false};

        LiveScene.BlockConsumer collect=(wx, wy, wz, stateStr) -> {
            if (!layers.contains(wx, wy, wz)) return;
            BlockState state = parseCached(parseCache, stateStr);
            if (state == null || state.isAir()) return;
            int lx = wx - baseX;
            int ly = wy - baseY;
            int lz = wz - baseZ;
            if ((lx | ly | lz) < 0 || lx >= 16 || ly >= 16 || lz >= 16) return;
            grid[(ly << 8) | (lz << 4) | lx] = state;
            any[0] = true;
        };
        if(separate) scene.meshBlocks(sx,sy,sz,component,collect);
        else scene.forEachBlockInSection(sx,sy,sz,collect);

        long key = LiveScene.sectionKey(sx, sy, sz);
        if (!any[0]) {
            return new SectionMesh(key, sx, sy, sz, List.of(), List.of(), List.of(), List.of());
        }

        Minecraft mc = Minecraft.getInstance();
        var modelSet = mc.getModelManager().getBlockStateModelSet();
        BlockColors blockColors = mc.getBlockColors();
        java.util.BitSet dimmed = scene.dimmedBlocks(sx, sy, sz);

        List<Quad> solid = new ArrayList<>();
        List<Quad> cutout = new ArrayList<>();
        List<Quad> translucent = new ArrayList<>();
        List<BlockStateModelPart> parts = new ArrayList<>();
        RandomSource rng = RandomSource.create(42L);
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();

        for (int ly = 0; ly < 16; ly++) {
            for (int lz = 0; lz < 16; lz++) {
                for (int lx = 0; lx < 16; lx++) {
                    int idx = (ly << 8) | (lz << 4) | lx;
                    BlockState state = grid[idx];
                    if (state == null) continue;
                    if (worldSnapshot != null) {
                        BlockState actual = worldSnapshot[idx];
                        if (actual != null && actual.equals(state)) {
                            continue;
                        }
                    }

                    int wx = baseX + lx;
                    int wy = baseY + ly;
                    int wz = baseZ + lz;
                    mpos.set(wx, wy, wz);

                    FluidState fluid = state.getFluidState();
                    if (!fluid.isEmpty() && state.getRenderShape() == RenderShape.INVISIBLE) {
                        appendFluidQuads(wx, wy, wz, state, fluid, grid, scene, layers, lx, ly, lz, translucent, parseCache);
                        continue;
                    }

                    BlockStateModel model = modelSet.get(state);
                    parts.clear();
                    rng.setSeed(mpos.asLong());
                    model.collectParts(rng, parts);

                    Vec3 offset = state.getOffset(mpos);
                    float ox = wx + (float) offset.x;
                    float oy = wy + (float) offset.y;
                    float oz = wz + (float) offset.z;

                    for (int d = 0; d < 6; d++) {
                        Direction dir = DIRS[d];
                        if (shouldCullFace(state, grid, scene, layers, wx, wy, wz, lx, ly, lz, dir, parseCache)) {
                            continue;
                        }
                        emitParts(parts, dir, ox, oy, oz, state, blockColors, dimmed.get(idx), solid, cutout, translucent);
                    }
                    emitParts(parts, null, ox, oy, oz, state, blockColors, dimmed.get(idx), solid, cutout, translucent);
                }
            }
        }

        return new SectionMesh(
                key, sx, sy, sz,
                List.copyOf(solid),
                List.copyOf(cutout),
                List.copyOf(translucent),
                List.of()
        );
    }

    /** Classifies the world-vs-schematic mismatch color ({@code 0} when matching). */
    public static int classifyDiff(BlockState expected, BlockState actual) {
        if (expected == null || actual == null) return 0;
        if (expected.isAir()) return actual.isAir() ? 0 : DIFF_EXTRA;
        if (actual.isAir()) return DIFF_MISSING;
        if (actual.getBlock() != expected.getBlock()) return DIFF_WRONG_BLOCK;
        return actual.equals(expected) ? 0 : DIFF_WRONG_STATE;
    }

    /**
     * Computes world-diff overlays for a section by comparing {@link LiveScene} against a thread-safe
     * {@code 18x18x18} padded world snapshot (index {@code ((y+1)*18 + (z+1))*18 + (x+1)} for
     * {@code x,y,z in [-1..16]}). Safe to call off the render thread.
     */
    public static List<DiffBox> buildDiffsFromSnapshot(
            int sx, int sy, int sz,
            LiveScene scene,
            LayerView layers,
            BlockState[] paddedWorld
    ) {
        if (paddedWorld == null || paddedWorld.length < 18 * 18 * 18) return List.of();
        int baseX = sx << 4;
        int baseY = sy << 4;
        int baseZ = sz << 4;

        int[] diffGrid = new int[4096];
        BlockState[] diffShapeState = new BlockState[4096];
        boolean[] fullCubeDiff = new boolean[4096];
        VoxelShape[] shapes = new VoxelShape[4096];
        Map<String, BlockState> parseCache = new HashMap<>();
        boolean[] any = {false};

        scene.forEachBlockInSection(sx, sy, sz, (wx, wy, wz, stateStr) -> {
            if (!layers.contains(wx, wy, wz)) return;
            BlockState expected = parseCached(parseCache, stateStr);
            if (expected == null) return;
            int lx = wx - baseX;
            int ly = wy - baseY;
            int lz = wz - baseZ;
            if ((lx | ly | lz) < 0 || lx >= 16 || ly >= 16 || lz >= 16) return;

            BlockState actual = paddedWorld[((ly + 1) * 18 + (lz + 1)) * 18 + (lx + 1)];
            int diff = classifyDiff(expected, actual);
            if (diff == 0) return;
            int idx = (ly << 8) | (lz << 4) | lx;
            diffGrid[idx] = diff;
            diffShapeState[idx] = diff == DIFF_EXTRA ? actual : expected;
            any[0] = true;
        });

        if (!any[0]) return List.of();

        for (int ly = 0; ly < 16; ly++) {
            for (int lz = 0; lz < 16; lz++) {
                for (int lx = 0; lx < 16; lx++) {
                    int idx = (ly << 8) | (lz << 4) | lx;
                    int color = diffGrid[idx];
                    if (color == 0) continue;
                    BlockState state = diffShapeState[idx];
                    VoxelShape shape = safeShape(state, EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
                    shapes[idx] = shape;
                    fullCubeDiff[idx] = !shape.isEmpty() && Block.isShapeFullBlock(shape);
                }
            }
        }

        List<DiffBox> out = new ArrayList<>();
        boolean[] blockedBySameFull = new boolean[6];
        boolean[] blockedBySolidWorld = new boolean[6];

        for (int ly = 0; ly < 16; ly++) {
            for (int lz = 0; lz < 16; lz++) {
                for (int lx = 0; lx < 16; lx++) {
                    int idx = (ly << 8) | (lz << 4) | lx;
                    int color = diffGrid[idx];
                    if (color == 0) continue;
                    int wx = baseX + lx;
                    int wy = baseY + ly;
                    int wz = baseZ + lz;

                    for (int d = 0; d < 6; d++) {
                        Direction dir = DIRS[d];
                        int nx = lx + dir.getStepX();
                        int ny = ly + dir.getStepY();
                        int nz = lz + dir.getStepZ();
                        boolean inBounds = nx >= 0 && ny >= 0 && nz >= 0 && nx < 16 && ny < 16 && nz < 16;
                        BlockState neighborActual = paddedWorld[((ny + 1) * 18 + (nz + 1)) * 18 + (nx + 1)];
                        int nColor = 0;
                        boolean nFull = false;
                        if (inBounds) {
                            int nIdx = (ny << 8) | (nz << 4) | nx;
                            nColor = diffGrid[nIdx];
                            nFull = nColor != 0 && fullCubeDiff[nIdx];
                        } else if (neighborActual != null) {
                            // Cull matching full-cube diff faces seamlessly across 16x16x16 section seams.
                            int nwx = wx + dir.getStepX();
                            int nwy = wy + dir.getStepY();
                            int nwz = wz + dir.getStepZ();
                            if (layers.contains(nwx, nwy, nwz)) {
                                String nStr = scene.blockStateAt(nwx, nwy, nwz);
                                if (nStr != null) {
                                    BlockState nExpected = parseCached(parseCache, nStr);
                                    if (nExpected != null) {
                                        nColor = classifyDiff(nExpected, neighborActual);
                                        if (nColor == color) {
                                            BlockState nShapeState = nColor == DIFF_EXTRA ? neighborActual : nExpected;
                                            VoxelShape nShape = safeShape(nShapeState, EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
                                            nFull = !nShape.isEmpty() && Block.isShapeFullBlock(nShape);
                                        }
                                    }
                                }
                            }
                        }
                        blockedBySameFull[d] = nColor == color && nFull;
                        if (nColor == 0) {
                            blockedBySolidWorld[d] = neighborActual != null && neighborActual.isSolidRender();
                        } else {
                            blockedBySolidWorld[d] = false;
                        }
                    }
                    if (fullCubeDiff[idx]) {
                        int mask = computeFullBoxFaceMask(blockedBySameFull, blockedBySolidWorld);
                        if (mask != 0) {
                            out.add(new DiffBox(wx, wy, wz, 0f, 0f, 0f, 1f, 1f, 1f, color, mask));
                        }
                    } else {
                        VoxelShape shape = shapes[idx];
                        List<AABB> aabbs = (shape == null || shape.isEmpty())
                                ? List.of(FALLBACK_NON_FULL_AABB)
                                : shape.toAabbs();
                        for (AABB box : aabbs) {
                            int mask = computeSubBoxFaceMask(
                                    box.minX, box.minY, box.minZ,
                                    box.maxX, box.maxY, box.maxZ,
                                    blockedBySameFull, blockedBySolidWorld
                            );
                            if (mask != 0) {
                                out.add(new DiffBox(
                                        wx, wy, wz,
                                        (float) box.minX, (float) box.minY, (float) box.minZ,
                                        (float) box.maxX, (float) box.maxY, (float) box.maxZ,
                                        color, mask
                                ));
                            }
                        }
                    }
                }
            }
        }
        return List.copyOf(out);
    }

    /**
     * Computes world-diff overlays for a section by comparing {@link LiveScene} against the client {@link Level}.
     * Must be called on the client thread where {@code level} is safe to read.
     */
    public static List<DiffBox> buildDiffs(int sx, int sy, int sz, LiveScene scene, LayerView layers, Level level) {
        if (level == null) return List.of();
        int baseX = sx << 4;
        int baseY = sy << 4;
        int baseZ = sz << 4;

        int[] diffGrid = new int[4096];
        BlockState[] diffShapeState = new BlockState[4096];
        boolean[] fullCubeDiff = new boolean[4096];
        VoxelShape[] shapes = new VoxelShape[4096];
        byte[] worldOpaque = new byte[4096]; // 0=unknown, 1=solidRender, 2=non-solidRender
        Map<String, BlockState> parseCache = new HashMap<>();
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
        boolean[] any = {false};

        scene.forEachBlockInSection(sx, sy, sz, (wx, wy, wz, stateStr) -> {
            if (!layers.contains(wx, wy, wz)) return;
            BlockState expected = parseCached(parseCache, stateStr);
            if (expected == null) return;
            int lx = wx - baseX;
            int ly = wy - baseY;
            int lz = wz - baseZ;
            if ((lx | ly | lz) < 0 || lx >= 16 || ly >= 16 || lz >= 16) return;

            mpos.set(wx, wy, wz);
            BlockState actual = level.getBlockState(mpos);
            int idx = (ly << 8) | (lz << 4) | lx;
            worldOpaque[idx] = (byte) (actual.isSolidRender() ? 1 : 2);

            int diff = classifyDiff(expected, actual);
            if (diff == 0) return;
            diffGrid[idx] = diff;
            diffShapeState[idx] = diff == DIFF_EXTRA ? actual : expected;
            any[0] = true;
        });

        if (!any[0]) return List.of();

        // First pass: resolve VoxelShapes and full-cube classification
        for (int ly = 0; ly < 16; ly++) {
            for (int lz = 0; lz < 16; lz++) {
                for (int lx = 0; lx < 16; lx++) {
                    int idx = (ly << 8) | (lz << 4) | lx;
                    int color = diffGrid[idx];
                    if (color == 0) continue;
                    BlockState state = diffShapeState[idx];
                    VoxelShape shape = color == DIFF_EXTRA
                            ? safeShape(state, level, mpos.set(baseX + lx, baseY + ly, baseZ + lz))
                            : safeShape(state, EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
                    shapes[idx] = shape;
                    fullCubeDiff[idx] = !shape.isEmpty() && Block.isShapeFullBlock(shape);
                }
            }
        }

        List<DiffBox> out = new ArrayList<>();
        boolean[] blockedBySameFull = new boolean[6];
        boolean[] blockedBySolidWorld = new boolean[6];

        // Second pass: emit culled unit-cube or per-AABB non-full diff boxes
        for (int ly = 0; ly < 16; ly++) {
            for (int lz = 0; lz < 16; lz++) {
                for (int lx = 0; lx < 16; lx++) {
                    int idx = (ly << 8) | (lz << 4) | lx;
                    int color = diffGrid[idx];
                    if (color == 0) continue;

                    for (int d = 0; d < 6; d++) {
                        Direction dir = DIRS[d];
                        int nx = lx + dir.getStepX();
                        int ny = ly + dir.getStepY();
                        int nz = lz + dir.getStepZ();
                        boolean inBounds = nx >= 0 && ny >= 0 && nz >= 0 && nx < 16 && ny < 16 && nz < 16;
                        int nIdx = inBounds ? ((ny << 8) | (nz << 4) | nx) : -1;
                        int nColor = inBounds ? diffGrid[nIdx] : 0;
                        blockedBySameFull[d] = inBounds && nColor == color && fullCubeDiff[nIdx];
                        blockedBySolidWorld[d] = (!inBounds || nColor == 0)
                                && isNeighborWorldOpaque(level, baseX, baseY, baseZ, nx, ny, nz, worldOpaque, mpos);
                    }

                    int wx = baseX + lx;
                    int wy = baseY + ly;
                    int wz = baseZ + lz;
                    if (fullCubeDiff[idx]) {
                        int mask = computeFullBoxFaceMask(blockedBySameFull, blockedBySolidWorld);
                        if (mask != 0) {
                            out.add(new DiffBox(wx, wy, wz, 0f, 0f, 0f, 1f, 1f, 1f, color, mask));
                        }
                    } else {
                        VoxelShape shape = shapes[idx];
                        List<AABB> aabbs = (shape == null || shape.isEmpty())
                                ? List.of(FALLBACK_NON_FULL_AABB)
                                : shape.toAabbs();
                        for (AABB box : aabbs) {
                            int mask = computeSubBoxFaceMask(
                                    box.minX, box.minY, box.minZ,
                                    box.maxX, box.maxY, box.maxZ,
                                    blockedBySameFull, blockedBySolidWorld
                            );
                            if (mask != 0) {
                                out.add(new DiffBox(
                                        wx, wy, wz,
                                        (float) box.minX, (float) box.minY, (float) box.minZ,
                                        (float) box.maxX, (float) box.maxY, (float) box.maxZ,
                                        color, mask
                                ));
                            }
                        }
                    }
                }
            }
        }
        return List.copyOf(out);
    }

    static int computeFullBoxFaceMask(boolean[] blockedBySameFull, boolean[] blockedBySolidWorld) {
        int mask = 0;
        for (int d = 0; d < 6; d++) {
            if (blockedBySameFull[d] || blockedBySolidWorld[d]) continue;
            mask |= (1 << d);
        }
        return mask;
    }

    static int computeSubBoxFaceMask(
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ,
            boolean[] blockedBySameFull,
            boolean[] blockedBySolidWorld
    ) {
        int mask = 0;
        for (Direction dir : DIRS) {
            int d = dir.ordinal();
            boolean flush = switch (dir) {
                case DOWN -> minY <= 0.001;
                case UP -> maxY >= 0.999;
                case NORTH -> minZ <= 0.001;
                case SOUTH -> maxZ >= 0.999;
                case WEST -> minX <= 0.001;
                case EAST -> maxX >= 0.999;
            };
            if (flush && (blockedBySameFull[d] || blockedBySolidWorld[d])) {
                continue;
            }
            mask |= (1 << d);
        }
        return mask;
    }

    private static VoxelShape safeShape(BlockState state, BlockGetter getter, BlockPos pos) {
        if (state == null) return Shapes.empty();
        try {
            VoxelShape s = state.getShape(getter, pos);
            return s != null ? s : Shapes.empty();
        } catch (Throwable ignored) {
            return Shapes.empty();
        }
    }

    private static boolean isNeighborWorldOpaque(
            Level level,
            int baseX, int baseY, int baseZ,
            int nx, int ny, int nz,
            byte[] worldOpaque,
            BlockPos.MutableBlockPos mpos
    ) {
        if (nx >= 0 && ny >= 0 && nz >= 0 && nx < 16 && ny < 16 && nz < 16) {
            int idx = (ny << 8) | (nz << 4) | nx;
            byte cached = worldOpaque[idx];
            if (cached == 0) {
                boolean opaque = level.getBlockState(mpos.set(baseX + nx, baseY + ny, baseZ + nz)).isSolidRender();
                worldOpaque[idx] = (byte) (opaque ? 1 : 2);
                return opaque;
            }
            return cached == 1;
        }
        return level.getBlockState(mpos.set(baseX + nx, baseY + ny, baseZ + nz)).isSolidRender();
    }

    private static boolean shouldCullFace(
            BlockState state,
            BlockState[] grid,
            LiveScene scene,
            LayerView layers,
            int wx, int wy, int wz,
            int lx, int ly, int lz,
            Direction dir,
            Map<String, BlockState> parseCache
    ) {
        int nwx = wx + dir.getStepX();
        int nwy = wy + dir.getStepY();
        int nwz = wz + dir.getStepZ();
        if (!layers.contains(nwx, nwy, nwz)) return false;

        int nlx = lx + dir.getStepX();
        int nly = ly + dir.getStepY();
        int nlz = lz + dir.getStepZ();
        BlockState neighbor;
        if (nlx >= 0 && nly >= 0 && nlz >= 0 && nlx < 16 && nly < 16 && nlz < 16) {
            neighbor = grid[(nly << 8) | (nlz << 4) | nlx];
        } else {
            String s = scene.blockStateAt(nwx, nwy, nwz);
            neighbor = s == null ? null : parseCached(parseCache, s);
        }
        return neighbor != null && !Block.shouldRenderFace(state, neighbor, dir);
    }

    private static void emitParts(
            List<BlockStateModelPart> parts,
            Direction side,
            float ox, float oy, float oz,
            BlockState state,
            BlockColors blockColors,
            boolean dimmed,
            List<Quad> solid,
            List<Quad> cutout,
            List<Quad> translucent
    ) {
        boolean applyInwardBias = side != null;
        for (BlockStateModelPart part : parts) {
            for (BakedQuad q : part.getQuads(side)) {
                BakedQuad.MaterialInfo info = q.materialInfo();
                Direction lit = info.shadeDirectionOverride() != null ? info.shadeDirectionOverride() : q.direction();
                float shade = DIR_SHADE[lit.ordinal()];
                Direction faceDir = q.direction();
                int rgb = info.isTinted() ? resolveTint(state, blockColors, info.tintIndex()) : 0xFFFFFF;
                if (dimmed) {
                    int r = (rgb >> 16) & 255, g = (rgb >> 8) & 255, b = rgb & 255;
                    int gray = (r * 3 + g * 6 + b) / 10;
                    rgb = ((r + gray) * 2 / 5 << 16) | ((g + gray) * 2 / 5 << 8) | (b + gray) * 2 / 5;
                }

                var p0 = q.position(0);
                var p1 = q.position(1);
                var p2 = q.position(2);
                var p3 = q.position(3);
                long uv0 = q.packedUV(0);
                long uv1 = q.packedUV(1);
                long uv2 = q.packedUV(2);
                long uv3 = q.packedUV(3);

                Quad quad = new Quad(
                        ox + p0.x(), oy + p0.y(), oz + p0.z(),
                        ox + p1.x(), oy + p1.y(), oz + p1.z(),
                        ox + p2.x(), oy + p2.y(), oz + p2.z(),
                        ox + p3.x(), oy + p3.y(), oz + p3.z(),
                        UVPair.unpackU(uv0), UVPair.unpackV(uv0),
                        UVPair.unpackU(uv1), UVPair.unpackV(uv1),
                        UVPair.unpackU(uv2), UVPair.unpackV(uv2),
                        UVPair.unpackU(uv3), UVPair.unpackV(uv3),
                        rgb,
                        shade,
                        faceDir.getStepX(), faceDir.getStepY(), faceDir.getStepZ(),
                        applyInwardBias
                );

                ChunkSectionLayer layer = info.layer();
                if (layer == ChunkSectionLayer.TRANSLUCENT) {
                    translucent.add(quad);
                } else if (layer == ChunkSectionLayer.CUTOUT) {
                    cutout.add(quad);
                } else {
                    solid.add(quad);
                }
            }
        }
    }

    private static void appendFluidQuads(
            int wx, int wy, int wz,
            BlockState state,
            FluidState fluid,
            BlockState[] grid,
            LiveScene scene,
            LayerView layers,
            int lx, int ly, int lz,
            List<Quad> translucent,
            Map<String, BlockState> parseCache
    ) {
        var texture = Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
        if (!(texture instanceof TextureAtlas atlas)) return;
        String key = BuiltInRegistries.FLUID.getKey(fluid.getType()).getPath();
        boolean lava = key.contains("lava");
        TextureAtlasSprite sprite = atlas.getSprite(Identifier.withDefaultNamespace(
                lava ? "block/lava_still" : "block/water_still"));
        float u0 = sprite.getU0(), v0 = sprite.getV0();
        float u1 = sprite.getU1(), v1 = sprite.getV1();
        int rgb = lava ? 0xFFFFFF : 0x3F76E4;
        float topY = fluid.isSource() ? 0.875f : 0.75f;

        for (int d = 0; d < 6; d++) {
            Direction dir = DIRS[d];
            int nwx = wx + dir.getStepX();
            int nwy = wy + dir.getStepY();
            int nwz = wz + dir.getStepZ();
            if (layers.contains(nwx, nwy, nwz)) {
                int nlx = lx + dir.getStepX();
                int nly = ly + dir.getStepY();
                int nlz = lz + dir.getStepZ();
                BlockState neighbor;
                if (nlx >= 0 && nly >= 0 && nlz >= 0 && nlx < 16 && nly < 16 && nlz < 16) {
                    neighbor = grid[(nly << 8) | (nlz << 4) | nlx];
                } else {
                    String s = scene.blockStateAt(nwx, nwy, nwz);
                    neighbor = s == null ? null : parseCached(parseCache, s);
                }
                if (neighbor != null && (neighbor.isSolidRender() || !neighbor.getFluidState().isEmpty())) {
                    continue;
                }
            }
            float shade = DIR_SHADE[d];
            float x0 = wx, y0 = wy, z0 = wz;
            float x1 = wx + 1, y1 = wy + topY, z1 = wz + 1;
            Quad q = switch (dir) {
                case DOWN -> new Quad(x0, y0, z1, x0, y0, z0, x1, y0, z0, x1, y0, z1, u0, v1, u0, v0, u1, v0, u1, v1, rgb, shade, 0, -1, 0, false);
                case UP -> new Quad(x0, y1, z0, x0, y1, z1, x1, y1, z1, x1, y1, z0, u0, v0, u0, v1, u1, v1, u1, v0, rgb, shade, 0, 1, 0, false);
                case NORTH -> new Quad(x1, y1, z0, x1, y0, z0, x0, y0, z0, x0, y1, z0, u0, v0, u0, v1, u1, v1, u1, v0, rgb, shade, 0, 0, -1, false);
                case SOUTH -> new Quad(x0, y1, z1, x0, y0, z1, x1, y0, z1, x1, y1, z1, u0, v0, u0, v1, u1, v1, u1, v0, rgb, shade, 0, 0, 1, false);
                case WEST -> new Quad(x0, y1, z0, x0, y0, z0, x0, y0, z1, x0, y1, z1, u0, v0, u0, v1, u1, v1, u1, v0, rgb, shade, -1, 0, 0, false);
                case EAST -> new Quad(x1, y1, z1, x1, y0, z1, x1, y0, z0, x1, y1, z0, u0, v0, u0, v1, u1, v1, u1, v0, rgb, shade, 1, 0, 0, false);
            };
            translucent.add(q);
        }
    }

    private static int resolveTint(BlockState state, BlockColors blockColors, int tintIndex) {
        if (tintIndex < 0) return 0xFFFFFF;
        try {
            List<BlockTintSource> sources = blockColors.getTintSources(state);
            if (tintIndex < sources.size()) {
                return sources.get(tintIndex).color(state) & 0xFFFFFF;
            }
        } catch (Throwable ignored) {
        }
        String name = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
        if (name.contains("leaves") || name.contains("vine")) return 0x48B518;
        if (name.contains("water") || name.contains("cauldron")) return 0x3F76E4;
        if (name.contains("grass") || name.contains("fern") || name.contains("moss")) return 0x91BD59;
        int mapCol = state.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).col;
        return mapCol == 0 ? 0xFFFFFF : (mapCol & 0xFFFFFF);
    }
}
