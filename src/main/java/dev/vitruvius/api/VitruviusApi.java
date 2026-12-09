package dev.vitruvius.api;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** The extension point of Vitruvius for other mods. Call everything from the client thread. */
public final class VitruviusApi {
    private VitruviusApi() {}

    public static final int API_VERSION = 4;

    /** A button on the Shape Generator screen next to the save controls. */
    public record ShapeAction(String label, String hover, Consumer<ShapeActionContext> action) {}

    /** A button on every folder row of the placement list, left of Visible/Hidden. */
    public record FolderAction(String label, String hover, Consumer<FolderActionContext> action) {}

    private static final List<ListEntryProvider> PROVIDERS = new CopyOnWriteArrayList<>();
    private static final List<ShapeOutput> SHAPE_OUTPUTS = new CopyOnWriteArrayList<>();
    private static final List<ShapeAction> SHAPE_ACTIONS = new CopyOnWriteArrayList<>();
    private static final List<FolderAction> FOLDER_ACTIONS = new CopyOnWriteArrayList<>();

    /**
     * An entry in the editor's right-click menu, shown when the selection (or what is inside a selected folder,
     * project or assembly) holds objects of {@code typeId}. The action gets every placed copy of those objects:
     * array copies and copies made by arrayed or linked assemblies included, hidden ones left out.
     */
    public record SelectionAction(String typeId, String label, String hover, Consumer<List<SceneObjectView>> action) {}

    private static final List<SelectionAction> SELECTION_ACTIONS = new CopyOnWriteArrayList<>();

    /** Adds the provider's entries to the placement list (mixed with the placements, in folders, sorted by name). */
    public static void registerListEntries(ListEntryProvider provider) {
        if (provider != null && !PROVIDERS.contains(provider)) PROVIDERS.add(provider);
    }

    /**
     * Used to add a button to the old Shape Generator screen, which is gone. Kept so mods that still call it load;
     * the button is not shown anywhere. Use {@link #registerShapeOutput} for the editor's Shape generator.
     */
    @Deprecated
    public static void registerShapeAction(String buttonLabel, String hoverText, Consumer<ShapeActionContext> action) {
        if (buttonLabel != null && action != null) SHAPE_ACTIONS.add(new ShapeAction(buttonLabel, hoverText, action));
    }

    /** Adds one button to every folder row; it gets the folder and the ids of the entries inside (subfolders included). */
    public static void registerFolderAction(String buttonLabel, String hoverText, Consumer<FolderActionContext> action) {
        if (buttonLabel != null && action != null) FOLDER_ACTIONS.add(new FolderAction(buttonLabel, hoverText, action));
    }

    /**
     * (API 2) Registers a kind of scene object (see {@link SceneObjectType}): it shows up in the editor's Add menu and
     * its objects live in projects, assemblies and Loose. Call from the client thread at startup.
     */
    public static void registerObjectType(SceneObjectType type) {
        ObjectTypes.register(type);
    }

    /**
     * (API 2) Every placed copy of the objects of one type in the editor's open scene (world transform and a copy of
     * the data), for exports. Empty when no editor session is running.
     */
    public static List<SceneObjectView> objectsOfType(String typeId) {
        return ObjectTypes.viewsOf(typeId);
    }

    // ---- (API 3) keeping scene objects of your own type in step with your own state; see ExternalBridge ----

    /** True while the editor is running, so the calls below do something. */
    public static boolean editorReady() {
        return dev.vitruvius.editor.ExternalBridge.ready();
    }

    /** Adds an object of your type under Loose at a position; returns its id, or null. Not an undo step. */
    public static java.util.UUID addObject(String typeId, String name, com.google.gson.JsonObject data, int x, int y, int z) {
        return dev.vitruvius.editor.ExternalBridge.add(typeId, name, data, x, y, z);
    }

    public static boolean objectExists(java.util.UUID id) {
        return dev.vitruvius.editor.ExternalBridge.exists(id);
    }

    /** Sets an object's pose (rotSteps clockwise quarter turns; mirror 0 none, 1 left-right, 2 front-back). Not an undo step. */
    public static boolean setObjectPose(java.util.UUID id, int x, int y, int z, int rotSteps, int mirror) {
        return dev.vitruvius.editor.ExternalBridge.setPose(id, x, y, z, rotSteps, mirror);
    }

