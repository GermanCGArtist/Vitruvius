package dev.vitruvius.scene;

import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.schematic.BlockPaletteGrid;
import dev.vitruvius.schematic.LitematicCodec;
import dev.vitruvius.schematic.Schematic;
import dev.vitruvius.schematic.SchematicRegion;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * A {@code .litematic} and the origin to place it at, so another mod that builds from files (Manhattan) gets exactly
 * the blocks this scene shows for a placement.
 *
 * <p>Two things differ from "the source file at the placement's position":
 * <ul>
 * <li>Vitruvius moves a schematic's regions so its lowest corner is (0,0,0). A file whose regions start elsewhere
 *     (an area selected towards negative coordinates) therefore needs the origin moved back by that offset.
 * <li>Blocks cut by a Boolean, covered by an object further in front, or in a switched-off region, objects that live
 *     only in memory, and {@code .schem}/{@code .nbt} sources have no {@code .litematic} of their own: one is written.
 * </ul>
 */
public final class BuildFiles {
    private BuildFiles() {}

    /** @param derived whether the file was written for this placement instead of being its source file */
    public record Ref(Path file, Vec3i origin, boolean derived) {}

    /** Where a {@code .litematic} of this schematic has to be placed so its blocks land where {@code world} puts them. */
    public static Vec3i fileOrigin(Transform world, Schematic s) {
        return s == null ? world.pos() : world.apply(new Vec3i(-s.originX(), -s.originY(), -s.originZ()));
    }

    public static boolean isLitematic(Path file) {
        return file != null && file.getFileName() != null
                && file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".litematic");
    }

    /** Whether the source file may show other blocks than the scene does. Cheap; {@link #fileFor} looks at the blocks. */
    public static boolean mayDiffer(LivePlacement p, Iterable<LivePlacement> all) {
        if (!isLitematic(p.sourceFile()) || !p.disabledRegions().isEmpty() || !p.booleans().isEmpty()) return true;
        for (LivePlacement q : all) {
            if (q != p && q.isActive() && q.worldBox().intersect(p.worldBox()).isPresent()) return true;
        }
        return false;
    }

    /** The file and origin for one placement of the scene; writes a file into {@code cacheDir} when the source will not do. */
    public static Ref fileFor(LiveScene scene, LivePlacement p, Path cacheDir) throws IOException {
        ExportScene.requireNotDraft(p);
        if (!p.isActive() || !mayDiffer(p, scene.placements())) return plain(p.sourceFile(), p.schematic(), p.transform(), p.name(), cacheDir);
        Schematic s = p.schematic();
        BlockPaletteGrid.Builder grid = BlockPaletteGrid.builder(s.sizeX(), s.sizeY(), s.sizeZ());
        boolean changed = false;
        for (int y = 0; y < s.sizeY(); y++) {
            for (int z = 0; z < s.sizeZ(); z++) {
                for (int x = 0; x < s.sizeX(); x++) {
                    String full = s.blockAt(x, y, z);
                    if (BlockPaletteGrid.isAir(full)) continue;
                    Vec3i w = p.transform().apply(new Vec3i(x, y, z));
                    if (!shown(scene, p, w)) {
                        changed = true;
                        continue;
                    }
                    String local = p.disabledRegions().isEmpty() ? full : localBlock(p, x, y, z);
                    if (!local.equals(full)) changed = true;
                    grid.set(x, y, z, local);
                }
            }
        }
        if (!changed) return plain(p.sourceFile(), s, p.transform(), p.name(), cacheDir);
        SchematicRegion region = new SchematicRegion("Main", 0, 0, 0, grid.build(), java.util.List.of(), java.util.List.of());
        Schematic cut = new Schematic(p.name(), "Vitruvius", "", 0, 0, s.sizeX(), s.sizeY(), s.sizeZ(), Map.of("Main", region));
        return new Ref(write(cut, p.name(), cacheDir), p.transform().pos(), true);
    }

    /** The source file itself, or a {@code .litematic} copy of it when it is another format or exists only in memory. */
    public static Ref plain(Path file, Schematic s, Transform world, String name, Path cacheDir) throws IOException {
        Vec3i origin = fileOrigin(world, s);
        if (isLitematic(file)) return new Ref(file, origin, false);
        if (s == null) throw new IOException("the schematic cannot be read");
        Schematic stamped = new Schematic(s.name(), s.author(), s.description(), 0, 0, s.sizeX(), s.sizeY(), s.sizeZ(),
                s.regions(), s.originX(), s.originY(), s.originZ());
        return new Ref(write(stamped, name, cacheDir), origin, true);
    }

    /** Whether the scene shows this placement's own block at a world position (not cut, covered or switched off). */
    private static boolean shown(LiveScene scene, LivePlacement p, Vec3i w) {
        String own = p.rawBlockAt(w.x(), w.y(), w.z());
        return !BlockPaletteGrid.isAir(own) && own.equals(scene.evaluatedBlockAt(w.x(), w.y(), w.z()));
    }

    /** The blocks {@link #fileFor} would put in the file of an active placement, by block id. */
    public static Map<String, Long> shownBlocks(LiveScene scene, LivePlacement p) {
        Schematic s = p.schematic();
        Map<String, Long> out = new LinkedHashMap<>();
        for (int y = 0; y < s.sizeY(); y++) {
            for (int z = 0; z < s.sizeZ(); z++) {
                for (int x = 0; x < s.sizeX(); x++) {
                    String state = p.disabledRegions().isEmpty() ? s.blockAt(x, y, z) : localBlock(p, x, y, z);
                    if (BlockPaletteGrid.isAir(state) || !shown(scene, p, p.transform().apply(new Vec3i(x, y, z)))) continue;
                    int bracket = state.indexOf('[');
                    out.merge(bracket >= 0 ? state.substring(0, bracket) : state, 1L, Long::sum);
                }
            }
        }
        return out;
    }

    private static String localBlock(LivePlacement p, int x, int y, int z) {
        for (SchematicRegion r : p.schematic().regions().values()) {
            if (p.disabledRegions().contains(r.name())) continue;
            int lx = x - r.posX(), ly = y - r.posY(), lz = z - r.posZ();
            if (!r.blocks().inBounds(lx, ly, lz)) continue;
            String b = r.blocks().get(lx, ly, lz);
            if (!BlockPaletteGrid.isAir(b)) return b;
        }
        return BlockPaletteGrid.AIR;
    }

    /** Named by its content (timestamps are left at 0), so the same blocks always give the same file. */
    private static Path write(Schematic s, String name, Path cacheDir) throws IOException {
        if (cacheDir == null) throw new IOException("no folder for generated schematics");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        LitematicCodec.write(s, out);
        byte[] bytes = out.toByteArray();
        StringBuilder hash = new StringBuilder(16);
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(bytes);
            for (int i = 0; i < 8; i++) hash.append(String.format("%02x", d[i]));
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        String safe = (name == null ? "" : name).replaceAll("[^A-Za-z0-9._-]+", "_");
        if (safe.length() > 60) safe = safe.substring(0, 60);
        Path file = cacheDir.resolve(safe + "_" + hash + ".litematic");
        if (Files.isRegularFile(file) && Files.size(file) == bytes.length) return file;
        Files.createDirectories(cacheDir);
        Path tmp = Files.createTempFile(cacheDir, "build", ".tmp");
        try {
            Files.write(tmp, bytes);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
        return file;
    }
}
