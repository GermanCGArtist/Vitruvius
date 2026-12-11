package dev.vitruvius.editor.workbench;

import dev.liskov.ui.theme.MubTheme;
import dev.vitruvius.ThumbnailCompat;
import dev.vitruvius.editor.core.*;
import dev.vitruvius.editor.view.BlockIcons;
import dev.vitruvius.editor.view.Ui;
import dev.vitruvius.shape.gui.ThumbnailMesh;
import imgui.*;
import java.util.*;

/** Isolated orthographic model viewport. The same projected polygons drive drawing and face picking. */
final class SolidView {
    record Hit(Vec3i block, Vec3i normal) {}
    private final Map<String,ThumbnailMesh.Block> models = new HashMap<>();
    private double yaw=.65, pitch=.48, cy,sy,cp,sp,scale,ox,oy;
    private GraphEvaluator.Geometry previous;
    private Box bounds;
    private boolean projectionDirty = true;
    private long texture;
    /** The geometry's faces (rebuilt with the geometry), and the ones this camera angle shows (rebuilt when it turns). */
    private FaceSet.Exposed exposed;
    private FaceSet.View faces;
    /** Occlusion sample spacing in blocks, at most a pixel; 0 (no culling) while the camera is being turned. */
    private double cullCell, builtCell;
    /** Per distinct quad of {@link #exposed}: atlas uv (null when flat) and draw colour. */
    private float[][] quadUv = new float[0][];
    private int[] quadColor = new int[0];
    private static final Vec3i[] NORMALS = {new Vec3i(0,-1,0),new Vec3i(0,1,0),new Vec3i(0,0,-1),
            new Vec3i(0,0,1),new Vec3i(-1,0,0),new Vec3i(1,0,0)};
    private double u(double x,double z) { return x*cy-z*sy; }
    private double v(double x,double y,double z) { return y*cp-(x*sy+z*cy)*sp; }
    private double depth(double x,double y,double z) { return (x*sy+z*cy)*cp+y*sp; }
    private float px(double x,double z) { return (float)(ox+scale*u(x,z)); }
    private float py(double x,double y,double z) { return (float)(oy-scale*v(x,y,z)); }

