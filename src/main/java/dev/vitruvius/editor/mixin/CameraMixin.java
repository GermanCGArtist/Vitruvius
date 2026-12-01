package dev.vitruvius.editor.mixin;

import dev.vitruvius.editor.EditorMode;
import dev.vitruvius.editor.cam.EditorCamera;
import dev.vitruvius.editor.pick.ViewMath;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import dev.vitruvius.editor.cam.OrthoView;
import net.minecraft.client.renderer.Projection;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 26.1.1 has no {@code Camera.setup}: {@code Camera.update(DeltaTracker)} calls the private
 * {@code alignWithEntity(float)}, which positions and rotates the camera from the entity and applies third person.
 * While editor mode is on we replace that step with the editor camera and mark the camera detached, which makes the
 * level renderer draw the player's own model and skips the hand, exactly like third person.
 *
 * <p>An orthographic editor view (numpad 5): at the end of {@code update} the camera's projection is switched to
 * orthographic (so sorting and layering follow vanilla's orthographic rules) and {@link ProjectionMixin} replaces the
 * matrix by one centred on the view, {@link ViewMath#orthoHalfHeight()} blocks high and as deep as the render distance
 * on both sides of the camera. The culling frustum uses the same box.
 */
@Mixin(Camera.class)
public abstract class CameraMixin {
    @Shadow private boolean detached;
    @Shadow private float depthFar;
    @Shadow @Final private Projection projection;

    @Shadow protected abstract void setRotation(float yRot, float xRot);

    @Shadow protected abstract void setPosition(double x, double y, double z);

    @Shadow protected abstract void setupOrtho(float zNear, float zFar, float width, float height, boolean invertY);

    @Inject(method = "alignWithEntity(F)V", at = @At("HEAD"), cancellable = true)
    private void vitruvius$editorCamera(float partialTicks, CallbackInfo ci) {
        if (!EditorMode.isActive()) return;
        EditorCamera cam = EditorCamera.get();
        cam.update(Minecraft.getInstance());
        Vec3 pos = cam.position();
        this.setRotation(cam.yaw(), cam.pitch());
        this.setPosition(pos.x, pos.y, pos.z);
        this.detached = true;
        ci.cancel();
    }

    @Inject(method = "update", at = @At("TAIL"))
    private void vitruvius$ortho(CallbackInfo ci) {
        boolean on = EditorMode.isActive() && ViewMath.ortho();
        OrthoView.set(on ? projection : null, (float) ViewMath.orthoHalfHeight(), depthFar);
        if (!on) return;
        Minecraft mc = Minecraft.getInstance();
        float aspect = (float) mc.getWindow().getWidth() / Math.max(1, mc.getWindow().getHeight());
        float hh = (float) ViewMath.orthoHalfHeight();
        // the size makes the projection dirty when it changes; ProjectionMixin then builds the centred matrix
        this.setupOrtho(-depthFar, depthFar, 2 * hh * aspect, 2 * hh, false);
    }

    @Inject(method = "createProjectionMatrixForCulling", at = @At("HEAD"), cancellable = true)
    private void vitruvius$orthoCulling(CallbackInfoReturnable<Matrix4f> cir) {
        if (!EditorMode.isActive() || !ViewMath.ortho()) return;
        Minecraft mc = Minecraft.getInstance();
        float aspect = (float) mc.getWindow().getWidth() / Math.max(1, mc.getWindow().getHeight());
        cir.setReturnValue(OrthoView.matrix(new Matrix4f(), (float) ViewMath.orthoHalfHeight(), aspect, depthFar));
    }
}
