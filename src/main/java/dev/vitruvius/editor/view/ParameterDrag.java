package dev.vitruvius.editor.view;

import com.google.gson.JsonElement;

/** One active ImGui drag. Forget abandoned widgets when their panel disappears. */
final class ParameterDrag {
    private String widget;
    private JsonElement pending;
    private int frame;

    JsonElement preview(String id, int now, JsonElement original) {
        if (now > frame + 1) widget = null;
        if (!id.equals(widget)) return original;
        frame = now;
        return pending;
    }

    JsonElement update(String id, int now, JsonElement edit, boolean active, boolean released) {
        if (edit != null) {
            widget = id;
            pending = edit;
            frame = now;
        }
        if (!id.equals(widget) || active) return null;
        widget = null;
        return released || edit != null ? pending : null;
    }
}
