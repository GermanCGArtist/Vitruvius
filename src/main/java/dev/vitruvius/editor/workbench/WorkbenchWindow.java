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
import dev.liskov.ui.theme.MubTheme;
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
    private final PythonCodeEditor pythonEditor=new PythonCodeEditor();
    public boolean onPythonSuperKey(int key){return pythonEditor.onSuperKey(key);}
    private static List<String> blockIdCatalog;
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
    private final GraphHistory history=new GraphHistory();
    /** A change began after the last commit (a drag or slider): undo is possible before it is committed. */
    private boolean marked;
    private boolean dirty, changed=true;
    private boolean strokeActive, showInspector=true, fitOnPreviewArrival, navLoaded;
    private final Set<Vec3i> painted=new HashSet<>();
    private GraphEvaluator.Geometry preview;
    private String previewError="", failure, failureTrace;
    private Examples exampleRequest;
    private GraphEvaluator.NodeError previewNodeError;                   // the node the last evaluation failed on
    private List<String> previewErrorScope=List.of();
    private static final ExecutorService WORKER=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"vitruvius-assembly-preview");t.setDaemon(true);return t;});
    private CompletableFuture<Evaluation> pending;
    /** One preview evaluation: the geometry (null when it failed) and what each node of the evaluated scope made. */
    private record Evaluation(GraphEvaluator.Geometry geometry,Map<String,GraphEvaluator.NodeStats> stats,Map<String,Field.Image> images,
                              List<String> scope,String error,GraphEvaluator.NodeError nodeError,GraphEvaluator.Geometry ghost,String trace,
                              Map<String,Map<String,Object>> readouts,long generation,boolean draft,EvaluationTelemetry.Snapshot telemetry) {}
    /** Geometry of the templated nodes, drawn see-through in the preview; null when none. */
    private GraphEvaluator.Geometry ghost;
    /** Optional read-only snapshot of nearby Minecraft world blocks for contextual editing in the workbench. */
    private GraphEvaluator.Geometry worldRef;
    private boolean showWorldRef;
    private Map<String,GraphEvaluator.NodeStats> nodeStats=Map.of();
    private Map<String,Field.Image> fieldImages=Map.of();
    private Map<String,Map<String,Object>> assemblyReadouts=Map.of();
    private List<String> statsScope=List.of();
    /** Tells a superseded preview evaluation to stop, so the newest edit is evaluated next instead of queueing behind it. */
    private java.util.concurrent.atomic.AtomicBoolean pendingStop=new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicLong previewGeneration=new java.util.concurrent.atomic.AtomicLong(1L);
    private long pendingGeneration;
    private long pendingStartNs;
    private boolean lastPreviewWasDraft;
    private boolean wasOverlayBusy;
    /** Node results from earlier previews, so an edit only recomputes what it affects; only the worker thread uses it. */
    private final EvaluationCache previewCache=new EvaluationCache();
    /** Houdini's Copy Parameter: where it lives, for Paste Relative Reference. */
    private record ParamCopy(List<String> scope,String node,String key,Type type,String label) {}
    private ParamCopy paramClip;
    private final ImString refPath=new ImString(512);
    private boolean gridLoaded;
    private List<Path> choices=List.of();
    private List<Path> vgsChoices=List.of();
    private final Deque<Path> parents=new ArrayDeque<>();
    private String lastSaved;
    private long lastDiskCheckMs;
    private java.nio.file.attribute.FileTime loadedMtime;
    private boolean autoReload=true, diskChanged, scriptDialogOpen;
    private final ImString scriptText=new ImString(32768);
    private String scriptError="";
    { scriptText.inputData.isResizable=true; }
    private GraphEvaluator.Geometry bakeResult;
    private boolean writeCompanionManifest;
    private List<Path> assets=List.of();
    private List<Path> groups=List.of();
    private final ImString assetFilter=new ImString(128), openPath=new ImString(2048), saveName=new ImString(128);
    private final WorkbenchFolder saveFolder=new WorkbenchFolder(), bakeFolder=new WorkbenchFolder();
    private final AssetLibraryPanel assetLibrary = new AssetLibraryPanel();
    private final Set<String> hiddenAssetControls = new HashSet<>();
    private boolean showAssetTab, showAssetLibrary, saveToLiskov;
    private UUID assetLibraryId;
    private byte[] assetPreview;
    private AssemblyIo.Lasm assetDocument;

    private boolean library, groupsTab, saveRequest, saveDialogOpen, linkAfterSave, documentDialogOpen;
    private Boolean newRequest;
    private Path openRequest;
    private boolean numericEdited;
    private long lastNumericChange;
    private static final long NUMERIC_PREVIEW_DELAY = TimeUnit.MILLISECONDS.toNanos(75);
    private enum Layout { SPLIT, GRAPH, MODEL }
    private Layout layout=Layout.SPLIT;
    private boolean showTree = true;
    private String layoutKey;
    private float treeFraction = .37f;
    private float viewerFraction=.44f, parameterFraction=.32f;
    private int thumbnailRevision;
    private EditorSession session;
    /** Keys arrive between frames: they run at the start of the next frame, in the panel the pointer was over. */
    private final Deque<int[]> keys=new ArrayDeque<>();
    private Keymap.Lookup lookup=Keymap.DEFAULT_LOOKUP;
    private enum Area { NONE, GRAPH, VIEW }
    private Area area=Area.NONE;

    private final ViewportOverlay overlay=new ViewportOverlay(this,view);
    private final AnnotationInspector annotations=new AnnotationInspector(this,overlay);

    { nodes.select(selected); history.reset(root); }

    // ------------------------------------------------------------------ for the node editor

    AssemblyGraph graph() { return graph; }
    Node active() { return selected; }
    void setActive(Node n) { if (n!=null) { selected=n; tool="Inspect"; } }
    boolean flagged(Node n) { return n.id.equals(flag); }
    /** The last preview's failure if it is pinned to {@code n} in the graph on screen; it stays up until the next preview lands. */
    GraphEvaluator.NodeError nodeError(Node n) {
        var e=previewNodeError;
        return e!=null && e.nodeId.equals(n.id) && previewErrorScope.equals(scope)?e:null;
    }
    boolean inSubnet() { return !scope.isEmpty(); }
    void message(String text) { message=text; }

    // ------------------------------------------------------------------ for the viewport overlay and its panels

    private static final GraphEvaluator.Geometry NOTHING=new GraphEvaluator.Geometry();
    AssemblyGraph root() { return root; }
    List<String> scopePath() { return List.copyOf(scope); }
    GraphEvaluator.Geometry geometry() { return preview==null?NOTHING:preview; }
    boolean isDirty() { return dirty; }
    /** Why the graph on screen could not be evaluated, or null; the geometry shown is then the last that worked. */
    String failure() { return failure; }
    String failureTrace() { return failureTrace; }
    /** An interaction begins: what came before is its own undo step. */
    void beginChange() { history.commit(root); marked=true; dirty=true; }
    /** The graph changed in the middle of an interaction: evaluate it, record nothing yet. */
    void liveChange() { changed=true; dirty=true; }
    /** The interaction is over: everything since {@link #beginChange} becomes one undo step. */
    void endChange() { cleanGroupInputs(); history.commit(root); marked=false; dirty=true; changed=true; }
    /** The interaction was cancelled: the graph is exactly what it was. */
    void revertChange(boolean wasDirty) { restore(history.revert(root)); marked=false; dirty=wasDirty; changed=true; }
    /** A Curve node without points, wired into the active node if that is waiting for a curve. */
    Node addCurve() {
        Node user=selected, n=graph.add(Op.CURVE,"Curve");
        n.curvePoints=new ArrayList<>();
        n.canvasX=user.canvasX-GraphEdits.COLUMN; n.canvasY=user.canvasY-GraphEdits.ROW;
        user.sockets().stream().filter(s->user.inputType(s)==Type.CURVE && !user.inputs.containsKey(s)).findFirst().ifPresent(s->user.wire(s,n));
        selected=n; nodes.select(n);
        return n;
    }
    void showViewport() { if (layout==Layout.GRAPH) layout=Layout.SPLIT; }
    /** Selects a node on this level. For one inside an assembly on this level that is the assembly, whose instance it belongs to. */
    void reveal(Origin o) {
        if (o==null || o.find(root)==null) return;
        while (!(o.path().size()>=scope.size() && o.path().subList(0,scope.size()).equals(scope))) leave();
        Node n=graph.find(o.path().size()==scope.size()?o.node():o.path().get(scope.size()));
        selected=n; nodes.select(n); tool="Inspect"; showInspector=true; showAssetTab=false;
    }
    void pickBinding(Node handle,String channel) { annotations.startPick(handle,channel); message="Select the node with the parameter "+handle.name+" should edit"; }
    void splineSettings(Node n) { annotations.splineSettings(n); }
    void saveView() {
        if (session==null) return;
        session.setUiSetting("workbench.handles",String.join(",",List.of(overlay.showGuides+"",overlay.showHandles+"",overlay.selectedOnly+"",overlay.snapping+"",
                overlay.handleSize+"",overlay.handleOpacity+"",overlay.insert.name(),overlay.showFindings+"",overlay.infos+"",annotations.panel+"")));
    }
    private void loadView(EditorSession session) {
        String[] v=session.uiSetting("workbench.handles","").split(",");
        if (v.length!=10) return;
        try {
            overlay.showGuides=Boolean.parseBoolean(v[0]); overlay.showHandles=Boolean.parseBoolean(v[1]); overlay.selectedOnly=Boolean.parseBoolean(v[2]);
            overlay.snapping=Boolean.parseBoolean(v[3]); overlay.handleSize=Math.clamp(Float.parseFloat(v[4]),.4f,3); overlay.handleOpacity=Math.clamp(Float.parseFloat(v[5]),.1f,1);
            overlay.insert=SplineEditor.Insert.valueOf(v[6]); overlay.showFindings=Boolean.parseBoolean(v[7]); overlay.infos=Boolean.parseBoolean(v[8]); annotations.panel=Boolean.parseBoolean(v[9]);
        } catch (IllegalArgumentException ignored) { }                       // a damaged setting keeps the defaults
    }
    void graphUpdated() { dirty=true; changed=true; }
    void showLibrary() { if (!library) toggleLibrary(); }
    void bake(Node n) { bakeDialog(n.id); }
    void preview(Node n) {
        if (!GraphEdits.previewable(n.type())) { message=n.name+" makes "+n.type().name().toLowerCase(Locale.ROOT).replace('_',' ')+", not geometry, a curve or a field"; return; }
        if (!flag.equals(n.id)) { flag=n.id; changed=true; fitOnPreviewArrival=true; }
        tool="Inspect";
    }
    /** Double click or Tab: step into an assembly node, or open a linked .lasm. */
    void openNode(Node n) {
        if (n.assembly!=null) enter(n);
        else if (n.op==Op.SOURCE && n.path.endsWith(".lasm")) openLinked(n);
    }
    void toggleGroup() {
        if (overlay.editing() || selected!=null && selected.op==Op.CURVE) { overlay.toggle(); return; }
        if (selected!=null && selected.assembly!=null) enter(selected);
        else if (!scope.isEmpty()) leave();
    }
    void leaveGroup() { if (!scope.isEmpty()) leave(); }

    /** An undoable graph change; on an error nothing changes and the message says why. */
    void edit(String what,Runnable change) { apply(what,change); }
    /** {@link #edit}, returning null or why the change failed (and was undone). */
    private String apply(String what,Runnable change) {
        if (overlay.busy()) overlay.cancel();                                // an unfinished drag must not end up in this undo step
        history.commit(root); marked=false;
        try { change.run(); cleanGroupInputs(); }
        catch (RuntimeException e) {
            restore(history.revert(root));
            message=what+": "+Objects.toString(e.getMessage(),e.getClass().getSimpleName());
            return message;
        }
        history.commit(root); dirty=true; changed=true;
        if (graph.nodes.stream().noneMatch(n->n.id.equals(flag))) flag=graph.output;
        if (!graph.nodes.contains(selected)) selected=graph.find(graph.output);
        return null;
    }
    /** A clean document already has an undo baseline. Avoid serializing it on mouse-down. */
    void snapshotMove() {
        if (overlay.busy()) overlay.cancel();
        if (marked) history.commit(root);
        marked = dirty = true;
    }

    void finishMove(Set<String> moved) {
        if (graph != root) return; // Nested moves affect the enclosing assembly.
        history.commitMove(root, moved);
        marked = false;
    }

    void snapshot() {
        if (overlay.busy()) overlay.cancel();
        history.commit(root); marked=true; dirty=true;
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
    String selfTestArea() { return area+""; }
    boolean selfTestCanUndo() { return canUndo(); }
    ViewportOverlay selfTestOverlay() { return overlay; }
    SolidView selfTestView() { return view; }
    void selfTestExample(String id) { Examples e=Examples.find(id); newDocument(session!=null?session:EditorSession.get(),e.title(),e.graph()); open=true; }
    public long selfTestCollapsed() { return graph.nodes.stream().filter(n->n.collapsed).count(); }
    public int selfTestNodes() { return graph.nodes.size(); }

    public void selfTestLargeGraph() {
        newAssembly(session,false);
        Node source=graph.add(Op.PYTHON,"Large solid");
        source.code="# @parallel 12\nx=task_index*8\ngeo.fill(x,0,0,x+7,31,95,'stone')";
        graph.find(graph.output).wire("geometry",source);
        source.canvasX=0; source.canvasY=0;
        for (int i=0;i<997;i++) {
            Node branch=graph.add(Op.TRANSFORM,"Branch "+i).wire("geometry",source);
            branch.canvasX=(1+i%32)*GraphEdits.COLUMN;
            branch.canvasY=(1+i/32)*GraphEdits.ROW;
        }
        graph.find(graph.output).canvasX=0;
        graph.find(graph.output).canvasY=GraphEdits.ROW;
        selected=source;
        history.reset(root);
        reset();
    }

    public boolean selfTestLargeReady() {
        return previewReady() && previewError.isEmpty() && preview.blocks.size()==294912 && graph.nodes.size()==1000;
    }

    public boolean selfTestCanvas(int frame, boolean drag) {
        return nodes.testCanvas(frame,drag);
    }

    public void selfTestLayout(String mode) {
        layout=Layout.valueOf(mode);
        view.perspective=layout==Layout.MODEL;
        view.fit();
    }

    // ------------------------------------------------------------------ documents

    private static AssemblyGraph emptyGraph() {
        AssemblyGraph graph=new AssemblyGraph();
        Node shape=graph.add(Op.SHAPE,"Shape Generator");
        graph.output=graph.add(Op.OUTPUT,"Assembly Output").wire("geometry",shape).id;
        GraphEdits.arrange(graph);
        return graph;
    }

    private void newAssembly(EditorSession session,boolean example) {
        newDocument(session,example?"Shelving":"Assembly",example?AssemblyGraph.shelf():emptyGraph());
    }
    private void newDocument(EditorSession session,String title,AssemblyGraph next) {
        var project=session.scene().activeProject();
        directory=project==null?session.schematicsDir():session.projectDir(project);
        root=graph=next;
        name.set(title);
        document=new AssemblyIo.Lasm(name.get()); file=null; lastSaved=null; loadedMtime=null; diskChanged=false;
        selected=graph.nodes.getFirst(); flag=graph.output; changed=true; dirty=false;
        history.reset(root); marked=false; scope.clear(); cameras.clear(); parents.clear();
        tool="Inspect"; message="";
        reset();
    }
    private void reset() { overlay.reset(); annotations.reset(); preview=null; failure=null; assemblyReadouts=Map.of(); nodes.resetDocument(); nodes.select(selected); nodes.frame(); fitOnPreviewArrival=true; }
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
        flag=graph.output; file=null; loadedMtime=null; diskChanged=false; scope.clear(); cameras.clear(); parents.clear(); history.reset(root); marked=false;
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
            if (!VgsReload.isAssemblyFile(target))
                throw new IOException("Choose a .lasm or .vgs assembly");
            String saved=Files.readString(target);
            AssemblyIo.Lasm next;
            String nextFlag;
            if (VgsReload.isVgs(target)) {
                VgsReload.Loaded loaded=VgsReload.fromScript(saved);
                next=new AssemblyIo.Lasm(VgsReload.stripExtension(target.getFileName().toString()));
                next.graph=loaded.graph();
                nextFlag=loaded.outcome().display()!=null?loaded.outcome().display():next.graph.output;
            } else {
                next=AssemblyIo.read(target);
                ProceduralAssets.validateSources(next, target.toAbsolutePath().getParent());
                if (next.graph==null) throw new IOException("This assembly uses the scene hierarchy. Open it in the Scene window.");
                nextFlag=next.graph.output;
            }
            file=target.toAbsolutePath().normalize(); directory=file.getParent();
            document=next; root=graph=next.graph; scope.clear(); cameras.clear();
            flag=nextFlag; selected=graph.find(flag);
            name.set(next.name); dirty=false; changed=true; tool="Inspect"; message="";
            lastSaved=saved;
            loadedMtime=Files.getLastModifiedTime(file);
            diskChanged=false;
            relayoutLegacy(root);
            history.reset(root); marked=false;
            reset();
        } catch (Exception e) {
            if (file!=null && target.toAbsolutePath().normalize().equals(file) && Files.isRegularFile(target)) {
                try { loadedMtime=Files.getLastModifiedTime(target); } catch (IOException ignored) {}
            }
            message=e.getMessage();
        }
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
    private boolean canUndo() { return marked || history.canUndo(); }
    private void history(boolean forward) {
        AssemblyGraph next=forward?history.redo(root):history.undo(root);
        marked=false;
        if (next==null) return;
        restore(next);
        changed=true; dirty=true;
    }

    // ------------------------------------------------------------------ keys

    public void key(EditorSession s,int key,int mods) { key(s,key,mods,Keymap.DEFAULT_LOOKUP); }
    public void key(EditorSession s,int key,int mods,Keymap.Lookup keys) {
        lookup=keys;
        if (documentDialogOpen || saveDialogOpen || bakeId!=null) return;
        if (overlay.busy()) {
            if (keys.matches("undo",key,mods)) { overlay.cancel(); return; }
            if (keys.matches("save",key,mods) || keys.matches("node.save.as",key,mods)) { message="Finish (Enter) or cancel (Escape) the edit in the viewport first"; return; }
            this.keys.add(new int[]{key,mods});
            return;
        }
        if (keys.matches("undo",key,mods)) { history(false); return; }
        if (keys.matches("redo",key,mods) || keys.matches("redo.alt",key,mods)) { history(true); return; }
        if (keys.matches("node.save.as",key,mods)) { promptSave(false); return; }
        if (keys.matches("save",key,mods)) { saveOrPrompt(s,false); return; }
        this.keys.add(new int[]{key,mods});
    }
    private static final List<String> VIEW_KEYS=List.of("view.front","view.back","view.right","view.left","view.top","view.bottom",
            "view.flip","view.orbit.left","view.orbit.right","view.orbit.up","view.orbit.down","view.ortho");
    private void runKeys() {
        while (!keys.isEmpty()) {
            int[] k=keys.poll(); int key=k[0], mods=k[1];
            if (bakeId!=null) continue;                                       // the bake dialog is modal
            if (view.flying()) continue;                                      // W A S D Q E fly the viewport
            if (overlay.key(key,mods,lookup,area==Area.VIEW)) continue;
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
        if (ProceduralAssets.version(document) != null) {
            if (link && !dirty && file != null) {
                session.placeAsset(file, session.placeBlock());
                return;
            }
            showAssetTab = true;
            showInspector = true;
            if (layout == Layout.MODEL) layout = Layout.SPLIT;
            message = "Use Save to library to create a new asset version";
        } else if (file==null || VgsReload.isVgs(file)) promptSave(link);
        else safely(()->{
            String filename=file.getFileName().toString();
            save(session,file.getParent(),filename.substring(0,filename.length()-".lasm".length()),link);
        });
    }

    private void save(EditorSession session,Path folder,String stem,boolean link) throws IOException {
        save(session,folder,stem,link,false);
    }

    private void save(EditorSession session,Path folder,String stem,boolean link,boolean overwrite) throws IOException {
        Path target=target(folder,stem,".lasm");
        if (target.equals(file) && ProceduralAssets.version(document) != null)
            throw new IOException("Use Save to library to create a new asset version");
        if (Files.exists(target)) {
            if (!target.equals(file)) {
                if (!overwrite)
                    throw new IOException("File already exists: "+target.getFileName()+"; pass overwrite=true or save under a new name.");
                if (isLibraryAssetFile(target))
                    throw new IOException("Use Save to library to create a new asset version");
            } else if (!overwrite && !Objects.equals(lastSaved,Files.readString(target))) {
                throw new IOException("Name exists or changed on disk. Save under a new name.");
            }
        }
        AssemblyGraph savedGraph=root.copy();
        savedGraph.rebaseSources(directory,target.getParent());
        GraphEdits.markVertical(savedGraph);
        savedGraph.validate();
        String title=target.equals(file)?name.get():stem;
        if (ProceduralAssets.version(document) != null) {
            var ordinary = new AssemblyIo.Lasm(title);
            ordinary.extra = document.extra.deepCopy();
            ordinary.extra.remove("asset");
            document = ordinary;
        }
        document.name=title;
        document.graph=savedGraph;
        AssemblyIo.write(document,target);
        name.set(title);
        file=target;
        lastSaved=Files.readString(file);
        loadedMtime=Files.getLastModifiedTime(file);
        diskChanged=false;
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

    private void requestExample(EditorSession session,Examples example) {
        if (dirty) { exampleRequest=example; newRequest=false; openRequest=null; }
        else safely(()->newDocument(session,example.title(),example.graph()));
    }
    private void requestNew(EditorSession session,boolean example) {
        exampleRequest=null;
        if (dirty) { newRequest=example; openRequest=null; }
        else newAssembly(session,example);
    }

    private void drawDocumentDialog(EditorSession session) {
        if ((newRequest!=null || openRequest!=null) && !documentDialogOpen) ImGui.openPopup("Unsaved assembly");
        documentDialogOpen=ImGui.beginPopupModal("Unsaved assembly",ImGuiWindowFlags.AlwaysAutoResize);
        if (!documentDialogOpen) return;
        ImGui.text("Discard unsaved changes to "+name.get()+"?");
        if (ImGui.button("Discard changes")) {
            if (exampleRequest!=null) { Examples e=exampleRequest; exampleRequest=null; safely(()->newDocument(session,e.title(),e.graph())); }
            else if (newRequest!=null) newAssembly(session,newRequest);
            else { loadFile(openRequest); if (!dirty) parents.clear(); }
            newRequest=null;
            openRequest=null;
            ImGui.closeCurrentPopup();
        }
        ImGui.sameLine();
        if (ImGui.button("Cancel") || ImGui.isKeyPressed(ImGuiKey.Escape)) {
            newRequest=null;
            openRequest=null;
            exampleRequest=null;
            ImGui.closeCurrentPopup();
        }
        ImGui.endPopup();
    }
    private void reloadPreservingView() {
        if (file==null || !Files.isRegularFile(file)) return;
        String prevSelected=selected==null?null:selected.name;
        float panX=nodes.panX, panY=nodes.panY, zoom=nodes.zoom;
        Path target=file;
        loadFile(target);
        if (message.isEmpty()) {
            nodes.panX=panX; nodes.panY=panY; nodes.zoom=zoom;
            if (prevSelected!=null) {
                Node match=graph.nodes.stream().filter(n->n.name.equals(prevSelected)).findFirst()
                        .orElseGet(()->graph.nodes.stream().filter(n->n.name.equalsIgnoreCase(prevSelected)).findFirst().orElse(null));
                if (match!=null) { selected=match; nodes.select(match); }
            }
            fitOnPreviewArrival=false;
            message="Reloaded "+target.getFileName();
        }
    }

    private static boolean isLibraryAssetFile(Path target) {
        try {
            return ProceduralAssets.version(AssemblyIo.read(target)) != null;
        } catch (IOException | RuntimeException ignored) {
            return false;
        }
    }
    private void checkDiskReload() {
        if (file==null) return;
        long now=System.currentTimeMillis();
        if (now-lastDiskCheckMs<500) return;
        lastDiskCheckMs=now;
        if (!Files.isRegularFile(file)) return;
        try {
            var mtime=Files.getLastModifiedTime(file);
            if (Objects.equals(mtime,loadedMtime)) return;
            String disk=Files.readString(file);
            if (Objects.equals(disk,lastSaved)) { loadedMtime=mtime; diskChanged=false; return; }
            if (autoReload && !dirty) reloadPreservingView();
            else diskChanged=true;
        } catch (IOException ignored) {}
    }
    private void refresh() {
        checkDiskReload();
        var perf=dev.vitruvius.perf.PerfMonitor.get();
        boolean live=overlay.busy();                                          // a drag: show every finished result, then evaluate the newest state
        if (wasOverlayBusy && !live && lastPreviewWasDraft) {
            changed=true;                                                     // automatic full-detail rebuild on drag release
        }
        wasOverlayBusy=live;
        if (pending!=null && pending.isDone()) {
            boolean stale = (changed && !live);
            try {
                Evaluation result=pending.join();
                if (stale || result.generation()!=pendingGeneration) {
                    perf.incCounter(dev.vitruvius.perf.PerfCounter.PREVIEW_STALE_REJECTED);
                } else {
                    nodeStats=result.stats(); fieldImages=result.images(); statsScope=result.scope(); assemblyReadouts=result.readouts();
                    previewNodeError=result.nodeError(); previewErrorScope=result.scope();
                    failure=result.error(); failureTrace=result.trace();
                    if (result.error()!=null) previewError=result.error();
                    else {
                        preview=result.geometry();
                        ghost=result.ghost();
                        lastPreviewWasDraft=result.draft();
                        if (fitOnPreviewArrival) { view.fit(); fitOnPreviewArrival=false; }
                    }
                    perf.recordPreviewLatency(System.nanoTime()-pendingStartNs,result.draft());
                    if (result.draft()) perf.incCounter(dev.vitruvius.perf.PerfCounter.PREVIEW_DRAFT_BUILDS);
                    else perf.incCounter(dev.vitruvius.perf.PerfCounter.PREVIEW_COMMIT_BUILDS);
                    if (result.telemetry()!=null) {
                        var t=result.telemetry();
                        perf.addCounter(dev.vitruvius.perf.PerfCounter.PREVIEW_CACHE_HITS,t.cacheHits());
                        perf.addCounter(dev.vitruvius.perf.PerfCounter.PREVIEW_CACHE_MISSES,t.cacheMisses());
                        perf.addCounter(dev.vitruvius.perf.PerfCounter.PREVIEW_REGENERATED_NODES,t.regeneratedNodes());
                        perf.addCounter(dev.vitruvius.perf.PerfCounter.PREVIEW_SKIPPED_BRANCHES,t.skippedBranches());
                    }
                    var cs=previewCache.stats();
                    perf.setCounter(dev.vitruvius.perf.PerfCounter.PREVIEW_CACHE_EVICTIONS,cs.evictions());
                }
            }
            catch (CompletionException e) {
                if (!stale) {
                    previewError=Objects.toString(e.getCause().getMessage(),e.getCause().getClass().getSimpleName());
                    failure=previewError; failureTrace=trace(e.getCause());
                    previewNodeError=null;
                }
            }
            catch (CancellationException ignored) {
                perf.incCounter(dev.vitruvius.perf.PerfCounter.PREVIEW_STALE_REJECTED);
            }
            pending=null;
            perf.setCounter(dev.vitruvius.perf.PerfCounter.PREVIEW_QUEUE_DEPTH,0L);
        }
        if (changed && pending!=null && !live) {
            pending.cancel(true);
            pendingStop.set(true);
            pending=null;
            perf.incCounter(dev.vitruvius.perf.PerfCounter.PREVIEW_CANCELLED);
            perf.setCounter(dev.vitruvius.perf.PerfCounter.PREVIEW_QUEUE_DEPTH,0L);
        }
        if (changed && pending==null
                && (lastNumericChange==0 || System.nanoTime()-lastNumericChange>=NUMERIC_PREVIEW_DELAY)) {
            AssemblyGraph snapshot=root.copy(); String id=flag; Path base=directory; var path=List.copyOf(scope);
            var stop=new java.util.concurrent.atomic.AtomicBoolean(); var cache=previewCache;
            long gen=previewGeneration.incrementAndGet();
            boolean draft=live;
            pendingStop=stop;
            pendingGeneration=gen;
            pendingStartNs=System.nanoTime();
            pending=CompletableFuture.supplyAsync(()->{
                synchronized (cache) {                                      // one run at a time uses the cache
                    cache.keyedBy(base);
                    try { return evaluateWithStats(snapshot,path,base,id,stop::get,cache,gen,draft); }
                    finally { cache.retain(snapshot); }
                }
            },WORKER);
            perf.setCounter(dev.vitruvius.perf.PerfCounter.PREVIEW_QUEUE_DEPTH,1L);
            changed=false; previewError="";                                  // the last preview stays up until the new one is ready
        }
    }

    // ------------------------------------------------------------------ drawing

    /** The wheel while the viewport flies sets the fly speed; true when it was used. */
    public boolean flyScroll(double dy) { return open && view.flyScroll(dy); }

    public void draw(EditorSession session) {
        this.session=session;
        String nextLayout = session.workspaces.layoutKey(session) + ".workbench";
        if (!nextLayout.equals(layoutKey)) {
            layoutKey = nextLayout;
            loadLayout(session);
        }
        if (!navLoaded) {
            nodes.trackpadNav=session.flag("nodeTrackpadNav",nodes.trackpadNav);
            nodes.invertTrackpadPan=session.flag("nodeTrackpadInvert",nodes.invertTrackpadPan);
            nodes.showInfo=session.flag("nodeInfo",nodes.showInfo);
            loadView(session);
            navLoaded=true;
        }
        if (directory==null) {
            var project=session.scene().activeProject();
            directory=project==null?session.schematicsDir():session.projectDir(project);
        }
        // a click elsewhere in the window ends an unfinished viewport operation before anything reacts to the click
        if (overlay.busy() && area!=Area.VIEW && (ImGui.isMouseClicked(0) || ImGui.isMouseClicked(1))) overlay.cancel();
        runKeys();
        refresh();
        pythonEditor.tickExternalWatch(graph,(target,disk)->edit("External Python script",()->target.code=disk));
        var vp=ImGui.getMainViewport();
        float workspaceBar = dev.vitruvius.editor.view.Workspaces.height();
        ImGui.setNextWindowPos(vp.getPosX(),vp.getPosY() + workspaceBar);
        ImGui.setNextWindowSize(vp.getSizeX(),vp.getSizeY() - workspaceBar);
        ImGui.setNextWindowBgAlpha(1);
        ImGui.begin("Assembly workbench",ImGuiWindowFlags.NoTitleBar|ImGuiWindowFlags.NoMove|ImGuiWindowFlags.NoResize|ImGuiWindowFlags.NoDocking);
        ImGui.pushStyleVar(ImGuiStyleVar.ItemSpacing,8*Ui.s(),6*Ui.s());
        toolbar(session);
        drawBake();
        drawSaveDialog(session);
        drawDocumentDialog(session);
        drawScriptDialog();
        pythonEditor.drawPopOut(graph,selected,selected!=null?nodeError(selected):null,WorkbenchWindow::blockIds,
                (target,code)->edit("Python script",()->target.code=code));

        float w=ImGui.getContentRegionAvailX(), h=ImGui.getContentRegionAvailY();
        boolean rightTree = layout == Layout.SPLIT && (showTree || library);
        if (!rightTree && (showTree || library)) drawBrowser(Math.min(210 * Ui.s(), w * .22f), h);
        float side = rightTree ? Math.min(290 * Ui.s(), w * .28f) : 0;
        float mainWidth = ImGui.getContentRegionAvailX() - (rightTree ? side + 8 * Ui.s() : 0);
        if (layout!=Layout.GRAPH) drawViewport(session,layout==Layout.MODEL?mainWidth:Math.max(1,mainWidth*viewerFraction),h);
        else { view.hovered=false; strokeActive=false; painted.clear(); }
        if (layout==Layout.SPLIT) {
            ImGui.sameLine(0,0);
            if (splitter("Resize viewport",5,h,ImGuiMouseCursor.ResizeEW))
                viewerFraction=Math.clamp(viewerFraction+ImGui.getIO().getMouseDelta().x/mainWidth,.28f,.72f);
            ImGui.sameLine();
        }
        if (rightTree) {
            float graphWidth = Math.max(1, ImGui.getContentRegionAvailX() - side - 8 * Ui.s());
            drawWorkspace(session, graphWidth, h, false);
            ImGui.sameLine();
            ImGui.beginChild("##workbench_right", side, h, false);
            drawBrowser(0, showInspector ? Math.max(80 * Ui.s(), h * treeFraction) : h);
            if (showInspector) {
                if (splitter("Resize assembly tree", ImGui.getContentRegionAvailX(), 5 * Ui.s(), ImGuiMouseCursor.ResizeNS)) {
                    treeFraction = Math.clamp(treeFraction + ImGui.getIO().getMouseDelta().y / Math.max(1, h), .15f, .8f);
                }
                panelTitle(showAssetTab ? "Asset" : "Properties");
                drawWorkbenchInspector(session, 0);
            }
            ImGui.endChild();
        } else if (layout!=Layout.MODEL) drawWorkspace(session, 0, h, true);
        else nodes.hovered=false;
        area=nodes.hovered?Area.GRAPH:view.hovered?Area.VIEW:Area.NONE;
        ImGui.popStyleVar();
        ImGui.end();
        if (!ImGui.isMouseDown(0)) {
            session.setUiSetting(layoutKey, layout.name() + "," + viewerFraction + "," + parameterFraction + ","
                    + treeFraction + "," + showTree + "," + showInspector);
        }
    }

    private void loadLayout(EditorSession session) {
        String[] parts = session.uiSetting(layoutKey, "SPLIT,.44,.32,.37,true,true").split(",");
        if (parts.length != 6) return;
        try {
            layout = Layout.valueOf(parts[0]);
            viewerFraction = Math.clamp(Float.parseFloat(parts[1]), .28f, .72f);
            parameterFraction = Math.clamp(Float.parseFloat(parts[2]), .15f, .7f);
            treeFraction = Math.clamp(Float.parseFloat(parts[3]), .15f, .8f);
            showTree = Boolean.parseBoolean(parts[4]);
            showInspector = Boolean.parseBoolean(parts[5]);
        } catch (IllegalArgumentException ignored) {
            // Keep the initialized values when a layout setting is damaged.
        }
    }

    private void drawBrowser(float side,float h) {
        ImGui.beginChild("##side",side,h,true);
        panelTitle("Assemblies");
        if (ImGui.selectable(Ui.fitEnd(name.get(),ImGui.getContentRegionAvailX())+"###root",scope.isEmpty()))
            while (!scope.isEmpty()) leave();
        Ui.tooltip(name.get());
        hierarchy(root,new ArrayList<>(),0);
        if (library) {
            ImGui.separator();
            if (ImGui.smallButton("Graph sources")) showAssetLibrary=false;
            ImGui.sameLine();
            if (ImGui.smallButton("Asset library")) showAssetLibrary=true;
            if (showAssetLibrary) assetLibrary.draw(session, true);
            else drawLibrary();
        }
        ImGui.endChild();
        ImGui.sameLine();
    }

    private void drawViewport(EditorSession session,float viewerWidth,float h) {
        ImGui.beginChild("##viewer",viewerWidth,h,false);
        if (!gridLoaded) {
            view.grid=session.flag("workbenchGrid",true);
            view.axes=session.flag("workbenchAxes",true);
            view.showSymmetry=session.flag("workbenchSymmetry",false);
            try { view.symmetryAxis=SymmetryCheck.Axis.valueOf(session.uiSetting("workbenchSymmetryAxis",SymmetryCheck.Axis.X.name())); }
            catch (IllegalArgumentException ignored) {}
            if (view.symmetrySources==null) view.symmetrySources=new WorkbenchFiles(Path.of("."));
            gridLoaded=true;
        }
        ImGui.alignTextToFramePadding();
        panelTitle("Viewport");
        toolbarItem("Fit");
        if (ImGui.button("Fit")) view.fit();
        Ui.tooltip("Frame the entire model. Middle drag orbits, Shift + middle drag pans, wheel zooms at the pointer.");
        toolbarItem("Grid",ImGui.getFrameHeight());
        if (ImGui.checkbox("Grid",view.grid)) { view.grid=!view.grid; session.setFlag("workbenchGrid",view.grid); }
        Ui.tooltip("Ground grid on y = 0: one line per block, brighter every 16 (chunk borders). X axis red, Z axis blue.");
        toolbarItem("Axes",ImGui.getFrameHeight());
        if (ImGui.checkbox("Axes",view.axes)) { view.axes=!view.axes; session.setFlag("workbenchAxes",view.axes); }
        Ui.tooltip("Show which way X, Y and Z point.");
        toolbarItem("Perspective",ImGui.getFrameHeight());
        if (ImGui.checkbox("Perspective",view.perspective)) view.view("view.ortho");
        Ui.tooltip("Perspective view (Numpad 5). Hold the right mouse button to fly: move the mouse to look, W A S D to move,"
                +" Q E down / up, Shift faster, wheel sets the speed. Middle mouse still orbits, Shift + middle pans.");
        toolbarItem("Symmetry",ImGui.getFrameHeight());
        if (ImGui.checkbox("Symmetry",view.showSymmetry)) { view.showSymmetry=!view.showSymmetry; session.setFlag("workbenchSymmetry",view.showSymmetry); }
        Ui.tooltip("Highlight symmetry mismatches across the bounding-box center in red.");
        if (view.showSymmetry) {
            toolbarItem("", 80*Ui.s());
            ImGui.setNextItemWidth(80*Ui.s());
            if (ImGui.beginCombo("##symmetry-axis", view.symmetryAxis.label)) {
                for (SymmetryCheck.Axis ax : SymmetryCheck.Axis.values()) {
                    if (ImGui.selectable(ax.label, ax==view.symmetryAxis)) {
                        view.symmetryAxis=ax;
                        session.setUiSetting("workbenchSymmetryAxis", ax.name());
                    }
                }
                ImGui.endCombo();
            }
        }
        toolbarItem("World ref",ImGui.getFrameHeight());
        if (ImGui.checkbox("World ref",showWorldRef)) {
            showWorldRef=!showWorldRef;
            worldRef=showWorldRef?captureWorldRef(session):null;
        }
        Ui.tooltip("Show a translucent reference snapshot of nearby Minecraft world blocks around the active assembly or player.");
        viewportTools(session);
        float problems=annotations.open()?Math.min(ImGui.getContentRegionAvailY()*.32f,150*Ui.s()):0;
        view.stale=failure!=null && preview!=null;
        ImGui.beginChild("##solid",0,problems>0?-problems:0,true,ImGuiWindowFlags.NoScrollbar|ImGuiWindowFlags.NoScrollWithMouse);
        GraphEvaluator.Geometry viewGhost=combinedGhost();
        SolidView.Hit hit=view.draw(preview,viewGhost,Math.max(1,ImGui.getContentRegionAvailX()),Math.max(1,ImGui.getContentRegionAvailY()-ImGui.getFrameHeightWithSpacing()));
        if (!ImGui.isMouseDown(0)) { strokeActive=false; painted.clear(); }
        if (hit!=null && !overlay.consumed && ImGui.isMouseClicked(0) && selected.op==Op.EDIT && !tool.equals("Inspect")) strokeActive=true;
        if (hit!=null && strokeActive) paint(hit);
        String status=view.flyStatus()!=null?view.flyStatus():!previewError.isEmpty()?previewError:preview==null?"Evaluating...":preview.field!=null?fieldStatus(preview):hit!=null && preview.blocks.containsKey(hit.block())?
                hit.block()+"   "+preview.blocks.get(hit.block()).state()+winner(hit.block()):
                preview.blocks.size()+" blocks   /   "+preview.regions.size()+" region boxes   /   "+preview.overlaps+" overlaps"
                        +(pending!=null?"   /   updating...":"");
        ImGui.textDisabled(status);
        ImGui.endChild();
        overlay.popups();
        if (problems>0) { ImGui.beginChild("##problems",0,0,false); annotations.panel(); ImGui.endChild(); }
        else overlay.clearPreview();
        ImGui.endChild();
    }
    /** Combines templated node ghosts with the optional world context reference without mutating either. */
    private GraphEvaluator.Geometry combinedGhost() {
        if (!showWorldRef || worldRef == null || worldRef.blocks.isEmpty()) return ghost;
        if (ghost == null || ghost.blocks.isEmpty()) return worldRef;
        GraphEvaluator.Geometry merged = new GraphEvaluator.Geometry();
        merged.blocks.putAll(worldRef.blocks);
        merged.blocks.putAll(ghost.blocks);
        return merged;
    }

    private static GraphEvaluator.Geometry captureWorldRef(EditorSession session) {
        var mc = net.minecraft.client.Minecraft.getInstance();
        if (mc == null || mc.level == null) return null;
        Vec3i origin = Vec3i.ZERO;
        if (session != null && session.selection.active() != null
                && session.scene().byId(session.selection.active()) instanceof dev.vitruvius.editor.core.Node active) {
            origin = session.scene().worldTransform(active).pos();
        } else if (mc.player != null) {
            var bp = mc.player.blockPosition();
            origin = new Vec3i(bp.getX(), bp.getY(), bp.getZ());
        }
        GraphEvaluator.Geometry out = new GraphEvaluator.Geometry();
        int r = 14, minY = mc.level.getMinY(), maxY = mc.level.getMaxY();
        var mpos = new net.minecraft.core.BlockPos.MutableBlockPos();
        int count = 0, limit = 8192;
        for (int dy = -6; dy <= 12 && count < limit; dy++) {
            int wy = origin.y() + dy;
            if (wy < minY || wy >= maxY) continue;
            for (int dz = -r; dz <= r && count < limit; dz++) {
                for (int dx = -r; dx <= r && count < limit; dx++) {
                    mpos.set(origin.x() + dx, wy, origin.z() + dz);
                    var st = mc.level.getBlockState(mpos);
                    if (st.isAir()) continue;
                    out.blocks.put(new Vec3i(dx, dy, dz),
                            new GraphEvaluator.Cell(dev.vitruvius.shape.mc.BlockParsing.format(st), null));
                    count++;
                }
            }
        }
        return out;
    }

    /** Splines, handles and findings: what the viewport shows besides blocks. */
    private void viewportTools(EditorSession session) {
        toolbarItem("Edit Spline");
        if (Ui.button("Edit Spline",overlay.editing(),true,0,"Edit the selected Curve node, or the asset's own route, in the viewport (Tab)") && !overlay.toggle())
            message="Select a Curve node, or an asset with a curve handle";
        toolbarItem("Create Spline");
        if (ImGui.button("Create Spline")) overlay.create();
        Ui.tooltip("Add a Curve node and draw its points with clicks. Enter finishes, Escape cancels.");
        toolbarItem("Handles");
        if (ImGui.button("Handles")) ImGui.openPopup("##handle-view");
        if (ImGui.beginPopup("##handle-view")) {
            if (ImGui.checkbox("Show Guides",overlay.showGuides)) { overlay.showGuides=!overlay.showGuides; saveView(); }
            if (ImGui.checkbox("Show Handles",overlay.showHandles)) { overlay.showHandles=!overlay.showHandles; saveView(); }
            if (ImGui.checkbox("Show Selected Handles Only",overlay.selectedOnly)) { overlay.selectedOnly=!overlay.selectedOnly; saveView(); }
            if (ImGui.checkbox("Enable Handle Snapping",overlay.snapping)) { overlay.snapping=!overlay.snapping; saveView(); }
            Ui.tooltip("Hold Ctrl while dragging for the opposite.");
            float[] size={overlay.handleSize}, opacity={overlay.handleOpacity};
            ImGui.setNextItemWidth(140*Ui.s());
            if (ImGui.sliderFloat("Handle Size",size,.4f,3,"%.1f")) { overlay.handleSize=size[0]; saveView(); }
            ImGui.setNextItemWidth(140*Ui.s());
            if (ImGui.sliderFloat("Handle Opacity",opacity,.1f,1,"%.1f")) { overlay.handleOpacity=opacity[0]; saveView(); }
            ImGui.separator();
            if (ImGui.checkbox("Show Problems",overlay.showFindings)) { overlay.showFindings=!overlay.showFindings; saveView(); }
            if (ImGui.checkbox("Show Information too",overlay.infos)) { overlay.infos=!overlay.infos; saveView(); }
            ImGui.endPopup();
        }
        String summary=annotations.summary();
        toolbarItem(summary);
        if (Ui.button(summary+"###problems",annotations.open(),true,0,"Show or hide the list of problems")) { annotations.panel=!annotations.panel; saveView(); }
        overlay.toolbar();
    }

    private void drawWorkspace(EditorSession session, float width, float h, boolean bottomInspector) {
        ImGui.beginChild("##workspace",width,h,false);
        graphToolbar(session);
        if (ImGui.smallButton("Node Properties")) showAssetTab=false;
        ImGui.sameLine();
        if (ImGui.smallButton("Asset")) { showAssetTab=true; showInspector=true; }
        float dividerHeight=5*Ui.s();
        float available=ImGui.getContentRegionAvailY()-dividerHeight-2*ImGui.getStyle().getItemSpacingY();
        float minParameterFraction=Math.clamp(110*Ui.s()/Math.max(1,available),.15f,.33f);
        float inspectorH=Math.max(1,available*Math.max(minParameterFraction,parameterFraction));
        nodes.draw(0,showInspector && bottomInspector ? Math.max(1,available-inspectorH):0);
        if (showInspector && bottomInspector) {
            if (splitter("Resize parameters",ImGui.getContentRegionAvailX(),dividerHeight,ImGuiMouseCursor.ResizeNS))
                parameterFraction=Math.clamp(inspectorH/Math.max(1,available)-ImGui.getIO().getMouseDelta().y/Math.max(1,available),
                        minParameterFraction,.7f);
            drawWorkbenchInspector(session, inspectorH);
        }
        ImGui.endChild();
    }

    private void drawWorkbenchInspector(EditorSession session, float height) {
        ImGui.beginChild("##inspector", 0, height, true);
        if (showAssetTab) drawAssetTab(session);
        else if (selected != null) {
            ImGui.pushID(selected.id);
            inspector(selected);
            ImGui.popID();
        }
        ImGui.endChild();
    }

    private void drawAssetTab(EditorSession session) {
        if (assetDocument != document) {
            assetDocument = document;
            var version = ProceduralAssets.version(document);
            assetLibraryId = version == null ? UUID.randomUUID() : version.id();
            saveToLiskov = version != null && version.server();
            assetPreview = null;
            if (version != null && file != null) {
                try {
                    Path previewFile = file.resolveSibling(ProceduralAssets.PREVIEW);
                    if (document.extra.getAsJsonObject("asset").has("captured") && Files.size(previewFile) <= 2_000_000)
                        assetPreview = Files.readAllBytes(previewFile);
                } catch (IOException ignored) {
                    // Automatic preview is available when the stored capture is missing.
                }
            }
            hiddenAssetControls.clear();
            for (Node input : root.nodes) {
                if (ProceduralAssets.supported(input) && !ProceduralAssets.exposed(document, input.id))
                    hiddenAssetControls.add(input.id);
            }
        }
        if (ImGui.inputText("Asset name", name)) dirty = true;
        panelTitle("Exposed controls");
        for (Node input : root.nodes) {
            if (!ProceduralAssets.supported(input)) continue;
            boolean exposed = !hiddenAssetControls.contains(input.id);
            if (ImGui.checkbox(input.name + "##expose" + input.id, exposed)) {
                if (exposed) hiddenAssetControls.add(input.id);
                else hiddenAssetControls.remove(input.id);
            }
            if (ImGui.isItemHovered()) ImGui.setTooltip("Expose this input on placed instances. Edit its default on the input node.");
        }
        ImGui.separator();
        if (ImGui.radioButton("Local##save-asset", !saveToLiskov)) saveToLiskov=false;
        ImGui.sameLine();
        if (ImGui.radioButton("Liskov##save-asset", saveToLiskov)) saveToLiskov=true;
        boolean outputVisible = scope.isEmpty() && Objects.equals(flag, root.output) && previewReady() && layout!=Layout.GRAPH;
        ImGui.beginDisabled(!outputVisible);
        if (ImGui.button("Capture viewport preview")) safely(()->{
            assetPreview = view.capture(preview);
            message = "Viewport preview captured";
        });
        ImGui.endDisabled();
        if (assetPreview != null) {
            ImGui.sameLine();
            if (ImGui.smallButton("Use automatic preview")) assetPreview = null;
        }
        if (ImGui.button("Save to library")) safely(()->{
            if (name.get().isBlank()) throw new IOException("Enter an asset name");
            var output = root.copy();
            var evaluation = new GraphEvaluator(output, new WorkbenchFiles(directory)).geometry(output.output);
            byte[] png = assetPreview == null ? PreviewImage.render(evaluation, PreviewImage.View.ISO_SE, 384) : assetPreview;
            var controls = output.nodes.stream().filter(ProceduralAssets::supported)
                    .map(input -> input.id).filter(id -> !hiddenAssetControls.contains(id)).toList();
            ProceduralAssets.save(session, output, directory, name.get(), assetLibraryId, controls, png, assetPreview != null, saveToLiskov);
            assetLibrary.refresh();
            library = true;
            showAssetLibrary = true;
            dirty = false;
            message = saveToLiskov ? "Asset queued for Liskov upload" : "Asset saved to the local library";
        });
    }

    private static void panelTitle(String title) {
        MubTheme.push(MubTheme.uiBold());
        ImGui.textUnformatted(title);
        ImGui.popFont();
    }

    private void graphToolbar(EditorSession session) {
        ImGui.alignTextToFramePadding();
        panelTitle("Graph");
        toolbarItem("Frame all");
        if (ImGui.button("Frame all")) nodes.frame();
        toolbarItem("Actions");
        if (ImGui.button("Actions")) ImGui.openPopup("Graph actions");
        if (ImGui.beginPopup("Graph actions")) {
            if (ImGui.menuItem("Arrange selected","L",false,nodes.picked.size()>1)) nodes.arrangeSelected();
            if (ImGui.menuItem("Network box","Shift O")) nodes.triggerNetworkBox();
            Ui.tooltip("Wrap selected nodes in a network box or draw a region.");
            ImGui.separator();
            if (ImGui.menuItem("Trackpad navigation","",nodes.trackpadNav)) {
                nodes.trackpadNav=!nodes.trackpadNav;
                session.setFlag("nodeTrackpadNav",nodes.trackpadNav);
            }
            Ui.tooltip("Trackpad: two-finger scroll pans, Cmd/Ctrl+scroll zooms. Mouse: scroll zooms, Ctrl/Shift+scroll pans.");
            if (ImGui.menuItem("Invert trackpad pan","",nodes.invertTrackpadPan,nodes.trackpadNav)) {
                nodes.invertTrackpadPan=!nodes.invertTrackpadPan;
                session.setFlag("nodeTrackpadInvert",nodes.invertTrackpadPan);
            }
            if (ImGui.menuItem("Show node info","",nodes.showInfo)) {
                nodes.showInfo=!nodes.showInfo;
                session.setFlag("nodeInfo",nodes.showInfo);
            }
            Ui.tooltip("Block count, size and evaluation time beside each evaluated node.");
            ImGui.separator();
            if (ImGui.menuItem("Auto-reload from disk","",autoReload)) autoReload=!autoReload;
            Ui.tooltip("Automatically reload this .lasm or .vgs when an external editor or CLI modifies it while there are no unsaved changes.");
            if (ImGui.menuItem("Reload from disk","",false,file!=null)) reloadPreservingView();
            if (ImGui.menuItem("Graph script...")) {
                if (scriptText.isEmpty()) scriptText.set(GraphScript.dump(graph,flag),true);
                scriptError="";
                scriptDialogOpen=true;
            }
            Ui.tooltip("View, copy, or run a compact GraphScript on the open level as one undoable step.");
            ImGui.endPopup();
        }
        toolbarItem("Parameters",ImGui.getFrameHeight());
        if (ImGui.checkbox("Parameters",showInspector)) showInspector=!showInspector;
        Ui.tooltip("Toggle node parameters (N or P over the graph).");
        toolbarItem("Preview output");
        if (Ui.button("Preview output",flag.equals(graph.output),true,0,null)) preview(graph.find(graph.output));
        if (inSubnet()) {
            String path=scopeName();
            ImGui.textDisabled(Ui.fitMiddle(path,ImGui.getContentRegionAvailX()));
            Ui.tooltip(path);
        }
    }

    static void toolbarItem(String label) {
        toolbarItem(label,2*ImGui.getStyle().getFramePaddingX());
    }

    private static void toolbarItem(String label,float extraWidth) {
        float width=ImGui.calcTextSizeX(label)+extraWidth+ImGui.getStyle().getItemSpacingX();
        if (ImGui.getItemRectMaxX()+width<=ImGui.getCursorScreenPosX()+ImGui.getContentRegionAvailX())
            ImGui.sameLine();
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
        if (ImGui.button("File")) {
            choices=session.listLasm();
            Path base=file!=null?file.getParent():directory!=null?directory:session.schematicsDir();
            vgsChoices=VgsReload.listVgs(base,4);
            ImGui.openPopup("Assembly file");
        }
        if (ImGui.beginPopup("Assembly file")) {
            if (ImGui.menuItem("New assembly")) requestNew(session,false);
            if (ImGui.beginMenu("New from example")) {
                if (ImGui.menuItem("Shelving")) requestNew(session,true);
                for (Examples e:Examples.ALL) { if (ImGui.menuItem(e.title())) requestExample(session,e); Ui.tooltip(e.about()); }
                ImGui.endMenu();
            }
            if (ImGui.menuItem("New scene project")) {
                open=false; session.showScene=true; session.windowsHidden=false; session.newProjectRequest=true;
            }
            ImGui.separator();
            if (ImGui.menuItem("Save","Ctrl S")) saveOrPrompt(session,false);
            if (ImGui.menuItem("Save as...")) promptSave(false);
            if (ImGui.beginMenu("Open assembly")) {
                ImGui.inputTextWithHint("##open-path","Path to a .lasm or .vgs file",openPath);
                if (ImGui.button("Open file")) safely(()->{
                    Path path=Path.of(openPath.get());
                    requestOpen((file==null?directory:file.getParent()).resolve(path));
                    ImGui.closeCurrentPopup();
                });
                for (Path path:choices) if (ImGui.menuItem(path.toString())) requestOpen(path);
                for (Path path:vgsChoices) if (!choices.contains(path) && ImGui.menuItem(path.toString())) requestOpen(path);
                ImGui.endMenu();
            }
            ImGui.separator();
            if (ImGui.menuItem("Auto-reload from disk","",autoReload)) autoReload=!autoReload;
            Ui.tooltip("Automatically reload this .lasm or .vgs when an external editor or CLI modifies it while there are no unsaved changes.");
            if (ImGui.menuItem("Reload from disk","",false,file!=null)) reloadPreservingView();
            if (ImGui.menuItem("Graph script...")) {
                if (scriptText.isEmpty()) scriptText.set(GraphScript.dump(graph,flag),true);
                scriptError="";
                scriptDialogOpen=true;
            }
            Ui.tooltip("View, copy, or run a compact GraphScript on the open level as one undoable step.");
            ImGui.endPopup();
        }
        toolbarItem("Shape Generator");
        if (ImGui.button("Shape Generator")) ImGui.openPopup("Shape tools");
        if (ImGui.beginPopup("Shape tools")) {
            if (ImGui.menuItem("Add procedural shape node")) nodes.select(addShape());
            if (ImGui.menuItem("Open sketch and palette editor")) { open=false; ShapeWindow.open(session,null); }
            ImGui.separator();
            if (ImGui.menuItem("Auto-reload from disk","",autoReload)) autoReload=!autoReload;
            Ui.tooltip("Automatically reload this .lasm or .vgs when an external editor or CLI modifies it while there are no unsaved changes.");
            if (ImGui.menuItem("Reload from disk","",false,file!=null)) reloadPreservingView();
            if (ImGui.menuItem("Graph script...")) {
                if (scriptText.isEmpty()) scriptText.set(GraphScript.dump(graph,flag),true);
                scriptError="";
                scriptDialogOpen=true;
            }
            Ui.tooltip("View, copy, or run a compact GraphScript on the open level as one undoable step.");
            ImGui.endPopup();
        }
        toolbarItem("Bake..."); if (ImGui.button("Bake...")) bakeDialog(root.output);
        toolbarItem("Link to scene"); if (ImGui.button("Link to scene")) safely(()->{
            if (session.scene().activeProject()==null) throw new IOException("Create or open a scene project before linking");
            evaluate(root.output);
            saveOrPrompt(session,true);
        });
        toolbarItem("Layout");
        if (ImGui.button("Layout")) ImGui.openPopup("Workspace layout");
        if (ImGui.beginPopup("Workspace layout")) {
            if (ImGui.menuItem("Split view", "", layout==Layout.SPLIT, true)) layout=Layout.SPLIT;
            if (ImGui.menuItem("Graph only", "", layout==Layout.GRAPH, true)) layout=Layout.GRAPH;
            if (ImGui.menuItem("Model only", "", layout==Layout.MODEL, true)) layout=Layout.MODEL;
            ImGui.separator();
            if (ImGui.menuItem("Assembly tree", "", showTree || library, true)) {
                showTree=!(showTree || library);
                library=false;
            }
            ImGui.endPopup();
        }
        toolbarItem("Assets"); if (ImGui.button("Assets")) toggleLibrary();
        toolbarItem("Edit"); if (ImGui.button("Edit")) ImGui.openPopup("Assembly edit");
        if (ImGui.beginPopup("Assembly edit")) {
            if (ImGui.menuItem("Undo","Ctrl Z",false,canUndo())) history(false);
            if (ImGui.menuItem("Redo","Ctrl Shift Z",false,history.canRedo())) history(true);
            if (ImGui.menuItem("Refresh sources")) { changed=true; refreshLibrary(); }
            ImGui.separator();
            if (ImGui.menuItem("Auto-reload from disk","",autoReload)) autoReload=!autoReload;
            Ui.tooltip("Automatically reload this .lasm or .vgs when an external editor or CLI modifies it while there are no unsaved changes.");
            if (ImGui.menuItem("Reload from disk","",false,file!=null)) reloadPreservingView();
            if (ImGui.menuItem("Graph script...")) {
                if (scriptText.isEmpty()) scriptText.set(GraphScript.dump(graph,flag),true);
                scriptError="";
                scriptDialogOpen=true;
            }
            Ui.tooltip("View, copy, or run a compact GraphScript on the open level as one undoable step.");
            ImGui.endPopup();
        }
        if (diskChanged) {
            toolbarItem("Reload disk");
            if (ImGui.button("Reload disk")) reloadPreservingView();
            Ui.tooltip("The file changed on disk while you have unsaved edits. Click to reload.");
        }
        if (!parents.isEmpty()) {
            ImGui.sameLine();
            if (ImGui.button("Parent assembly")) { Path p=parents.peek(); requestOpen(p); if (p.equals(file)) parents.pop(); }
        }
        if (!scope.isEmpty()) { toolbarItem("Up one assembly"); if (ImGui.button("Up one assembly")) leave(); }
        ImGui.separator();
        if (Ui.button("Undo",false,canUndo(),0,null)) history(false);
        Ui.tooltip("Undo · Cmd Z / Ctrl Z");
        ImGui.sameLine();
        if (Ui.button("Redo",false,history.canRedo(),0,null)) history(true);
        Ui.tooltip("Redo · Cmd Shift Z / Ctrl Shift Z");
        ImGui.sameLine();
        ImGui.alignTextToFramePadding();
        String title=name.get()+(dirty?" *":"");
        float statusWidth=ImGui.getContentRegionAvailX();
        String text=message.isEmpty()?title+"   ·   Preview: "+graph.find(flag).name:title+"   ·   "+message;
        if (!message.isEmpty()) ImGui.pushStyleColor(ImGuiCol.Text,MubThemeColors.WARN);
        ImGui.textUnformatted(Ui.fitMiddle(text,statusWidth));
        if (!message.isEmpty()) ImGui.popStyleColor();
        Ui.tooltip(text);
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
    static String label(Op op) { return GraphEdits.label(op); }
    /** A new node's name, such as "Align to side" or "Geometry input". */
    static String title(Op op) { return GraphEdits.title(op); }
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
    private static GraphEvaluator.Geometry evaluate(AssemblyGraph graph,List<String> scope,Path dir,String id,
                                                    java.util.function.BooleanSupplier cancelled,EvaluationCache cache) {
        GraphEvaluator evaluator=new GraphEvaluator(graph,new WorkbenchFiles(dir)).cached(cache);
        evaluator.cancelWhen(cancelled);
        for (String group:scope) { Node n=graph.find(group); evaluator=evaluator.child(n); graph=n.assembly; }
        return previewGeometry(evaluator.evaluate(id),graph,id);
    }
    /** A flagged curve previews as a guide and a flagged field as an image; anything else that is not geometry is an error. */
    private static GraphEvaluator.Geometry previewGeometry(Object value,AssemblyGraph graph,String id) {
        if (value instanceof GraphEvaluator.Geometry geometry) return geometry;
        if (value instanceof Field field) {
            Node n=graph.find(id);
            var image=new GraphEvaluator.Geometry();
            image.field=Field.Image.sample(field,n.previewX,n.previewY,n.previewZ,n.previewSize);
            image.fieldRelief=n.previewRelief;
            return image;
        }
        if (value instanceof Curve curve) { var guide=new GraphEvaluator.Geometry(); guide.curves.add(curve); return guide; }
        throw new IllegalArgumentException(graph.find(id).name+" makes no geometry");
    }
    private GraphEvaluator.Geometry evaluate(String id) { return evaluate(root,id.equals(root.output)?List.of():scope,directory,id,()->false,null); }

    /** The open graphs from the root down to the current level (relative references resolve against these). */
    private List<AssemblyGraph> levels() {
        List<AssemblyGraph> out=new ArrayList<>(List.of(root));
        AssemblyGraph level=root;
        for (String id:scope) { level=level.find(id).assembly; out.add(level); }
        return out;
    }
    /** True when a parameter takes its local setting: no wire and no reference. */
    static boolean free(Node n,String key) { return !n.inputs.containsKey(key) && !n.refs.containsKey(key); }

    /**
     * Houdini's parameter menu on the item just drawn: Copy Parameter, Paste Relative References, and the reference
     * itself (shown under the field, editable as a path such as {@code ../Rows/count}).
     */
    private void refMenu(Node n,String key) {
        if (!NodeRefs.params(n).contains(key)) return;
        String ref=n.refs.get(key);
        if (ImGui.beginPopupContextItem("##ref-"+key)) {
            ImGui.textDisabled(NodeRefs.label(n,key));
            annotations.menu(n,key);
            if (ImGui.menuItem("Copy parameter")) {
                paramClip=new ParamCopy(List.copyOf(scope),n.id,key,NodeRefs.paramType(n,key),n.name+" / "+NodeRefs.label(n,key));
                message="Copied "+paramClip.label()+". Right-click another parameter: Paste relative reference.";
            }
            boolean canPaste=paramClip!=null && paramClip.type()==NodeRefs.paramType(n,key)
                    && !(paramClip.node().equals(n.id) && paramClip.key().equals(key) && paramClip.scope().equals(scope));
            if (ImGui.menuItem("Paste relative reference",paramClip==null?"":paramClip.label(),false,canPaste)) {
                String path=NodeRefs.relative(scope,paramClip.scope(),paramClip.node(),paramClip.key());
                edit("Paste relative reference",()->{ n.inputs.remove(key); n.refs.put(key,path); });
            }
            if (paramClip!=null && !canPaste && paramClip.type()!=NodeRefs.paramType(n,key))
                ImGui.textDisabled("Copied "+paramClip.type().name().toLowerCase(Locale.ROOT)+" does not fit here");
            if (ref!=null && ImGui.menuItem("Delete reference")) edit("Delete reference",()->n.refs.remove(key));
            ImGui.separator();
            boolean number=NodeRefs.paramType(n,key)==Type.NUMBER;
            ImGui.textDisabled(number?"Reference path or expression":"Reference path");
            if (ImGui.isWindowAppearing()) refPath.set(ref==null?"":shownRef(ref));
            ImGui.setNextItemWidth(300*Ui.s());
            if (ImGui.inputTextWithHint("##ref-path",number?"../Node/parameter  or  ch(\"../Node/count\") * 2":"../Node/parameter",
                    refPath,ImGuiInputTextFlags.EnterReturnsTrue)) {
                String path=refPath.get().strip();
                if (path.isEmpty()) edit("Delete reference",()->n.refs.remove(key));
                else if (NodeRefs.looksLikeExpression(path)) {
                    String expression=number?storedExpression(n,path):null;
                    if (!number) message=NodeRefs.label(n,key)+" is not a number: only a path fits here";
                    else if (expression!=null) edit("Set expression",()->{ n.inputs.remove(key); n.refs.put(key,expression); });
                }
                else if (NodeRefs.resolve(levels(),path)==null) message="No parameter at "+path;
                else edit("Set reference",()->{ n.inputs.remove(key); n.refs.put(key,path); });
                ImGui.closeCurrentPopup();
            }
            if (number) ImGui.textDisabled("Math: + - * / % ^, min, max, round, floor, ceil, clamp, if, ...");
            ImGui.separator();
            if (ImGui.menuItem("Auto-reload from disk","",autoReload)) autoReload=!autoReload;
            Ui.tooltip("Automatically reload this .lasm or .vgs when an external editor or CLI modifies it while there are no unsaved changes.");
            if (ImGui.menuItem("Reload from disk","",false,file!=null)) reloadPreservingView();
            if (ImGui.menuItem("Graph script...")) {
                if (scriptText.isEmpty()) scriptText.set(GraphScript.dump(graph,flag),true);
                scriptError="";
                scriptDialogOpen=true;
            }
            Ui.tooltip("View, copy, or run a compact GraphScript on the open level as one undoable step.");
            ImGui.endPopup();
        }
        if (ref!=null && !n.inputs.containsKey(key) && NodeRefs.isExpression(ref)) {
            boolean ok=NodeRefs.paths(ref).stream().allMatch(p->NodeRefs.canonical(levels(),n,p)!=null);
            ImGui.textColored(ok?0.45f:1f,ok?0.85f:0.45f,ok?0.75f:0.4f,1f,"   = "+shownRef(ref)+(ok?"":"  missing"));
            if (ImGui.isItemHovered()) ImGui.setTooltip("Expression: recomputed from the parameters it reads.\nRight-click the field above to change or delete it.");
        }
        else if (ref!=null && !n.inputs.containsKey(key)) {
            boolean ok=NodeRefs.resolve(levels(),ref)!=null;
            ImGui.textColored(ok?0.45f:1f,ok?0.85f:0.45f,ok?0.75f:0.4f,1f,"   = ch(\""+NodeRefs.describe(levels(),ref)+"\")"+(ok?"":"  missing"));
            if (ImGui.isItemHovered()) ImGui.setTooltip("Relative reference: follows "+NodeRefs.describe(levels(),ref)+"\nRight-click the field above to change or delete it.");
        }
    }
    private static String trace(Throwable e) {
        var out=new java.io.StringWriter();
        e.printStackTrace(new java.io.PrintWriter(out));
        String text=out.toString().replace("\t","    ").replace("\r","");
        return text.length()>6000?text.substring(0,6000)+"...":text;
    }
    /** Like evaluate, but keeps what each node of the innermost scope made, also when the evaluation fails. */
    private static Evaluation evaluateWithStats(AssemblyGraph graph,List<String> scope,Path dir,String id,
                                                java.util.function.BooleanSupplier cancelled,EvaluationCache cache,
                                                long generation,boolean draft) {
        long tStart=System.nanoTime();
        String graphLabel=scope.isEmpty()?(dir!=null?dir.getFileName().toString():"Workbench"):String.join("/",scope);
        EvaluationTelemetry telemetry=new EvaluationTelemetry();
        EvaluationOptions opts=EvaluationOptions.preview(generation,cancelled,cache,draft,false,Map.of(),telemetry);
        GraphEvaluator evaluator=new GraphEvaluator(graph,new WorkbenchFiles(dir)).options(opts).withFieldImages();
        for (String group:scope) { Node n=graph.find(group); evaluator=evaluator.child(n); graph=n.assembly; }
        try {
            var shown=previewGeometry(evaluator.evaluate(id),graph,id);
            var stats=Map.copyOf(evaluator.stats());
            recordWorkbenchPerf(graph,graphLabel,tStart,stats);
            return new Evaluation(shown,stats,Map.copyOf(evaluator.fieldImages()),scope,null,null,templates(evaluator,graph,id),null,collectReadouts(evaluator,graph),generation,draft,telemetry.snapshot());
        }
        catch (RuntimeException e) {
            // a node failure in the shown graph gets a badge; one in an enclosing graph has no node on screen to badge
            var nodeError=e instanceof GraphEvaluator.NodeError ne && ne.graph==graph?ne:null;
            var stats=Map.copyOf(evaluator.stats());
            recordWorkbenchPerf(graph,graphLabel,tStart,stats);
            return new Evaluation(null,stats,Map.copyOf(evaluator.fieldImages()),scope,Objects.toString(e.getMessage(),e.getClass().getSimpleName()),nodeError,null,trace(e),Map.of(),generation,draft,telemetry.snapshot());
        }
    }
    private static void recordWorkbenchPerf(AssemblyGraph graph,String label,long tStart,Map<String,GraphEvaluator.NodeStats> stats) {
        long durNs=System.nanoTime()-tStart;
        var samples=new ArrayList<dev.vitruvius.perf.PerfMonitor.WorkbenchNodeSample>(stats.size());
        int totalBlocks=0;
        for (var e:stats.entrySet()) {
            Node n=graph.find(e.getKey());
            var st=e.getValue();
            if (st.blocks()>0) totalBlocks+=st.blocks();
            samples.add(new dev.vitruvius.perf.PerfMonitor.WorkbenchNodeSample(
                    e.getKey(),n!=null&&n.name!=null?n.name:e.getKey(),n!=null&&n.op!=null?n.op.name():"?",
                    st.blocks(),st.cuts(),st.regions(),st.nanos()));
        }
        var perf=dev.vitruvius.perf.PerfMonitor.get();
        perf.recordWorkbenchEval(label,durNs,samples);
        if (durNs>=2_000_000L || perf.isTracing()) {
            perf.recordEvent("workbench","eval "+label,tStart,durNs,totalBlocks);
        }
    }
    private static Map<String,Map<String,Object>> collectReadouts(GraphEvaluator evaluator,AssemblyGraph graph) {
        Map<String,Map<String,Object>> out=new HashMap<>();
        for (Node n:graph.nodes) {
            if (n.op!=Op.ASSEMBLY || n.assembly==null) continue;
            Map<String,Object> ports=null;
            for (Node port:n.assembly.nodes) {
                if (!port.parameter() || port.paramUi==null || !port.paramUi.readOnly) continue;
                if (ports==null) ports=new HashMap<>();
                try { ports.put(port.id,evaluator.child(n).evaluate(port.id)); }
                catch (CancellationException e) { throw e; }
                catch (RuntimeException ignored) { }
            }
            if (ports!=null && !ports.isEmpty()) out.put(n.id,Map.copyOf(ports));
        }
        return out.isEmpty()?Map.of():Map.copyOf(out);
    }
    /** Houdini's template flag: the templated nodes of the shown level merged into one ghost; failing ones are left out. */
    private static GraphEvaluator.Geometry templates(GraphEvaluator evaluator,AssemblyGraph graph,String shown) {
        GraphEvaluator.Geometry ghost=null;
        for (Node n:graph.nodes) {
            if (!n.template || n.id.equals(shown) || n.type()!=Type.GEOMETRY) continue;
            try {
                if (!(evaluator.evaluate(n.id) instanceof GraphEvaluator.Geometry g)) continue;
                if (ghost==null) ghost=new GraphEvaluator.Geometry();
                for (var cell:g.blocks.entrySet()) ghost.put(cell.getKey(),cell.getValue());
            } catch (CancellationException e) { throw e; }
            catch (RuntimeException ignored) { }
        }
        return ghost;
    }
    /** What the node made in the last finished preview, or null when that preview did not evaluate it. */
    GraphEvaluator.NodeStats stats(Node n) { return statsScope.equals(scope)?nodeStats.get(n.id):null; }
    /** The field node's sampled preview from the last finished evaluation, or null when that did not reach it. */
    Field.Image fieldImage(Node n) { return statsScope.equals(scope)?fieldImages.get(n.id):null; }
    /** True while the info shown on nodes may be out of date. */
    boolean statsStale() { return changed || pending!=null; }
    /** A reference as the user edits it: node names instead of IDs, and an expression without its marker. */
    private String shownRef(String ref) {
        if (!NodeRefs.isExpression(ref)) return ref;
        var levels=levels();
        String text=NodeRefs.expressionText(ref);
        try {
            String shown=NodeRefs.rewritePaths(text,p->NodeRefs.named(levels,p));
            return shown==null?text:shown;
        } catch (IllegalArgumentException e) { return text; }
    }
    /** Typed expression text checked and stored with node IDs in its ch() paths; null (with a message) when it does not fit. */
    private String storedExpression(Node n,String typed) {
        String text=NodeRefs.isExpression(typed)?NodeRefs.expressionText(typed).strip():typed;
        var levels=levels();
        try {
            String[] missing={null};
            String stored=NodeRefs.rewritePaths(text,p->{
                String id=NodeRefs.canonical(levels,n,p);
                if (id==null && missing[0]==null) missing[0]=p;
                return id;
            });
            if (stored==null) { message="No number parameter at "+missing[0]+" (vectors need .x, .y or .z)"; return null; }
            return NodeRefs.EXPRESSION+stored;
        } catch (IllegalArgumentException e) {
            message="Expression: "+e.getMessage();
            return null;
        }
    }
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
        String blocked=bakeResult.isDraft()
                ? "Draft preview geometry cannot be exported or saved as final."
                : Diagnostic.blockReason(bakeResult);
        if (blocked!=null) ImGui.textWrapped("This cannot be exported yet. "+blocked);
        ImGui.beginDisabled(blocked!=null);
        ImGui.inputText("File name",exportName);
        bakeFolder.draw("Export folder");
        if (ImGui.checkbox("Write companion .manifest.json",writeCompanionManifest)) writeCompanionManifest=!writeCompanionManifest;
        AssemblyGraph manifestGraph=bakeId.equals(root.output)?root:graph;
        if (ImGui.button("Write .litematic")) safely(()->{
            Path p=target(bakeFolder.path(),exportName.get(),".litematic");
            if (Files.exists(p)) throw new IOException("Choose a new file name");
            WorkbenchFiles.bake(bakeResult,p);
            if (writeCompanionManifest) ManifestExport.writeCompanion(p,bakeResult,exportName.get(),manifestGraph);
            message="Wrote "+p; bakeId=null; ImGui.closeCurrentPopup();
        });
        ImGui.sameLine();
        if (ImGui.button("Write .heavymatic")) safely(()->{
            var geometry=bakeResult;
            SceneOutput.requirePlaceable(geometry);
            if (geometry.regions.isEmpty()) throw new IOException("No role boxes. Connect Assign Role after your block geometry.");
            Path p=target(bakeFolder.path(),exportName.get(),".heavymatic");
            Files.createDirectories(p.getParent());
            Files.writeString(p,WorkbenchFiles.regionsJson(geometry,exportName.get()),StandardOpenOption.CREATE_NEW);
            if (writeCompanionManifest) ManifestExport.writeCompanion(p,geometry,exportName.get(),manifestGraph);
            message="Wrote "+p; bakeId=null; ImGui.closeCurrentPopup();
        });
        ImGui.sameLine();
        if (ImGui.button("Write .manifest.json")) safely(()->{
            SceneOutput.requirePlaceable(bakeResult);
            Path p=target(bakeFolder.path(),exportName.get(),".manifest.json");
            if (Files.exists(p)) throw new IOException("Choose a new file name");
            WorkbenchFiles.writeManifest(bakeResult,p,exportName.get(),manifestGraph);
            message="Wrote "+p; bakeId=null; ImGui.closeCurrentPopup();
        });
        ImGui.endDisabled();
        if (ImGui.button("Close")) { bakeId=null; ImGui.closeCurrentPopup(); }
        ImGui.textWrapped(message); ImGui.endPopup();
    }
    private void drawScriptDialog() {
        if (!scriptDialogOpen) return;
        float sc=Ui.s();
        ImGui.setNextWindowSize(640*sc,480*sc,ImGuiCond.Appearing);
        imgui.type.ImBoolean openFlag=new imgui.type.ImBoolean(true);
        if (ImGui.begin("Graph script###workbench-graph-script",openFlag)) {
            if (ImGui.button("Run script")) {
                String text=scriptText.get();
                String err=apply("Graph script",()->{
                    var outcome=GraphScript.run(graph,text);
                    if (outcome.arrange()) GraphEdits.arrangeAll(graph);
                    root.copy().validate();
                    if (outcome.display()!=null) preview(graph.find(outcome.display()));
                });
                if (err==null) { scriptError=""; message="Applied graph script"; }
                else scriptError=err;
            }
            Ui.tooltip("Applies the script to the current graph level as one undoable step.");
            ImGui.sameLine();
            if (ImGui.button("Replace from script")) {
                String text=scriptText.get();
                String err=apply("Replace from script",()->{
                    var outcome=VgsReload.replaceLevel(graph,text);
                    if (outcome.display()!=null) preview(graph.find(outcome.display()));
                });
                if (err==null) { scriptError=""; message="Replaced level from graph script"; }
                else scriptError=err;
            }
            Ui.tooltip("Clears the current graph level and rebuilds it from this script as one undoable step.");
            ImGui.sameLine();
            if (ImGui.button("Dump current level")) {
                String dumped=GraphScript.dump(graph,flag);
                scriptText.set(dumped,true);
                ImGui.setClipboardText(dumped);
                scriptError="";
                message="Dumped graph script and copied to clipboard";
            }
            ImGui.sameLine();
            if (ImGui.button("Copy")) ImGui.setClipboardText(scriptText.get());
            ImGui.sameLine();
            if (ImGui.button("Clear")) { scriptText.set("",true); scriptError=""; }
            ImGui.sameLine();
            if (ImGui.button("Close")) openFlag.set(false);
            if (!scriptError.isEmpty()) ImGui.textColored(1f,0.45f,0.4f,1f,scriptError);
            MubTheme.push(MubTheme.mono());
            float availH=Math.max(120*sc,ImGui.getContentRegionAvailY());
            ImGui.inputTextMultiline("##graph-script-text",scriptText,ImGui.getContentRegionAvailX(),availH,ImGuiInputTextFlags.AllowTabInput);
            ImGui.popFont();
        }
        ImGui.end();
        if (!openFlag.get()) scriptDialogOpen=false;
    }
    private String fieldStatus(GraphEvaluator.Geometry g) {
        if (view.fieldHover!=null) return view.fieldHover;
        float[] r=FieldPreview.range(g.field);
        return String.format(Locale.ROOT,"Field preview   %d × %d blocks at y %d   /   values %.3f to %.3f, mean %.3f",
                g.field.size(),g.field.size(),g.field.y(),r[0],r[1],r[2])+(pending!=null?"   /   updating...":"");
    }

    /** Settings of the noise and field nodes, and the Density hint on Scatter. */
    private void drawFieldSettings(Node n) {
        switch (n.op) {
            case NOISE -> {
                if (parameterCombo("Noise type",n.noise.label)) {
                    for (Noise.Kind kind:Noise.Kind.values()) {
                        if (ImGui.selectable(kind.label,kind==n.noise) && kind!=n.noise) edit("Noise type",()->n.noise=kind);
                        Ui.tooltip(kind.hint);
                    }
                    ImGui.endCombo();
                }
                if (free(n,"scale")) number("Scale (blocks)",n.noiseScale,v->n.noiseScale=Math.max(0.25,v));
                Ui.tooltip("Feature size: about how many blocks one blob or cell spans.");
                if (free(n,"offset")) vector3d("Offset",n.vector,v->n.vector=v);
                if (free(n,"seed")) integer("Seed",n.seed,v->n.seed=v);
                if (n.noise!=Noise.Kind.WHITE && n.noise!=Noise.Kind.CELLS) {
                    if (free(n,"octaves")) integer("Octaves",n.octaves,v->n.octaves=Math.clamp(v,1,Noise.Settings.MAX_OCTAVES));
                    Ui.tooltip("Layers of finer detail, each half the size of the one before.");
                    if (free(n,"roughness")) number("Roughness",n.roughness,v->n.roughness=Math.clamp(v,0,1));
                    Ui.tooltip("How strong each finer octave is: 0 smooth, 1 rough.");
                    if (ImGui.checkbox("Ridged",n.noiseRidged)) edit("Ridged noise",()->n.noiseRidged=!n.noiseRidged);
                    Ui.tooltip("Fold the noise into sharp crests: veins, cracks, rivers.");
                }
                if (ImGui.checkbox("Flat (same on every layer)",n.noiseFlat)) edit("Flat noise",()->n.noiseFlat=!n.noiseFlat);
                Ui.tooltip("Ignore height: every Y layer gets the same pattern, like a texture seen from above.\nOff: the noise also changes with height, for walls and volumes.");
            }
            case FIELD_MATH -> {
                if (parameterCombo("Operation",n.fieldCombine.label)) {
                    for (Field.Combine c:Field.Combine.values()) {
                        if (ImGui.selectable(c.label,c==n.fieldCombine) && c!=n.fieldCombine)
                            edit("Field operation",()->{ n.fieldCombine=c; n.inputs.keySet().retainAll(n.sockets()); n.refs.keySet().retainAll(n.sockets()); });
                        Ui.tooltip(c.hint);
                    }
                    ImGui.endCombo();
                }
                if (!n.inputs.containsKey("field2")) number("B (constant)",n.mathC,v->n.mathC=v);
                if (n.fieldCombine==Field.Combine.MIX && free(n,"factor")) number("Factor",n.value,v->n.value=v);
                if (ImGui.checkbox("Clamp (0..1)",n.mathClamp)) edit("Clamp output",()->n.mathClamp=!n.mathClamp);
            }
            case FIELD_REMAP -> {
                if (parameterCombo("Mode",n.fieldRemap.label)) {
                    for (Field.Remap m:Field.Remap.values()) {
                        if (ImGui.selectable(m.label,m==n.fieldRemap) && m!=n.fieldRemap) edit("Remap mode",()->n.fieldRemap=m);
                        Ui.tooltip(m.hint);
                    }
                    ImGui.endCombo();
                }
                if (free(n,"low")) number(n.fieldRemap==Field.Remap.THRESHOLD?"Threshold":"Low",n.mathA,v->n.mathA=v);
                if (n.fieldRemap!=Field.Remap.THRESHOLD && free(n,"high")) number("High",n.mathC,v->n.mathC=v);
                if (ImGui.checkbox("Invert",n.fieldInvert)) edit("Invert field",()->n.fieldInvert=!n.fieldInvert);
            }
            case SAMPLE_FIELD -> { if (free(n,"vector")) vector3d("Position",n.vector,v->n.vector=v); }
            case FILTER_POINTS -> {
                if (ImGui.checkbox("Random by value",n.fieldChance)) edit("Filter mode",()->n.fieldChance=!n.fieldChance);
                Ui.tooltip("Off: keep the points where the field is at least Threshold.\nOn: keep each point with the field's value as its chance (0.25 keeps about a quarter).");
                if (!n.fieldChance && free(n,"threshold")) number("Threshold",n.value,v->n.value=v);
                if (n.fieldChance && free(n,"seed")) integer("Seed",n.seed,v->n.seed=v);
            }
            case PAINT_BY_FIELD -> drawPalette(n);
            case SCATTER -> {
                if (n.inputs.containsKey("density")) ImGui.textDisabled("Density: points pick in proportion to the field; 0 never.");
                else ImGui.textDisabled("Wire a field into Density to scatter more where it is high.");
            }
            default -> {}
        }
    }

    /** Paint by field's palette: one row per entry, value threshold and block; a blank block keeps the original. */
    private void drawPalette(Node n) {
        ImGui.separatorText("Palette");
        ImGui.textDisabled("Each block gets the last entry its value reaches. Blank keeps the block.");
        if (!n.paint.isEmpty()) {
            float barW = Math.max(80f, ImGui.getContentRegionAvailX());
            float barH = 14f * Ui.s();
            float bx = ImGui.getCursorScreenPosX(), by = ImGui.getCursorScreenPosY();
            var dl = ImGui.getWindowDrawList();
            List<PaintStop> sorted = new ArrayList<>(n.paint);
            sorted.sort(Comparator.comparingDouble(PaintStop::at));
            double lo = Math.min(0.0, sorted.getFirst().at()), hi = Math.max(1.0, sorted.getLast().at());
            double span = Math.max(1e-6, hi - lo);
            dl.addRectFilled(bx, by, bx + barW, by + barH, Ui.c(MubTheme.SURFACE));
            for (int i = 0; i < sorted.size(); i++) {
                double a = (sorted.get(i).at() - lo) / span;
                double b = i + 1 < sorted.size() ? (sorted.get(i + 1).at() - lo) / span : 1.0;
                float x0 = bx + (float) Math.clamp(a, 0, 1) * barW;
                float x1 = bx + (float) Math.clamp(b, 0, 1) * barW;
                String blk = sorted.get(i).block();
                int rgb = blk == null || blk.isBlank() ? 0x3A3F47 : PreviewImage.color(blk);
                dl.addRectFilled(x0, by, Math.max(x0 + 1, x1), by + barH, Ui.c(rgb));
                dl.addLine(x0, by, x0, by + barH, Ui.c(MubTheme.BG), 1f);
            }
            dl.addRect(bx, by, bx + barW, by + barH, Ui.c(MubTheme.LINE));
            ImGui.dummy(barW, barH + 2f * Ui.s());
        }
        for (int i=0;i<n.paint.size();i++) {
            int index=i;
            PaintStop stop=n.paint.get(i);
            ImGui.pushID("stop"+i);
            float[] at={(float)stop.at()};
            ImGui.setNextItemWidth(62*Ui.s());
            boolean dragged=ImGui.dragFloat("##at",at,0.01f,-Float.MAX_VALUE,Float.MAX_VALUE,"%.2f");
            if (ImGui.isItemActivated()) numericEdited=false;
            if (dragged && Float.isFinite(at[0])) numericChange(()->n.paint.set(index,new PaintStop(at[0],n.paint.get(index).block())));
            if (ImGui.isItemDeactivated()) numericEdited=false;
            ImGui.sameLine();
            float removeWidth=ImGui.getFrameHeight()+ImGui.getStyle().getItemSpacingX();
            dev.vitruvius.editor.view.BlockSelector.SHARED.drawField(
                    "paint-"+n.id+"-"+i, stop.block(),
                    dev.vitruvius.editor.view.BlockSelector.Options.OPTIONAL_KEEP,
                    removeWidth,
                    val -> edit("Palette block", () -> n.paint.set(index, new PaintStop(n.paint.get(index).at(), val))));
            ImGui.sameLine();
            if (ImGui.button("x")) { edit("Remove palette entry",()->n.paint.remove(index)); ImGui.popID(); break; }
            ImGui.popID();
        }
        if (ImGui.button("Add entry")) edit("Add palette entry",()->{
            double next=n.paint.isEmpty()?0:Math.min(1,n.paint.stream().mapToDouble(PaintStop::at).max().orElse(0)+0.2);
            n.paint.add(new PaintStop(next,"minecraft:stone"));
        });
        ImGui.sameLine();
        if (ImGui.button("Sort")) edit("Sort palette",()->n.paint.sort(Comparator.comparingDouble(PaintStop::at)));
    }

    /** The field node's image as the last evaluation sampled it, with the square it covers. */
    private void drawFieldPreview(Node n) {
        ImGui.separatorText("Field preview");
        Field.Image image=fieldImage(n);
        float size=Math.max(64,Math.min(ImGui.getContentRegionAvailX(),256*Ui.s()));
        if (image==null) ImGui.textDisabled("Not evaluated: preview this node or one downstream of it");
        else {
            float x=ImGui.getCursorScreenPosX(),y=ImGui.getCursorScreenPosY();
            ImGui.invisibleButton("##field-image",size,size);
            var dl=ImGui.getWindowDrawList();
            FieldPreview.draw(dl,x,y,size,image,image.size(),statsStale()?0.55f:1f);
            dl.addRect(x,y,x+size,y+size,ImGui.getColorU32(ImGuiCol.Border));
            if (ImGui.isItemHovered()) {
                float u=(ImGui.getMousePosX()-x)/size,v=(ImGui.getMousePosY()-y)/size;
                int bx=Math.clamp((int)(u*image.size()),0,image.size()-1),bz=Math.clamp((int)(v*image.size()),0,image.size()-1);
                ImGui.setTooltip(String.format(Locale.ROOT,"Block %d, %d, %d\nValue %.3f",image.originX()+bx,image.y(),
                        image.originZ()+bz,image.values()[bz*image.size()+bx]));
            }
            float[] r=FieldPreview.range(image);
            ImGui.textDisabled(String.format(Locale.ROOT,"Top view, X right, Z down   /   %.2f to %.2f, mean %.2f",r[0],r[1],r[2]));
        }
        integer("Preview size (blocks)",n.previewSize,v->n.previewSize=Math.clamp(v,Field.Image.MIN_SIZE,Field.Image.MAX_SIZE));
        vector("Preview corner (layer Y)",new Vec3i(n.previewX,n.previewY,n.previewZ),v->{ n.previewX=v.x(); n.previewY=v.y(); n.previewZ=v.z(); });
        number("Viewport relief (blocks)",n.previewRelief,v->n.previewRelief=Math.clamp(v,0,64));
        Ui.tooltip("Lift each block of the viewport image by its value times this many blocks, like a height map.");
    }

    /** What the node made in the last preview: counts, bounds and its own evaluation time. */
    private void nodeInfo(Node n) {
        GraphEvaluator.NodeStats s=stats(n);
        if (s==null) {
            if (n.type()==Type.GEOMETRY) ImGui.textDisabled("Not evaluated: preview this node or one downstream of it");
            return;
        }
        String stale=statsStale()?"   (updating)":"";
        String counts=NodeEditor.infoCounts(s);
        ImGui.textDisabled((counts.isEmpty()?"":counts+"   /   ")+NodeEditor.time(s.nanos())+stale);
        Ui.tooltip("Time spent in this node itself, not counting the nodes it pulls from.");
        if (s.geometry()) {
            if (s.bounds()!=null) ImGui.textDisabled("Bounds "+xyz(s.bounds().min())+"  to  "+xyz(s.bounds().maxExclusive().sub(GraphEvaluator.ONE)));
            if (s.cuts()>0 || s.regions()>0)
                ImGui.textDisabled(String.format(Locale.ROOT,"%,d cut cells   /   %,d region boxes",s.cuts(),s.regions()));
        }
    }
    private static String xyz(Vec3i v) { return v.x()+", "+v.y()+", "+v.z(); }
    private void inspector(Node n) {
        if (n.op!=Op.OUTPUT) {
            if (ImGui.button("Node")) ImGui.openPopup("Node actions");
            if (ImGui.beginPopup("Node actions")) {
                boolean remove=ImGui.menuItem("Remove node","X");
                ImGui.endPopup();
                if (remove) {
                    removeNodes(List.of(n));
                    return;
                }
            }
            ImGui.sameLine();
        }
        ImGui.alignTextToFramePadding();
        String title=label(n.op);
        if (nodes.picked.size()>1) title+="   ·   "+nodes.picked.size()+" selected";
        panelTitle(Ui.fitMiddle(title,ImGui.getContentRegionAvailX()));
        ImGui.separator();
        annotations.offerParameters(n);
        string("Name",n.name,v->n.name=v);
        if (n.assembly!=null) {
            if (ImGui.button(n.op==Op.REPEAT?"Edit loop body (Tab)":"Enter assembly (Tab)")) { enter(n); return; }
            if (n.op==Op.ASSEMBLY && ImGui.button("Save to group library")) safely(()->publishGroup(n));
        }
        if (GraphEdits.canPromote(n) && ImGui.button(inSubnet() ? "Expose on parent assembly" : "Expose on asset"))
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
        nodeInfo(n);
        if (n.bypassable() && ImGui.checkbox("Bypass (Q)",n.bypassed)) edit(n.bypassed?"Enable":"Bypass",()->n.bypassed=!n.bypassed);
        Ui.tooltip("Bypassed nodes pass their first input of the same type through unchanged, or nothing when there is none.");
        if (n.bypassable() && ImGui.checkbox("Freeze result",n.frozen)) edit(n.frozen?"Unfreeze":"Freeze",()->n.frozen=!n.frozen);
        Ui.tooltip("Keep this node's last result and stop recomputing it, whatever happens upstream (Houdini's lock).\nIt is kept for this session: the first preview after opening the file computes it once.");
        if (n.type()==Type.GEOMETRY && ImGui.checkbox("Template (ghost in preview)",n.template)) edit(n.template?"Untemplate":"Template",()->n.template=!n.template);
        if (n.type()==Type.GEOMETRY) Ui.tooltip("Show this node's geometry as a see-through ghost while another node is displayed (Houdini's template flag).");
        if (n.passThrough()) drawSwitch(n);
        drawToolNodes(n);
        if (n.op==Op.PYTHON) drawPython(n);
        if (n.op==Op.NUMBER || n.op==Op.NUMBER_INPUT) {
            // Houdini's parameter type: Float or Integer
            if (parameterCombo("Type",n.integer?"Integer":"Float")) {
                if (ImGui.selectable("Float",!n.integer) && n.integer) edit("Float parameter",()->n.integer=false);
                if (ImGui.selectable("Integer",n.integer) && !n.integer) edit("Integer parameter",()->{ n.integer=true; n.value=Math.rint(n.value); });
                ImGui.endCombo();
            }
        }
        if (n.type()==Type.GEOMETRY || n.type()==Type.CURVE || n.type()==Type.FIELD) {
            if (ImGui.button(flag.equals(n.id)?"Previewing":"Preview (Ctrl Shift click)")) preview(n);
            if (n.type()!=Type.FIELD) { ImGui.sameLine(); if (ImGui.button("Bake this node...")) bakeDialog(n.id); }
        }
        if (n.op == Op.ASSEMBLY && n.assembly != null) {
            drawAssemblySockets(n);
        } else {
            for (String socket : n.sockets()) {
                if (drawInspectorSocket(n, socket)) return;
            }
        }
        if (n.op==Op.MERGE) {
            if (n.inputs.containsKey("mask")) {
                if (ImGui.checkbox("Invert mask",n.invertMask)) edit("Invert mask",()->n.invertMask=!n.invertMask);
                if (ImGui.isItemHovered()) ImGui.setTooltip(n.mergeInputs>=2
                        ? "Apply the topmost wired layer only where the mask has no block."
                        : "Apply the upper layer only where the mask has no block.");
            }
            if (n.mergeInputs==0 && n.inputs.containsKey("upper") && n.inputs.containsKey("lower") && ImGui.button("Swap priority"))
                edit("Swap priority",()->{String upper=n.inputs.get("upper"); n.inputs.put("upper",n.inputs.get("lower")); n.inputs.put("lower",upper);});
            boolean canAdd = n.mergeInputs < MAX_MERGE_INPUTS;
            if (!canAdd) ImGui.beginDisabled();
            if (ImGui.button("Add input")) edit("Add merge input",()->MergeInputs.addInput(n));
            if (!canAdd) ImGui.endDisabled();
            Ui.tooltip("Add another ordered geometry input (up to " + MAX_MERGE_INPUTS + "). Later inputs overwrite earlier ones.");
            if (n.mergeInputs > 2) {
                ImGui.sameLine();
                if (ImGui.button("Remove last")) edit("Remove merge input",()->MergeInputs.removeLastInput(n));
                Ui.tooltip("Remove the highest input slot.");
            }
        }
        if (n.op==Op.NUMBER_INPUT || n.op==Op.NUMBER) {
            if (!n.refs.containsKey(NodeRefs.VALUE)) {
                drawNumericInput(graph, n, "Value");
            } else ImGui.textDisabled("Value");
            refMenu(n,NodeRefs.VALUE);
        }
        if (n.op==Op.ADD || n.op==Op.MULTIPLY || n.op==Op.SUBTRACT || n.op==Op.DIVIDE)
            number("Value",n.value,v->n.value=v);
        if (n.op==Op.VECTOR_INPUT && n.refs.containsKey(NodeRefs.VALUE)) { ImGui.textDisabled("Value"); refMenu(n,NodeRefs.VALUE); }
        annotations.draw(n);
        drawFieldSettings(n);
        if (n.type()==Type.FIELD) drawFieldPreview(n);
        if (n.op==Op.CURVE_LINE) {
            if (free(n,"start")) vector3d("Start",n.vector,v->n.vector=v);
            if (free(n,"end")) vector3d("End",n.otherVector,v->n.otherVector=v);
        }
        if (n.op==Op.CURVE_CIRCLE) {
            if (free(n,"center")) vector3d("Center",n.vector,v->n.vector=v);
            if (free(n,"radius")) number("Radius",n.value,v->n.value=Math.max(0.5,v));
            if (parameterCombo("Axis",String.valueOf("XYZ".charAt(Math.clamp(n.axis,0,2))))) {
                for (int axis=0;axis<3;axis++) {
                    int chosen=axis;
                    if (ImGui.selectable(String.valueOf("XYZ".charAt(axis)),axis==n.axis)) edit("Circle axis",()->n.axis=chosen);
                }
                ImGui.endCombo();
            }
            Ui.tooltip("The circle lies across this axis: Y draws it flat on the ground.");
            number("Arc (degrees)",n.mathC,v->n.mathC=Math.clamp(v,-360,360));
        }
        if (n.op==Op.CURVE_POINTS || n.op==Op.CURVE_INSTANCE) {
            if (free(n,"spacing")) number("Spacing",n.value,v->n.value=Math.max(0.25,v));
            if (free(n,"along")) number("Start offset",n.mathA,v->n.mathA=v);
        }
        if (n.op==Op.CURVE_INSTANCE) {
            if (ImGui.checkbox("Align to curve",n.curveAlign)) edit("Align to curve",()->n.curveAlign=!n.curveAlign);
            Ui.tooltip("Turn each copy in quarter turns about Y so the asset's +X follows the curve.");
        }
        if (n.op==Op.CURVE_BLOCKS && free(n,"block")) blockState("Block state",n);
        if (n.op==Op.SURFACE && free(n,"direction"))
            number("Direction (negative or positive)",n.value,v->n.value=v);
        if (n.op==Op.MATH) {
            if (free(n,"a")) number(n.math.socketLabel("a"),n.mathA,v->n.mathA=v);
            if (n.math.arity>1 && free(n,"b")) number(n.math.socketLabel("b"),n.value,v->n.value=v);
            if (n.math.arity>2 && free(n,"c")) number(n.math.socketLabel("c"),n.mathC,v->n.mathC=v);
        }
        if (n.op==Op.VECTOR_MATH || n.op==Op.VECTOR_MEASURE || n.op==Op.SEPARATE_XYZ) {
            if (free(n,"vector")) vector3d(n.op==Op.SEPARATE_XYZ ? "Vector" : n.op==Op.VECTOR_MATH ? n.vectorMath.socketLabel("vector") : "A",n.vector,v->n.vector=v);
            if (n.sockets().contains("other") && free(n,"other")) vector3d(n.op==Op.VECTOR_MATH ? n.vectorMath.socketLabel("other") : "B",n.otherVector,v->n.otherVector=v);
            if (n.sockets().contains("third") && free(n,"third")) vector3d(n.vectorMath.socketLabel("third"),n.thirdVector,v->n.thirdVector=v);
            if (n.sockets().contains("factor") && free(n,"factor")) number(n.vectorMath.socketLabel("factor"),n.value,v->n.value=v);
        }
        if ((n.op==Op.ARRAY || n.op==Op.SCATTER) && free(n,"count")) integer("Count",n.count,v->n.count=v);
        if (n.op==Op.SCATTER && free(n,"seed")) integer("Seed",n.seed,v->n.seed=v);
        if (n.op==Op.SCATTER && free(n,"spacing")) {
            number("Min spacing",n.value,v->n.value=Math.max(0,v));
            Ui.tooltip("No two picked points are closer than this many blocks.\nSet 8 to keep saplings more than 7 blocks apart. 1 or less: no limit.\nCount is then the most points to pick: fewer fit when the spacing is wide.");
        }
        if (n.op==Op.MASK) drawMask(n);
        if (n.op==Op.REPEAT) {
            if (free(n,"count"))
                integer("Iterations",n.count,v->n.count=Math.clamp(v,0,GraphEvaluator.MAX_ITERATIONS));
            if (ImGui.checkbox("Feed back each iteration",n.feedback)) edit("Feed back",()->n.feedback=!n.feedback);
            if (ImGui.isItemHovered()) ImGui.setTooltip("Off: merge every iteration's result.\nOn: pass each result into the body's geometry input and output the last one.");
            ImGui.textDisabled("The body's Index input counts 0, 1, 2... Press Tab to edit the body.");
        }
        if (n.op==Op.RANDOM) {
            if (free(n,"min")) number("Min",n.mathA,v->n.mathA=v);
            if (free(n,"max")) number("Max",n.value,v->n.value=v);
            if (free(n,"seed")) integer("Seed",n.seed,v->n.seed=v);
            if (ImGui.checkbox("Whole numbers",n.randomInteger)) edit("Whole numbers",()->n.randomInteger=!n.randomInteger);
            if (ImGui.isItemHovered()) ImGui.setTooltip("Pick a whole number from min to max, both included.\nWire a Repeat body's Index into Seed for a new value each iteration.");
        }
        if ((n.op==Op.COMPONENT || n.op==Op.SURFACE) && free(n,"axis"))
            integer("Axis (0 X, 1 Y, 2 Z)",n.axis,v->n.axis=Math.clamp(v,0,2));
        if (n.op==Op.TRANSFORM) {
            if (free(n,"turnsX")) rotation("X rotation",n.turnsX,v->n.turnsX=v);
            if (free(n,"turns")) rotation("Y rotation",n.turns,v->n.turns=v);
            if (free(n,"turnsZ")) rotation("Z rotation",n.turnsZ,v->n.turnsZ=v);
        }
        if (n.op==Op.ARRAY && free(n,"step") || n.op==Op.TRANSFORM && free(n,"offset")
                || n.op==Op.VECTOR || n.op==Op.VECTOR_INPUT)
            vector3d("XYZ",n.vector,v->n.vector=v);
        if (n.op==Op.TRANSFORM) drawPivotControls(n, true);
        if (n.op==Op.BOUNDS && parameterCombo("Measure",n.measure)) {
            for (String mode:List.of("min","max","size")) if (ImGui.selectable(mode)) edit("Measure",()->n.measure=mode);
            ImGui.endCombo();
        }
        if (n.op==Op.ALIGN_TOP) {
            AlignmentSide side = n.alignmentSide == null ? AlignmentSide.TOP : n.alignmentSide;
            if (parameterCombo("Side",side.label)) {
                for (AlignmentSide option : AlignmentSide.values()) {
                    if (ImGui.selectable(option.label,option==side))
                        edit("Align to side",()->n.alignmentSide=option);
                }
                ImGui.endCombo();
            }
        }
        if (n.op==Op.BLOCK_STATE || n.op==Op.BLOCK_STATE_INPUT) {
            if (n.refs.containsKey(NodeRefs.VALUE)) {
                ImGui.textDisabled("Block state");
                refMenu(n,NodeRefs.VALUE);
            } else blockState("Block state",n,NodeRefs.VALUE);
        }
        if (ParamUiSpec.supports(n.op)) drawParamUiEditor(n);
        if (n.op==Op.BLOCK && free(n,"block")) blockState("Block state",n);
        if (n.op==Op.BLOCK) {
            if (ImGui.checkbox("Complete beds",n.completeBeds)) edit("Complete beds",()->n.completeBeds=!n.completeBeds);
            if (ImGui.isItemHovered()) ImGui.setTooltip("Generate the matching head or foot beside the bed block.");
            var state = n.inputs.containsKey("block") ? null : BlockParsing.parse(n.block);
            boolean chestOption = n.inputs.containsKey("block") || n.completeChests
                    || state != null && state.getBlock() instanceof net.minecraft.world.level.block.ChestBlock;
            if (chestOption && ImGui.checkbox("Complete chests",n.completeChests))
                edit("Complete chests",()->n.completeChests=!n.completeChests);
            if (chestOption) Ui.tooltip("Pair chest blocks into a double chest (left and right halves).");
            if ((n.inputs.containsKey("block") || state != null && state.getBlock() instanceof net.minecraft.world.level.block.DoorBlock)
                    && ImGui.checkbox("Single door half",n.singleDoorHalf))
                edit("Single door half",()->n.singleDoorHalf=!n.singleDoorHalf);
            if (state != null && state.getBlock() instanceof net.minecraft.world.level.block.SignBlock
                    || (n.inputs.containsKey("block") && n.signText != null)) {
                ImString text=new ImString(n.signText==null?"":n.signText,256);
                ImGui.textDisabled("Sign text (up to 4 lines)");
                if (ImGui.inputTextMultiline("##sign-text-"+n.id,text,ImGui.getContentRegionAvailX(),ImGui.getTextLineHeight()*4.4f)) {
                    String val=text.get();
                    edit("Sign text",()->n.signText=val.isEmpty()?null:val);
                }
                String curColor=n.signColor==null?"black":n.signColor;
                if (parameterCombo("Sign color",curColor)) {
                    for (var dye : net.minecraft.world.item.DyeColor.values()) {
                        String dyeName=dye.getSerializedName();
                        if (ImGui.selectable(dyeName,dyeName.equals(curColor)))
                            edit("Sign color",()->n.signColor=dyeName);
                    }
                    ImGui.endCombo();
                }
                if (ImGui.checkbox("Glowing text",n.signGlow)) edit("Glowing text",()->n.signGlow=!n.signGlow);
            }
        }
        if (GraphEvaluator.supportsNeighborConnections(n.op)) {
            if (ImGui.checkbox("Connect panes, bars, fences, and walls",n.connectPanes))
                edit("Connect neighboring blocks",()->n.connectPanes=!n.connectPanes);
            if (ImGui.isItemHovered()) ImGui.setTooltip("Recalculate connections from neighboring blocks in this node's output.");
        }
        if (n.op==Op.SOURCE) {
            string("Asset path",n.path,v->n.path=v);
            if (n.path.endsWith(".lasm") && ImGui.button("Enter assembly")) openLinked(n);
        }
        if (n.op==Op.EDIT) {
            parameterLabel("Brush block");
            dev.vitruvius.editor.view.BlockSelector.SHARED.drawField(
                    "edit-brush-"+n.id, brush, dev.vitruvius.editor.view.BlockSelector.Options.SINGLE,
                    val -> brush = val);
            if (parameterCombo("Tool",tool)) {
                for (String m:List.of("Inspect","Add","Replace","Erase")) if (ImGui.selectable(m)) {tool=m; if (!flag.equals(n.id)) { flag=n.id; changed=true; fitOnPreviewArrival=true; }}
                ImGui.endCombo();
            }
            if (ImGui.button("Place at origin")) safely(()->stroke(Vec3i.ZERO,brush));
        }
    }

    private void drawMask(Node n) {
        blockField("Blocks", "mask-pattern", n.pattern==null?"":n.pattern, v->n.pattern=v, null, n,
                dev.vitruvius.editor.view.BlockSelector.Options.PATTERN);
        Ui.tooltip("Blocks to pick, separated by commas: dirt, grass_block, *_log.\nAdd state properties to pick by orientation: oak_log[axis=y], *_stairs[facing=north].\nLeave blank for every block.");
        if (ImGui.checkbox("Exclude these blocks",n.invertMask)) edit("Exclude blocks",()->n.invertMask=!n.invertMask);
        Ui.tooltip("Pick every block except the ones listed.");
        ImGui.textDisabled("Faces");
        for (BlockMask.Face face:BlockMask.Face.values()) {
            if (face.ordinal()%2==1) ImGui.sameLine(160*Ui.s());
            if (ImGui.checkbox(face.label+"##face"+face.ordinal(),face.in(n.faces))) edit("Mask faces",()->n.faces^=face.bit());
        }
        if (free(n,"clearance")) {
            integer("Clearance",(int)Math.round(n.value),v->n.value=Math.max(0,v));
            Ui.tooltip("Free cells needed in front of a face: 1 means the face is exposed,\n8 means 8 empty blocks above an upward face. 0 picks covered faces too.");
        }
    }

    static void parameterLabel(String label) {
        int marker=label.indexOf("##");
        String caption=marker<0?label:label.substring(0,marker);
        float scale=Ui.s();
        float available=ImGui.getContentRegionAvailX();
        float labelWidth=Math.min(152*scale,available*.32f);
        float fieldX=ImGui.getCursorPosX()+labelWidth;
        ImGui.alignTextToFramePadding();
        if (ImGui.calcTextSizeX(caption)+ImGui.getStyle().getItemSpacingX()<labelWidth) {
            ImGui.textUnformatted(caption);
            ImGui.sameLine(0,0);
            ImGui.setCursorPosX(fieldX);
        } else ImGui.textWrapped(caption);
    }

    static String parameterField(String label,float trailingWidth) {
        parameterLabel(label);
        float scale=Ui.s();
        float fieldWidth=ImGui.getContentRegionAvailX();
        if (fieldWidth-trailingWidth>=100*scale) fieldWidth-=trailingWidth;
        ImGui.setNextItemWidth(Math.clamp(fieldWidth,1,360*scale));
        return "##"+label;
    }

    static boolean parameterCombo(String label,String current) {
        return parameterCombo(label,current,0);
    }

    static boolean parameterCombo(String label,String current,float trailingWidth) {
        return ImGui.beginCombo(parameterField(label,trailingWidth),current);
    }

    void string(String label,String current,java.util.function.Consumer<String> setter) {
        string(label,current,setter,0);
    }
    private void string(String label,String current,java.util.function.Consumer<String> setter,float trailingWidth) {
        ImString field=new ImString(current,512);
        if (ImGui.inputText(parameterField(label,trailingWidth),field)) edit(label,()->setter.accept(field.get()));
    }
    private void blockState(String label,Node node) {
        blockState(label,node,null);
    }
    private void blockState(String label,Node node,String reference) {
        blockField(label,"block",node.block,v->node.block=v,reference,node);
    }
    private void blockField(String label,String idSuffix,String current,java.util.function.Consumer<String> setter,String reference,Node node) {
        blockField(label,idSuffix,current,setter,reference,node,dev.vitruvius.editor.view.BlockSelector.Options.SINGLE);
    }
    private void blockField(String label,String idSuffix,String current,java.util.function.Consumer<String> setter,String reference,Node node,
                            dev.vitruvius.editor.view.BlockSelector.Options options) {
        String cur=current==null?"":current;
        parameterLabel(label);
        dev.vitruvius.editor.view.BlockSelector.SHARED.drawField(
                (node!=null?node.id:"wb")+"-"+idSuffix, cur, options,
                id->edit("Choose block",()->setter.accept(id)));
        if (reference!=null && node!=null) refMenu(node,reference);
    }
    private void mathModeScalar(Node n) {
        if (!parameterCombo("Operation",NodeMath.label(n.math))) return;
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
        if (parameterCombo("Mode",cm.label)) {
            for (ClipMode opt : ClipMode.values()) {
                if (ImGui.selectable(opt.label,opt==cm) && opt!=cm) {
                    edit("Clip mode",()->{ n.clipMode=opt; n.inputs.keySet().retainAll(n.sockets()); });
                }
            }
            ImGui.endCombo();
        }
        if (ImGui.checkbox("Relative to bounds center",n.clipRelativeToBounds))
            edit("Clip origin mode",()->n.clipRelativeToBounds=!n.clipRelativeToBounds);
        if (free(n,"center")) vector3d("Center",n.vector,v->n.vector=v);
        if (cm==ClipMode.AXES) {
            clipAxisCombo("X axis",n.clipX==null?ClipSide.OFF:n.clipX,s->n.clipX=s);
            clipAxisCombo("Y axis",n.clipY==null?ClipSide.KEEP_NEGATIVE:n.clipY,s->n.clipY=s);
            clipAxisCombo("Z axis",n.clipZ==null?ClipSide.OFF:n.clipZ,s->n.clipZ=s);
        } else {
            if (free(n,"direction")) {
                vector3d("Direction",n.otherVector,v->n.otherVector=v);
                ImGui.textDisabled("Preset:");
                presetDir("+X",new Vec3d(1,0,0),n); ImGui.sameLine();
                presetDir("-X",new Vec3d(-1,0,0),n); ImGui.sameLine();
                presetDir("+Y",new Vec3d(0,1,0),n); ImGui.sameLine();
                presetDir("-Y",new Vec3d(0,-1,0),n); ImGui.sameLine();
                presetDir("+Z",new Vec3d(0,0,1),n); ImGui.sameLine();
                presetDir("-Z",new Vec3d(0,0,-1),n);
            }
            if (free(n,"distance")) number("Distance",n.value,v->n.value=v);
            String keepLabel=n.clipKeepPositive?"Above plane (+)":"Below plane (-)";
            if (parameterCombo("Keep",keepLabel)) {
                if (ImGui.selectable("Above plane (+)",n.clipKeepPositive)) edit("Clip keep",()->n.clipKeepPositive=true);
                if (ImGui.selectable("Below plane (-)",!n.clipKeepPositive)) edit("Clip keep",()->n.clipKeepPositive=false);
                ImGui.endCombo();
            }
        }
    }
    private static List<String> blockIds() {
        if (blockIdCatalog==null) {
            blockIdCatalog=net.minecraft.core.registries.BuiltInRegistries.BLOCK.keySet().stream()
                    .map(Object::toString)
                    .filter(id->!id.equals("minecraft:air") && !id.equals("minecraft:void_air") && !id.equals("minecraft:cave_air"))
                    .sorted()
                    .toList();
        }
        return blockIdCatalog;
    }

    /** The Python node's Houdini-style script editor and script-declared parameters. */
    private void drawPython(Node n) {
        if (n.pyParams == null) n.pyParams = new LinkedHashMap<>();
        List<PythonNode.Param> params = PythonNode.parseParams(n.code);
        if (!params.isEmpty()) {
            drawPythonSeed(n);
            for (PythonNode.Param p : params) drawPythonParam(n, p);
            ImGui.separator();
        }
        pythonEditor.drawInline(n,nodeError(n),WorkbenchWindow::blockIds,text->edit("Python script",()->{
            n.code=text;
            Set<String> valid = new HashSet<>(n.sockets());
            n.inputs.keySet().removeIf(k -> !valid.contains(k));
        }));
        if (params.isEmpty()) {
            drawPythonSeed(n);
            if (free(n,"a")) number("A",n.mathA,v->n.mathA=v);
            if (free(n,"b")) number("B",n.value,v->n.value=v);
            if (free(n,"c")) number("C",n.mathC,v->n.mathC=v);
        }
    }

    private void drawPythonSeed(Node n) {
        if (!free(n,"seed")) return;
        String rollLabel = "Roll";
        float rollW = ImGui.calcTextSizeX(rollLabel) + 2 * ImGui.getStyle().getFramePaddingX() + ImGui.getStyle().getItemSpacingX();
        int[] field = {n.seed};
        boolean edited = ImGui.dragInt(parameterField("Seed", rollW), field, 0.2f);
        if (ImGui.isItemActivated()) numericEdited = false;
        if (edited) numericChange(() -> n.seed = field[0]);
        if (ImGui.isItemDeactivated()) numericEdited = false;
        Ui.tooltip("Seeds the random module (random.random(), random.randint...). Drag or Ctrl-click to type.");
        ImGui.sameLine();
        if (ImGui.button(rollLabel + "##py-seed-roll")) {
            int next = ThreadLocalRandom.current().nextInt(1, 100_000);
            edit("Roll seed", () -> n.seed = next);
        }
        Ui.tooltip("Pick a new random seed.");
    }

    private void drawAssemblySockets(Node n) {
        List<String> ungrouped = new ArrayList<>();
        Map<String, List<String>> folders = new LinkedHashMap<>();
        for (String socket : n.sockets()) {
            Node port = n.bodySocket(socket) ? n.assembly.find(socket) : null;
            String folder = port != null && port.paramUi != null ? port.paramUi.folder.strip() : "";
            if (folder.isEmpty()) ungrouped.add(socket);
            else folders.computeIfAbsent(folder, ignored -> new ArrayList<>()).add(socket);
        }
        for (String socket : ungrouped) {
            if (drawInspectorSocket(n, socket)) return;
        }
        for (var entry : folders.entrySet()) {
            String folder = entry.getKey();
            if (ImGui.collapsingHeader(folder + "##folder_" + n.id + "_" + folder, ImGuiTreeNodeFlags.DefaultOpen)) {
                for (String socket : entry.getValue()) {
                    if (drawInspectorSocket(n, socket)) return;
                }
            }
        }
    }

    private boolean drawInspectorSocket(Node n, String socket) {
        Node port = n.bodySocket(socket) ? n.assembly.find(socket) : null;
        ParamUiSpec ui = port != null ? port.paramUi : null;
        if (port != null && ui != null && ui.readOnly) {
            Object val = readoutValue(n, port);
            String shown = ParamUiSpec.formatReadout(port, val);
            ImGui.beginDisabled();
            ImString ro = new ImString(shown, 256);
            ImGui.inputText(parameterField(port.name + "##ro_" + port.id, 0), ro, ImGuiInputTextFlags.ReadOnly);
            ImGui.endDisabled();
            if (!ui.tooltip.isBlank()) Ui.tooltip(ui.tooltip);
            return false;
        }
        String id = n.inputs.get(socket);
        Type type = n.inputType(socket);
        String label = n.socketLabel(socket);
        if (n.op == Op.MERGE && socket.equals("mask")) label = n.mergeInputs >= 2 ? "Top layer mask" : "Upper layer mask";
        if (id == null && n.refs.containsKey(socket)) label += " (ref)";
        if (n.op == Op.TRANSFORM) label = switch (socket) {
            case "turnsX" -> "X turns input";
            case "turns" -> "Y turns input";
            case "turnsZ" -> "Z turns input";
            default -> label;
        };
        int mergeIdx = n.op == Op.MERGE && n.mergeInputs >= 2 ? MergeInputs.parseIndex(socket) : -1;
        float trailing = mergeIdx >= 0 ? 2 * (ImGui.getFrameHeight() + ImGui.getStyle().getItemSpacingX()) : 0;
        String unwired = n.op == Op.MERGE && socket.equals("mask") ? "None" : n.refs.containsKey(socket) ? "Reference" : "Default";
        if (parameterCombo(label + "##" + socket, id == null ? unwired : outputLabel(graph.find(id), id), trailing)) {
            if (ImGui.selectable("Disconnect")) edit("Disconnect", () -> n.inputs.remove(socket));
            for (Node source : graph.nodes) {
                if (source == n || source.type() != type || graph.dependsOn(source, n.id)) continue;
                for (int i = 0; i < outputCount(source); i++) {
                    String wire = outputWire(source.id, i);
                    if (ImGui.selectable(outputLabel(source, wire) + "##" + wire, wire.equals(id)))
                        edit("Connect", () -> n.inputs.put(socket, wire));
                }
            }
            ImGui.endCombo();
        }
        if (mergeIdx >= 0) {
            int maxIdx = Math.clamp(n.mergeInputs, 2, MAX_MERGE_INPUTS) - 1;
            ImGui.sameLine();
            if (mergeIdx == 0) ImGui.beginDisabled();
            if (ImGui.arrowButton("##merge-up-" + socket, ImGuiDir.Up))
                edit("Reorder merge input", () -> MergeInputs.moveInput(n, mergeIdx, -1));
            if (mergeIdx == 0) ImGui.endDisabled();
            Ui.tooltip("Move earlier (lower precedence).");
            ImGui.sameLine();
            if (mergeIdx >= maxIdx) ImGui.beginDisabled();
            if (ImGui.arrowButton("##merge-dn-" + socket, ImGuiDir.Down))
                edit("Reorder merge input", () -> MergeInputs.moveInput(n, mergeIdx, 1));
            if (mergeIdx >= maxIdx) ImGui.endDisabled();
            Ui.tooltip("Move later (higher precedence).");
        }
        refMenu(n, socket);
        id = n.inputs.get(socket);
        if (id == null && GraphEdits.canDrive(type)) {
            boolean drive = ImGui.smallButton("Drive##" + socket);
            Ui.tooltip("Create and connect a node using this input's current value.");
            if (drive) {
                edit("Create parameter driver", () -> nodes.select(GraphEdits.drive(graph, n, socket)));
                return true;
            }
            if (inSubnet() || GraphEdits.canDrive(type)) toolbarItem("Expose");
        }
        if (id == null && (inSubnet() || GraphEdits.canDrive(type))) {
            boolean expose = ImGui.smallButton("Expose##" + socket);
            Ui.tooltip(inSubnet() ? "Add this input to the parent assembly's interface."
                    : "Add this input to the asset's exposed controls.");
            if (expose) {
                edit("Expose parameter", () -> GraphEdits.expose(graph, n, socket));
                id = n.inputs.get(socket);
            }
        }
        if (id != null && graph.find(id).parameter())
            ImGui.textDisabled(inSubnet() ? "Exposed on parent" : "Asset input");
        if (id == null && n.bodySocket(socket) && !n.refs.containsKey(socket)) {
            if (type == Type.NUMBER) drawNumericInput(n.assembly, port, port.name + "##default" + port.id);
            if (type == Type.VECTOR) drawVectorInput(port, port.name + "##default" + port.id);
            if (type == Type.BLOCK_STATE) {
                blockState(port.name + "##default" + port.id, port);
                if (ui != null && !ui.tooltip.isBlank()) Ui.tooltip(ui.tooltip);
            }
        }
        return false;
    }

    private Object readoutValue(Node assemblyNode, Node port) {
        if (statsScope.equals(scope)) {
            Map<String, Object> m = assemblyReadouts.get(assemblyNode.id);
            if (m != null && m.containsKey(port.id)) return m.get(port.id);
        }
        return switch (port.op) {
            case NUMBER_INPUT -> port.paramUi != null ? port.paramUi.clamp(port.value, port.integer) : port.value;
            case VECTOR_INPUT -> port.paramUi != null ? port.paramUi.clamp(port.vector) : port.vector;
            case BLOCK_STATE_INPUT -> port.block;
            default -> port.value;
        };
    }

    private void drawParamUiEditor(Node n) {
        if (!ImGui.collapsingHeader("Parameter UI##paramui_" + n.id)) return;
        if (n.paramUi == null) n.paramUi = new ParamUiSpec();
        ParamUiSpec ui = n.paramUi;
        string("Folder", ui.folder, v -> ui.folder = v);
        Ui.tooltip("Group this parameter in a collapsible folder on the outer assembly node and Properties.");
        string("Tooltip", ui.tooltip, v -> ui.tooltip = v);
        string("Unit", ui.unit, v -> ui.unit = v);
        if (ImGui.checkbox("Read only on outer node", ui.readOnly)) edit("Read only", () -> ui.readOnly = !ui.readOnly);
        Ui.tooltip("Display as a live computed readout on the outer node; overrides are ignored.");
        if (n.op == Op.NUMBER_INPUT || n.op == Op.VECTOR_INPUT) {
            boolean hasMin = ui.min != null;
            if (ImGui.checkbox("Min limit", hasMin)) edit("Min limit", () -> {
                ui.min = hasMin ? null : (ui.max != null ? Math.min(0.0, ui.max) : 0.0);
                ui.repair();
            });
            if (ui.min != null) number("Min", ui.min, v -> ui.min = ui.max != null ? Math.min(v, ui.max) : v);
            boolean hasMax = ui.max != null;
            if (ImGui.checkbox("Max limit", hasMax)) edit("Max limit", () -> {
                ui.max = hasMax ? null : (ui.min != null ? Math.max(100.0, ui.min) : 100.0);
                ui.repair();
            });
            if (ui.max != null) number("Max", ui.max, v -> ui.max = ui.min != null ? Math.max(v, ui.min) : v);
            number("Step (0 = auto)", ui.step, v -> ui.step = Math.max(0.0, v));
            Ui.tooltip("Scrub/slider step increment. Set 0 for automatic stepping.");
        }
        if (n.op == Op.NUMBER_INPUT) {
            ParamUiSpec.Widget curWidget = ui.widget == null ? ParamUiSpec.Widget.AUTO : ui.widget;
            if (parameterCombo("Widget", curWidget.label)) {
                for (ParamUiSpec.Widget opt : ParamUiSpec.Widget.values()) {
                    if (ImGui.selectable(opt.label, opt == curWidget)) edit("Parameter widget", () -> ui.widget = opt);
                }
                ImGui.endCombo();
            }
            if (curWidget == ParamUiSpec.Widget.CHOICE || (ui.choices != null && !ui.choices.isEmpty())) {
                String joined = String.join(", ", ui.choices == null ? List.of() : ui.choices);
                string("Choices (comma)", joined, v -> {
                    List<String> list = new ArrayList<>();
                    for (String part : v.split(",")) {
                        String t = part.strip();
                        if (!t.isEmpty()) list.add(t);
                    }
                    ui.choices = list;
                });
                Ui.tooltip("Dropdown labels mapped to 0, 1, 2…");
            }
        }
        string("Visible when", ui.visibleWhen, v -> ui.visibleWhen = v);
        Ui.tooltip("Condition against sibling input names/IDs, e.g. hasRoof=1 or !flat && mode!=0");
        string("Enabled when", ui.enabledWhen, v -> ui.enabledWhen = v);
        Ui.tooltip("Disable parameter unless this condition is true.");
    }

    private void drawVectorInput(Node port, String label) {
        ParamUiSpec ui = port.paramUi;
        Vec3d current = port.vector != null ? port.vector : Vec3d.ZERO;
        if (ui == null || (ui.min == null && ui.max == null && ui.step <= 0 && ui.unit.isBlank() && ui.tooltip.isBlank())) {
            vector3d(label, current, v -> port.vector = v);
            return;
        }
        String header = label.split("##", 2)[0];
        if (!ui.unit.isBlank()) header += " (" + ui.unit.strip() + ")";
        ImGui.text(header);
        if (!ui.tooltip.isBlank()) Ui.tooltip(ui.tooltip);
        ImGui.pushID(label);
        float lo = ui.min != null ? ui.min.floatValue() : -Float.MAX_VALUE;
        float hi = ui.max != null ? ui.max.floatValue() : Float.MAX_VALUE;
        float speed = ui.step > 0 ? (float) ui.step : 0.05f;
        for (int axis = 0; axis < 3; axis++) {
            int component = axis;
            float[] field = {(float) ui.clamp(current.get(axis), false)};
            boolean edited = ImGui.dragFloat(parameterField(String.valueOf("XYZ".charAt(axis)), 0), field, speed, lo, hi, "%.4g");
            if (ImGui.isItemActivated()) numericEdited = false;
            if (edited && Float.isFinite(field[0])) {
                double next = ui.snap(field[0], false);
                numericChange(() -> port.vector = (port.vector != null ? port.vector : Vec3d.ZERO).with(component, next));
            }
            if (ImGui.isItemDeactivated()) numericEdited = false;
            if (!ui.tooltip.isBlank()) Ui.tooltip(ui.tooltip);
        }
        ImGui.popID();
    }

    private void drawNumericInput(AssemblyGraph owner, Node input, String label) {
        var control = PythonNode.exposedControl(owner, input);
        ParamUiSpec ui = input.paramUi;
        ParamUiSpec.Widget widget = ui != null && ui.widget != null ? ui.widget : ParamUiSpec.Widget.AUTO;
        List<String> choices = ui != null && ui.choices != null && !ui.choices.isEmpty()
                ? ui.choices : (control != null ? control.choices() : List.of());
        boolean isChoice = (widget == ParamUiSpec.Widget.CHOICE && !choices.isEmpty())
                || (widget == ParamUiSpec.Widget.AUTO && control != null && control.type() == PythonNode.ParamType.CHOICE && !choices.isEmpty());
        boolean isBool = widget == ParamUiSpec.Widget.TOGGLE
                || (widget == ParamUiSpec.Widget.AUTO && control != null && control.type() == PythonNode.ParamType.BOOL);
        boolean isSeed = widget == ParamUiSpec.Widget.SEED;
        if (isChoice) {
            int current = Math.clamp((int) Math.round(input.value), 0, choices.size() - 1);
            if (parameterCombo(label, choices.get(current))) {
                for (int i = 0; i < choices.size(); i++) {
                    int choice = i;
                    if (ImGui.selectable(choices.get(i) + "##" + i, current == i))
                        edit("Set " + input.name, () -> input.value = choice);
                }
                ImGui.endCombo();
            }
            if (ui != null && !ui.tooltip.isBlank()) Ui.tooltip(ui.tooltip);
        } else if (isBool) {
            if (ImGui.checkbox(label, input.value != 0))
                edit("Set " + input.name, () -> input.value = input.value == 0 ? 1 : 0);
            if (ui != null && !ui.tooltip.isBlank()) Ui.tooltip(ui.tooltip);
        } else {
            boolean isInt = input.integer || isSeed || widget == ParamUiSpec.Widget.COLOR
                    || (control != null && control.type() == PythonNode.ParamType.INT);
            String unit = ui != null ? ui.unit.strip() : "";
            float rollW = isSeed ? 42 * Ui.s() + ImGui.getStyle().getItemSpacingX() : 0f;
            float unitW = (unit.isEmpty() ? 0 : ImGui.calcTextSizeX(unit) + ImGui.getStyle().getItemSpacingX()) + rollW;
            Double min = ui != null && ui.min != null ? ui.min : (control != null ? control.min() : null);
            Double max = ui != null && ui.max != null ? ui.max : (control != null ? control.max() : null);
            double curVal = ui != null ? ui.clamp(input.value, isInt) : (isInt ? Math.rint(input.value) : input.value);
            if (isInt) {
                int[] field = {(int) Math.round(curVal)};
                boolean edited;
                if (!isSeed && min != null && max != null && Math.ceil(min) <= Math.floor(max)) {
                    edited = ImGui.sliderInt(parameterField(label, unitW), field, (int) Math.ceil(min), (int) Math.floor(max));
                } else {
                    float speed = ui != null && ui.step > 0 ? Math.max(0.1f, (float) ui.step) : 0.2f;
                    int lo = min != null ? (int) Math.ceil(min) : Integer.MIN_VALUE;
                    int hi = max != null ? (int) Math.floor(max) : Integer.MAX_VALUE;
                    edited = ImGui.dragInt(parameterField(label, unitW), field, speed, lo, hi);
                }
                if (ImGui.isItemActivated()) numericEdited = false;
                if (edited) {
                    double next = ui != null ? ui.snap(field[0], true) : field[0];
                    if (min != null) next = Math.max(Math.ceil(min), next);
                    if (max != null) next = Math.min(Math.floor(max), next);
                    double finalNext = next;
                    if (finalNext != curVal) numericChange(() -> input.value = finalNext);
                }
                if (ImGui.isItemDeactivated()) numericEdited = false;
                if (isSeed) {
                    ImGui.sameLine();
                    if (ImGui.button("Roll##seed_" + input.id)) {
                        int next = ThreadLocalRandom.current().nextInt(1, 100_000);
                        edit("Roll seed", () -> input.value = next);
                    }
                    Ui.tooltip("Generate a random seed.");
                }
            } else {
                float[] field = {(float) curVal};
                boolean edited;
                if (min != null && max != null && min <= max) {
                    edited = ImGui.sliderFloat(parameterField(label, unitW), field, min.floatValue(), max.floatValue(), "%.4g");
                } else {
                    float speed = ui != null && ui.step > 0 ? (float) ui.step : 0.05f;
                    float lo = min != null ? min.floatValue() : -Float.MAX_VALUE;
                    float hi = max != null ? max.floatValue() : Float.MAX_VALUE;
                    edited = ImGui.dragFloat(parameterField(label, unitW), field, speed, lo, hi, "%.4g");
                }
                if (ImGui.isItemActivated()) numericEdited = false;
                if (edited && Float.isFinite(field[0])) {
                    double next = ui != null ? ui.snap(field[0], false) : field[0];
                    if (min != null) next = Math.max(min, next);
                    if (max != null) next = Math.min(max, next);
                    double finalNext = next;
                    if (finalNext != curVal) numericChange(() -> input.value = finalNext);
                }
                if (ImGui.isItemDeactivated()) numericEdited = false;
            }
            if (ui != null && !ui.tooltip.isBlank()) Ui.tooltip(ui.tooltip);
            else if (ImGui.isItemHovered()) ImGui.setTooltip("Drag left or right. Ctrl-click to type.");
            if (!unit.isEmpty()) {
                ImGui.sameLine();
                ImGui.textDisabled(unit);
            }
        }
    }

    private void drawPythonParam(Node n, PythonNode.Param p) {
        if (!free(n, p.name())) return;
        String stored = n.pyParams.get(p.name());
        ImGui.pushID("pyparam-" + p.name());
        switch (p.type()) {
            case CHOICE -> {
                int idx = Math.clamp((int) Math.rint(PythonNode.paramDouble(p, stored)), 0, Math.max(0, p.choices().size() - 1));
                String current = p.choices().isEmpty() ? "" : p.choices().get(idx);
                if (parameterCombo(p.label(), current)) {
                    for (int i = 0; i < p.choices().size(); i++) {
                        int chosen = i;
                        if (ImGui.selectable(p.choices().get(i), i == idx))
                            edit(p.label(), () -> n.pyParams.put(p.name(), Integer.toString(chosen)));
                    }
                    ImGui.endCombo();
                }
            }
            case INT -> {
                int cur = (int) Math.rint(PythonNode.paramDouble(p, stored));
                integer(p.label(), cur, v -> {
                    int clamped = (int) Math.rint(PythonNode.clampParam(p, v));
                    n.pyParams.put(p.name(), Integer.toString(clamped));
                });
            }
            case FLOAT -> {
                double cur = PythonNode.paramDouble(p, stored);
                number(p.label(), cur, v -> {
                    double clamped = PythonNode.clampParam(p, v);
                    n.pyParams.put(p.name(), Double.toString(clamped));
                });
            }
            case BOOL -> {
                boolean cur = PythonNode.parseBool(stored != null ? stored : p.defaultValue(), false);
                if (ImGui.checkbox(p.label(), cur))
                    edit(p.label(), () -> n.pyParams.put(p.name(), Boolean.toString(!cur)));
            }
            case BLOCK -> {
                String cur = stored != null ? stored : p.defaultValue();
                parameterLabel(p.label());
                dev.vitruvius.editor.view.BlockSelector.SHARED.drawField(
                        "py-" + n.id + "-" + p.name(), cur, dev.vitruvius.editor.view.BlockSelector.Options.SINGLE,
                        id -> edit(p.label(), () -> n.pyParams.put(p.name(), id)));
            }
        }
        ImGui.popID();
    }
    /** Parameters of Mirror, Group, Blast, Replace, Hollow / fill, Object merge, Instance, Repeat and assembly presets. */
    private void drawToolNodes(Node n) {
        switch (n.op) {
            case ASSIGN_ROLE -> {
                if (parameterCombo("Role",n.role.name())) {
                    for (var role : dev.vitruvius.heavymatica.core.RegionRole.values())
                        if (ImGui.selectable(role.name(),role==n.role)) edit("Assign role",()->n.role=role);
                    ImGui.endCombo();
                }
                ImGui.textWrapped("Convert occupied blocks to role boxes. Empty spaces stay empty.");
            }
            case MIRROR -> {
                axisCombo(n,"Mirror axis");
                Ui.tooltip("The axis the copy is flipped along: X mirrors east and west.");
                drawPivotControls(n, true);
                if (!n.usePivot && !n.pivotCenter && free(n,"pivot")) {
                    if (ImGui.checkbox("Plane at the far side",n.atEdge)) edit("Mirror plane",()->n.atEdge=!n.atEdge);
                    Ui.tooltip("Put the mirror plane on the geometry's far face along the axis, so the copy attaches to it.");
                    if (n.atEdge && ImGui.checkbox("Share the middle row",n.shareMiddle)) edit("Share middle row",()->n.shareMiddle=!n.shareMiddle);
                    if (n.atEdge) Ui.tooltip("Mirror around the last row instead of next to it: an odd width, with one shared middle row.");
                    if (!n.atEdge) { number("Plane position",n.value,v->n.value=v); Ui.tooltip("Coordinate of the mirror plane. Whole numbers lie between blocks, .5 through the middle of a block."); }
                }
                if (ImGui.checkbox("Keep original",n.keep)) edit("Keep original",()->n.keep=!n.keep);
            }
            case SYMMETRY_ARRAY -> {
                SymmetryMode mode = n.symmetryMode == null ? SymmetryMode.ROTATE_4 : n.symmetryMode;
                if (parameterCombo("Symmetry mode", mode.label)) {
                    for (SymmetryMode opt : SymmetryMode.values()) {
                        if (ImGui.selectable(opt.label, opt == mode)) edit("Symmetry mode", () -> n.symmetryMode = opt);
                    }
                    ImGui.endCombo();
                }
                drawPivotControls(n, false);
            }
            case GROUP -> {
                string("Group name",n.group,v->n.group=v);
                blockField("Only block","match",n.match,v->n.match=v,null,n,dev.vitruvius.editor.view.BlockSelector.Options.OPTIONAL_SINGLE);
                Ui.tooltip("Select only this block, such as stone_bricks (properties are ignored). Leave empty for any block.");
                if (ImGui.checkbox("Only inside a box",n.useBox)) edit("Group box",()->n.useBox=!n.useBox);
                if (n.useBox) {
                    vector3d("Box from",n.vector,v->n.vector=v);
                    vector3d("Box to",n.otherVector,v->n.otherVector=v);
                }
                if (free(n,"percent")) { number("Percent",n.value,v->n.value=Math.clamp(v,0,100)); Ui.tooltip("Select only this share of the matching blocks, picked at random by Seed."); }
                if (free(n,"seed")) integer("Seed",n.seed,v->n.seed=v);
                ImGui.textDisabled("Wire geometry into Mask to select only where it has blocks.");
            }
            case BLAST -> {
                string("Group",n.group,v->n.group=v);
                Ui.tooltip("The group to delete, made by a Group node upstream. Empty means every block.");
                if (ImGui.checkbox("Keep only the group",n.keepOnly)) edit("Blast mode",()->n.keepOnly=!n.keepOnly);
            }
            case REPLACE -> {
                blockField("Replace block","match",n.match,v->n.match=v,null,n,dev.vitruvius.editor.view.BlockSelector.Options.OPTIONAL_SINGLE);
                Ui.tooltip("The block to replace, such as stone_bricks. Empty replaces every block.");
                if (free(n,"block")) blockState("With block",n);
                if (free(n,"percent")) { number("Percent",n.value,v->n.value=Math.clamp(v,0,100)); Ui.tooltip("Replace only this share of the blocks, picked at random by Seed: 30 % mossy bricks, say."); }
                if (free(n,"seed")) integer("Seed",n.seed,v->n.seed=v);
                string("Only in group",n.group,v->n.group=v);
                if (ImGui.checkbox("Keep block properties",n.keepProperties)) edit("Keep properties",()->n.keepProperties=!n.keepProperties);
                Ui.tooltip("Stairs stay stairs facing the same way: the new block takes the old one's facing, half and so on where it has them.");
                if (n.keepProperties && free(n,"block") && n.block.contains("["))
                    ImGui.textColored(Ui.c(0xE0A040),"Warning: explicit [...] properties in With block bypass Keep block properties.");
            }
            case SET_PROPERTY -> {
                blockField("Only block","match",n.match,v->n.match=v,null,n,dev.vitruvius.editor.view.BlockSelector.Options.OPTIONAL_SINGLE);
                Ui.tooltip("Apply only to this block ID (properties ignored). Leave empty for every block.");
                if (free(n,"block")) {
                    blockField("Target block","block",n.block,v->n.block=v,null,n,dev.vitruvius.editor.view.BlockSelector.Options.OPTIONAL_SINGLE);
                    Ui.tooltip("Optional new block ID to swap to. Leave empty to keep each block's existing ID.");
                }
                string("Properties",n.properties==null?"":n.properties,v->n.properties=v);
                Ui.tooltip("Comma-separated k=v properties to set, e.g. half=top,waterlogged=false.");
                string("Only in group",n.group,v->n.group=v);
                if (ImGui.checkbox("Keep existing properties",n.keepProperties)) edit("Keep properties",()->n.keepProperties=!n.keepProperties);
                Ui.tooltip("Keep existing compatible properties when swapping block ID or updating specific properties.");
            }
            case STAIR_FLIGHT -> {
                if (free(n,"steps")) integer("Steps",n.stairSteps,v->n.stairSteps=Math.clamp(v,1,256));
                if (free(n,"width")) integer("Width",n.stairWidth,v->n.stairWidth=Math.clamp(v,1,256));
                String dir = StairFlightGenerator.FACINGS.contains(n.stairFacing) ? n.stairFacing : "east";
                if (parameterCombo("Direction",dir)) {
                    for (String opt : StairFlightGenerator.FACINGS)
                        if (ImGui.selectable(opt,opt.equals(dir))) edit("Stair direction",()->n.stairFacing=opt);
                    ImGui.endCombo();
                }
                if (ImGui.checkbox("Solid soffit",n.stairSolid)) edit("Solid soffit",()->n.stairSolid=!n.stairSolid);
                Ui.tooltip("Fill solid blocks underneath the treads and landings.");
                integer("Start landing",n.stairLandingStart,v->n.stairLandingStart=Math.clamp(v,0,64));
                integer("End landing",n.stairLandingEnd,v->n.stairLandingEnd=Math.clamp(v,0,64));
                if (free(n,"block")) blockState("Tread block",n);
                if (free(n,"fill")) blockField("Soffit / fill block","fill",n.fill,v->n.fill=v,null,n);
            }
            case SHELL -> {
                if (parameterCombo("Mode",n.fillInside?"Fill inside":"Hollow out")) {
                    if (ImGui.selectable("Hollow out",!n.fillInside) && n.fillInside) edit("Hollow",()->n.fillInside=false);
                    if (ImGui.selectable("Fill inside",n.fillInside) && !n.fillInside) edit("Fill",()->n.fillInside=true);
                    ImGui.endCombo();
                }
                if (!n.fillInside && free(n,"thickness")) integer("Wall thickness",n.thickness,v->n.thickness=Math.clamp(v,1,256));
                if (n.fillInside && free(n,"block")) blockState("Fill block",n);
                if (ImGui.checkbox("Layer by layer",n.perLayer)) edit("Layer by layer",()->n.perLayer=!n.perLayer);
                Ui.tooltip("Work on each Y layer on its own: fills rooms without a roof, hollows walls but keeps floors.");
            }
            case OBJECT_MERGE -> {
                string("Object",n.path,v->n.path=v.strip());
                Ui.tooltip("The node to bring in, by name: OUT_walls, ../OUT_walls one level up, or Tower/OUT_roof inside an assembly.");
                if (parameterCombo("Pick##objmerge",n.path.isBlank()?"Choose a node":n.path)) {
                    for (Node o:graph.nodes) if (o!=n && o.type()==Type.GEOMETRY && o.op!=Op.OUTPUT && ImGui.selectable(o.name+"##om"+o.id))
                        edit("Object merge",()->n.path=o.name);
                    ImGui.endCombo();
                }
            }
            case INSTANCE -> {
                if (ImGui.checkbox("Random turns",n.randomTurns)) edit("Random turns",()->n.randomTurns=!n.randomTurns);
                Ui.tooltip("Turn each copy 0, 90, 180 or 270 degrees about Y, picked by Seed and the point.");
                if (n.randomTurns) integer("Seed",n.seed,v->n.seed=v);
            }
            case REPEAT -> {
                if (ImGui.checkbox("For each connected piece",n.eachPiece)) edit("For each piece",()->n.eachPiece=!n.eachPiece);
                Ui.tooltip("Run the body once per piece of the first geometry input (blocks touching by a face), instead of Count times.\nIndex counts the pieces.");
            }
            case ASSEMBLY -> drawPresets(n);
            default -> {}
        }
    }
    private void drawPivotControls(Node n, boolean optionalToggle) {
        boolean pivotWired = !free(n, "pivot");
        if (optionalToggle && !pivotWired) {
            if (ImGui.checkbox("Use pivot", n.usePivot)) edit("Use pivot", () -> n.usePivot = !n.usePivot);
            Ui.tooltip("Rotate or mirror around an explicit pivot in block-index space (e.g. 15 for 0..30, 15.5 for 0..31).");
        }
        if (!optionalToggle || n.usePivot || n.pivotCenter || pivotWired) {
            if (ImGui.checkbox("Center on bounds", n.pivotCenter)) edit("Center on bounds", () -> n.pivotCenter = !n.pivotCenter);
            Ui.tooltip("Compute pivot automatically as (min + max - 1) / 2 from input bounds.");
            if (!n.pivotCenter && !pivotWired) {
                vector3d("Pivot", n.pivot, v -> n.pivot = v);
                Ui.tooltip("Block-index pivot: integers sit on a block center (15 for 31-wide), .5 between blocks (15.5 for 32-wide).");
            }
        }
    }
    private void axisCombo(Node n,String label) {
        if (parameterCombo(label,String.valueOf("XYZ".charAt(Math.clamp(n.axis,0,2))))) {
            for (int axis=0;axis<3;axis++) {
                int chosen=axis;
                if (ImGui.selectable(String.valueOf("XYZ".charAt(axis)),axis==n.axis)) edit(label,()->n.axis=chosen);
            }
            ImGui.endCombo();
        }
    }
    private final ImString presetName=new ImString("Preset",64);
    /** Houdini's parameter presets: save the assembly inputs' current values by name, and apply them again. */
    private void drawPresets(Node n) {
        List<Node> ports=n.assembly.nodes.stream().filter(p->p.parameter() && presetValue(p)!=null).toList();
        if (ports.isEmpty()) return;
        if (parameterCombo("Presets",n.presets.isEmpty()?"None saved":"Apply...")) {
            for (var preset:n.presets.entrySet()) if (ImGui.selectable(preset.getKey()+"##preset")) {
                var values=preset.getValue();
                edit("Apply preset",()->{ for (Node p:ports) if (values.containsKey(p.id)) applyPreset(p,values.get(p.id)); });
            }
            ImGui.endCombo();
        }
        ImGui.setNextItemWidth(ImGui.getContentRegionAvailX()*0.45f);
        ImGui.inputText("##preset-name",presetName);
        ImGui.sameLine();
        if (ImGui.button("Save preset")) {
            String name=presetName.get().strip();
            if (!name.isEmpty()) edit("Save preset",()->{
                Map<String,String> values=new LinkedHashMap<>();
                for (Node p:ports) values.put(p.id,presetValue(p));
                n.presets.put(name,values);
            });
        }
        Ui.tooltip("Save the current default values of this assembly's inputs under this name. Wired inputs are not stored.");
        if (!n.presets.isEmpty()) {
            ImGui.sameLine();
            if (ImGui.button("Delete")) { String name=presetName.get().strip(); edit("Delete preset",()->n.presets.remove(name)); }
            Ui.tooltip("Delete the preset with the name in the field.");
        }
    }
    private static String presetValue(Node port) {
        return switch (port.type()) {
            case NUMBER -> Double.toString(port.value);
            case VECTOR -> port.vector.x()+","+port.vector.y()+","+port.vector.z();
            case BLOCK_STATE -> port.block;
            default -> null;
        };
    }
    private static void applyPreset(Node port,String value) {
        try {
            switch (port.type()) {
                case NUMBER -> port.value=Double.parseDouble(value);
                case VECTOR -> { String[] xyz=value.split(","); port.vector=new Vec3d(Double.parseDouble(xyz[0]),Double.parseDouble(xyz[1]),Double.parseDouble(xyz[2])); }
                case BLOCK_STATE -> port.block=value;
                default -> {}
            }
        } catch (RuntimeException ignored) { }                              // a preset value that no longer fits is skipped
    }
    private void drawSwitch(Node n) {
        if (parameterCombo(n.op==Op.NULL?"Type":"Switch type",n.switchType.name().charAt(0)+n.switchType.name().substring(1).toLowerCase(Locale.ROOT).replace('_',' '))) {
            for (Type t:Type.values()) {
                if (!ImGui.selectable(t.name().charAt(0)+t.name().substring(1).toLowerCase(Locale.ROOT).replace('_',' '),t==n.switchType) || t==n.switchType) continue;
                edit("Switch type",()->{
                    n.switchType=t;
                    n.inputs.keySet().removeIf(k->!k.equals("index"));
                    n.refs.keySet().removeIf(k->!k.equals("index"));
                    for (Node o:graph.nodes) o.inputs.entrySet().removeIf(e->sourceId(e.getValue()).equals(n.id) && o.inputType(e.getKey())!=t);
                });
            }
            ImGui.endCombo();
        }
        Ui.tooltip("What the "+(n.op==Op.NULL?"null":"switch")+" passes through. Changing it disconnects wires of the old type.");
        if (n.op==Op.NULL) return;
        integer("Inputs",n.switchInputs,v->{
            n.switchInputs=Math.clamp(v,1,MAX_SWITCH_INPUTS);
            n.inputs.keySet().retainAll(n.sockets());
            n.refs.keySet().retainAll(NodeRefs.params(n));
        });
        if (free(n,"index")) {
            integer("Select input",(int)Math.round(n.value),v->n.value=Math.clamp(v,0,Math.max(0,n.switchInputs-1)));
            Ui.tooltip("Index of the input passed through (0 is the leftmost). Wire or reference it to switch procedurally.");
        }
    }
    private void presetDir(String label,Vec3d dir,Node n) {
        if (ImGui.smallButton(label+"##clipdir")) edit("Clip direction",()->n.otherVector=dir);
    }
    private void clipAxisCombo(String label,ClipSide current,java.util.function.Consumer<ClipSide> setter) {
        if (!parameterCombo(label,current.label)) return;
        for (ClipSide side : ClipSide.values()) {
            if (ImGui.selectable(side.label,side==current) && side!=current) edit("Clip axis",()->setter.accept(side));
        }
        ImGui.endCombo();
    }
    private <E extends Enum<E>> void mathMode(Node n,E current,E[] options,java.util.function.Consumer<E> setter) {
        if (!parameterCombo("Operation",NodeMath.label(current))) return;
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
        if (parameterCombo(label,ROTATIONS.get(current))) {
            for (int i=0;i<ROTATIONS.size();i++) {
                int rotation=i;
                if (ImGui.selectable(ROTATIONS.get(i),current==i))
                    edit("Rotate",()->setter.accept(rotation));
            }
            ImGui.endCombo();
        }
    }
    private void drawShape(Node node) {
        if (parameterCombo("Shape",node.shape.displayName)) {
            for (ShapeType type:ShapeType.values()) if (type!=ShapeType.CUSTOM && ImGui.selectable(type.displayName,type==node.shape))
                edit("Change shape",()->node.shape=type);
            ImGui.endCombo();
        }
        if (free(node,"size")) vector("Size",node.vector.toVec3i(),v->node.vector=Vec3d.of(v));
        if (node.shape.usesAxis() && free(node,"axis")
                && parameterCombo("Axis",String.valueOf("XYZ".charAt(Math.clamp(node.axis,0,2))))) {
            for (int axis=0;axis<3;axis++) {
                int selectedAxis=axis;
                if (ImGui.selectable(String.valueOf("XYZ".charAt(axis)),axis==node.axis))
                    edit("Axis",()->node.axis=selectedAxis);
            }
            ImGui.endCombo();
        }
        if (free(node,"thickness"))
            integer("Shell thickness",node.thickness,v->node.thickness=Math.clamp(v,1,ShapeSpec.MAX_SIZE));
        if (node.shape.param1Label!=null && free(node,"param1"))
            integer(node.shape.param1Label,node.param1,v->node.param1=Math.clamp(v,0,ShapeSpec.MAX_SIZE));
        if (node.shape.param2Label!=null && free(node,"param2"))
            integer(node.shape.param2Label,node.param2,v->node.param2=Math.clamp(v,0,ShapeSpec.MAX_SIZE));
        if (free(node,"block")) string("Outline block",node.block,v->node.block=v);
        if (free(node,"fill")) {
            string("Fill block",node.fill,v->node.fill=v);
            if (ImGui.isItemHovered()) ImGui.setTooltip("Clear the fill block for a hollow shape.");
        }
    }

    void number(String label,double value,java.util.function.DoubleConsumer setter) {
        float[] field={(float)value};
        boolean edited=ImGui.dragFloat(parameterField(label,0),field,0.05f,-Float.MAX_VALUE,Float.MAX_VALUE,"%.4g");
        if (ImGui.isItemActivated()) numericEdited=false;
        if (edited && Float.isFinite(field[0])) numericChange(()->setter.accept(field[0]));
        if (ImGui.isItemDeactivated()) numericEdited=false;
        if (ImGui.isItemHovered()) ImGui.setTooltip("Drag left or right. Ctrl-click to type.");
    }

    void vector3d(String label,Vec3d value,java.util.function.Consumer<Vec3d> setter) {
        ImGui.text(label.split("##",2)[0]);
        ImGui.pushID(label);
        for (int axis=0;axis<3;axis++) {
            int component=axis;
            number(String.valueOf("XYZ".charAt(axis)),value.get(axis),v->setter.accept(value.with(component,v)));
        }
        ImGui.popID();
    }

    void integer(String label,int value,java.util.function.IntConsumer setter) {
        int[] field={value};
        boolean edited=ImGui.dragInt(parameterField(label,0),field,0.2f);
        if (ImGui.isItemActivated()) numericEdited=false;
        if (edited) numericChange(()->setter.accept(field[0]));
        if (ImGui.isItemDeactivated()) numericEdited=false;
        if (ImGui.isItemHovered()) ImGui.setTooltip("Drag left or right. Ctrl-click to type.");
    }

    private void vector(String label,Vec3i value,java.util.function.Consumer<Vec3i> setter) {
        ImGui.text(label.split("##",2)[0]);
        ImGui.pushID(label);
        for (int axis=0;axis<3;axis++) {
            int component=axis;
            integer(String.valueOf("XYZ".charAt(axis)),value.get(axis),v->setter.accept(value.with(component,v)));
        }
        ImGui.popID();
    }

    /** Reports the item just drawn as a value that is dragged: one undo step however far it goes. */
    void numericItem(boolean edited,Runnable change) {
        if (ImGui.isItemActivated()) numericEdited=false;
        if (edited) numericChange(change);
        if (ImGui.isItemDeactivated()) numericEdited=false;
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
            if (painted.isEmpty()) {                                        // the whole drag becomes one undo step
                if (!block.isEmpty() && BlockParsing.error(block)!=null) throw new IllegalArgumentException("Invalid brush block");
                snapshot();
            }
            selected.edits.add(new Stroke(p,block)); dirty=true;changed=true;
            painted.add(p);painted.add(hit.block());
        });
    }
    private String winner(Vec3i block) {
        if (preview==null) return "";
        String owner=preview.winners.get(block);
        return owner==null?"":"   /   "+owner;
    }

    // ------------------------------------------------------------------ MCP server

    /** The workbench for {@link WorkbenchTools}: every call runs on the client thread, which owns the document. */
    public WorkbenchTools.Host mcpHost() { return new McpHost(); }

    private final class McpHost implements WorkbenchTools.Host {
        @Override public <T> T call(Callable<T> task) throws Exception {
            var mc=net.minecraft.client.Minecraft.getInstance();
            if (mc.isSameThread()) return task.call();
            CompletableFuture<T> result=new CompletableFuture<>();
            mc.execute(()->{
                try { result.complete(task.call()); }
                catch (Throwable t) { result.completeExceptionally(t); }
            });
            try { return result.get(30,TimeUnit.SECONDS); }
            catch (ExecutionException e) {
                if (e.getCause() instanceof Exception cause) throw cause;
                throw e;
            }
            catch (TimeoutException e) { throw new IllegalStateException("The game did not answer in 30 s (paused or loading?)"); }
        }
        private EditorSession session() {
            EditorSession s=session!=null?session:EditorSession.get();
            if (s==null) throw new IllegalStateException("The Vitruvius editor is not available");
            return s;
        }
        @Override public AssemblyGraph root() { return root; }
        @Override public AssemblyGraph level() { return graph; }
        @Override public List<String> scope() { return scope; }
        @Override public String edit(String what,Runnable change) { return apply(what,change); }
        @Override public String displayed() { return flag; }
        @Override public String selectedNode() { return selected==null?flag:selected.id; }
        @Override public CompletableFuture<byte[]> render(GraphEvaluator.Geometry g,String preset,int size) {
            return ViewportCapture.capture(g,preset,size,view);
        }
        @Override public void display(Node n) { preview(n); nodes.select(n); selected=n; }
        @Override public void enter(Node group) { WorkbenchWindow.this.enter(group); }
        @Override public boolean leave() { if (scope.isEmpty()) return false; WorkbenchWindow.this.leave(); return true; }
        @Override public boolean undo() { if (!canUndo()) return false; history(false); return true; }
        @Override public boolean redo() {
            AssemblyGraph next=history.redo(root);
            marked=false;
            if (next==null) return false;
            restore(next); changed=true; dirty=true;
            return true;
        }
        @Override public Path directory() {
            if (directory==null) {
                var s=session();
                var project=s.scene().activeProject();
                directory=project==null?s.schematicsDir():s.projectDir(project);
            }
            return directory;
        }
        @Override public String documentName() { return name.get(); }
        @Override public Path file() { return file; }
        @Override public boolean dirty() { return dirty; }
        @Override public com.google.gson.JsonObject previewState() {
            var o=new com.google.gson.JsonObject();
            o.addProperty("workbench_visible",open && dev.vitruvius.editor.EditorMode.isActive());
            if (!previewError.isEmpty()) o.addProperty("error",previewError);
            if (preview!=null) o.addProperty("blocks",preview.blocks.size());
            o.addProperty("updating",changed || pending!=null);
            return o;
        }
        @Override public Path save(String stem) throws Exception {
            return save(stem, false);
        }
        @Override public Path save(String stem, boolean overwrite) throws Exception {
            var s=session();
            if (stem==null || stem.isBlank()) {
                if (file==null) throw new IllegalArgumentException("Never saved: give a name");
                if (VgsReload.isVgs(file))
                    throw new IllegalArgumentException("Open file is a .vgs script ("+file.getFileName()+"): pass name to save as .lasm");
                String filename=file.getFileName().toString();
                if (!filename.toLowerCase(Locale.ROOT).endsWith(".lasm"))
                    throw new IllegalArgumentException("Open file is not a .lasm: pass name to save as .lasm");
                WorkbenchWindow.this.save(s,file.getParent(),filename.substring(0,filename.length()-".lasm".length()),false,overwrite);
            } else {
                Path folder=file==null?directory():file.getParent();
                String cleanStem=stem.toLowerCase(Locale.ROOT).endsWith(".lasm") && stem.length()>5
                        ? stem.substring(0,stem.length()-5) : stem;
                Path target=target(folder,cleanStem,".lasm");
                if (!overwrite && Files.exists(target))
                    throw new IllegalArgumentException("File already exists: "+target.getFileName()+"; pass overwrite=true to replace");
                WorkbenchWindow.this.save(s,folder,cleanStem,false,overwrite);
            }
            return file;
        }
        @Override public void open(Path target) throws Exception {
            String before=message; message="";
            loadFile(target);
            if (!message.isEmpty()) { String why=message; message=before; throw new IllegalArgumentException(why); }
            open=true;
        }
        @Override public void newDocument(boolean example) { newAssembly(session(),example); open=true; }
        @Override public void newDocument(String title,AssemblyGraph graph) { WorkbenchWindow.this.newDocument(session(),title,graph); open=true; }
        @Override public boolean show() {
            var mc=net.minecraft.client.Minecraft.getInstance();
            if (!dev.vitruvius.editor.EditorMode.isActive()) dev.vitruvius.editor.EditorMode.enter(mc);
            open=true;
            return dev.vitruvius.editor.EditorMode.isActive();
        }
        @Override public GraphEvaluator.Sources sources(Path dir) { return new WorkbenchFiles(dir); }
    }
}
