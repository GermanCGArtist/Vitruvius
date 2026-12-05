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
    private record Face(Vec3i block,Vec3i normal,ThumbnailMesh.Quad quad,double depth) {}
    private final Map<String,ThumbnailMesh.Block> models = new HashMap<>();
    private List<Face> faces = List.of();
    private double yaw=.65, pitch=.48, cy,sy,cp,sp,scale,ox,oy;
    private GraphEvaluator.Geometry previous;
    private Box bounds;
    private long texture;
    private static final Vec3i[] NORMALS = {new Vec3i(0,-1,0),new Vec3i(0,1,0),new Vec3i(0,0,-1),
            new Vec3i(0,0,1),new Vec3i(-1,0,0),new Vec3i(1,0,0)};
    private double u(double x,double z) { return x*cy-z*sy; }
    private double v(double x,double y,double z) { return y*cp-(x*sy+z*cy)*sp; }
    private double depth(double x,double y,double z) { return (x*sy+z*cy)*cp+y*sp; }
    private float px(double x,double z) { return (float)(ox+scale*u(x,z)); }
    private float py(double x,double y,double z) { return (float)(oy-scale*v(x,y,z)); }
    private void collect(List<Face> list,Vec3i block,Vec3i normal,ThumbnailMesh.Quad[] group) {
        for (var q : group) {
            float[] p=q.pos();
            double d=0;
            for (int i=0;i<12;i+=3) d+=depth(block.x()+p[i],block.y()+p[i+1],block.z()+p[i+2]);
            Vec3i side=normal;
            if (side==null) {
                double ax=p[3]-p[0], ay=p[4]-p[1], az=p[5]-p[2];
                double bx=p[6]-p[0], by=p[7]-p[1], bz=p[8]-p[2];
                double nx=ay*bz-az*by, ny=az*bx-ax*bz,nz=ax*by-ay*bx;
                side=Math.abs(nx)>Math.max(Math.abs(ny),Math.abs(nz)) ? NORMALS[nx>0?5:4] :
                        Math.abs(ny)>Math.abs(nz) ? NORMALS[ny>0?1:0] : NORMALS[nz>0?3:2];
            }
            list.add(new Face(block,side,q,d/4));
        }
    }
    private void rebuild(GraphEvaluator.Geometry g) {
        List<Face> visible = new ArrayList<>();
        for (var entry : g.blocks.entrySet()) {
            var model=models.computeIfAbsent(entry.getValue().state(),ThumbnailCompat::resolveBlock);
            Vec3i p=entry.getKey();
            for (int i=0;i<6;i++) {
                Vec3i n=NORMALS[i];
                if (depth(n.x(),n.y(),n.z())<=0) continue;
                var neighbor=g.blocks.get(p.add(n));
                if (neighbor!=null && models.computeIfAbsent(neighbor.state(),ThumbnailCompat::resolveBlock).opaque()) continue;
                collect(visible,p,n,model.culled()[i]);
            }
            collect(visible,p,null,model.unculled());
        }
        visible.sort(Comparator.comparingDouble(Face::depth));
        faces=visible;
        bounds=g.bounds();
        previous=g;
    }
    /** True while the pointer is over the view (its keys: Home, Num . and the numpad views). */
    boolean hovered;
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
        previous = null;
    }

    private void fitTo(Box b, float w, float h) {
        Vec3i size = b.size();
        double width = Math.abs(size.x() * cy) + Math.abs(size.z() * sy);
        double height = Math.abs(size.x() * sy * sp) + Math.abs(size.z() * cy * sp) + size.y() * cp;
        pixels = .83 * Math.min(w / Math.max(1, width), h / Math.max(1, height));
        centerX = b.min().x() + size.x() * .5;
        centerY = b.min().y() + size.y() * .5;
        centerZ = b.min().z() + size.z() * .5;
    }

    Hit draw(GraphEvaluator.Geometry g,float w,float h) {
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
            previous=null;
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
        if (atlas!=texture) { texture=atlas; models.clear(); previous=null; }
        if (previous!=g) rebuild(g);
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
        Hit hit=null;
        float[] sx=new float[4],syScreen=new float[4];
        float mx=ImGui.getMousePosX(),my=ImGui.getMousePosY();
        for (Face f : faces) {
            var q=f.quad; var p=q.pos();
            for (int i=0;i<4;i++) {
                double vx=f.block.x()+p[i*3], vy=f.block.y()+p[i*3+1], vz=f.block.z()+p[i*3+2];
                sx[i]=px(vx,vz); syScreen[i]=py(vx,vy,vz);
            }
            int rgb=q.uv()==null || atlas==0 ? q.flatColor() : q.tint();
            float shade=q.shade();
            int color=ImGui.getColorU32(((rgb>>16)&255)*shade/255,((rgb>>8)&255)*shade/255,(rgb&255)*shade/255,1f);
            float[] uv=q.uv();
            if (uv!=null && atlas!=0) dl.addImageQuad(atlas,sx[0],syScreen[0],sx[1],syScreen[1],sx[2],syScreen[2],sx[3],syScreen[3],
                    uv[0],uv[1],uv[2],uv[3],uv[4],uv[5],uv[6],uv[7],color);
            else dl.addQuadFilled(sx[0],syScreen[0],sx[1],syScreen[1],sx[2],syScreen[2],sx[3],syScreen[3],color);
            if (hovered && inside(sx,syScreen,mx,my)) hit=new Hit(f.block,f.normal);
        }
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
        dl.popClipRect();
        return hit;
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
