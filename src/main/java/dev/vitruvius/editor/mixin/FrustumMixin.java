package dev.vitruvius.editor.mixin;

import dev.vitruvius.editor.EditorMode;
import dev.vitruvius.editor.pick.ViewMath;
import net.minecraft.client.renderer.culling.Frustum;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * {@code Frustum.offsetToFullyIncludeCameraCube} backs the frustum off along the view until a cube around the camera
 * is inside it. That only works for a perspective frustum: in an orthographic editor view moving back changes nothing
 * at the sides, so the loop never ends (the game froze on numpad 7 with Litematica's schematic renderer calling it).
 * The orthographic box already reaches as far as the render distance on both sides, so it is used as it is.
 */
@Mixin(Frustum.class)
public abstract class FrustumMixin {
    @Inject(method = "offsetToFullyIncludeCameraCube", at = @At("HEAD"), cancellable = true)
    private void vitruvius$noBackOffInOrtho(int size, CallbackInfoReturnable<Frustum> cir) {
        if (EditorMode.isActive() && ViewMath.ortho()) cir.setReturnValue((Frustum) (Object) this);
    }
}
