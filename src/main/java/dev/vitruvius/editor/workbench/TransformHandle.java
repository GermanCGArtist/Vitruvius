package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.view.Ui;
import dev.vitruvius.editor.workbench.AssemblyGraph.Node;
import dev.vitruvius.editor.workbench.AssemblyGraph.Op;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.flag.ImGuiMouseCursor;
import java.util.Locale;

/**
 * Houdini's transform handle for the selected Transform node, drawn in the workbench viewport. Dragging it edits the
 * node's parameters, one undo step per drag, in whole blocks and quarter turns:
 * <ul>
 * <li>Move (T): an arrow moves along its world axis, a square in its plane, the centre in the screen plane.</li>
 * <li>Rotate (R): a ring turns about its world axis in quarter turns.</li>
 * <li>Scale (E): a cube grows or shrinks along the node's own (turned) axis, the centre scales evenly.</li>
 * <li>Pivot (Insert): moves the pivot (where the handle sits, what scaling and turning go about) and leaves the
 *     result where it is.</li>
 * </ul>
 * A part whose parameter is wired or referenced is drawn grey and does not take the mouse.
 */
final class TransformHandle {
    enum Mode {
        MOVE("Move", "handle.move"), ROTATE("Rotate", "handle.rotate"), SCALE("Scale", "handle.scale"), PIVOT("Pivot", "handle.pivot");
        final String label, key;
        Mode(String label, String key) { this.label = label; this.key = key; }
    }

    /** The window's numeric edit: the first change of a drag records the graph for undo. */
    interface Host {
        void change(Runnable change);
        void endDrag();
    }

    Mode mode = Mode.MOVE;
    boolean visible = true;

    private static final int[] AXIS_COLORS = {0xE05561, 0x8BC34A, 0x4F8FE0};
    private static final int HOT = 0xFFD54F, GREY = 0x8A8F98, CENTER = 0xE8EAF0;
    private static final Vec3i[] AXES = {new Vec3i(1,0,0), new Vec3i(0,1,0), new Vec3i(0,0,1)};
    // parts: the centre, an arrow or cube per axis, a plane square per normal axis, a ring per axis
    private static final int NONE = -1, CENTRE = 0, AXIS = 1, PLANE = 4, RING = 7;
    private static final int RING_SAMPLES = 64;

    private final SolidView view;
    private int dragPart = NONE, hoverPart = NONE;
    private Node dragNode;
    private Mode dragMode;
    private float startX, startY;
    private TransformMath.Xform base;
    private Vec3iD baseOffset;
    private double[][] perBlock = new double[3][];
    private double startPixels;
    private float tangentX, tangentY;
    private String applied = "";
    private String status;

    /** The offset as typed (it may hold fractions); the handle adds whole blocks to it. */
    private record Vec3iD(double x, double y, double z) {}

    TransformHandle(SolidView view) { this.view = view; }

    /** What the drag does, for the viewport's status line; null when no drag runs. */
    String status() { return dragPart == NONE ? null : status; }
    boolean dragging() { return dragPart != NONE; }

    /** Ends a running drag (the node went away, another was selected or the mode changed). */
    void cancel(Host host) {
        if (dragPart != NONE) host.endDrag();
        dragPart = NONE;
        dragNode = null;
    }

    private static boolean free(Node n, String key) { return !n.inputs.containsKey(key) && !n.refs.containsKey(key); }
    private static boolean rotationFree(Node n) { return free(n,"turnsX") && free(n,"turns") && free(n,"turnsZ"); }

    static TransformMath.Xform xform(Node n) {
        return new TransformMath.Xform(n.vector.toVec3i(), new GridRotation(n.turnsX, n.turns, n.turnsZ),
                GraphEvaluator.scaleFactors(n.scale == null ? Vec3d.ONE : n.scale), (n.pivot == null ? Vec3d.ZERO : n.pivot).toVec3i());
    }

    /** Whether the current mode can change anything on {@code n}, and which part. */
    private boolean enabled(Node n, Mode m, int part) {
        return switch (m) {
            case MOVE -> free(n,"offset");
            case ROTATE -> rotationFree(n) && part >= RING;
            case SCALE -> free(n,"scale") && (part == CENTRE || part >= AXIS && part < PLANE);
            case PIVOT -> free(n,"offset") && free(n,"pivot");
        };
    }

