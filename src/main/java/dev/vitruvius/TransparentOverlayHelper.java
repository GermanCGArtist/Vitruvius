package dev.vitruvius;

import net.minecraft.world.level.block.state.BlockState;

/**
 * Helpers for Litematica schematic overlays when transparent blocks (fluids, glass, ice, leaves, etc.) are involved.
 */
public final class TransparentOverlayHelper {
    private TransparentOverlayHelper() {}

    private static final float QUAD_ALPHA_SCALE = 0.30f;
    private static final float MIN_VISIBLE_ALPHA = 0.04f;
    private static final float MAX_TRANSPARENT_QUAD_ALPHA = 0.12f;

    /**
     * Scales down overlay quad alpha for transparent blocks so stacked translucent faces remain see-through
     * instead of accumulating into an opaque neon wall. Never increases an already fainter alpha.
     */
    public static float attenuateQuadAlpha(float alpha) {
        if (alpha <= 0f) return 0f;
        float scaled = Math.min(alpha * QUAD_ALPHA_SCALE, MAX_TRANSPARENT_QUAD_ALPHA);
        return Math.min(alpha, Math.max(MIN_VISIBLE_ALPHA, scaled));
    }

    /**
     * Whether {@code state} is a non-air transparent or non-occluding block (water, lava, glass, ice, leaves, kelp, etc.).
     */
    public static boolean isTransparentBlock(BlockState state) {
        return state != null && !state.isAir() && (!state.canOcclude() || !state.getFluidState().isEmpty());
    }
}
