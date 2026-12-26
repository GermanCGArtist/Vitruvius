package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.GraphEvaluator.Cell;
import dev.vitruvius.editor.workbench.GraphEvaluator.Geometry;

import java.util.List;
import java.util.Locale;
import java.util.function.LongConsumer;

/**
 * Pure Java voxel generator for {@code Op.STAIR_FLIGHT}: builds straight flights of stairs with optional
 * solid soffits and start/end landings, supporting both full blocks and directional {@code *_stairs}.
 */
public final class StairFlightGenerator {
    private StairFlightGenerator() {}

    public static final List<String> FACINGS = List.of("east", "south", "west", "north");

    /** Normalizes and validates {@code facing} ({@code north}, {@code south}, {@code east}, {@code west}; blank defaults to {@code east}). */
    public static String normalizeFacing(String facing) {
        if (facing == null || facing.isBlank()) return "east";
        String dir = facing.trim().toLowerCase(Locale.ROOT);
        if (!FACINGS.contains(dir))
            throw new IllegalArgumentException("Invalid stair direction '" + facing + "'; expected north, south, east or west");
        return dir;
    }

    /** Generates a stair flight into {@code out}, reserving the worst-case cell count from {@code budget}. */
    public static void generate(Geometry out, int steps, int width, String facing, boolean solidSoffit,
                                int landingStart, int landingEnd, String treadBlock, String fillBlock,
                                LongConsumer budget) {
        if (steps < 1) throw new IllegalArgumentException("Steps must be at least 1");
        if (width < 1) throw new IllegalArgumentException("Width must be at least 1");
        if (landingStart < 0 || landingEnd < 0) throw new IllegalArgumentException("Landing length cannot be negative");

        String dir = normalizeFacing(facing);
        if (treadBlock == null || treadBlock.isBlank() || BlockMask.air(treadBlock))
            throw new IllegalArgumentException("Stair flight requires a non-air tread block");

        String treadId = BlockPropertyOps.blockId(treadBlock);
        String treadState = treadId != null && treadId.endsWith("_stairs")
                ? BlockPropertyOps.applyHeadless(treadBlock, null, "facing=" + dir + ",half=bottom", true)
                : treadBlock.strip();

        String effectiveFill = fillBlock == null || fillBlock.isBlank() ? treadState : fillBlock.strip();
        boolean placeFill = !BlockMask.air(effectiveFill);

        int stepBaseY = landingStart > 0 ? 1 : 0;
        int topY = stepBaseY + steps - 1;
        long total = estimateCells(steps, width, solidSoffit, landingStart, landingEnd, stepBaseY, topY, placeFill);
        budget.accept(total);

        int fx, fz, sx, sz;
        switch (dir) {
            case "east" -> { fx = 1; fz = 0; sx = 0; sz = 1; }
            case "south" -> { fx = 0; fz = 1; sx = -1; sz = 0; }
            case "west" -> { fx = -1; fz = 0; sx = 0; sz = -1; }
            default -> { fx = 0; fz = -1; sx = 1; sz = 0; }
        }

        Cell treadCell = new Cell(treadState, null);
        Cell fillCell = placeFill ? new Cell(effectiveFill, null) : null;

        if (fillCell != null) {
            for (int u = 0; u < landingStart; u++) {
                for (int v = 0; v < width; v++) place(out, fx, fz, sx, sz, u, 0, v, fillCell);
            }
        }

        for (int i = 0; i < steps; i++) {
            int u = landingStart + i;
            int ty = stepBaseY + i;
            for (int v = 0; v < width; v++) {
                if (solidSoffit && fillCell != null) {
                    for (int y = 0; y < ty; y++) place(out, fx, fz, sx, sz, u, y, v, fillCell);
                }
                place(out, fx, fz, sx, sz, u, ty, v, treadCell);
            }
        }

        if (fillCell != null && landingEnd > 0) {
            int yStart = solidSoffit ? 0 : topY;
            for (int i = 0; i < landingEnd; i++) {
                int u = landingStart + steps + i;
                for (int y = yStart; y <= topY; y++) {
                    for (int v = 0; v < width; v++) place(out, fx, fz, sx, sz, u, y, v, fillCell);
                }
            }
        }
    }

    private static long estimateCells(int steps, int width, boolean solidSoffit, int landingStart, int landingEnd,
                                      int stepBaseY, int topY, boolean placeFill) {
        try {
            long perWidth = steps;
            if (placeFill) {
                perWidth = Math.addExact(perWidth, landingStart);
                if (solidSoffit) {
                    long soffitPerStep = (long) steps * (steps - 1L) / 2L + (long) stepBaseY * steps;
                    perWidth = Math.addExact(perWidth, soffitPerStep);
                    perWidth = Math.addExact(perWidth, Math.multiplyExact((long) landingEnd, topY + 1L));
                } else {
                    perWidth = Math.addExact(perWidth, landingEnd);
                }
            }
            return Math.multiplyExact(perWidth, width);
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("Assembly exceeds evaluation budget");
        }
    }

    private static void place(Geometry out, int fx, int fz, int sx, int sz, int u, int y, int v, Cell cell) {
        out.put(new Vec3i(fx * u + sx * v, y, fz * u + sz * v), cell);
    }
}
