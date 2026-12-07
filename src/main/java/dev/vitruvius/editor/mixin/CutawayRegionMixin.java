package dev.vitruvius.editor.mixin;

import dev.vitruvius.heavymatica.render.cutaway.CutawayMask;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * RenderSectionRegion is the snapshot (copy of 3x3x3 sections) that SectionCompiler#compile reads while meshing on
 * worker threads. Inside cut boxes a block is replaced by its fluid alone (air, water or lava), and cavity light is
 * boosted so exposed walls are clearly visible without Fullbright. Only the mesh changes; ClientLevel is never touched.
 */
@Mixin(RenderSectionRegion.class)
public abstract class CutawayRegionMixin implements BlockAndTintGetter {
    @Shadow
    public abstract LevelLightEngine getLightEngine();

    @Inject(method = "getBlockState", at = @At("RETURN"), cancellable = true, require = 0)
    private void vitruvius$cutBlock(BlockPos pos, CallbackInfoReturnable<BlockState> cir) {
        if (CutawayMask.cut(pos.getX(), pos.getY(), pos.getZ())) cir.setReturnValue(CutawayMask.fluidOnly(cir.getReturnValue()));
    }

    @Inject(method = "getBlockEntity", at = @At("HEAD"), cancellable = true, require = 0)
    private void vitruvius$cutBlockEntity(BlockPos pos, CallbackInfoReturnable<BlockEntity> cir) {
        if (CutawayMask.cut(pos.getX(), pos.getY(), pos.getZ())) cir.setReturnValue(null);
    }

    @Override
    public int getBrightness(LightLayer layer, BlockPos pos) {
        int real = this.getLightEngine().getLayerListener(layer).getLightValue(pos);
        return CutawayMask.cut(pos.getX(), pos.getY(), pos.getZ()) ? CutawayMask.cutawayLight(layer, real) : real;
    }

    @Override
    public int getRawBrightness(BlockPos pos, int skyDarken) {
        int real = this.getLightEngine().getRawBrightness(pos, skyDarken);
        return CutawayMask.cut(pos.getX(), pos.getY(), pos.getZ()) ? CutawayMask.cutawayRawLight(real, skyDarken) : real;
    }
}
