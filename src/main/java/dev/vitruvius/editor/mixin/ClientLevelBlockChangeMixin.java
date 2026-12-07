package dev.vitruvius.editor.mixin;

import dev.vitruvius.render.VitruviusWorldRenderer;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Notifies {@link VitruviusWorldRenderer} whenever client world blocks change so ghosts and diff overlays update immediately. */
@Mixin(ClientLevel.class)
public abstract class ClientLevelBlockChangeMixin {
    @Inject(method = "setBlocksDirty", at = @At("TAIL"))
    private void vitruvius$onBlockDirty(BlockPos pos, BlockState oldState, BlockState newState, CallbackInfo ci) {
        VitruviusWorldRenderer.onWorldBlockChanged(pos);
    }

    @Inject(method = "setSectionDirtyWithNeighbors", at = @At("TAIL"))
    private void vitruvius$onSectionDirty(int x, int y, int z, CallbackInfo ci) {
        VitruviusWorldRenderer.onWorldSectionChanged(x, y, z);
    }
}
