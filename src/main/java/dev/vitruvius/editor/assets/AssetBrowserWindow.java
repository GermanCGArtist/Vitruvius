package dev.vitruvius.editor.assets;

import dev.liskov.core.LitematicReader;
import dev.liskov.ui.preview.SchematicPreview3D;
import dev.liskov.ui.theme.MubTheme;
import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.view.EditorIcons;
import dev.vitruvius.editor.view.Ui;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiDragDropFlags;
import imgui.flag.ImGuiHoveredFlags;
import imgui.type.ImBoolean;
import imgui.type.ImString;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * The asset browser (Blender's): folders of the schematics folder on the left, a grid of thumbnails on the right, a
 * search field and a size slider on top. Hover a tile for its size, blocks and author; double-click it for a 3D
 * preview you can turn; drag it into the 3D view to place it where you let go (a dashed box shows where). It opens at
 * the bottom of the screen and can be docked like the other windows.
 */
public final class AssetBrowserWindow {
    private AssetBrowserWindow() {}

    public static final ImBoolean OPEN = new ImBoolean(true);
    private static final ImString SEARCH = new ImString(96);
    private static final float[] TILE = {96};
    private static String folder = "";
    private record Definition(long stamp, String name) {}
    private record Listing(List<Path> files, List<String> dirs, java.util.Map<Path,Definition> definitions) {}
    private static java.util.Map<Path,Definition> definitions = java.util.Map.of();
    private static java.util.concurrent.CompletableFuture<Listing> listing;
    private static List<Path> listed = List.of();
    private static List<String> subfolders = List.of();
    private static String listedKey = "";
    private static long listedAt;

    // drag into the view
    private static String dragging;
    private static Vec3i dragSize;

    // the preview window
    private static String previewPath;
    private static final SchematicPreview3D PREVIEW = new SchematicPreview3D();
    private static final ImBoolean PREVIEW_OPEN = new ImBoolean(false);

    private static ThumbnailCache cache;
    private static PreviewRegenerator.Job regenJob;
    private static boolean online;
    private static final java.util.EnumMap<dev.vitruvius.editor.view.Workspaces.Kind, BrowserState> views =
            new java.util.EnumMap<>(dev.vitruvius.editor.view.Workspaces.Kind.class);
    private record BrowserState(String folder, String query, String preview, boolean open, boolean online,
                                boolean serverLibrary, float scroll) {}
    private static dev.vitruvius.editor.view.Workspaces.Kind workspace;
    private static float gridScroll;
    private static boolean restoreScroll;

    private static void restoreWorkspace(EditorSession session) {
        var next = session.workspaces.active();
        if (next == workspace) return;
        if (workspace != null) views.put(workspace, new BrowserState(folder, SEARCH.get(), previewPath,
                PREVIEW_OPEN.get(), online, serverLibrary, gridScroll));
        workspace = next;
        BrowserState state = views.getOrDefault(next, new BrowserState("", "", null, false, false, false, 0));
        setFolder(state.folder());
        SEARCH.set(state.query());
        online = state.online();
        serverLibrary = state.serverLibrary();
        previewPath = null;
        PREVIEW_OPEN.set(false);
        if (state.open() && state.preview() != null) openPreview(session, state.preview());
        gridScroll = state.scroll();
        restoreScroll = true;
    }

    public static ThumbnailCache cache(EditorSession s) {
        if (cache == null) cache = new ThumbnailCache(s.schematicsDir().resolve(".vitruvius-thumbs"));
        return cache;
    }

    /** Releases cached GPU thumbnail textures (e.g. on world disconnect). */
    public static void disposeCache() {
        if (cache != null) cache.dispose();
    }

    /** The file being dragged from the browser (relative to the schematics folder), or null. */
    public static String dragging() {
        return dragging;
    }

    /** True while a schematic tile is being dragged from the browser. */
    public static boolean isDragging() {
        return dragging != null;
    }

    /** Absolute path of the schematic currently being dragged from the browser, or {@code null}. */
    public static Path draggingFile(EditorSession s) {
        String rel = dragging;
        return rel == null ? null : s.schematicsDir().resolve(rel);
    }

    /** Cancels an active tile drag without placing it. */
    public static void cancelDrag() {
        dragging = null;
        dragSize = null;
    }

    /** Where a drag would put the file now: the transformed box at the surface under the pointer, or null. */
    public static Box dragGhost(EditorSession s) {
        if (dragging == null || ImGui.isWindowHovered(ImGuiHoveredFlags.AnyWindow)) return null;
        Vec3i at = s.surfaceBlockAtCursor();
        Vec3i size = dragSize != null ? dragSize : dev.vitruvius.render.GhostPreviewCache.shared().knownSize(draggingFile(s));
        if (size == null) size = new Vec3i(1, 1, 1);
        return new Box(Vec3i.ZERO, size).transformed(s.activePlacementTransform(at));
    }

    public static void draw(EditorSession s) {
        float sc = Ui.s();
        var vp = ImGui.getMainViewport();
        restoreWorkspace(s);
        boolean library = workspace == dev.vitruvius.editor.view.Workspaces.Kind.ASSETS;
        float width = library ? vp.getSizeX() * .74f : vp.getSizeX() * .6f;
        float height = library ? Math.max(220 * sc, vp.getSizeY() - 150 * sc) : 300 * sc;
        ImGui.setNextWindowPos(vp.getPosX() + (library ? 54 * sc : vp.getSizeX() * .2f),
                vp.getPosY() + vp.getSizeY() - height - 40 * sc, ImGuiCond.FirstUseEver);
        ImGui.setNextWindowSize(width, height, ImGuiCond.FirstUseEver);
        boolean visible = Ui.beginWindow(s.workspaces.window(s, "Assets", "Assets"), OPEN, 0, 0.96f);
        if (!OPEN.get()) {
            OPEN.set(true);
            s.showAssets = false;
        }
        if (visible) {
            // ---- source: the schematics folder, or online (minemev.com and the sites it lists)
            if (ImGui.radioButton("Local", !online && !serverLibrary)) {
                online = serverLibrary = false;
                setFolder("");
            }
            ImGui.sameLine();
            if (ImGui.radioButton("Liskov", !online && serverLibrary)) {
                serverLibrary = true;
                online = false;
                setFolder("");
                dev.vitruvius.editor.workbench.ProceduralAssets.downloadServerAssets();
            }
            ImGui.sameLine();
            if (ImGui.radioButton("Online (minemev.com)", online)) online = true;
            if (!online && root(s) == null) {
                ImGui.textWrapped("Connect to Liskov to browse server files.");
                Ui.endWindow();
                endDrag(s);
                return;
            }
            if (online) {
                ImGui.sameLine();
                OnlineTab.draw(s, sc, TILE[0] * sc);
                Ui.endWindow();
                endDrag(s);
                drawPreview(s, sc);
                return;
            }
            ImGui.sameLine();
            if (ImGui.smallButton("Refresh##library")) {
                listedKey = "";
                if (serverLibrary) dev.vitruvius.editor.workbench.ProceduralAssets.downloadServerAssets();
            }
            ImGui.sameLine();
            if (regenJob != null && regenJob.running()) {
                ImGui.textUnformatted("Previews " + regenJob.done() + "/" + regenJob.total());
                ImGui.sameLine();
                if (ImGui.smallButton("Cancel##regen")) regenJob.cancel();
            } else if (ImGui.smallButton("Regenerate missing")) {
                List<Path> lasmTargets = listed.stream()
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".lasm"))
                        .toList();
                regenJob = PreviewRegenerator.start(lasmTargets, false, cache(s));
            }
            refresh(s);
            // ---- top: path, search, size
            ImGui.alignTextToFramePadding();
            if (ImGui.smallButton("Schematics")) setFolder("");
            String acc = "";
            for (String part : folder.isEmpty() ? new String[0] : folder.split("/")) {
                acc = acc.isEmpty() ? part : acc + "/" + part;
                ImGui.sameLine(0, 2 * sc);
                ImGui.textColored(Ui.c(MubTheme.DIM), "/");
                ImGui.sameLine(0, 2 * sc);
                String target = acc;
                if (ImGui.smallButton(part + "##crumb" + acc)) setFolder(target);
            }
            ImGui.sameLine();
            float right = ImGui.getContentRegionAvailX();
            ImGui.setNextItemWidth(Math.max(80 * sc, right - 140 * sc));
            ImGui.inputTextWithHint("##asearch", "Search here and below…", SEARCH);
            ImGui.sameLine();
            ImGui.setNextItemWidth(120 * sc);
            ImGui.sliderFloat("##atile", TILE, 56, 192, "Size %.0f");
            // ---- left: folders
            float leftW = Math.min(170 * sc, ImGui.getContentRegionAvailX() * .26f);
            ImGui.beginChild("##afolders", leftW, 0, true);
            if (!folder.isEmpty() && ImGui.selectable(".. (up)")) setFolder(folder.contains("/") ? folder.substring(0, folder.lastIndexOf('/')) : "");
            for (String sub : subfolders) {
                if (ImGui.selectable(sub)) setFolder(folder.isEmpty() ? sub : folder + "/" + sub);
                if (sub.equals("Roads")) dev.vitruvius.editor.EditorUiTest.item(dev.vitruvius.editor.EditorUiTest.Target.ROADS);
            }
            ImGui.endChild();
            ImGui.sameLine();
            // ---- right: grid
            ImGui.beginChild("##agrid", 0, 0, false);
            if (restoreScroll) {
                ImGui.setScrollY(gridScroll);
                restoreScroll = false;
            } else {
                gridScroll = ImGui.getScrollY();
            }
            grid(s, sc);
            ImGui.endChild();
        }
        Ui.endWindow();
        endDrag(s);
        drawPreview(s, sc);
    }

    private static Path root(EditorSession s) {
        if (!serverLibrary) return s.schematicsDir();
        var drive = dev.vitruvius.editor.sync.LiskovShare.get().serverDrive();
        return drive == null ? null : drive.rootDir();
    }

    private static boolean serverLibrary;

    private static void setFolder(String f) {
        folder = f;
        listedKey = "";
    }

    private static void refresh(EditorSession s) {
        String key = root(s) + "|" + folder + "|" + SEARCH.get().trim().toLowerCase(Locale.ROOT);
        if (!key.equals(listedKey)) {
            listed = List.of();
            subfolders = List.of();
            listedKey = key;
            listedAt = 0;
            if (listing != null) listing.cancel(false);
            listing = null;
        }
        if (listing != null && listing.isDone()) {
            var result = listing.join();
            listed = result.files;
            subfolders = result.dirs;
            definitions = result.definitions;
            listing = null;
        }
        if (listing != null || System.currentTimeMillis() - listedAt < 2000) return;
        listedAt = System.currentTimeMillis();
        Path root = root(s), dir = folder.isEmpty() ? root : root.resolve(folder);
        String q = SEARCH.get().trim().toLowerCase(Locale.ROOT);
        var previous = definitions;
        listing = java.util.concurrent.CompletableFuture.supplyAsync(() -> scan(root,dir,q,previous));
    }

    private static Listing scan(Path root, Path dir, String q, java.util.Map<Path,Definition> previous) {
        var metadata = new java.util.HashMap<Path,Definition>();
        List<Path> files = new ArrayList<>();
        List<String> dirs = new ArrayList<>();
        try (Stream<Path> st = q.isEmpty() ? Files.list(dir) : Files.walk(dir, 6)) {
            st.limit(5000).forEach(p -> {
                String name = p.getFileName().toString();
                if (hiddenPath(root, p)) return;
                if (Files.isDirectory(p)) {
                    if (!q.isEmpty() || p.equals(dir)) return;
                    if (name.matches("[0-9a-fA-F-]{36}") && Files.isRegularFile(p.resolve("asset.lasm"))) {
                        p = p.resolve("asset.lasm");
                        name = "asset.lasm";
                    } else {
                        dirs.add(name);
                        return;
                    }
                }
                if (!AssetPlacer.placeable(name.toLowerCase(Locale.ROOT))) return;
                if (name.toLowerCase(Locale.ROOT).endsWith(".lasm")) {
                    long stamp = p.toFile().lastModified();
                    var info = previous.get(p);
                    if (info == null || info.stamp != stamp) {
                        String label = name.substring(0,name.length()-5);
                        if (name.equals("asset.lasm")) {
                            try { label = dev.vitruvius.editor.io.AssemblyIo.read(p).name; }
                            catch (IOException | RuntimeException ignored) { label = p.getParent().getFileName().toString(); }
                        }
                        info = new Definition(stamp,label);
                    }
                    metadata.put(p,info);
                    name += " " + info.name;
                }
                if (CatalogUtils.matchesSearch(name, q)) files.add(p);
            });
        } catch (IOException | RuntimeException e) {
            // a folder that went away: show nothing
        }
        files.sort(Comparator.comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)));
        dirs.sort(String.CASE_INSENSITIVE_ORDER);
        return new Listing(files,dirs,metadata);
    }

    /** Dot folders (the thumbnail cache, trash, version stores) are not shown. */
    private static boolean hiddenPath(Path root, Path p) {
        Path rel = root.relativize(p);
        for (Path part : rel) if (part.toString().startsWith(".")) return true;
        return false;
    }

    private static void grid(EditorSession s, float sc) {
        ThumbnailCache c = cache(s);
        float tile = TILE[0] * sc, pad = 8 * sc, fh = ImGui.getFontSize();
        int cols = Math.max(1, (int) ((ImGui.getContentRegionAvailX() + pad) / (tile + pad)));
        if (listed.isEmpty()) {
            ImGui.textColored(Ui.c(MubTheme.DIM), SEARCH.get().isBlank() ? "No schematics in this folder" : "Nothing matches");
            return;
        }
        ImDrawList dl = ImGui.getWindowDrawList();
        double time = ImGui.getTime();
        for (int i = 0; i < listed.size(); i++) {
            Path p = listed.get(i);
            if (i % cols != 0) ImGui.sameLine(0, pad);
            ImGui.pushID(i);
            float x = ImGui.getCursorScreenPosX(), y = ImGui.getCursorScreenPosY();
            boolean clicked = ImGui.invisibleButton("##tile", tile, tile + fh + 4 * sc);
            boolean hot = ImGui.isItemHovered();
            String rel = (serverLibrary ? p.toAbsolutePath() : s.schematicsDir().relativize(p)).toString().replace('\\', '/');
            if (rel.equals("Roads/Highway.lasm")) dev.vitruvius.editor.EditorUiTest.item(dev.vitruvius.editor.EditorUiTest.Target.HIGHWAY);
            if (rel.equals("Workspace fixture.litematic")) {
                dev.vitruvius.editor.EditorUiTest.item(dev.vitruvius.editor.EditorUiTest.Target.ASSET_FIXTURE);
            }
            boolean visibleNow = ImGui.isItemVisible();
            boolean assembly = rel.toLowerCase(Locale.ROOT).endsWith(".lasm");
            ThumbnailCache.Entry e = visibleNow ? c.get(p) : null;
            dl.addRectFilled(x, y, x + tile, y + tile, Ui.c(hot ? MubTheme.SURFACE : MubTheme.BG, 0.9f), 0f);
            if (e != null && e.ready()) {
                long tex = c.texture(e);
                if (tex != 0) dl.addImage(tex, x, y, x + tile, y + tile);
            } else if (e != null && e.failed()) {
                EditorIcons.draw(dl, assembly ? "assembly" : "object", x + tile * 0.5f, y + tile * 0.5f, tile * 0.2f, Ui.c(MubTheme.GUTTER));
            } else if (visibleNow) {
                EditorIcons.spinner(dl, x + tile * 0.5f, y + tile * 0.5f, tile * 0.12f, Ui.c(MubTheme.DIM), time);
            }
            dl.addRect(x, y, x + tile, y + tile, Ui.c(hot || rel.equals(previewPath) ? MubTheme.ACCENT : MubTheme.LINE), 0f, 0, 1f);
            String name = p.getFileName().toString();
            int dot = name.lastIndexOf('.');
            String label = assembly ? definitions.get(p).name : dot > 0 ? name.substring(0, dot) : name;
            CatalogUtils.SourceBadge badge = CatalogUtils.classifyBadge(s.schematicsDir(), p, serverLibrary);
            int maxChars = Math.max(6, (int) (tile / Math.max(6f, 6.2f * sc)));
            String shownLabel = CatalogUtils.clipLabel(label, maxChars);
            dl.pushClipRect(x, y, x + tile, y + tile, true);
            MubTheme.push(MubTheme.small());
            float bw = ImGui.calcTextSizeX(badge.label) + 6 * sc;
            float bh = ImGui.getFontSize() + 2 * sc;
            dl.addRectFilled(x + 2 * sc, y + 2 * sc, x + 2 * sc + bw, y + 2 * sc + bh, Ui.c(0x101418, 0.82f), 2 * sc);
            dl.addText(x + 5 * sc, y + 3 * sc, Ui.c(badge.color), badge.label);
            ImGui.popFont();
            dl.popClipRect();
            dl.pushClipRect(x, y + tile, x + tile, y + tile + fh + 4 * sc, true);
            dl.addText(x + 2 * sc, y + tile + 2 * sc, Ui.c(hot ? MubTheme.FG : MubTheme.DIM), shownLabel);
            dl.popClipRect();
            if (assembly && hot) {
                ImGui.setTooltip(CatalogUtils.buildTooltip(label, rel, badge, e == null ? null : e.failureReason())
                        + "\nDrag to link assembly · Right-click to regenerate preview");
            } else if (hot && e != null && e.info() != null) {
                var info = e.info();
                ImGui.setTooltip(CatalogUtils.buildTooltip(info.name(), rel, badge, null)
                        + "\n" + info.sizeText() + ", " + info.blocks() + " blocks"
                        + (info.author().isBlank() || info.author().equals("Unknown") ? "" : "\nby " + info.author())
                        + "\n\nDrag into the view to place it, double-click for a 3D preview");
            } else if (hot && e != null && e.failed()) {
                ImGui.setTooltip(CatalogUtils.buildTooltip(label, rel, badge, e.failureReason()));
            }
            if (assembly && ImGui.beginPopupContextItem("tile_ctx")) {
                if (ImGui.menuItem("Regenerate preview")) {
                    regenJob = PreviewRegenerator.start(List.of(p), true, c);
                }
                ImGui.endPopup();
            }
            boolean inspect = workspace == dev.vitruvius.editor.view.Workspaces.Kind.ASSETS
                    ? clicked && dragging == null : hot && ImGui.isMouseDoubleClicked(0);
            if (inspect && rel.toLowerCase(Locale.ROOT).endsWith(".litematic") && !rel.equals(previewPath)) openPreview(s, rel);
            else if (inspect && rel.equals(previewPath)) PREVIEW_OPEN.set(true);
            if (ImGui.beginDragDropSource(ImGuiDragDropFlags.SourceNoHoldToOpenOthers)) {
                ImGui.setDragDropPayload("VIT_ASSET", rel);
                var info = e == null ? null : e.info();
                String dims = info != null ? "\n" + info.sizeText() : "";
                ImGui.text("Place " + label + dims + "\nR rotate · M mirror · Esc cancel");
                ImGui.endDragDropSource();
                if (dragging == null || !dragging.equals(rel)) {
                    dragging = rel;
                    dragSize = assembly || info == null ? null : new Vec3i(Math.max(1, info.sizeX()), Math.max(1, info.sizeY()), Math.max(1, info.sizeZ()));
                    s.resetPlacementTransform();
                    dev.vitruvius.render.GhostPreviewCache.shared().getOrRequest(p);
                    if (s.workspaces.active() != dev.vitruvius.editor.view.Workspaces.Kind.LAYOUT) {
                        s.workspaces.request(dev.vitruvius.editor.view.Workspaces.Kind.LAYOUT);
                    }
                }
            }
            ImGui.popID();
        }
    }

    /** Completes an active browser drag when LMB is released (called every frame so workspace switching never orphans it). */
    public static void tickDrag(EditorSession s) {
        endDrag(s);
    }

    /** The mouse let go of a dragged tile: over the 3D view it places the file there. */
    private static void endDrag(EditorSession s) {
        if (dragging == null || ImGui.isMouseDown(0)) return;
        String rel = dragging;
        dragging = null;
        dragSize = null;
        if (ImGui.isWindowHovered(ImGuiHoveredFlags.AnyWindow)) return;     // dropped on a window: nothing
        AssetPlacer.place(s, rel, s.activePlacementTransform(s.surfaceBlockAtCursor()));
    }

    /** Places a browser file at a block (the drop; also for the self-test). */
    public static java.util.UUID dropAt(EditorSession s, String rel, Vec3i at) {
        return AssetPlacer.place(s, rel, at);
    }

    private static void openPreview(EditorSession s, String rel) {
        try {
            PREVIEW.setSummary(rel, LitematicReader.read(s.schematicsDir().resolve(rel)));
            previewPath = rel;
            PREVIEW_OPEN.set(true);
        } catch (IOException | RuntimeException e) {
            s.toast(dev.vitruvius.editor.ui.ToastQueue.Level.WARN, "Cannot read " + rel + ": " + e.getMessage());
        }
    }

    public static boolean previewOpen() {
        return PREVIEW_OPEN.get() && previewPath != null;
    }

    private static void drawPreview(EditorSession s, float sc) {
        if (!previewOpen()) return;
        ImGui.setNextWindowSize(680 * sc, 600 * sc, ImGuiCond.FirstUseEver);
        if (Ui.beginWindow(s.workspaces.window(s, "Asset preview · " + previewPath, "Asset preview"), PREVIEW_OPEN, 0, 0.98f)) {
            var entry = cache(s).get(s.schematicsDir().resolve(previewPath));
            if (entry.info() != null) {
                var info = entry.info();
                ImGui.textWrapped(info.sizeText() + " · " + info.blocks() + " blocks");
                if (!info.author().isBlank() && !info.author().equals("Unknown")) ImGui.textWrapped("By " + info.author());
            }
            PREVIEW.drawInspectorPreview(ImGui.getContentRegionAvailX());
            boolean schematic = previewPath.toLowerCase(Locale.ROOT).endsWith(".litematic");
            if (schematic) {
                if (Ui.button("Place in viewport", true, true, 0, null)) s.beginLibraryPlacement(previewPath);
                dev.vitruvius.editor.EditorUiTest.item(dev.vitruvius.editor.EditorUiTest.Target.PLACE_FIXTURE);
            }
            if (Ui.button("Place at the 3D cursor or view", false, true, 0, null)) {
                AssetPlacer.place(s, previewPath, s.placeBlock());
            }
        }
        Ui.endWindow();
    }
}
