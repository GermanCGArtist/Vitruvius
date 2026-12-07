package dev.vitruvius.shape.mc;

import dev.vitruvius.Compat;
import dev.vitruvius.schematic.BlockPaletteGrid;
import dev.vitruvius.schematic.Schematic;
import dev.vitruvius.schematic.SchematicRegion;
import dev.vitruvius.shape.VoxelResult;
import net.minecraft.world.level.block.state.BlockState;

import java.util.List;
import java.util.Map;

/**
 * Converts a {@link VoxelResult} into a standalone {@link Schematic}.
 */
public final class ShapeSchematics {
    private ShapeSchematics() {}

    static final String REGION = "Shape";

    public static Schematic build(VoxelResult r, String name) {
        return build(r, name, null);
    }

    public static Schematic build(VoxelResult r, String name, String description) {
        String[] states = validateStates(r);
        BlockPaletteGrid.Builder builder = BlockPaletteGrid.builder(r.sizeX(), r.sizeY(), r.sizeZ());
        short[] cells = r.cells();
        int i = 0;
        for (int y = 0; y < r.sizeY(); y++) {
            for (int z = 0; z < r.sizeZ(); z++) {
                for (int x = 0; x < r.sizeX(); x++, i++) {
                    if (cells[i] != 0) {
                        builder.set(x, y, z, states[cells[i] - 1]);
                    }
                }
            }
        }
        long now = System.currentTimeMillis();
        SchematicRegion region = new SchematicRegion(REGION, 0, 0, 0, builder.build(), List.of(), List.of());
        return new Schematic(
                name,
                Compat.playerName(),
                description == null ? "" : description,
                now,
                now,
                r.sizeX(),
                r.sizeY(),
                r.sizeZ(),
                Map.of(REGION, region));
    }

    private static String[] validateStates(VoxelResult r) {
        String[] out = new String[r.palette().size()];
        for (int i = 0; i < out.length; i++) {
            String entry = r.palette().get(i);
            BlockState parsed = BlockParsing.parse(entry);
            if (parsed == null) throw new IllegalArgumentException("Invalid block: " + entry);
            out[i] = entry;
        }
        return out;
    }
}
