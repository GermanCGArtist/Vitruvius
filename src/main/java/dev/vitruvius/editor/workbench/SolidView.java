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
    private double yaw=.65, pitch=.48, zoom=1, cy,sy,cp,sp,scale,ox,oy;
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
    Hit draw(GraphEvaluator.Geometry g,float w,float h) {
        float x=ImGui.getCursorScreenPosX(),y=ImGui.getCursorScreenPosY();
        ImGui.invisibleButton("##assembly-solid",w,h);
        boolean hovered=ImGui.isItemHovered();
        if (hovered && ImGui.isMouseDragging(1)) {
            var delta=ImGui.getIO().getMouseDelta();
            yaw+=delta.x*.012; pitch=Math.clamp(pitch+delta.y*.012,-1.45,1.45);
            previous=null;
        }
        if (hovered) zoom=Math.clamp(zoom*Math.pow(1.12,ImGui.getIO().getMouseWheel()),.25,8);
        cy=Math.cos(yaw); sy=Math.sin(yaw); cp=Math.cos(pitch); sp=Math.sin(pitch);
        var dl=ImGui.getWindowDrawList();
        dl.addRectFilled(x,y,x+w,y+h,Ui.c(MubTheme.BG));
        if (g==null) return null;
        long atlas=BlockIcons.atlas();
        if (atlas!=texture) { texture=atlas; models.clear(); previous=null; }
        if (previous!=g) rebuild(g);
        Box b=bounds; Vec3i size=b.size();
        double width=Math.abs(size.x()*cy)+Math.abs(size.z()*sy);
        double height=Math.abs(size.x()*sy*sp)+Math.abs(size.z()*cy*sp)+size.y()*cp;
        scale=.83*zoom*Math.min(w/Math.max(1,width),h/Math.max(1,height));
        double cx=b.min().x()+size.x()*.5, cz=b.min().z()+size.z()*.5, centerY=b.min().y()+size.y()*.5;
        ox=x+w/2-scale*u(cx,cz); oy=y+h/2+scale*v(cx,centerY,cz);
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
