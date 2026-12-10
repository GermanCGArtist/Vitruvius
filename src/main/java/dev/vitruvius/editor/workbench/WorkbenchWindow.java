package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.assets.AssetBrowserWindow;
import dev.vitruvius.editor.mc.LinkPaths;
import dev.vitruvius.editor.view.EditorIcons;
import dev.vitruvius.editor.view.ShapeWindow;
import dev.vitruvius.editor.view.Ui;
import dev.vitruvius.shape.ShapeSpec;
import dev.vitruvius.shape.ShapeType;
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
    private final BlockBrowser blockBrowser=new BlockBrowser();
    private static final List<String> ROTATIONS=List.of("0","90","180","270");
    private AssemblyGraph graph=emptyGraph();
    private AssemblyGraph root=graph;
    private final List<String> scope=new ArrayList<>();
    private record Camera(float x,float y,float zoom,String selected,String flag,Set<String> picked) {}
    private final Deque<Camera> cameras=new ArrayDeque<>();
    private Node selected=graph.nodes.getFirst();
    private String flag=graph.output, message="", brush="minecraft:oak_planks", tool="Inspect", bakeId;
    private final ImString name=new ImString("Assembly",128), exportName=new ImString(128);
    private Path file, directory;
    private AssemblyIo.Lasm document=new AssemblyIo.Lasm("Assembly");
    private final Deque<AssemblyGraph> undo=new ArrayDeque<>(), redo=new ArrayDeque<>();
    private boolean dirty, changed=true;
    private boolean strokeActive, showInspector=true, fitOnPreviewArrival, navLoaded;
    private final Set<Vec3i> painted=new HashSet<>();
    private GraphEvaluator.Geometry preview;
    private String previewError="";
    private static final ExecutorService WORKER=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"vitruvius-assembly-preview");t.setDaemon(true);return t;});
    private CompletableFuture<Evaluation> pending;
    /** A preview run: the geometry or why it failed, and the selected node's expression values. */
    private record Evaluation(GraphEvaluator.Geometry geometry,String error,String node,Map<String,String> values) {}
    /** The node the expression values below belong to, and those values ("12" or "error: ..."), by parameter key. */
    private String expressionNode;
    private Map<String,String> expressionValues=Map.of();
    /** A parameter copied with "Copy parameter", for "Paste relative reference". */
    private record CopiedParam(String node,String key) {}
    private CopiedParam copiedParam;
    /** Text of the expression field being typed in; the others show the stored expression. */
    private final ImString expressionDraft=new ImString(1024);
    private String expressionEditing;
    private List<Path> choices=List.of();
    private final Deque<Path> parents=new ArrayDeque<>();
    private String lastSaved;
    private GraphEvaluator.Geometry bakeResult;
    private List<Path> assets=List.of();
    private List<Path> groups=List.of();
    private final ImString assetFilter=new ImString(128), openPath=new ImString(2048), saveName=new ImString(128);
    private final WorkbenchFolder saveFolder=new WorkbenchFolder(), bakeFolder=new WorkbenchFolder();
    private boolean library, groupsTab, saveRequest, saveDialogOpen, linkAfterSave, documentDialogOpen;
    private Boolean newRequest;
    private Path openRequest;
    private boolean numericEdited;
    private long lastNumericChange;
    private static final long NUMERIC_PREVIEW_DELAY = TimeUnit.MILLISECONDS.toNanos(75);
    private float viewerFraction=.54f, parameterFraction=.36f;
    private int thumbnailRevision;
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
    void graphUpdated() { dirty=true; changed=true; }
    void showLibrary() { if (!library) toggleLibrary(); }
    void bake(Node n) { bakeDialog(n.id); }
    void preview(Node n) {
        if (n.type()!=Type.GEOMETRY) { message=n.name+" makes "+n.type().name().toLowerCase(Locale.ROOT)+", not geometry"; return; }
        if (!flag.equals(n.id)) { flag=n.id; changed=true; fitOnPreviewArrival=true; }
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
        try { change.run(); cleanGroupInputs(); }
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
    /** Renames a node and rewrites the ch() references that reach it by name. Run inside an edit. */
    void rename(Node n,String name) {
        ParamPaths.rename(root,n,name);
        n.name=name;
    }
    /** Records the graph for undo before a move (node positions do not change the preview). */
    void snapshot() {
        undo.push(root.copy()); while (undo.size()>60) undo.removeLast();
        redo.clear(); dirty=true;
    }
    void layoutEdit(Runnable change) { snapshot(); change.run(); }
    void removeNodes(List<Node> doomed) {
        if (!doomed.isEmpty()) edit("Delete",()->GraphEdits.remove(graph,doomed));
    }

    private Node owner() {
        AssemblyGraph parent=root;
        for (int i=0;i<scope.size()-1;i++) parent=parent.find(scope.get(i)).assembly;
        return parent.find(scope.getLast());
    }

    private void cleanGroupInputs() {
        if (!scope.isEmpty()) {
            Node group=owner();
            group.inputs.keySet().retainAll(group.sockets());
        }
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
            move.vector=new Vec3d(0,6,0);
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

    private static AssemblyGraph emptyGraph() {
        AssemblyGraph graph=new AssemblyGraph();
        Node shape=graph.add(Op.SHAPE,"Shape Generator");
        graph.output=graph.add(Op.OUTPUT,"Assembly Output").wire("geometry",shape).id;
        GraphEdits.arrange(graph);
        return graph;
    }

    private void newAssembly(EditorSession session,boolean example) {
        var project=session.scene().activeProject();
        directory=project==null?session.schematicsDir():session.projectDir(project);
        root=graph=example?AssemblyGraph.shelf():emptyGraph();
        name.set(example?"Shelving":"Assembly");
        document=new AssemblyIo.Lasm(name.get()); file=null; lastSaved=null;
        selected=graph.nodes.getFirst(); flag=graph.output; changed=true; dirty=false;
        undo.clear(); redo.clear(); scope.clear(); cameras.clear(); parents.clear();
        tool="Inspect"; message="";
        reset();
    }
    private void reset() { nodes.resetDocument(); nodes.select(selected); nodes.frame(); fitOnPreviewArrival=true; }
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
        requestOpen(target);
    }

    private void requestOpen(Path target) {
        open=true;
        if (dirty) { openRequest=target; newRequest=null; return; }
        loadFile(target);
    }

    private void loadFile(Path target) {
        try {
            if (!target.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".lasm"))
                throw new IOException("Choose a .lasm assembly");
            var next=AssemblyIo.read(target);
            if (next.graph==null) throw new IOException("This assembly uses the scene hierarchy. Open it in the Scene window.");
            String saved=Files.readString(target);
            file=target.toAbsolutePath().normalize(); directory=file.getParent();
            document=next; root=graph=next.graph; scope.clear(); cameras.clear(); selected=graph.find(graph.output); flag=graph.output;
            name.set(next.name); undo.clear(); redo.clear(); dirty=false; changed=true; tool="Inspect"; message="";
            lastSaved=saved;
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
        requestOpen(child); if (parent!=null && child.equals(file)) parents.push(parent);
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
        if (documentDialogOpen || saveDialogOpen || bakeId!=null) return;
        if (keys.matches("undo",key,mods)) { history(false); return; }
        if (keys.matches("redo",key,mods) || keys.matches("redo.alt",key,mods)) { history(true); return; }
        if (keys.matches("node.save.as",key,mods)) { promptSave(false); return; }
        if (keys.matches("save",key,mods)) { saveOrPrompt(s,false); return; }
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
            if (lookup.matches("panel.properties",key,mods) || area==Area.GRAPH && lookup.matches("node.parameters",key,mods)) showInspector=!showInspector;
        }
    }

    private interface Action { void run() throws Exception; }
    private void safely(Action action) {
        try { action.run(); } catch (Exception e) { message=Objects.toString(e.getMessage(),e.getClass().getSimpleName()); }
    }
    private static Path target(Path folder,String stem,String extension) throws IOException {
        if (stem.isBlank() || !ProjectLayout.safeName(stem).equals(stem)) throw new IOException("Choose a valid file name");
        return folder.toAbsolutePath().normalize().resolve(stem+extension);
    }

    private void promptSave(boolean link) {
        saveFolder.set(file==null?directory:file.getParent());
        saveName.set(name.get());
        linkAfterSave=link;
        saveRequest=true;
        message="";
    }

    private void saveOrPrompt(EditorSession session,boolean link) {
        if (file==null) promptSave(link);
        else safely(()->{
            String filename=file.getFileName().toString();
            save(session,file.getParent(),filename.substring(0,filename.length()-".lasm".length()),link);
        });
    }

    private void save(EditorSession session,Path folder,String stem,boolean link) throws IOException {
        Path target=target(folder,stem,".lasm");
        if (Files.exists(target) && (!target.equals(file) || !Objects.equals(lastSaved,Files.readString(target))))
            throw new IOException("Name exists or changed on disk. Save under a new name.");
        AssemblyGraph savedGraph=root.copy();
        savedGraph.rebaseSources(directory,target.getParent());
        GraphEdits.markVertical(savedGraph);
        savedGraph.validate();
        String title=target.equals(file)?name.get():stem;
        document.name=title;
        document.graph=savedGraph;
        AssemblyIo.write(document,target);
        name.set(title);
        file=target;
        lastSaved=Files.readString(file);
        dirty=false;
        session.reloadLinks();
        message="Saved "+file;
        if (link) {
            var project=session.scene().activeProject();
            if (project==null) throw new IOException("Create or open a scene project before linking");
            if (!session.linkAssembly(project.id(),file)) throw new IOException("Saved "+file+" but could not link it to the scene");
        }
    }

    private void drawSaveDialog(EditorSession session) {
        if (saveRequest) { ImGui.openPopup("Save assembly"); saveRequest=false; }
        saveDialogOpen=ImGui.beginPopupModal("Save assembly",ImGuiWindowFlags.AlwaysAutoResize);
        if (!saveDialogOpen) return;
        ImGui.inputText("File name",saveName);
        saveFolder.draw("Save folder");
        if (ImGui.button("Save .lasm")) safely(()->{
            save(session,saveFolder.path(),saveName.get(),linkAfterSave);
            ImGui.closeCurrentPopup();
        });
        ImGui.sameLine();
        if (ImGui.button("Cancel") || ImGui.isKeyPressed(ImGuiKey.Escape)) ImGui.closeCurrentPopup();
        ImGui.textWrapped(message);
        ImGui.endPopup();
    }

    private void requestNew(EditorSession session,boolean example) {
        if (dirty) { newRequest=example; openRequest=null; }
        else newAssembly(session,example);
    }

    private void drawDocumentDialog(EditorSession session) {
        if ((newRequest!=null || openRequest!=null) && !documentDialogOpen) ImGui.openPopup("Unsaved assembly");
        documentDialogOpen=ImGui.beginPopupModal("Unsaved assembly",ImGuiWindowFlags.AlwaysAutoResize);
        if (!documentDialogOpen) return;
        ImGui.text("Discard unsaved changes to "+name.get()+"?");
        if (ImGui.button("Discard changes")) {
            if (newRequest!=null) newAssembly(session,newRequest);
            else { loadFile(openRequest); if (!dirty) parents.clear(); }
            newRequest=null;
            openRequest=null;
            ImGui.closeCurrentPopup();
        }
        ImGui.sameLine();
        if (ImGui.button("Cancel") || ImGui.isKeyPressed(ImGuiKey.Escape)) {
            newRequest=null;
            openRequest=null;
            ImGui.closeCurrentPopup();
        }
        ImGui.endPopup();
    }
    private void refresh() {
        if (pending!=null && pending.isDone()) {
            if (!changed) {
                try {
                    Evaluation result=pending.join();
                    expressionNode=result.node(); expressionValues=result.values();
                    if (result.error()!=null) previewError=result.error();
                    else {
                        preview=result.geometry();
                        if (fitOnPreviewArrival) { view.fit(); fitOnPreviewArrival=false; }
                    }
                }
                catch (CompletionException e) { previewError=e.getCause().getMessage(); }
                catch (CancellationException ignored) { }
            }
            pending=null;
        }
        if (!selected.expressions.isEmpty() && !selected.id.equals(expressionNode) && pending==null) changed=true;
        if (changed && pending!=null) {
            pending.cancel(true);
            pending=null;
        }
        if (changed && pending==null
                && (lastNumericChange==0 || System.nanoTime()-lastNumericChange>=NUMERIC_PREVIEW_DELAY)) {
            AssemblyGraph snapshot=root.copy(); String id=flag; Path base=directory; var path=List.copyOf(scope);
            String inspected=selected.id;
            pending=CompletableFuture.supplyAsync(()->evaluateWithExpressions(snapshot,path,base,id,inspected),WORKER);
            changed=false; previewError="";                                  // the last preview stays up until the new one is ready
        }
    }

    // ------------------------------------------------------------------ drawing

    public void draw(EditorSession session) {
        this.session=session;
        if (!navLoaded) {
            nodes.trackpadNav=session.flag("nodeTrackpadNav",nodes.trackpadNav);
            nodes.invertTrackpadPan=session.flag("nodeTrackpadInvert",nodes.invertTrackpadPan);
            navLoaded=true;
        }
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
        drawSaveDialog(session);
        drawDocumentDialog(session);

        float w=ImGui.getContentRegionAvailX(), h=ImGui.getContentRegionAvailY();
        float side=Math.min(210,w*.19f);
        ImGui.beginChild("##side",side,h,true);
        ImGui.textDisabled("ASSEMBLIES");
        if (ImGui.selectable(name.get()+"##root",scope.isEmpty())) while (!scope.isEmpty()) leave();
        hierarchy(root,new ArrayList<>(),0);
        if (library) drawLibrary();
        ImGui.endChild();
        ImGui.sameLine();

        float mainWidth=ImGui.getContentRegionAvailX();
        float viewerWidth=Math.max(1,mainWidth*viewerFraction);
        ImGui.beginChild("##viewer",viewerWidth,h,false);
        ImGui.textDisabled("VIEWPORT");
        ImGui.beginChild("##solid",0,0,true,ImGuiWindowFlags.NoScrollbar|ImGuiWindowFlags.NoScrollWithMouse);
        SolidView.Hit hit=view.draw(preview,Math.max(1,ImGui.getContentRegionAvailX()),Math.max(1,ImGui.getContentRegionAvailY()-ImGui.getFrameHeightWithSpacing()));
        if (!ImGui.isMouseDown(0)) { strokeActive=false; painted.clear(); }
        if (hit!=null && ImGui.isMouseClicked(0) && selected.op==Op.EDIT && !tool.equals("Inspect")) strokeActive=true;
        if (hit!=null && strokeActive) paint(hit);
        String status=!previewError.isEmpty()?previewError:preview==null?"Evaluating...":hit!=null && preview.blocks.containsKey(hit.block())?
                hit.block()+"   "+preview.blocks.get(hit.block()).state()+winner(hit.block()):
                preview.blocks.size()+" blocks   /   "+preview.regions.size()+" region boxes   /   "+preview.overlaps+" overlaps"
                        +(pending!=null?"   /   updating...":"");
        ImGui.textDisabled(status);
        ImGui.endChild();
        ImGui.endChild();
        ImGui.sameLine(0,0);
        if (splitter("Resize viewport",5,h,ImGuiMouseCursor.ResizeEW))
            viewerFraction=Math.clamp(viewerFraction+ImGui.getIO().getMouseDelta().x/mainWidth,.28f,.72f);
        ImGui.sameLine();
        ImGui.beginChild("##workspace",0,h,false);
        float inspectorH=Math.max(1,h*parameterFraction);
        if (showInspector) {
            ImGui.beginChild("##inspector",0,inspectorH,true);
            ImGui.textDisabled("PARAMETERS");
            inspector();
            ImGui.endChild();
            if (splitter("Resize parameters",ImGui.getContentRegionAvailX(),4,ImGuiMouseCursor.ResizeNS))
                parameterFraction=Math.clamp(parameterFraction+ImGui.getIO().getMouseDelta().y/h,.15f,.7f);
        }
        ImGui.alignTextToFramePadding();
        ImGui.textDisabled(scopeName());
        ImGui.sameLine();
        if (ImGui.button("Arrange selected")) nodes.arrangeSelected();
        Ui.tooltip("Arrange selected nodes using Houdini-style layout (L).");
        ImGui.sameLine();
        if (ImGui.button("Box")) nodes.triggerNetworkBox();
        Ui.tooltip("Wrap selected nodes in a network box, or draw a region (Shift O).");
        ImGui.sameLine();
        if (ImGui.button(nodes.trackpadNav?"Trackpad":"Mouse")) {
            nodes.trackpadNav=!nodes.trackpadNav;
            session.setFlag("nodeTrackpadNav",nodes.trackpadNav);
        }
        Ui.tooltip(nodes.trackpadNav
                ?"Blender trackpad nav: 2-finger scroll pans, Cmd/Ctrl+scroll zooms. Click to switch to Mouse."
                :"Mouse wheel nav: scroll zooms, Ctrl/Shift+scroll pans. Click to switch to Trackpad.");
        if (nodes.trackpadNav) {
            ImGui.sameLine();
            if (ImGui.button(nodes.invertTrackpadPan?"Pan: Inverted":"Pan: Natural")) {
                nodes.invertTrackpadPan=!nodes.invertTrackpadPan;
                session.setFlag("nodeTrackpadInvert",nodes.invertTrackpadPan);
            }
            Ui.tooltip(nodes.invertTrackpadPan
                    ?"Inverted pan (Blender style: swipe left to move right). Click for Natural."
                    :"Natural pan (swipe right to move right). Click for Inverted (Blender style).");
        }
        ImGui.sameLine();
        if (ImGui.smallButton("Preview output")) preview(graph.find(graph.output));
        nodes.draw(0,0);
        ImGui.endChild();
        area=nodes.hovered?Area.GRAPH:view.hovered?Area.VIEW:Area.NONE;
        ImGui.end();
    }

    private static boolean splitter(String label,float width,float height,int cursor) {
        ImGui.invisibleButton("##"+label,Math.max(1,width),Math.max(1,height));
        boolean active=ImGui.isItemActive();
        if (active || ImGui.isItemHovered()) {
            ImGui.setMouseCursor(cursor);
            ImGui.getWindowDrawList().addRectFilled(ImGui.getItemRectMinX(),ImGui.getItemRectMinY(),
                    ImGui.getItemRectMaxX(),ImGui.getItemRectMaxY(),ImGui.getColorU32(ImGuiCol.SeparatorHovered));
        }
        return active;
    }

    private void toolbar(EditorSession session) {
        if (ImGui.button("Back to scene")) open=false;
        ImGui.sameLine();
        if (ImGui.button("File")) { choices=session.listLasm(); ImGui.openPopup("Assembly file"); }
        if (ImGui.beginPopup("Assembly file")) {
            if (ImGui.menuItem("New assembly")) requestNew(session,false);
            if (ImGui.menuItem("New shelf example")) requestNew(session,true);
            if (ImGui.menuItem("New scene project")) {
                open=false; session.showScene=true; session.windowsHidden=false; session.newProjectRequest=true;
            }
            ImGui.separator();
            if (ImGui.menuItem("Save","Ctrl S")) saveOrPrompt(session,false);
            if (ImGui.menuItem("Save as...")) promptSave(false);
            if (ImGui.beginMenu("Open assembly")) {
                ImGui.inputTextWithHint("##open-path","Path to a .lasm file",openPath);
                if (ImGui.button("Open file")) safely(()->{
                    Path path=Path.of(openPath.get());
                    requestOpen((file==null?directory:file.getParent()).resolve(path));
                    ImGui.closeCurrentPopup();
                });
                for (Path path:choices) if (ImGui.menuItem(path.toString())) requestOpen(path);
                ImGui.endMenu();
            }
            ImGui.endPopup();
        }
        ImGui.sameLine();
        if (ImGui.button("Shape Generator")) ImGui.openPopup("Shape tools");
        if (ImGui.beginPopup("Shape tools")) {
            if (ImGui.menuItem("Add procedural shape node")) nodes.select(addShape());
            if (ImGui.menuItem("Open sketch and palette editor")) { open=false; ShapeWindow.open(session,null); }
            ImGui.endPopup();
        }
        ImGui.sameLine(); if (ImGui.button("Bake...")) bakeDialog(root.output);
        ImGui.sameLine(); if (ImGui.button("Link to scene")) safely(()->{
            if (session.scene().activeProject()==null) throw new IOException("Create or open a scene project before linking");
            evaluate(root.output);
            saveOrPrompt(session,true);
        });
        ImGui.sameLine(); if (ImGui.button("Assets")) toggleLibrary();
        ImGui.sameLine(); if (ImGui.button("Edit")) ImGui.openPopup("Assembly edit");
        if (ImGui.beginPopup("Assembly edit")) {
            if (ImGui.menuItem("Undo","Ctrl Z",false,!undo.isEmpty())) history(false);
            if (ImGui.menuItem("Redo","Ctrl Shift Z",false,!redo.isEmpty())) history(true);
            if (ImGui.menuItem("Show parameters","N",showInspector)) showInspector=!showInspector;
            if (ImGui.menuItem("Invert trackpad pan","",nodes.invertTrackpadPan)) {
                nodes.invertTrackpadPan=!nodes.invertTrackpadPan;
                session.setFlag("nodeTrackpadInvert",nodes.invertTrackpadPan);
            }
            if (ImGui.menuItem("Refresh sources")) { changed=true; refreshLibrary(); }
            ImGui.endPopup();
        }
        if (!parents.isEmpty()) {
            ImGui.sameLine();
            if (ImGui.button("Parent assembly")) { Path p=parents.peek(); requestOpen(p); if (p.equals(file)) parents.pop(); }
        }
        if (!scope.isEmpty()) { ImGui.sameLine(); if (ImGui.button("Up one assembly")) leave(); }
        if (Ui.button("Undo",false,!undo.isEmpty(),0,null)) history(false);
        Ui.tooltip("Undo · Cmd Z / Ctrl Z");
        ImGui.sameLine();
        if (Ui.button("Redo",false,!redo.isEmpty(),0,null)) history(true);
        Ui.tooltip("Redo · Cmd Shift Z / Ctrl Shift Z");
        ImGui.sameLine();
        ImGui.alignTextToFramePadding();
        ImGui.text((dirty?"* ":"")+name.get()+"   /   "+graph.find(flag).name);
        if (!message.isEmpty()) { ImGui.sameLine(); ImGui.textColored(MubThemeColors.WARN,message); }
    }

    private Node addShape() {
        edit("Add shape",()->{
            selected=graph.add(Op.SHAPE,"Shape Generator");
            Node output=graph.find(graph.output);
            if (!output.inputs.containsKey("geometry")) output.wire("geometry",selected);
            GraphEdits.arrange(graph);
        });
        nodes.frame();
        return selected;
    }

    /** ImGui colours for text (ImGui wants float RGBA here). */
    private static final class MubThemeColors {
        static final ImVec4 WARN=rgba(dev.liskov.ui.theme.MubTheme.WARN);
        private static ImVec4 rgba(int rgb) { return new ImVec4(((rgb>>16)&255)/255f,((rgb>>8)&255)/255f,(rgb&255)/255f,1); }
    }

    private Path groupLibrary() { return session.schematicsDir().resolve(".vitruvius-groups"); }

    private void toggleLibrary() {
        library=!library;
        if (library) refreshLibrary();
    }

    private void refreshLibrary() {
        thumbnailRevision++;
        safely(()->{
            Path presets=dev.vitruvius.heavymatica.place.PresetLibrary.folder();
            var found=new LinkedHashSet<Path>();
            for (Path base:List.of(session.schematicsDir(),presets)) if (Files.isDirectory(base)) try (var files=Files.walk(base)) {
                files.filter(Files::isRegularFile)
                     .filter(p->java.util.stream.StreamSupport.stream(base.relativize(p).spliterator(),false)
                             .noneMatch(part->part.toString().startsWith(".")))
                     .filter(p->p.toString().endsWith(".litematic") || p.toString().endsWith(".lasm") || p.toString().endsWith(".heavymatic"))
                     .forEach(found::add);
            }
            assets=found.stream().sorted().toList();
            groups=List.of();
            if (Files.isDirectory(groupLibrary())) try (var files=Files.list(groupLibrary())) {
                groups=files.filter(Files::isRegularFile).filter(p->p.toString().endsWith(".lasm")).sorted().toList();
            }
        });
    }

    private void drawLibrary() {
        ImGui.separator();
        if (ImGui.smallButton("Sources")) groupsTab=false;
        ImGui.sameLine();
        if (ImGui.smallButton("Groups")) groupsTab=true;
        ImGui.setNextItemWidth(-1);
        ImGui.inputTextWithHint("##asset-filter","Filter assets",assetFilter);
        var cache=AssetBrowserWindow.cache(session);
        var list=groupsTab?groups:assets;
        if (list.isEmpty()) ImGui.textWrapped(groupsTab?"Select a group and choose Save to group library.":"No source assets found.");
        String query=assetFilter.get().strip().toLowerCase(Locale.ROOT);
        for (Path asset:list) {
            String title=asset.getFileName().toString();
            if (!title.toLowerCase(Locale.ROOT).contains(query)) continue;
            ImGui.pushID(asset.toString());
            float x=ImGui.getCursorScreenPosX(), y=ImGui.getCursorScreenPosY();
            float size=ImGui.getTextLineHeight()*2.5f;
            boolean clicked=ImGui.selectable("##asset",false,0,0,size);
            if (ImGui.isItemVisible()) {
                var thumbnail=title.endsWith(".litematic")?cache.get(asset):cache.remote(
                        asset.toAbsolutePath()+"#"+thumbnailRevision,()->WorkbenchFiles.thumbnail(asset,title));
                long texture=cache.texture(thumbnail);
                var draw=ImGui.getWindowDrawList();
                if (texture!=0) draw.addImage(texture,x,y,x+size,y+size);
                else EditorIcons.draw(draw,groupsTab?"assembly":"object",x+size/2,y+size/2,size*.65f,Ui.c(NodeEditor.typeColor(Type.GEOMETRY)));
                draw.addText(x+size+5,y+size/2-ImGui.getFontSize()/2,ImGui.getColorU32(ImGuiCol.Text),title);
            }
            if (ImGui.isItemHovered()) ImGui.setTooltip(title+"\nDrag into the network or click to add");
            if (ImGui.beginDragDropSource()) {
                ImGui.setDragDropPayload(groupsTab?"ASSEMBLY_GROUP":"ASSEMBLY_SOURCE",asset.toString());
                ImGui.text(title);
                ImGui.endDragDropSource();
            }
            if (clicked) {
                Node made=groupsTab?addGroup(asset):addSource(asset);
                if (made!=null) { nodes.select(made); nodes.frame(); }
            }
            ImGui.popID();
        }
    }

    private void publishGroup(Node node) throws IOException {
        Path target=target(groupLibrary(),node.name,".lasm");
        if (Files.exists(target)) throw new IOException("A group with that name exists. Rename this group before publishing.");
        var asset=new AssemblyIo.Lasm(node.name);
        asset.graph=node.assembly.copy();
        asset.graph.rebaseSources(directory,target.getParent());
        GraphEdits.markVertical(asset.graph);
        asset.graph.validate();
        AssemblyIo.write(asset,target);
        library=true;
        groupsTab=true;
        refreshLibrary();
        message="Added "+node.name+" to the group library";
    }

    Node addGroup(Path asset) {
        try {
            var group=AssemblyIo.read(asset);
            if (group.graph==null) throw new IOException("This file has no procedural graph");
            group.graph.rebaseSources(asset.getParent(),directory);
            relayoutLegacy(group.graph);
            edit("Add group",()->{
                Node node=new Node(Op.ASSEMBLY,group.name);
                node.assembly=group.graph;
                node.canvasY=graph.nodes.size()*6;
                graph.nodes.add(node);
                selected=node;
            });
            return selected;
        } catch (IOException | RuntimeException e) {
            message=e.getMessage();
            return null;
        }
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
    static String label(Op op) {
        return switch (op) {
            case SHAPE -> "shape generator";
            case ALIGN_TOP -> "align to side";
            case VECTOR -> "combine xyz";
            case NUMBER -> "value";
            case CLIP -> "clip";
            default -> op.name().replace('_',' ').toLowerCase(Locale.ROOT);
        };
    }
    /** A new node's name, such as "Align to side" or "Geometry input". */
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
        nodes.select(selected); nodes.frame(); fitOnPreviewArrival=true;
    }
    private void leave() {
        scope.removeLast();graph=root;for (String id:scope) graph=graph.find(id).assembly;
        Camera camera=cameras.pop();
        nodes.panX=camera.x;nodes.panY=camera.y;nodes.zoom=camera.zoom;
        selected=graph.nodes.stream().filter(n->n.id.equals(camera.selected)).findFirst().orElse(graph.find(graph.output));
        flag=graph.nodes.stream().anyMatch(n->n.id.equals(camera.flag))?camera.flag:graph.output;
        nodes.picked.clear(); nodes.picked.addAll(camera.picked);
        changed=true; tool="Inspect"; fitOnPreviewArrival=true;
    }
    private static GraphEvaluator.Geometry evaluate(AssemblyGraph graph,List<String> scope,Path dir,String id) {
        GraphEvaluator evaluator=new GraphEvaluator(graph,new WorkbenchFiles(dir));
        for (String group:scope) { Node n=graph.find(group); evaluator=evaluator.child(n); graph=n.assembly; }
        return evaluator.geometry(id);
    }
    private static Evaluation evaluateWithExpressions(AssemblyGraph graph,List<String> scope,Path dir,String id,String inspected) {
        GraphEvaluator evaluator=new GraphEvaluator(graph,new WorkbenchFiles(dir));
        AssemblyGraph level=graph;
        for (String group:scope) { Node n=level.find(group); evaluator=evaluator.child(n); level=n.assembly; }
        Map<String,String> values=Map.of();
        Node node=level.nodes.stream().filter(n->n.id.equals(inspected)).findFirst().orElse(null);
        if (node!=null && !node.expressions.isEmpty()) values=evaluator.describeExpressions(node);
        try { return new Evaluation(evaluator.geometry(id),null,inspected,values); }
        catch (RuntimeException e) { return new Evaluation(null,Objects.toString(e.getMessage(),e.getClass().getSimpleName()),inspected,values); }
    }
    private GraphEvaluator.Geometry evaluate(String id) { return evaluate(root,id.equals(root.output)?List.of():scope,directory,id); }
    private void bakeDialog(String id) {
        safely(()->{
            bakeResult=evaluate(id); bakeId=id;
            bakeFolder.set(file==null?directory:file.getParent());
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
        bakeFolder.draw("Export folder");
        if (ImGui.button("Write .litematic")) safely(()->{
            Path p=target(bakeFolder.path(),exportName.get(),".litematic");
            if (Files.exists(p)) throw new IOException("Choose a new file name");
            WorkbenchFiles.bake(bakeResult,p); message="Wrote "+p; bakeId=null; ImGui.closeCurrentPopup();
        });
        ImGui.sameLine();
        if (ImGui.button("Write .heavymatic")) safely(()->{
            var geometry=bakeResult;
            if (geometry.regions.isEmpty()) throw new IOException("This output has no role volumes");
            Path p=target(bakeFolder.path(),exportName.get(),".heavymatic");
            Files.createDirectories(p.getParent());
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
        string("Name",n.name,v->rename(n,v));
        if (n.assembly!=null) {
            if (ImGui.button("Enter assembly (Tab)")) { enter(n); return; }
            if (ImGui.button("Save to group library")) safely(()->publishGroup(n));
        }
        if (inSubnet() && GraphEdits.canPromote(n) && ImGui.button("Expose on parent assembly"))
            edit("Expose parameter",()->GraphEdits.promote(n));
        if (n.op==Op.SHAPE) drawShape(n);
        if (n.op==Op.MATH) {
            mathModeScalar(n);
            if (n.math.isRoundingOp()) {
                roundingQuickBar(n);
            }
            if (ImGui.checkbox("Clamp (0..1)",n.mathClamp)) edit("Clamp output",()->n.mathClamp=!n.mathClamp);
        }
        if (n.op==Op.VECTOR_MATH) mathMode(n,n.vectorMath,NodeMath.Vector.values(),value->n.vectorMath=value);
        if (n.op==Op.VECTOR_MEASURE) mathMode(n,n.vectorMeasure,NodeMath.Measure.values(),value->n.vectorMeasure=value);
        if (n.op==Op.CLIP) drawClip(n);
        if (n.op==Op.SWITCH) drawSwitch(n);
        if (n.type()==Type.GEOMETRY) {
            if (ImGui.button(flag.equals(n.id)?"Previewing":"Preview (Ctrl Shift click)")) preview(n);
            ImGui.sameLine(); if (ImGui.button("Bake this node...")) bakeDialog(n.id);
        }
        for (String socket:n.sockets()) {
            String id=n.inputs.get(socket);
            Type type=n.inputType(socket);
            if (id==null && GraphEdits.canDrive(type)) {
                boolean drive = ImGui.smallButton("Drive##"+socket);
                Ui.tooltip("Create and connect a node using this input's current value.");
                if (drive) {
                    edit("Create parameter driver",()->nodes.select(GraphEdits.drive(graph,n,socket)));
                    return;
                }
                ImGui.sameLine();
            }
            if (inSubnet() && id==null) {
                boolean expose = ImGui.smallButton("Expose##"+socket);
                Ui.tooltip("Add this input to the parent assembly's interface.");
                if (expose) {
                    edit("Expose parameter",()->GraphEdits.expose(graph,n,socket));
                    id=n.inputs.get(socket);
                }
                ImGui.sameLine();
            }
            if (!scope.isEmpty() && id!=null && graph.find(id).parameter()) {
                ImGui.textDisabled("Exposed: "+n.socketLabel(socket));
            }
            String label = n.socketLabel(socket);
            if (n.op == Op.MERGE && socket.equals("mask")) label = "Upper layer mask";
            if (n.op == Op.TRANSFORM) label = switch (socket) {
                case "turnsX" -> "X turns input";
                case "turns" -> "Y turns input";
                case "turnsZ" -> "Z turns input";
                default -> label;
            };
            String unwired = n.op == Op.MERGE && socket.equals("mask") ? "None" : "Default";
            if (ImGui.beginCombo(label+"##"+socket,id==null?unwired:outputLabel(graph.find(id),id))) {
                if (ImGui.selectable("Disconnect")) edit("Disconnect",()->n.inputs.remove(socket));
                for (Node source:graph.nodes) {
                    if (source==n || source.type()!=type || graph.dependsOn(source,n.id)) continue;
                    for (int i=0;i<outputCount(source);i++) {
                        String wire = outputWire(source.id,i);
                        if (ImGui.selectable(outputLabel(source,wire)+"##"+wire,wire.equals(id)))
                            edit("Connect",()->n.inputs.put(socket,wire));
                    }
                }
                ImGui.endCombo();
            }
            if (id==null && n.assembly!=null) {
                Node port=n.assembly.find(socket);
                if (type==Type.NUMBER) number(port.name+"##default"+port.id,port.value,v->port.value=v);
                if (type==Type.VECTOR) vector3d(port.name+"##default"+port.id,port.vector,v->port.vector=v);
                if (type==Type.BLOCK_STATE) blockState(port.name+"##default"+port.id,port);
            }
        }
        if (n.op==Op.MERGE && n.inputs.containsKey("mask")) {
            if (ImGui.checkbox("Invert mask",n.invertMask)) edit("Invert mask",()->n.invertMask=!n.invertMask);
            if (ImGui.isItemHovered()) ImGui.setTooltip("Apply the upper layer only where the mask has no block.");
        }
        if (n.op==Op.MERGE && n.inputs.containsKey("upper") && n.inputs.containsKey("lower") && ImGui.button("Swap priority"))
            edit("Swap priority",()->{String upper=n.inputs.get("upper"); n.inputs.put("upper",n.inputs.get("lower")); n.inputs.put("lower",upper);});
        if (n.op==Op.NUMBER_INPUT || n.op==Op.NUMBER)
            number("value","Value",n.value,v->n.value=v);
        if ((n.op==Op.ADD || n.op==Op.MULTIPLY || n.op==Op.SUBTRACT || n.op==Op.DIVIDE) && !n.inputs.containsKey("b"))
            number("b","Value",n.value,v->n.value=v);
        if (n.op==Op.SURFACE && !n.inputs.containsKey("direction"))
            number("direction","Direction (negative or positive)",n.value,v->n.value=v);
        if (n.op==Op.MATH) {
            if (!n.inputs.containsKey("a")) number("a",n.math.socketLabel("a"),n.mathA,v->n.mathA=v);
            if (n.math.arity>1 && !n.inputs.containsKey("b")) number("b",n.math.socketLabel("b"),n.value,v->n.value=v);
            if (n.math.arity>2 && !n.inputs.containsKey("c")) number("c",n.math.socketLabel("c"),n.mathC,v->n.mathC=v);
        }
        if (n.op==Op.VECTOR_MATH || n.op==Op.VECTOR_MEASURE || n.op==Op.SEPARATE_XYZ) {
            if (!n.inputs.containsKey("vector")) vector3d("vector",n.op==Op.SEPARATE_XYZ ? "Vector" : n.op==Op.VECTOR_MATH ? n.vectorMath.socketLabel("vector") : "A",n.vector,v->n.vector=v);
            if (n.sockets().contains("other") && !n.inputs.containsKey("other")) vector3d("other",n.op==Op.VECTOR_MATH ? n.vectorMath.socketLabel("other") : "B",n.otherVector,v->n.otherVector=v);
            if (n.sockets().contains("third") && !n.inputs.containsKey("third")) vector3d("third",n.vectorMath.socketLabel("third"),n.thirdVector,v->n.thirdVector=v);
            if (n.sockets().contains("factor") && !n.inputs.containsKey("factor")) number("factor",n.vectorMath.socketLabel("factor"),n.value,v->n.value=v);
        }
        if ((n.op==Op.ARRAY || n.op==Op.SCATTER) && !n.inputs.containsKey("count")) integer("count","Count",n.count,v->n.count=v);
        if (n.op==Op.SCATTER && !n.inputs.containsKey("seed")) integer("seed","Seed",n.seed,v->n.seed=v);
        if ((n.op==Op.COMPONENT || n.op==Op.SURFACE) && !n.inputs.containsKey("axis"))
            integer("axis","Axis (0 X, 1 Y, 2 Z)",n.axis,v->n.axis=Math.clamp(v,0,2));
        if (n.op==Op.TRANSFORM) {
            if (!n.inputs.containsKey("turnsX")) rotation("X rotation",n.turnsX,v->n.turnsX=v);
            if (!n.inputs.containsKey("turns")) rotation("Y rotation",n.turns,v->n.turns=v);
            if (!n.inputs.containsKey("turnsZ")) rotation("Z rotation",n.turnsZ,v->n.turnsZ=v);
        }
        if (n.op==Op.ARRAY && !n.inputs.containsKey("step")) vector3d("step","Step",n.vector,v->n.vector=v);
        if (n.op==Op.TRANSFORM && !n.inputs.containsKey("offset")) vector3d("offset","Offset",n.vector,v->n.vector=v);
        if (n.op==Op.VECTOR_INPUT) vector3d("vector","XYZ",n.vector,v->n.vector=v);
        if (n.op==Op.VECTOR) vectorComponents(n);
        if (n.op==Op.BOUNDS && ImGui.beginCombo("Measure",n.measure)) {
            for (String mode:List.of("min","max","size")) if (ImGui.selectable(mode)) edit("Measure",()->n.measure=mode);
            ImGui.endCombo();
        }
        if (n.op==Op.ALIGN_TOP) {
            AlignmentSide side = n.alignmentSide == null ? AlignmentSide.TOP : n.alignmentSide;
            if (ImGui.beginCombo("Side",side.label)) {
                for (AlignmentSide option : AlignmentSide.values()) {
                    if (ImGui.selectable(option.label,option==side))
                        edit("Align to side",()->n.alignmentSide=option);
                }
                ImGui.endCombo();
            }
        }
        if (n.op==Op.BLOCK_STATE || n.op==Op.BLOCK_STATE_INPUT || n.op==Op.BLOCK && !n.inputs.containsKey("block"))
            blockState("Block state",n);
        if (n.op==Op.BLOCK) {
            if (ImGui.checkbox("Complete beds",n.completeBeds)) edit("Complete beds",()->n.completeBeds=!n.completeBeds);
            if (ImGui.isItemHovered()) ImGui.setTooltip("Generate the matching head or foot beside the bed block.");
            var state = n.inputs.containsKey("block") ? null : BlockParsing.parse(n.block);
            if ((n.inputs.containsKey("block") || state != null && state.getBlock() instanceof net.minecraft.world.level.block.DoorBlock)
                    && ImGui.checkbox("Single door half",n.singleDoorHalf))
                edit("Single door half",()->n.singleDoorHalf=!n.singleDoorHalf);
        }
        if (GraphEvaluator.supportsNeighborConnections(n.op)) {
            if (ImGui.checkbox("Connect panes, bars, and fences",n.connectPanes))
                edit("Connect panes, bars, and fences",()->n.connectPanes=!n.connectPanes);
            if (ImGui.isItemHovered()) ImGui.setTooltip("Recalculate connections from neighboring blocks in this node's output.");
        }
        if (n.op==Op.SOURCE) {
            string("Asset path",n.path,v->n.path=v);
            if (n.path.endsWith(".lasm") && ImGui.button("Enter assembly")) openLinked(n);
        }
        if (n.op==Op.EDIT) {
            ImString b=new ImString(brush,256); if (ImGui.inputText("Brush block",b)) brush=b.get();
            if (ImGui.beginCombo("Tool",tool)) {
                for (String m:List.of("Inspect","Add","Replace","Erase")) if (ImGui.selectable(m)) {tool=m; if (!flag.equals(n.id)) { flag=n.id; changed=true; fitOnPreviewArrival=true; }}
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
    private void blockState(String label,Node node) {
        string(label,node.block,v->node.block=v);
        ImGui.pushID(node.id);
        blockBrowser.draw(node.block,id->edit("Choose block",()->node.block=id));
        ImGui.popID();
    }
    private void mathModeScalar(Node n) {
        if (!ImGui.beginCombo("Operation",NodeMath.label(n.math))) return;
        for (NodeMath.Category cat : NodeMath.Category.values()) {
            ImGui.separatorText(cat.label);
            for (NodeMath.Scalar option : NodeMath.Scalar.values()) {
                if (option.category != cat) continue;
                if (!ImGui.selectable(NodeMath.label(option),option==n.math) || option==n.math) continue;
                edit("Change operation",()->{
                    n.math=option;
                    n.inputs.keySet().retainAll(n.sockets());
                });
            }
        }
        ImGui.endCombo();
    }
    private void roundingQuickBar(Node n) {
        ImGui.textDisabled("Rounding mode:");
        List<Map.Entry<String,NodeMath.Scalar>> opts=List.of(
                Map.entry("Nearest",NodeMath.Scalar.ROUND),
                Map.entry("Up (Ceil)",NodeMath.Scalar.CEIL),
                Map.entry("Down (Floor)",NodeMath.Scalar.FLOOR),
                Map.entry("Trunc",NodeMath.Scalar.TRUNC));
        for (var opt : opts) {
            boolean active=n.math==opt.getValue();
            if (active) ImGui.beginDisabled();
            if (ImGui.smallButton(opt.getKey())) edit("Rounding mode",()->n.math=opt.getValue());
            if (active) ImGui.endDisabled();
            ImGui.sameLine();
        }
        ImGui.newLine();
    }
    private void drawClip(Node n) {
        ClipMode cm=n.clipMode==null?ClipMode.AXES:n.clipMode;
        if (ImGui.beginCombo("Mode",cm.label)) {
            for (ClipMode opt : ClipMode.values()) {
                if (ImGui.selectable(opt.label,opt==cm) && opt!=cm) {
                    edit("Clip mode",()->{ n.clipMode=opt; n.inputs.keySet().retainAll(n.sockets()); });
                }
            }
            ImGui.endCombo();
        }
        if (ImGui.checkbox("Relative to bounds center",n.clipRelativeToBounds))
            edit("Clip origin mode",()->n.clipRelativeToBounds=!n.clipRelativeToBounds);
        if (!n.inputs.containsKey("center")) vector3d("center","Center",n.vector,v->n.vector=v);
        if (cm==ClipMode.AXES) {
            clipAxisCombo("X axis",n.clipX==null?ClipSide.OFF:n.clipX,s->n.clipX=s);
            clipAxisCombo("Y axis",n.clipY==null?ClipSide.KEEP_NEGATIVE:n.clipY,s->n.clipY=s);
            clipAxisCombo("Z axis",n.clipZ==null?ClipSide.OFF:n.clipZ,s->n.clipZ=s);
        } else {
            if (!n.inputs.containsKey("direction")) {
                vector3d("direction","Direction",n.otherVector,v->n.otherVector=v);
                ImGui.textDisabled("Preset:");
                presetDir("+X",new Vec3d(1,0,0),n); ImGui.sameLine();
                presetDir("-X",new Vec3d(-1,0,0),n); ImGui.sameLine();
                presetDir("+Y",new Vec3d(0,1,0),n); ImGui.sameLine();
                presetDir("-Y",new Vec3d(0,-1,0),n); ImGui.sameLine();
                presetDir("+Z",new Vec3d(0,0,1),n); ImGui.sameLine();
                presetDir("-Z",new Vec3d(0,0,-1),n);
            }
            if (!n.inputs.containsKey("distance")) number("distance","Distance",n.value,v->n.value=v);
            String keepLabel=n.clipKeepPositive?"Above plane (+)":"Below plane (-)";
            if (ImGui.beginCombo("Keep",keepLabel)) {
                if (ImGui.selectable("Above plane (+)",n.clipKeepPositive)) edit("Clip keep",()->n.clipKeepPositive=true);
                if (ImGui.selectable("Below plane (-)",!n.clipKeepPositive)) edit("Clip keep",()->n.clipKeepPositive=false);
                ImGui.endCombo();
            }
        }
    }
    /** Combine XYZ: one field per unwired component, each its own parameter (x, y, z). */
    private void vectorComponents(Node n) {
        ImGui.text("XYZ");
        ImGui.pushID("xyz");
        for (int axis=0;axis<3;axis++) {
            String socket=String.valueOf("xyz".charAt(axis));
            if (n.inputs.containsKey(socket)) continue;
            int component=axis;
            number(socket,String.valueOf("XYZ".charAt(axis)),n.vector.get(axis),v->n.vector=n.vector.with(component,v));
        }
        ImGui.popID();
    }
    private static final List<Type> SWITCH_TYPES=List.of(Type.GEOMETRY,Type.NUMBER,Type.VECTOR,Type.BLOCK_STATE,Type.POINTS,Type.SURFACE);
    private static String typeLabel(Type t) {
        return switch (t) { case BLOCK_STATE -> "Block state"; default -> title(t.name()); };
    }
    private static String title(String s) { return s.charAt(0)+s.substring(1).toLowerCase(Locale.ROOT); }
    /** Switch: what it passes on, how many inputs it has, and which one is used. */
    private void drawSwitch(Node n) {
        if (ImGui.beginCombo("Passes",typeLabel(n.type()))) {
            for (Type t:SWITCH_TYPES) if (ImGui.selectable(typeLabel(t),t==n.type()) && t!=n.type())
                edit("Switch type",()->{
                    n.switchType=t;
                    n.inputs.keySet().removeIf(socket->!socket.equals("index"));
                    for (Node other:graph.nodes) other.inputs.entrySet().removeIf(wire->
                            sourceId(wire.getValue()).equals(n.id) && other.inputType(wire.getKey())!=t);
                });
            ImGui.endCombo();
        }
        if (ImGui.isItemHovered()) ImGui.setTooltip("Changing the type disconnects wires that no longer fit.");
        ImGui.text("Inputs: "+n.switchInputs);
        ImGui.sameLine();
        if (ImGui.smallButton(" - ##switch-fewer") && n.switchInputs>1)
            edit("Remove switch input",()->{ n.switchInputs--; n.inputs.keySet().retainAll(n.sockets()); });
        ImGui.sameLine();
        if (ImGui.smallButton(" + ##switch-more") && n.switchInputs<MAX_SWITCH_INPUTS)
            edit("Add switch input",()->n.switchInputs++);
        if (!n.inputs.containsKey("index"))
            integer("index","Index",(int)Math.round(n.value),v->n.value=Math.clamp(v,0,MAX_SWITCH_INPUTS-1));
        ImGui.textDisabled("0 picks the first input; out-of-range indexes use the nearest input.");
    }
    private void presetDir(String label,Vec3d dir,Node n) {
        if (ImGui.smallButton(label+"##clipdir")) edit("Clip direction",()->n.otherVector=dir);
    }
    private void clipAxisCombo(String label,ClipSide current,java.util.function.Consumer<ClipSide> setter) {
        if (!ImGui.beginCombo(label,current.label)) return;
        for (ClipSide side : ClipSide.values()) {
            if (ImGui.selectable(side.label,side==current) && side!=current) edit("Clip axis",()->setter.accept(side));
        }
        ImGui.endCombo();
    }
    private <E extends Enum<E>> void mathMode(Node n,E current,E[] options,java.util.function.Consumer<E> setter) {
        if (!ImGui.beginCombo("Operation",NodeMath.label(current))) return;
        for (E option : options) {
            if (!ImGui.selectable(NodeMath.label(option),option==current) || option==current) continue;
            edit("Change operation",()->{
                setter.accept(option);
                n.inputs.keySet().retainAll(n.sockets());
            });
        }
        ImGui.endCombo();
    }
    private void rotation(String label,int turns,java.util.function.IntConsumer setter) {
        int current = Math.floorMod(turns,4);
        if (ImGui.beginCombo(label,ROTATIONS.get(current))) {
            for (int i=0;i<ROTATIONS.size();i++) {
                int rotation=i;
                if (ImGui.selectable(ROTATIONS.get(i),current==i))
                    edit("Rotate",()->setter.accept(rotation));
            }
            ImGui.endCombo();
        }
    }
    private void drawShape(Node node) {
        if (ImGui.beginCombo("Shape",node.shape.displayName)) {
            for (ShapeType type:ShapeType.values()) if (type!=ShapeType.CUSTOM && ImGui.selectable(type.displayName,type==node.shape))
                edit("Change shape",()->node.shape=type);
            ImGui.endCombo();
        }
        if (!node.inputs.containsKey("size")) vector("size","Size",node.vector.toVec3i(),v->node.vector=Vec3d.of(v));
        if (node.shape.usesAxis() && !node.inputs.containsKey("axis")
                && ImGui.beginCombo("Axis",String.valueOf("XYZ".charAt(Math.clamp(node.axis,0,2))))) {
            for (int axis=0;axis<3;axis++) {
                int selectedAxis=axis;
                if (ImGui.selectable(String.valueOf("XYZ".charAt(axis)),axis==node.axis))
                    edit("Axis",()->node.axis=selectedAxis);
            }
            ImGui.endCombo();
        }
        if (!node.inputs.containsKey("thickness"))
            integer("thickness","Shell thickness",node.thickness,v->node.thickness=Math.clamp(v,1,ShapeSpec.MAX_SIZE));
        if (node.shape.param1Label!=null && !node.inputs.containsKey("param1"))
            integer("param1",node.shape.param1Label,node.param1,v->node.param1=Math.clamp(v,0,ShapeSpec.MAX_SIZE));
        if (node.shape.param2Label!=null && !node.inputs.containsKey("param2"))
            integer("param2",node.shape.param2Label,node.param2,v->node.param2=Math.clamp(v,0,ShapeSpec.MAX_SIZE));
        if (!node.inputs.containsKey("block")) string("Outline block",node.block,v->node.block=v);
        if (!node.inputs.containsKey("fill")) {
            string("Fill block",node.fill,v->node.fill=v);
            if (ImGui.isItemHovered()) ImGui.setTooltip("Clear the fill block for a hollow shape.");
        }
    }

    private void number(String label,double value,java.util.function.DoubleConsumer setter) { number(null,label,value,setter); }
    /** A number field; with a parameter {@code key} it can hold an expression instead (Alt-click or right-click). */
    private void number(String key,String label,double value,java.util.function.DoubleConsumer setter) {
        if (key!=null && expressionField(key,label)) return;
        float[] field={(float)value};
        boolean edited=ImGui.dragFloat(label,field,0.05f,-Float.MAX_VALUE,Float.MAX_VALUE,"%.4g");
        if (ImGui.isItemActivated()) numericEdited=false;
        if (edited && Float.isFinite(field[0])) numericChange(()->setter.accept(field[0]));
        if (ImGui.isItemDeactivated()) numericEdited=false;
        if (ImGui.isItemHovered()) ImGui.setTooltip(key==null?"Drag left or right. Ctrl-click to type."
                :"Drag left or right. Ctrl-click to type. Alt-click or right-click for an expression.");
        if (key!=null) parameterMenu(key,Vec3d.fmt(value));
    }

    private void vector3d(String label,Vec3d value,java.util.function.Consumer<Vec3d> setter) { vector3d(null,label,value,setter); }
    /** Vector fields; {@code key} names the parameter ("size"), or "x,y,z" for three separate ones. */
    private void vector3d(String key,String label,Vec3d value,java.util.function.Consumer<Vec3d> setter) {
        ImGui.text(label.split("##",2)[0]);
        ImGui.pushID(label);
        for (int axis=0;axis<3;axis++) {
            int component=axis;
            number(componentKey(key,axis),String.valueOf("XYZ".charAt(axis)),value.get(axis),v->setter.accept(value.with(component,v)));
        }
        ImGui.popID();
    }

    private static String componentKey(String key,int axis) {
        if (key==null) return null;
        if (key.equals("x,y,z")) return String.valueOf("xyz".charAt(axis));
        return key+"."+"xyz".charAt(axis);
    }

    private void integer(String label,int value,java.util.function.IntConsumer setter) { integer(null,label,value,setter); }
    private void integer(String key,String label,int value,java.util.function.IntConsumer setter) {
        if (key!=null && expressionField(key,label)) return;
        int[] field={value};
        boolean edited=ImGui.dragInt(label,field,0.2f);
        if (ImGui.isItemActivated()) numericEdited=false;
        if (edited) numericChange(()->setter.accept(field[0]));
        if (ImGui.isItemDeactivated()) numericEdited=false;
        if (ImGui.isItemHovered()) ImGui.setTooltip(key==null?"Drag left or right. Ctrl-click to type."
                :"Drag left or right. Ctrl-click to type. Alt-click or right-click for an expression.");
        if (key!=null) parameterMenu(key,Integer.toString(value));
    }

    private void vector(String label,Vec3i value,java.util.function.Consumer<Vec3i> setter) { vector(null,label,value,setter); }
    private void vector(String key,String label,Vec3i value,java.util.function.Consumer<Vec3i> setter) {
        ImGui.text(label.split("##",2)[0]);
        ImGui.pushID(label);
        for (int axis=0;axis<3;axis++) {
            int component=axis;
            integer(componentKey(key,axis),String.valueOf("XYZ".charAt(axis)),value.get(axis),v->setter.accept(value.with(component,v)));
        }
        ImGui.popID();
    }

    // ------------------------------------------------------------------ parameter expressions

    /** Draws the expression of the selected node's parameter {@code key} in place of its field; false when it has none. */
    private boolean expressionField(String key,String label) {
        Node n=selected;
        String source=n.expressions.get(key);
        if (source==null) return false;
        String editing=n.id+"/"+key;
        boolean typing=editing.equals(expressionEditing);
        ImString field=typing?expressionDraft:new ImString(source,1024);
        ImGui.pushStyleColor(ImGuiCol.FrameBg,0.28f,0.20f,0.42f,1f);
        ImGui.inputText(label+"##expr",field);
        ImGui.popStyleColor();
        if (ImGui.isItemActivated()) { expressionEditing=editing; expressionDraft.set(field.get()); }
        if (ImGui.isItemDeactivatedAfterEdit()) {
            String text=field.get().strip();
            edit("Expression",()->{ if (text.isEmpty()) n.expressions.remove(key); else n.expressions.put(key,text); });
        }
        if (ImGui.isItemDeactivated()) expressionEditing=null;
        String value=n.id.equals(expressionNode)?expressionValues.get(key):null;
        if (ImGui.isItemHovered()) ImGui.setTooltip("Expression, e.g. ch(\"../Wall/size.y\") * 2. Right-click for options."
                +(value==null?"":"\n= "+value));
        parameterMenu(key,source);
        if (value==null) ImGui.textDisabled("   = ...");
        else if (value.startsWith("error: ")) {
            ImGui.pushTextWrapPos(0);
            ImGui.textColored(0.95f,0.45f,0.40f,1f,"   "+value.substring(7));
            ImGui.popTextWrapPos();
        }
        else ImGui.textDisabled("   = "+value);
        return true;
    }

    /** Right-click menu and Alt-click on a parameter field: add or delete its expression, copy it, paste a reference. */
    private void parameterMenu(String key,String current) {
        Node n=selected;
        boolean has=n.expressions.containsKey(key);
        if (!has && ImGui.isItemClicked() && ImGui.getIO().getKeyAlt()) {
            edit("Add expression",()->n.expressions.put(key,current));
            return;
        }
        if (!ImGui.beginPopupContextItem("##param-"+key)) return;
        ImGui.textDisabled(n.name+" / "+key);
        if (!has && ImGui.menuItem("Add expression","Alt click")) edit("Add expression",()->n.expressions.put(key,current));
        if (has && ImGui.menuItem("Delete expression")) {
            String last=n.id.equals(expressionNode)?expressionValues.get(key):null;
            edit("Delete expression",()->{
                if (last!=null && !last.startsWith("error: ")) NodeParams.assign(n,key,Double.parseDouble(last));
                n.expressions.remove(key);
            });
        }
        ImGui.separator();
        if (ImGui.menuItem("Copy parameter")) safely(()->{
            var at=ParamPaths.locate(root,n).orElseThrow();
            copiedParam=new CopiedParam(n.id,key);
            ImGui.setClipboardText(Expression.reference(ParamPaths.absolute(at,key)));
            message="Copied "+n.name+"/"+key+". Right-click another field and choose Paste relative reference.";
        });
        boolean canPaste=copiedParam!=null && !(copiedParam.node().equals(n.id) && copiedParam.key().equals(key));
        if (canPaste && ImGui.menuItem("Paste relative reference")) {
            CopiedParam from=copiedParam;
            edit("Paste relative reference",()->{
                var here=ParamPaths.locate(root,n).orElseThrow();
                var there=ParamPaths.locate(root,from.node()).orElseThrow(()->new IllegalArgumentException("The copied node is gone"));
                n.expressions.put(key,Expression.reference(ParamPaths.relative(here,there,from.key())));
            });
        }
        ImGui.endPopup();
    }

    private void numericChange(Runnable change) {
        if (!numericEdited) snapshot();
        numericEdited=true;
        change.run();
        lastNumericChange=System.nanoTime();
        changed=true;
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
