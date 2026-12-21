package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.assets.AssetBrowserWindow;
import dev.vitruvius.editor.assets.ThumbFile;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.view.Ui;
import imgui.ImGui;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class AssetLibraryPanel {
    private record Entry(Path file, String name, long revision) {}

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
            ImGui.textWrapped("Click the viewport to place the asset.");
            ImGui.sameLine();
            if (ImGui.smallButton("Cancel placement")) session.assetToPlace = null;
        }
        ImGui.setNextItemWidth(-1);
        ImGui.inputTextWithHint("##hda-filter", "Filter assets", search);
        if (System.nanoTime() >= refreshAt) {
            refreshAt = System.nanoTime() + 1_000_000_000L;
            readEntries(session);
        }
        if (!error.isBlank()) ImGui.textWrapped(error);
        else if (entries.isEmpty()) ImGui.textWrapped("Save an asset from the Assembly Creator to add it here.");
        String query = search.get().strip().toLowerCase(Locale.ROOT);
        var thumbnails = AssetBrowserWindow.cache(session);
        for (var entry : entries) {
            if (!entry.name().toLowerCase(Locale.ROOT).contains(query)) continue;
            ImGui.pushID(entry.file().toString());
            var image = thumbnails.remote(entry.file() + "#" + entry.revision(), () -> thumbnail(entry));
            long texture = thumbnails.texture(image);
            if (texture != 0) {
                float size = 38 * Ui.s();
                ImGui.image(texture, size, size);
                ImGui.sameLine();
            }
            ImGui.beginGroup();
            ImGui.textUnformatted(entry.name());
            if (ImGui.smallButton("Open in Creator")) session.workbench.openFile(entry.file());
            if (ImGui.smallButton("Place in viewport")) {
                session.assetPointOwner = null;
                session.assetPointControl = null;
                session.assetToPlace = entry.file();
                session.workspaces.request(dev.vitruvius.editor.view.Workspaces.Kind.LAYOUT);
                session.toast(dev.vitruvius.editor.ui.ToastQueue.Level.INFO, "Click the viewport to place " + entry.name());
            }
            ImGui.endGroup();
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
        refreshAt = 0;
    }

    private void readEntries(EditorSession session) {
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
            error = "";
        } catch (IOException e) {
            error = e.getMessage();
        }
        next.sort(java.util.Comparator.comparing(Entry::name, String.CASE_INSENSITIVE_ORDER));
        entries = List.copyOf(next);
    }

    private static ThumbFile.Thumb thumbnail(Entry entry) {
        Path preview = entry.file().resolveSibling(ProceduralAssets.PREVIEW);
        try {
            // Generated previews are small PNGs. Check dimensions before allocating the raster.
            if (Files.size(preview) > 2_000_000) return null;
            try (var input = javax.imageio.ImageIO.createImageInputStream(preview.toFile())) {
                if (input == null) return null;
                var reader = javax.imageio.ImageIO.getImageReadersByFormatName("png").next();
                try {
                    reader.setInput(input);
                    int w = reader.getWidth(0), h = reader.getHeight(0);
                    if (w < 1 || h < 1 || w > 384 || h > 384) return null;
                    var image = reader.read(0);
                    return new ThumbFile.Thumb(new ThumbFile.Info(entry.name(), "", "", 0, 0, 0, 0),
                            w, h, image.getRGB(0, 0, w, h, null, 0, w));
                } finally {
                    reader.dispose();
                }
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
