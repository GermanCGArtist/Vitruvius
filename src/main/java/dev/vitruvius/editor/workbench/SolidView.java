package dev.vitruvius.editor.workbench;

import dev.liskov.ui.theme.MubTheme;
import dev.vitruvius.ThumbnailCompat;
import dev.vitruvius.editor.core.*;
import dev.vitruvius.editor.view.BlockIcons;
import dev.vitruvius.editor.view.Ui;
import dev.vitruvius.shape.gui.ThumbnailMesh;
import imgui.*;
import dev.liskov.ui.host.LiskovUiHost;
import org.lwjgl.glfw.GLFW;
import java.util.*;

/**
 * Isolated model viewport, orthographic by default. The same projected polygons drive drawing and face picking.
 *
 * <p>Holding the right mouse button flies, as in the scene editor: the mouse turns the view around the eye, W A S D
 * move, Q E go down and up, Shift is faster and the wheel sets the speed. Flying switches to a perspective view;
 * Numpad 5 (or the Perspective box) goes back. Both views share one camera: in perspective the eye sits
 * {@code focal / pixels} in front of the orbit centre, so orbit, pan, zoom and framing work the same in either.
 */
final class SolidView {
    record Hit(Vec3i block, Vec3i normal) {}
    /** Draws guides, handles, spline points and findings over the model, with this view's camera. */
    interface Overlay {
        void draw(ImDrawList dl, Hit hit, boolean hovered);
        /** True for a curve the overlay draws itself. */
        boolean draws(Curve curve);
    }
    Overlay overlay;
    /** The model shown is the last one that worked, not the current graph: it is dimmed. */
    boolean stale;
    /** A short right click, without flying: a context menu. True for one frame. */
    boolean rightClick;

    // ------------------------------------------------------------------ the camera, for the overlay (whole coordinates are block centres)

    float sx(Vec3d p) { return px(p.x()+.5,p.y()+.5,p.z()+.5); }
    float sy(Vec3d p) { return py(p.x()+.5,p.y()+.5,p.z()+.5); }
    void stroke(ImDrawList dl,Vec3d a,Vec3d b,int color,float thickness) { line(dl,a.x()+.5,a.y()+.5,a.z()+.5,b.x()+.5,b.y()+.5,b.z()+.5,color,thickness); }
    /** The way the camera looks. */
    Vec3d forward() { return new Vec3d(-sy*cp,-sp,-cy*cp); }
    HandleMath.Ray ray(float mx,float my) {
        Vec3d right=new Vec3d(cy,0,-sy), up=new Vec3d(-sy*sp,cp,-cy*sp), half=new Vec3d(.5,.5,.5);
        if (perspective) return new HandleMath.Ray(new Vec3d(eyeX,eyeY,eyeZ).sub(half),forward().scale(focal).add(right.scale(mx-midX)).add(up.scale(midY-my)).normalize());
        Vec3d at=new Vec3d(centerX,centerY,centerZ).add(right.scale((mx-midX)/scale)).add(up.scale((midY-my)/scale));
        return new HandleMath.Ray(at.sub(forward().scale(4096)).sub(half),forward());
    }
    /** Blocks per pixel at a point. */
    double unit(Vec3d p) { return perspective ? Math.max(FaceSet.NEAR,camZ(p.x()+.5,p.y()+.5,p.z()+.5))/focal : 1/Math.max(scale,1e-6); }
    /** Whether no block stands between a point and the viewer; the block that holds the point does not count. */
    boolean sees(Vec3d p) {
        if (previous==null || bounds==null || previous.blocks.isEmpty()) return true;
        double[] at={p.x()+.5,p.y()+.5,p.z()+.5};
        Vec3d to=perspective ? new Vec3d(eyeX-at[0],eyeY-at[1],eyeZ-at[2]) : forward().scale(-1);
        double reach=perspective ? to.length() : Double.MAX_VALUE;
        to=to.normalize();
        int[] cell=new int[3], step=new int[3];
        double[] next=new double[3], each=new double[3];
        for (int i=0;i<3;i++) {
            double d=to.get(i);
            cell[i]=(int)Math.floor(at[i]);
            step[i]=d>0?1:-1;
            each[i]=Math.abs(d)<1e-9?Double.MAX_VALUE:1/Math.abs(d);
            next[i]=Math.abs(d)<1e-9?Double.MAX_VALUE:(d>0?cell[i]+1-at[i]:at[i]-cell[i])*each[i];
        }
        for (int n=0;n<512;n++) {
            int i=next[0]<next[1]?next[0]<next[2]?0:2:next[1]<next[2]?1:2;
            if (next[i]>reach) return true;
            cell[i]+=step[i]; next[i]+=each[i];
            if (step[i]>0 ? cell[i]>=bounds.maxExclusive().get(i) : cell[i]<bounds.min().get(i)) return true;
            if (previous.blocks.containsKey(new Vec3i(cell[0],cell[1],cell[2]))) return false;
        }
        return true;
    }
    /** Centres the view on a point, close enough to see it. */
    void focus(Vec3d p) { centerX=p.x()+.5; centerY=p.y()+.5; centerZ=p.z()+.5; pixels=Math.max(pixels,18); projectionDirty=true; }
    float left() { return midX-lastW/2; }
    float top() { return midY-lastH/2; }
    float width() { return lastW; }
    float height() { return lastH; }

    private final Map<String,ThumbnailMesh.Block> models = new HashMap<>();
    private double yaw=.65, pitch=.48, cy,sy,cp,sp,scale,ox,oy;
    private GraphEvaluator.Geometry previous;
    private Box bounds;
    private boolean projectionDirty = true;
    private long texture;
    /** The geometry's faces (rebuilt with the geometry), and the ones this camera angle shows (rebuilt when it turns). */
    private FaceSet.Exposed exposed;
    private String lastSliceKey = "";
    private FaceSet.View faces;
    /** The faces the perspective eye sees, and the eye they were built for. */
    private FaceSet.Perspective eyeView;
    private String builtEye = "";
    /** Occlusion sample spacing in blocks, at most a pixel; 0 (no culling) while the camera is being turned. */
    private double cullCell, builtCell;
    /** Per distinct quad of {@link #exposed}: atlas uv (null when flat) and draw colour. */
    private float[][] quadUv = new float[0][];
    private int[] quadColor = new int[0];
    /** Signs with text extracted when {@link #previous} changes, drawn over the block faces in 3D. */
    private List<SignTextData.Label> signLabels = List.of();
    private static final Vec3i[] NORMALS = {new Vec3i(0,-1,0),new Vec3i(0,1,0),new Vec3i(0,0,-1),
            new Vec3i(0,0,1),new Vec3i(-1,0,0),new Vec3i(1,0,0)};
    private double u(double x,double z) { return x*cy-z*sy; }
    private double v(double x,double y,double z) { return y*cp-(x*sy+z*cy)*sp; }
    private double depth(double x,double y,double z) { return (x*sy+z*cy)*cp+y*sp; }
    /** Screen position of a point; NaN in perspective when it lies behind the near plane. */
    private float px(double x,double y,double z) {
        if (!perspective) return (float)(ox+scale*u(x,z));
        double zc=camZ(x,y,z);
        return zc<FaceSet.NEAR ? Float.NaN : (float)(midX+focal*camX(x,z)/zc);
    }
    private float py(double x,double y,double z) {
        if (!perspective) return (float)(oy-scale*v(x,y,z));
        double zc=camZ(x,y,z);
        return zc<FaceSet.NEAR ? Float.NaN : (float)(midY-focal*camY(x,y,z)/zc);
    }
    // perspective camera space: right, up and forward distance from the eye
    private double camX(double x,double z) { return u(x-eyeX,z-eyeZ); }
    private double camY(double x,double y,double z) { return v(x-eyeX,y-eyeY,z-eyeZ); }
    private double camZ(double x,double y,double z) { return -depth(x-eyeX,y-eyeY,z-eyeZ); }
    /** A line, cut at the near plane in perspective. */
    private void line(ImDrawList dl,double ax,double ay,double az,double bx,double by,double bz,int color,float thickness) {
        if (perspective) {
            double za=camZ(ax,ay,az), zb=camZ(bx,by,bz);
            if (za<FaceSet.NEAR && zb<FaceSet.NEAR) return;
            if (za<FaceSet.NEAR || zb<FaceSet.NEAR) {
                double t=(FaceSet.NEAR-za)/(zb-za);
                double cx=ax+(bx-ax)*t, cy2=ay+(by-ay)*t, cz=az+(bz-az)*t;
                if (za<FaceSet.NEAR) { ax=cx; ay=cy2; az=cz; } else { bx=cx; by=cy2; bz=cz; }
            }
        }
        dl.addLine(px(ax,ay,az),py(ax,ay,az),px(bx,by,bz),py(bx,by,bz),color,thickness);
    }

