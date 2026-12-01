package dev.vitruvius.editor.cam;

import net.minecraft.client.renderer.Projection;
import org.joml.Matrix4f;

/** The orthographic editor view shared by the camera mixin (which camera projection) and the projection mixin. */
public final class OrthoView {
    private OrthoView() {}

    private static volatile Projection projection;
    private static volatile float halfHeight, far;

    public static void set(Projection p, float hh, float depthFar) {
        projection = p;
        halfHeight = hh;
        far = depthFar;
    }

    public static boolean appliesTo(Projection p) {
        return p != null && p == projection && halfHeight > 0;
    }

    public static float halfHeight() {
        return halfHeight;
    }

    public static float far() {
        return far;
    }

    /** A view-centred orthographic box: {@code hh} blocks up and down, {@code far} blocks in front of and behind the camera. */
    public static Matrix4f matrix(Matrix4f dest, float hh, float aspect, float far) {
        boolean zeroToOne = com.mojang.blaze3d.systems.RenderSystem.getDevice().getDeviceInfo().isZZeroToOne();
        return dest.setOrtho(-hh * aspect, hh * aspect, -hh, hh, -far, far, zeroToOne);
    }
}