    private void rebuild(GraphEvaluator.Geometry g) {
        if (previous != g || exposed == null) {
            if (previous != g) bounds = g.bounds();
            exposed = FaceSet.exposed(g.blocks,GraphEvaluator.Cell::state,s->models.computeIfAbsent(s,ThumbnailCompat::resolveBlock));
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
        }
        faces = FaceSet.view(exposed,new FaceSet.Camera(yaw,pitch),cullCell);
        builtCell = cullCell;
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
    /** A ground grid on y = 0 (block lines, brighter every 16 blocks like chunk borders) and the corner axis gizmo. */
    boolean grid = true, axes = true;
    /** The camera: orbit centre in blocks and pixels per block. It only changes when the player moves it or asks for a fit. */
    private double centerX, centerY, centerZ, pixels;
    private boolean fitPending = true;
    private float lastW, lastH;

    /** The camera as text, for the in-game self-test. */
    String state() { return String.format(java.util.Locale.ROOT,"%.3f %.3f %.3f %.3f %.3f %.3f",centerX,centerY,centerZ,pixels,yaw,pitch); }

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
            default -> { return; }
        }
        projectionDirty = true;
    }

    private void fitTo(Box b, float w, float h) {
        if (b == null || (b.size().x() <= 0 && b.size().y() <= 0 && b.size().z() <= 0)) {
            pixels = 24;
            centerX = 0; centerY = 0; centerZ = 0;
            return;
        }
        Vec3i size = b.size();
        double width = Math.abs(size.x() * cy) + Math.abs(size.z() * sy);
        double height = Math.abs(size.x() * sy * sp) + Math.abs(size.z() * cy * sp) + size.y() * cp;
        pixels = .83 * Math.min(w / Math.max(1, width), h / Math.max(1, height));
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
        // Blender: middle drag orbits, Shift + middle drag pans; right drag also orbits (the workbench's first binding)
        boolean orbit=active && (ImGui.isMouseDragging(1) || ImGui.isMouseDragging(2) && !shift);
        boolean pan=active && ImGui.isMouseDragging(2) && shift;
        if (orbit && (delta.x!=0 || delta.y!=0)) {
            yaw+=delta.x*.012; pitch=Math.clamp(pitch+delta.y*.012,-Math.PI/2,Math.PI/2);
            projectionDirty=true;
        }
        cy=Math.cos(yaw); sy=Math.sin(yaw); cp=Math.cos(pitch); sp=Math.sin(pitch);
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
        // Hidden faces are dropped with samples at most a pixel apart (a power of two, so zooming rarely re-culls).
        // While the camera turns the view is rebuilt every frame, so it keeps every face then and culls on release:
        // coarser samples would drop faces that still show and leave holes in the model.
        cullCell = orbit ? 0 : Math.pow(2, Math.floor(Math.log(1/Math.max(pixels,1e-3))/Math.log(2)));
        if (cullCell != builtCell && (cullCell < builtCell || builtCell == 0 || faces == null || !faces.culled))
            projectionDirty = true;
        if (previous!=g || projectionDirty) rebuild(g);
        if (fitPending || pixels<=0) { fitTo(bounds,w,h); fitPending=false; }
        else if (lastW>0 && (w!=lastW || h!=lastH)) pixels*=Math.min(w/lastW,h/lastH);   // a resized panel keeps the framing
        lastW=w; lastH=h;
        float midX=x+w/2, midY=y+h/2;
        if (hovered && io.getMouseWheel()!=0) {
            // zoom about the pointer: the point under it stays under it
            double f=Math.pow(1.15,io.getMouseWheel());
            double next=Math.clamp(pixels*f,.5,400);
            double rx=(ImGui.getMousePosX()-midX)/pixels, uy=(midY-ImGui.getMousePosY())/pixels;
            double keep=1-pixels/next;
            centerX+=(cy*rx-sy*sp*uy)*keep;
            centerY+=cp*uy*keep;
            centerZ+=(-sy*rx-cy*sp*uy)*keep;
            pixels=next;
        }
        scale=pixels;
        ox=midX-scale*u(centerX,centerZ); oy=midY+scale*v(centerX,centerY,centerZ);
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
        for (int i=0;i<view.count;i++) {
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
        if (ghost!=null) drawGhost(dl,ghost);
        fieldHover = null;
        if (g.field != null) drawField(dl, g.field, g.fieldRelief, hovered, mx, my);
        for (var r : g.regions) {
            var box=r.box();
            for (int i=0;i<8;i++) {
                Vec3i a=corner(box,i);
                for (int bit=1;bit<=4;bit*=2) if ((i&bit)==0) {
                    Vec3i c=corner(box,i|bit);
                    dl.addLine(px(a.x(),a.z()),py(a.x(),a.y(),a.z()),px(c.x(),c.z()),py(c.x(),c.y(),c.z()),Ui.c(MubTheme.WARN));
                }
            }
            var p=box.maxExclusive();
            dl.addText(px(p.x(),p.z()),py(p.x(),p.y(),p.z()),Ui.c(MubTheme.WARN),r.metadata().get("role").getAsString());
        }
        for (Curve curve : g.curves) drawCurve(dl,curve);
        if (axes) drawAxes(dl,x+30,y+h-30);
        dl.popClipRect();
        return hit;
    }

    /** Houdini's template display: the outer faces of the ghost's blocks, see-through and outlined, back to front. */
    private void drawGhost(ImDrawList dl,GraphEvaluator.Geometry ghost) {
        record Quad(float[] x,float[] y,double depth) {}
        List<Quad> quads=new ArrayList<>();
        for (Vec3i p:ghost.blocks.keySet()) {
            for (Vec3i n:NORMALS) {
                if (depth(n.x(),n.y(),n.z())<=0 || ghost.blocks.containsKey(p.add(n))) continue;
                float[] xs=new float[4], ys=new float[4];
                double[][] corners=faceCorners(p,n);
                double d=0;
                for (int i=0;i<4;i++) {
                    double[] c=corners[i];
                    xs[i]=px(c[0],c[2]); ys[i]=py(c[0],c[1],c[2]); d+=depth(c[0],c[1],c[2]);
                }
                quads.add(new Quad(xs,ys,d/4));
                if (quads.size()>60_000) break;
            }
            if (quads.size()>60_000) break;
        }
        quads.sort(Comparator.comparingDouble(Quad::depth));
        int fill=Ui.c(0x8FB3FF,0.14f), edge=Ui.c(0x8FB3FF,0.45f);
        for (Quad q:quads) {
            dl.addQuadFilled(q.x[0],q.y[0],q.x[1],q.y[1],q.x[2],q.y[2],q.x[3],q.y[3],fill);
            dl.addQuad(q.x[0],q.y[0],q.x[1],q.y[1],q.x[2],q.y[2],q.x[3],q.y[3],edge,1f);
        }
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
        boolean xUp = sy >= 0, zUp = cy >= 0;                               // farther rows first
        float[] qx = new float[4], qy = new float[4];
        for (int a = 0; a < n; a++) {
            int j = zUp ? a : n - 1 - a;
            for (int b = 0; b < n; b++) {
                int i = xUp ? b : n - 1 - b;
                float v = image.values()[j * n + i];
                double h = image.y() + Math.clamp(v, 0f, 1f) * Math.max(0, relief);
                double x0 = image.originX() + i, z0 = image.originZ() + j;
                qx[0] = px(x0, z0);         qy[0] = py(x0, h, z0);
                qx[1] = px(x0 + 1, z0);     qy[1] = py(x0 + 1, h, z0);
                qx[2] = px(x0 + 1, z0 + 1); qy[2] = py(x0 + 1, h, z0 + 1);
                qx[3] = px(x0, z0 + 1);     qy[3] = py(x0, h, z0 + 1);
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
        if (Math.abs(sp) < 0.02) return;                                     // edge-on: the grid is a line
        int step = pixels >= 6 ? 1 : pixels >= 1.5 ? 4 : 16;
        double reach = Math.max(w,h) / Math.max(pixels,1e-3) / Math.max(0.2,Math.abs(sp));
        int radius = (int)Math.min(512, Math.ceil(reach * 0.75 / step) * step + 16);
        int cx = (int)Math.floor(centerX / 16) * 16, cz = (int)Math.floor(centerZ / 16) * 16;
        int minor = Ui.c(MubTheme.LINE, .16f), major = Ui.c(MubTheme.LINE, .42f);
        for (int i = -radius; i <= radius; i += step) {
            int gx = cx + i, gz = cz + i;
            boolean majorX = Math.floorMod(gx,16) == 0, majorZ = Math.floorMod(gz,16) == 0;
            if (gx != 0) dl.addLine(px(gx,cz-radius),py(gx,0,cz-radius),px(gx,cz+radius),py(gx,0,cz+radius),majorX?major:minor);
            if (gz != 0) dl.addLine(px(cx-radius,gz),py(cx-radius,0,gz),px(cx+radius,gz),py(cx+radius,0,gz),majorZ?major:minor);
        }
        // The world axes through the origin, as in Blender: X red, Z blue
        dl.addLine(px(cx-radius,0),py(cx-radius,0,0),px(cx+radius,0),py(cx+radius,0,0),Ui.c(AXIS_X,.75f),1.6f);
        dl.addLine(px(0,cz-radius),py(0,0,cz-radius),px(0,cz+radius),py(0,0,cz+radius),Ui.c(AXIS_Z,.75f),1.6f);
    }

    /** A guide curve through block centres, with its points marked. */
    private void drawCurve(ImDrawList dl,Curve curve) {
        var pts = curve.points();
        if (pts.isEmpty()) return;
        int col = Ui.c(CURVE,.95f), halo = Ui.c(0x10140C,.7f);
        int count = curve.closed() ? pts.size() + 1 : pts.size();
        for (int pass = 0; pass < 2; pass++) for (int i = 1; i < count; i++) {
            Vec3d a = pts.get(i-1), b = pts.get(i % pts.size());
            dl.addLine(px(a.x()+.5,a.z()+.5),py(a.x()+.5,a.y()+.5,a.z()+.5),px(b.x()+.5,b.z()+.5),py(b.x()+.5,b.y()+.5,b.z()+.5),
                    pass == 0 ? halo : col, pass == 0 ? 4f : 2f);
        }
        if (pts.size() <= 256) for (Vec3d p : pts)
            dl.addCircleFilled(px(p.x()+.5,p.z()+.5),py(p.x()+.5,p.y()+.5,p.z()+.5),2.2f,col);
        Vec3d first = pts.getFirst();
        dl.addCircle(px(first.x()+.5,first.z()+.5),py(first.x()+.5,first.y()+.5,first.z()+.5),5f,col,12,1.6f);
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
    private static Vec3i corner(Box b,int i) {
        return new Vec3i((i&1)==0?b.min().x():b.maxExclusive().x(),(i&2)==0?b.min().y():b.maxExclusive().y(),(i&4)==0?b.min().z():b.maxExclusive().z());
    }
    private static boolean inside(float[] x,float[] y,float mx,float my) {
        boolean inside=false;
        for (int i=0,j=3;i<4;j=i++) if ((y[i]>my)!=(y[j]>my) && mx<(x[j]-x[i])*(my-y[i])/(y[j]-y[i])+x[i]) inside=!inside;
        return inside;
    }
}