    private void rebuild(GraphEvaluator.Geometry g) {
        QaOverlayState qa = QaOverlayState.shared();
        String sliceKey = qa.sliceEnabled() ? qa.sliceAxis() + ":" + qa.sliceAt() : "";
        if (previous != g || exposed == null || !sliceKey.equals(lastSliceKey)) {
            lastSliceKey = sliceKey;
            Map<Vec3i, GraphEvaluator.Cell> blocks = g.blocks;
            if (qa.sliceEnabled()) {
                blocks = new HashMap<>(g.blocks.size());
                for (var entry : g.blocks.entrySet()) {
                    Vec3i p = entry.getKey();
                    if (qa.passesSlice(p.x(), p.y(), p.z())) blocks.put(p, entry.getValue());
                }
            }
            exposed = FaceSet.exposed(blocks,GraphEvaluator.Cell::state,s->models.computeIfAbsent(s,ThumbnailCompat::resolveBlock));
            int n = exposed.quads.size();
            quadUv = new float[n][];
            quadColor = new int[n];
            for (int i=0;i<n;i++) {
                var quad = exposed.quads.get(i);
                float[] uv = texture == 0 ? null : quad.uv();
                int rgb = uv == null ? quad.flatColor() : quad.tint();
                float shade = quad.shade()/255;
                quadUv[i] = uv;
                quadColor[i] = ImGui.getColorU32(((rgb>>16)&255)*shade,((rgb>>8)&255)*shade,(rgb&255)*shade,1f);
            }
            List<SignTextData.Label> labels = new ArrayList<>();
            for (var entry : g.blocks.entrySet()) {
                var cell = entry.getValue();
                if (cell.blockEntity() == null) continue;
                var label = SignTextData.extract(entry.getKey(), cell.state(), cell.blockEntity());
                if (label != null) labels.add(label);
            }
            signLabels = labels.isEmpty() ? List.of() : labels;
        }
        if (perspective) {
            eyeView = FaceSet.perspective(exposed,new FaceSet.Eye(eyeX,eyeY,eyeZ,yaw,pitch,tanX,tanY),eyeView);
            builtEye = eyeKey();
        } else {
            faces = FaceSet.view(exposed,new FaceSet.Camera(yaw,pitch),cullCell);
            builtCell = cullCell;
        }
        previous = g;
        projectionDirty = false;
    }
    /** The face's normal: its culling direction, or for a never-culled quad the axis its winding faces. */
    private Vec3i normal(int face) {
        int d = exposed.dir[face];
        if (d < 6) return NORMALS[d];
        float[] p = exposed.quads.get(exposed.quad[face]).pos();
        double ax=p[3]-p[0], ay=p[4]-p[1], az=p[5]-p[2];
        double bx=p[6]-p[0], by=p[7]-p[1], bz=p[8]-p[2];
        double nx=ay*bz-az*by, ny=az*bx-ax*bz,nz=ax*by-ay*bx;
        return Math.abs(nx)>Math.max(Math.abs(ny),Math.abs(nz)) ? NORMALS[nx>0?5:4] :
                Math.abs(ny)>Math.abs(nz) ? NORMALS[ny>0?1:0] : NORMALS[nz>0?3:2];
    }
    /** True while the pointer is over the view (its keys: Home, Num . and the numpad views). */
    boolean hovered;
    /** A ground grid on y = 0 (block lines, brighter every 16 blocks like chunk borders), diagnostic markers and the corner axis gizmo. */
    boolean grid = true, axes = true, showDiagnosticMarkers = true;
    /** Symmetry overlay toggle, plane/mode, state-transform sources and cached result. */
    boolean showSymmetry;
    SymmetryCheck.Axis symmetryAxis = SymmetryCheck.Axis.X;
    GraphEvaluator.Sources symmetrySources;
    private GraphEvaluator.Geometry symmetryFor;
    private SymmetryCheck.Axis symmetryCheckedAxis;
    private SymmetryCheck.Result symmetryResult;
    /** The camera: orbit centre in blocks and pixels per block. It only changes when the player moves it or asks for a fit. */
    private double centerX, centerY, centerZ, pixels;
    /** Perspective view (Numpad 5, or a fly). The eye, focal length in pixels and half view extents as tangents. */
    boolean perspective;
    private static final double FOV = Math.toRadians(60);
    private double eyeX, eyeY, eyeZ, focal = 1, tanX = 1, tanY = Math.tan(FOV/2);
    private float midX, midY;
    /** Right mouse fly: pending until the pointer moves or a move key is held; speed is the wheel's multiplier. */
    private boolean flyPending, flying;
    private double flySpeed = 1;
    private float flyStartX, flyStartY;
    private double lastCursorX, lastCursorY;
    private static final int[] FLY_KEYS = {GLFW.GLFW_KEY_W,GLFW.GLFW_KEY_A,GLFW.GLFW_KEY_S,GLFW.GLFW_KEY_D,GLFW.GLFW_KEY_Q,GLFW.GLFW_KEY_E};
    private boolean fitPending = true;
    private float lastW, lastH;

    /** The camera as text, for the in-game self-test. */
    FaceSet.Camera captureAngle() { return new FaceSet.Camera(yaw,pitch); }
    FaceSet.Eye captureEye() { return perspective ? new FaceSet.Eye(eyeX,eyeY,eyeZ,yaw,pitch,tanX,tanY) : null; }
    double[] captureFrame() {
        return new double[]{u(centerX,centerZ),v(centerX,centerY,centerZ),lastW/scale,lastH/scale};
    }
    String state() { return String.format(java.util.Locale.ROOT,"%.3f %.3f %.3f %.3f %.3f %.3f",centerX,centerY,centerZ,pixels,yaw,pitch)+(perspective?" persp":""); }

