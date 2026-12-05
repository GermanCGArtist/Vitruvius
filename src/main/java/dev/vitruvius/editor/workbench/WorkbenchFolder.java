package dev.vitruvius.editor.workbench;

import imgui.ImGui;
import imgui.flag.ImGuiSelectableFlags;
import imgui.type.ImString;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** A folder field with a directory browser. New paths are created by the writer on save. */
final class WorkbenchFolder {
    private final ImString field = new ImString(2048);
    private Path base, listed;
    private List<Path> folders = List.of();

    void set(Path folder) {
        base = folder.toAbsolutePath().normalize();
        field.set(base.toString());
        listed = null;
    }

    Path path() throws IOException {
        if (field.get().isBlank()) throw new IOException("Choose a folder");
        Path result = base.resolve(field.get().strip()).normalize();
        if (Files.exists(result) && !Files.isDirectory(result)) throw new IOException("Choose a folder, not a file");
        return result;
    }

    void draw(String label) {
        ImGui.pushID(label);
        ImGui.inputText(label, field);
        if (ImGui.button("Browse folders")) {
            listed = null;
            ImGui.openPopup("Directories");
        }
        if (ImGui.beginPopup("Directories")) {
            try {
                Path folder = path();
                ImGui.text(folder.toString());
                int keepOpen = ImGuiSelectableFlags.DontClosePopups;
                Path parent = folder.getParent();
                if (parent != null && ImGui.selectable(".. (parent folder)", false, keepOpen))
                    field.set(parent.toString());
                if (parent == null) for (Path root : folder.getFileSystem().getRootDirectories()) {
                    if (ImGui.selectable(root.toString(), false, keepOpen)) field.set(root.toString());
                }
                if (!folder.equals(listed)) {
                    folders = List.of();
                    if (Files.isDirectory(folder)) try (var entries = Files.list(folder)) {
                        folders = entries.filter(Files::isDirectory).sorted().toList();
                    }
                    listed = folder;
                }
                ImGui.beginChild("##dirs", 340, 170, true);
                for (Path child : folders) {
                    if (ImGui.selectable(child.getFileName().toString(), false, keepOpen)) field.set(child.toString());
                }
                ImGui.endChild();
            } catch (IOException | RuntimeException e) {
                ImGui.textWrapped(e.getMessage());
            }
            if (ImGui.button("Use this folder")) ImGui.closeCurrentPopup();
            ImGui.endPopup();
        }
        ImGui.popID();
    }
}