    /** Draws the handle for {@code n} (when it is a Transform) and runs its drag; called inside the viewport's draw. */
    void draw(Node n, ImDrawList dl, boolean hovered, float mx, float my, Host host) {
        if (dragPart != NONE && (dragNode != n || dragMode != mode)) cancel(host);
        hoverPart = NONE;
        if (n == null || n.op != Op.TRANSFORM || !visible) return;
        TransformMath.Xform t = xform(n);
        Vec3i h = t.handle();
        double cx = h.x()+.5, cy = h.y()+.5, cz = h.z()+.5;
        float sx = view.screenX(cx,cy,cz), sy = view.screenY(cx,cy,cz);
        double pixels = view.pixelsAt(cx,cy,cz);
        if (Float.isNaN(sx) || Float.isNaN(sy) || pixels <= 0) return;
        float s = Ui.s();
        float length = 85*s;
        double world = length/pixels;
        // the handle's axes: world axes, but the node's own turned axes for scale (scale comes before the turn)
        Vec3i[] dirs = new Vec3i[3];
        for (int i=0;i<3;i++) dirs[i] = mode == Mode.SCALE ? t.rotation().apply(AXES[i]) : AXES[i];
        float[] tipX = new float[3], tipY = new float[3];
        for (int i=0;i<3;i++) {
            tipX[i] = view.screenX(cx+dirs[i].x()*world, cy+dirs[i].y()*world, cz+dirs[i].z()*world);
            tipY[i] = view.screenY(cx+dirs[i].x()*world, cy+dirs[i].y()*world, cz+dirs[i].z()*world);
        }
        // rings: samples in the plane of the two other axes, in right-handed order (increasing angle = positive turn)
        float[][] ringX = new float[3][], ringY = new float[3][];
        if (mode == Mode.ROTATE) for (int a=0;a<3;a++) {
            Vec3i u = AXES[(a+1)%3], v = AXES[(a+2)%3];
            ringX[a] = new float[RING_SAMPLES]; ringY[a] = new float[RING_SAMPLES];
            for (int k=0;k<RING_SAMPLES;k++) {
                double th = 2*Math.PI*k/RING_SAMPLES, c = Math.cos(th)*world, si = Math.sin(th)*world;
                double px = cx+u.x()*c+v.x()*si, py = cy+u.y()*c+v.y()*si, pz = cz+u.z()*c+v.z()*si;
                ringX[a][k] = view.screenX(px,py,pz); ringY[a][k] = view.screenY(px,py,pz);
            }
        }

        int ringHitSample = -1;
        if (dragPart == NONE && hovered) {
            float best = 7*s;
            if (mode != Mode.ROTATE && Math.hypot(mx-sx,my-sy) <= 9*s) { hoverPart = CENTRE; best = 0; }
            if (hoverPart == NONE && (mode == Mode.MOVE || mode == Mode.PIVOT)) {
                for (int a=0;a<3 && hoverPart == NONE;a++) {
                    float[] qx = new float[4], qy = new float[4];
                    if (planeQuad(cx,cy,cz,world,a,qx,qy) && inside(qx,qy,mx,my)) hoverPart = PLANE+a;
                }
            }
            if (hoverPart == NONE && mode != Mode.ROTATE) for (int i=0;i<3;i++) {
                if (Float.isNaN(tipX[i])) continue;
                float d = segmentDistance(mx,my,sx,sy,tipX[i],tipY[i]);
                float tip = (float)Math.hypot(mx-tipX[i],my-tipY[i]);
                if (tip <= 8*s) d = 0;
                if (d < best && Math.hypot(mx-sx,my-sy) > 9*s) { best = d; hoverPart = AXIS+i; }
            }
            if (mode == Mode.ROTATE) for (int a=0;a<3;a++) for (int k=0;k<RING_SAMPLES;k++) {
                int k2 = (k+1)%RING_SAMPLES;
                if (Float.isNaN(ringX[a][k]) || Float.isNaN(ringX[a][k2])) continue;
                float d = segmentDistance(mx,my,ringX[a][k],ringY[a][k],ringX[a][k2],ringY[a][k2]);
                if (d < best) { best = d; hoverPart = RING+a; ringHitSample = k; }
            }
            if (hoverPart != NONE && !enabled(n,mode,hoverPart)) hoverPart = NONE;
            if (hoverPart != NONE) ImGui.setMouseCursor(ImGuiMouseCursor.Hand);
        }

        if (hoverPart != NONE && ImGui.isMouseClicked(0)) {
            dragPart = hoverPart; dragNode = n; dragMode = mode;
            startX = mx; startY = my;
            base = t;
            baseOffset = new Vec3iD(n.vector.x(), n.vector.y(), n.vector.z());
            startPixels = pixels;
            applied = "";
            status = mode.label;
            for (int i=0;i<3;i++) perBlock[i] = Float.isNaN(tipX[i]) ? new double[]{0,0}
                    : new double[]{(tipX[i]-sx)/world, (tipY[i]-sy)/world};
            if (dragPart >= RING) tangent(dragPart-RING, ringHitSample, cx, cy, cz, world, ringX, ringY);
        }
        if (dragPart != NONE) {
            if (ImGui.isMouseDown(0)) drag(n, mx-startX, my-startY, host, s, length);
            else cancel(host);
        }
        paint(dl, n, sx, sy, tipX, tipY, ringX, ringY, cx, cy, cz, world, s);
    }

