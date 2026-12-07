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
import dev.vitruvius.scene.LiveScene;
import dev.vitruvius.schematic.BlockPaletteGrid;
import dev.vitruvius.schematic.Schematic;
import dev.vitruvius.schematic.SchematicCache;
import dev.vitruvius.schematic.SchematicIo;
import dev.vitruvius.schematic.SchematicRegion;
import dev.vitruvius.shape.mc.BlockParsing;
import dev.vitruvius.shape.mc.ShapeSaver;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

    /** Writes the file; does not change the scene. */
    public static Result save(EditorSession s, ExternalNode n) {
        JsonObject data = n.data();
        List<Box> boxes = worldBoxes(s, n);
        if (boxes.isEmpty()) return Result.fail("The capture has no boxes");
        String name = CaptureData.str(data, CaptureData.NAME, "Capture").strip();
        if (name.isEmpty()) name = n.name().isBlank() ? "Capture" : n.name();
        boolean fromSchematic = CaptureData.SOURCE_SCHEMATIC.equals(CaptureData.str(data, CaptureData.SOURCE, CaptureData.SOURCE_WORLD));
        Minecraft mc = Minecraft.getInstance();
        Level level = fromSchematic ? null : mc.level;
        if (!fromSchematic && level == null) return Result.fail("Not in a world");
        String author = CaptureData.str(data, CaptureData.AUTHOR, "");
        if (author.isBlank() && mc.player != null) author = mc.player.getName().getString();
        String desc = CaptureData.str(data, CaptureData.DESCRIPTION, "");

        Vec3i origin = min(boxes);
        Map<String, SchematicRegion> regions = new LinkedHashMap<>();
        int idx = 1;
        for (Box b : boxes) {
            Vec3i lo = b.min();
            Vec3i sz = b.size();
            String regName = boxes.size() == 1 ? name : name + " " + idx;
            idx++;
            BlockPaletteGrid.Builder builder = BlockPaletteGrid.builder(sz.x(), sz.y(), sz.z());
            List<CompoundTag> blockEntities = new ArrayList<>();
            BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
            for (int y = 0; y < sz.y(); y++) {
                for (int z = 0; z < sz.z(); z++) {
                    for (int x = 0; x < sz.x(); x++) {
                        int wx = lo.x() + x;
                        int wy = lo.y() + y;
                        int wz = lo.z() + z;
                        if (fromSchematic) {
                            String st = LiveScene.shared().blockStateAt(wx, wy, wz);
                            if (!BlockPaletteGrid.isAir(st)) builder.set(x, y, z, st);
                        } else {
                            mpos.set(wx, wy, wz);
                            BlockState bs = level.getBlockState(mpos);
                            if (!bs.isAir()) {
                                builder.set(x, y, z, BlockParsing.format(bs));
                                BlockEntity be = level.getBlockEntity(mpos);
                                if (be != null) {
                                    CompoundTag tag = be.saveWithFullMetadata(level.registryAccess());
                                    tag.putInt("x", x);
                                    tag.putInt("y", y);
                                    tag.putInt("z", z);
                                    blockEntities.add(tag);
                                }
                            }
                        }
                    }
                }
            }
            regions.put(regName, new SchematicRegion(
                    regName,
                    lo.x() - origin.x(),
                    lo.y() - origin.y(),
                    lo.z() - origin.z(),
                    builder.build(),
                    blockEntities,
                    List.of()));
        }

        long now = System.currentTimeMillis();
        Schematic sch = new Schematic(name, author, desc, now, now, 0, 0, 0, regions);
        Path dir = s.schematicsDir().resolve(FOLDER);
        Path file = ShapeSaver.fileFor(dir, name);
        try {
            Files.createDirectories(dir);
            SchematicIo.writeLitematic(sch, file);
            SchematicCache.shared().invalidate(file);
        } catch (Exception e) {
            return Result.fail("Writing the file failed: " + e.getMessage());
        }
        String rel = s.schematicsDir().relativize(file).toString().replace('\\', '/');
        return new Result(file, rel, origin, null);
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

    /** Makes the capture's boxes Litematica's current area selection when Litematica is installed. */
    public static void pushToSelection(EditorSession s, ExternalNode n) {
        if (s == null) return;
        if (!net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("litematica")) {
            s.toast(ToastQueue.Level.INFO, "Litematica is not installed; use Save capture to write a .litematic directly");
            return;
        }
        List<Box> boxes = worldBoxes(s, n);
        if (boxes.isEmpty()) return;
        String name = CaptureData.str(n.data(), CaptureData.NAME, n.name());
        try {
            LitematicaSelectionPush.push(s, name, boxes);
        } catch (Throwable t) {
            s.toast(ToastQueue.Level.WARN, "Could not set Litematica's selection: " + t.getMessage());
        }
    }

    private static final class LitematicaSelectionPush {
        static void push(EditorSession s, String name, List<Box> boxes) {
            var sm = fi.dy.masa.litematica.data.DataManager.getSelectionManager();
            String id = sm.createNewSelection(fi.dy.masa.litematica.data.DataManager.getAreaSelectionsBaseDirectory(), name);
            var sel = id == null ? null : sm.getSelection(id);
            if (sel == null) {
                s.toast(ToastQueue.Level.WARN, "Litematica did not make a new area selection");
                return;
            }
            sel.removeAllSubRegionBoxes();
            int i = 1;
            for (Box b : boxes) {
                Vec3i lo = b.min(), hi = b.maxExclusive();
                sel.addSubRegionBox(new fi.dy.masa.litematica.selection.Box(
                        new BlockPos(lo.x(), lo.y(), lo.z()),
                        new BlockPos(hi.x() - 1, hi.y() - 1, hi.z() - 1),
                        boxes.size() == 1 ? name : name + " " + i++), false);
            }
            Vec3i o = min(boxes);
            sel.setExplicitOrigin(new BlockPos(o.x(), o.y(), o.z()));
            s.toast(ToastQueue.Level.INFO, "Litematica's area selection is now \"" + name + "\" (" + boxes.size() + (boxes.size() == 1 ? " box)" : " boxes)"));
        }
    }
}
