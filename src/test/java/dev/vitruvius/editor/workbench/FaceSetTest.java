package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.shape.gui.ThumbnailMesh;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FaceSetTest {
    private static final ThumbnailMesh.Block STONE = ThumbnailMesh.cubeBlock(0xFF808080, true);
    private static final ThumbnailMesh.Block GLASS = ThumbnailMesh.cubeBlock(0x80FFFFFF, false);
    private static final FaceSet.Camera CAMERA = new FaceSet.Camera(.65, .48);
    /** Occlusion samples a sixteenth of a block apart, as at 16 pixels per block. */
    private static final double CELL = 1 / 16.0;

    private static FaceSet.Exposed exposed(Map<Vec3i,String> blocks) {
        return FaceSet.exposed(blocks, s -> s, s -> s.equals("glass") ? GLASS : STONE);
    }

    private static void box(Map<Vec3i,String> blocks, int x0, int y0, int z0, int x1, int y1, int z1, String state) {
        for (int x = x0; x < x1; x++) for (int y = y0; y < y1; y++) for (int z = z0; z < z1; z++) blocks.put(new Vec3i(x, y, z), state);
    }

    @Test void solidNeighboursHideFacesButGlassDoesNot() {
        Map<Vec3i,String> blocks = new HashMap<>();
        box(blocks, 0, 0, 0, 3, 3, 3, "stone");
        assertEquals(54, exposed(blocks).count, "only the shell of a 3x3x3 cube");
        blocks.put(new Vec3i(1, 3, 1), "glass");
        var e = exposed(blocks);
        assertEquals(54 + 5, e.count, "glass keeps the stone under it; the stone hides the glass bottom");
    }

    @Test void theSameGlassHidesTheFaceBetweenButOtherBlocksDoNot() {
        Map<Vec3i,String> blocks = new HashMap<>();
        box(blocks, 0, 0, 0, 3, 1, 1, "glass");
        assertEquals(14, exposed(blocks).count, "a row of three glass blocks shows only its outside");
        var mixed = FaceSet.exposed(Map.of(new Vec3i(0, 0, 0), "glass", new Vec3i(1, 0, 0), "tinted"), s -> s,
                s -> s.equals("glass") ? GLASS : ThumbnailMesh.cubeBlock(0x80404040, false));
        assertEquals(12, mixed.count, "different see-through blocks keep the faces between them");
    }

    @Test void aCubeShowsItsThreeFrontSidesAndCullsNothing() {
        Map<Vec3i,String> blocks = new HashMap<>();
        box(blocks, 0, 0, 0, 3, 3, 3, "stone");
        var view = FaceSet.view(exposed(blocks), CAMERA, CELL);
        assertEquals(27, view.candidates);
        assertEquals(27, view.count);
    }

    @Test void aBlockUnderARoofIsCulled() {
        Map<Vec3i,String> blocks = new HashMap<>();
        box(blocks, 0, 5, 0, 20, 6, 20, "stone");
        blocks.put(new Vec3i(10, 0, 10), "stone");
        var e = exposed(blocks);
        var view = FaceSet.view(e, CAMERA, CELL);
        for (int i = 0; i < view.count; i++) assertNotEquals(0, e.y[view.face[i]], "the hidden block draws nothing");
        assertEquals(view.candidates - 3, view.count);
        var all = FaceSet.view(e, CAMERA, 0);
        assertEquals(view.candidates, all.count);
    }

    @Test void samplesTooFineForTheGridKeepEveryFace() {
        Map<Vec3i,String> blocks = new HashMap<>();
        box(blocks, 0, 5, 0, 20, 6, 20, "stone");
        blocks.put(new Vec3i(10, 0, 10), "stone");
        var e = exposed(blocks);
        assertTrue(FaceSet.view(e, CAMERA, CELL).culled);
        var tooFine = FaceSet.view(e, CAMERA, 1e-3);
        assertFalse(tooFine.culled, "a sample spacing the grid cannot hold would drop slivers wider than it");
        assertEquals(tooFine.candidates, tooFine.count);
    }

    @Test void glassDoesNotHideWhatIsBehindIt() {
        Map<Vec3i,String> blocks = new HashMap<>();
        box(blocks, 0, 5, 0, 20, 6, 20, "glass");
        blocks.put(new Vec3i(10, 0, 10), "stone");
        var e = exposed(blocks);
        var view = FaceSet.view(e, CAMERA, CELL);
        assertEquals(view.candidates, view.count);
    }

    /** Every dropped face lies under nearer kept solid faces at every sampled point, give or take one sample spacing. */
    @Test void culledFacesAreFullyCoveredFromEveryAngle() {
        Random random = new Random(7);
        Map<Vec3i,String> blocks = new HashMap<>();
        for (int x = 0; x < 14; x++) for (int z = 0; z < 14; z++) {
            int h = 1 + random.nextInt(6);
            for (int y = 0; y < h; y++) blocks.put(new Vec3i(x, y, z), random.nextInt(9) == 0 ? "glass" : "stone");
            if (random.nextInt(5) == 0) blocks.put(new Vec3i(x, h + 2, z), "stone");
        }
        var e = exposed(blocks);
        for (double yaw = -3; yaw < 3.2; yaw += .7) for (double pitch = -1.5; pitch <= 1.5; pitch += .5) {
            var camera = new FaceSet.Camera(yaw, pitch);
            var all = FaceSet.view(e, camera, 0);
            var kept = FaceSet.view(e, camera, CELL);
            Set<Integer> keptFaces = new HashSet<>();
            for (int i = 0; i < kept.count; i++) keptFaces.add(kept.face[i]);
            assertTrue(kept.count < all.count, "an uneven field hides something");
            for (int i = 0; i < all.count; i++) {
                if (keptFaces.contains(all.face[i])) continue;
                // sample the dropped face; each point must be inside a later (nearer) kept solid face
                for (double a = .05; a < 1; a += .3) for (double b = .05; b < 1; b += .3) {
                    double pu = lerp(all.u, i, a, b), pv = lerp(all.v, i, a, b);
                    boolean covered = false;
                    for (int j = i + 1; j < all.count && !covered; j++)
                        covered = e.occluder[all.face[j]] && keptFaces.contains(all.face[j]) && inside(all, j, pu, pv);
                    assertTrue(covered, "dropped face " + all.face[i] + " is visible at yaw " + yaw + " pitch " + pitch);
                }
            }
        }
    }

    private static double lerp(float[] c, int i, double a, double b) {
        double top = c[4*i] + (c[4*i+1] - c[4*i]) * a, bottom = c[4*i+3] + (c[4*i+2] - c[4*i+3]) * a;
        return top + (bottom - top) * b;
    }

    /** The point is inside face i grown by one sample spacing. */
    private static boolean inside(FaceSet.View v, int i, double x, double y) {
        double area = 0;
        for (int k = 0; k < 4; k++) { int l = (k + 1) & 3; area += v.u[4*i+k]*v.v[4*i+l] - v.u[4*i+l]*v.v[4*i+k]; }
        for (int k = 0; k < 4; k++) {
            int l = (k + 1) & 3;
            double ex = v.u[4*i+l] - v.u[4*i+k], ey = v.v[4*i+l] - v.v[4*i+k];
            double distance = Math.signum(area) * (ex * (y - v.v[4*i+k]) - ey * (x - v.u[4*i+k])) / Math.max(1e-9, Math.hypot(ex, ey));
            if (distance < -CELL) return false;
        }
        return true;
    }

    @Test void aLargeTerrainCullsMostFaces() {
        Map<Vec3i,String> blocks = new HashMap<>();
        Random random = new Random(3);
        for (int x = 0; x < 96; x++) for (int z = 0; z < 96; z++) {
            int h = 8 + (int) (6 * Math.sin(x * .15) * Math.cos(z * .12)) + random.nextInt(2);
            for (int y = 0; y < h; y++) if (y == 0 || random.nextInt(4) != 0) blocks.put(new Vec3i(x, y, z), "stone");
        }
        var e = exposed(blocks);
        var view = FaceSet.view(e, CAMERA, CELL);
        assertTrue(view.count * 2 < view.candidates, view.count + " of " + view.candidates + " faces kept");
    }

    @Test void perspectiveSeesTheFaceTowardsTheEye() {
        Map<Vec3i,String> blocks = new HashMap<>();
        blocks.put(new Vec3i(0, 0, 0), "stone");
        // yaw 0, pitch 0 looks towards -Z
        var view = FaceSet.perspective(exposed(blocks), new FaceSet.Eye(.5, .5, 10, 0, 0, 1, 1));
        assertEquals(1, view.count, "only the south face");
        assertEquals(0, (view.minX[0] + view.maxX[0]) / 2, 1e-6, "straight ahead");
        assertEquals(0.5 / 9, view.maxX[0], 1e-6);
        var behind = FaceSet.perspective(exposed(blocks), new FaceSet.Eye(.5, .5, 10, Math.PI, 0, 1, 1));
        assertEquals(0, behind.count, "looking away");
    }

    @Test void perspectiveClipsFacesAtTheEyeAndDrawsFarFirst() {
        Map<Vec3i,String> blocks = new HashMap<>();
        box(blocks, -8, -1, -8, 9, 0, 9, "stone");
        var e = exposed(blocks);
        var view = FaceSet.perspective(e, new FaceSet.Eye(.5, .5, .5, 0, 0.2, 1.2, 1));
        assertTrue(view.count > 0);
        boolean clipped = false;
        double last = Double.POSITIVE_INFINITY;
        for (int i = 0; i < view.count; i++) {
            for (int k = 0; k < 4; k++) {
                assertTrue(Float.isFinite(view.x[4*i+k]) && Float.isFinite(view.y[4*i+k]));
                clipped |= view.t[4*i+k] > 0;
            }
            int f = view.face[i];
            assertEquals(0, e.y[f] + 1, "only the floor's top shows from above");
            double dx = e.x[f] + .5 - .5, dz = e.z[f] + .5 - .5, d = dx*dx + .25 + dz*dz;
            assertTrue(d <= last + 1e-6, "back to front");
            last = d;
        }
        assertTrue(clipped, "the floor under the eye crosses the near plane");
    }

    @Test void perspectiveKeepsEachCornersDepthAndReusesItsArrays() {
        Map<Vec3i,String> blocks = new HashMap<>();
        box(blocks, -8, -1, -8, 9, 0, 9, "stone");
        var e = exposed(blocks);
        var eye = new FaceSet.Eye(.5, 1.5, 6, 0, 0.4, 1.2, 1);
        var view = FaceSet.perspective(e, eye);
        double cp = Math.cos(eye.pitch()), sp = Math.sin(eye.pitch());
        for (int i = 0; i < view.count; i++) for (int k = 0; k < 4; k++) {
            float z = view.z[4*i+k];
            assertTrue(z >= FaceSet.NEAR - 1e-6, "in front of the near plane");
            // the corner rebuilt from its tangents and depth lies on the floor's top, y = 0
            double yc = view.y[4*i+k] * z;
            double worldY = eye.y() + yc * cp - z * sp;
            assertEquals(0, worldY, 1e-3, "corner " + k + " of entry " + i);
        }
        var again = FaceSet.perspective(e, eye, view);
        assertSame(view, again, "the arrays are reused");
        var fresh = FaceSet.perspective(e, eye);
        assertEquals(fresh.count, again.count);
        for (int i = 0; i < 4 * fresh.count; i++) {
            assertEquals(fresh.x[i], again.x[i]);
            assertEquals(fresh.z[i], again.z[i]);
        }
    }
}
