package dev.vitruvius.render;

import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Mirror;
import dev.vitruvius.editor.core.Rot;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.SignTextData;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class GhostTransformMathTest {

    @Test
    void placementMatrixMatchesTransformApplyAndBoxBoundsForAllOrientations() {
        Vec3i origin = new Vec3i(12, 64, -7);
        double camX = 5.25, camY = 70.5, camZ = 2.75;
        Box localBox = new Box(new Vec3i(0, 0, 0), new Vec3i(4, 3, 2));

        for (Rot rot : Rot.values()) {
            for (Mirror mirror : Mirror.values()) {
                Transform t = GhostTransformMath.transformFor(origin, rot, mirror);
                Matrix4f m = GhostTransformMath.placementMatrix(origin, rot, mirror, 0, 0, 0, camX, camY, camZ);

                // Every block center (b + 0.5) must land on (t.apply(b) + 0.5) in camera-relative coordinates
                for (int x = 0; x < 4; x++) {
                    for (int y = 0; y < 3; y++) {
                        for (int z = 0; z < 2; z++) {
                            Vec3i b = new Vec3i(x, y, z);
                            Vec3i expectedBlock = t.apply(b);
                            Vector3f p = new Vector3f(x + 0.5f, y + 0.5f, z + 0.5f);
                            m.transformPosition(p);
                            assertEquals(expectedBlock.x() + 0.5 - camX, p.x, 1e-4, rot + "/" + mirror + " x for " + b);
                            assertEquals(expectedBlock.y() + 0.5 - camY, p.y, 1e-4, rot + "/" + mirror + " y for " + b);
                            assertEquals(expectedBlock.z() + 0.5 - camZ, p.z, 1e-4, rot + "/" + mirror + " z for " + b);
                        }
                    }
                }

                // Transformed 8 corners of the continuous box must match Box.transformed(t) exactly
                Box expectedBox = localBox.transformed(t);
                float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY, minZ = Float.POSITIVE_INFINITY;
                float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
                for (int c = 0; c < 8; c++) {
                    Vector3f corner = new Vector3f(
                            (c & 1) == 0 ? 0f : 4f,
                            (c & 2) == 0 ? 0f : 3f,
                            (c & 4) == 0 ? 0f : 2f
                    );
                    m.transformPosition(corner);
                    minX = Math.min(minX, corner.x);
                    minY = Math.min(minY, corner.y);
                    minZ = Math.min(minZ, corner.z);
                    maxX = Math.max(maxX, corner.x);
                    maxY = Math.max(maxY, corner.y);
                    maxZ = Math.max(maxZ, corner.z);
                }
                assertEquals(expectedBox.min().x() - camX, minX, 1e-4);
                assertEquals(expectedBox.min().y() - camY, minY, 1e-4);
                assertEquals(expectedBox.min().z() - camZ, minZ, 1e-4);
                assertEquals(expectedBox.maxExclusive().x() - camX, maxX, 1e-4);
                assertEquals(expectedBox.maxExclusive().y() - camY, maxY, 1e-4);
                assertEquals(expectedBox.maxExclusive().z() - camZ, maxZ, 1e-4);
            }
        }
    }

    @Test
    void pivotMatrixMatchesDiscreteMoveRotateAndMirrorAboutPivot() {
        Vec3i pivot = new Vec3i(10, 64, 20);
        Vec3i delta = new Vec3i(-3, 2, 5);
        int secX = 0, secY = 64, secZ = 16;
        Vec3i worldBlock = new Vec3i(13, 66, 22);
        double camX = 11.0, camY = 68.0, camZ = 19.0;

        for (Rot rot : Rot.values()) {
            for (Mirror mirror : Mirror.values()) {
                Transform lin = new Transform(Vec3i.ZERO, rot, mirror);
                Vec3i expected = pivot.add(lin.applyVector(worldBlock.sub(pivot))).add(delta);

                Matrix4f m = GhostTransformMath.pivotMatrix(pivot, delta, rot, mirror, secX, secY, secZ, camX, camY, camZ);
                Vector3f localPt = new Vector3f(
                        worldBlock.x() - secX + 0.5f,
                        worldBlock.y() - secY + 0.5f,
                        worldBlock.z() - secZ + 0.5f
                );
                m.transformPosition(localPt);

                assertEquals(expected.x() + 0.5 - camX, localPt.x, 1e-4, rot + "/" + mirror + " x");
                assertEquals(expected.y() + 0.5 - camY, localPt.y, 1e-4, rot + "/" + mirror + " y");
                assertEquals(expected.z() + 0.5 - camZ, localPt.z, 1e-4, rot + "/" + mirror + " z");
            }
        }
    }

    @Test
    void detectsMirroredWindingAndFlipsQuadIndices() {
        for (Rot rot : Rot.values()) {
            assertFalse(GhostTransformMath.requiresFlippedWinding(rot, Mirror.NONE), rot.name());
            assertTrue(GhostTransformMath.requiresFlippedWinding(rot, Mirror.FRONT_BACK), rot.name() + " FRONT_BACK");
            assertTrue(GhostTransformMath.requiresFlippedWinding(rot, Mirror.LEFT_RIGHT), rot.name() + " LEFT_RIGHT");
        }
        assertArrayEquals(new int[]{0, 1, 2, 2, 3, 0, 4, 5, 6, 6, 7, 4}, GhostTransformMath.quadIndices(2, false));
        assertArrayEquals(new int[]{0, 2, 1, 2, 0, 3, 4, 6, 5, 6, 4, 7}, GhostTransformMath.quadIndices(2, true));
    }

    @Test
    void transformedSignFrameRemainsRightHandedAndReadableUnderMirror() {
        var tag = SignTextData.toTag(false, "EXIT\nNORTH", "white", true);
        var label = SignTextData.extract(new Vec3i(4, 64, 8), "minecraft:oak_wall_sign[facing=east]", tag);
        assertNotNull(label);

        for (Rot rot : Rot.values()) {
            for (Mirror mirror : Mirror.values()) {
                var frame = GhostTransformMath.transformSignFrame(label, new Vec3i(4, 64, 8), new Vec3i(2, 0, -1), rot, mirror);
                // Normal and right are orthogonal unit vectors in XZ plane
                assertEquals(0.0, frame.normal().dot(frame.right()), 1e-6);
                assertEquals(1.0, Math.hypot(frame.normal().x(), frame.normal().z()), 1e-6);
                assertEquals(1.0, Math.hypot(frame.right().x(), frame.right().z()), 1e-6);

                // Verify cross product of (e1=down=(0,-1,0), e2=right) points along outward normal (+CCW front face)
                double cx = (-1.0) * frame.right().z() - 0.0 * frame.right().y(); // = -right.z = nx
                double cz = 0.0 * frame.right().y() - (-1.0) * frame.right().x(); // =  right.x = nz
                double dot = cx * frame.normal().x() + cz * frame.normal().z();
                assertTrue(dot > 0.99, "Sign text winding must face outward for " + rot + "/" + mirror + ", dot=" + dot);
            }
        }
    }

    @Test
    void lruCacheEvictsLeastRecentlyUsedAndInvokesCallbackOnce() {
        List<String> evicted = new ArrayList<>();
        var cache = new GhostTransformMath.LruCache<String, Integer>(4, (k, v) -> evicted.add(k));

        cache.put("a", 1);
        cache.put("b", 2);
        cache.put("c", 3);
        cache.put("d", 4);
        assertEquals(4, cache.size());
        assertTrue(evicted.isEmpty());

        // Access "a" so "b" becomes least recently used
        assertEquals(1, cache.get("a"));
        cache.put("e", 5);
        assertEquals(List.of("b"), evicted);
        assertFalse(cache.containsKey("b"));
        assertTrue(cache.containsKey("a"));

        // Overwriting existing key evicts previous value once
        cache.put("a", 10);
        assertEquals(List.of("b", "a"), evicted);
        assertEquals(4, cache.size());

        // Clear closes all remaining entries (4 entries + 2 prior evictions = 6 callbacks total)
        cache.clear();
        assertEquals(0, cache.size());
        assertEquals(6, evicted.size());
    }
}
