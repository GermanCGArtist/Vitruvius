package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.io.*;
import dev.vitruvius.editor.ui.Keymap;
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
    private final NodeEditor nodes=new NodeEditor(this);
    private AssemblyGraph graph=AssemblyGraph.shelf();
    private AssemblyGraph root=graph;
    private final List<String> scope=new ArrayList<>();
    private record Camera(float x,float y,float zoom,String selected,String flag,Set<String> picked) {}
    private final Deque<Camera> cameras=new ArrayDeque<>();
    private Node selected=graph.nodes.stream().filter(n->n.name.equals("Rows")).findFirst().orElseThrow();
    private String flag=graph.output, message="", brush="minecraft:oak_planks", tool="Inspect", bakeId;
    private final ImString name=new ImString("Shelving",128), exportName=new ImString(128);
    private Path file, directory;
    private AssemblyIo.Lasm document=new AssemblyIo.Lasm("Shelving");
    private final Deque<AssemblyGraph> undo=new ArrayDeque<>(), redo=new ArrayDeque<>();
    private boolean dirty, changed=true;
    private boolean strokeActive, showInspector=true;
    private final Set<Vec3i> painted=new HashSet<>();
    private GraphEvaluator.Geometry preview;
    private String previewError="";
    private static final ExecutorService WORKER=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"vitruvius-assembly-preview");t.setDaemon(true);return t;});
    private CompletableFuture<GraphEvaluator.Geometry> pending;
    private List<Path> choices=List.of();
    private final Deque<Path> parents=new ArrayDeque<>();
    private String lastSaved;
    private GraphEvaluator.Geometry bakeResult;
    private List<Path> assets=List.of();
    private boolean library;
    private EditorSession session;
    /** Keys arrive between frames: they run at the start of the next frame, in the panel the pointer was over. */
    private final Deque<int[]> keys=new ArrayDeque<>();
    private Keymap.Lookup lookup=Keymap.DEFAULT_LOOKUP;
    private enum Area { NONE, GRAPH, VIEW }
    private Area area=Area.NONE;

    { nodes.select(selected); }

    // ------------------------------------------------------------------ for the node editor

    AssemblyGraph graph() { return graph; }
    Node active() { return selected; }
    void setActive(Node n) { if (n!=null) { selected=n; tool="Inspect"; } }
    boolean flagged(Node n) { return n.id.equals(flag); }
    boolean inSubnet() { return !scope.isEmpty(); }
    void message(String text) { message=text; }
    void showLibrary() { if (!library) toggleLibrary(); }
    void bake(Node n) { bakeDialog(n.id); }
    void preview(Node n) {
        if (n.op.type!=Type.GEOMETRY) { message=n.name+" makes "+n.op.type.name().toLowerCase(Locale.ROOT)+", not geometry"; return; }
        if (!flag.equals(n.id)) { flag=n.id; changed=true; view.fit(); }
        tool="Inspect";
    }
    /** Double click or Tab: step into an assembly node, or open a linked .lasm. */
    void openNode(Node n) {
        if (n.assembly!=null) enter(n);
        else if (n.op==Op.SOURCE && n.path.endsWith(".lasm")) openLinked(n);
    }
    void toggleGroup() {
        if (selected!=null && selected.assembly!=null) enter(selected);
        else if (!scope.isEmpty()) leave();
    }
    void leaveGroup() { if (!scope.isEmpty()) leave(); }

    /** An undoable graph change; on an error nothing changes and the message says why. */
    void edit(String what,Runnable change) {
        AssemblyGraph before=root.copy();
        try { change.run(); }
        catch (RuntimeException e) {
            restore(before);
            message=what+": "+Objects.toString(e.getMessage(),e.getClass().getSimpleName());
            return;
        }
        undo.push(before); while (undo.size()>60) undo.removeLast();
        redo.clear(); dirty=true; changed=true;
        if (graph.nodes.stream().noneMatch(n->n.id.equals(flag))) flag=graph.output;
        if (!graph.nodes.contains(selected)) selected=graph.find(graph.output);
    }
    /** Records the graph for undo before a move (node positions do not change the preview). */
    void snapshot() {
        undo.push(root.copy()); while (undo.size()>60) undo.removeLast();
        redo.clear(); dirty=true;
    }
    void layoutEdit(Runnable change) { snapshot(); change.run(); }
    void removeNodes(List<Node> doomed) {
        if (doomed.isEmpty()) return;
        edit("Delete",()->{
            GraphEdits.remove(graph,doomed);
            if (!scope.isEmpty()) {                                          // removed inputs leave the parent's assembly node too
                AssemblyGraph parent=root;
                for (int i=0;i<scope.size()-1;i++) parent=parent.find(scope.get(i)).assembly;
                Node owner=parent.find(scope.getLast());
                for (Node n:doomed) if (n.parameter()) owner.inputs.remove(n.id);
            }
        });
    }

    // ------------------------------------------------------------------ self-test hooks (EditorSelfTest)

    /** The preview camera as text: it must not change when the model does. */
    public String selfTestViewState() { return view.state(); }
    /** Moves the published geometry up 6 blocks through a new Transform node (the model's bounds change). */
    public void selfTestMoveOutput() {
        edit("Move",()->{
            Node out=graph.find(graph.output);
            Node src=graph.find(out.inputs.get("geometry"));
            Node move=graph.add(Op.TRANSFORM,"Lift").wire("geometry",src);
            move.vector=new Vec3i(0,6,0);
            out.wire("geometry",move);
            move.canvasX=out.canvasX; move.canvasY=out.canvasY; out.canvasY+=GraphEdits.ROW;
        });
    }
    /** A key as if the pointer were over the node graph. */
    public void selfTestGraphKey(int key,int mods) { area=Area.GRAPH; keys.add(new int[]{key,mods}); }
    /** Every wire runs downwards (inputs on top, outputs at the bottom). */
    public boolean selfTestFlowsDown() {
        for (Node n:graph.nodes) for (String src:n.inputs.values()) if (GraphEdits.outputY(graph.find(src))>n.canvasY) return false;
        return true;
    }
    public long selfTestCollapsed() { return graph.nodes.stream().filter(n->n.collapsed).count(); }
    public int selfTestNodes() { return graph.nodes.size(); }

    // ------------------------------------------------------------------ documents

    private void newAssembly(EditorSession session,boolean example) {
        var project=session.scene().activeProject();
        directory=project==null?session.schematicsDir():session.projectDir(project);
        root=graph=example?AssemblyGraph.shelf():new AssemblyGraph();
        if (!example) {
            Node edit=graph.add(Op.EDIT,"Paint");
            Node out=graph.add(Op.OUTPUT,"Assembly Output").wire("geometry",edit);
            graph.output=out.id;
            GraphEdits.arrange(graph);
        }
        name.set(example?"Shelving":"Assembly");
        document=new AssemblyIo.Lasm(name.get()); file=null; lastSaved=null;
        selected=graph.nodes.getFirst(); flag=graph.output; changed=true; dirty=false;
        undo.clear(); redo.clear(); scope.clear(); cameras.clear(); parents.clear();
        tool="Inspect"; message="";
        reset();
    }
    private void reset() { nodes.select(selected); nodes.frame(); view.fit(); }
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
        GraphEdits.arrange(graph);
        flag=graph.output; file=null; scope.clear(); cameras.clear(); parents.clear(); undo.clear(); redo.clear();
        name.set(source.getFileName().toString().replaceFirst("\\.litematic$","")+" assembly");
        document=new AssemblyIo.Lasm(name.get()); changed=true; dirty=true; tool="Inspect"; message="";
        reset();
    }
    public boolean previewReady() { return preview!=null && !changed && pending==null; }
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
            relayoutLegacy(root);
            reset();
        } catch (Exception e) { message=e.getMessage(); }
    }
    /** Graphs saved before the vertical layout flowed left to right: lay them out top to bottom once. */
    private static void relayoutLegacy(AssemblyGraph g) {
        if (g.layout==null) GraphEdits.arrange(g);
        for (Node n:g.nodes) if (n.assembly!=null) relayoutLegacy(n.assembly);
    }
    private void openLinked(Node n) {
        Path parent=file, child=directory.resolve(n.path).normalize();
        openFile(child); if (parent!=null && child.equals(file)) parents.push(parent);
    }

    // ------------------------------------------------------------------ undo

    /** Puts a whole graph back and finds the open level, the active node and the flag again by id. */
    private void restore(AssemblyGraph next) {
        root=next; graph=root;
        int depth=0;
        while (depth<scope.size()) {
            String id=scope.get(depth);
            Node group=graph.nodes.stream().filter(n->n.id.equals(id)).findFirst().orElse(null);
            if (group==null || group.assembly==null) break;
            graph=group.assembly; depth++;
        }
        while (scope.size()>depth) { scope.removeLast(); cameras.pop(); }
        String id=selected.id;
        selected=graph.nodes.stream().filter(n->n.id.equals(id)).findFirst().orElse(graph.find(graph.output));
        if (graph.nodes.stream().noneMatch(n->n.id.equals(flag))) flag=graph.output;
    }
    private void history(boolean forward) {
        var from=forward?redo:undo; var to=forward?undo:redo;
        if (from.isEmpty()) return;
        to.push(root); restore(from.pop());
        changed=true; dirty=true;
    }

    // ------------------------------------------------------------------ keys

    public void key(EditorSession s,int key,int mods) { key(s,key,mods,Keymap.DEFAULT_LOOKUP); }
    public void key(EditorSession s,int key,int mods,Keymap.Lookup keys) {
        lookup=keys;
        if (keys.matches("undo",key,mods)) { history(false); return; }
        if (keys.matches("redo",key,mods) || keys.matches("redo.alt",key,mods)) { history(true); return; }
        if (keys.matches("save",key,mods)) { safely(()->save(s)); return; }
        this.keys.add(new int[]{key,mods});
    }
    private static final List<String> VIEW_KEYS=List.of("view.front","view.back","view.right","view.left","view.top","view.bottom",
            "view.flip","view.orbit.left","view.orbit.right","view.orbit.up","view.orbit.down");
    private void runKeys() {
        while (!keys.isEmpty()) {
            int[] k=keys.poll(); int key=k[0], mods=k[1];
            if (bakeId!=null) continue;                                       // the bake dialog is modal
            if (area==Area.GRAPH && nodes.key(key,mods,lookup)) continue;
            if (area==Area.VIEW) {
                if (lookup.matches("frame.all",key,mods) || lookup.matches("frame.alt",key,mods) || lookup.matches("frame",key,mods)) { view.fit(); continue; }
                String id=VIEW_KEYS.stream().filter(v->lookup.matches(v,key,mods)).findFirst().orElse(null);
                if (id!=null) { view.view(id); continue; }
            }
            if (lookup.matches("panel.properties",key,mods)) showInspector=!showInspector;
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
        GraphEdits.markVertical(root);
        document.name=name.get(); document.graph=root;
        AssemblyIo.write(document,target);
        file=target; lastSaved=Files.readString(file); dirty=false; session.reloadLinks(); message="Saved "+file.getFileName();
    }
    private void refresh() {
        if (changed) {
            if (pending!=null) pending.cancel(false);
            AssemblyGraph snapshot=root.copy(); String id=flag; Path base=directory; var path=List.copyOf(scope);
            pending=CompletableFuture.supplyAsync(()->evaluate(snapshot,path,base,id),WORKER);
            changed=false; previewError="";                                  // the last preview stays up until the new one is ready
        }
        if (pending!=null && pending.isDone()) {
            try { preview=pending.join(); }
            catch (CompletionException e) { previewError=e.getCause().getMessage(); }
            catch (CancellationException ignored) { }
            pending=null;
        }
    }

    // ------------------------------------------------------------------ drawing

    public void draw(EditorSession session) {
        this.session=session;
        if (directory==null) {
            var project=session.scene().activeProject();
            directory=project==null?session.schematicsDir():session.projectDir(project);
        }
        runKeys();
        refresh();
        var vp=ImGui.getMainViewport();
        ImGui.setNextWindowPos(vp.getPosX(),vp.getPosY());
        ImGui.setNextWindowSize(vp.getSizeX(),vp.getSizeY());
        ImGui.setNextWindowBgAlpha(1);
        ImGui.begin("Assembly workbench",ImGuiWindowFlags.NoTitleBar|ImGuiWindowFlags.NoMove|ImGuiWindowFlags.NoResize|ImGuiWindowFlags.NoDocking);
        toolbar(session);
        drawBake();

        float w=ImGui.getContentRegionAvailX(), h=ImGui.getContentRegionAvailY();
        float side=library?Math.min(240,w*.2f):Math.min(180,w*.14f);
        ImGui.beginChild("##side",side,h,true);
        ImGui.textDisabled("ASSEMBLIES");
        if (ImGui.selectable(name.get()+"##root",scope.isEmpty())) while (!scope.isEmpty()) leave();
        hierarchy(root,new ArrayList<>(),0);
        if (library) {
            ImGui.separator();
            ImGui.textDisabled("ASSET LIBRARY");
            ImGui.textWrapped("Drag into the graph, or click to add.");
            for (Path asset:assets) {
                ImGui.pushID(asset.toString());
                if (ImGui.selectable(asset.getFileName().toString())) { Node n=addSource(asset); if (n!=null) nodes.select(n); }
                if (ImGui.beginDragDropSource()) {
                    ImGui.setDragDropPayload("ASSEMBLY_SOURCE",asset.toString());
                    ImGui.text(asset.getFileName().toString()); ImGui.endDragDropSource();
                }
                ImGui.popID();
            }
        }
        ImGui.endChild(); ImGui.sameLine();

        float rest=ImGui.getContentRegionAvailX();
        float graphW=Math.max(200,rest*.5f);
        nodes.draw(graphW,h);
        ImGui.sameLine();

        ImGui.beginGroup();
        float viewH=showInspector?Math.max(120,h*.58f):h;
        ImGui.beginChild("##solid",0,viewH,true,ImGuiWindowFlags.NoScrollbar|ImGuiWindowFlags.NoScrollWithMouse);
        SolidView.Hit hit=view.draw(preview,Math.max(1,ImGui.getContentRegionAvailX()),Math.max(1,ImGui.getContentRegionAvailY()-ImGui.getFrameHeightWithSpacing()));
        if (!ImGui.isMouseDown(0)) { strokeActive=false; painted.clear(); }
        if (hit!=null && ImGui.isMouseClicked(0) && selected.op==Op.EDIT && !tool.equals("Inspect")) strokeActive=true;
        if (hit!=null && strokeActive) paint(hit);
        String status=!previewError.isEmpty()?previewError:preview==null?"Evaluating...":hit!=null && preview.blocks.containsKey(hit.block())?
                hit.block()+"   "+preview.blocks.get(hit.block()).state()+winner(hit.block()):
                preview.blocks.size()+" blocks   /   "+preview.regions.size()+" region boxes   /   "+preview.overlaps+" overlaps"
                        +(pending!=null?"   /   updating...":"")+"   /   MMB orbit   Shift MMB pan   Wheel zoom   Home frame   Numpad views";
        ImGui.textDisabled(status);
        ImGui.endChild();
        area=nodes.hovered?Area.GRAPH:view.hovered?Area.VIEW:Area.NONE;
        if (showInspector) { ImGui.beginChild("##inspector",0,0,true); inspector(); ImGui.endChild(); }
        ImGui.endGroup();
        ImGui.end();
    }

    private void toolbar(EditorSession session) {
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
        ImGui.sameLine(); ImGui.textDisabled("|");
        ImGui.sameLine(); if (ImGui.button("Asset library")) toggleLibrary();
        ImGui.sameLine(); if (ImGui.button("Arrange")) layoutEdit(()->{ GraphEdits.arrange(graph); nodes.frame(); });
        ImGui.sameLine(); if (ImGui.button("Undo")) history(false);
        ImGui.sameLine(); if (ImGui.button("Redo")) history(true);
        ImGui.sameLine(); if (ImGui.button("Preview output")) preview(graph.find(graph.output));
        ImGui.sameLine(); if (ImGui.button("Refresh sources")) changed=true;
        ImGui.sameLine(); if (ImGui.button(showInspector?"Hide inspector":"Show inspector")) showInspector=!showInspector;
        if (!parents.isEmpty()) {
            ImGui.sameLine();
            if (ImGui.button("Parent assembly")) { Path p=parents.peek(); openFile(p); if (p.equals(file)) parents.pop(); }
        }
        if (!scope.isEmpty()) { ImGui.sameLine(); if (ImGui.button("Up one assembly")) leave(); }
        ImGui.text((dirty?"* ":"")+name.get()+"   /   "+scopeName()+"   /   preview: "+graph.find(flag).name);
        if (!message.isEmpty()) { ImGui.sameLine(); ImGui.textColored(MubThemeColors.WARN,message); }
    }

    /** ImGui colours for text (ImGui wants float RGBA here). */
    private static final class MubThemeColors {
        static final ImVec4 WARN=rgba(dev.liskov.ui.theme.MubTheme.WARN);
        private static ImVec4 rgba(int rgb) { return new ImVec4(((rgb>>16)&255)/255f,((rgb>>8)&255)/255f,(rgb&255)/255f,1); }
    }

    private void toggleLibrary() {
        safely(()->{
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
    static String label(Op op) { return op.name().replace('_',' ').toLowerCase(Locale.ROOT); }
    /** A new node's name: "Align top", "Geometry input". */
    static String title(Op op) { String l=label(op); return Character.toUpperCase(l.charAt(0))+l.substring(1); }
    Node addSource(Path asset) {
        Node[] made={null};
        edit("Add source",()->{
            made[0]=graph.add(Op.SOURCE,asset.getFileName().toString());
            made[0].path=dev.vitruvius.editor.mc.LinkPaths.relativeLink(directory,asset);
            selected=made[0];
        });
        return made[0];
    }
    private String scopeName() {
        AssemblyGraph level=root;
        List<String> names=new ArrayList<>();
        for (String id:scope) { Node n=level.find(id); names.add(n.name); level=n.assembly; }
        return names.isEmpty()?"Graph":String.join(" / ",names);
    }
    private void enter(Node n) {
        cameras.push(new Camera(nodes.panX,nodes.panY,nodes.zoom,selected.id,flag,Set.copyOf(nodes.picked))); scope.add(n.id); graph=n.assembly;
        selected=graph.find(graph.output);flag=graph.output;changed=true;tool="Inspect";
        nodes.select(selected); nodes.frame(); view.fit();
    }
    private void leave() {
        scope.removeLast();graph=root;for (String id:scope) graph=graph.find(id).assembly;
        Camera camera=cameras.pop();
        nodes.panX=camera.x;nodes.panY=camera.y;nodes.zoom=camera.zoom;
        selected=graph.nodes.stream().filter(n->n.id.equals(camera.selected)).findFirst().orElse(graph.find(graph.output));
        flag=graph.nodes.stream().anyMatch(n->n.id.equals(camera.flag))?camera.flag:graph.output;
        nodes.picked.clear(); nodes.picked.addAll(camera.picked);
        changed=true; tool="Inspect"; view.fit();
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
        if (nodes.picked.size()>1) { ImGui.sameLine(); ImGui.textDisabled("("+nodes.picked.size()+" selected)"); }
        string("Name",n.name,v->n.name=v);
        if (n.assembly!=null && ImGui.button("Enter assembly (Tab)")) { enter(n); return; }
        if (n.op.type==Type.GEOMETRY) {
            if (ImGui.button(flag.equals(n.id)?"Previewing":"Preview (Ctrl Shift click)")) preview(n);
            ImGui.sameLine(); if (ImGui.button("Bake this node...")) bakeDialog(n.id);
        }
        for (String socket:n.sockets()) {
            String id=n.inputs.get(socket);
            if (ImGui.beginCombo(n.socketLabel(socket)+"##"+socket,id==null?"Default":graph.find(id).name)) {
                if (ImGui.selectable("Disconnect")) edit("Disconnect",()->n.inputs.remove(socket));
                for (Node source:graph.nodes) if (source!=n && source.op!=Op.OUTPUT && !graph.dependsOn(source,n.id) && source.op.type==n.inputType(socket)
                        && ImGui.selectable(source.name+"##"+source.id)) edit("Connect",()->n.wire(socket,source));
                ImGui.endCombo();
            }
        }
        if (n.op==Op.MERGE && n.inputs.containsKey("upper") && n.inputs.containsKey("lower") && ImGui.button("Swap priority"))
            edit("Swap priority",()->{String upper=n.inputs.get("upper"); n.inputs.put("upper",n.inputs.get("lower")); n.inputs.put("lower",upper);});
        if (n.op==Op.NUMBER || n.op==Op.ADD || n.op==Op.MULTIPLY || n.op==Op.SUBTRACT || n.op==Op.DIVIDE || n.op==Op.SURFACE)
            integer("Value",n.value,v->n.value=v);
        if (n.op==Op.ARRAY || n.op==Op.SCATTER) integer("Count",n.count,v->n.count=v);
        if (n.op==Op.SCATTER) integer("Seed",n.seed,v->n.seed=v);
        if (n.op==Op.COMPONENT || n.op==Op.SURFACE) integer("Axis (0 X, 1 Y, 2 Z)",n.axis,v->n.axis=Math.clamp(v,0,2));
        if (n.op==Op.TRANSFORM) integer("Quarter turns",n.turns,v->n.turns=v);
        if (n.op==Op.ARRAY || n.op==Op.TRANSFORM || n.op==Op.VECTOR) {
            int[] xyz={n.vector.x(),n.vector.y(),n.vector.z()};
            if (ImGui.inputInt3("XYZ",xyz)) edit("Vector",()->n.vector=new Vec3i(xyz[0],xyz[1],xyz[2]));
        }
        if (n.op==Op.BOUNDS && ImGui.beginCombo("Measure",n.measure)) {
            for (String mode:List.of("min","max","size")) if (ImGui.selectable(mode)) edit("Measure",()->n.measure=mode);
            ImGui.endCombo();
        }
        if (n.op==Op.BLOCK) string("Block state",n.block,v->n.block=v);
        if (n.op==Op.SOURCE) {
            string("Asset path",n.path,v->n.path=v);
            if (n.path.endsWith(".lasm") && ImGui.button("Enter assembly")) openLinked(n);
        }
        if (n.op==Op.EDIT) {
            ImString b=new ImString(brush,256); if (ImGui.inputText("Brush block",b)) brush=b.get();
            if (ImGui.beginCombo("Tool",tool)) {
                for (String m:List.of("Inspect","Add","Replace","Erase")) if (ImGui.selectable(m)) {tool=m; if (!flag.equals(n.id)) { flag=n.id; changed=true; }}
                ImGui.endCombo();
            }
            if (ImGui.button("Place at origin")) safely(()->stroke(Vec3i.ZERO,brush));
        }
        if (n.op!=Op.OUTPUT && ImGui.button("Remove node (X)")) removeNodes(List.of(n));
    }
    private void string(String label,String current,java.util.function.Consumer<String> setter) {
        ImString field=new ImString(current,512);
        if (ImGui.inputText(label,field)) edit(label,()->setter.accept(field.get()));
    }
    private void integer(String label,int value,java.util.function.IntConsumer setter) {
        imgui.type.ImInt field=new imgui.type.ImInt(value);
        if (ImGui.inputInt(label,field)) edit(label,()->setter.accept(field.get()));
    }
    private void stroke(Vec3i p,String block) {
        if (!block.isEmpty() && BlockParsing.error(block)!=null) throw new IllegalArgumentException("Invalid brush block");
        edit("Paint",()->selected.edits.add(new Stroke(p,block)));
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
}