    public static boolean setObjectData(java.util.UUID id, com.google.gson.JsonObject data) {
        return dev.vitruvius.editor.ExternalBridge.setData(id, data);
    }

    /** Hides or shows an object of your type in the editor (its own flag; a hidden folder above still hides it). Not an undo step. */
    public static boolean setObjectHidden(java.util.UUID id, boolean hidden) {
        return dev.vitruvius.editor.ExternalBridge.setHidden(id, hidden);
    }

    public static boolean removeObject(java.util.UUID id) {
        return dev.vitruvius.editor.ExternalBridge.remove(id);
    }

    /** Rebuilds the placement list on the next tick (legacy 1.x no-op in standalone mode). */
    public static void refreshList() {}

    /** The folder id the entry sits in (legacy 1.x stub, always null in standalone mode). */
    public static String folderOf(String entryId) {
        return null;
    }

    /** The row color of the entry as ARGB, 0 = none (legacy 1.x stub). */
    public static int colorOf(String entryId) {
        return 0;
    }

    /** The ids of the entries that are selected in the list right now (legacy 1.x stub). */
    public static Set<String> selectedEntryIds() {
        return Set.of();
    }

    // ---- used by Vitruvius itself ----

    /** All entries of all providers; a failing provider is skipped. */
    public static List<ListEntry> allEntries() {
        List<ListEntry> out = new ArrayList<>();
        for (ListEntryProvider p : PROVIDERS) {
            try {
                var entries = p.entries();
                if (entries != null) for (ListEntry e : entries) if (e != null && e.id() != null) out.add(e);
            } catch (Throwable t) {
                System.out.println("[Vitruvius] list entry provider failed: " + t);
            }
        }
        return out;
    }

    /** One 1.x list folder, for pickers: its id, name and how deep it sits. */
    public record FolderInfo(String id, String name, int depth) {}

    /** Every 1.x list folder as a flattened tree (legacy 1.x stub). */
    public static List<FolderInfo> listFolders() {
        return List.of();
    }

    /** Makes a list folder (legacy 1.x stub). */
    public static String createFolder(String name, String parentId) {
        return null;
    }

    /** Puts a list entry into a folder (legacy 1.x stub). */
    public static void moveEntryToFolder(String entryId, String folderId) {}

    /** A file type that the editor's Add > Schematic picker lists next to .litematic; picking one calls place. */
    public record AssetType(String extension, String label, java.util.function.BiConsumer<java.nio.file.Path, net.minecraft.core.BlockPos> place) {}

    private static final List<AssetType> ASSET_TYPES = new CopyOnWriteArrayList<>();

    /** Lists files ending in {@code extension} (".heavymatic") in the Add schematic picker; place gets the file and the camera target. */
    public static void registerAssetType(String extension, String label, java.util.function.BiConsumer<java.nio.file.Path, net.minecraft.core.BlockPos> place) {
        if (extension != null && place != null) ASSET_TYPES.add(new AssetType(extension.toLowerCase(java.util.Locale.ROOT), label == null ? extension : label, place));
    }

    public static List<AssetType> assetTypes() {
        return ASSET_TYPES;
    }

    /** Adds an output to the editor's Shape generator window (live preview and a create button). */
    public static void registerShapeOutput(ShapeOutput output) {
        if (output != null && !SHAPE_OUTPUTS.contains(output)) SHAPE_OUTPUTS.add(output);
    }

    public static List<ShapeOutput> shapeOutputs() {
        return SHAPE_OUTPUTS;
    }

    @Deprecated
    public static List<ShapeAction> shapeActions() {
        return SHAPE_ACTIONS;
    }

    public static List<FolderAction> folderActions() {
        return FOLDER_ACTIONS;
    }

    /** Adds an entry to the editor's right-click menu for selections holding objects of a type (see {@link SelectionAction}). */
    public static void registerSelectionAction(String typeId, String label, String hover, Consumer<List<SceneObjectView>> action) {
        if (typeId == null || label == null || action == null) return;
        SELECTION_ACTIONS.add(new SelectionAction(typeId, label, hover == null ? "" : hover, action));
    }

