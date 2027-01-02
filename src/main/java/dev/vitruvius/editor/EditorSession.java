package dev.vitruvius.editor;

import dev.vitruvius.editor.cam.EditorCamera;
import dev.vitruvius.editor.core.AssemblyBounds;
import dev.vitruvius.editor.core.AssemblyNode;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.Mirror;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.ObjectNode;
import dev.vitruvius.editor.core.Overlaps;
import dev.vitruvius.editor.core.ProjectNode;
import dev.vitruvius.editor.core.Scene;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.gizmo.Pivots;
import dev.vitruvius.editor.io.ProjectLayout;
import dev.vitruvius.editor.io.ZipExport;
import dev.vitruvius.editor.mc.DerivedFiles;
import dev.vitruvius.editor.mc.ExternalChange;
import dev.vitruvius.editor.mc.LasmCache;
import dev.vitruvius.editor.mc.LinkPaths;
import dev.vitruvius.editor.ops.Move;
import dev.vitruvius.editor.world.Gizmo;
import dev.vitruvius.editor.mc.ProjectManager;
import dev.vitruvius.editor.mc.Reconciler;
import dev.vitruvius.editor.mc.SchematicInfo;
import dev.vitruvius.editor.ops.ChangeSink;
import dev.vitruvius.editor.ops.EditContext;
import dev.vitruvius.editor.ops.ExternalChangeCommand;
import dev.vitruvius.editor.ops.NioFileSystemPort;
import dev.vitruvius.editor.ops.UndoStack;
import dev.vitruvius.editor.pick.WorldBoxes;
import dev.vitruvius.editor.ui.EditorActions;
import dev.vitruvius.editor.ui.SelectionModel;
import dev.vitruvius.editor.ui.ToastQueue;
import dev.vitruvius.editor.ui.TreeModel;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.AABB;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;

/**
 * The glue of the editor UI (WP 1.4/1.5): one object per game that owns the undo stack, the edit context, the
 * selection, the active tool and the toasts, and connects them to the reconciler and the project manager.
 *
 * <ul>
 *   <li>The {@link EditContext} is rooted at Litematica's schematics folder; its change sink only flags that the
 *       projects need saving (the reconciler already looks at the model every tick).</li>
 *   <li>Drift the reconciler finds (a placement moved outside the editor) is recorded on the undo stack as an
 *       {@link ExternalChangeCommand}.</li>
 *   <li>When the world changes the project manager builds a new {@link Scene}; the session then starts a fresh
 *       context, undo stack and selection.</li>
 * </ul>
 * Render/client thread only. Needs Litematica; use {@link #get()}, which is null without it.
 */
public final class EditorSession {
    private static final Logger LOG = LoggerFactory.getLogger("vitruvius-editor");

    public enum Tool { SELECT, MOVE, ROTATE }

    private static EditorSession instance;
    public static boolean selectedOwner(UUID id) {
        return instance != null && instance.selection.isSelected(id);
    }
    private static boolean failed;

    /** The session, or null if it failed to start. */
    public static EditorSession get() {
        if (instance == null && !failed) {
            try {
                instance = new EditorSession();
            } catch (Throwable t) {
                failed = true;
                LOG.warn("[vitruvius] editor session failed to start", t);
            }
        }
        return instance;
    }

    /** Called every client tick (after the reconciler): keeps the session in step with the world and saves. */
    public static void tick(Minecraft mc) {
        EditorSession s = get();
        if (s != null) s.tickInternal(mc);
    }

    // ------------------------------------------------------------------------------------------ state

    private final ProjectManager pm = Reconciler.projects();
    private Scene scene;
    private EditContext ctx;
    private UndoStack undo;
    private NioFileSystemPort port;
    private Path schematicsDir;

    private final java.util.Map<UUID, ProjectSelection> projectSelections = new java.util.HashMap<>();
    public final dev.vitruvius.editor.view.Workspaces workspaces = new dev.vitruvius.editor.view.Workspaces();
    private record ProjectSelection(List<UUID> ids, UUID active) {}
    private UUID viewportOwnerScope;
    private Set<UUID> viewportOwners = Set.of();

    /** Change the viewport editing scope independently from the camera. */
    public void showProject(ProjectNode project, boolean recoverView) {
        UUID next = project == null ? null : project.id();
        UUID previous = tree.scope();
        if (!java.util.Objects.equals(previous, next)) {
            var destination = scene().activeProject();
            if (destination != null && next != null) workspaces.leaveProject(destination.id());
            if (previous != null) {
                rememberProjectSelection(previous);
            } else {
                for (ProjectNode open : scene().projects()) {
                    if (selection.ids().stream().anyMatch(id -> belongsTo(id, open.id()))) {
                        rememberProjectSelection(open.id());
                    }
                }
            }
            tree.setScope(next);
            updateProjectEmphasis();
            if (next != null) {
                pm.setActive(next);
                ProjectSelection remembered = projectSelections.computeIfAbsent(next, this::loadProjectSelection);
                if (remembered == null) selection.clear();
                else {
                    selection.setAll(remembered.ids().stream().filter(id -> belongsTo(id, next)).toList());
                    selection.makeActive(remembered.active());
                }
            }
            gizmo.cancel();
            dev.vitruvius.editor.mc.Picking.clearHover();
        }
        if (project != null && scene().activeProject() != project) pm.setActive(project.id());
        if (recoverView && project != null) workspaces.restoreProjectView(this, project);
    }

    private void rememberProjectSelection(UUID project) {
        List<UUID> ids = selection.ids().stream().filter(id -> belongsTo(id, project)).toList();
        UUID active = ids.contains(selection.active()) ? selection.active() : ids.isEmpty() ? null : ids.getLast();
        projectSelections.put(project, new ProjectSelection(ids, active));
        String serialized = ids.stream().map(UUID::toString).collect(java.util.stream.Collectors.joining(","));
        setUiSetting("project.selection." + project, (active == null ? "" : active.toString()) + ";" + serialized);
    }

    private ProjectSelection loadProjectSelection(UUID project) {
        String saved = uiSetting("project.selection." + project, ";");
        String[] parts = saved.split(";", -1);
        if (parts.length != 2 || parts[0].isBlank()) return new ProjectSelection(List.of(), null);
        try {
            return new ProjectSelection(java.util.Arrays.stream(parts[1].split(",")).map(UUID::fromString).toList(),
                    UUID.fromString(parts[0]));
        } catch (IllegalArgumentException ignored) {
            return new ProjectSelection(List.of(), null);
        }
    }

    public void rememberActiveProjectSelection() {
        var active = scene().activeProject();
        if (active == null) return;
        if (active.id().equals(tree.scope()) || selection.ids().stream().anyMatch(id -> belongsTo(id, active.id()))) {
            rememberProjectSelection(active.id());
        }
    }

    private boolean belongsTo(UUID id, UUID project) {
        Node node = scene().byId(id);
        ProjectNode owner = node == null ? null : scene().projectOf(node);
        return owner != null && owner.id().equals(project);
    }

    public void updateProjectEmphasis() {
        UUID scope = tree.scope();
        Node project = scope == null ? null : scene().byId(scope);
        Set<UUID> foreground = project == null || !EditorMode.isActive() ? null : project.subtree().stream()
                .map(Node::id)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        viewportOwnerScope = foreground == null ? null : scope;
        viewportOwners = foreground == null ? Set.of() : foreground;
        dev.vitruvius.scene.LiveScene.shared().emphasizeOwners(foreground);
    }

    public boolean inViewportScope(UUID id) {
        UUID scope = tree.scope();
        if (scope == null) return true;
        return scope.equals(viewportOwnerScope) ? viewportOwners.contains(id) : belongsTo(id, scope);
    }

    public final SelectionModel selection = new SelectionModel();
    public final TreeModel tree = new TreeModel();
    public final ToastQueue toasts = new ToastQueue();
    public final EditorActions actions;
    private Tool tool = Tool.SELECT;

    public boolean windowsHidden;
    public boolean showScene = true, showProperties = true, showTopView = true, showShape, showChat, showAssets;
    public final dev.vitruvius.editor.workbench.WorkbenchWindow workbench = new dev.vitruvius.editor.workbench.WorkbenchWindow();
    /** Snapping toolbar toggle (Ctrl inverts it while dragging). Saved in the UI config. */
    public boolean snap;
    /** Local view is on (see {@link #toggleLocalView()}); runtime only. */
    public boolean localView;
    /** Pivot mode of the toolbar dropdown. Saved in the UI config. */
    public Pivots.Mode pivotMode = Pivots.Mode.AUTO;
    /** The move gizmo, ring, typed transforms and box select. */
    public final Gizmo gizmo = new Gizmo(this);
    /** Edit mode for the boxes of objects of other mods (E). */
    public final dev.vitruvius.editor.world.BoxEdit boxEdit = new dev.vitruvius.editor.world.BoxEdit(this);
    private Set<UUID> localOwners;

    /** UI requests the windows pick up on their next frame. */
    public UUID renameRequest, scrollToRow, addSchematicParent, addAssemblyParent, linkProjectParent;
    public boolean focusFilter, addMenuRequest, newProjectRequest, openProjectRequest, searchOpen;
    /** Ctrl+Space: the id of the one window shown on its own (null: all). */
    public String soloWindow;
    /** The 3D cursor (Shift+right click, Shift+S), or null before it is first set. Not saved. */
    public Vec3i cursor3d;
    /** New objects, empties and instances go to the 3D cursor (when it is set) instead of the looked-at block. */
    public boolean placeAtCursor = true;
    public boolean popupOpen;

    private boolean dirtyFlag;
    private int dirtyTicks;
    private boolean driftRegistered;

    private WorldBoxes boxes;
    private long boxesAt;
    private Set<UUID> issues = Set.of();
    private final Map<java.nio.file.Path, Long> unreadable = new HashMap<>();
    private Map<UUID, List<Overlaps.Overlap>> overlapsByNode = Map.of();
    private List<Overlaps.Overlap> overlapList = List.of();

