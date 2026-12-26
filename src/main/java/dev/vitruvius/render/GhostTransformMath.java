package dev.vitruvius.render;

import dev.vitruvius.editor.core.Mirror;
import dev.vitruvius.editor.core.Rot;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.SignTextData;
import dev.vitruvius.editor.workbench.Vec3d;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;

/**
 * Pure math helpers for live ghost block previews (placement & pivot-relative transforms),
 * mirrored triangle winding detection, sign-frame transformation, and bounded LRU eviction.
 * Zero Minecraft or LWJGL client singleton dependencies so it can be unit-tested directly.
 */
public final class GhostTransformMath {
    private GhostTransformMath() {}

    /**
     * Exact linear {@code 3x3} part of {@link Transform} (mirror first, then clockwise Y rotation)
     * embedded in a {@link Matrix4f}. Matches {@link Transform#applyVector(Vec3i)} identically.
     *
     * <p>Basis columns:
     * <ul>
     *   <li>{@code Mirror.NONE}: {@code (1,0,0), (0,1,0), (0,0,1)}</li>
     *   <li>{@code Mirror.FRONT_BACK}: {@code (-1,0,0), (0,1,0), (0,0,1)}</li>
     *   <li>{@code Mirror.LEFT_RIGHT}: {@code (1,0,0), (0,1,0), (0,0,-1)}</li>
     * </ul>
     * Followed by clockwise Y rotation: {@code (x,y,z) -> (-z,y,x)} per step.
     */
    public static Matrix4f linearMatrix(Rot rot, Mirror mirror) {
        Rot r = rot == null ? Rot.NONE : rot;
        Mirror m = mirror == null ? Mirror.NONE : mirror;

        float sx = m == Mirror.FRONT_BACK ? -1f : 1f;
        float sz = m == Mirror.LEFT_RIGHT ? -1f : 1f;

        // Columns of L * e_x, L * e_y, L * e_z (mirror first, then rot)
        float m00, m20, m02, m22;
        switch (r) {
            case CW_90 -> {
                // (x, y, z) -> (-z, y, x)
                m00 = 0f;  m20 = sx;
                m02 = -sz; m22 = 0f;
            }
            case CW_180 -> {
                // (x, y, z) -> (-x, y, -z)
                m00 = -sx; m20 = 0f;
                m02 = 0f;  m22 = -sz;
            }
            case CCW_90 -> {
                // (x, y, z) -> (z, y, -x)
                m00 = 0f;  m20 = -sx;
                m02 = sz;  m22 = 0f;
            }
            default -> {
                m00 = sx;  m20 = 0f;
                m02 = 0f;  m22 = sz;
            }
        }
        return new Matrix4f().set(
                m00, 0f, m20, 0f,
                0f,  1f, 0f,  0f,
                m02, 0f, m22, 0f,
                0f,  0f, 0f,  1f
        );
    }

    /**
     * Camera-relative {@link Matrix4f} placing a preview section whose vertices are stored relative
     * to {@code sectionOrigin} (in schematic-local coordinates) under {@code Transform(origin, rot, mirror)}.
     *
     * <p>The linear transform acts about block {@code (0,0,0)}'s center {@code (0.5, 0.5, 0.5)} so that
     * every unit block cube {@code [b, b+1]} maps identically onto {@code [t.apply(b), t.apply(b)+1]},
     * keeping the transformed bounding box flush with {@code Box.transformed(t)} and {@code origin}.
     */
    public static Matrix4f placementMatrix(
            Vec3i origin,
            Rot rot,
            Mirror mirror,
            double sectionLocalX,
            double sectionLocalY,
            double sectionLocalZ,
            double camX,
            double camY,
            double camZ
    ) {
        Vec3i o = origin == null ? Vec3i.ZERO : origin;
        double cx = 0.5, cy = 0.5, cz = 0.5;
        return new Matrix4f()
                .translate(
                        (float) (o.x() + cx - camX),
                        (float) (o.y() + cy - camY),
                        (float) (o.z() + cz - camZ)
                )
                .mul(linearMatrix(rot, mirror))
                .translate(
                        (float) (sectionLocalX - cx),
                        (float) (sectionLocalY - cy),
                        (float) (sectionLocalZ - cz)
                );
    }

