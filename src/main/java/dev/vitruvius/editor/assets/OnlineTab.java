package dev.vitruvius.editor.assets;

import dev.liskov.ui.theme.MubTheme;
import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.assets.online.MinemevApi;
import dev.vitruvius.editor.assets.online.OnlineClient;
import dev.vitruvius.editor.view.EditorIcons;
import dev.vitruvius.editor.view.Ui;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.flag.ImGuiInputTextFlags;
import imgui.type.ImString;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * The Online tab of the asset browser: searches minemev.com, which also lists the posts of redenmc.com,
 * choculaterie.com and MCodex, and shows the results with their pictures. Minemev's download endpoint does not
 * answer, so a result opens its web page in the browser; a schematic downloaded there and put in the schematics
 * folder shows up under Local.
 */
public final class OnlineTab {
    private OnlineTab() {}

    private static final ImString QUERY = new ImString(96);
    private static final OnlineClient CLIENT = new OnlineClient();
    private static MinemevApi.Sort sort = MinemevApi.Sort.POPULAR;
    private static int page = 1;
    private static CompletableFuture<MinemevApi.Page> pending;
    private static MinemevApi.Page shown;
    private static String error;
    private static boolean started;

    /** Starts a search (also for the self-test). */
    public static void search(String query, MinemevApi.Sort order, int toPage) {
        QUERY.set(query == null ? "" : query);
        sort = order;
        page = Math.max(1, toPage);
        error = null;
        pending = CLIENT.search(QUERY.get(), sort, page);
        started = true;
    }

    /** The results shown now (null before the first answer), and the last error. */
    public static MinemevApi.Page shown() {
        poll();
        return shown;
    }

    public static String error() {
        poll();
        return error;
    }

    static ThumbnailCache.Entry thumbnail(ThumbnailCache c, MinemevApi.Result r) {
        return CLIENT.thumbnail(c, r);
    }

    /** For the self-test. */
    public static ThumbnailCache.Entry thumbnailForTest(ThumbnailCache c, MinemevApi.Result r) {
        return thumbnail(c, r);
    }

    private static void poll() {
        CompletableFuture<MinemevApi.Page> p = pending;
        if (p == null || !p.isDone()) return;
        pending = null;
        try {
            shown = p.join();
        } catch (RuntimeException e) {
            Throwable c = e.getCause() != null ? e.getCause() : e;
            error = c.getMessage();
        }
    }

    public static void draw(EditorSession s, float sc, float tile) {
        poll();
        if (!started) search("", sort, 1);
        float avail = ImGui.getContentRegionAvailX();
        ImGui.setNextItemWidth(Math.max(80 * sc, avail - 300 * sc));
        if (ImGui.inputTextWithHint("##oq", "Search minemev.com… (Enter)", QUERY, ImGuiInputTextFlags.EnterReturnsTrue)) search(QUERY.get(), sort, 1);
        ImGui.sameLine();
        ImGui.setNextItemWidth(140 * sc);
        if (ImGui.beginCombo("##osort", sort.label)) {
            for (MinemevApi.Sort o : MinemevApi.Sort.values()) if (ImGui.selectable(o.label, o == sort)) search(QUERY.get(), o, 1);
            ImGui.endCombo();
        }
        ImGui.sameLine();
        int total = shown == null ? 1 : shown.totalPages();
        if (Ui.button("<##oprev", false, page > 1 && pending == null, 0, null)) search(QUERY.get(), sort, page - 1);
        ImGui.sameLine();
        ImGui.text(page + " / " + total);
        ImGui.sameLine();
        if (Ui.button(">##onext", false, page < total && pending == null, 0, null)) search(QUERY.get(), sort, page + 1);

        ImGui.beginChild("##ogrid", 0, -ImGui.getFrameHeightWithSpacing(), false);
        if (pending != null) {
            EditorIcons.spinner(ImGui.getWindowDrawList(), ImGui.getCursorScreenPosX() + 12 * sc, ImGui.getCursorScreenPosY() + 12 * sc, 8 * sc,
                    Ui.c(MubTheme.DIM), ImGui.getTime());
            ImGui.dummy(24 * sc, 24 * sc);
        } else if (error != null) {
            ImGui.textColored(Ui.c(MubTheme.ERR), "Search failed: " + error);
        } else if (shown != null && shown.results().isEmpty()) {
            ImGui.textColored(Ui.c(MubTheme.DIM), "Nothing found");
        } else if (shown != null) {
            grid(s, sc, tile, shown.results());
        }
        ImGui.endChild();
        ImGui.textColored(Ui.c(MubTheme.DIM), "Results from minemev.com (with redenmc, choculaterie, MCodex). Click a result to open its page; "
                + "save the schematic into the schematics folder and it appears under Local.");
    }