    /** The screen direction a ring turns its grabbed point when the turn is positive. */
    private void tangent(int axis, int sample, double cx, double cy, double cz, double world, float[][] rx, float[][] ry) {
        int k = Math.max(sample, 0), prev = Math.floorMod(k-1, RING_SAMPLES), next = (k+1) % RING_SAMPLES;
        float dx = rx[axis][next]-rx[axis][prev], dy = ry[axis][next]-ry[axis][prev];
        double len = Math.hypot(dx, dy);
        if (len < 1e-3) { tangentX = 1; tangentY = 0; return; }
        tangentX = (float)(dx/len); tangentY = (float)(dy/len);
    }

    private void drag(Node n, float dx, float dy, Host host, float s, float length) {
        switch (dragMode) {
            case MOVE, PIVOT -> {
                Vec3i delta = moveDelta(dx, dy);
                String key = delta.toString();
                status = dragMode == Mode.MOVE ? "Move  " + signed(delta) : "Pivot  " + signed(delta) + "   (the result stays put)";
                if (key.equals(applied)) return;
                applied = key;
                if (dragMode == Mode.MOVE) {
                    host.change(() -> n.vector = new Vec3d(baseOffset.x()+delta.x(), baseOffset.y()+delta.y(), baseOffset.z()+delta.z()));
                } else {
                    TransformMath.Xform moved = TransformMath.movePivot(base, delta);
                    Vec3i shift = moved.offset().sub(base.offset());
                    host.change(() -> {
                        n.pivot = Vec3d.of(moved.pivot());
                        n.vector = new Vec3d(baseOffset.x()+shift.x(), baseOffset.y()+shift.y(), baseOffset.z()+shift.z());
                    });
                }
            }
            case ROTATE -> {
                int axis = dragPart-RING;
                int turns = (int)Math.round((dx*tangentX+dy*tangentY)/(55*s));
                GridRotation r = base.rotation().thenTurn(axis, turns);
                status = String.format(Locale.ROOT, "Rotate %s %+d°   now X %d° Y %d° Z %d°", "XYZ".charAt(axis), turns*90, r.x()*90, r.y()*90, r.z()*90);
                String key = r.toString();
                if (key.equals(applied)) return;
                applied = key;
                host.change(() -> { n.turnsX = r.x(); n.turns = r.y(); n.turnsZ = r.z(); });
            }
            case SCALE -> {
                Vec3i b = base.scale();
                Vec3i next;
                if (dragPart == CENTRE) {
                    double f = (length + (dx - dy)*.7)/length;
                    next = new Vec3i(factor(b.x(),f), factor(b.y(),f), factor(b.z(),f));
                } else {
                    int axis = dragPart-AXIS;
                    double[] a = perBlock[axis];
                    double len = Math.hypot(a[0], a[1]);
                    double along = len < 1e-6 ? 0 : (dx*a[0]+dy*a[1])/len;
                    int value = factor(b.get(axis), (length+along)/length);
                    next = b.with(axis, value);
                }
                status = "Scale  " + next.x() + " x " + next.y() + " x " + next.z();
                String key = next.toString();
                if (key.equals(applied)) return;
                applied = key;
                host.change(() -> n.scale = Vec3d.of(next));
            }
        }
    }

