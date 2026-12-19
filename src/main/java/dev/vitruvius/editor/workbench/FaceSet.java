package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.shape.gui.ThumbnailMesh;
import java.util.*;
import java.util.function.Function;

/**
 * The faces the 3D preview draws, in two stages so that neither runs every frame.
 *
 * <p>{@link #exposed} runs once per geometry: every model quad not hidden by an opaque neighbour, as flat arrays.
 * {@link #view} runs when the camera turns: it projects the front-facing faces orthographically, sorts them back
 * to front, and drops the faces that nearer opaque faces cover completely. A dropped face would have been painted
 * over in full, so the picture does not change, but a closed model then draws roughly its outer shell instead of
 * every face behind it. Pan and zoom only scale and move the projection, so they need neither stage.
 *
 * <p>{@link #perspective} is the fly camera's counterpart: it runs whenever the eye moves, sorts by distance from
 * the eye, drops what is behind it or outside the view, and clips faces at the near plane.
 *
 * <p>Pure Java (no ImGui or Minecraft), so the evaluator tests can run it.
 */
final class FaceSet {
    private FaceSet() {}

    /** Directions in model order: DOWN, UP, NORTH, SOUTH, WEST, EAST. */
    static final int[][] NORMALS = {{0,-1,0},{0,1,0},{0,0,-1},{0,0,1},{-1,0,0},{1,0,0}};

    /** View-independent faces of one geometry. */
    static final class Exposed {
        int count;
        int[] x = new int[64], y = new int[64], z = new int[64];
        /** Index into {@link #quads}. */
        int[] quad = new int[64];
        /** Culling direction 0..5, or 6 for a quad that is never culled. */
        byte[] dir = new byte[64];
        /** A culled face of a solid block: it hides what is behind it. */
        boolean[] occluder = new boolean[64];
        /** Each distinct model quad once. */
        final List<ThumbnailMesh.Quad> quads = new ArrayList<>();

        private void add(int bx, int by, int bz, int q, int d, boolean occludes) {
            if (count == x.length) {
                int n = count * 2;
                x = Arrays.copyOf(x, n); y = Arrays.copyOf(y, n); z = Arrays.copyOf(z, n);
                quad = Arrays.copyOf(quad, n); dir = Arrays.copyOf(dir, n); occluder = Arrays.copyOf(occluder, n);
            }
            x[count] = bx; y[count] = by; z[count] = bz; quad[count] = q; dir[count] = (byte) d; occluder[count] = occludes;
            count++;
        }
    }

    /**
     * The faces of {@code blocks} that neither an opaque neighbour nor the same see-through block next to them hides;
     * {@code model} resolves a block state.
     */
    static <C> Exposed exposed(Map<Vec3i,C> blocks, Function<C,String> state, Function<String,ThumbnailMesh.Block> model) {
        Exposed out = new Exposed();
        Map<ThumbnailMesh.Quad,Integer> ids = new IdentityHashMap<>();
        Map<String,ThumbnailMesh.Block> models = new HashMap<>();
        for (var entry : blocks.entrySet()) {
            String own = state.apply(entry.getValue());
            ThumbnailMesh.Block m = models.computeIfAbsent(own, model);
            Vec3i p = entry.getKey();
            for (int d = 0; d < 6; d++) {
                ThumbnailMesh.Quad[] quads = m.culled()[d];
                if (quads.length == 0) continue;
                int[] n = NORMALS[d];
                C neighbor = blocks.get(new Vec3i(p.x() + n[0], p.y() + n[1], p.z() + n[2]));
                if (neighbor == null) { addFaces(out, ids, p, quads, d, m.opaque()); continue; }
                String next = state.apply(neighbor);
                if (models.computeIfAbsent(next, model).opaque()) continue;
                // like Minecraft: two of the same see-through block (glass, water) hide the face between them
                if (!m.opaque() && own.equals(next)) continue;
                addFaces(out, ids, p, quads, d, m.opaque());
            }
            for (var q : m.unculled()) out.add(p.x(), p.y(), p.z(), id(out, ids, q), 6, false);
        }
        return out;
    }

    private static void addFaces(Exposed out, Map<ThumbnailMesh.Quad,Integer> ids, Vec3i p, ThumbnailMesh.Quad[] quads, int d, boolean opaque) {
        for (var q : quads) out.add(p.x(), p.y(), p.z(), id(out, ids, q), d, opaque);
    }

