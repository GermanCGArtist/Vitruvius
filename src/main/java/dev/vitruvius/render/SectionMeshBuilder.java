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
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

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
            float nx, float ny, float nz
    ) {}

    /** World-diff overlay box with a 6-bit culled face mask (bit {@code d.ordinal()}). */
    public record DiffBox(int x, int y, int z, int argb, int faceMask) {}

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
    public static SectionMesh buildBlocks(int sx, int sy, int sz, LiveScene scene, LayerView layers) {
        int baseX = sx << 4;
        int baseY = sy << 4;
        int baseZ = sz << 4;

        BlockState[] grid = new BlockState[4096];
        Map<String, BlockState> parseCache = new HashMap<>();
        boolean[] any = {false};

        scene.forEachBlockInSection(sx, sy, sz, (wx, wy, wz, stateStr) -> {
            if (!layers.contains(wx, wy, wz)) return;
            BlockState state = parseCache.computeIfAbsent(stateStr, BlockParsing::parse);
            if (state == null || state.isAir()) return;
            int lx = wx - baseX;
            int ly = wy - baseY;
            int lz = wz - baseZ;
            if ((lx | ly | lz) < 0 || lx >= 16 || ly >= 16 || lz >= 16) return;
            grid[(ly << 8) | (lz << 4) | lx] = state;
            any[0] = true;
        });

        long key = LiveScene.sectionKey(sx, sy, sz);
        if (!any[0]) {
            return new SectionMesh(key, sx, sy, sz, List.of(), List.of(), List.of(), List.of());
        }

        Minecraft mc = Minecraft.getInstance();
        var modelSet = mc.getModelManager().getBlockStateModelSet();
        BlockColors blockColors = mc.getBlockColors();

        List<Quad> solid = new ArrayList<>();
        List<Quad> cutout = new ArrayList<>();
        List<Quad> translucent = new ArrayList<>();
        List<BlockStateModelPart> parts = new ArrayList<>();
        RandomSource rng = RandomSource.create(42L);
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();

        for (int ly = 0; ly < 16; ly++) {
            for (int lz = 0; lz < 16; lz++) {
                for (int lx = 0; lx < 16; lx++) {
                    BlockState state = grid[(ly << 8) | (lz << 4) | lx];
                    if (state == null) continue;

                    int wx = baseX + lx;
                    int wy = baseY + ly;
                    int wz = baseZ + lz;
                    mpos.set(wx, wy, wz);

                    FluidState fluid = state.getFluidState();
                    if (!fluid.isEmpty() && state.getRenderShape() == net.minecraft.world.level.block.RenderShape.INVISIBLE) {
                        appendFluidQuads(wx, wy, wz, state, fluid, grid, lx, ly, lz, translucent);
                        continue;
                    }

                    BlockStateModel model = modelSet.get(state);
                    parts.clear();
                    rng.setSeed(mpos.asLong());
                    model.collectParts(rng, parts);

                    for (int d = 0; d < 6; d++) {
                        Direction dir = DIRS[d];
                        if (isNeighborOpaque(grid, scene, layers, wx, wy, wz, lx, ly, lz, dir, parseCache)) {
                            continue;
                        }
                        emitParts(parts, dir, wx, wy, wz, state, blockColors, solid, cutout, translucent);
                    }
                    emitParts(parts, null, wx, wy, wz, state, blockColors, solid, cutout, translucent);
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
        boolean[] transparent = new boolean[4096];
        Map<String, BlockState> parseCache = new HashMap<>();
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
        boolean[] any = {false};

        scene.forEachBlockInSection(sx, sy, sz, (wx, wy, wz, stateStr) -> {
            if (!layers.contains(wx, wy, wz)) return;
            BlockState expected = parseCache.computeIfAbsent(stateStr, BlockParsing::parse);
            if (expected == null) return;
            int lx = wx - baseX;
            int ly = wy - baseY;
            int lz = wz - baseZ;
            if ((lx | ly | lz) < 0 || lx >= 16 || ly >= 16 || lz >= 16) return;

            mpos.set(wx, wy, wz);
            BlockState actual = level.getBlockState(mpos);
            int idx = (ly << 8) | (lz << 4) | lx;
            transparent[idx] = !actual.isSolidRender();

            if (expected.isAir()) {
                if (!actual.isAir()) {
                    diffGrid[idx] = DIFF_EXTRA;
                    any[0] = true;
                }
            } else if (actual.isAir()) {
                diffGrid[idx] = DIFF_MISSING;
                any[0] = true;
            } else if (actual.getBlock() != expected.getBlock()) {
                diffGrid[idx] = DIFF_WRONG_BLOCK;
                any[0] = true;
            } else if (!actual.equals(expected)) {
                diffGrid[idx] = DIFF_WRONG_STATE;
                any[0] = true;
            }
        });

        if (!any[0]) return List.of();

        List<DiffBox> out = new ArrayList<>();
        for (int ly = 0; ly < 16; ly++) {
            for (int lz = 0; lz < 16; lz++) {
                for (int lx = 0; lx < 16; lx++) {
                    int idx = (ly << 8) | (lz << 4) | lx;
                    int color = diffGrid[idx];
                    if (color == 0) continue;

                    int mask = 0;
                    for (int d = 0; d < 6; d++) {
                        Direction dir = DIRS[d];
                        int nx = lx + dir.getStepX();
                        int ny = ly + dir.getStepY();
                        int nz = lz + dir.getStepZ();
                        if (nx < 0 || ny < 0 || nz < 0 || nx >= 16 || ny >= 16 || nz >= 16) {
                            mask |= (1 << d);
                            continue;
                        }
                        int nIdx = (ny << 8) | (nz << 4) | nx;
                        int nColor = diffGrid[nIdx];
                        // Cull internal faces between adjacent diffs of the same kind, or behind opaque world blocks
                        if (nColor == color) continue;
                        if (nColor == 0 && !transparent[nIdx]) continue;
                        mask |= (1 << d);
                    }
                    if (mask != 0) {
                        out.add(new DiffBox(baseX + lx, baseY + ly, baseZ + lz, color, mask));
                    }
                }
            }
        }
        return List.copyOf(out);
    }

    private static boolean isNeighborOpaque(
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
            neighbor = s == null ? null : parseCache.computeIfAbsent(s, BlockParsing::parse);
        }
        return neighbor != null && neighbor.isSolidRender();
    }

    private static void emitParts(
            List<BlockStateModelPart> parts,
            Direction side,
            int wx, int wy, int wz,
            BlockState state,
            BlockColors blockColors,
            List<Quad> solid,
            List<Quad> cutout,
            List<Quad> translucent
    ) {
        for (BlockStateModelPart part : parts) {
            for (BakedQuad q : part.getQuads(side)) {
                BakedQuad.MaterialInfo info = q.materialInfo();
                Direction lit = info.shadeDirectionOverride() != null ? info.shadeDirectionOverride() : q.direction();
                float shade = DIR_SHADE[lit.ordinal()];
                int rgb = info.isTinted() ? resolveTint(state, blockColors, info.tintIndex()) : 0xFFFFFF;

                var p0 = q.position(0);
                var p1 = q.position(1);
                var p2 = q.position(2);
                var p3 = q.position(3);
                long uv0 = q.packedUV(0);
                long uv1 = q.packedUV(1);
                long uv2 = q.packedUV(2);
                long uv3 = q.packedUV(3);

                Quad quad = new Quad(
                        wx + p0.x(), wy + p0.y(), wz + p0.z(),
                        wx + p1.x(), wy + p1.y(), wz + p1.z(),
                        wx + p2.x(), wy + p2.y(), wz + p2.z(),
                        wx + p3.x(), wy + p3.y(), wz + p3.z(),
                        UVPair.unpackU(uv0), UVPair.unpackV(uv0),
                        UVPair.unpackU(uv1), UVPair.unpackV(uv1),
                        UVPair.unpackU(uv2), UVPair.unpackV(uv2),
                        UVPair.unpackU(uv3), UVPair.unpackV(uv3),
                        rgb,
                        shade,
                        lit.getStepX(), lit.getStepY(), lit.getStepZ()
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
            int lx, int ly, int lz,
            List<Quad> translucent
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
            int nlx = lx + dir.getStepX();
            int nly = ly + dir.getStepY();
            int nlz = lz + dir.getStepZ();
            if (nlx >= 0 && nly >= 0 && nlz >= 0 && nlx < 16 && nly < 16 && nlz < 16) {
                BlockState neighbor = grid[(nly << 8) | (nlz << 4) | nlx];
                if (neighbor != null && (neighbor.isSolidRender() || !neighbor.getFluidState().isEmpty())) {
                    continue;
                }
            }
            float shade = DIR_SHADE[d];
            float x0 = wx, y0 = wy, z0 = wz;
            float x1 = wx + 1, y1 = wy + topY, z1 = wz + 1;
            Quad q = switch (dir) {
                case DOWN -> new Quad(x0, y0, z1, x0, y0, z0, x1, y0, z0, x1, y0, z1, u0, v1, u0, v0, u1, v0, u1, v1, rgb, shade, 0, -1, 0);
                case UP -> new Quad(x0, y1, z0, x0, y1, z1, x1, y1, z1, x1, y1, z0, u0, v0, u0, v1, u1, v1, u1, v0, rgb, shade, 0, 1, 0);
                case NORTH -> new Quad(x1, y1, z0, x1, y0, z0, x0, y0, z0, x0, y1, z0, u0, v0, u0, v1, u1, v1, u1, v0, rgb, shade, 0, 0, -1);
                case SOUTH -> new Quad(x0, y1, z1, x0, y0, z1, x1, y0, z1, x1, y1, z1, u0, v0, u0, v1, u1, v1, u1, v0, rgb, shade, 0, 0, 1);
                case WEST -> new Quad(x0, y1, z0, x0, y0, z0, x0, y0, z1, x0, y1, z1, u0, v0, u0, v1, u1, v1, u1, v0, rgb, shade, -1, 0, 0);
                case EAST -> new Quad(x1, y1, z1, x1, y0, z1, x1, y0, z0, x1, y1, z0, u0, v0, u0, v1, u1, v1, u1, v0, rgb, shade, 1, 0, 0);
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