    private static int factor(int base, double f) {
        return (int)Math.clamp(Math.round(base*Math.max(f, 0)), 1, GraphEvaluator.MAX_SCALE);
    }

    /** Whole blocks the drag so far moves the handle: along one axis, in one plane, or in the screen plane. */
    private Vec3i moveDelta(float dx, float dy) {
        if (dragPart >= AXIS && dragPart < PLANE) {
            double[] a = perBlock[dragPart-AXIS];
            double aa = a[0]*a[0]+a[1]*a[1];
            if (aa < 1e-6) return Vec3i.ZERO;
            int k = (int)Math.round((dx*a[0]+dy*a[1])/aa);
            return times(AXES[dragPart-AXIS],k);
        }
        if (dragPart >= PLANE) {
            int normal = dragPart-PLANE, i = (normal+1)%3, j = (normal+2)%3;
            double[] a = perBlock[i], b = perBlock[j];
            double det = a[0]*b[1]-a[1]*b[0];
            if (Math.abs(det) < 1e-3) return Vec3i.ZERO;
            int u = (int)Math.round((dx*b[1]-dy*b[0])/det), v = (int)Math.round((a[0]*dy-a[1]*dx)/det);
            return times(AXES[i],u).add(times(AXES[j],v));
        }
        double[] right = view.screenRight(), up = view.screenUp();
        double p = Math.max(startPixels, 1e-6);
        return new Vec3i((int)Math.round((dx*right[0]-dy*up[0])/p), (int)Math.round((dx*right[1]-dy*up[1])/p),
                (int)Math.round((dx*right[2]-dy*up[2])/p));
    }

    private static Vec3i times(Vec3i v, int k) { return new Vec3i(v.x()*k, v.y()*k, v.z()*k); }

    private static String signed(Vec3i d) {
        return String.format(Locale.ROOT, "%+d, %+d, %+d", d.x(), d.y(), d.z());
    }

    /** The square of the plane through the handle whose normal is {@code normal}, on screen. */
    private boolean planeQuad(double cx, double cy, double cz, double world, int normal, float[] qx, float[] qy) {
        Vec3i u = AXES[(normal+1)%3], v = AXES[(normal+2)%3];
        double[][] uv = {{.22,.22},{.42,.22},{.42,.42},{.22,.42}};
        for (int k=0;k<4;k++) {
            double a = uv[k][0]*world, b = uv[k][1]*world;
            double px = cx+u.x()*a+v.x()*b, py = cy+u.y()*a+v.y()*b, pz = cz+u.z()*a+v.z()*b;
            qx[k] = view.screenX(px,py,pz); qy[k] = view.screenY(px,py,pz);
            if (Float.isNaN(qx[k])) return false;
        }
        return true;
    }

    private int color(Node n, int part, int rgb) {
        if (!enabled(n, mode, part)) return Ui.c(GREY, .4f);
        if (part == dragPart || dragPart == NONE && part == hoverPart) return Ui.c(HOT);
        return Ui.c(rgb, .95f);
    }