    private static void grid(EditorSession s, float sc, float tile, List<MinemevApi.Result> results) {
        ThumbnailCache c = AssetBrowserWindow.cache(s);
        float pad = 8 * sc, fh = ImGui.getFontSize();
        int cols = Math.max(1, (int) ((ImGui.getContentRegionAvailX() + pad) / (tile + pad)));
        ImDrawList dl = ImGui.getWindowDrawList();
        for (int i = 0; i < results.size(); i++) {
            MinemevApi.Result r = results.get(i);
            if (i % cols != 0) ImGui.sameLine(0, pad);
            ImGui.pushID(i);
            float x = ImGui.getCursorScreenPosX(), y = ImGui.getCursorScreenPosY();
            boolean clicked = ImGui.invisibleButton("##otile", tile, tile + 2 * fh + 6 * sc);
            boolean hot = ImGui.isItemHovered();
            ThumbnailCache.Entry e = ImGui.isItemVisible() ? thumbnail(c, r) : null;
            dl.addRectFilled(x, y, x + tile, y + tile, Ui.c(hot ? MubTheme.SURFACE : MubTheme.BG, 0.9f), 0f);
            if (e != null && e.ready()) {
                long tex = c.texture(e);
                if (tex != 0) dl.addImage(tex, x, y, x + tile, y + tile);
            } else if (e != null && !e.failed()) {
                EditorIcons.spinner(dl, x + tile * 0.5f, y + tile * 0.5f, tile * 0.12f, Ui.c(MubTheme.DIM), ImGui.getTime());
            } else {
                EditorIcons.draw(dl, "object", x + tile * 0.5f, y + tile * 0.5f, tile * 0.2f, Ui.c(MubTheme.GUTTER));
            }
            dl.addRect(x, y, x + tile, y + tile, Ui.c(hot ? MubTheme.ACCENT : MubTheme.LINE), 0f, 0, 1f);
            dl.pushClipRect(x, y + tile, x + tile, y + tile + 2 * fh + 6 * sc, true);
            dl.addText(x + 2 * sc, y + tile + 2 * sc, Ui.c(hot ? MubTheme.FG : MubTheme.DIM), r.name());
            dl.addText(x + 2 * sc, y + tile + fh + 4 * sc, Ui.c(MubTheme.GUTTER), MinemevApi.vendorLabel(r.vendor()) + " · " + r.downloads() + " ↓");
            dl.popClipRect();
            if (hot) {
                String versions = r.versions().isEmpty() ? "" : "\n" + String.join(", ", r.versions());
                ImGui.setTooltip(r.name() + (r.author().isBlank() ? "" : "\nby " + r.author()) + "\n" + MinemevApi.vendorLabel(r.vendor()) + ", "
                        + r.downloads() + " downloads" + versions + "\n\nClick to open its page in your browser");
            }
            if (clicked) open(s, r.pageUrl());
            ImGui.popID();
        }
    }

    private static void open(EditorSession s, String url) {
        try {
            com.mojang.blaze3d.Blaze3D.openUri(java.net.URI.create(url));
        } catch (RuntimeException e) {
            s.toast(dev.vitruvius.editor.ui.ToastQueue.Level.WARN, "Could not open " + url);
        }
    }
}