    private final Properties config = new Properties();
    private final Path configFile = dev.vitruvius.VitruviusPaths.configDir().resolve("editor-ui.properties");

    private EditorSession() {
        actions = new EditorActions(this::undoStack, selection, new HostImpl());
        loadConfig();
        dev.liskov.ui.theme.MubTheme.Preset savedTheme = dev.liskov.ui.theme.MubTheme.Preset.fromId(config.getProperty("theme", dev.liskov.ui.theme.MubTheme.Preset.SYNTH_TERMINAL.id));
        dev.liskov.ui.host.LiskovUiHost.setThemePreset(savedTheme);
        dev.vitruvius.editor.view.Ui.syncTheme();
        snap = flag("snap", false);
        dev.vitruvius.editor.mc.ManagedPlacements.setHideBoxes(flag("hideLitematicaBoxes", true));
        dev.vitruvius.render.VitruviusWorldRenderer.setGhostAlpha(flag("solidPreview", false) ? 1f : GHOST_ALPHA);
        try {
            pivotMode = Pivots.Mode.valueOf(config.getProperty("pivot", Pivots.Mode.AUTO.name()));
        } catch (IllegalArgumentException e) {
            pivotMode = Pivots.Mode.AUTO;
        }
        sync();
    }

    /** Whether Litematica draws its placement boxes for Vitruvius objects too (off by default: they are slow in numbers). */
    public void setHideLitematicaBoxes(boolean hide) {
        dev.vitruvius.editor.mc.ManagedPlacements.setHideBoxes(hide);
        setFlag("hideLitematicaBoxes", hide);
    }

    private static final float GHOST_ALPHA = 0.70f;

    /** Whether projects render solid in the world, or see-through with a blue tint (the default). */
    public boolean solidPreview() {
        return !dev.vitruvius.render.VitruviusWorldRenderer.usesGhostTint(dev.vitruvius.render.VitruviusWorldRenderer.ghostAlpha());
    }

    /** Switches between solid and see-through rendering of projects and saves the choice. */
    public void setSolidPreview(boolean solid) {
        dev.vitruvius.render.VitruviusWorldRenderer.setGhostAlpha(solid ? 1f : GHOST_ALPHA);
        setFlag("solidPreview", solid);
    }

    /** Saves the snap toggle and the pivot mode (call after the toolbar changed one). */
    public void saveToolbarState() {
        config.setProperty("pivot", pivotMode.name());
        setFlag("snap", snap);
    }

    /** Switches the active terminal theme preset and saves it in editor-ui.properties. */
    public void setThemePreset(dev.liskov.ui.theme.MubTheme.Preset preset) {
        if (preset == null) return;
        dev.liskov.ui.host.LiskovUiHost.setThemePreset(preset);
        dev.vitruvius.editor.view.Ui.syncTheme();
        config.setProperty("theme", preset.id);
        saveConfig();
    }

    // ------------------------------------------------------------------------------------------ pivot, lock, local view

    /** The pivot block of a selection under the current pivot mode, or null when none of it has a visible box. */
    public Vec3i pivotOf(List<UUID> ids) {
        WorldBoxes wb = boxes();
        Scene sc = scene();
        List<UUID> editable = dev.vitruvius.editor.ops.Locks.editableTransforms(sc, ids);
        List<UUID> use = editable.isEmpty() ? ids : editable;
        List<Box> boxes = new ArrayList<>();
        for (UUID id : use) {
            Box b = wb.unionOf(sc, List.of(id));
            if (b != null) boxes.add(b);
        }
        if (boxes.isEmpty()) return null;
        UUID a = selection.active();
        Box active = a == null || !use.contains(a) ? null : wb.unionOf(sc, List.of(a));
        if (pivotMode == Pivots.Mode.CURSOR && cursor3d != null) return cursor3d;
        return Pivots.compute(pivotMode == Pivots.Mode.CURSOR ? Pivots.Mode.AUTO : pivotMode, boxes, active);
    }

    /** True when the selection cannot be moved (it is, or holds, a part of a linked assembly): the gizmo shows disabled. */
    public boolean selectionLocked() {
        return selectionLockReason() != null;
    }

    /** Why the selection cannot be moved (the command's own refusal), or null when it can. */
    public String selectionLockReason() {
        List<UUID> ids = selection.ids();
        if (ids.isEmpty()) return null;
        return new Move(ids, new Vec3i(1, 1, 1)).check(context()).map(r -> r.reason()).orElse(null);   // refused only when no axis can move
    }

    /**
     * Local view (/): only the owners of the selected objects stay placed. Lightest way that works: the Reconciler
     * gets a runtime filter ({@code ReconcileCore.setLocalView}), so nothing is saved and nothing in Litematica's own
     * toggles changes; the other placements are removed and come back when it is switched off. The boxes follow, so
     * picking and the gizmo only see what is visible.
     */
    public void toggleLocalView() {
        if (localOwners != null) {
            setLocalOwners(null);
            return;
        }
        Set<UUID> owners = new HashSet<>();
        Scene sc = scene();
        for (UUID id : selection.ids()) {
            Node n = sc.byId(id);
            if (n == null) continue;
            for (Node x : n.subtree()) if (x instanceof ObjectNode) owners.add(sc.ownerOf(x).id());
            if (n instanceof dev.vitruvius.editor.core.AssemblyNode) owners.add(sc.ownerOf(n).id());
        }
        if (owners.isEmpty()) {
            toast(ToastQueue.Level.INFO, "Select an object first, then / isolates it");
            return;
        }
        setLocalOwners(owners);
    }

    private void setLocalOwners(Set<UUID> owners) {
        localOwners = owners;
        localView = owners != null;
        Reconciler.setLocalView(owners);
        invalidateBoxes();
    }

    private boolean visibleInLocalView(ObjectNode o) {
        if (localOwners == null) return true;
        Scene sc = scene();
        return sc.projectOf(o) == null || localOwners.contains(sc.ownerOf(o).id());   // Loose objects are not filtered
    }

    // ------------------------------------------------------------------------------------------ accessors

    public ProjectManager projects() {
        return pm;
    }

    public Scene scene() {
        sync();
        return scene;
    }

    public UndoStack undoStack() {
        sync();
        return undo;
    }

    private long sceneRevision;
    public long sceneRevision() { return sceneRevision; }

    /** Saves changed projects a second from now (for changes made outside commands, like the planning ticks). */
    public void requestSave() {
        sceneRevision++;
        dirtyFlag = true;
        dirtyTicks = 0;
    }

    /** The project manager, for {@link EditorSelfTest}. */
    ProjectManager projectsForTest() {
        return pm;
    }

    public EditContext context() {
        sync();
        return ctx;
    }

    public Path schematicsDir() {
        return schematicsDir;
    }

    public Tool tool() {
        return tool;
    }

    public void setTool(Tool t) {
        tool = t;
    }

    public ToastQueue.Toast toast(ToastQueue.Level level, String text) {
        return toasts.add(level, text);
    }

    /**
     * A project was read again from disk (a version restored in Liskov's explorer): its old nodes are gone, so the
     * undo history (which points at them), the selection and the cached sizes start over. Client thread.
     */
    public static void projectReplaced(ProjectNode fresh) {
        EditorSession s = instance;
        if (s == null) return;
        if (s.ctx != null) s.undo = new UndoStack(s.ctx);
        s.selection.clear();
        s.boxes = null;
        s.lasms.clear();
        s.toast(ToastQueue.Level.INFO, "Loaded the restored version of \"" + fresh.name() + "\" (undo history cleared)");
    }

    /** Makes the context follow the project manager's scene (it is replaced when a world is entered). */
    private void sync() {
        Scene now = pm.scene();
        if (now == scene) return;
        if (schematicsDir == null) schematicsDir = dev.vitruvius.VitruviusPaths.schematicsDir();
        scene = now;
        projectSelections.clear();
        tree.setScope(null);
        gizmo.cancel();
        if (localOwners != null) setLocalOwners(null);          // a new world: the filter's ids do not exist there
        port = new NioFileSystemPort(schematicsDir, () -> {
            List<Path> roots = new ArrayList<>();
            if (scene != null) {
                for (ProjectNode p : scene.projects()) {
                    if (p.path() != null && !p.path().isEmpty()) roots.add(projectDir(p));
                }
            }
            return roots;
        });
        ctx = new EditContext(scene, port, new ChangeSink() {
            @Override
            public void markDirty(UUID projectId) {
                sceneRevision++;
                dirtyFlag = true;
                dirtyTicks = 0;
                boxesAt = 0;
            }

            @Override
            public void affected(java.util.Collection<UUID> nodeIds) {
                sceneRevision++;
                boxesAt = 0;
            }
        }).setPortRoot(schematicsDir).setLooseDir("").setLinks(LinkPaths::linksOf);
        undo = new UndoStack(ctx);
        selection.clear();
        boxes = null;
    }

    /** Whether a gizmo gesture, preview or undo transaction is currently in progress. */
    public boolean editing() {
        return gizmo.modal() || gizmo.preview() != null || (undo != null && undo.inTransaction());
    }

    private void tickInternal(Minecraft mc) {
        sync();
        if (!driftRegistered) {
            driftRegistered = true;
            Reconciler.setDriftListener(this::onDrift);
            DerivedFiles.shared().setBusy(this::editing);
        }
        if (dirtyFlag && ++dirtyTicks >= 20) {
            dirtyFlag = false;
            try {
                pm.saveChanged();
            } catch (RuntimeException e) {
                LOG.warn("[vitruvius] saving failed", e);
            }
        }
        selection.prune(id -> scene.byId(id) != null);
    }

