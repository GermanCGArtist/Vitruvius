package dev.vitruvius.editor.pick;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.vitruvius.editor.gizmo.GizmoLayout;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class OrthoViewMathTest {
    private static final double W = 1000, H = 500;
    private final ViewMath.Basis top = ViewMath.Basis.of(180, 89.9f);
    private final double[] cam = {0.5, 100, 0.5};

    @AfterEach
    void perspectiveAgain() {
        ViewMath.setOrtho(0);
    }

    @Test
    void everyOrthoRayIsParallelToTheView() {
        ViewMath.setOrtho(10);
        double[] a = ViewMath.ray(top, 70, W, H, 0, 0), b = ViewMath.ray(top, 70, W, H, W, H);
        assertArrayEquals(a, b, 1e-12);
        assertEquals(-1, a[1], 1e-3, "looking down");
    }

    @Test
    void theRayStartsOnTheViewPlaneUnderThePixel() {
        ViewMath.setOrtho(10);                              // 20 blocks high, 40 wide
        double[] centre = ViewMath.rayOrigin(top, cam, W, H, W / 2, H / 2);
        assertArrayEquals(cam, centre, 1e-9);
        double[] right = ViewMath.rayOrigin(top, cam, W, H, W, H / 2);
        double dx = right[0] - cam[0], dz = right[2] - cam[2];
        assertEquals(20, Math.hypot(dx, dz), 1e-6, "the right edge is half the width away");
    }

    @Test
    void projectAndRayOriginAreInverses() {
        ViewMath.setOrtho(7.5);
        double[] o = ViewMath.rayOrigin(top, cam, W, H, 321, 123);
        double[] d = ViewMath.ray(top, 70, W, H, 321, 123);
        double[] p = ViewMath.project(top, cam, 70, W, H, o[0] + d[0] * 30, o[1] + d[1] * 30, o[2] + d[2] * 30);   // 30 blocks along the ray
        assertNotNull(p);
        assertEquals(321, p[0], 1e-6);
        assertEquals(123, p[1], 1e-6);
    }

    @Test
    void inOrthoNothingIsBehindTheView() {
        ViewMath.Basis b = ViewMath.Basis.of(0, 0);
        assertNull(ViewMath.project(b, new double[] {0, 0, 0}, 70, W, H, 0, 0, -5), "perspective: behind the camera");
        ViewMath.setOrtho(5);
        assertNotNull(ViewMath.project(b, new double[] {0, 0, 0}, 70, W, H, 0, 0, -5));
    }

    @Test
    void theGizmoKeepsItsPixelSizeAtAnyDepthInOrtho() {
        ViewMath.setOrtho(10);
        assertEquals(GizmoLayout.worldLen(72, 5, 70, H), GizmoLayout.worldLen(72, 500, 70, H), 1e-12);
        assertEquals(72 * 20 / H, GizmoLayout.worldLen(72, 5, 70, H), 1e-12);
        ViewMath.setOrtho(0);
        assertTrue(GizmoLayout.worldLen(72, 500, 70, H) > GizmoLayout.worldLen(72, 5, 70, H));
    }
}
