package dev.vitruvius.editor.view;

import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.core.*;
import dev.vitruvius.editor.workbench.*;
import dev.vitruvius.editor.world.WorldTerrainSampler;
import net.minecraft.client.Minecraft;
import imgui.ImGui;
import java.util.*;
import static dev.vitruvius.editor.workbench.AlignmentData.*;

final class AlignmentProfilePanel {
    private static final int[] COLORS={0xffffff,0x5BD66F,0xC48F52,0x4DE8F0,0xFF9F43,0x9F7AEA,0xE05288,0xFFB84D,0xFF7043};
    private static int start=-1,mode,style,offset;

    static void draw(EditorSession session,AssemblyNode owner,String key,Curve.OverrideData data){
        var curve=new Curve(data.points(),data.closed());
        if(!curve.isOrthogonal()){ImGui.text("Route needs orthogonal spans");return;}
        var cfg=data.alignment();
        var terrain=data.terrain();
        int worldY=session.scene().worldTransform(owner).pos().y();
        if(ImGui.smallButton("Recapture Terrain") && Minecraft.getInstance().level!=null){
            var paint=RouteModel.fromOverrides(owner.paramOverrides());
            terrain=WorldTerrainSampler.sample(Minecraft.getInstance().level,session.scene().worldTransform(owner),curve,48,null,paint.fallbackWorldY());
            session.setAssetControl(owner,key,Curve.toOverrideJson(new Curve.OverrideData(data.points(),data.closed(),false,terrain,cfg)));
        }
        ImGui.sameLine();
        boolean stale=terrain!=null && terrain.isStale(session.scene().worldTransform(owner).pos());
        if(stale) Ui.colored(0xFF9F43,"STALE ("+terrain.columns().size()+" cols)");
        else ImGui.textDisabled(terrain==null?"Unsampled":terrain.countLoaded()+" loaded / "+terrain.countUnknown()+" unknown");
        if(terrain!=null && terrain.worldOrigin()!=null) {
            ImGui.sameLine();
            ImGui.textDisabled("@ Y"+terrain.worldOrigin().y()+" (now Y"+worldY+")");
        }
        if(!ImGui.collapsingHeader("Open Profile")) return;
        var list=stations(curve,terrain,cfg);
        if(list.isEmpty()) return;
        int min=list.getFirst().deckY(),max=min,unknown=0;
        for(var s:list){
            min=Math.min(min,s.deckY());
            max=Math.max(max,s.deckY());
            var c=terrain==null?TerrainProfile.UNKNOWN:terrain.at(s.x(),s.z());
            if(!c.loaded()) unknown++;
            if(c.solidY()!=TerrainProfile.NONE) min=Math.min(min,c.solidY());
            max=Math.max(max,c.surfaceY());
        }
        for(int i=1;i<data.points().size();i++){
            var a=data.points().get(i-1);
            var b=data.points().get(i);
            if(Math.abs(a.y()-b.y())*cfg.gradeRun()>Math.abs(a.x()-b.x())+Math.abs(a.z()-b.z())){
                ImGui.text("Grade exceeds 1:"+cfg.gradeRun()+" on span "+i);
                break;
            }
        }
        if(unknown>0) ImGui.text("Unloaded stations "+unknown);
        float x=ImGui.getCursorScreenPosX(),y=ImGui.getCursorScreenPosY();
        float width=Math.max(1,ImGui.getContentRegionAvailX()),step=width/list.size(),scale=80f/Math.max(1,max-min);
        var dl=ImGui.getWindowDrawList();
        ImGui.invisibleButton("##profile",width,108);
        for(var s:list){
            float left=x+step*s.index(),right=left+Math.max(1,step);
            var col=terrain==null?TerrainProfile.UNKNOWN:terrain.at(s.x(),s.z());
            if(col.solidY()!=TerrainProfile.NONE) dl.addRectFilled(left,y+(max-col.solidY())*scale,right,y+82,Ui.c(0x795742));
            if(col.waterY()!=TerrainProfile.NONE) dl.addRectFilled(left,y+(max-col.waterY())*scale,right,y+(max-Math.max(min,col.solidY()))*scale,Ui.c(0x367BC4));
            if(col.surfaceY()!=TerrainProfile.NONE) dl.addLine(left,y+(max-col.surfaceY())*scale,right,y+(max-col.surfaceY())*scale,Ui.c(0x97C86B));
            dl.addLine(left,y+(max-s.deckY())*scale,right,y+(max-s.deckY())*scale,Ui.c(0xFFFFFF),2);
            dl.addRectFilled(left,y+86,right,y+102,Ui.c(COLORS[s.mode().ordinal()]));
            if(s.manual()) dl.addRectFilled(left,y+104,right,y+106,Ui.c(0xffffff));
        }
        int index=Math.clamp((int)((ImGui.getMousePosX()-x)/step),0,list.size()-1);
        if(ImGui.isItemHovered()) ImGui.setTooltip("Station "+index+"  "+list.get(index).mode()+"  Y "+list.get(index).deckY());
        if(ImGui.isItemActivated()) start=index;
        var edits=new ArrayList<>(cfg.overrides());
        if(ImGui.isItemDeactivated() && start>=0){
            edits.add(new SegmentOverride(Math.min(start,index),Math.max(start,index),SegmentMode.values()[mode],Integer.toString(style),offset));
            start=-1;
        }
        if(ImGui.smallButton("Mode "+SegmentMode.values()[mode])) mode=(mode+1)%SegmentMode.values().length;
        ImGui.sameLine();
        if(ImGui.smallButton("Style "+style)) style=(style+1)%4;
        if(ImGui.smallButton("-Y##override")) offset--;
        ImGui.sameLine(); ImGui.text("Deck offset "+offset); ImGui.sameLine();
        if(ImGui.smallButton("+Y##override")) offset++;
        int run=cfg.gradeRun();
        if(ImGui.smallButton("Steeper")) run=Math.max(1,run-1);
        ImGui.sameLine(); ImGui.text(String.format(Locale.ROOT,"1:%d  %.1f%%",run,100d/run)); ImGui.sameLine();
        if(ImGui.smallButton("Flatter")) run++;
        var grade=cfg.gradeMode();
        if(ImGui.smallButton(grade.name())) grade=grade==GradeMode.SLAB_RAMP?GradeMode.FULL_BLOCK_STEP:GradeMode.SLAB_RAMP;
        var pts=new ArrayList<>(data.points());
        if(ImGui.smallButton("Auto-Grade")){
            for(int i=1;i<pts.size();i++){
                var a=pts.get(i-1);
                var b=pts.get(i);
                double rise=Math.floor((Math.abs(a.x()-b.x())+Math.abs(a.z()-b.z()))/run);
                pts.set(i,new Vec3d(b.x(),Math.clamp(b.y(),a.y()-rise,a.y()+rise),b.z()));
            }
        }
        ImGui.sameLine();
        if(ImGui.smallButton("Reset Overrides")) edits.clear();
        var chunkSize=new imgui.type.ImInt(cfg.chunkSize());
        ImGui.inputInt("Chunk size",chunkSize,8,16);
        var next=new Settings(run,grade,cfg.thresholds(),edits,chunkSize.get());
        if(!next.equals(cfg)||!pts.equals(data.points())) session.setAssetControl(owner,key,Curve.toOverrideJson(
            new Curve.OverrideData(pts,data.closed(),false,terrain,next)));
        if(ImGui.button("Promote Earthworks to Heavymatica")){
            var linked=session.linkedParts(owner,null);
            if(linked!=null) for(var part:linked.parts()) if(part instanceof ExternalNode e && e.data().has("spec"))
                SceneOutput.promoteEarthworks(e,session.scene().worldTransform(owner).then(e.transform()));
        }
        if(ImGui.button("Bake Corridor")) session.actions.run("export.bake");
    }
}