    private void onDrift(ExternalChange change) {
        ObjectNode n = change.node();
        undo.record(ExternalChangeCommand.transform(n.id(), n.name(), change.before(), change.after()));
        boxesAt = 0;
    }

    // ------------------------------------------------------------------------------------------ assemblies, links, files

    private final LasmCache lasms = LasmCache.shared();
    /** The exports (zip, bake, .litematic). */
    public final EditorExports exports = new EditorExports(this);

    /** The folder of a project as an absolute path. */
    public Path projectDir(ProjectNode p) {
        Path d = Path.of(p.path());
        return (d.isAbsolute() ? d : schematicsDir.resolve(d)).toAbsolutePath().normalize();
    }

    /** The file of an object whose files are relative to {@code base}; null base means the object is in the model. */
    public Path fileOf(ObjectNode o, Path base) {
        if (base == null) return fileOf(o);
        if (o.file().isEmpty()) return null;
        try {
            return ProjectLayout.resolveInside(base, o.file());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** The file a linked assembly points to (the link is relative to {@code base}, null for an assembly in the model), or null. */
    public Path linkTarget(AssemblyNode a, Path base) {
        if (!a.isLinked()) return null;
        Path from = base;
        if (from == null) {
            ProjectNode p = scene().projectOf(a);
            if (p == null) return null;
            from = projectDir(p);
        }
        return LinkPaths.target(from, ((AssemblyNode.Link) a.source()).path());
    }

    /** The parts of a linked assembly (read from its file, cached by modification time) with the base their files use; null when unreadable. */
    public AssemblyBounds.Linked linkedParts(AssemblyNode a, Path base) {
        Path target = linkTarget(a, base);
        if (target == null) return null;
        Path from = base != null ? base : projectDir(scene().projectOf(a));
        List<Node> parts = lasms.parts(target, LinkPaths.baseOf(from, target), a);
        return parts == null ? null : new AssemblyBounds.Linked(parts, LinkPaths.baseOf(from, target));
    }

    private final AssemblyBounds.Env boundsEnv = new AssemblyBounds.Env() {
        @Override public AssemblyBounds.Linked components(ObjectNode o,Path base){
            if(!o.autoGroupByMaterial() && !o.extra().has("componentRules")) return null;
            var file=fileOf(o,base);
            var parts=dev.vitruvius.editor.mc.MaterialParts.parts(o,file);
            return parts.isEmpty()?null:new AssemblyBounds.Linked(new java.util.ArrayList<>(parts),file.getParent());
        }
        @Override
        public Vec3i size(ObjectNode o, Path base) {
            Vec3i embedded = o.embeddedSize();
            if (embedded != null) return embedded;
            Path f = fileOf(o, base);
            return f == null ? null : sizeOfFile(f);
        }

        @Override
        public AssemblyBounds.Linked linked(AssemblyNode a, Path base) {
            return linkedParts(a, base);
        }
    };

    /** Sizes and linked parts for {@link AssemblyBounds}, with the rules of the editor. */
    public AssemblyBounds.Env boundsEnv() {
        return boundsEnv;
    }

    /** Already-cached evaluation metadata for a linked assembly (never triggers evaluation). */
    public LasmCache.Metadata linkedMetadata(AssemblyNode a) {
        if (a == null || !a.isLinked()) return null;
        Path target = linkTarget(a, null);
        return target == null ? null : lasms.metadata(target, a);
    }

    /** The size an array of this assembly works on (its parts union, without its own array), or null when nothing has a size. */
    public Vec3i assemblySize(AssemblyNode a) {
        return AssemblyBounds.frame(a, null, boundsEnv).size();
    }

    /** Reload from source: every linked file is read again. */
    public void reloadLinks() {
        lasms.clear();
        Reconciler.reloadLinks();
        invalidateBoxes();
    }

    /** Links a {@code .lasm} (an absolute path) into a parent as a linked assembly; shows a refusal as a toast. */
    /** Says so and returns true when the assembly's own validation forbids placing it. */
    private boolean refused(Path target, Path projectDir, String name) {
        if (lasms.parts(target, LinkPaths.baseOf(projectDir, target)) != null) return false;
        String why = lasms.problem(target, null);
        if (why == null || !why.contains("blocking problem")) return false;       // an unreadable file is reported by the link itself
        toast(ToastQueue.Level.ERROR, name + " was not placed. " + why);
        return true;
    }
    /** Structured failure/stale-preview info for a linked assembly, or null. */
    public LasmCache.ProblemInfo linkProblemInfo(AssemblyNode a) {
        Path target = linkTarget(a, null);
        return target == null ? null : lasms.problemInfo(target, a);
    }

    /** Why exporting or copying this linked assembly must be refused (invalid, stale, or draft), or null. */
    public String linkExportBlockReason(AssemblyNode a) {
        if (a == null || !a.isLinked()) return null;
        Path target = linkTarget(a, null);
        return target == null ? "Assembly link is missing" : lasms.exportBlockReason(target, a);
    }

    /** Why a linked assembly shows nothing (or a stale preview), or null. */
    public String linkProblem(AssemblyNode a) {
        Path target = linkTarget(a, null);
        return target == null ? null : lasms.problem(target, a);
    }

    public boolean linkAssembly(UUID parentId, Path lasm) {
        Node parent = scene().byId(parentId);
        ProjectNode proj = parent == null ? null : scene().projectOf(parent);
        if (proj == null) {
            toast(ToastQueue.Level.WARN, "Links go into a project: make one active first");
            return false;
        }
        Path target = lasm.toAbsolutePath().normalize();
        String name = target.getFileName().toString();
        if (name.toLowerCase().endsWith(ProjectLayout.ASSEMBLY_EXT)) name = name.substring(0, name.length() - ProjectLayout.ASSEMBLY_EXT.length());
        if (refused(target, projectDir(proj), name)) return false;
        String link = LinkPaths.relativeLink(projectDir(proj), target);
        var cmd = new dev.vitruvius.editor.ops.LinkAssembly(parentId, -1, name, link, LinkPaths.identity(target), placeBlock());
        return runLink(cmd, cmd.assemblyId(), name);
    }

    public Path assetToPlace;
    public String libraryAssetToPlace;
    public boolean needProjectForAssetPopup;
    private Transform libraryPlacement = Transform.IDENTITY;

    /** Resets the shared placement/drag rotation and mirror to identity. */
    public void resetPlacementTransform() {
        libraryPlacement = Transform.IDENTITY;
    }

    /** Current placement transform (rotation + mirror) anchored at {@code at}. */
    public Transform activePlacementTransform(Vec3i at) {
        return libraryPlacement.withPos(at == null ? Vec3i.ZERO : at).canonical();
    }

    /** Current placement rotation/mirror with zero position. */
    public Transform activePlacementOrientation() {
        return libraryPlacement;
    }

    /** File currently being placed or dragged (HDA or schematic), or {@code null}. */
    public Path activeGhostFile() {
        Path hdaDrag = dev.vitruvius.editor.workbench.AssetLibraryPanel.draggingFile();
        if (hdaDrag != null) return hdaDrag;
        Path assetDrag = dev.vitruvius.editor.assets.AssetBrowserWindow.draggingFile(this);
        if (assetDrag != null) return assetDrag;
        if (libraryAssetToPlace != null) return schematicsDir().resolve(libraryAssetToPlace);
        return assetToPlace;
    }

    /** True when any placement click-mode or tile drag is currently active. */
    public boolean hasActivePlacement() {
        return libraryAssetToPlace != null
                || assetToPlace != null
                || dev.vitruvius.editor.workbench.AssetLibraryPanel.isDragging()
                || dev.vitruvius.editor.assets.AssetBrowserWindow.isDragging();
    }

    public void beginLibraryPlacement(String path) {
        assetToPlace = null;
        libraryAssetToPlace = path;
        libraryPlacement = Transform.IDENTITY;
        dev.vitruvius.render.GhostPreviewCache.shared().getOrRequest(schematicsDir().resolve(path));
        workspaces.request(dev.vitruvius.editor.view.Workspaces.Kind.LAYOUT);
    }

    public boolean libraryPlacementKey(int key) {
        if (!hasActivePlacement()) return false;
        switch (key) {
            case org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE -> {
                libraryAssetToPlace = null;
                assetToPlace = null;
                needProjectForAssetPopup = false;
                dev.vitruvius.editor.workbench.AssetLibraryPanel.cancelDrag();
                dev.vitruvius.editor.assets.AssetBrowserWindow.cancelDrag();
                libraryPlacement = Transform.IDENTITY;
            }
            case org.lwjgl.glfw.GLFW.GLFW_KEY_R -> {
                libraryPlacement = new Transform(Vec3i.ZERO, libraryPlacement.rot().rotate(1),
                        libraryPlacement.mirror());
            }
            case org.lwjgl.glfw.GLFW.GLFW_KEY_M -> libraryPlacement = new Transform(Vec3i.ZERO, libraryPlacement.rot(),
                    libraryPlacement.mirror() == Mirror.NONE ? Mirror.FRONT_BACK : Mirror.NONE);
            default -> { return false; }
        }
        return true;
    }

    private Transform libraryPlacementAtCursor() {
        return libraryPlacement.withPos(surfaceBlockAtCursor());
    }

    public Box libraryPlacementPreview() {
        Path file = libraryAssetToPlace != null ? schematicsDir().resolve(libraryAssetToPlace) : assetToPlace;
        if (file == null) return null;
        Vec3i size = dev.vitruvius.render.GhostPreviewCache.shared().knownSize(file);
        if (size == null && libraryAssetToPlace != null) size = sizeOfFile(file);
        if (size == null) size = new Vec3i(1, 1, 1);
        return new Box(Vec3i.ZERO, size).transformed(libraryPlacementAtCursor());
    }

    public void confirmLibraryPlacement() {
        if (libraryAssetToPlace != null) confirmLibraryPlacement(surfaceBlockAtCursor());
    }

    void confirmLibraryPlacement(Vec3i position) {
        String path = libraryAssetToPlace;
        if (path == null) return;
        libraryAssetToPlace = null;
        dev.vitruvius.editor.assets.AssetPlacer.place(this, path, libraryPlacement.withPos(position));
    }
    public UUID assetPointOwner;
    public String assetPointControl;
    public java.util.function.Consumer<String> blockSampleCallback;
    public String blockSampleLabel;
    public final dev.vitruvius.editor.world.WorldCurveEditor curveEdit = new dev.vitruvius.editor.world.WorldCurveEditor();
    public final dev.vitruvius.editor.world.WorldHandleEditor handleEdit = new dev.vitruvius.editor.world.WorldHandleEditor();
    public final dev.vitruvius.editor.world.WorldRoutePaintEditor routePaint = new dev.vitruvius.editor.world.WorldRoutePaintEditor();

    public record WorldBlockHit(Vec3i pos, Vec3i normal, String blockState, boolean fromSchematic) {}

    public void startBlockSample(String label, java.util.function.Consumer<String> callback) {
        blockSampleLabel = label;
        blockSampleCallback = callback;
        toast(ToastQueue.Level.INFO, "Click any block in the world or schematic to pick it (RMB/Esc cancels)");
    }

    public void cancelBlockSample() {
        blockSampleCallback = null;
        blockSampleLabel = null;
    }

    public boolean sampleBlockAtCursor() {
        var cb = blockSampleCallback;
        if (cb == null) return false;
        WorldBlockHit hit = raycastBlockAtCursor(true);
        cancelBlockSample();
        if (hit != null && hit.blockState() != null && !hit.blockState().isBlank()) {
            cb.accept(hit.blockState());
            toast(ToastQueue.Level.INFO, "Picked " + hit.blockState());
        } else {
            toast(ToastQueue.Level.WARN, "No block under cursor");
        }
        return true;
    }

    public boolean placeAsset(Path definition, Vec3i position) {
        return placeAsset(definition, position, activePlacementTransform(position));
    }

    public boolean placeAsset(Path definition, Vec3i position, Transform transform) {
        ProjectNode project = scene().activeProject();
        if (project == null) {
            toast(ToastQueue.Level.WARN, "Create or open a project to place an asset");
            return false;
        }
        try {
            var asset = dev.vitruvius.editor.io.AssemblyIo.read(definition);
            Path base = projectDir(project);
            Path pinned = dev.vitruvius.editor.workbench.ProceduralAssets.version(asset) == null
                    ? definition : dev.vitruvius.editor.workbench.ProceduralAssets.pin(definition, base);
            if (refused(pinned, base, asset.name)) return false;
            Transform placement = (transform == null ? Transform.IDENTITY.withPos(position) : transform.withPos(position)).canonical();
            var cmd = dev.vitruvius.editor.assets.AssetPlacer.link(project.id(),asset.name,base,pinned,placement);
            boolean placed = runLink(cmd, cmd.assemblyId(), asset.name);
            if (placed) showProperties = true;
            return placed;
        } catch (java.io.IOException | RuntimeException e) {
            toast(ToastQueue.Level.ERROR, "Cannot place asset: " + e.getMessage());
            return false;
        }
    }

    /** Creates a new project and immediately places the pending {@link #assetToPlace} into it. */
    public boolean createProjectAndPlaceAsset(String projectName) {
        Path definition = assetToPlace;
        needProjectForAssetPopup = false;
        String name = projectName == null || projectName.isBlank() ? "New project" : projectName.strip();
        ProjectNode project = pm.newProject(name);
        if (project == null) {
            toast(ToastQueue.Level.ERROR, "Could not create project \"" + name + "\"");
            return false;
        }
        showProject(project, false);
        if (definition == null) return true;
        Vec3i pos = surfaceBlockAtCursor();
        boolean placed = placeAsset(definition, pos, activePlacementTransform(pos));
        if (placed) {
            assetToPlace = null;
            libraryPlacement = Transform.IDENTITY;
        }
        return placed;
    }

    /**
     * Migrates instance overrides from {@code previous} asset definition to {@code definition}.
     * Prefers exact {@code (id, op)} match, and falls back to a unique exposed {@code (name, op)} match
     * when a recompiled asset regenerates input node UUIDs. Always preserves {@link dev.vitruvius.editor.workbench.RouteModel#OVERRIDE_KEY}.
     */
    public static java.util.Map<String, com.google.gson.JsonElement> migrateOverrides(
            dev.vitruvius.editor.io.AssemblyIo.Lasm previous,
            dev.vitruvius.editor.io.AssemblyIo.Lasm definition,
            java.util.Map<String, com.google.gson.JsonElement> existing) {
        var controls = new java.util.LinkedHashMap<String, com.google.gson.JsonElement>();
        if (existing != null && definition != null && definition.graph != null) {
            for (var input : definition.graph.nodes) {
                if (!dev.vitruvius.editor.workbench.ProceduralAssets.exposed(definition, input.id)) continue;
                var value = existing.get(input.id);
                if (value != null && previous != null && previous.graph != null
                        && previous.graph.nodes.stream().anyMatch(old -> old.id.equals(input.id) && old.op == input.op)) {
                    controls.put(input.id, value.deepCopy());
                    continue;
                }
                if (previous != null && previous.graph != null && input.name != null && !input.name.isBlank()) {
                    var matches = previous.graph.nodes.stream()
                            .filter(old -> dev.vitruvius.editor.workbench.ProceduralAssets.exposed(previous, old.id)
                                    && old.op == input.op
                                    && java.util.Objects.equals(old.name, input.name))
                            .toList();
                    if (matches.size() == 1) {
                        var migrated = existing.get(matches.getFirst().id);
                        if (migrated != null) controls.put(input.id, migrated.deepCopy());
                    }
                }
            }
        }
        // Route paint is instance data, stored outside the graph's input sockets.
        var paintKey = dev.vitruvius.editor.workbench.RouteModel.OVERRIDE_KEY;
        var paint = existing == null ? null : existing.get(paintKey);
        if (paint != null) controls.put(paintKey, paint.deepCopy());
        return controls;
    }

    public void updateAsset(AssemblyNode assembly, Path next) {
        try {
            var definition = dev.vitruvius.editor.io.AssemblyIo.read(next);
            var previous = dev.vitruvius.editor.io.AssemblyIo.read(linkTarget(assembly, null));
            Path base = projectDir(scene().projectOf(assembly));
            Path pinned = dev.vitruvius.editor.workbench.ProceduralAssets.pin(next, base);
            var controls = migrateOverrides(previous, definition, assembly.paramOverrides());
            actions.execute(new dev.vitruvius.editor.ops.EditAssemblyAsset(assembly,
                    new AssemblyNode.Link(LinkPaths.relativeLink(base, pinned)), controls));
        } catch (java.io.IOException | RuntimeException e) {
            toast(ToastQueue.Level.ERROR, "Cannot update asset: " + e.getMessage());
        }
    }

    public void setAssetControl(AssemblyNode assembly, String key, com.google.gson.JsonElement value) {
        LasmCache.shared().noteEditTimestamp(assembly.id(), System.nanoTime());
        var controls = new java.util.LinkedHashMap<>(assembly.paramOverrides());
        if (value == null) controls.remove(key);
        else controls.put(key, value);
        actions.execute(new dev.vitruvius.editor.ops.EditAssemblyAsset(assembly, (AssemblyNode.Link) assembly.source(), controls));
    }

    public void pickAssetPoint() {
        if (scene().byId(assetPointOwner) instanceof AssemblyNode assembly && assembly.isLinked()) {
            Vec3i local = dev.vitruvius.editor.mc.TransformMath.inverse(scene().worldTransform(assembly)).apply(surfaceBlockAtCursor());
            var value = new com.google.gson.JsonArray();
            value.add(local.x());
            value.add(local.y());
            value.add(local.z());
            setAssetControl(assembly, assetPointControl, value);
        }
        assetPointOwner = null;
        assetPointControl = null;
    }

    /** Links another project (its folder) into a parent as a linked assembly. */
    public boolean linkProject(UUID parentId, ProjectNode other) {
        Node parent = scene().byId(parentId);
        ProjectNode proj = parent == null ? null : scene().projectOf(parent);
        if (proj == null) {
            toast(ToastQueue.Level.WARN, "Links go into a project: make one active first");
            return false;
        }
        Path file = ProjectLayout.projectFile(projectDir(other));
        String link = LinkPaths.relativeLink(projectDir(proj), file);
        var cmd = new dev.vitruvius.editor.ops.LinkProject(parentId, -1, other, link, placeBlock());
        return runLink(cmd, cmd.assemblyId(), other.name());
    }

    private boolean runLink(dev.vitruvius.editor.ops.Command cmd, UUID id, String name) {
        if (!actions.execute(cmd)) return false;
        selection.set(id);
        Node n = scene().byId(id);
        if (n != null) tree.reveal(n);
        scrollToRow = id;
        toast(ToastQueue.Level.INFO, "Linked \"" + name + "\" at the camera target");
        return true;
    }

    /**
     * World block where newly added schematics/assemblies spawn: raycasts from the editor camera to the surface it
     * looks at (up to 256 blocks), falling back to a point in front of the camera clamped inside the world's build
     * height so objects never spawn underground or under the world.
     */
    /**
     * The block on the surface under the mouse pointer (the air block in front of the face it hits: the world first,
     * then Litematica's schematic world), or {@link #spawnBlock()} when the ray hits nothing.
     */
    public Vec3i surfaceBlockAtCursor() {
        return surfaceBlockAt(dev.liskov.ui.host.LiskovUiHost.cursorX(), dev.liskov.ui.host.LiskovUiHost.cursorY());
    }

    public WorldBlockHit raycastBlockAtCursor(boolean includeSchematics) {
        return raycastBlockAt(dev.liskov.ui.host.LiskovUiHost.cursorX(), dev.liskov.ui.host.LiskovUiHost.cursorY(), includeSchematics);
    }

    public WorldBlockHit raycastBlockAt(double x, double y, boolean includeSchematics) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) return null;
        double[] ray = dev.vitruvius.editor.mc.Picking.rayAt(mc, x, y);
        var from = new net.minecraft.world.phys.Vec3(ray[0], ray[1], ray[2]);
        var to = from.add(ray[3] * 256, ray[4] * 256, ray[5] * 256);
        var schematic = includeSchematics ? dev.vitruvius.editor.mc.Picking.schematicSurface(from, to, false) : null;
        var hit = mc.level.clip(new net.minecraft.world.level.ClipContext(from, to, net.minecraft.world.level.ClipContext.Block.OUTLINE,
                net.minecraft.world.level.ClipContext.Fluid.NONE, net.minecraft.world.phys.shapes.CollisionContext.empty()));
        if (hit != null && hit.getType() != net.minecraft.world.phys.HitResult.Type.BLOCK) hit = null;
        boolean fromSchem = false;
        if (schematic != null && (hit == null || from.distanceToSqr(schematic.getLocation()) < from.distanceToSqr(hit.getLocation()))) {
            hit = schematic;
            fromSchem = true;
        }
        if (hit == null) return null;
        var bp = hit.getBlockPos();
        var dir = hit.getDirection();
        String state = fromSchem
                ? dev.vitruvius.scene.LiveScene.shared().blockStateAt(bp.getX(), bp.getY(), bp.getZ())
                : dev.vitruvius.shape.mc.BlockParsing.format(mc.level.getBlockState(bp));
        return new WorldBlockHit(new Vec3i(bp.getX(), bp.getY(), bp.getZ()),
                new Vec3i(dir.getStepX(), dir.getStepY(), dir.getStepZ()), state, fromSchem);
    }

