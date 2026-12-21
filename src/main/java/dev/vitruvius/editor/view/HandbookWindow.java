package dev.vitruvius.editor.view;

import imgui.ImGui;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiKey;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImString;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Searchable handbook bundled with the mod. Render thread only. */
public final class HandbookWindow {
    private static final String POPUP = "Vitruvius Handbook";
    private static final String RESOURCE = "/assets/vitruvius/handbook.tsv";
    private static final ImString QUERY = new ImString(192);

    private record Page(String title, String slug, String body, String searchText) {}

    private static List<Page> pages;
    private static Page selected;
    private static String requestedSlug;
    private static boolean requested, open, focusSearch;

    private HandbookWindow() {}

    public static void open(String slug) {
        requested = true;
        requestedSlug = slug;
    }

    public static boolean ownsInput() {
        return requested || open;
    }

    public static void draw() {
        if (requested) {
            if (pages == null) pages = loadPages();
            selected = pages.stream().filter(page -> page.slug().equals(requestedSlug)).findFirst().orElse(null);
            QUERY.set("");
            focusSearch = selected == null;
            ImGui.openPopup(POPUP);
            requested = false;
        }
        open = ImGui.isPopupOpen(POPUP);
        if (!open) return;

        float scale = Ui.s();
        var viewport = ImGui.getMainViewport();
        float maxW = viewport.getSizeX() * .94f, maxH = viewport.getSizeY() * .94f;
        ImGui.setNextWindowSize(Math.min(680 * scale, maxW), Math.min(540 * scale, maxH), ImGuiCond.Appearing);
        ImGui.setNextWindowSizeConstraints(Math.min(280 * scale, maxW), Math.min(220 * scale, maxH), maxW, maxH);
        if (!ImGui.beginPopupModal(POPUP, null, ImGuiWindowFlags.NoSavedSettings)) return;
        if (ImGui.button("Close") || ImGui.isKeyPressed(ImGuiKey.Escape)) {
            ImGui.closeCurrentPopup();
            open = false;
        }
        if (selected == null) {
            drawIndex();
        } else {
            ImGui.sameLine();
            if (ImGui.button("All topics")) {
                selected = null;
                focusSearch = true;
            } else {
                drawPage();
            }
        }
        ImGui.endPopup();
    }

    private static void drawIndex() {
        if (pages.isEmpty()) {
            ImGui.textUnformatted("The bundled handbook could not be loaded.");
            return;
        }
        if (focusSearch) {
            ImGui.setKeyboardFocusHere();
            focusSearch = false;
        }
        ImGui.setNextItemWidth(-1);
        boolean changed = ImGui.inputTextWithHint("##handbook-query", "Search handbook topics…", QUERY);
        String query = QUERY.get().strip().toLowerCase(Locale.ROOT);
        if (ImGui.beginChild("##handbook-results", 0, 0, false)) {
            if (changed) ImGui.setScrollY(0);
            boolean found = false;
            for (Page page : pages) {
                if (!page.searchText().contains(query)) continue;
                found = true;
                ImGui.pushID(page.slug());
                if (ImGui.button(page.title(), -1, 0)) selected = page;
                ImGui.popID();
            }
            if (!found) ImGui.textUnformatted("No matching topics.");
        }
        ImGui.endChild();
    }

    private static void drawPage() {
        Ui.section(selected.title());
        if (ImGui.beginChild("##handbook-page-" + selected.slug(), 0, 0, false)) {
            ImGui.pushTextWrapPos(0);
            ImGui.textUnformatted(selected.body());
            ImGui.popTextWrapPos();
        }
        ImGui.endChild();
    }

    private static List<Page> loadPages() {
        var stream = HandbookWindow.class.getResourceAsStream(RESOURCE);
        if (stream == null) return List.of();
        var result = new ArrayList<Page>();
        try (var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] fields = line.split("\\t", 3);
                if (fields.length != 3 || fields[0].isBlank() || fields[1].isBlank() || fields[2].isBlank()) continue;
                String searchable = (fields[0] + " " + fields[1] + " " + fields[2]).toLowerCase(Locale.ROOT);
                result.add(new Page(fields[0], fields[1], fields[2].replace("\\n", "\n"), searchable));
            }
        } catch (IOException e) {
            return List.of();
        }
        return List.copyOf(result);
    }
}