    /** Rasterize the current camera projection for a library thumbnail. */
    byte[] capture(GraphEvaluator.Geometry geometry) throws java.io.IOException {
        if (previous != geometry || exposed == null || lastW <= 0 || lastH <= 0)
            throw new java.io.IOException("Show the asset output in the viewport before capturing");
        double ratio = 384.0 / Math.max(lastW, lastH);
        int width = Math.max(1, (int) Math.round(lastW * ratio));
        int height = Math.max(1, (int) Math.round(lastH * ratio));
        var image = new java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(new java.awt.Color(0x24272c));
            graphics.fillRect(0, 0, width, height);
            int[] x = new int[4], y = new int[4];
            int count = perspective ? eyeView.count : faces.count;
            for (int i = 0; i < count; i++) {
                int face = perspective ? eyeView.face[i] : faces.face[i];
                var position = new Vec3i(exposed.x[face], exposed.y[face], exposed.z[face]);
                var cell = geometry.blocks.get(position);
                if (cell == null) continue;
                for (int k = 0; k < 4; k++) {
                    int vertex = 4 * i + k;
                    double sx = perspective ? focal * eyeView.x[vertex] : ox - midX + scale * faces.u[vertex];
                    double sy = perspective ? -focal * eyeView.y[vertex] : oy - midY - scale * faces.v[vertex];
                    x[k] = (int) Math.round((lastW / 2 + sx) * ratio);
                    y[k] = (int) Math.round((lastH / 2 + sy) * ratio);
                }
                graphics.setColor(new java.awt.Color(PreviewImage.color(cell.state())));
                graphics.fillPolygon(x, y, 4);
            }
        } finally {
            graphics.dispose();
        }
        var png = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "PNG", png);
        return png.toByteArray();
    }

    /** True while the right mouse button flies the view: its keys are not shortcuts then. */
    boolean flying() { return flying || flyPending; }

    /** The fly controls and speed while flying, else null. */
    String flyStatus() {
        return flying ? String.format(java.util.Locale.ROOT,"Fly   %.0f blocks/s   W A S D move   Q E down / up   Shift faster   wheel speed",flyBase()*flySpeed) : null;
    }
    /** Blocks per second at speed 1: the distance to the orbit centre, so a large asset is crossed as fast as a small one. */
    private double flyBase() { return Math.clamp(focal/Math.max(pixels,1e-3),4,600); }

    /** Frames the whole preview on the next draw (Home; a new document or another flagged node). */
    void fit() { fitPending = true; }

    /** Blender's numpad views: front 1, right 3, top 7 (Ctrl for the opposite side), 9 flips, 4 6 8 2 orbit. */
    void view(String id) {
        double step = Math.PI / 12;
        switch (id) {
            case "view.front" -> { yaw = 0; pitch = 0; }
            case "view.back" -> { yaw = Math.PI; pitch = 0; }
            case "view.right" -> { yaw = Math.PI / 2; pitch = 0; }
            case "view.left" -> { yaw = -Math.PI / 2; pitch = 0; }
            case "view.top" -> pitch = Math.PI / 2;
            case "view.bottom" -> pitch = -Math.PI / 2;
            case "view.flip" -> yaw += Math.PI;
            case "view.orbit.left" -> yaw -= step;
            case "view.orbit.right" -> yaw += step;
            case "view.orbit.up" -> pitch = Math.clamp(pitch + step, -Math.PI / 2, Math.PI / 2);
            case "view.orbit.down" -> pitch = Math.clamp(pitch - step, -Math.PI / 2, Math.PI / 2);
            case "view.ortho" -> perspective = !perspective;
            default -> { return; }
        }
        projectionDirty = true;
    }

    /** A key for the eye a perspective face list was built for: rebuilt only when the eye or the view moves. */
    private String eyeKey() {
        return eyeX+" "+eyeY+" "+eyeZ+" "+yaw+" "+pitch+" "+tanX+" "+tanY;
    }

    /**
     * Right mouse fly, as in the scene editor: a press arms it, moving the pointer or holding a move key starts it.
     * The pointer is captured by Liskov's UI host (hidden, relative motion), so turning never runs into the screen
     * edge. The view turns around the eye: the centre moves so the eye stays put.
     * Minecraft 26.3 runs on SDL, not GLFW: never call GLFW functions here (only its int constants are safe).
     */
    private void fly(boolean down, boolean pressed) {
        if (pressed) {
            flyPending = true;
            flyStartX = ImGui.getMousePosX(); flyStartY = ImGui.getMousePosY();
        }
        // while captured ImGui sees no mouse, so the host's own button state says when the right button is let go
        if (flying) down = LiskovUiHost.isMouseDown(GLFW.GLFW_MOUSE_BUTTON_RIGHT);
        if (!down) {
            rightClick = flyPending;
            stopFly();
            return;
        }
        if (flyPending && (Math.hypot(ImGui.getMousePosX()-flyStartX, ImGui.getMousePosY()-flyStartY) >= 4 || moveKeyDown())) {
            flyPending = false;
            flying = true;
            perspective = true;                                              // flying needs depth
            LiskovUiHost.captureCursor(true);
            lastCursorX = LiskovUiHost.cursorX(); lastCursorY = LiskovUiHost.cursorY();
        }
        if (!flying) return;
        double mx = LiskovUiHost.cursorX(), my = LiskovUiHost.cursorY();
        double dx = mx-lastCursorX, dy = my-lastCursorY;
        lastCursorX = mx; lastCursorY = my;
        double dist = focal/Math.max(pixels,1e-3);
        double ex = centerX+sy*cp*dist, ey = centerY+sp*dist, ez = centerZ+cy*cp*dist;
        if (dx != 0 || dy != 0) {
            yaw -= dx*.0045;
            pitch = Math.clamp(pitch+dy*.0045, -Math.PI/2*.999, Math.PI/2*.999);
            cy=Math.cos(yaw); sy=Math.sin(yaw); cp=Math.cos(pitch); sp=Math.sin(pitch);
        }
        float dt = Math.clamp(ImGui.getIO().getDeltaTime(), 0f, .1f);
        int f = (key(GLFW.GLFW_KEY_W)?1:0)-(key(GLFW.GLFW_KEY_S)?1:0);
        int r = (key(GLFW.GLFW_KEY_D)?1:0)-(key(GLFW.GLFW_KEY_A)?1:0);
        int u = (key(GLFW.GLFW_KEY_E)?1:0)-(key(GLFW.GLFW_KEY_Q)?1:0);
        boolean fast = key(GLFW.GLFW_KEY_LEFT_SHIFT) || key(GLFW.GLFW_KEY_RIGHT_SHIFT);
        double step = flyBase()*flySpeed*(fast?3:1)*dt;
        // forward is where the view looks (-sy cp, -sp, -cy cp), right is (cy, 0, -sy); Q and E move straight down and up
        ex += (-sy*cp*f + cy*r)*step;
        ey += (-sp*f + u)*step;
        ez += (-cy*cp*f - sy*r)*step;
        centerX = ex-sy*cp*dist; centerY = ey-sp*dist; centerZ = ez-cy*cp*dist;
    }
    /** Ends a fly and gives the pointer back (also when the workbench closes mid fly). */
    void stopFly() {
        if (flying) LiskovUiHost.captureCursor(false);
        flyPending = flying = false;
    }
    /** The wheel while flying sets the fly speed. ImGui sees no wheel while the pointer is captured, so the input layer passes it here. */
    boolean flyScroll(double dy) {
        if (!flying || dy == 0) return false;
        flySpeed = Math.clamp(flySpeed*Math.pow(1.2,dy),.05,20);
        return true;
    }
    private boolean moveKeyDown() {
        for (int k : FLY_KEYS) if (key(k)) return true;
        return false;
    }
    private static boolean key(int glfwKey) { return LiskovUiHost.isKeyDown(glfwKey); }

    private void fitTo(Box b, float w, float h) {
        if (b == null || (b.size().x() <= 0 && b.size().y() <= 0 && b.size().z() <= 0)) {
            pixels = 24;
            centerX = 0; centerY = 0; centerZ = 0;
            return;
        }
        Vec3i size = b.size();
        double width = Math.abs(size.x() * cy) + Math.abs(size.z() * sy);
        double height = Math.abs(size.x() * sy * sp) + Math.abs(size.z() * cy * sp) + size.y() * cp;
        pixels = (perspective ? .65 : .83) * Math.min(w / Math.max(1, width), h / Math.max(1, height));
        centerX = b.min().x() + size.x() * .5;
        centerY = b.min().y() + size.y() * .5;
        centerZ = b.min().z() + size.z() * .5;
    }

    Hit draw(GraphEvaluator.Geometry g,GraphEvaluator.Geometry ghost,float w,float h) {
        float x=ImGui.getCursorScreenPosX(),y=ImGui.getCursorScreenPosY();
        ImGui.invisibleButton("##assembly-solid",w,h,imgui.flag.ImGuiButtonFlags.MouseButtonLeft|imgui.flag.ImGuiButtonFlags.MouseButtonRight|imgui.flag.ImGuiButtonFlags.MouseButtonMiddle);
        hovered=ImGui.isItemHovered();
        boolean active=ImGui.isItemActive();
        var io=ImGui.getIO();
        var delta=io.getMouseDelta();
        boolean shift=io.getKeyShift();
        // Blender: middle drag orbits, Shift + middle drag pans; the right button flies (as in the scene editor)
        boolean orbit=active && ImGui.isMouseDragging(2) && !shift;
        boolean pan=active && ImGui.isMouseDragging(2) && shift;
        if (orbit && (delta.x!=0 || delta.y!=0)) {
            yaw+=delta.x*.006; pitch=Math.clamp(pitch+delta.y*.006,-Math.PI/2,Math.PI/2);
            projectionDirty=true;
        }
        cy=Math.cos(yaw); sy=Math.sin(yaw); cp=Math.cos(pitch); sp=Math.sin(pitch);
        rightClick=false;
        fly(active && ImGui.isMouseDown(1), hovered && ImGui.isMouseClicked(1));
        if (pan && pixels>0) {
            // screen right is (cy,0,-sy), screen up is (-sy*sp,cp,-cy*sp): the model follows the pointer
            centerX-=(cy*delta.x+sy*sp*delta.y)/pixels;
            centerY+=cp*delta.y/pixels;
            centerZ-=(-sy*delta.x+cy*sp*delta.y)/pixels;
        }
        var dl=ImGui.getWindowDrawList();
        dl.addRectFilled(x,y,x+w,y+h,Ui.c(MubTheme.BG));
        if (g==null) return null;
        long atlas=BlockIcons.atlas();
        if (atlas!=texture) { texture=atlas; models.clear(); exposed=null; projectionDirty=true; }
        if (previous!=g) bounds=g.bounds();
        if (fitPending || pixels<=0) { fitTo(bounds,w,h); fitPending=false; }
        else if (lastW>0 && (w!=lastW || h!=lastH)) pixels=ViewScale.resize(pixels,lastW,lastH,w,h);   // a resized panel keeps the framing
        lastW=w; lastH=h;
        midX=x+w/2; midY=y+h/2;
        if (flying) {
            // the wheel sets the fly speed through flyScroll: the captured pointer gives ImGui no wheel
        } else if (hovered && io.getMouseWheel()!=0) {
            // zoom about the pointer: the point under it stays under it
            double next=ViewScale.zoom(pixels,io.getMouseWheel());
            double rx=(ImGui.getMousePosX()-midX)/pixels, uy=(midY-ImGui.getMousePosY())/pixels;
            double keep=1-pixels/next;
            centerX+=(cy*rx-sy*sp*uy)*keep;
            centerY+=cp*uy*keep;
            centerZ+=(-sy*rx-cy*sp*uy)*keep;
            pixels=next;
        }
        // Hidden faces are dropped with samples at most a pixel apart (a power of two, so zooming rarely re-culls).
        // While the camera turns the view is rebuilt every frame, so it keeps every face then and culls on release:
        // coarser samples would drop faces that still show and leave holes in the model.
        cullCell = orbit ? 0 : Math.pow(2, Math.floor(Math.log(1/Math.max(pixels,1e-3))/Math.log(2)));
        if (!perspective && cullCell != builtCell && (cullCell < builtCell || builtCell == 0 || faces == null || !faces.culled))
            projectionDirty = true;
        scale=pixels;
        ox=midX-scale*u(centerX,centerZ); oy=midY+scale*v(centerX,centerY,centerZ);
        // the perspective eye: focal / pixels in front of the centre, so the centre's plane keeps the ortho scale
        focal=h/2/Math.tan(FOV/2);
        tanY=Math.tan(FOV/2); tanX=tanY*w/Math.max(1,h);
        double dist=focal/Math.max(pixels,1e-3);
        eyeX=centerX+sy*cp*dist; eyeY=centerY+sp*dist; eyeZ=centerZ+cy*cp*dist;
        if (perspective && !eyeKey().equals(builtEye)) projectionDirty=true;
        if (previous!=g || projectionDirty || perspective && eyeView==null || !perspective && faces==null) rebuild(g);
        dl.pushClipRect(x,y,x+w,y+h,true);
        if (grid) drawGrid(dl,w,h);
        Hit hit=null;
        float[] sx=new float[4],syScreen=new float[4];
        float mx=ImGui.getMousePosX(),my=ImGui.getMousePosY();
        boolean usingAtlas = false;
        var view = faces;
        float left = x, top = y, right = x+w, bottom = y+h;
        float sc = (float) scale, fx = (float) ox, fy = (float) oy;
        int hitFace = -1;
        if (perspective) {
            var pv = eyeView;
            float fl = (float) focal;
            float[] uvs = new float[8];
            for (int i=0;i<pv.count;i++) {
                float l = midX+fl*pv.minX[i], r = midX+fl*pv.maxX[i];
                float t = midY-fl*pv.maxY[i], b = midY-fl*pv.minY[i];
                if (r < left || l > right || b < top || t > bottom) continue;
                for (int k=0;k<4;k++) {
                    sx[k] = midX+fl*pv.x[4*i+k];
                    syScreen[k] = midY-fl*pv.y[4*i+k];
                }
                int f = pv.face[i], q = exposed.quad[f];
                float[] uv = quadUv[q];
                boolean textured = uv != null;
                if (usingAtlas != textured) {
                    if (textured) dl.pushTextureID(atlas);
                    else dl.popTextureID();
                    usingAtlas = textured;
                }
                if (uv!=null) {
                    for (int k=0;k<4;k++) {
                        int a = pv.from[4*i+k], c = pv.to[4*i+k];
                        float s = pv.t[4*i+k];
                        uvs[2*k] = uv[2*a]+(uv[2*c]-uv[2*a])*s;
                        uvs[2*k+1] = uv[2*a+1]+(uv[2*c+1]-uv[2*a+1])*s;
                    }
                    perspectiveQuad(dl,atlas,pv,i,fl,Math.max(r-l,b-t),uvs,quadColor[q]);
                }
                else dl.addQuadFilled(sx[0],syScreen[0],sx[1],syScreen[1],sx[2],syScreen[2],sx[3],syScreen[3],quadColor[q]);
                if (hovered && !flying && mx>=l && mx<=r && my>=t && my<=b && inside(sx,syScreen,mx,my)) hitFace=f;
            }
        }
        else for (int i=0;i<view.count;i++) {
            float l = fx+sc*view.minU[i], r = fx+sc*view.maxU[i];
            float t = fy-sc*view.maxV[i], b = fy-sc*view.minV[i];
            if (r < left || l > right || b < top || t > bottom) continue;
            for (int k=0;k<4;k++) {
                sx[k] = fx+sc*view.u[4*i+k];
                syScreen[k] = fy-sc*view.v[4*i+k];
            }
            int f = view.face[i], q = exposed.quad[f];
            float[] uv = quadUv[q];
            boolean textured = uv != null;
            if (usingAtlas != textured) {
                if (textured) dl.pushTextureID(atlas);
                else dl.popTextureID();
                usingAtlas = textured;
            }
            if (uv!=null) dl.addImageQuad(atlas,sx[0],syScreen[0],sx[1],syScreen[1],sx[2],syScreen[2],sx[3],syScreen[3],
                    uv[0],uv[1],uv[2],uv[3],uv[4],uv[5],uv[6],uv[7],quadColor[q]);
            else dl.addQuadFilled(sx[0],syScreen[0],sx[1],syScreen[1],sx[2],syScreen[2],sx[3],syScreen[3],quadColor[q]);
            if (hovered && mx>=l && mx<=r && my>=t && my<=b && inside(sx,syScreen,mx,my)) hitFace=f;
        }
        if (hitFace>=0) hit=new Hit(new Vec3i(exposed.x[hitFace],exposed.y[hitFace],exposed.z[hitFace]),normal(hitFace));
        if (usingAtlas) dl.popTextureID();
        if (stale) dl.addRectFilled(x,y,x+w,y+h,Ui.c(MubTheme.BG,.6f));
        if (!signLabels.isEmpty() && pixels >= 8) drawSignTexts(dl, x, y, x + w, y + h);
        if (ghost!=null) drawGhost(dl,ghost);
        else { ghostProjection=null; ghostQuads=List.of(); }
        fieldHover = null;
        if (g.field != null) drawField(dl, g.field, g.fieldRelief, hovered, mx, my);
        for (var r : g.regions) {
            var box=r.box();
            for (int i=0;i<8;i++) {
                Vec3i a=corner(box,i);
                for (int bit=1;bit<=4;bit*=2) if ((i&bit)==0) {
                    Vec3i c=corner(box,i|bit);
                    line(dl,a.x(),a.y(),a.z(),c.x(),c.y(),c.z(),Ui.c(MubTheme.WARN),1f);
                }
            }
            var p=box.maxExclusive();
            float tx=px(p.x(),p.y(),p.z()), ty=py(p.x(),p.y(),p.z());
            if (!Float.isNaN(tx)) dl.addText(tx,ty,Ui.c(MubTheme.WARN),r.metadata().get("role").getAsString());
        }
        for (Curve curve : g.curves) if (overlay==null || !overlay.draws(curve)) drawCurve(dl,curve);
        if (showDiagnosticMarkers && !g.notes.diagnostics.isEmpty()) drawDiagnosticMarkers(dl,g);
        if (overlay!=null) overlay.draw(dl,hit,hovered && !flying());
        if (showSymmetry) drawSymmetryOverlay(dl, g, x, y, w);
        if (axes) drawAxes(dl,x+30,y+h-30);
        dl.popClipRect();
        return hit;
    }

    private final float[] gridX = new float[(MAX_SPLIT+1)*(MAX_SPLIT+1)], gridY = new float[gridX.length],
            gridU = new float[gridX.length], gridV = new float[gridX.length];
    private static final int MAX_SPLIT = 12;

    /**
     * A textured face in perspective. ImGui maps a texture linearly across each screen triangle, which bends it on a
     * face seen at an angle (planks and bricks zigzag along the diagonal). A face whose corners lie at clearly
     * different depths is cut into a grid: each grid point is placed in 3D by its share of the corners and then
     * projected, and its texture coordinate is the same share of the corners' ones (exact, since the texture is
     * linear on the face's plane). The cells are small enough that the linear error stays under half a pixel.
     */
    private void perspectiveQuad(ImDrawList dl,long atlas,FaceSet.Perspective pv,int i,float fl,float extent,float[] uvs,int color) {
        float[] z = pv.z, px = pv.x, py = pv.y;
        int o = 4*i;
        float zMin = Math.min(Math.min(z[o],z[o+1]),Math.min(z[o+2],z[o+3]));
        float zMax = Math.max(Math.max(z[o],z[o+1]),Math.max(z[o+2],z[o+3]));
        // the linear error across a face is about a quarter of its size times its relative depth range,
        // and n cells per side cut it by n squared
        double error = extent*(1-zMin/zMax)/4;
        int n = (int)Math.min(MAX_SPLIT,Math.ceil(Math.sqrt(error/.5)));
        if (n <= 1) {
            dl.addImageQuad(atlas,midX+fl*px[o],midY-fl*py[o],midX+fl*px[o+1],midY-fl*py[o+1],
                    midX+fl*px[o+2],midY-fl*py[o+2],midX+fl*px[o+3],midY-fl*py[o+3],
                    uvs[0],uvs[1],uvs[2],uvs[3],uvs[4],uvs[5],uvs[6],uvs[7],color);
            return;
        }
        // corners in camera space: right, up and forward from the eye
        float x0=px[o]*z[o],   y0=py[o]*z[o],   z0=z[o];
        float x1=px[o+1]*z[o+1], y1=py[o+1]*z[o+1], z1=z[o+1];
        float x2=px[o+2]*z[o+2], y2=py[o+2]*z[o+2], z2=z[o+2];
        float x3=px[o+3]*z[o+3], y3=py[o+3]*z[o+3], z3=z[o+3];
        int at = 0;
        for (int b=0;b<=n;b++) {
            float t = (float)b/n;
            for (int a=0;a<=n;a++,at++) {
                float s = (float)a/n;
                float w0=(1-s)*(1-t), w1=s*(1-t), w2=s*t, w3=(1-s)*t;
                float cx=w0*x0+w1*x1+w2*x2+w3*x3, cy=w0*y0+w1*y1+w2*y2+w3*y3, cz=w0*z0+w1*z1+w2*z2+w3*z3;
                gridX[at] = midX+fl*cx/cz;
                gridY[at] = midY-fl*cy/cz;
                gridU[at] = w0*uvs[0]+w1*uvs[2]+w2*uvs[4]+w3*uvs[6];
                gridV[at] = w0*uvs[1]+w1*uvs[3]+w2*uvs[5]+w3*uvs[7];
            }
        }
        int row = n+1;
        for (int b=0;b<n;b++) for (int a=0;a<n;a++) {
            int p0=b*row+a, p1=p0+1, p2=p1+row, p3=p0+row;
            dl.addImageQuad(atlas,gridX[p0],gridY[p0],gridX[p1],gridY[p1],gridX[p2],gridY[p2],gridX[p3],gridY[p3],
                    gridU[p0],gridV[p0],gridU[p1],gridV[p1],gridU[p2],gridV[p2],gridU[p3],gridV[p3],color);
        }
    }

    /** Houdini's template display: the outer faces of the ghost's blocks, see-through and outlined, back to front. */
    private record Quad(float[] x,float[] y,double depth) {}
    private record GhostProjection(GraphEvaluator.Geometry geometry, boolean perspective, double yaw, double pitch,
                                   double scale, double ox, double oy, double eyeX, double eyeY, double eyeZ,
                                   double focal, float midX, float midY) {}
    private GhostProjection ghostProjection;
    private List<Quad> ghostQuads=List.of();

    private List<Quad> projectGhost(GraphEvaluator.Geometry ghost) {
        List<Quad> quads=new ArrayList<>();
        for (Vec3i p:ghost.blocks.keySet()) {
            for (Vec3i n:NORMALS) {
                if (!facing(p,n) || ghost.blocks.containsKey(p.add(n))) continue;
                float[] xs=new float[4], ys=new float[4];
                double[][] corners=faceCorners(p,n);
                double d=0;
                boolean behind=false;
                for (int i=0;i<4;i++) {
                    double[] c=corners[i];
                    xs[i]=px(c[0],c[1],c[2]); ys[i]=py(c[0],c[1],c[2]); d+=depth(c[0]-eyeX,c[1]-eyeY,c[2]-eyeZ);
                    behind|=Float.isNaN(xs[i]);
                }
                if (behind) continue;
                quads.add(new Quad(xs,ys,d/4));
                if (quads.size()>60_000) break;
            }
            if (quads.size()>60_000) break;
        }
        quads.sort(Comparator.comparingDouble(Quad::depth));
        return quads;
    }

    private void drawSignTexts(ImDrawList dl, float left, float top, float right, float bottom) {
        var font = ImGui.getFont();
        float baseSize = Math.max(1f, ImGui.getFontSize());
        Vec3d half = new Vec3d(0.5, 0.5, 0.5);
        Vec3d orthoCam = forward().scale(-1);
        for (SignTextData.Label label : signLabels) {
            Vec3d c = label.center();
            Vec3d toCam = perspective
                    ? new Vec3d(eyeX - c.x(), eyeY - c.y(), eyeZ - c.z()).normalize()
                    : orthoCam;
            if (label.normal().dot(toCam) <= 0.1) continue;
            float cx = px(c.x(), c.y(), c.z()), cyS = py(c.x(), c.y(), c.z());
            if (Float.isNaN(cx) || Float.isNaN(cyS) || cx < left - 120 || cx > right + 120 || cyS < top - 80 || cyS > bottom + 80)
                continue;
            Vec3d hr = label.right().scale(label.plateWidth() * 0.5);
            double hh = label.plateHeight() * 0.5;
            float lx = px(c.x() - hr.x(), c.y(), c.z() - hr.z());
            float rx = px(c.x() + hr.x(), c.y(), c.z() + hr.z());
            float ly = py(c.x() - hr.x(), c.y(), c.z() - hr.z());
            float ry = py(c.x() + hr.x(), c.y(), c.z() + hr.z());
            float tx = px(c.x(), c.y() + hh, c.z()), ty = py(c.x(), c.y() + hh, c.z());
            float bx = px(c.x(), c.y() - hh, c.z()), by = py(c.x(), c.y() - hh, c.z());
            if (Float.isNaN(lx) || Float.isNaN(rx) || Float.isNaN(tx) || Float.isNaN(bx)) continue;
            float screenW = (float) Math.hypot(rx - lx, ry - ly);
            float screenH = (float) Math.hypot(bx - tx, by - ty);
            if (screenW < 18f || screenH < 9f) continue;
            if (!sees(c.sub(half))) continue;

            int activeLines = 0;
            for (String line : label.lines()) if (!line.isEmpty()) activeLines++;
            if (activeLines == 0) continue;
            float fontSize = Math.clamp(screenH / 4.4f, 6f, 20f);
            float maxLineW = 0f;
            for (String line : label.lines()) {
                if (line.isEmpty()) continue;
                float lw = ImGui.calcTextSizeX(line) * (fontSize / baseSize);
                if (lw > maxLineW) maxLineW = lw;
            }
            if (maxLineW > screenW * 0.96f && maxLineW > 0f) {
                fontSize = Math.max(5.5f, fontSize * (screenW * 0.96f / maxLineW));
            }
            int fSize = Math.max(5, Math.round(fontSize));
            float lineH = fSize * 1.08f;
            float startY = cyS - (4 * lineH) * 0.5f;
            int col = Ui.c(label.rgb(), 1f);
            int outline = label.glow() ? Ui.c(label.rgb() == 0x101010 ? 0xD8FFE8 : 0x101010, 0.95f) : 0;
            for (int i = 0; i < 4; i++) {
                String line = label.lines()[i];
                if (line.isEmpty()) continue;
                float lw = ImGui.calcTextSizeX(line) * (fSize / baseSize);
                float txLine = cx - lw * 0.5f;
                float tyLine = startY + i * lineH;
                if (label.glow()) {
                    dl.addText(font, fSize, txLine - 1f, tyLine, outline, line);
                    dl.addText(font, fSize, txLine + 1f, tyLine, outline, line);
                    dl.addText(font, fSize, txLine, tyLine - 1f, outline, line);
                    dl.addText(font, fSize, txLine, tyLine + 1f, outline, line);
                }
                dl.addText(font, fSize, txLine, tyLine, col, line);
            }
        }
    }

    private void drawGhost(ImDrawList dl,GraphEvaluator.Geometry ghost) {
        // Published preview geometries are replaced on evaluation, never mutated by the viewer.
        var key=new GhostProjection(ghost,perspective,yaw,pitch,scale,ox,oy,eyeX,eyeY,eyeZ,focal,midX,midY);
        if (!key.equals(ghostProjection)) {
            ghostQuads=projectGhost(ghost);
            ghostProjection=key;
        }
        int fill=Ui.c(0x8FB3FF,0.14f), edge=Ui.c(0x8FB3FF,0.45f);
        for (Quad q:ghostQuads) {
            dl.addQuadFilled(q.x[0],q.y[0],q.x[1],q.y[1],q.x[2],q.y[2],q.x[3],q.y[3],fill);
            dl.addQuad(q.x[0],q.y[0],q.x[1],q.y[1],q.x[2],q.y[2],q.x[3],q.y[3],edge,1f);
        }
    }
    /** The block's face on the side of {@code n} turns towards the viewer (the view direction, or the eye in perspective). */
    private boolean facing(Vec3i p,Vec3i n) {
        if (!perspective) return depth(n.x(),n.y(),n.z())>0;
        double fx=p.x()+.5+.5*n.x()-eyeX, fy=p.y()+.5+.5*n.y()-eyeY, fz=p.z()+.5+.5*n.z()-eyeZ;
        return n.x()*fx+n.y()*fy+n.z()*fz<0;
    }
    /** The four corners of a block's face on the side of normal {@code n}, in order around the face. */
    private static double[][] faceCorners(Vec3i p,Vec3i n) {
        int axis=n.x()!=0?0:n.y()!=0?1:2;
        double[] base={p.x(),p.y(),p.z()};
        if (n.get(axis)>0) base[axis]+=1;
        int u=(axis+1)%3, v=(axis+2)%3;
        double[][] out=new double[4][];
        int[][] steps={{0,0},{1,0},{1,1},{0,1}};
        for (int i=0;i<4;i++) {
            double[] c=base.clone();
            c[u]+=steps[i][0]; c[v]+=steps[i][1];
            out[i]=c;
        }
        return out;
    }

    /** The block and value under the pointer on a field preview, or null. */
    String fieldHover;

    /** A field preview as one top face per block, back to front, lifted by value times relief. */
    private void drawField(ImDrawList dl, Field.Image image, double relief, boolean hovered, float mx, float my) {
        int n = image.size();
        boolean xUp = perspective ? eyeX < image.originX() + n / 2.0 : sy >= 0;   // farther rows first
        boolean zUp = perspective ? eyeZ < image.originZ() + n / 2.0 : cy >= 0;
        float[] qx = new float[4], qy = new float[4];
        for (int a = 0; a < n; a++) {
            int j = zUp ? a : n - 1 - a;
            for (int b = 0; b < n; b++) {
                int i = xUp ? b : n - 1 - b;
                float v = image.values()[j * n + i];
                double h = image.y() + Math.clamp(v, 0f, 1f) * Math.max(0, relief);
                double x0 = image.originX() + i, z0 = image.originZ() + j;
                qx[0] = px(x0, h, z0);         qy[0] = py(x0, h, z0);
                qx[1] = px(x0 + 1, h, z0);     qy[1] = py(x0 + 1, h, z0);
                qx[2] = px(x0 + 1, h, z0 + 1); qy[2] = py(x0 + 1, h, z0 + 1);
                qx[3] = px(x0, h, z0 + 1);     qy[3] = py(x0, h, z0 + 1);
                if (Float.isNaN(qx[0] + qx[1] + qx[2] + qx[3])) continue;
                dl.addQuadFilled(qx[0], qy[0], qx[1], qy[1], qx[2], qy[2], qx[3], qy[3], FieldPreview.color(v, 1f));
                if (hovered && inside(qx, qy, mx, my))
                    fieldHover = String.format(java.util.Locale.ROOT, "%d, %d, %d   value %.3f",
                            image.originX() + i, image.y(), image.originZ() + j, v);
            }
        }
    }

    private static final int AXIS_X = 0xE05561, AXIS_Y = 0x8BC34A, AXIS_Z = 0x4F8FE0, CURVE = 0x9CCC65;

    /** The ground plane y = 0 around the view centre: every block when zoomed in, coarser lines when zoomed out. */
    private void drawGrid(ImDrawList dl,float w,float h) {
        if (Math.abs(sp) < 0.02 && !perspective) return;                     // edge-on: the grid is a line
        int step = pixels >= 6 ? 1 : pixels >= 1.5 ? 4 : 16;
        double reach = Math.max(w,h) / Math.max(pixels,1e-3) / Math.max(0.2,Math.abs(sp));
        int radius = (int)Math.min(512, Math.ceil(reach * 0.75 / step) * step + 16);
        int cx = (int)Math.floor(centerX / 16) * 16, cz = (int)Math.floor(centerZ / 16) * 16;
        int minor = Ui.c(MubTheme.LINE, .16f), major = Ui.c(MubTheme.LINE, .42f);
        for (int i = -radius; i <= radius; i += step) {
            int gx = cx + i, gz = cz + i;
            boolean majorX = Math.floorMod(gx,16) == 0, majorZ = Math.floorMod(gz,16) == 0;
            if (gx != 0) line(dl,gx,0,cz-radius,gx,0,cz+radius,majorX?major:minor,1f);
            if (gz != 0) line(dl,cx-radius,0,gz,cx+radius,0,gz,majorZ?major:minor,1f);
        }
        // The world axes through the origin, as in Blender: X red, Z blue
        line(dl,cx-radius,0,0,cx+radius,0,0,Ui.c(AXIS_X,.75f),1.6f);
        line(dl,0,0,cz-radius,0,0,cz+radius,Ui.c(AXIS_Z,.75f),1.6f);
    }

    /** A guide curve through block centres, with its points marked. */
    private void drawCurve(ImDrawList dl,Curve curve) {
        var pts = curve.points();
        if (pts.isEmpty()) return;
        int col = Ui.c(CURVE,.95f), halo = Ui.c(0x10140C,.7f);
        int count = curve.closed() ? pts.size() + 1 : pts.size();
        for (int pass = 0; pass < 2; pass++) for (int i = 1; i < count; i++) {
            Vec3d a = pts.get(i-1), b = pts.get(i % pts.size());
            line(dl,a.x()+.5,a.y()+.5,a.z()+.5,b.x()+.5,b.y()+.5,b.z()+.5,pass == 0 ? halo : col, pass == 0 ? 4f : 2f);
        }
        if (pts.size() <= 256) for (Vec3d p : pts) {
            float x = px(p.x()+.5,p.y()+.5,p.z()+.5);
            if (!Float.isNaN(x)) dl.addCircleFilled(x,py(p.x()+.5,p.y()+.5,p.z()+.5),2.2f,col);
        }
        Vec3d first = pts.getFirst();
        float fx = px(first.x()+.5,first.y()+.5,first.z()+.5);
        if (!Float.isNaN(fx)) dl.addCircle(fx,py(first.x()+.5,first.y()+.5,first.z()+.5),5f,col,12,1.6f);
    }

    /** Blender's navigation gizmo in miniature: which way X, Y and Z point on screen. */
    private void drawAxes(ImDrawList dl,float cx,float cyScreen) {
        double[][] dirs = {{1,0,0},{0,1,0},{0,0,1}};
        int[] colors = {AXIS_X, AXIS_Y, AXIS_Z};
        String[] names = {"X","Y","Z"};
        Integer[] order = {0,1,2};
        java.util.Arrays.sort(order, java.util.Comparator.comparingDouble(i -> depth(dirs[i][0],dirs[i][1],dirs[i][2])));
        dl.addCircleFilled(cx,cyScreen,24,Ui.c(MubTheme.BG,.6f));
        for (int i : order) {
            double[] d = dirs[i];
            float ex = (float)(cx + 20 * u(d[0],d[2])), ey = (float)(cyScreen - 20 * v(d[0],d[1],d[2]));
            dl.addLine(cx,cyScreen,ex,ey,Ui.c(colors[i]),2f);
            dl.addCircleFilled(ex,ey,6.5f,Ui.c(colors[i]));
            dl.addText(ex-3.5f,ey-6.5f,Ui.c(0x11151E),names[i]);
        }
    }
    private void drawSymmetryOverlay(ImDrawList dl, GraphEvaluator.Geometry g, float x, float y, float w) {
        if (symmetryFor != g || symmetryCheckedAxis != symmetryAxis) {
            symmetryResult = SymmetryCheck.check(g, symmetryAxis, SymmetryCheck.boundsCenter(g), symmetrySources);
            symmetryFor = g;
            symmetryCheckedAxis = symmetryAxis;
        }
        if (symmetryResult == null) return;
        if (!g.blocks.isEmpty() && bounds != null) {
            double cx = symmetryResult.pivot().x() + 0.5;
            double cyP = symmetryResult.pivot().y() + 0.5;
            double cz = symmetryResult.pivot().z() + 0.5;
            double x0 = bounds.min().x() - 0.25, x1 = bounds.maxExclusive().x() + 0.25;
            double y0 = bounds.min().y() - 0.25, y1 = bounds.maxExclusive().y() + 0.25;
            double z0 = bounds.min().z() - 0.25, z1 = bounds.maxExclusive().z() + 0.25;
            int planeCol = Ui.c(0x4FC3F7, 0.72f);
            if (symmetryAxis == SymmetryCheck.Axis.X || symmetryAxis == SymmetryCheck.Axis.XZ || symmetryAxis == SymmetryCheck.Axis.ROTATE_4) {
                drawPlaneRect(dl, cx, y0, z0, cx, y1, z0, cx, y1, z1, cx, y0, z1, planeCol);
            }
            if (symmetryAxis == SymmetryCheck.Axis.Z || symmetryAxis == SymmetryCheck.Axis.XZ || symmetryAxis == SymmetryCheck.Axis.ROTATE_4) {
                drawPlaneRect(dl, x0, y0, cz, x1, y0, cz, x1, y1, cz, x0, y1, cz, planeCol);
            }
            if (symmetryAxis == SymmetryCheck.Axis.Y) {
                drawPlaneRect(dl, x0, cyP, z0, x1, cyP, z0, x1, cyP, z1, x0, cyP, z1, planeCol);
            }
            if (symmetryAxis == SymmetryCheck.Axis.ROTATE_4) {
                line(dl, cx, y0, cz, cx, y1, cz, Ui.c(0x4FC3F7, 0.95f), 2f);
            }
            int red = Ui.c(0xF04E4E, 0.95f);
            int partnerRed = Ui.c(0xF04E4E, 0.45f);
            for (SymmetryCheck.Mismatch m : symmetryResult.mismatches()) {
                drawVoxelBox(dl, m.position(), red, 1.8f);
                if (m.mirrorPosition() != null && !m.mirrorPosition().equals(m.position())) {
                    drawVoxelBox(dl, m.mirrorPosition(), partnerRed, 1.1f);
                }
            }
        }
        int total = symmetryResult.totalMismatches();
        String badge = g.blocks.isEmpty()
                ? "Symmetry (" + symmetryAxis.label + "): empty"
                : total == 0
                ? "Symmetry (" + symmetryAxis.label + "): OK"
                : "Symmetry (" + symmetryAxis.label + "): " + total + (total == 1 ? " mismatch" : " mismatches");
        int badgeCol = g.blocks.isEmpty() ? Ui.c(MubTheme.DIM, 0.9f)
                : total == 0 ? Ui.c(0x5BD66F, 1f) : Ui.c(0xF04E4E, 1f);
        float padX = 8f, padY = 4f;
        float tw = ImGui.calcTextSizeX(badge), th = ImGui.getTextLineHeight();
        float rx1 = x + w - 8f, ry0 = y + 8f, rx0 = rx1 - tw - padX * 2f, ry1 = ry0 + th + padY * 2f;
        dl.addRectFilled(rx0, ry0, rx1, ry1, Ui.c(MubTheme.BG, 0.85f), 4f);
        dl.addRect(rx0, ry0, rx1, ry1, Ui.c(badgeCol, 0.7f), 4f, 0, 1f);
        dl.addText(rx0 + padX, ry0 + padY, badgeCol, badge);
    }

    private void drawPlaneRect(ImDrawList dl, double x0, double y0, double z0, double x1, double y1, double z1,
                               double x2, double y2, double z2, double x3, double y3, double z3, int color) {
        line(dl, x0, y0, z0, x1, y1, z1, color, 1.2f);
        line(dl, x1, y1, z1, x2, y2, z2, color, 1.2f);
        line(dl, x2, y2, z2, x3, y3, z3, color, 1.2f);
        line(dl, x3, y3, z3, x0, y0, z0, color, 1.2f);
    }

    private void drawVoxelBox(ImDrawList dl, Vec3i p, int color, float thickness) {
        int x0 = p.x(), y0 = p.y(), z0 = p.z(), x1 = x0 + 1, y1 = y0 + 1, z1 = z0 + 1;
        line(dl, x0, y0, z0, x1, y0, z0, color, thickness);
        line(dl, x1, y0, z0, x1, y0, z1, color, thickness);
        line(dl, x1, y0, z1, x0, y0, z1, color, thickness);
        line(dl, x0, y0, z1, x0, y0, z0, color, thickness);
        line(dl, x0, y1, z0, x1, y1, z0, color, thickness);
        line(dl, x1, y1, z0, x1, y1, z1, color, thickness);
        line(dl, x1, y1, z1, x0, y1, z1, color, thickness);
        line(dl, x0, y1, z1, x0, y1, z0, color, thickness);
        line(dl, x0, y0, z0, x0, y1, z0, color, thickness);
        line(dl, x1, y0, z0, x1, y1, z0, color, thickness);
        line(dl, x1, y0, z1, x1, y1, z1, color, thickness);
        line(dl, x0, y0, z1, x0, y1, z1, color, thickness);
    }

    /** Draws 3D block wireframes (red=ERROR, amber=WARNING, cyan=INFO) for diagnostic positions up to 256 blocks. */
    private void drawDiagnosticMarkers(ImDrawList dl, GraphEvaluator.Geometry g) {
        boolean showInfos = true;
        if (overlay instanceof ViewportOverlay vo) {
            if (!vo.showFindings) return;
            showInfos = vo.infos;
        }
        Map<Vec3i, Diagnostic.Severity> byCell = new LinkedHashMap<>();
        List<Vec3d> fractional = new ArrayList<>();
        List<Diagnostic.Severity> fractionalSev = new ArrayList<>();
        for (Diagnostic.Severity pass : List.of(Diagnostic.Severity.ERROR, Diagnostic.Severity.WARNING, Diagnostic.Severity.INFO)) {
            if (pass == Diagnostic.Severity.INFO && !showInfos) continue;
            for (Diagnostic d : g.notes.diagnostics) {
                if (d.severity() != pass || d.positions().isEmpty()) continue;
                for (Vec3d q : d.positions()) {
                    if (byCell.size() + fractional.size() >= GraphEvaluator.Geometry.MAX_OVERLAP_POSITIONS) break;
                    Vec3d p = d.frame().point(q);
                    if (Math.abs(p.x() - Math.rint(p.x())) < 1e-4
                            && Math.abs(p.y() - Math.rint(p.y())) < 1e-4
                            && Math.abs(p.z() - Math.rint(p.z())) < 1e-4) {
                        byCell.putIfAbsent(new Vec3i((int) Math.rint(p.x()), (int) Math.rint(p.y()), (int) Math.rint(p.z())), pass);
                    } else {
                        fractional.add(p);
                        fractionalSev.add(pass);
                    }
                }
                if (byCell.size() + fractional.size() >= GraphEvaluator.Geometry.MAX_OVERLAP_POSITIONS) break;
            }
        }
        for (var e : byCell.entrySet()) {
            Vec3i p = e.getKey();
            drawMarkerBox(dl, p.x(), p.y(), p.z(), markerColor(e.getValue()));
        }
        for (int i = 0; i < fractional.size(); i++) {
            Vec3d p = fractional.get(i);
            drawMarkerBox(dl, p.x(), p.y(), p.z(), markerColor(fractionalSev.get(i)));
        }
    }

    private static int markerColor(Diagnostic.Severity s) {
        int rgb = switch (s) {
            case ERROR -> 0xF04E4E;
            case WARNING -> 0xFFB020;
            case INFO -> 0x4DE8F0;
        };
        return Ui.c(rgb, 0.88f);
    }

    private void drawMarkerBox(ImDrawList dl, double bx, double by, double bz, int color) {
        double pad = 0.015;
        double x0 = bx - pad, y0 = by - pad, z0 = bz - pad;
        double x1 = bx + 1.0 + pad, y1 = by + 1.0 + pad, z1 = bz + 1.0 + pad;
        for (int i = 0; i < 8; i++) {
            double ax = (i & 1) == 0 ? x0 : x1, ay = (i & 2) == 0 ? y0 : y1, az = (i & 4) == 0 ? z0 : z1;
            for (int bit = 1; bit <= 4; bit <<= 1) {
                if ((i & bit) != 0) continue;
                int j = i | bit;
                double cx = (j & 1) == 0 ? x0 : x1, cy = (j & 2) == 0 ? y0 : y1, cz = (j & 4) == 0 ? z0 : z1;
                line(dl, ax, ay, az, cx, cy, cz, color, 1.6f);
            }
        }
    }

    private static Vec3i corner(Box b,int i) {
        return new Vec3i((i&1)==0?b.min().x():b.maxExclusive().x(),(i&2)==0?b.min().y():b.maxExclusive().y(),(i&4)==0?b.min().z():b.maxExclusive().z());
    }
    private static boolean inside(float[] x,float[] y,float mx,float my) {
        boolean inside=false;
        for (int i=0,j=3;i<4;j=i++) if ((y[i]>my)!=(y[j]>my) && mx<(x[j]-x[i])*(my-y[i])/(y[j]-y[i])+x[i]) inside=!inside;
        return inside;
    }
}