    Vec3i surfaceBlockAt(double x, double y) {
        WorldBlockHit hit = raycastBlockAt(x, y, true);
        return hit == null ? spawnBlock() : hit.pos().add(hit.normal());
    }

    /** Where something new goes: the 3D cursor when it is set and {@link #placeAtCursor} is on, else {@link #spawnBlock()}. */
    public Vec3i placeBlock() {
        return placeAtCursor && cursor3d != null ? cursor3d : spawnBlock();
    }

    public Vec3i spawnBlock() {
        EditorCamera cam = EditorCamera.get();
        Minecraft mc = Minecraft.getInstance();
        var level = mc == null ? null : mc.level;
        if (level != null) {
            var from = cam.position();
            var to = cam.target();
            var dir = to.subtract(from);
            double len = dir.length();
            if (len > 1e-4) {
                var fwd = dir.scale(1.0 / len);
                try {
                    var hit = level.clip(new net.minecraft.world.level.ClipContext(
                            from, from.add(fwd.scale(256.0)),
                            net.minecraft.world.level.ClipContext.Block.OUTLINE,
                            net.minecraft.world.level.ClipContext.Fluid.NONE,
                            net.minecraft.world.phys.shapes.CollisionContext.empty()));
                    if (hit != null && hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) {
                        var b = hit.getBlockPos().relative(hit.getDirection());
                        return new Vec3i(b.getX(), b.getY(), b.getZ());
                    }
                } catch (RuntimeException ignored) {
                    // fall back below
                }
                var p = len > 64.0 ? from.add(fwd.scale(16.0)) : to;
                int minY = level.getMinY();
                int maxY = level.getMaxY() - 1;
                int y = Math.max(minY, Math.min(maxY, (int) Math.floor(p.y)));
                return new Vec3i((int) Math.floor(p.x), y, (int) Math.floor(p.z));
            }
        }
        var pos = cam.target();
        return new Vec3i((int) Math.floor(pos.x), (int) Math.floor(pos.y), (int) Math.floor(pos.z));
    }

