package dev.vitruvius.shape.mc;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.mc.VitruviusPlacementPort;
import dev.vitruvius.schematic.Schematic;
import dev.vitruvius.schematic.SchematicCache;
import dev.vitruvius.schematic.SchematicIo;
import dev.vitruvius.shape.VoxelResult;
import net.minecraft.core.BlockPos;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Writes generated shapes as {@code .litematic} files and optionally places them into {@code LiveScene}. */
public final class ShapeSaver {
    private ShapeSaver() {}

    private static final String EXTENSION = ".litematic";

    public static Path root() {
        return dev.vitruvius.VitruviusPaths.schematicsDir();
    }

    public static String relative(Path folder) {
        Path root = root();
        Path f = folder.toAbsolutePath().normalize();
        return f.startsWith(root) ? root.relativize(f).toString().replace(File.separatorChar, '/') : "";
    }

    public static String display(Path folder) {
        String rel = relative(folder);
        return rel.isEmpty() ? "(schematics)" : "(schematics)/" + rel;
    }

    public static Path fileFor(String name) {
        return fileFor(root(), name);
    }

    public static Path fileFor(Path folder, String name) {
        String clean = sanitizeFileName(name == null ? "" : name.trim());
        if (clean.isEmpty()) clean = "shape";
        if (!clean.endsWith(EXTENSION)) clean += EXTENSION;
        return folder.resolve(clean).normalize();
    }

    private static String sanitizeFileName(String s) {
        return s.replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    public static String write(VoxelResult result, Path folder, String name) {
        return write(result, folder, name, null);
    }

    public static String write(VoxelResult result, Path folder, String name, String description) {
        if (name == null || name.isBlank()) return "Name is empty";
        Path dir = folder.toAbsolutePath().normalize();
        if (!dir.startsWith(root())) return "Folder is outside the schematics folder";
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            return "Cannot create folder: " + e.getMessage();
        }
        Path file = fileFor(dir, name);
        if (Files.exists(file)) return "File exists";
        Schematic schematic;
        try {
            schematic = ShapeSchematics.build(result, name.trim(), description);
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        try {
            SchematicIo.writeLitematic(schematic, file);
            SchematicCache.shared().invalidate(file);
        } catch (IOException e) {
            return "Write failed: " + e.getMessage();
        }
        return null;
    }

    public static String save(VoxelResult result, String name, BlockPos origin, boolean overwrite) {
        return save(result, root(), name, origin, overwrite);
    }

    public static String save(VoxelResult result, Path folder, String name, BlockPos origin, boolean overwrite) {
        if (name == null || name.isBlank()) return "Name is empty";
        Path dir = folder.toAbsolutePath().normalize();
        if (!dir.startsWith(root())) return "Folder is outside the schematics folder";
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            return "Cannot create folder: " + e.getMessage();
        }
        Path file = fileFor(dir, name);
        if (Files.exists(file) && !overwrite) return "File exists";

        Schematic schematic;
        try {
            schematic = ShapeSchematics.build(result, name.trim());
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        try {
            SchematicIo.writeLitematic(schematic, file);
            SchematicCache.shared().invalidate(file);
        } catch (IOException e) {
            return "Write failed: " + e.getMessage();
        }

        String id = VitruviusPlacementPort.shared().create(
                file,
                new Vec3i(origin.getX(), origin.getY(), origin.getZ()),
                dev.vitruvius.editor.core.Rot.NONE,
                dev.vitruvius.editor.core.Mirror.NONE,
                name.trim(),
                true,
                true,
                null);
        return id == null ? "Could not load " + file.getFileName() : null;
    }
}
