package dev.vitruvius.editor.mixin;

import dev.vitruvius.editor.cam.OrthoView;
import net.minecraft.client.renderer.Projection;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Vanilla's orthographic projection is the HUD's (origin top left, in pixels). For the camera's projection in an
 * orthographic editor view ({@link OrthoView}) the result is replaced by a box centred on the view; the version
 * counter still moves with every change of size, so the camera's cached matrices follow.
 */
@Mixin(Projection.class)
public abstract class ProjectionMixin {
    @Shadow public abstract float width();

    @Shadow public abstract float height();

    @Inject(method = "getMatrix", at = @At("RETURN"))
    private void vitruvius$centredOrtho(Matrix4f dest, CallbackInfoReturnable<Matrix4f> cir) {
        Projection self = (Projection) (Object) this;
        if (!OrthoView.appliesTo(self)) return;
        float aspect = width() / Math.max(1e-3f, height());
        OrthoView.matrix(cir.getReturnValue(), OrthoView.halfHeight(), aspect, OrthoView.far());
    }
}
