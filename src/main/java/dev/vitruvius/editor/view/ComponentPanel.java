package dev.vitruvius.editor.view;

import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.core.*;
import dev.vitruvius.editor.ops.*;
import imgui.ImGui;
import imgui.type.ImString;
import java.util.*;
import static dev.vitruvius.editor.core.ComponentGroups.*;

final class ComponentPanel {
    private static final ImString path=new ImString("Roadway/Surface",128), pattern=new ImString("*basalt*",128);
    private static final ImString compFilter = new ImString(64);
    private static final int[] lo={0,0,0}, hi={1,1,1};
    private static int kind;

    private static void rules(EditorSession s,ObjectNode o){
        boolean auto=o.autoGroupByMaterial();
        if(ImGui.checkbox("Auto-group by Material Category",auto))
            s.actions.execute(new EditComponents(o,n->o.setAutoGroupByMaterial(!auto)));
        var rules=new ArrayList<>(o.componentRules());
        for(int i=0;i<rules.size();i++){
            var r=rules.get(i);
            if(ImGui.smallButton("Remove "+r.path()+"##"+i)){
                rules.remove(i);
                s.actions.execute(new EditComponents(o,n->o.setComponentRules(rules)));
                return;
            }
        }
        ImGui.inputText("Path",path);
        if(ImGui.smallButton(Kind.values()[kind].name())) kind=(kind+1)%3;
        if(kind==0) ImGui.inputText("Block glob",pattern);
        else {
            ImGui.inputInt3("Min XYZ",lo);
            ImGui.inputInt3("Max XYZ",hi);
        }
        if(ImGui.smallButton("Add rule") && !path.get().isBlank()){
            rules.add(new Rule(path.get(),Kind.values()[kind],pattern.get(),lo[1],hi[1],
                new Box(new Vec3i(lo[0],lo[1],lo[2]),new Vec3i(hi[0]+1,hi[1]+1,hi[2]+1))));
            s.actions.execute(new EditComponents(o,n->o.setComponentRules(rules)));
        }
    }

    private static Node cachedScope;
    private static long sceneRevision, linkRevision, liveRevision;
    private static TreeMap<String,int[]> cachedCounts;

    private static TreeMap<String,int[]> counts(EditorSession s, Node scope) {
        long scene = s.sceneRevision(), links = dev.vitruvius.editor.mc.LasmCache.shared().revision();
        long live = dev.vitruvius.scene.LiveScene.shared().version();
        if (scope==cachedScope && scene==sceneRevision && links==linkRevision && live==liveRevision) return cachedCounts;
        var counts=new TreeMap<String,int[]>();
        for(var n:scope.subtree()){
            AssemblyBounds.Linked linked=n instanceof AssemblyNode a && a.isLinked()?s.linkedParts(a,null):
                n instanceof ObjectNode o?s.boundsEnv().components(o,null):null;
            if(linked==null) continue;
            for(var p:linked.parts()){
                String key=p.componentPath();
                while(!key.isEmpty()){
                    var row=counts.computeIfAbsent(key,k->new int[2]);
                    row[0]++;
                    row[1]+=p.componentCount();
                    int cut=key.lastIndexOf('/');
                    if(cut<0) break;
                    key=key.substring(0,cut);
                }
            }
        }
        cachedScope=scope;
        sceneRevision=scene;
        linkRevision=links;
        liveRevision=live;
        return cachedCounts=counts;
    }