    /**
     * Camera-relative {@link Matrix4f} transforming an already-uploaded world-space section (with
     * vertices relative to {@code (secWorldX, secWorldY, secWorldZ)}) around block {@code pivot}'s
     * center {@code (pivot + 0.5)}, then translating by {@code delta}.
     */
    public static Matrix4f pivotMatrix(
            Vec3i pivot,
            Vec3i delta,
            Rot rot,
            Mirror mirror,
            double secWorldX,
            double secWorldY,
            double secWorldZ,
            double camX,
            double camY,
            double camZ
    ) {
        Vec3i p = pivot == null ? Vec3i.ZERO : pivot;
        Vec3i d = delta == null ? Vec3i.ZERO : delta;
        double cx = p.x() + 0.5;
        double cy = p.y() + 0.5;
        double cz = p.z() + 0.5;
        return new Matrix4f()
                .translate(
                        (float) (cx + d.x() - camX),
                        (float) (cy + d.y() - camY),
                        (float) (cz + d.z() - camZ)
                )
                .mul(linearMatrix(rot, mirror))
                .translate(
                        (float) (secWorldX - cx),
                        (float) (secWorldY - cy),
                        (float) (secWorldZ - cz)
                );
    }

    /**
     * Returns {@code true} when {@code matrix} reverses handedness (negative 3x3 determinant, e.g.
     * mirroring along X or Z), which flips triangle winding and requires reversed indices or no-cull.
     */
    public static boolean requiresFlippedWinding(Matrix4f matrix) {
        return matrix != null && matrix.determinant3x3() < 0f;
    }

    /** Convenience overload for a {@link Rot}/{@link Mirror} pair. */
    public static boolean requiresFlippedWinding(Rot rot, Mirror mirror) {
        return linearMatrix(rot, mirror).determinant3x3() < 0f;
    }

    /**
     * Computes the exact placement transform whose transformed bounding box min corner sits flush on
     * {@code surfacePos}, matching {@link Transform#canonical()} and {@link dev.vitruvius.editor.core.Box#transformed(Transform)}.
     */
    public static Transform transformFor(Vec3i surfacePos, Rot rot, Mirror mirror) {
        return new Transform(
                surfacePos == null ? Vec3i.ZERO : surfacePos,
                rot == null ? Rot.NONE : rot,
                mirror == null ? Mirror.NONE : mirror
        ).canonical();
    }

    /**
     * Builds the triangle index array for {@code quadCount} sequential quads.
     * Standard CCW winding is {@code (0, 1, 2, 2, 3, 0)}; reversed winding for negative-determinant
     * mirror previews is {@code (0, 2, 1, 2, 0, 3)}.
     */
    public static int[] quadIndices(int quadCount, boolean reversed) {
        int[] out = new int[quadCount * 6];
        for (int i = 0; i < quadCount; i++) {
            int v = i * 4;
            int idx = i * 6;
            if (!reversed) {
                out[idx] = v;
                out[idx + 1] = v + 1;
                out[idx + 2] = v + 2;
                out[idx + 3] = v + 2;
                out[idx + 4] = v + 3;
                out[idx + 5] = v;
            } else {
                out[idx] = v;
                out[idx + 1] = v + 2;
                out[idx + 2] = v + 1;
                out[idx + 3] = v + 2;
                out[idx + 4] = v;
                out[idx + 5] = v + 3;
            }
        }
        return out;
    }

    /** Transformed sign face frame guaranteed to stay right-handed and readable even under mirrors. */
    public record SignFrame(Vec3d center, Vec3d normal, Vec3d right) {}

