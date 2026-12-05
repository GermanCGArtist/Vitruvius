package dev.vitruvius.editor.workbench;

import dev.liskov.ui.theme.MubTheme;
import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.io.*;
import dev.vitruvius.editor.view.Ui;
import dev.vitruvius.shape.mc.BlockParsing;
import imgui.*;
import imgui.flag.*;
import imgui.type.ImString;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;

/** Per-session workbench document, camera, evaluation and undo state. */
public final class WorkbenchWindow {
    public boolean open;
    private final SolidView view=new SolidView();
    private AssemblyGraph graph=AssemblyGraph.shelf();
    private AssemblyGraph root=graph;
    private final List<String> scope=new ArrayList<>();
    private record Camera(float x,float y,String selected,String flag) {}
    private final Deque<Camera> cameras=new ArrayDeque<>();
    private Node selected=graph.nodes.stream().filter(n->n.name.equals("Rows")).findFirst().orElseThrow();
    private String flag=graph.output, message="", brush="minecraft:oak_planks", tool="Inspect", bakeId;
    private final ImString name=new ImString("Shelving",128), exportName=new ImString(128);
    private Path file, directory;
    private AssemblyIo.Lasm document=new AssemblyIo.Lasm("Shelving");
    private final Deque<AssemblyGraph> undo=new ArrayDeque<>(), redo=new ArrayDeque<>();
    private boolean dirty, changed=true;
    private boolean strokeActive;
    private final Set<Vec3i> painted=new HashSet<>();
    private float panX=14,panY=15;
    private GraphEvaluator.Geometry preview;
    private String previewError="";
    private static final ExecutorService WORKER=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"vitruvius-assembly-preview");t.setDaemon(true);return t;});
    private CompletableFuture<GraphEvaluator.Geometry> pending;
    private List<Path> choices=List.of();
    private final Deque<Path> parents=new ArrayDeque<>();
    private String lastSaved;
    private GraphEvaluator.Geometry bakeResult;
    private void newAssembly(EditorSession session,boolean example) {
        var project=session.scene().activeProject();
        directory=project==null?session.schematicsDir():session.projectDir(project);
        root=graph=example?AssemblyGraph.shelf():new AssemblyGraph();
        if (!example) {
            Node edit=graph.add(Op.EDIT,"Paint");
            graph.output=graph.add(Op.OUTPUT,"Assembly Output").wire("geometry",edit).id;
        }
        name.set(example?"Shelving":"Assembly");
        document=new AssemblyIo.Lasm(name.get()); file=null; lastSaved=null;
        selected=graph.nodes.getFirst(); flag=graph.output; changed=true; dirty=false;
        undo.clear(); redo.clear(); scope.clear(); cameras.clear(); parents.clear();
        panX=14; panY=15; tool="Inspect"; message="";
    }
    public void editSchematic(EditorSession s,Path source) {
        open=true;
        if (dirty) { message="Save your graph before opening another schematic."; return; }
        if (source==null || !Files.isRegularFile(source)) { message="Schematic file is missing."; return; }
        var project=s.scene().activeProject();
        directory=project==null?s.schematicsDir():s.projectDir(project);
        root=graph=new AssemblyGraph();
        Node asset=graph.add(Op.SOURCE,source.getFileName().toString());
        asset.path=dev.vitruvius.editor.mc.LinkPaths.relativeLink(directory,source);
        selected=graph.add(Op.EDIT,"Paint").wire("geometry",asset);
        graph.output=graph.add(Op.OUTPUT,"Assembly Output").wire("geometry",selected).id;
        flag=graph.output; file=null; scope.clear(); cameras.clear(); parents.clear(); undo.clear(); redo.clear();
        name.set(source.getFileName().toString().replaceFirst("\\.litematic$","")+" assembly");
        document=new AssemblyIo.Lasm(name.get()); changed=true; dirty=true; tool="Inspect"; message="";
    }
    private List<Path> assets=List.of();
    private boolean library;
    public boolean previewReady() { return preview!=null && !changed; }
    public void openFile(Path target) {
        open=true;
        if (dirty) { message="Save your current graph before opening another assembly."; return; }
        try {
            var next=AssemblyIo.read(target);
            if (next.graph==null) throw new IOException("This assembly uses the scene hierarchy. Open it in the Scene window.");
            file=target.toAbsolutePath().normalize(); directory=file.getParent();
            document=next; root=graph=next.graph; scope.clear(); cameras.clear(); selected=graph.find(graph.output); flag=graph.output;
            name.set(next.name); undo.clear(); redo.clear(); dirty=false; changed=true; tool="Inspect"; message="";
            lastSaved=Files.readString(file);
        } catch (Exception e) { message=e.getMessage(); }
    }
    private void update(Runnable change) {
        undo.push(root.copy());
        while (undo.size()>60) undo.removeLast();
        redo.clear(); change.run(); dirty=true; changed=true;
    }
    private void history(boolean forward) {
        var from=forward?redo:undo; var to=forward?undo:redo;
        if (from.isEmpty()) return;
        to.push(root); root=from.pop(); graph=root;
        int depth=0;
        while (depth<scope.size()) {
            String next=scope.get(depth);
            Node group=graph.nodes.stream().filter(n->n.id.equals(next)).findFirst().orElse(null);
            if (group==null || group.assembly==null) break;
            graph=group.assembly; depth++;
        }
        while (scope.size()>depth) { scope.removeLast(); cameras.pop(); }
        String id=selected.id;
        selected=graph.nodes.stream().filter(n->n.id.equals(id)).findFirst().orElse(graph.find(graph.output));
        if (graph.nodes.stream().noneMatch(n->n.id.equals(flag))) flag=graph.output;
        changed=true; dirty=true;
    }
    public void key(EditorSession s,int key,int mods) {
        if ((mods & org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL)!=0) {
            if (key==org.lwjgl.glfw.GLFW.GLFW_KEY_Z) history((mods & org.lwjgl.glfw.GLFW.GLFW_MOD_SHIFT)!=0);
            if (key==org.lwjgl.glfw.GLFW.GLFW_KEY_S) safely(()->save(s));
        }
    }
    private interface Action { void run() throws Exception; }
    private void safely(Action action) {
        try { action.run(); } catch (Exception e) { message=Objects.toString(e.getMessage(),e.getClass().getSimpleName()); }
    }
    private Path target(String stem,String extension) throws IOException {
        if (stem.isBlank() || !ProjectLayout.safeName(stem).equals(stem)) throw new IOException("Choose a valid file name");
        return directory.resolve(stem+extension);
    }
    private void save(EditorSession session) throws IOException {
        Path target=target(name.get(),".lasm");
        if (Files.exists(target) && (!target.equals(file) || !Objects.equals(lastSaved,Files.readString(target))))
            throw new IOException("Name exists or changed on disk. Save under a new name.");
        document.name=name.get(); document.graph=root;
        AssemblyIo.write(document,target);
        file=target; lastSaved=Files.readString(file); dirty=false; session.reloadLinks(); message="Saved "+file.getFileName();
    }
    private void refresh() {
        if (changed) {
            if (pending!=null) pending.cancel(false);
            AssemblyGraph snapshot=root.copy(); String id=flag; Path base=directory; var path=List.copyOf(scope);
            pending=CompletableFuture.supplyAsync(()->evaluate(snapshot,path,base,id),WORKER);
            changed=false; preview=null; previewError="";
        }
        if (pending!=null && pending.isDone()) {
            try { preview=pending.join(); }
            catch (CompletionException e) { previewError=e.getCause().getMessage(); }
            pending=null;
        }
    }
    public void draw(EditorSession session) {
        if (directory==null) {
            var project=session.scene().activeProject();
            directory=project==null?session.schematicsDir():session.projectDir(project);
        }
        refresh();
        var vp=ImGui.getMainViewport();
        ImGui.setNextWindowPos(vp.getPosX(),vp.getPosY());
        ImGui.setNextWindowSize(vp.getSizeX(),vp.getSizeY());
        ImGui.setNextWindowBgAlpha(1);
        ImGui.begin("Assembly workbench",ImGuiWindowFlags.NoTitleBar|ImGuiWindowFlags.NoMove|ImGuiWindowFlags.NoResize|ImGuiWindowFlags.NoDocking);
        if (ImGui.button("Back to scene")) open=false;
        ImGui.sameLine(); ImGui.setNextItemWidth(150);
        if (ImGui.inputText("##assembly-name",name)) dirty=true;
        ImGui.sameLine(); if (ImGui.button("Save assembly")) safely(()->save(session));
        ImGui.sameLine(); if (ImGui.button("Open...")) { choices=session.listLasm(); ImGui.openPopup("Open assembly"); }
        if (ImGui.beginPopup("Open assembly")) {
            if (ImGui.menuItem("New empty assembly") && !dirty) newAssembly(session,false);
            if (ImGui.menuItem("New shelf example") && !dirty) newAssembly(session,true);
            if (dirty) ImGui.text("Save current edits before opening a new assembly.");
            ImGui.separator();
            for (Path p:choices) if (ImGui.selectable(p.toString())) { parents.clear(); openFile(p); }
            ImGui.endPopup();
        }
        ImGui.sameLine(); if (ImGui.button("Bake assembly...")) bakeDialog(root.output);
        ImGui.sameLine(); if (ImGui.button("Link to scene")) safely(()->{
            var project=session.scene().activeProject();
            if (project==null) throw new IOException("Open a project first");
            evaluate(root.output);
            save(session); session.linkAssembly(project.id(),file);
        });
        drawBake();
        if (!parents.isEmpty()) {
            if (ImGui.button("Parent assembly")) { Path p=parents.peek(); openFile(p); if (p.equals(file)) parents.pop(); }
            ImGui.sameLine();
        }
        if (!scope.isEmpty()) { if (ImGui.button("Up one assembly")) leave(); ImGui.sameLine(); }
        ImGui.text((dirty?"* ":"")+name.get()+"   /   "+scopeName()+"   /   "+graph.find(flag).name);
        float w=ImGui.getContentRegionAvailX(), top=Math.max(130,ImGui.getContentRegionAvailY()*.53f);
        ImGui.beginChild("##hierarchy",Math.max(100,w*.15f),top,true);
        ImGui.text("ASSEMBLIES");
        if (ImGui.selectable(name.get()+"##root",scope.isEmpty())) while (!scope.isEmpty()) leave();
        hierarchy(root,new ArrayList<>(),0);
        ImGui.endChild(); ImGui.sameLine();
        ImGui.beginChild("##solid",w*.52f,top,true);
        SolidView.Hit hit=view.draw(preview,Math.max(1,ImGui.getContentRegionAvailX()),Math.max(1,ImGui.getContentRegionAvailY()-24));
        if (!ImGui.isMouseDown(0)) { strokeActive=false; painted.clear(); }
        if (hit!=null && ImGui.isMouseClicked(0) && selected.op==Op.EDIT && !tool.equals("Inspect")) strokeActive=true;
        if (hit!=null && strokeActive) paint(hit);
        ImGui.text(!previewError.isEmpty()?previewError:preview==null?"Evaluating...":hit!=null?
                hit.block()+"   "+preview.blocks.get(hit.block()).state()+winner(hit.block()):
                preview.blocks.size()+" blocks   /   "+preview.regions.size()+" region boxes   /   "+preview.overlaps+" overlaps   /   RMB orbit   Wheel zoom");
        ImGui.endChild(); ImGui.sameLine();
        ImGui.beginChild("##inspector",0,top,true); inspector(); ImGui.endChild();
        if (ImGui.button("Add node")) ImGui.openPopup("Operators");
        if (ImGui.beginPopup("Operators")) {
            for (Op op:Op.values()) if (op!=Op.OUTPUT && (!op.name().endsWith("_INPUT") || !scope.isEmpty()) && ImGui.menuItem(label(op))) update(()->selected=graph.add(op,label(op)));
            ImGui.endPopup();
        }
        ImGui.sameLine();
        if (ImGui.button("Asset library")) safely(()->{
            library=!library;
            if (library) {
                var roots=new LinkedHashSet<Path>();
                roots.add(session.schematicsDir());
                roots.add(net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("heavymatica/presets"));
                List<Path> found=new ArrayList<>();
                for (Path base:roots) if (Files.isDirectory(base)) try (var files=Files.walk(base)) {
                    files.filter(Files::isRegularFile).filter(p->!p.toString().contains(".workbench"))
                         .filter(p->p.toString().endsWith(".litematic") || p.toString().endsWith(".lasm") || p.toString().endsWith(".heavymatic")).forEach(found::add);
                }
                found.sort(Comparator.naturalOrder()); assets=found;
            }
        });
        ImGui.sameLine(); if (ImGui.button("Undo")) history(false);
        ImGui.sameLine(); if (ImGui.button("Redo")) history(true);
        ImGui.sameLine(); if (ImGui.button("Preview Output")) { flag=graph.output; changed=true; tool="Inspect"; }
        ImGui.sameLine(); if (ImGui.button("Refresh sources")) changed=true;
        ImGui.sameLine(); ImGui.textWrapped(message);
        if (library) {
            ImGui.beginChild("##assembly-assets",Math.min(230,w*.25f),0,true);
            for (Path asset:assets) {
                ImGui.pushID(asset.toString());
                if (ImGui.selectable(asset.getFileName().toString())) addSource(asset);
                if (ImGui.beginDragDropSource()) {
                    ImGui.setDragDropPayload("ASSEMBLY_SOURCE",asset.toString());
                    ImGui.text(asset.getFileName().toString()); ImGui.endDragDropSource();
                }
                ImGui.popID();
            }
            ImGui.endChild(); ImGui.sameLine();
        }
        canvas();
        ImGui.end();
    }
    private void hierarchy(AssemblyGraph level,List<String> path,int depth) {
        for (Node node:level.nodes) if (node.assembly!=null) {
            path.add(node.id);
            if (ImGui.selectable("  ".repeat(depth+1)+node.name+"##tree"+node.id,scope.equals(path))) {
                while (!scope.isEmpty()) leave();
                for (String id:path) enter(graph.find(id));
            }
            hierarchy(node.assembly,path,depth+1);
            path.removeLast();
        }
    }
    private static String label(Op op) { return op.name().replace('_',' ').toLowerCase(Locale.ROOT); }
    private void addSource(Path asset) {
        update(()->{
            selected=graph.add(Op.SOURCE,asset.getFileName().toString());
            selected.path=dev.vitruvius.editor.mc.LinkPaths.relativeLink(directory,asset);
        });
    }
    private String scopeName() {
        AssemblyGraph level=root;
        List<String> names=new ArrayList<>();
        for (String id:scope) { Node n=level.find(id); names.add(n.name); level=n.assembly; }
        return names.isEmpty()?"Graph":String.join(" / ",names);
    }
    private void enter(Node n) {
        cameras.push(new Camera(panX,panY,selected.id,flag)); scope.add(n.id); graph=n.assembly;
        panX=14;panY=15;selected=graph.find(graph.output);flag=graph.output;changed=true;tool="Inspect";
    }
    private void leave() {
        scope.removeLast();graph=root;for (String id:scope) graph=graph.find(id).assembly;
        Camera camera=cameras.pop();panX=camera.x;panY=camera.y;selected=graph.find(camera.selected);flag=camera.flag;
        changed=true; tool="Inspect";
    }
    private static GraphEvaluator.Geometry evaluate(AssemblyGraph graph,List<String> scope,Path dir,String id) {
        GraphEvaluator evaluator=new GraphEvaluator(graph,new WorkbenchFiles(dir));
        for (String group:scope) { Node n=graph.find(group); evaluator=evaluator.child(n); graph=n.assembly; }
        return evaluator.geometry(id);
    }
    private GraphEvaluator.Geometry evaluate(String id) { return evaluate(root,id.equals(root.output)?List.of():scope,directory,id); }
    private void bakeDialog(String id) {
        safely(()->{
            bakeResult=evaluate(id); bakeId=id;
            exportName.set(ProjectLayout.safeName(id.equals(root.output)?name.get():selected.name));
            message="";
        });
    }
    private void drawBake() {
        if (bakeId==null) return;
        ImGui.openPopup("Bake output");
        if (!ImGui.beginPopupModal("Bake output")) return;
        ImGui.text("Source   "+(bakeId.equals(root.output)?root:graph).find(bakeId).name);
        ImGui.text(bakeResult.blocks.size()+" blocks   /   "+bakeResult.regions.size()+" role boxes");
        ImGui.inputText("File name",exportName);
        if (ImGui.button("Write .litematic")) safely(()->{
            Path p=target(exportName.get(),".litematic");
            if (Files.exists(p)) throw new IOException("Choose a new file name");
            WorkbenchFiles.bake(bakeResult,p); message="Wrote "+p; bakeId=null; ImGui.closeCurrentPopup();
        });
        ImGui.sameLine();
        if (ImGui.button("Write .heavymatic")) safely(()->{
            var geometry=bakeResult;
            if (geometry.regions.isEmpty()) throw new IOException("This output has no role volumes");
            Path p=target(exportName.get(),".heavymatic");
            Files.writeString(p,WorkbenchFiles.regionsJson(geometry,exportName.get()),StandardOpenOption.CREATE_NEW);
            message="Wrote "+p; bakeId=null; ImGui.closeCurrentPopup();
        });
        if (ImGui.button("Close")) { bakeId=null; ImGui.closeCurrentPopup(); }
        ImGui.textWrapped(message); ImGui.endPopup();
    }
    private void inspector() {
        Node n=selected;
        ImGui.text(n.name+"   /   "+label(n.op));
        string("Name",n.name,v->n.name=v);
        if (n.assembly!=null && ImGui.button("Enter assembly")) { enter(n); return; }
        if (n.op.type==Type.GEOMETRY) {
            if (ImGui.button("Flag preview")) { flag=n.id; changed=true; tool="Inspect"; }
            ImGui.sameLine(); if (ImGui.button("Bake this node...")) bakeDialog(n.id);
        }
        for (String socket:n.sockets()) {
            String id=n.inputs.get(socket);
            if (ImGui.beginCombo(n.socketLabel(socket)+"##"+socket,id==null?"Default":graph.find(id).name)) {
                if (ImGui.selectable("Disconnect")) update(()->n.inputs.remove(socket));
                for (Node source:graph.nodes) if (source!=n && !graph.dependsOn(source,n.id) && source.op.type==n.inputType(socket)
                        && ImGui.selectable(source.name+"##"+source.id)) update(()->n.wire(socket,source));
                ImGui.endCombo();
            }
        }
        if (n.op==Op.MERGE && n.inputs.containsKey("upper") && n.inputs.containsKey("lower") && ImGui.button("Swap priority"))
            update(()->{String upper=n.inputs.get("upper"); n.inputs.put("upper",n.inputs.get("lower")); n.inputs.put("lower",upper);});
        if (n.op==Op.NUMBER || n.op==Op.ADD || n.op==Op.MULTIPLY || n.op==Op.SUBTRACT || n.op==Op.DIVIDE || n.op==Op.SURFACE)
            integer("Value",n.value,v->n.value=v);
        if (n.op==Op.ARRAY || n.op==Op.SCATTER) integer("Count",n.count,v->n.count=v);
        if (n.op==Op.SCATTER) integer("Seed",n.seed,v->n.seed=v);
        if (n.op==Op.COMPONENT || n.op==Op.SURFACE) integer("Axis (0 X, 1 Y, 2 Z)",n.axis,v->n.axis=Math.clamp(v,0,2));
        if (n.op==Op.TRANSFORM) integer("Quarter turns",n.turns,v->n.turns=v);
        if (n.op==Op.ARRAY || n.op==Op.TRANSFORM || n.op==Op.VECTOR) {
            int[] xyz={n.vector.x(),n.vector.y(),n.vector.z()};
            if (ImGui.inputInt3("XYZ",xyz)) update(()->n.vector=new Vec3i(xyz[0],xyz[1],xyz[2]));
        }
        if (n.op==Op.BOUNDS && ImGui.beginCombo("Measure",n.measure)) {
            for (String mode:List.of("min","max","size")) if (ImGui.selectable(mode)) update(()->n.measure=mode);
            ImGui.endCombo();
        }
        if (n.op==Op.BLOCK) string("Block state",n.block,v->n.block=v);
        if (n.op==Op.SOURCE) {
            string("Asset path",n.path,v->n.path=v);
            if (n.path.endsWith(".lasm") && ImGui.button("Enter assembly")) {
                Path parent=file, child=directory.resolve(n.path).normalize();
                openFile(child); if (parent!=null && child.equals(file)) parents.push(parent);
            }
        }
        if (n.op==Op.EDIT) {
            ImString b=new ImString(brush,256); if (ImGui.inputText("Brush block",b)) brush=b.get();
            if (ImGui.beginCombo("Tool",tool)) {
                for (String m:List.of("Inspect","Add","Replace","Erase")) if (ImGui.selectable(m)) {tool=m;flag=n.id;changed=true;}
                ImGui.endCombo();
            }
            if (ImGui.button("Place at origin")) safely(()->stroke(Vec3i.ZERO,brush));
        }
        if (n.op!=Op.OUTPUT && ImGui.button("Remove node")) update(()->{
            graph.nodes.remove(n); for (Node other:graph.nodes) other.inputs.values().removeIf(n.id::equals);
            if (n.parameter() && !scope.isEmpty()) {
                AssemblyGraph parent=root;
                for (int i=0;i<scope.size()-1;i++) parent=parent.find(scope.get(i)).assembly;
                parent.find(scope.getLast()).inputs.remove(n.id);
            }
            selected=graph.find(graph.output); if (flag.equals(n.id)) flag=graph.output;
        });
    }
    private void string(String label,String current,java.util.function.Consumer<String> setter) {
        ImString field=new ImString(current,512);
        if (ImGui.inputText(label,field)) update(()->setter.accept(field.get()));
    }
    private void integer(String label,int value,java.util.function.IntConsumer setter) {
        imgui.type.ImInt field=new imgui.type.ImInt(value);
        if (ImGui.inputInt(label,field)) update(()->setter.accept(field.get()));
    }
    private void stroke(Vec3i p,String block) {
        if (!block.isEmpty() && BlockParsing.error(block)!=null) throw new IllegalArgumentException("Invalid brush block");
        update(()->selected.edits.add(new Stroke(p,block)));
    }
    private void paint(SolidView.Hit hit) {
        if (selected.op!=Op.EDIT || !flag.equals(selected.id) || tool.equals("Inspect") || painted.contains(hit.block())) return;
        Vec3i p=tool.equals("Add")?hit.block().add(hit.normal()):hit.block();
        if (painted.contains(p)) return;
        safely(()->{
            String block=tool.equals("Erase")?"":brush;
            if (painted.isEmpty()) stroke(p,block);
            else { selected.edits.add(new Stroke(p,block)); dirty=true;changed=true; }
            painted.add(p);painted.add(hit.block());
        });
    }
    private String winner(Vec3i block) {
        if (preview==null) return "";
        String owner=preview.winners.get(block);
        return owner==null?"":"   /   "+owner;
    }
    private void canvas() {
        ImGui.beginChild("##graph",0,0,true,ImGuiWindowFlags.NoScrollbar|ImGuiWindowFlags.NoScrollWithMouse);
        if (ImGui.isWindowHovered() && ImGui.isMouseDragging(2)) {
            var d=ImGui.getIO().getMouseDelta(); panX+=d.x; panY+=d.y;
        }
        float x=ImGui.getWindowPosX()+panX, y=ImGui.getWindowPosY()+panY;
        var dl=ImGui.getWindowDrawList();
        for (Node n:graph.nodes) for (var wire:n.inputs.entrySet()) {
            Node src=graph.find(wire.getValue());
            float ax=x+src.canvasX+151,ay=y+src.canvasY+14;
            float bx=x+n.canvasX+6,by=y+n.canvasY+38+n.sockets().indexOf(wire.getKey())*18;
            dl.addBezierCubic(ax,ay,ax+42,ay,bx-42,by,bx,by,Ui.c(MubTheme.ACCENT),2);
        }
        for (Node n:graph.nodes) {
            float nx=x+n.canvasX,ny=y+n.canvasY;
            float height=30+n.sockets().size()*18;
            dl.addRectFilled(nx,ny,nx+158,ny+height,Ui.c(MubTheme.PANEL2));
            dl.addRect(nx,ny,nx+158,ny+height,Ui.c(n==selected?MubTheme.ACCENT:MubTheme.LINE));
            ImGui.setCursorScreenPos(nx,ny);
            ImGui.invisibleButton(n.id,140,26);
            if (ImGui.isItemClicked()) {selected=n;tool="Inspect";}
            if (n.assembly!=null && ImGui.isItemHovered() && ImGui.isMouseDoubleClicked(0)) {enter(n); break;}
            if (ImGui.isItemActive() && ImGui.isMouseDragging(0)) {
                var d=ImGui.getIO().getMouseDelta(); n.canvasX+=d.x; n.canvasY+=d.y; dirty=true;
            }
            dl.pushClipRect(nx,ny,nx+138,ny+27,true);
            dl.addText(nx+8,ny+6,Ui.c(flag.equals(n.id)?MubTheme.OK:MubTheme.FG),n.name);
            dl.popClipRect();
            if (n.op!=Op.OUTPUT) {
                ImGui.setCursorScreenPos(nx+141,ny+2);
                ImGui.invisibleButton("out"+n.id,17,24);
                dl.addCircleFilled(nx+151,ny+14,4,Ui.c(MubTheme.ACCENT));
                if (ImGui.beginDragDropSource()) {
                    ImGui.setDragDropPayload("ASSEMBLY_WIRE",n.id);
                    ImGui.text(n.name+" / "+n.op.type.name()); ImGui.endDragDropSource();
                }
            }
            int index=0;
            for (String socket:n.sockets()) {
                float rowY=ny+29+18*index++;
                dl.addCircleFilled(nx+6,rowY+9,3,Ui.c(n.inputs.containsKey(socket)?MubTheme.ACCENT:MubTheme.GUTTER));
                dl.addText(nx+17,rowY,Ui.c(MubTheme.DIM),n.socketLabel(socket));
                ImGui.setCursorScreenPos(nx,rowY);
                ImGui.invisibleButton("in"+n.id+socket,152,17);
                if (ImGui.beginDragDropTarget()) {
                    Object payload=ImGui.acceptDragDropPayload("ASSEMBLY_WIRE");
                    if (payload instanceof String id) {
                        Node from=graph.find(id);
                        if (graph.dependsOn(from,n.id)) message="That wire would create a cycle.";
                        else if (from.op.type!=n.inputType(socket)) message="This input needs "+n.inputType(socket);
                        else update(()->n.wire(socket,from));
                    }
                    ImGui.endDragDropTarget();
                }
            }
        }
        ImGui.endChild();
        if (ImGui.beginDragDropTarget()) {
            Object path=ImGui.acceptDragDropPayload("ASSEMBLY_SOURCE");
            if (path instanceof String p) addSource(Path.of(p));
            ImGui.endDragDropTarget();
        }
    }
}