    /**
     * Open source: for a link to a project, opens that project (the editor shows it in the tree); for a {@code .lasm}
     * there is nothing to open, so a toast gives its path.
     */
    public void openSource(AssemblyNode a) {
        Path target = linkTarget(a, null);
        if (target == null) {
            toast(ToastQueue.Level.WARN, "\"" + a.name() + "\" is not linked");
            return;
        }
        if (ProjectLayout.isProjectFileName(target.getFileName().toString())) {
            try {
                ProjectNode p = pm.open(target.getParent());
                selection.set(p.id());
                tree.reveal(p);
                scrollToRow = p.id();
                toast(ToastQueue.Level.INFO, "Opened project \"" + p.name() + "\"");
            } catch (IOException | RuntimeException e) {
                toast(ToastQueue.Level.ERROR, "Cannot open the project: " + e.getMessage());
            }
        } else {
            toast(ToastQueue.Level.INFO, "Source: " + target);
        }
    }

    /** The .lasm files the Add menu offers: below the active project folder, then below schematics/ (not in Projects). */
    public List<Path> listLasm() {
        List<Path> out = new ArrayList<>();
        ProjectNode ap = scene().activeProject();
        if (ap != null) collectLasm(projectDir(ap), 6, false, out);
        collectLasm(schematicsDir, 4, true, out);
        return out;
    }

    private void collectLasm(Path root, int depth, boolean skipProjects, List<Path> out) {
        try (var st = Files.walk(root, depth)) {
            st.filter(p -> p.getFileName().toString().toLowerCase().endsWith(ProjectLayout.ASSEMBLY_EXT)).forEach(p -> {
                String r = root.relativize(p).toString().replace('\\', '/');
                if (skipProjects && (r.startsWith(ProjectLayout.PROJECTS_DIR + "/") || r.startsWith(ZipExport.EXPORTS_DIR + "/"))) return;
                if (r.contains("/.") || r.startsWith(".")) return;
                Path abs = p.toAbsolutePath().normalize();
                if (!out.contains(abs)) out.add(abs);
            });
        } catch (IOException | RuntimeException ignored) {
            // unreadable folder: fewer entries
        }
    }


    // ------------------------------------------------------------------------------------------ sizes and boxes

