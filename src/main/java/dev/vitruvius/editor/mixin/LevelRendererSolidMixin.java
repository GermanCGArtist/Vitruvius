package dev.vitruvius.editor.mixin;

import com.mojang.renderpearl.api.commands.RenderPass;
import dev.vitruvius.render.VitruviusWorldRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Draws prepared Vitruvius schematic/ghost/diff/sign geometry right after opaque terrain and solid
 * features complete — before Minecraft renders translucent water (in both Classic and OIT paths) —
 * so submerged blocks stay visible underwater while still being occluded by solid terrain.
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererSolidMixin {
    @Inject(method = "executeSolid", at = @At("RETURN"))
    private void vitruvius$renderBeforeWater(
            ChunkSectionsToRender chunks,
            FeatureRenderDispatcher.PreparedFrame preparedFrame,
            RenderPass pass,
            CallbackInfo ci
    ) {
        VitruviusWorldRenderer.renderPreparedIntoPass(pass);
    }
}