    private static int id(Exposed out, Map<ThumbnailMesh.Quad,Integer> ids, ThumbnailMesh.Quad q) {
        return ids.computeIfAbsent(q, k -> { out.quads.add(k); return out.quads.size() - 1; });
    }

    /** The camera's projection: screen right {@code u}, screen up {@code v}, and depth towards the viewer. */
    record Camera(double yaw, double pitch) {
        double cy() { return Math.cos(yaw); }
        double sy() { return Math.sin(yaw); }
        double cp() { return Math.cos(pitch); }
        double sp() { return Math.sin(pitch); }
    }

    /** Faces in drawing order (back to front), projected to (u, v) in blocks; screen = origin + scale * (u, -v). */
    static final class View {
        int count;
        /** Index into the exposed arrays. */
        int[] face;
        /** Four corners per face. */
        float[] u, v;
        float[] minU, maxU, minV, maxV;
        /** Faces before culling; for tests and the status line. */
        int candidates;
        /** Hidden faces were dropped: false when culling was off or the model too large for the sample spacing. */
        boolean culled;
    }

    /** Most coverage samples along one side of the occlusion grid. */
    static final int MAX_GRID = 4096;

    /**
     * The faces this camera angle shows. {@code cell} is the spacing in blocks of the occlusion samples, about one
     * screen pixel; 0 keeps every front-facing face.
     */
    static View view(Exposed e, Camera cam, double cell) {
        double cy = cam.cy(), sy = cam.sy(), cp = cam.cp(), sp = cam.sp();
        boolean[] front = new boolean[6];
        for (int d = 0; d < 6; d++) {
            int[] n = NORMALS[d];
            front[d] = (n[0]*sy + n[2]*cy)*cp + n[1]*sp > 1e-9;
        }
        // each distinct quad projected once, relative to its block
        int quads = e.quads.size();
        float[] qu = new float[quads*4], qv = new float[quads*4];
        double[] qd = new double[quads];
        boolean[] qFront = new boolean[quads];
        for (int i = 0; i < quads; i++) {
            float[] p = e.quads.get(i).pos();
            double d = 0;
            for (int k = 0; k < 4; k++) {
                double x = p[3*k], y = p[3*k+1], z = p[3*k+2];
                qu[4*i+k] = (float)(x*cy - z*sy);
                qv[4*i+k] = (float)(y*cp - (x*sy + z*cy)*sp);
                d += (x*sy + z*cy)*cp + y*sp;
            }
            qd[i] = d / 4;
        }
        // front-facing candidates, keyed by depth so one primitive sort orders them
        int n = 0;
        long[] keys = new long[e.count];
        for (int f = 0; f < e.count; f++) {
            int d = e.dir[f];
            if (d < 6 && !front[d]) continue;
            double depth = (e.x[f]*sy + e.z[f]*cy)*cp + e.y[f]*sp + qd[e.quad[f]];
            keys[n++] = ((long) sortable((float) depth) << 32) | (f & 0xFFFFFFFFL);
        }
        if (n > 200_000) Arrays.parallelSort(keys, 0, n);
        else Arrays.sort(keys, 0, n);

        View out = new View();
        out.candidates = n;
        out.face = new int[n];
        out.u = new float[4*n]; out.v = new float[4*n];
        out.minU = new float[n]; out.maxU = new float[n]; out.minV = new float[n]; out.maxV = new float[n];
        float lowU = Float.POSITIVE_INFINITY, highU = Float.NEGATIVE_INFINITY, lowV = Float.POSITIVE_INFINITY, highV = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < n; i++) {
            int f = (int) keys[i];
            int q = e.quad[f];
            float bu = (float)(e.x[f]*cy - e.z[f]*sy), bv = (float)(e.y[f]*cp - (e.x[f]*sy + e.z[f]*cy)*sp);
            float a = Float.POSITIVE_INFINITY, b = Float.NEGATIVE_INFINITY, c = Float.POSITIVE_INFINITY, d = Float.NEGATIVE_INFINITY;
            for (int k = 0; k < 4; k++) {
                float pu = bu + qu[4*q+k], pv = bv + qv[4*q+k];
                out.u[4*i+k] = pu; out.v[4*i+k] = pv;
                a = Math.min(a, pu); b = Math.max(b, pu); c = Math.min(c, pv); d = Math.max(d, pv);
            }
            out.face[i] = f;
            out.minU[i] = a; out.maxU[i] = b; out.minV[i] = c; out.maxV[i] = d;
            lowU = Math.min(lowU, a); highU = Math.max(highU, b); lowV = Math.min(lowV, c); highV = Math.max(highV, d);
        }
        out.count = n;
        if (cell > 0 && n > 0) cull(e, out, cell, lowU, highU, lowV, highV);
        return out;
    }

    /** A perspective camera: the eye in blocks, the same yaw and pitch as {@link Camera}, and the view's half extents as tangents. */
    record Eye(double x, double y, double z, double yaw, double pitch, double tanX, double tanY) {}

    /** Nearest distance drawn in front of the eye, in blocks; faces closer than that are clipped. */
    static final double NEAR = 0.05;

    /**
     * Faces seen from an eye, back to front, as screen tangents: screen = centre + focal * (x, -y). Faces behind the
     * eye or outside the view are dropped, faces crossing the near plane are clipped (a clipped face may become two
     * entries). Each corner records where it lies on the source face's outline, as corner {@code from} moved {@code t}
     * of the way to corner {@code to}, so texture coordinates follow the clip, and its distance in front of the eye
     * ({@code z}), so a caller can map textures with perspective. The arrays are reused from frame to frame.
     */
    static final class Perspective {
        int count;
        int[] face = new int[64];
        float[] x = new float[256], y = new float[256], z = new float[256], t = new float[256];
        /** Scratch: the sort keys and quad centres of the last build. */
        private long[] keys = new long[0];
        private double[] centres = new double[0];
        byte[] from = new byte[256], to = new byte[256];
        float[] minX = new float[64], maxX = new float[64], minY = new float[64], maxY = new float[64];

        private void grow() {
            int n = face.length * 2;
            face = Arrays.copyOf(face, n);
            minX = Arrays.copyOf(minX, n); maxX = Arrays.copyOf(maxX, n); minY = Arrays.copyOf(minY, n); maxY = Arrays.copyOf(maxY, n);
            x = Arrays.copyOf(x, 4*n); y = Arrays.copyOf(y, 4*n); z = Arrays.copyOf(z, 4*n); t = Arrays.copyOf(t, 4*n);
            from = Arrays.copyOf(from, 4*n); to = Arrays.copyOf(to, 4*n);
        }
    }

    static Perspective perspective(Exposed e, Eye eye) { return perspective(e, eye, null); }

    /** As {@link #perspective(Exposed, Eye)}, filling {@code reuse} (when not null) instead of new arrays. */
    static Perspective perspective(Exposed e, Eye eye, Perspective reuse) {
        Perspective out = reuse != null ? reuse : new Perspective();
        out.count = 0;
        double cy = Math.cos(eye.yaw()), sy = Math.sin(eye.yaw()), cp = Math.cos(eye.pitch()), sp = Math.sin(eye.pitch());
        double tanX = eye.tanX(), tanY = eye.tanY();
        int quads = e.quads.size();
        if (out.centres.length < 3*quads) out.centres = new double[3*quads];
        double[] qc = out.centres;
        Arrays.fill(qc, 0, 3*quads, 0);
        for (int i = 0; i < quads; i++) {
            float[] p = e.quads.get(i).pos();
            for (int k = 0; k < 4; k++) for (int a = 0; a < 3; a++) qc[3*i+a] += p[3*k+a] / 4.0;
        }
        // candidates: facing the eye and inside the view (with a block of slack), keyed by distance, farthest first
        int n = 0;
        if (out.keys.length < e.count) out.keys = new long[e.count];
        long[] keys = out.keys;
        double slack = 1.5;
        for (int f = 0; f < e.count; f++) {
            int q = e.quad[f];
            double rx = e.x[f] + qc[3*q] - eye.x(), ry = e.y[f] + qc[3*q+1] - eye.y(), rz = e.z[f] + qc[3*q+2] - eye.z();
            int d = e.dir[f];
            if (d < 6) {
                int[] nn = NORMALS[d];
                if (nn[0]*rx + nn[1]*ry + nn[2]*rz >= 0) continue;           // seen from behind
            }
            double zc = -(rx*sy*cp + ry*sp + rz*cy*cp);
            if (zc < -slack) continue;
            double xc = rx*cy - rz*sy, yc = -rx*sy*sp + ry*cp - rz*cy*sp;
            double reachX = (zc + slack) * tanX + slack, reachY = (zc + slack) * tanY + slack;
            if (Math.abs(xc) > reachX || Math.abs(yc) > reachY) continue;
            double dist = rx*rx + ry*ry + rz*rz;
            keys[n++] = ((long) sortable((float) -dist) << 32) | (f & 0xFFFFFFFFL);
        }
        if (n > 200_000) Arrays.parallelSort(keys, 0, n);
        else Arrays.sort(keys, 0, n);

        double[] cx = new double[4], cyc = new double[4], cz = new double[4];
        double[] px = new double[6], py = new double[6], pz = new double[6], pt = new double[6];
        int[] pf = new int[6], pto = new int[6];
        for (int i = 0; i < n; i++) {
            int f = (int) keys[i];
            float[] p = e.quads.get(e.quad[f]).pos();
            boolean clip = false;
            for (int k = 0; k < 4; k++) {
                double rx = e.x[f] + p[3*k] - eye.x(), ry = e.y[f] + p[3*k+1] - eye.y(), rz = e.z[f] + p[3*k+2] - eye.z();
                cx[k] = rx*cy - rz*sy;
                cyc[k] = -rx*sy*sp + ry*cp - rz*cy*sp;
                cz[k] = -(rx*sy*cp + ry*sp + rz*cy*cp);
                if (cz[k] < NEAR) clip = true;
            }
            int m = 0;
            if (!clip) {
                for (int k = 0; k < 4; k++) { px[k] = cx[k]; py[k] = cyc[k]; pz[k] = cz[k]; pf[k] = k; pto[k] = k; pt[k] = 0; }
                m = 4;
            } else {
                // Sutherland-Hodgman against z = NEAR: a quad becomes at most a pentagon
                for (int k = 0; k < 4; k++) {
                    int l = (k + 1) & 3;
                    boolean in = cz[k] >= NEAR, nextIn = cz[l] >= NEAR;
                    if (in) { px[m] = cx[k]; py[m] = cyc[k]; pz[m] = cz[k]; pf[m] = k; pto[m] = k; pt[m] = 0; m++; }
                    if (in != nextIn) {
                        double s = (NEAR - cz[k]) / (cz[l] - cz[k]);
                        px[m] = cx[k] + (cx[l] - cx[k]) * s; py[m] = cyc[k] + (cyc[l] - cyc[k]) * s; pz[m] = NEAR;
                        pf[m] = k; pto[m] = l; pt[m] = s; m++;
                    }
                }
                if (m < 3) continue;
            }
            // a fan of quads: 0123, then 0345 (a triangle repeats its last corner)
            for (int start = 1; start < m - 1; start += 2) {
                if (out.count == out.face.length) out.grow();
                int at = out.count++;
                out.face[at] = f;
                float a = Float.POSITIVE_INFINITY, b = Float.NEGATIVE_INFINITY, c = Float.POSITIVE_INFINITY, d = Float.NEGATIVE_INFINITY;
                for (int k = 0; k < 4; k++) {
                    int v = k == 0 ? 0 : Math.min(start + k - 1, m - 1);
                    float sx = (float) (px[v] / pz[v]), sv = (float) (py[v] / pz[v]);
                    out.x[4*at+k] = sx; out.y[4*at+k] = sv; out.z[4*at+k] = (float) pz[v];
                    out.from[4*at+k] = (byte) pf[v]; out.to[4*at+k] = (byte) pto[v]; out.t[4*at+k] = (float) pt[v];
                    a = Math.min(a, sx); b = Math.max(b, sx); c = Math.min(c, sv); d = Math.max(d, sv);
                }
                out.minX[at] = a; out.maxX[at] = b; out.minY[at] = c; out.maxY[at] = d;
            }
        }
        return out;
    }

    /** Float bits that sort like the floats as signed ints. */
    private static int sortable(float f) {
        int bits = Float.floatToRawIntBits(f);
        return bits ^ ((bits >> 31) & 0x7FFFFFFF);
    }

    /**
     * Front to back over a grid of sample points {@code cell} apart: a face is dropped when every sample within
     * half a cell of it is already inside a nearer solid face; a solid face then marks the samples inside it. With
     * samples about a pixel apart, what a dropped face could still have shown is narrower than a pixel.
     */
    private static void cull(Exposed e, View view, double cell, float lowU, float highU, float lowV, float highV) {
        // Samples further apart than asked could drop a sliver wider than a pixel: then keep every face instead
        if (Math.max(highU - lowU, highV - lowV) / cell > MAX_GRID - 3) return;
        view.culled = true;
        int cols = (int) Math.ceil((highU - lowU) / cell) + 2, rows = (int) Math.ceil((highV - lowV) / cell) + 2;
        long[] covered = new long[(int) (((long) cols * rows + 63) >>> 6)];
        boolean[] keep = new boolean[view.count];
        double[] range = new double[2];
        double half = cell / 2, slack = 1e-4;
        int kept = 0;
        for (int i = view.count - 1; i >= 0; i--) {
            if (!flat(view, i)) { keep[i] = true; kept++; continue; }               // edge-on: keep, never covers
            int c0 = Math.max(0, (int) Math.floor((view.minU[i] - lowU - half) / cell));
            int c1 = Math.min(cols - 1, (int) Math.ceil((view.maxU[i] - lowU + half) / cell));
            int r0 = Math.max(0, (int) Math.floor((view.minV[i] - lowV - half) / cell));
            int r1 = Math.min(rows - 1, (int) Math.ceil((view.maxV[i] - lowV + half) / cell));
            boolean visible = false;
            for (int r = r0; r <= r1 && !visible; r++) {
                // the face's extent along this row of samples, over the band of half a cell either side
                double y = lowV + r*cell;
                if (!span(view, i, y - half, y + half, range)) continue;
                int from = Math.max(c0, (int) Math.ceil((range[0] - half - lowU) / cell));
                int to = Math.min(c1, (int) Math.floor((range[1] + half - lowU) / cell));
                for (int c = from; c <= to; c++) {
                    long bit = (long) r * cols + c;
                    if ((covered[(int) (bit >>> 6)] & (1L << bit)) == 0) { visible = true; break; }
                }
            }
            if (!visible) continue;
            keep[i] = true; kept++;
            if (!e.occluder[view.face[i]]) continue;
            for (int r = r0; r <= r1; r++) {
                double y = lowV + r*cell;
                if (!span(view, i, y, y, range)) continue;
                int from = Math.max(c0, (int) Math.ceil((range[0] - slack - lowU) / cell));
                int to = Math.min(c1, (int) Math.floor((range[1] + slack - lowU) / cell));
                for (int c = from; c <= to; c++) {
                    long bit = (long) r * cols + c;
                    covered[(int) (bit >>> 6)] |= 1L << bit;
                }
            }
        }
        if (kept == view.count) return;
        int j = 0;
        for (int i = 0; i < view.count; i++) if (keep[i]) {
            if (i != j) {
                view.face[j] = view.face[i];
                System.arraycopy(view.u, 4*i, view.u, 4*j, 4);
                System.arraycopy(view.v, 4*i, view.v, 4*j, 4);
                view.minU[j] = view.minU[i]; view.maxU[j] = view.maxU[i];
                view.minV[j] = view.minV[i]; view.maxV[j] = view.maxV[i];
            }
            j++;
        }
        view.count = j;
    }

    /** The face has area on screen; an edge-on face neither hides anything nor is hidden. */
    private static boolean flat(View view, int i) {
        double area = 0;
        for (int k = 0; k < 4; k++) {
            int l = (k + 1) & 3;
            area += (double) view.u[4*i+k]*view.v[4*i+l] - (double) view.u[4*i+l]*view.v[4*i+k];
        }
        return Math.abs(area) >= 1e-6;
    }

    /**
     * The u range the (convex) face covers between rows v = y0 and v = y1, into {@code out}; false when it misses
     * the band. The extremes lie at corners inside the band or where edges cross its two lines.
     */
    private static boolean span(View view, int i, double y0, double y1, double[] out) {
        double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY;
        for (int k = 0; k < 4; k++) {
            double ax = view.u[4*i+k], ay = view.v[4*i+k];
            if (ay >= y0 && ay <= y1) { low = Math.min(low, ax); high = Math.max(high, ax); }
            int l = (k + 1) & 3;
            double bx = view.u[4*i+l], by = view.v[4*i+l];
            if (ay == by) continue;
            for (int side = 0; side < 2; side++) {
                double y = side == 0 ? y0 : y1;
                if (y < Math.min(ay, by) || y > Math.max(ay, by)) continue;
                double x = ax + (bx - ax) * (y - ay) / (by - ay);
                low = Math.min(low, x); high = Math.max(high, x);
            }
        }
        if (low > high) return false;
        out[0] = low; out[1] = high;
        return true;
    }

}
