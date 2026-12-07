package dev.vitruvius.editor.mixin;

import dev.vitruvius.heavymatica.render.cutaway.CutawayMask;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Sodium's counterpart of {@link CutawayRegionMixin}. LevelSlice is the per-task snapshot Sodium's chunk mesher reads
 * on its worker threads. Applied only when Sodium is loaded (see {@link VitruviusMixinPlugin}).
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.world.LevelSlice", remap = false)
public abstract class SodiumCutawayMixin {
    @Inject(method = "getBlockState(III)Lnet/minecraft/world/level/block/state/BlockState;", at = @At("RETURN"), cancellable = true, remap = false, require = 0)
    private void vitruvius$cutBlock(int x, int y, int z, CallbackInfoReturnable<BlockState> cir) {
        if (CutawayMask.cut(x, y, z)) cir.setReturnValue(CutawayMask.fluidOnly(cir.getReturnValue()));
    }

    @Inject(method = "getBlockEntity(III)Lnet/minecraft/world/level/block/entity/BlockEntity;", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void vitruvius$cutBlockEntity(int x, int y, int z, CallbackInfoReturnable<BlockEntity> cir) {
        if (CutawayMask.cut(x, y, z)) cir.setReturnValue(null);
    }

    @Inject(method = "getBrightness(Lnet/minecraft/world/level/LightLayer;Lnet/minecraft/core/BlockPos;)I", at = @At("RETURN"), cancellable = true, remap = false, require = 0)
    private void vitruvius$cutBrightness(LightLayer layer, BlockPos pos, CallbackInfoReturnable<Integer> cir) {
        if (CutawayMask.cut(pos.getX(), pos.getY(), pos.getZ())) {
            cir.setReturnValue(CutawayMask.cutawayLight(layer, cir.getReturnValueI()));
        }
    }

    @Inject(method = "getRawBrightness(Lnet/minecraft/core/BlockPos;I)I", at = @At("RETURN"), cancellable = true, remap = false, require = 0)
    private void vitruvius$cutRawBrightness(BlockPos pos, int skyDarken, CallbackInfoReturnable<Integer> cir) {
        if (CutawayMask.cut(pos.getX(), pos.getY(), pos.getZ())) {
            cir.setReturnValue(CutawayMask.cutawayRawLight(cir.getReturnValueI(), skyDarken));
        }
    }
}
