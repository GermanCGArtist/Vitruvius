package dev.vitruvius.editor.capture;

import com.google.gson.JsonObject;
import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.ExternalNode;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.ops.AddObject;
import dev.vitruvius.editor.ops.Command;
import dev.vitruvius.editor.ops.SetExternalData;
import dev.vitruvius.editor.ops.SetHidden;
import dev.vitruvius.editor.ui.ToastQueue;
import dev.vitruvius.shape.mc.ShapeSaver;
import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.schematic.LitematicaSchematic;
import fi.dy.masa.litematica.selection.AreaSelection;
import fi.dy.masa.litematica.world.SchematicWorldHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Saves a capture object the way Litematica's "Save schematic" does: its boxes become the sub-regions of an area
 * selection (the origin at the lowest corner of all of them) and {@code LitematicaSchematic.createFromWorld} reads the
 * blocks, from the world or from Litematica's schematic world. The file goes to {@code Captures/<name>.litematic} in
 * the schematics folder and is overwritten on the next save, so capturing again after building more is one click.
 */
public final class CaptureSaver {
    private CaptureSaver() {}

    /** A save: the file and its path relative to the schematics folder, or an error. */
    public record Result(Path file, String relPath, Vec3i origin, String error) {
        static Result fail(String why) {
            return new Result(null, null, null, why);
        }
    }

    public static final String FOLDER = "Captures";

    /** The capture's boxes in the world (its own transform and its parents'; array copies are not captured). */
    public static List<Box> worldBoxes(EditorSession s, ExternalNode n) {
        Transform w = s.scene().worldTransform(n);
        List<Box> out = new ArrayList<>();
        for (Box b : CaptureData.boxes(n.data())) out.add(b.transformed(w));
        return out;
    }

    private static Vec3i min(List<Box> boxes) {
        Box u = boxes.get(0);
        for (Box b : boxes) u = u.union(b);
        return u.min();
    }

    private static AreaSelection area(String name, List<Box> boxes) {
        AreaSelection area = new AreaSelection();
        area.setName(name);
        int i = 1;
        for (Box b : boxes) {
            Vec3i lo = b.min(), hi = b.maxExclusive();
            area.addSubRegionBox(new fi.dy.masa.litematica.selection.Box(new BlockPos(lo.x(), lo.y(), lo.z()),
                    new BlockPos(hi.x() - 1, hi.y() - 1, hi.z() - 1), boxes.size() == 1 ? name : name + " " + i), false);
            i++;
        }
        Vec3i o = min(boxes);
        area.setExplicitOrigin(new BlockPos(o.x(), o.y(), o.z()));
        return area;
    }

    /** Writes the file; does not change the scene. */
    public static Result save(EditorSession s, ExternalNode n) {
        JsonObject data = n.data();
        List<Box> boxes = worldBoxes(s, n);
        if (boxes.isEmpty()) return Result.fail("The capture has no boxes");
        String name = CaptureData.str(data, CaptureData.NAME, "Capture").strip();
        if (name.isEmpty()) name = n.name().isBlank() ? "Capture" : n.name();
        boolean fromSchematic = CaptureData.SOURCE_SCHEMATIC.equals(CaptureData.str(data, CaptureData.SOURCE, CaptureData.SOURCE_WORLD));
        Level level = fromSchematic ? SchematicWorldHandler.getSchematicWorld() : Minecraft.getInstance().level;
        if (level == null) return Result.fail(fromSchematic ? "Litematica's schematic world is not there" : "Not in a world");
        String author = CaptureData.str(data, CaptureData.AUTHOR, "");
        if (author.isBlank() && Minecraft.getInstance().player != null) author = Minecraft.getInstance().player.getName().getString();
        List<String> messages = new ArrayList<>();
        LitematicaSchematic sch;
        try {
            var info = new LitematicaSchematic.SchematicSaveInfo(false, false, !CaptureData.bool(data, CaptureData.ENTITIES, true), fromSchematic);
            sch = LitematicaSchematic.createFromWorld(level, area(name, boxes), info, author, messages::add);
        } catch (RuntimeException e) {
            return Result.fail("Litematica could not read the area: " + e.getMessage());
        }
        if (sch == null) return Result.fail(messages.isEmpty() ? "Litematica could not read the area" : String.join("; ", messages));
        String desc = CaptureData.str(data, CaptureData.DESCRIPTION, "");
        if (!desc.isBlank()) sch.getMetadata().setDescription(desc);
        Path dir = s.schematicsDir().resolve(FOLDER);
        try {
            Files.createDirectories(dir);
            if (!sch.writeToFile(dir, name, true)) return Result.fail("Writing the file failed");
        } catch (Exception e) {
            return Result.fail("Writing the file failed: " + e.getMessage());
        }
        Path file = ShapeSaver.fileFor(dir, name);
        String rel = s.schematicsDir().relativize(file).toString().replace('\\', '/');
        return new Result(file, rel, min(boxes), null);
    }

    /**
     * Saves and tells the user. With {@code replace} the new schematic is added as an object at the capture's place
     * (next to it in the tree) and the capture is hidden, in one undo step; capture again later by showing it.
     */
    public static void saveAndReport(EditorSession s, ExternalNode n, boolean replace) {
        if (s == null) return;
        Result r = save(s, n);
        if (r.error() != null) {
            s.toast(ToastQueue.Level.WARN, "Capture not saved: " + r.error());
            return;
        }
        JsonObject d = n.data().deepCopy();
        d.addProperty(CaptureData.LAST_FILE, r.relPath());
        List<Command> cs = new ArrayList<>();
        cs.add(new SetExternalData(n.id(), d));
        UUID added = null;
        if (replace) {
            Node parent = n.parent();
            AddObject add = new AddObject(parent.id(), -1, CaptureData.str(n.data(), CaptureData.NAME, n.name()), r.relPath(), r.origin());
            cs.add(add);
            cs.add(new SetHidden(List.of(n.id()), true));
            added = add.objectId();
        }
        if (!s.actions.transaction(replace ? "Capture and replace " + n.name() : "Save capture " + n.name(), cs)) return;
        if (added != null) s.selection.set(added);
        s.toast(ToastQueue.Level.INFO, "Saved " + r.relPath() + (replace ? "; the capture is hidden, show it to capture again" : ""));
    }

    /** Makes the capture's boxes Litematica's current area selection, for its own tools (paste, delete, fill). */
    public static void pushToSelection(EditorSession s, ExternalNode n) {
        if (s == null) return;
        List<Box> boxes = worldBoxes(s, n);
        if (boxes.isEmpty()) return;
        String name = CaptureData.str(n.data(), CaptureData.NAME, n.name());
        try {
            var sm = DataManager.getSelectionManager();
            String id = sm.createNewSelection(DataManager.getAreaSelectionsBaseDirectory(), name);
            AreaSelection sel = id == null ? null : sm.getSelection(id);
            if (sel == null) {
                s.toast(ToastQueue.Level.WARN, "Litematica did not make a new area selection");
                return;
            }
            AreaSelection made = area(name, boxes);
            sel.removeAllSubRegionBoxes();
            for (var b : made.getAllSubRegionBoxes()) sel.addSubRegionBox(b.copy(), false);
            sel.setExplicitOrigin(made.getExplicitOrigin());
            s.toast(ToastQueue.Level.INFO, "Litematica's area selection is now \"" + name + "\" (" + boxes.size() + (boxes.size() == 1 ? " box)" : " boxes)"));
        } catch (RuntimeException e) {
            s.toast(ToastQueue.Level.WARN, "Could not set Litematica's selection: " + e.getMessage());
        }
    }
}