    /**
     * Transforms a sign label's center and outward facing normal around block {@code pivot}
     * (using {@code center = pivot + 0.5}) plus {@code delta}, and recomputes a right-handed
     * horizontal {@code right = (nz, 0, -nx)} axis so text is never drawn mirrored backwards.
     */
    public static SignFrame transformSignFrame(
            SignTextData.Label label,
            Vec3i pivot,
            Vec3i delta,
            Rot rot,
            Mirror mirror
    ) {
        Vec3i p = pivot == null ? Vec3i.ZERO : pivot;
        Vec3i d = delta == null ? Vec3i.ZERO : delta;
        Matrix4f lin = linearMatrix(rot, mirror);
        double cx = p.x() + 0.5;
        double cy = p.y() + 0.5;
        double cz = p.z() + 0.5;

        double lx = label.center().x() - cx;
        double ly = label.center().y() - cy;
        double lz = label.center().z() - cz;

        double tx = cx + d.x() + lin.m00() * lx + lin.m10() * ly + lin.m20() * lz;
        double ty = cy + d.y() + lin.m01() * lx + lin.m11() * ly + lin.m21() * lz;
        double tz = cz + d.z() + lin.m02() * lx + lin.m12() * ly + lin.m22() * lz;

        double nx = lin.m00() * label.normal().x() + lin.m10() * label.normal().y() + lin.m20() * label.normal().z();
        double ny = lin.m01() * label.normal().x() + lin.m11() * label.normal().y() + lin.m21() * label.normal().z();
        double nz = lin.m02() * label.normal().x() + lin.m12() * label.normal().y() + lin.m22() * label.normal().z();
        double nLen = Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (nLen > 1e-6) {
            nx /= nLen;
            ny /= nLen;
            nz /= nLen;
        }
        // Right-handed Y-up screen-right for a viewer facing opposite the outward normal.
        Vec3d right = new Vec3d(nz, 0.0, -nx);
        double rLen = Math.hypot(right.x(), right.z());
        if (rLen > 1e-6) {
            right = new Vec3d(right.x() / rLen, 0.0, right.z() / rLen);
        }
        return new SignFrame(new Vec3d(tx, ty, tz), new Vec3d(nx, ny, nz), right);
    }

    /**
     * Builds the camera-relative {@link Matrix4f} for rendering 2D {@code Font} text onto a sign face.
     * Minecraft's {@code Font} draws left-to-right along {@code +X} and top-to-bottom along {@code +Y}.
     * At {@code scale}, 1 font pixel equals {@code scale} world blocks.
     */
    public static Matrix4f signTextMatrix(
            SignFrame frame,
            double camX,
            double camY,
            double camZ,
            float scale,
            float normalNudge
    ) {
        Vec3d c = frame.center();
        Vec3d n = frame.normal();
        Vec3d r = frame.right();
        double px = c.x() + n.x() * normalNudge - camX;
        double py = c.y() + n.y() * normalNudge - camY;
        double pz = c.z() + n.z() * normalNudge - camZ;

        return new Matrix4f().set(
                (float) (r.x() * scale), (float) (r.y() * scale), (float) (r.z() * scale), 0f,
                0f, -scale, 0f, 0f,
                (float) n.x(), (float) n.y(), (float) n.z(), 0f,
                (float) px, (float) py, (float) pz, 1f
        );
    }

    /**
     * Simple bounded access-order LRU cache with an eviction callback (e.g., to close GPU buffers).
     * Not synchronized; caller guards thread access as needed.
     */
    public static final class LruCache<K, V> {
        private final int maxEntries;
        private final BiConsumer<K, V> onEvict;
        private final LinkedHashMap<K, V> map;

        public LruCache(int maxEntries, BiConsumer<K, V> onEvict) {
            if (maxEntries < 1) throw new IllegalArgumentException("maxEntries must be >= 1");
            this.maxEntries = maxEntries;
            this.onEvict = Objects.requireNonNullElse(onEvict, (k, v) -> {});
            this.map = new LinkedHashMap<>(16, 0.75f, true);
        }

        public V get(K key) {
            return map.get(key);
        }

        public boolean containsKey(K key) {
            return map.containsKey(key);
        }

        public int size() {
            return map.size();
        }

        public List<K> keys() {
            return new ArrayList<>(map.keySet());
        }

        public V put(K key, V value) {
            V prev = map.put(key, value);
            if (prev != null && prev != value) {
                onEvict.accept(key, prev);
            }
            while (map.size() > maxEntries) {
                var it = map.entrySet().iterator();
                if (!it.hasNext()) break;
                var oldest = it.next();
                it.remove();
                onEvict.accept(oldest.getKey(), oldest.getValue());
            }
            return prev;
        }

        public V remove(K key) {
            V prev = map.remove(key);
            if (prev != null) {
                onEvict.accept(key, prev);
            }
            return prev;
        }

        public void clear() {
            List<Map.Entry<K, V>> copy = new ArrayList<>(map.entrySet());
            map.clear();
            for (var e : copy) {
                onEvict.accept(e.getKey(), e.getValue());
            }
        }
    }
}
