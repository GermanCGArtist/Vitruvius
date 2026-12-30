package dev.vitruvius.editor.world;

import dev.vitruvius.editor.core.*;
import dev.vitruvius.editor.workbench.*;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import java.util.HashMap;
import java.util.List;
import static dev.vitruvius.editor.workbench.TerrainProfile.*;

/**
 * Samples natural Minecraft terrain from {@link ClientLevel} only — never from Vitruvius preview schematics.
 * Stores the assembly's {@code world.pos()} as {@code worldOrigin} so moving the instance marks the terrain stale.
 * Unloaded chunks are recorded as {@link TerrainProfile#UNKNOWN} unless an explicit fallback is supplied.
 */
public final class WorldTerrainSampler {
    public interface TerrainFallback { Column sample(Vec3i world); }

    public static TerrainProfile sample(ClientLevel level, Transform world, Curve curve, int radius, TerrainFallback fallback) {
        return sample(level, world, curve, radius, fallback, null);
    }

    public static TerrainProfile sample(
            ClientLevel level,
            Transform world,
            Curve curve,
            int radius,
            TerrainFallback fallback,
            Integer fallbackWorldY
    ) {
        var map = new HashMap<Long, Column>();
        var pos = new BlockPos.MutableBlockPos();
        if (curve.isOrthogonal()) {
            for (var s : AlignmentData.stations(curve, null, new AlignmentData.Settings())) {
                sampleSwath(level, world, pos, map, s.x(), s.z(), s.dx(), s.dz(), radius, fallback);
            }
        } else {
            for (var smp : curve.resample(1.0, 0.0, 200_000)) {
                var b = smp.block();
                int dx = Math.abs(smp.tangent().x()) >= Math.abs(smp.tangent().z()) ? 1 : 0;
                int dz = dx == 0 ? 1 : 0;
                sampleSwath(level, world, pos, map, b.x(), b.z(), dx, dz, radius, fallback);
            }
        }
        return new TerrainProfile(
                System.currentTimeMillis(),
                level.dimension().identifier().toString(),
                radius,
                1,
                map,
                world.pos(),
                fallbackWorldY
        );
    }

    /** Samples multiple curves (e.g. axes, loops, direct ramps) into one shared assembly-local terrain snapshot. */
    public static TerrainProfile sampleCurves(
            ClientLevel level,
            Transform world,
            List<Curve> curves,
            int radius,
            TerrainFallback fallback,
            Integer fallbackWorldY
    ) {
        var map = new HashMap<Long, Column>();
        var pos = new BlockPos.MutableBlockPos();
        for (var curve : curves) {
            if (curve == null || curve.points().isEmpty()) continue;
            if (curve.isOrthogonal()) {
                for (var s : AlignmentData.stations(curve, null, new AlignmentData.Settings())) {
                    sampleSwath(level, world, pos, map, s.x(), s.z(), s.dx(), s.dz(), radius, fallback);
                }
            } else {
                for (var smp : curve.resample(1.0, 0.0, 200_000)) {
                    var b = smp.block();
                    int dx = Math.abs(smp.tangent().x()) >= Math.abs(smp.tangent().z()) ? 1 : 0;
                    int dz = dx == 0 ? 1 : 0;
                    sampleSwath(level, world, pos, map, b.x(), b.z(), dx, dz, radius, fallback);
                }
            }
        }
        return new TerrainProfile(
                System.currentTimeMillis(),
                level.dimension().identifier().toString(),
                radius,
                1,
                map,
                world.pos(),
                fallbackWorldY
        );
    }

    private static void sampleSwath(
            ClientLevel level,
            Transform world,
            BlockPos.MutableBlockPos pos,
            HashMap<Long, Column> map,
            int cx,
            int cz,
            int dx,
            int dz,
            int radius,
            TerrainFallback fallback
    ) {
        for (int d = -radius; d <= radius; d++) {
            int x = cx - dz * d, z = cz + dx * d;
            long key = key(x, z);
            if (map.containsKey(key)) continue;
            var p = world.apply(new Vec3i(x, 0, z));
            if (!level.hasChunk(p.x() >> 4, p.z() >> 4)) {
                map.put(key, fallback == null ? UNKNOWN : fallback.sample(p));
                continue;
            }
            map.put(key, sampleColumn(level, pos, p));
        }
    }

    public static Column sampleColumn(ClientLevel level, BlockPos.MutableBlockPos pos, Vec3i worldBase) {
        int top = NONE, solid = NONE, water = NONE;
        int start = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, worldBase.x(), worldBase.z()) - 1;
        for (int y = start; y >= level.getMinY(); y--) {
            var state = level.getBlockState(pos.set(worldBase.x(), y, worldBase.z()));
            if (state.isAir()) continue;
            if (top == NONE) top = y - worldBase.y();
            if (state.getFluidState().is(FluidTags.WATER) && water == NONE) water = y - worldBase.y();
            if (state.is(BlockTags.LEAVES) || state.is(BlockTags.LOGS) || state.getCollisionShape(level, pos).isEmpty()) continue;
            solid = y - worldBase.y();
            break;
        }
        return new Column(top, solid, water, true);
    }
}