    public static List<SelectionAction> selectionActions() {
        return SELECTION_ACTIONS;
    }

    /**
     * Every placed copy of the objects of a type that are selected in the editor or sit inside a selected folder,
     * project or assembly (array copies included, hidden ones too, flagged). Empty without an editor session.
     */
    public static List<SceneObjectView> selectedObjectsOfType(String typeId) {
        dev.vitruvius.editor.EditorSession s = dev.vitruvius.editor.EditorMode.isActive() ? dev.vitruvius.editor.EditorSession.get() : null;
        if (s == null) return List.of();
        return ObjectTypes.viewsUnder(typeId, s.selection.ids());
    }

    // ---- (API 4) lightweight scene graph browsing & lazy node resolution (works with or without F6 Editor Mode) ----

    /** True when the Vitruvius editor session is initialized and has an active scene graph. */
    public static boolean sceneAvailable() {
        dev.vitruvius.editor.EditorSession s = dev.vitruvius.editor.EditorSession.get();
        return s != null && s.scene() != null;
    }

    /** ImGui drag-and-drop payload type emitted by Vitruvius's Scene window ({@code List<UUID>}). */
    public static String dragPayloadType() {
        return SceneGraphApi.DRAG_PAYLOAD_TYPE;
    }

    /** Metadata-only flat tree of the current scene graph. Performs zero {@code .litematic} loading. */
    public static List<SceneGraphApi.SceneNodeSummary> sceneTree() {
        dev.vitruvius.editor.EditorSession s = dev.vitruvius.editor.EditorSession.get();
        if (s == null || s.scene() == null) return List.of();
        return SceneGraphApi.listTree(s.scene());
    }

    /** Currently selected node UUIDs in Vitruvius's Scene window (works even if F6 was recently exited). */
    public static List<java.util.UUID> selectedNodeIds() {
        dev.vitruvius.editor.EditorSession s = dev.vitruvius.editor.EditorSession.get();
        if (s == null || s.selection == null) return List.of();
        return List.copyOf(s.selection.ids());
    }

    /**
     * Lazily resolves only the given scene node UUIDs (schematics, arrays, assemblies, folders, Heavymatics)
     * into lightweight placement descriptors and world-transformed Heavymatic boxes. Never loads {@code .litematic} block data.
     */
    public static SceneGraphApi.ResolvedBundle resolveNodes(java.util.Collection<java.util.UUID> nodeIds) {
        dev.vitruvius.editor.EditorSession s = dev.vitruvius.editor.EditorSession.get();
        if (s == null || s.scene() == null || nodeIds == null || nodeIds.isEmpty()) {
            return new SceneGraphApi.ResolvedBundle(List.of(), List.of(), List.of());
        }
        return SceneGraphApi.resolve(
                s.scene(),
                s.boundsEnv(),
                s::fileOf,
                id -> null,
                nodeIds
        );
    }

    /**
     * Returns a live {@link dev.vitruvius.scene.LiveBlockView} over the world bounds of the given nodes,
     * backed by {@link dev.vitruvius.scene.LiveScene} (arrays, Booleans, front-order trims, and HDA params).
     */
    public static dev.vitruvius.scene.LiveBlockView queryLiveBlocks(java.util.Collection<java.util.UUID> nodeIds) {
        dev.vitruvius.editor.EditorSession s = dev.vitruvius.editor.EditorSession.get();
        if (s == null || s.scene() == null || nodeIds == null || nodeIds.isEmpty()) {
            return dev.vitruvius.scene.LiveScene.shared().view(new dev.vitruvius.editor.core.Box(
                    dev.vitruvius.editor.core.Vec3i.ZERO, dev.vitruvius.editor.core.Vec3i.ZERO));
        }
        return SceneGraphApi.queryLiveBlocks(s.scene(), s.boundsEnv(), nodeIds);
    }

    /** Metadata-only fingerprint for a single scene node, or {@code null} if it no longer exists. */
    public static String nodeFingerprint(java.util.UUID nodeId) {
        dev.vitruvius.editor.EditorSession s = dev.vitruvius.editor.EditorSession.get();
        if (s == null || s.scene() == null || nodeId == null) return null;
        return SceneGraphApi.fingerprint(s.scene(), s.boundsEnv(), nodeId);
    }
}
