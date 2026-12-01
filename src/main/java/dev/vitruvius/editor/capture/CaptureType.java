package dev.vitruvius.editor.capture;

import com.google.gson.JsonObject;
import dev.vitruvius.api.OverlayDrawer;
import dev.vitruvius.api.PropertyUi;
import dev.vitruvius.api.SceneObjectType;
import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.ExternalNode;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;

import java.util.List;

/**
 * Litematica's area selection as a scene object: one or more boxes (like sub-regions) that save the blocks inside
 * them as a {@code .litematic}. Built on the scene object API, so the boxes move, turn, parent and undo like any
 * object, and edit mode (E) drags their sides, pulls new boxes out with Shift and deletes them with X. The saving is
 * {@link CaptureSaver}; this class is the type: data, outline and the Properties section.
 */
public final class CaptureType implements SceneObjectType {
    public static final String ID = "vitruvius:capture";
    static final int COLOR = 0x5ec8f2;

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "Capture area";
    }

    @Override
    public JsonObject create() {
        return CaptureData.create();
    }

    @Override
    public Box bounds(JsonObject data) {
        return CaptureData.union(data);
    }

    @Override
    public void renderOutline(JsonObject data, Transform world, OverlayDrawer d, boolean selected) {
        List<Box> boxes = CaptureData.boxes(data);
        for (Box b : boxes) {
            Box w = b.transformed(world);
            d.box(w, COLOR, selected ? 1f : 0.7f, !selected);
            if (selected) d.fill(w, COLOR, 0.05f);
        }
        if (boxes.size() > 1) d.box(CaptureData.union(data).transformed(world), COLOR, 0.35f, true);
    }

    @Override
    public void drawProperties(JsonObject data, PropertyUi ui) {
        ui.section("Capture");
        List<Box> boxes = CaptureData.boxes(data);
        Box u = CaptureData.union(data);
        ui.note(boxes.size() + (boxes.size() == 1 ? " box, " : " boxes, ") + u.size().x() + " x " + u.size().y() + " x " + u.size().z()
                + ", " + CaptureData.volume(data) + " blocks of space. E edits the boxes (Shift + drag adds one).");
        String name = ui.textField("File name", CaptureData.str(data, CaptureData.NAME, "Capture"));
        String author = ui.textField("Author", CaptureData.str(data, CaptureData.AUTHOR, ""));
        String desc = ui.textField("Description", CaptureData.str(data, CaptureData.DESCRIPTION, ""));
        boolean ents = ui.checkbox("Entities", CaptureData.bool(data, CaptureData.ENTITIES, true));
        boolean fromSchematic = CaptureData.SOURCE_SCHEMATIC.equals(CaptureData.str(data, CaptureData.SOURCE, CaptureData.SOURCE_WORLD));
        int src = ui.combo("Read from", fromSchematic ? 1 : 0, "The world", "Schematic placements");
        data.addProperty(CaptureData.NAME, name);
        data.addProperty(CaptureData.AUTHOR, author);
        data.addProperty(CaptureData.DESCRIPTION, desc);
        data.addProperty(CaptureData.ENTITIES, ents);
        data.addProperty(CaptureData.SOURCE, src == 1 ? CaptureData.SOURCE_SCHEMATIC : CaptureData.SOURCE_WORLD);
        String last = CaptureData.str(data, CaptureData.LAST_FILE, "");
        if (!last.isEmpty()) ui.note("Last saved: " + last);
        ExternalNode node = activeCapture();
        if (node == null) return;
        if (ui.button("Save .litematic")) CaptureSaver.saveAndReport(EditorSession.get(), node, false);
        if (ui.button("Save and replace with the schematic")) CaptureSaver.saveAndReport(EditorSession.get(), node, true);
        if (ui.button("Push to Litematica's area selection")) CaptureSaver.pushToSelection(EditorSession.get(), node);
        ui.note("Only loaded chunks are read: fly over the area first if it is far away.");
    }

    /** The capture shown in Properties (the active object), or null. */
    private static ExternalNode activeCapture() {
        EditorSession s = EditorSession.get();
        if (s == null || s.selection.active() == null) return null;
        Node n = s.scene().byId(s.selection.active());
        return n instanceof ExternalNode x && ID.equals(x.typeId()) ? x : null;
    }

    // ---- edit mode: the boxes, one handle set each

    @Override
    public List<Box> editBoxes(JsonObject data) {
        return CaptureData.boxes(data);
    }

    @Override
    public int editColor(JsonObject data, int index) {
        return COLOR;
    }

    @Override
    public EditResult resizeBox(JsonObject data, int index, Box box) {
        JsonObject d = CaptureData.resize(data, index, box);
        return d == null ? null : new EditResult(d, Vec3i.ZERO);
    }

    @Override
    public EditResult addBox(JsonObject data, int from, Box box) {
        return new EditResult(CaptureData.add(data, box), Vec3i.ZERO);
    }

    @Override
    public EditResult removeBox(JsonObject data, int index) {
        JsonObject d = CaptureData.remove(data, index);
        return d == null ? null : new EditResult(d, Vec3i.ZERO);
    }
}
