package dev.vitruvius.editor.assets;

import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.ops.AddObject;
import dev.vitruvius.editor.ops.FileSystemPort;
import dev.vitruvius.editor.ui.ToastQueue;

import java.util.Locale;
import java.util.UUID;

/**
 * Puts a file of the schematics folder into the scene at a block: a {@code .litematic} becomes an object of the active
 * project (or Loose), a file type another mod registered (Heavymatica) is placed by that mod.
 */
public final class AssetPlacer {
    private AssetPlacer() {}

    /** Whether the browser offers the file: a schematic, or a file type another mod registered. */
    public static boolean placeable(String lowerName) {
        if (lowerName.endsWith(".lasm") || lowerName.endsWith(".litematic")) return true;
        for (var a : dev.vitruvius.api.VitruviusApi.assetTypes()) if (lowerName.endsWith(a.extension())) return true;
        return false;
    }

    public static dev.vitruvius.editor.ops.LinkAssembly link(UUID parent, String name, java.nio.file.Path base,
            java.nio.file.Path file, Transform transform) {
        return new dev.vitruvius.editor.ops.LinkAssembly(parent,-1,name,
                dev.vitruvius.editor.mc.LinkPaths.relativeLink(base,file),
                dev.vitruvius.editor.mc.LinkPaths.identity(file),transform);
    }

    /** Adds the file at the block and selects it. Returns the new object's id (null for other mods' files or a refusal). */
    public static UUID place(EditorSession s, String relPath, Vec3i at) {
        return place(s, relPath, Transform.IDENTITY.withPos(at));
    }

    public static UUID place(EditorSession s, String relPath, Transform transform) {
        Vec3i at = transform.pos();
        String lower = relPath.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".lasm")) {
            var file = s.schematicsDir().resolve(relPath).normalize();
            if (s.scene().activeProject() == null) {
                s.assetToPlace = file;
                s.needProjectForAssetPopup = true;
                return null;
            }
            return s.placeAsset(file, at, transform) ? s.selection.active() : null;
        }
        for (var a : dev.vitruvius.api.VitruviusApi.assetTypes()) {
            if (!lower.endsWith(a.extension())) continue;
            try {
                a.place().accept(s.schematicsDir().resolve(relPath).normalize(), new net.minecraft.core.BlockPos(at.x(), at.y(), at.z()));
                s.toast(ToastQueue.Level.INFO, "Placed \"" + FileSystemPort.nameOf(relPath) + "\" (" + a.label() + ")");
            } catch (RuntimeException e) {
                s.toast(ToastQueue.Level.WARN, "Could not place " + relPath + ": " + e.getMessage());
            }
            return null;
        }
        var scene = s.scene();
        UUID parent = scene.activeProject() != null ? scene.activeProject().id() : scene.loose().id();
        AddObject cmd = new AddObject(parent, -1, null, relPath, transform);
        if (!s.actions.execute(cmd)) return null;
        s.selection.set(cmd.objectId());
        Node n = scene.byId(cmd.objectId());
        if (n != null) s.tree.reveal(n);
        s.scrollToRow = cmd.objectId();
        return cmd.objectId();
    }
}
