package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.assets.AssetBrowserWindow;
import dev.vitruvius.editor.assets.ThumbFile;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.view.Ui;
import dev.vitruvius.render.GhostPreviewCache;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.flag.ImGuiDragDropFlags;
import imgui.flag.ImGuiHoveredFlags;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class AssetLibraryPanel {
    private record Entry(Path file, String name, long revision) {}

    private static volatile Entry dragging;

    /** True while an HDA tile is being dragged from the Asset Library panel. */
    public static boolean isDragging() {
        return dragging != null;
    }

    /** File path currently being dragged from the Asset Library panel, or {@code null}. */
    public static Path draggingFile() {
        Entry d = dragging;
        return d == null ? null : d.file();
    }

    /** Cancels an active HDA drag without placing it. */
    public static void cancelDrag() {
        dragging = null;
    }

    /** World bounding box preview for an active HDA drag, or {@code null}. */
    public static Box dragGhost(EditorSession s) {
        Entry d = dragging;
        if (d == null || ImGui.isWindowHovered(ImGuiHoveredFlags.AnyWindow)) return null;
        Vec3i size = GhostPreviewCache.shared().knownSize(d.file());
        if (size == null) size = new Vec3i(1, 1, 1);
        return new Box(Vec3i.ZERO, size).transformed(s.activePlacementTransform(s.surfaceBlockAtCursor()));
    }

    /** Completes an active HDA drag when the mouse button is released (safe across workspace switches). */
    public static void tickDrag(EditorSession s) {
        Entry d = dragging;
        if (d == null || ImGui.isMouseDown(0)) return;
        dragging = null;
        if (ImGui.isWindowHovered(ImGuiHoveredFlags.AnyWindow)) return;
        var transform = s.activePlacementTransform(s.surfaceBlockAtCursor());
        boolean placed = s.placeAsset(d.file(), transform.pos(), transform);
        if (!placed && s.scene().activeProject() == null) {
            s.assetToPlace = d.file();
            s.needProjectForAssetPopup = true;
        }
    }

    private boolean server;
    private List<Entry> entries = List.of();
    private long refreshAt;
    private String error = "";
    private final imgui.type.ImString search = new imgui.type.ImString(128);

    public void draw(EditorSession session, boolean authoring) {
        if (ImGui.radioButton("Local##hda", !server)) switchLibrary(false);
        ImGui.sameLine();
        if (ImGui.radioButton("Liskov##hda", server)) {
            switchLibrary(true);
            ProceduralAssets.downloadServerAssets();
        }
        if (server) {
            ImGui.sameLine();
            if (ImGui.smallButton("Refresh##hda")) {
                ProceduralAssets.downloadServerAssets();
                refresh();
            }
            if (!dev.vitruvius.editor.sync.LiskovShare.get().connected()) {
                ImGui.textWrapped("Connect to Liskov to browse server assets.");
                return;
            }
        }
        if (!authoring && session.assetToPlace != null) {
            ImGui.textWrapped("Click the viewport to place the asset (R rotate · M mirror · Esc cancel).");
            ImGui.sameLine();
            if (ImGui.smallButton("Cancel placement")) session.assetToPlace = null;
        }
        ImGui.setNextItemWidth(-1);
        ImGui.inputTextWithHint("##hda-filter", "Filter assets", search);
        if (!server && ImGui.smallButton("Refresh##local")) refresh();
        var dir = ProceduralAssets.root(session,server);
        long stamp = dir == null ? -1 : dir.toFile().lastModified();
        if (refreshAt != stamp) {
            refreshAt = stamp;
            boolean remote = server;
            scan = java.util.concurrent.CompletableFuture.supplyAsync(() -> readEntries(session,remote));
        }
        if (scan != null && scan.isDone()) {
            var result = scan.join();
            entries = result.entries();
            error = result.error();
            scan = null;
        }
        if (!error.isBlank()) ImGui.textWrapped(error);
        else if (entries.isEmpty()) ImGui.textWrapped("Save an asset from the Assembly Creator to add it here.");
        String query = search.get().strip().toLowerCase(Locale.ROOT);
        var thumbnails = AssetBrowserWindow.cache(session);
        float sc = Ui.s();
        float thumbSize = 38 * sc;
        ImDrawList dl = ImGui.getWindowDrawList();
        for (var entry : entries) {
            if (!dev.vitruvius.editor.assets.CatalogUtils.matchesSearch(entry.name(), query)) continue;
            ImGui.pushID(entry.file().toString());
            var image = thumbnails.remote(entry.file() + "#" + entry.revision(), () -> thumbnail(entry));
            long texture = thumbnails.texture(image);

            float cardX = ImGui.getCursorScreenPosX();
            float cardY = ImGui.getCursorScreenPosY();
            float cardW = Math.max(thumbSize + 80 * sc, ImGui.getContentRegionAvailX());
            float rowH = Math.max(thumbSize, ImGui.getFontSize() + 8 * sc);
            ImGui.invisibleButton("##hda-tile", cardW, rowH);
            boolean hot = ImGui.isItemHovered();
            dl.addRectFilled(cardX, cardY, cardX + cardW, cardY + rowH,
                    Ui.c(hot ? dev.liskov.ui.theme.MubTheme.SURFACE : dev.liskov.ui.theme.MubTheme.BG, hot ? 0.9f : 0.45f), 0f);
            dl.addRect(cardX, cardY, cardX + cardW, cardY + rowH,
                    Ui.c(hot ? dev.liskov.ui.theme.MubTheme.ACCENT : dev.liskov.ui.theme.MubTheme.LINE), 0f, 0, 1f);
            float tx = cardX + 4 * sc;
            if (texture != 0) {
                float ty = cardY + (rowH - thumbSize) * 0.5f;
                dl.addImage(texture, tx, ty, tx + thumbSize, ty + thumbSize);
                tx += thumbSize + 6 * sc;
            }
            dl.addText(tx, cardY + (rowH - ImGui.getFontSize()) * 0.5f,
                    Ui.c(hot ? dev.liskov.ui.theme.MubTheme.FG : dev.liskov.ui.theme.MubTheme.DIM), entry.name());

            if (!authoring && ImGui.beginDragDropSource(ImGuiDragDropFlags.SourceNoHoldToOpenOthers)) {
                ImGui.setDragDropPayload("VIT_HDA", entry.file().toString());
                Vec3i known = GhostPreviewCache.shared().knownSize(entry.file());
                String dims = known != null ? "\n" + known.x() + "×" + known.y() + "×" + known.z() : "";
                ImGui.text("Place " + entry.name() + dims + "\nR rotate · M mirror · Esc cancel");
                ImGui.endDragDropSource();
                Entry prev = dragging;
                if (prev == null || !prev.file().equals(entry.file())) {
                    dragging = entry;
                    session.resetPlacementTransform();
                    GhostPreviewCache.shared().getOrRequest(entry.file());
                    if (session.workspaces.active() != dev.vitruvius.editor.view.Workspaces.Kind.LAYOUT) {
                        session.workspaces.request(dev.vitruvius.editor.view.Workspaces.Kind.LAYOUT);
                    }
                }
            }
            if (hot && !authoring) {
                Vec3i known = GhostPreviewCache.shared().knownSize(entry.file());
                var badge = dev.vitruvius.editor.assets.CatalogUtils.classifyBadge(session.schematicsDir(), entry.file(), server);
                String dims = known != null ? " (" + known.x() + "×" + known.y() + "×" + known.z() + ")" : "";
                String tip = dev.vitruvius.editor.assets.CatalogUtils.buildTooltip(
                        entry.name() + dims, entry.file().getFileName().toString(), badge, image == null ? null : image.failureReason())
                        + "\nDrag into the viewport to place (R rotate · M mirror · Esc cancel)";
                ImGui.setTooltip(tip);
            }

            if (ImGui.smallButton("Open in Creator")) session.workbench.openFile(entry.file());
            ImGui.sameLine();
            if (ImGui.smallButton("Place in viewport")) {
                session.assetPointOwner = null;
                session.assetPointControl = null;
                session.libraryAssetToPlace = null;
                session.resetPlacementTransform();
                session.assetToPlace = entry.file();
                GhostPreviewCache.shared().getOrRequest(entry.file());
                session.workspaces.request(dev.vitruvius.editor.view.Workspaces.Kind.LAYOUT);
                session.toast(dev.vitruvius.editor.ui.ToastQueue.Level.INFO, "Click the viewport to place " + entry.name());
            }
            ImGui.spacing();
            ImGui.popID();
        }
    }

    private void switchLibrary(boolean next) {
        if (server != next) {
            server = next;
            refresh();
        }
    }

    public void refresh() {
        refreshAt = Long.MIN_VALUE;
        entries = List.of();
    }

    private record Scan(List<Entry> entries,String error) {}
    private java.util.concurrent.CompletableFuture<Scan> scan;

    private static Scan readEntries(EditorSession session, boolean server) {
        var next = new ArrayList<Entry>();
        try {
            for (Path path : ProceduralAssets.list(session, server)) {
                try {
                    var definition = AssemblyIo.read(path);
                    var version = ProceduralAssets.version(definition);
                    if (version != null) next.add(new Entry(path, definition.name, version.revision()));
                } catch (IOException ignored) {
                    // A file can be replaced while Liskov downloads the next version.
                }
            }
        } catch (IOException | RuntimeException e) {
            return new Scan(List.of(),e.toString());
        }
        next.sort(java.util.Comparator.comparing(Entry::name, String.CASE_INSENSITIVE_ORDER));
        return new Scan(List.copyOf(next),"");
    }

    private static ThumbFile.Thumb thumbnail(Entry entry) {
        return thumbnail(entry.file());
    }

    public static dev.vitruvius.editor.assets.ThumbnailPolicy.ReadResult thumbnailResult(Path file) {
        if (file == null) return dev.vitruvius.editor.assets.ThumbnailPolicy.ReadResult.failure("Missing assembly path");
        String name = file.getFileName().toString();
        boolean isDedicated = name.equalsIgnoreCase(ProceduralAssets.DEFINITION);
        Path primary = name.length() > 5 && name.toLowerCase(Locale.ROOT).endsWith(".lasm")
                ? file.resolveSibling(name.substring(0, name.length() - 5) + ".png")
                : file.resolveSibling(name + ".png");
        String primaryErr = null;
        if (Files.isRegularFile(primary)) {
            var res = dev.vitruvius.editor.assets.ThumbnailPolicy.readPng(primary, name);
            if (res.ok()) return res;
            primaryErr = res.reason();
        }
        Path shared = file.resolveSibling(ProceduralAssets.PREVIEW);
        boolean allowShared = isDedicated || countLasmSiblings(file.getParent()) <= 1;
        if (Files.isRegularFile(shared)) {
            if (allowShared) {
                var res = dev.vitruvius.editor.assets.ThumbnailPolicy.readPng(shared, name);
                if (res.ok()) return res;
                return dev.vitruvius.editor.assets.ThumbnailPolicy.ReadResult.failure(
                        primaryErr != null ? primaryErr + "; fallback: " + res.reason() : res.reason());
            }
            return dev.vitruvius.editor.assets.ThumbnailPolicy.ReadResult.failure(
                    primaryErr != null ? primaryErr + "; shared preview.png not used for multiple loose assemblies"
                            : "Shared preview.png not used for multiple loose assemblies");
        }
        return dev.vitruvius.editor.assets.ThumbnailPolicy.ReadResult.failure(
                primaryErr != null ? primaryErr : "Missing preview PNG");
    }

    public static int countLasmSiblings(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) return 0;
        try (var stream = Files.list(dir)) {
            return (int) stream.filter(p -> Files.isRegularFile(p)
                    && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".lasm")).count();
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }

    public static ThumbFile.Thumb thumbnail(Path file) {
        return thumbnailResult(file).thumb();
    }
}
