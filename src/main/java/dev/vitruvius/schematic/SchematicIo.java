package dev.vitruvius.schematic;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Unified schematic I/O dispatcher supporting {@code .litematic}, Sponge {@code .schem},
 * and Vanilla Structure {@code .nbt}.
 */
public final class SchematicIo {
    private SchematicIo() {}

    public static boolean isSupportedExtension(String filename) {
        if (filename == null) return false;
        String lower = filename.toLowerCase(Locale.ROOT);
        return lower.endsWith(".litematic") || lower.endsWith(".schem") || lower.endsWith(".nbt");
    }

    public static Schematic read(Path path) throws IOException {
        if (path == null) throw new IOException("Schematic path is null");
        String lower = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".litematic")) {
            return LitematicCodec.read(path);
        }
        if (lower.endsWith(".schem")) {
            return SpongeSchemCodec.read(path);
        }
        if (lower.endsWith(".nbt")) {
            return VanillaStructureCodec.read(path);
        }
        throw new IOException("Unsupported schematic format: " + path.getFileName());
    }

    public static void writeLitematic(Schematic schematic, Path path) throws IOException {
        LitematicCodec.write(schematic, path);
    }

    public static void writeSpongeSchem(Schematic schematic, Path path) throws IOException {
        SpongeSchemCodec.write(schematic, path);
    }
}