    /** The file of an object as an absolute path (project files below the project folder, Loose below schematics). */
    public Path fileOf(ObjectNode o) {
        if (o.file().isEmpty()) return null;
        try {
            ProjectNode p = scene().projectOf(o);
            if (p != null) {
                Path dir = Path.of(p.path());
                if (!dir.isAbsolute()) dir = schematicsDir.resolve(dir);
                return dir.resolve(o.file()).normalize();
            }
            Path f = Path.of(o.file());
            return f.isAbsolute() ? dev.vitruvius.VitruviusPaths.remapLegacy(f.normalize()) : schematicsDir.resolve(f).normalize();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** The enclosing size of an object's schematic, or null when it cannot be read. */
    public Vec3i sizeOf(ObjectNode o) {
        Vec3i embedded = o.embeddedSize();
        if (embedded != null) return embedded;
        Path f = fileOf(o);
        return f == null ? null : sizeOfFile(f);
    }

    /** The enclosing size of a schematic file, or null when it cannot be read (a failed file is not parsed again for 3 s). */
    public Vec3i sizeOfFile(Path f) {
        long now = System.currentTimeMillis();
        Long until = unreadable.get(f);
        if (until != null && now < until) return null;          // a file that failed is not parsed again every frame
        Vec3i size = null;
        try {
            size = SchematicInfo.shared().size(f);
        } catch (RuntimeException e) {
            size = null;
        }
        if (size == null) unreadable.put(f, now + 3000);
        else unreadable.remove(f);
        return size;
    }

    private long boxesLinkRevision;
    private long boxesSceneVersion;
    /** Refresh on edits, completed background evaluations, live scene updates and periodic file checks. */
    public WorldBoxes boxes() {
        long now = System.nanoTime();
        long liveVer = dev.vitruvius.scene.LiveScene.shared().version();
        if (boxes == null || boxesAt == 0 || boxesLinkRevision != lasms.revision()
                || boxesSceneVersion != liveVer || now - boxesAt > 500_000_000L) {
            boxesLinkRevision = lasms.revision();        // edits and drift reset boxesAt
            boxesSceneVersion = liveVer;
            Scene sc = scene();
            boxes = new WorldBoxes(sc, o -> visibleInLocalView(o) ? sizeOf(o) : null, boundsEnv);
            boxesAt = now;
            computeOverlaps(sc);
        }
        return boxes;
    }

    /** Forces the next {@link #boxes()} call to recompute. */
    public void invalidateBoxes() {
        boxesAt = 0;
    }


    // ------------------------------------------------------------------------------------------ derived files, Boolean apply, eyedropper

    private UUID eyeObject;
    private int eyeMod = -1;
    private UUID applying;

    /** Arms the eyedropper for the Boolean modifier {@code index} of an object: the next click on an object in the world picks it. */
    public void startEyedrop(UUID objectId, int index) {
        gizmo.cancel();
        eyeObject = objectId;
        eyeMod = index;
    }

    public void cancelEyedrop() {
        eyeObject = null;
        eyeMod = -1;
    }

    public boolean eyedropping() {
        return eyeObject != null;
    }

    /** A click while the eyedropper is armed: the owner under the cursor becomes the cutter (a schematic object of the same project). */
    public void eyedropPick(UUID owner) {
        UUID obj = eyeObject;
        int idx = eyeMod;
        cancelEyedrop();
        Node target = owner == null ? null : scene().byId(owner);
        Node n = obj == null ? null : scene().byId(obj);
        if (!(n instanceof ObjectNode o) || idx < 0 || idx >= o.mods().size() || !(o.mods().get(idx) instanceof dev.vitruvius.editor.core.BooleanModifier bm)) return;
        if (!(target instanceof ObjectNode t)) {
            toast(ToastQueue.Level.WARN, target == null ? "Nothing there to pick" : "Pick a schematic object as the cutter, not an assembly");
            return;
        }
        if (t == o || scene().projectOf(t) != scene().projectOf(o)) {
            toast(ToastQueue.Level.WARN, "The cutter must be another object of the same project");
            return;
        }
        for (Node a = o; a != null; a = a.parent()) if (a == t) return;
        for (Node a = t.parent(); a != null; a = a.parent()) if (a == o) return;
        dev.vitruvius.editor.core.BooleanModifier c = bm.copy();
        c.targetId = t.id();
        actions.execute(new dev.vitruvius.editor.ops.ModifierEdits.EditModifier(o.id(), idx, "target", c));
        undoStack().breakMerge();
        toast(ToastQueue.Level.INFO, "Cutter: " + t.name());
    }

    /** The scene around these parts, for working out what each of them loses (client thread). */
    public dev.vitruvius.scene.ExportScene exportScene(List<dev.vitruvius.editor.core.BakeParts.Part> parts) {
        return dev.vitruvius.scene.ExportScene.around(scene(), parts, pm.world(), pm.dim(), boundsEnv, this::fileOf);
    }

    public boolean applying(UUID objectId) {
        return objectId.equals(applying);
    }

    /**
     * Apply Boolean: writes the object's file without the blocks this Boolean alone removes (on a worker), then runs
     * {@code ApplyBoolean}. The button shows the progress.
     */
    public void applyBoolean(ObjectNode o, int index) {
        if (applying != null) return;
        ProjectNode proj = scene().projectOf(o);
        Path source = fileOf(o);
        if (proj == null || source == null || index < 0 || index >= o.mods().size()) {
            toast(ToastQueue.Level.WARN, "\"" + o.name() + "\" needs to be in a project to apply a Boolean");
            return;
        }
        UUID id = o.id();
        String file = o.file();
        Transform world = scene().worldTransform(o);
        dev.vitruvius.editor.core.Modifier modifier = o.mods().get(index).copy();
        var part = new dev.vitruvius.editor.core.BakeParts.Part(o, "", null, world, null);
        var cut = exportScene(List.of(part)).cutOf(part, index);
        Path target = ProjectLayout.derivedFile(projectDir(proj), id, "apply-" + Long.toHexString(System.currentTimeMillis()));
        applying = id;
        toast(ToastQueue.Level.INFO, "Building the cut for \"" + o.name() + "\"…");
        java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try {
                return dev.vitruvius.scene.ExportScene.writeCut(source, world, cut.open(), target);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e.getMessage(), e);
            }
        }).whenComplete((removed, error) -> Minecraft.getInstance().execute(() -> {
            applying = null;
            if (error != null) {
                Throwable cause = error.getCause() != null ? error.getCause() : error;
                LOG.warn("[vitruvius] Apply Boolean failed", error);
                toast(ToastQueue.Level.ERROR, "Apply failed: " + cause.getMessage());
                return;
            }
            if (removed == 0) {
                toast(ToastQueue.Level.WARN, "The Boolean removes nothing, so there is nothing to apply");
                return;
            }
            if (!(scene().byId(id) instanceof ObjectNode now)) return;
            if (!now.file().equals(file) || !scene().worldTransform(now).equals(world)
                    || index >= now.mods().size() || !now.mods().get(index).equals(modifier)) {
                toast(ToastQueue.Level.WARN, "\"" + now.name() + "\" changed while the cut was built; apply it again");
                return;
            }
            String rel = schematicsDir.relativize(target.toAbsolutePath().normalize()).toString().replace(java.io.File.separatorChar, '/');
            actions.transaction("Apply Boolean", List.of(new dev.vitruvius.editor.ops.ApplyBoolean(id, index, rel)));
            if (now.file().equals(file)) return;   // refused: the command said why
            boolean copies = now.mods().stream().anyMatch(m -> m instanceof dev.vitruvius.editor.core.ArrayModifier a && a.enabled && a.count > 1);
            toast(ToastQueue.Level.INFO, "Applied: \"" + now.name() + "\" now uses " + now.file()
                    + (copies ? "; its array copies now all have the cut of the original" : ""));
        }));
    }

    /** Blocks the front-order trims take from this object, or -1 while unknown. */
    public long trimmedBlocks(UUID id) {
        DerivedFiles.Info i = DerivedFiles.shared().infoOf(id);
        return i == null || i.removed() < 0 ? -1 : i.removed() - i.booleanRemoved();
    }

    /** Blocks the Boolean modifiers remove from this object, or -1 while unknown. */
    public long booleanRemoved(UUID id) {
        DerivedFiles.Info i = DerivedFiles.shared().infoOf(id);
        return i == null ? -1 : i.booleanRemoved();
    }

    /** Blocks {@code loser} lost to {@code winner}, or -1 while unknown. */
    public long lostTo(UUID loser, UUID winner) {
        DerivedFiles.Info i = DerivedFiles.shared().infoOf(loser);
        if (i == null || i.removed() < 0) return -1;
        return i.trimBy().getOrDefault(winner, 0L);
    }
    private void computeOverlaps(Scene sc) {
        Set<UUID> ids = new HashSet<>();
        Map<UUID, List<Overlaps.Overlap>> by = new HashMap<>();
        List<Overlaps.Overlap> all = Overlaps.find(boxes.overlapItems());
        for (Overlaps.Overlap o : all) {
            DerivedFiles.Info li = DerivedFiles.shared().infoOf(o.loser());
            if (li == null || li.removed() != 0) ids.add(o.loser());   // the Issues list: owners that lose blocks (not known to lose none)
            by.computeIfAbsent(o.loser(), k -> new ArrayList<>()).add(o);
            by.computeIfAbsent(o.winner(), k -> new ArrayList<>()).add(o);
        }
        for (Node n : sc.allNodes()) {
            if (n instanceof ObjectNode o && (o.missing() || DerivedFiles.shared().infoOf(o.id()) != null && DerivedFiles.shared().infoOf(o.id()).status() == DerivedFiles.Status.FAILED)) ids.add(o.id());
        }
        issues = ids;
        overlapsByNode = by;
        overlapList = all;
    }

    /** Objects and assemblies that overlap another one, plus missing objects (the Issues chip). */
    public Set<UUID> issues() {
        boxes();
        return issues;
    }


    /** Every overlap box of the scene (loser and winner), for the overlay. */
    public List<Overlaps.Overlap> allOverlaps() {
        boxes();
        return overlapList;
    }
    public List<Overlaps.Overlap> overlapsOf(UUID id) {
        boxes();
        return overlapsByNode.getOrDefault(id, List.of());
    }

    // ------------------------------------------------------------------------------------------ config

    private void loadConfig() {
        try (InputStream in = Files.newInputStream(configFile)) {
            config.load(in);
        } catch (IOException ignored) {
            // no file yet
        }
    }

    private void saveConfig() {
        try {
            Files.createDirectories(configFile.getParent());
            try (OutputStream out = Files.newOutputStream(configFile)) {
                config.store(out, "Vitruvius editor UI");
            }
        } catch (IOException e) {
            LOG.debug("[vitruvius] cannot save the editor ui config", e);
        }
    }

    public String uiSetting(String key, String fallback) {
        return config.getProperty(key, fallback);
    }

    public void setUiSetting(String key, String value) {
        if (!value.equals(config.setProperty(key, value))) saveConfig();
    }

    public boolean flag(String key, boolean def) {
        return Boolean.parseBoolean(config.getProperty(key, Boolean.toString(def)));
    }

    public void setFlag(String key, boolean value) {
        config.setProperty(key, Boolean.toString(value));
        saveConfig();
    }

    // ------------------------------------------------------------------------------------------ keys

    /**
     * An editor shortcut (DESIGN 12.5) outside text fields. {@code mods} are GLFW modifier bits. Returns true when
     * the key was used. Tree-only keys (arrows, Space, Enter) are handled by the Scene window.
     */
    public boolean onKey(int key, int mods) {
        boolean ctrl = (mods & (GLFW.GLFW_MOD_CONTROL | GLFW.GLFW_MOD_SUPER)) != 0;
        boolean shift = (mods & GLFW.GLFW_MOD_SHIFT) != 0, alt = (mods & GLFW.GLFW_MOD_ALT) != 0;
        if (dev.vitruvius.editor.view.SketchPad.onKey(key, ctrl, shift, alt)) return true;   // the sketchpad's own keys while it is in use
        if (!ctrl && !alt && (key == GLFW.GLFW_KEY_PAGE_UP || key == GLFW.GLFW_KEY_PAGE_DOWN)
                && dev.liskov.ui.host.LiskovUiHost.isKeyDown(GLFW.GLFW_KEY_M)) {
            int dir = key == GLFW.GLFW_KEY_PAGE_UP ? 1 : -1;
            var now = layers();
            var modes = dev.vitruvius.editor.ui.LayerView.Mode.values();
            var next = modes[Math.floorMod(now.mode().ordinal() + dir, modes.length)];
            setLayers(now.mode() == dev.vitruvius.editor.ui.LayerView.Mode.ALL && next != now.mode()
                    ? now.withMode(next).at(coordinate(cursor3d != null ? cursor3d : cameraBlock(), now.axis()))
                    : now.withMode(next));
            return true;
        }
        if (boxEdit.active() && !ctrl && boxEdit.onKey(key, mods)) return true;   // edit mode: Esc, Enter, E, X, typed length
        if (gizmo.modal()) {                       // a gesture is running: its keys only (DESIGN 12.4)
            gizmo.onKey(key, mods);
            return true;
        }
        String id = dev.vitruvius.editor.ui.Keymap.find(EditorKeys.lookup(), key, mods);
        return id != null && runShortcut(id);
    }

    private List<Node> selectedNodes() {
        List<Node> out = new ArrayList<>();
        for (UUID id : selection.ids()) {
            Node n = scene().byId(id);
            if (n != null) out.add(n);
        }
        return out;
    }

    private static String keyText(String id) {
        return dev.vitruvius.editor.ui.Keymap.textOf(id);
    }

    // ------------------------------------------------------------------------------------------ Litematica layers

    /** Litematica's render layers now. */
    public dev.vitruvius.editor.ui.LayerView layers() {
        return dev.vitruvius.editor.mc.LayerAdapter.read();
    }

    public void setLayers(dev.vitruvius.editor.ui.LayerView v) {
        dev.vitruvius.editor.mc.LayerAdapter.write(v);
    }

    /** ] and [ (and Ctrl + wheel): moves the shown layers; from All it starts a single layer at the 3D cursor or view. */
    public void stepLayers(int d) {
        var v = layers();
        if (v.mode() == dev.vitruvius.editor.ui.LayerView.Mode.ALL) {
            Vec3i at = cursor3d != null ? cursor3d : cameraBlock();
            setLayers(v.withMode(dev.vitruvius.editor.ui.LayerView.Mode.SINGLE).at(coordinate(at, v.axis())));
            return;
        }
        setLayers(v.stepped(d));
    }

    /** The block the camera orbits. */
    private static Vec3i cameraBlock() {
        var t = EditorCamera.get().target();
        return new Vec3i((int) Math.floor(t.x), (int) Math.floor(t.y), (int) Math.floor(t.z));
    }

    private static int coordinate(Vec3i p, int axis) {
        return axis == 0 ? p.x() : axis == 1 ? p.y() : p.z();
    }

    /** Puts the current layer on the 3D cursor (a single layer when all are shown). */
    public boolean layersToCursor() {
        if (cursor3d == null) {
            toast(ToastQueue.Level.INFO, "Set the 3D cursor first (Shift + right click)");
            return false;
        }
        var v = layers();
        if (v.mode() == dev.vitruvius.editor.ui.LayerView.Mode.ALL) v = v.withMode(dev.vitruvius.editor.ui.LayerView.Mode.SINGLE);
        setLayers(v.at(coordinate(cursor3d, v.axis())));
        return true;
    }

    /** A layer range over the selection's box along the layer axis. */
    public boolean layersToSelection() {
        Box b = selection.isEmpty() ? null : boxes().unionOf(scene(), selection.ids());
        if (b == null) {
            toast(ToastQueue.Level.INFO, "Select something to show the layers of");
            return false;
        }
        var v = layers();
        int a = v.axis();
        int lo = coordinate(b.min(), a), hi = coordinate(b.maxExclusive(), a) - 1;
        setLayers(v.withMode(dev.vitruvius.editor.ui.LayerView.Mode.RANGE).withRange(lo, hi));
        return true;
    }

    /** The layer pie (Alt+Q): Litematica's layer modes, the axis, and placing the layers. */
    private List<dev.vitruvius.editor.view.PieMenu.Slice> layerPie() {
        var v = layers();
        java.util.function.Function<dev.vitruvius.editor.ui.LayerView.Mode, Runnable> mode = m -> () -> {
            var now = layers();
            if (now.mode() == dev.vitruvius.editor.ui.LayerView.Mode.ALL && m != dev.vitruvius.editor.ui.LayerView.Mode.ALL) {
                Vec3i at = cursor3d != null ? cursor3d : cameraBlock();
                int c = coordinate(at, now.axis());
                var w = now.withMode(m).at(c);
                if (m == dev.vitruvius.editor.ui.LayerView.Mode.RANGE) w = w.withRange(c - 2, c + 2);
                setLayers(w);
            } else {
                setLayers(now.withMode(m));
            }
        };
        int next = (v.axis() + 1) % 3;
        return List.of(
                dev.vitruvius.editor.view.PieMenu.Slice.of("All below", "", mode.apply(dev.vitruvius.editor.ui.LayerView.Mode.BELOW)),
                dev.vitruvius.editor.view.PieMenu.Slice.of("All above", "", mode.apply(dev.vitruvius.editor.ui.LayerView.Mode.ABOVE)),
                dev.vitruvius.editor.view.PieMenu.Slice.of("Range", "", mode.apply(dev.vitruvius.editor.ui.LayerView.Mode.RANGE)),
                dev.vitruvius.editor.view.PieMenu.Slice.of("All layers", keyText("layer.all"), mode.apply(dev.vitruvius.editor.ui.LayerView.Mode.ALL)),
                dev.vitruvius.editor.view.PieMenu.Slice.of("Single layer", "", mode.apply(dev.vitruvius.editor.ui.LayerView.Mode.SINGLE)),
                dev.vitruvius.editor.view.PieMenu.Slice.of("Axis " + dev.vitruvius.editor.ui.LayerView.AXES[next], "", () -> setLayers(layers().withAxis(next))),
                new dev.vitruvius.editor.view.PieMenu.Slice("To 3D cursor", keyText("layer.cursor"), this::layersToCursor, cursor3d != null),
                new dev.vitruvius.editor.view.PieMenu.Slice("Range of selection", keyText("layer.selection"), this::layersToSelection, !selection.isEmpty()));
    }

    /** The view pie (`): the six sides, frame selected and perspective/orthographic, in Blender's slots. */
    private List<dev.vitruvius.editor.view.PieMenu.Slice> viewPie() {
        var cam = EditorCamera.get();
        return List.of(
                dev.vitruvius.editor.view.PieMenu.Slice.of("Left", keyText("view.left"), () -> runShortcut("view.left")),
                dev.vitruvius.editor.view.PieMenu.Slice.of("Right", keyText("view.right"), () -> runShortcut("view.right")),
                dev.vitruvius.editor.view.PieMenu.Slice.of("Bottom", keyText("view.bottom"), () -> runShortcut("view.bottom")),
                dev.vitruvius.editor.view.PieMenu.Slice.of("Top", keyText("view.top"), () -> runShortcut("view.top")),
                dev.vitruvius.editor.view.PieMenu.Slice.of("Front", keyText("view.front"), () -> runShortcut("view.front")),
                dev.vitruvius.editor.view.PieMenu.Slice.of("Back", keyText("view.back"), () -> runShortcut("view.back")),
                new dev.vitruvius.editor.view.PieMenu.Slice("Frame selected", keyText("frame"), () -> actions.run("frame"), !selection.isEmpty()),
                dev.vitruvius.editor.view.PieMenu.Slice.of(cam.ortho() ? "Perspective" : "Orthographic", keyText("view.ortho"), () -> runShortcut("view.ortho")));
    }

    /** The snap pie (Shift+S): the 3D cursor and the selection. */
    private List<dev.vitruvius.editor.view.PieMenu.Slice> snapPie() {
        boolean sel = !selection.isEmpty(), cur = cursor3d != null;
        return List.of(
                new dev.vitruvius.editor.view.PieMenu.Slice("Cursor to selected", "", () -> actions.run("cursor.sel"), sel),
                new dev.vitruvius.editor.view.PieMenu.Slice("Selection to cursor", "", () -> actions.run("sel.cursor"), sel && cur),
                dev.vitruvius.editor.view.PieMenu.Slice.of("Cursor to world origin", "", () -> actions.run("cursor.origin")),
                dev.vitruvius.editor.view.PieMenu.Slice.of("Cursor to view centre", "", () -> actions.run("cursor.view")),
                dev.vitruvius.editor.view.PieMenu.Slice.of("Cursor to player", "", () -> actions.run("cursor.player")),
                dev.vitruvius.editor.view.PieMenu.Slice.of(placeAtCursor ? "New objects at cursor: on" : "New objects at cursor: off", "", () -> actions.run("cursor.place")));
    }

    /** Runs a shortcut of {@link dev.vitruvius.editor.ui.Keymap} by id. Returns true when the key was used. */
    public boolean runShortcut(String id) {
        boolean sel = !selection.isEmpty();
        switch (id) {
            case "undo" -> actions.undo();
            case "redo", "redo.alt" -> actions.redo();
            case "save" -> {
                pm.checkpoint();
                for (ProjectNode sp : scene().projects()) dev.vitruvius.editor.sync.LiskovShare.get().checkpoint(sp);
                toast(ToastQueue.Level.INFO, "Saved all open projects (a version each in Liskov)");
            }
            case "filter" -> {
                focusFilter = true;
                showScene = true;
            }
            case "tool.select" -> tool = Tool.SELECT;
            case "tool.move" -> {
                tool = Tool.MOVE;
                if (sel) gizmo.startTypedMove(0);
            }
            case "tool.rotate" -> {
                tool = Tool.ROTATE;
                if (sel) gizmo.startTypedRotate();
            }
            case "box" -> gizmo.armBox();
            case "edit.box" -> boxEdit.toggle();
            case "add.menu" -> addMenuRequest = true;
            case "snap.menu" -> dev.vitruvius.editor.view.PieMenu.open("Snap", snapPie(), GLFW.GLFW_KEY_S);
            case "duplicate", "dup.linked" -> {
                if (!sel) return false;
                gizmo.startTypedMove(id.equals("duplicate") ? 1 : 2);   // the copy starts as a typed move (the preview shows where it lands)
            }
            case "delete", "delete.alt" -> {
                if (sel) actions.run("delete");
            }
            case "parent.set", "parent.clear", "lock", "unlock" -> {
                if (!sel) return false;
                actions.run(id);
            }
            case "windows" -> windowsHidden = !windowsHidden;
            case "view.front" -> EditorCamera.get().setView(180f, 0f, true);
            case "view.back" -> EditorCamera.get().setView(0f, 0f, true);
            case "view.right" -> EditorCamera.get().setView(90f, 0f, true);
            case "view.left" -> EditorCamera.get().setView(-90f, 0f, true);
            case "view.top" -> EditorCamera.get().setView(180f, 90f, true);
            case "view.bottom" -> EditorCamera.get().setView(180f, -90f, true);
            case "view.flip" -> EditorCamera.get().flip();
            case "view.ortho" -> EditorCamera.get().setOrtho(!EditorCamera.get().ortho());
            case "view.orbit.left" -> EditorCamera.get().orbitBy(-15f, 0f);
            case "view.orbit.right" -> EditorCamera.get().orbitBy(15f, 0f);
            case "view.orbit.up" -> EditorCamera.get().orbitBy(0f, 15f);
            case "view.orbit.down" -> EditorCamera.get().orbitBy(0f, -15f);
            case "view.pie" -> dev.vitruvius.editor.view.PieMenu.open("View", viewPie(), GLFW.GLFW_KEY_GRAVE_ACCENT);
            case "panel.properties" -> showProperties = !showProperties;
            case "panel.maximize" -> {
                String over = dev.vitruvius.editor.view.Ui.hoveredWindow;
                if (soloWindow != null) soloWindow = null;                   // back to all windows
                else if (over != null) soloWindow = over;
                else windowsHidden = !windowsHidden;                         // over the view: the view alone
            }
            case "search" -> searchOpen = true;
            case "plan.show" -> {
                if (!sel) return false;
                dev.vitruvius.editor.plan.PlanningWindow.open(this, selectedNodes());
            }
            case "panel.assets" -> showAssets = !showAssets;
            case "layer.pie" -> dev.vitruvius.editor.view.PieMenu.open("Layers", layerPie(), GLFW.GLFW_KEY_Q);
            case "layer.up", "layer.up.alt" -> stepLayers(1);
            case "layer.down", "layer.down.alt" -> stepLayers(-1);
            case "layer.all" -> setLayers(layers().withMode(dev.vitruvius.editor.ui.LayerView.Mode.ALL));
            case "layer.cursor" -> {
                if (!layersToCursor()) return false;
            }
            case "layer.selection" -> {
                if (!layersToSelection()) return false;
            }
            case "move.menu" -> {
                if (!sel) return false;
                dev.vitruvius.editor.view.ContextMenus.openItems(this, dev.vitruvius.editor.ui.MenuModel.moveToItems(scene(), selectedNodes()));
            }
            case "select.grouped" -> {
                if (selection.active() == null) return false;
                dev.vitruvius.editor.view.ContextMenus.openItems(this, dev.vitruvius.editor.ui.MenuModel.groupedItems());
            }
            case "local" -> toggleLocalView();
            case "t.mirror" -> {
                if (!sel || selectionLocked()) return false;
                gizmo.startTypedMirror();
            }
            case "frame", "frame.alt" -> actions.run("frame");
            default -> actions.run(id);       // the ids that are editor actions too (hide, select.all, front.*, t.*, rename, ...)
        }
        return true;
    }

    // ------------------------------------------------------------------------------------------ host

    private final class HostImpl implements EditorActions.Host {
        @Override
        public Vec3i sizeOf(ObjectNode o) {
            return EditorSession.this.sizeOf(o);
        }

        @Override
        public Box boxOf(List<UUID> ids) {
            return boxes().unionOf(scene(), ids);
        }

        @Override
        public void frame(Box box) {
            Box b = box;
            if (b == null) {
                for (WorldBoxes.Owned o : boxes().owners().values()) {
                    if (!inViewportScope(o.owner().id())) continue;
                    b = b == null ? o.union() : b.union(o.union());
                }
                if (b == null) {
                    for (WorldBoxes.Owned o : boxes().owners().values()) b = b == null ? o.union() : b.union(o.union());
                }
            }
            if (b == null) return;
            EditorCamera.get().frame(new AABB(b.min().x(), b.min().y(), b.min().z(), b.maxExclusive().x(), b.maxExclusive().y(), b.maxExclusive().z()));
        }

        @Override
        public void toast(ToastQueue.Level level, String text, String actionLabel, Runnable action) {
            toasts.add(level, text, actionLabel, action);
        }

        @Override
        public void beginRename(UUID id) {
            renameRequest = id;
            scrollToRow = id;
            showScene = true;
            windowsHidden = false;
        }

        @Override
        public void requestAddShape(UUID parentId) {
            dev.vitruvius.editor.view.ShapeWindow.open(EditorSession.this, parentId);
        }

        @Override
        public void requestAddSchematic(UUID parentId) {
            addSchematicParent = parentId;
        }

        @Override
        public void focusFilter() {
            focusFilter = true;
        }

        @Override
        public void syncPush(ProjectNode p) {
            dev.vitruvius.editor.sync.LiskovShare.get().push(p);
        }

        @Override
        public void syncShare(ProjectNode p) {
            var svc = dev.vitruvius.editor.sync.LiskovShare.get();
            if (p.sync() == ProjectNode.Sync.SHARED) {
                svc.stopSharing(p);
            } else {
                svc.share(p);
            }
        }

        @Override
        public Vec3i placeBlock() {
            return EditorSession.this.placeBlock();
        }

        @Override
        public Vec3i cursor3d() {
            return cursor3d;
        }

        @Override
        public void setCursor3d(Vec3i v) {
            cursor3d = v;
        }

        @Override
        public boolean placeAtCursor() {
            return placeAtCursor;
        }

        @Override
        public void setPlaceAtCursor(boolean on) {
            placeAtCursor = on;
        }

        @Override
        public Vec3i playerBlock() {
            var pl = Minecraft.getInstance().player;
            return pl == null ? null : new Vec3i(pl.getBlockX(), pl.getBlockY(), pl.getBlockZ());
        }

        @Override
        public Vec3i cameraTarget() {
            var t = dev.vitruvius.editor.cam.EditorCamera.get().target();
            return new Vec3i((int) Math.floor(t.x), (int) Math.floor(t.y), (int) Math.floor(t.z));
        }

        @Override
        public void setActive(ProjectNode p) {
            if (tree.scope() == null) pm.setActive(p.id());
            else showProject(p, false);
        }

        @Override
        public boolean closeProject(ProjectNode p) {
            boolean ok = pm.close(p.id());
            if (ok) {
                undo.clear();
                EditorSession.this.toast(ToastQueue.Level.INFO, "Closed \"" + p.name() + "\" (saved)");
            } else {
                EditorSession.this.toast(ToastQueue.Level.ERROR, "Cannot save \"" + p.name() + "\", so it stays open (see the log)");
            }
            return ok;
        }

        @Override
        public void showInExplorer(ProjectNode p) {
            try {
                Path dir = Path.of(p.path());
                if (!dir.isAbsolute()) dir = schematicsDir.resolve(dir);
                String os = System.getProperty("os.name", "").toLowerCase();
                String[] cmd = os.contains("win") ? new String[]{"explorer", dir.toString()}
                        : os.contains("mac") ? new String[]{"open", dir.toString()} : new String[]{"xdg-open", dir.toString()};
                new ProcessBuilder(cmd).start();
            } catch (RuntimeException | java.io.IOException e) {
                EditorSession.this.toast(ToastQueue.Level.WARN, "Cannot open the folder: " + e.getMessage());
            }
        }

        @Override
        public void saveAll() {
            pm.checkpoint();
            for (ProjectNode sp : scene().projects()) dev.vitruvius.editor.sync.LiskovShare.get().checkpoint(sp);
        }

        @Override
        public void toggleWindows() {
            windowsHidden = !windowsHidden;
        }

        @Override
        public Vec3i pivot(List<UUID> ids) {
            return pivotOf(ids);
        }

        @Override
        public void startMove() {
            tool = Tool.MOVE;
            gizmo.startTypedMove(0);
        }

        @Override
        public void startBoxSelect() {
            gizmo.armBox();
        }

        @Override
        public void toggleLocalView() {
            EditorSession.this.toggleLocalView();
        }


        @Override
        public Vec3i sizeOfAssembly(AssemblyNode a) {
            return assemblySize(a);
        }

        @Override
        public void requestAddAssembly(UUID parentId) {
            addAssemblyParent = parentId;
        }

        @Override
        public void requestLinkProject(UUID parentId) {
            linkProjectParent = parentId;
        }

        @Override
        public boolean linkProject(UUID parentId, ProjectNode project) {
            return EditorSession.this.linkProject(parentId, project);
        }

        @Override
        public void reloadLinks() {
            EditorSession.this.reloadLinks();
        }

        @Override
        public void openSource(AssemblyNode a) {
            EditorSession.this.openSource(a);
        }

        @Override
        public void applyBoolean(UUID objectId, int index) {
            Node n = scene().byId(objectId);
            if (n instanceof ObjectNode o) EditorSession.this.applyBoolean(o, index);
        }

        @Override
        public void export(String kind, List<Node> nodes) {
            Node one = nodes.size() == 1 ? nodes.get(0) : null;
            switch (kind) {
                case "zip" -> {
                    if (one instanceof AssemblyNode a) exports.exportAssembly(a);
                    else if (one instanceof dev.vitruvius.editor.core.FolderNode f) exports.exportFolder(f);
                    else if (one instanceof ProjectNode p) exports.exportProject(p);
                    else exports.exportSelection(nodes);
                }
                case "bake" -> {
                    if (one instanceof ProjectNode p) exports.bakeProject(p);
                    else exports.bake(nodes, one != null ? one.name() : "Bake");
                }
                case "manhattan" -> exports.buildJob(nodes, one != null ? one.name() : nodes.size() + " objects");
                case "litematic" -> {
                    if (one instanceof ObjectNode o) exports.exportLitematic(o);
                    else EditorSession.this.toast(ToastQueue.Level.INFO, "Select one object to export its schematic");
                }
                default -> { }
            }
        }
        @Override
        public void showInTree(UUID id) {
            Node n = scene().byId(id);
            if (n != null) tree.reveal(n);
            scrollToRow = id;
        }
    }
}