    static void draw(EditorSession s,Node scope,String filter){
        if (scope instanceof AssemblyNode asm && asm.isLinked()) {
            GroupingMode curMode = asm.groupingMode();
            ImGui.setNextItemWidth(140 * Ui.s());
            if (ImGui.beginCombo("Grouping##gmode", curMode.label)) {
                for (GroupingMode m : GroupingMode.values()) {
                    if (ImGui.selectable(m.label, m == curMode)) {
                        asm.setGroupingMode(m);
                        s.reloadLinks();
                    }
                }
                ImGui.endCombo();
            }
            ImGui.sameLine();
            if (ImGui.smallButton("Restore All##cmp")) {
                s.actions.execute(new EditComponents(scope, n -> n.setComponentVisibility(ComponentVisibility.EMPTY)));
            }
            ImGui.setNextItemWidth(-1);
            ImGui.inputTextWithHint("##cmp_search", "Search components…", compFilter);
        }
        String effFilter = !filter.isBlank() ? filter : compFilter.get().strip();
        if(scope instanceof ObjectNode o) rules(s,o);
        var counts=counts(s,scope);
        var collapsed=new HashSet<String>();
        var visibility=scope.componentVisibility();
        for(var e:counts.entrySet()){
            String key=e.getKey();
            if(!key.toLowerCase(Locale.ROOT).contains(effFilter.toLowerCase(Locale.ROOT))) continue;
            if (effFilter.isBlank() && collapsed.contains(parent(key))) {
                collapsed.add(key+"/");
                continue;
            }
            ImGui.pushID(key);
            float indent = 15*Ui.s()*(key.length()-key.replace("/","").length());
            if (indent>0) ImGui.indent(indent);
            var child=counts.ceilingKey(key+"/");
            if (child!=null && child.startsWith(key+"/")) {
                if (!ImGui.treeNodeEx("##branch",imgui.flag.ImGuiTreeNodeFlags.NoTreePushOnOpen
                        | imgui.flag.ImGuiTreeNodeFlags.DefaultOpen)) collapsed.add(key+"/");
            } else ImGui.dummy(ImGui.getFontSize(),1);
            ImGui.sameLine();
            var hidden=new HashSet<>(visibility.hidden());
            var shown=new HashSet<>(visibility.shown());
            var excluded=new HashSet<>(visibility.excluded());
            boolean visible=isVisible(scope,key);
            boolean solo=false,hide=false,show=false;
            if(Ui.iconButton("##visible", visible?"eye":"eyeoff",22*Ui.s(),visible,true,"Toggle visibility · Alt-click to solo")){
                if(ImGui.getIO().getKeyAlt()) solo=true;
                else if(visible){shown.remove(key);hidden.add(key);}
                else {hidden.remove(key);shown.add(key);}
            }
            ImGui.sameLine();
            if(Ui.iconButton("##export","export",22*Ui.s(),isExported(scope,key),true,isExported(scope,key)?"Exclude from export":"Include in export")){
                if(!excluded.remove(key)) excluded.add(key);
            }
            ImGui.sameLine();
            String label=(effFilter.isBlank()?key.substring(parent(key).length()):key)+"  "+e.getValue()[0]+" parts  "+e.getValue()[1]+(key.startsWith("Earthworks")?" boxes":" blocks");
            if(visible) ImGui.textUnformatted(label); else ImGui.textDisabled(label);
            if(ImGui.beginPopupContextItem("layer")){
                solo=ImGui.menuItem("Solo");
                show=ImGui.menuItem("Show All Siblings");
                hide=ImGui.menuItem("Hide Siblings");
                if(ImGui.menuItem("Reset Local Override")){hidden.remove(key);shown.remove(key);excluded.remove(key);}
                if(ImGui.menuItem("Focus Bounds")) action(s,scope,key,0);
                if(ImGui.menuItem("Export Component as .litematic")) action(s,scope,key,1);
                if(ImGui.menuItem("Split into Separate Object")) action(s,scope,key,2);
                ImGui.endPopup();
            }
            if(solo||hide||show){
                for(String p:counts.keySet()){
                    if(!parent(p).equals(parent(key))) continue;
                    if(show || p.equals(key)){hidden.remove(p);shown.add(p);}
                    else {hidden.add(p);shown.remove(p);}
                }
            }
            var value=new ComponentVisibility(hidden,shown,excluded);
            if(!visibility.equals(value)) s.actions.execute(new EditComponents(scope,n->n.setComponentVisibility(value)));
            if (indent>0) ImGui.unindent(indent);
            ImGui.popID();
        }
        if(counts.isEmpty()) ImGui.textDisabled("No component groups");
        else if (ImGui.treeNode("Material Totals##cmp_mat")) {
            int totalBlocks = 0;
            for (var e : counts.entrySet()) {
                if (!e.getKey().contains("/")) continue;
                ImGui.textUnformatted(e.getKey() + ": " + e.getValue()[1]);
                totalBlocks += e.getValue()[1];
            }
            ImGui.separator();
            ImGui.textUnformatted("Total grouped: " + totalBlocks);
            ImGui.treePop();
        }
    }
    private static String parent(String p){return p.substring(0,p.lastIndexOf('/')+1);}

    private static void action(EditorSession s,Node scope,String key,int action){
        var parent=scope.parent();
        var frame=parent==null?Transform.IDENTITY:s.scene().worldTransform(parent);
        var parts=new ArrayList<>(BakeParts.collect(scope instanceof ProjectNode?scope.children():List.of(scope),frame,null,s.boundsEnv()));
        parts.removeIf(p->!p.object().componentPath().equals(key) && !p.object().componentPath().startsWith(key+"/"));
        if(action==1){s.exports.bakeParts(parts,key.replace('/','_'));return;}
        Box bounds=null;
        for(var p:parts){
            var file=s.fileOf(p.object(),p.base());
            if(file==null) continue;
            if(action==2){
                var project=s.scene().projectOf(scope);
                if(project!=null) s.actions.execute(new AddObject(project.id(),-1,p.object().name(),file.toString(),p.world()));
                continue;
            }
            var size=s.sizeOfFile(file);
            if(size==null) continue;
            var b=Box.ofSize(size).transformed(p.world());
            bounds=bounds==null?b:bounds.union(b);
        }
        if(bounds!=null) dev.vitruvius.editor.cam.EditorCamera.get().frame(new net.minecraft.world.phys.AABB(
            bounds.min().x(),bounds.min().y(),bounds.min().z(),bounds.maxExclusive().x(),bounds.maxExclusive().y(),bounds.maxExclusive().z()));
    }
}