    private void paint(ImDrawList dl, Node n, float sx, float sy, float[] tipX, float[] tipY, float[][] ringX, float[][] ringY,
                       double cx, double cy, double cz, double world, float s) {
        int shadow = Ui.c(0x0B0E14, .55f);
        if (mode == Mode.ROTATE) {
            for (int a=0;a<3;a++) {
                int col = color(n, RING+a, AXIS_COLORS[a]);
                Vec3i u = AXES[(a+1)%3], v = AXES[(a+2)%3];
                for (int k=0;k<RING_SAMPLES;k++) {
                    int k2 = (k+1)%RING_SAMPLES;
                    if (Float.isNaN(ringX[a][k]) || Float.isNaN(ringX[a][k2])) continue;
                    double th = 2*Math.PI*(k+.5)/RING_SAMPLES;
                    double ox = u.x()*Math.cos(th)+v.x()*Math.sin(th), oy = u.y()*Math.cos(th)+v.y()*Math.sin(th),
                            oz = u.z()*Math.cos(th)+v.z()*Math.sin(th);
                    boolean front = view.towardViewer(cx,cy,cz,ox,oy,oz) >= 0;   // the far half of a ring is dimmed
                    int c = front ? col : (col & 0x00FFFFFF) | (0x55 << 24);
                    dl.addLine(ringX[a][k],ringY[a][k],ringX[a][k2],ringY[a][k2],c,(front?2.6f:1.6f)*s);
                }
            }
            dl.addCircleFilled(sx,sy,3.5f*s,Ui.c(CENTER));
            return;
        }
        if (mode == Mode.MOVE || mode == Mode.PIVOT) for (int a=0;a<3;a++) {
            float[] qx = new float[4], qy = new float[4];
            if (!planeQuad(cx,cy,cz,world,a,qx,qy)) continue;
            int col = color(n, PLANE+a, AXIS_COLORS[a]);
            dl.addQuadFilled(qx[0],qy[0],qx[1],qy[1],qx[2],qy[2],qx[3],qy[3],(col & 0x00FFFFFF) | (0x50 << 24));
            dl.addQuad(qx[0],qy[0],qx[1],qy[1],qx[2],qy[2],qx[3],qy[3],col,1.2f*s);
        }
        for (int i=0;i<3;i++) {
            if (Float.isNaN(tipX[i])) continue;
            int col = color(n, AXIS+i, AXIS_COLORS[i]);
            float dx = tipX[i]-sx, dy = tipY[i]-sy;
            float len = (float)Math.hypot(dx,dy);
            if (len < 2) continue;                                              // the axis points at the viewer
            float ux = dx/len, uy = dy/len;
            dl.addLine(sx,sy,tipX[i],tipY[i],shadow,4.5f*s);
            dl.addLine(sx,sy,tipX[i],tipY[i],col,2.4f*s);
            if (mode == Mode.SCALE) {
                float r = 5*s;
                dl.addRectFilled(tipX[i]-r,tipY[i]-r,tipX[i]+r,tipY[i]+r,col);
            } else {
                float w = 6*s, l = 14*s;
                dl.addTriangleFilled(tipX[i]+ux*l,tipY[i]+uy*l,tipX[i]-uy*w,tipY[i]+ux*w,tipX[i]+uy*w,tipY[i]-ux*w,col);
            }
        }
        int centre = color(n, CENTRE, CENTER);
        if (mode == Mode.PIVOT) {
            dl.addCircle(sx,sy,8*s,shadow,20,4f*s);
            dl.addCircle(sx,sy,8*s,centre,20,2.2f*s);
            dl.addLine(sx-12*s,sy,sx+12*s,sy,centre,1.5f*s);
            dl.addLine(sx,sy-12*s,sx,sy+12*s,centre,1.5f*s);
        } else if (mode == Mode.SCALE) {
            float r = 6.5f*s;
            dl.addRectFilled(sx-r,sy-r,sx+r,sy+r,centre);
            dl.addRect(sx-r,sy-r,sx+r,sy+r,shadow);
        } else {
            dl.addCircleFilled(sx,sy,6.5f*s,centre);
            dl.addCircle(sx,sy,6.5f*s,shadow,16,1.5f*s);
        }
    }

    private static float segmentDistance(float px, float py, float ax, float ay, float bx, float by) {
        float dx = bx-ax, dy = by-ay;
        float ll = dx*dx+dy*dy;
        float t = ll < 1e-6f ? 0 : Math.clamp(((px-ax)*dx+(py-ay)*dy)/ll, 0f, 1f);
        return (float)Math.hypot(px-(ax+t*dx), py-(ay+t*dy));
    }

    /** Whether a point is inside a convex quad, whichever way round it winds. */
    private static boolean inside(float[] x, float[] y, float px, float py) {
        int sign = 0;
        for (int i=0;i<4;i++) {
            int j = (i+1)%4;
            float cross = (x[j]-x[i])*(py-y[i])-(y[j]-y[i])*(px-x[i]);
            int sg = cross > 0 ? 1 : cross < 0 ? -1 : 0;
            if (sg == 0) continue;
            if (sign == 0) sign = sg;
            else if (sg != sign) return false;
        }
        return true;
    }
}
