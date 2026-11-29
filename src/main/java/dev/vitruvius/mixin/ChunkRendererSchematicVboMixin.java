package dev.vitruvius.mixin;

import dev.vitruvius.TransparentOverlayHelper;
import fi.dy.masa.litematica.config.Configs;
import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.render.schematic.ChunkCacheSchematic;
import fi.dy.masa.litematica.render.schematic.ChunkMeshDataSchematic;
import fi.dy.masa.litematica.render.schematic.ChunkRenderDataSchematic;
import fi.dy.masa.litematica.render.schematic.ChunkRenderDispatcherBuffers;
import fi.dy.masa.litematica.render.schematic.ChunkRendererSchematicVbo;
import fi.dy.masa.litematica.util.OverlayType;
import fi.dy.masa.malilib.util.data.Color4f;
import fi.dy.masa.malilib.util.position.LayerRange;
import fi.dy.masa.malilib.util.position.PositionUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Improves Litematica schematic overlays when transparent blocks (fluids, glass, ice, kelp, etc.) are present:
 * culls buried schematic overlays behind transparent world blocks and attenuates quad fill alpha so stacked
 * translucent faces stay readable while outlines remain crisp.
 */
@Mixin(value = ChunkRendererSchematicVbo.class, remap = false)
abstract class ChunkRendererSchematicVboMixin {
    @Shadow protected ChunkCacheSchematic schematicWorldView;
    @Shadow protected ChunkCacheSchematic clientWorldView;
    @Shadow protected Color4f overlayColor;

    @Unique private Color4f vitruvius$savedOverlayColor;

    @Inject(method = "shouldCullOverlayPos", at = @At("RETURN"), cancellable = true, remap = false)
    private void vitruvius$cullBehindTransparentWorldBlock(BlockPos pos, BlockState schematicState, BlockState clientState, CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValueZ()) return;
        if (!Configs.Visuals.ENABLE_SCHEMATIC_OVERLAY_CULLING.getBooleanValue()) return;
        if (Configs.Visuals.RENDER_BLOCKS_AS_TRANSLUCENT.getBooleanValue()
                && Configs.Visuals.RENDER_TRANSLUCENT_INNER_SIDES.getBooleanValue()) {
            return;
        }
        if (schematicState.isAir() || !TransparentOverlayHelper.isTransparentBlock(clientState)) return;
        if (this.schematicWorldView == null) return;

        LayerRange range = DataManager.getRenderLayerRange();
        BlockPos.MutableBlockPos neighborPos = new BlockPos.MutableBlockPos();
        for (Direction side : PositionUtils.ALL_DIRECTIONS) {
            if (range.isPositionAtRenderEdgeOnSide(pos, side)) return;
            neighborPos.setWithOffset(pos, side);
            BlockState neighborState = this.schematicWorldView.getBlockState(neighborPos);
            if (Block.shouldRenderFace(schematicState, neighborState, side)) return;
        }
        cir.setReturnValue(true);
    }

    @Inject(method = "renderOverlay", at = @At("HEAD"), remap = false)
    private void vitruvius$attenuateTransparentOverlayAlpha(
            OverlayType type,
            BlockPos pos,
            BlockState schematicState,
            boolean hasBlockModel,
            ChunkRenderDataSchematic renderData,
            ChunkMeshDataSchematic meshData,
            ChunkRenderDispatcherBuffers buffers,
            CallbackInfo ci) {
        this.vitruvius$savedOverlayColor = this.overlayColor;
        if (this.overlayColor == null) return;

        boolean transparent = TransparentOverlayHelper.isTransparentBlock(schematicState);
        if (!transparent && this.clientWorldView != null) {
            transparent = TransparentOverlayHelper.isTransparentBlock(this.clientWorldView.getBlockState(pos));
        }
        if (transparent) {
            this.overlayColor = this.overlayColor.withAlpha(TransparentOverlayHelper.attenuateQuadAlpha(this.overlayColor.a));
        }
    }

    @Inject(method = "renderOverlay", at = @At("RETURN"), remap = false)
    private void vitruvius$restoreOverlayAlpha(
            OverlayType type,
            BlockPos pos,
            BlockState schematicState,
            boolean hasBlockModel,
            ChunkRenderDataSchematic renderData,
            ChunkMeshDataSchematic meshData,
            ChunkRenderDispatcherBuffers buffers,
            CallbackInfo ci) {
        this.overlayColor = this.vitruvius$savedOverlayColor;
        this.vitruvius$savedOverlayColor = null;
    }
}
