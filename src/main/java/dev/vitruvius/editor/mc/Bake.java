package dev.vitruvius.editor.mc;

import dev.vitruvius.editor.core.BakeParts;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.io.BakeLayout;
import dev.vitruvius.scene.BlockStateTransform;
import dev.vitruvius.schematic.BlockPaletteGrid;
import dev.vitruvius.schematic.Schematic;
import dev.vitruvius.schematic.SchematicCache;
import dev.vitruvius.schematic.SchematicIo;
import dev.vitruvius.schematic.SchematicRegion;
import dev.vitruvius.shape.mc.ShapeSaver;
import net.minecraft.nbt.CompoundTag;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/**
 * "Bake to one .litematic": merges parts into one {@link Schematic} with one sub-region per source
 * sub-region of every placed part (array copies included), placed by the part's world transform and relative to the
 * bake origin.
 */
public final class Bake {
    private Bake() {}

    public record Result(Path file, int regions, long blocks, int skippedParts, String error) {
        public boolean ok() {
            return error == null;
        }
    }

    private record Src(BakeParts.Part part, Schematic schematic, SchematicRegion region, String name) {}

    public static Result bake(List<BakeParts.Part> parts, Function<BakeParts.Part, Path> fileOf, Path outDir, String stem, String author) {
        Map<Path, Schematic> loaded = new HashMap<>();
        List<Src> srcs = new ArrayList<>();
        int skipped = 0;
        for (BakeParts.Part part : parts) {
            Path f = fileOf.apply(part);
            if (f == null || !Files.isRegularFile(f)) {
                skipped++;
                continue;
            }
            Path key = f.toAbsolutePath().normalize();
            Schematic s = loaded.computeIfAbsent(key, k -> SchematicCache.shared().getOrNull(k));
            if (s == null) {
                skipped++;
                continue;
            }
            Collection<SchematicRegion> regions = s.regions().values();
            for (SchematicRegion r : regions) {
                String name = part.label() + (regions.size() > 1 ? "/" + r.name() : "");
                srcs.add(new Src(part, s, r, name));
            }
        }
        if (srcs.isEmpty()) return new Result(null, 0, 0, skipped, "Nothing to bake: no readable schematic in the selection");

        List<BakeLayout.Source> sources = new ArrayList<>();
        for (Src s : srcs) {
            Box localBox = new Box(
                    new Vec3i(s.region.posX(), s.region.posY(), s.region.posZ()),
                    new Vec3i(s.region.posX() + s.region.sizeX(), s.region.posY() + s.region.sizeY(), s.region.posZ() + s.region.sizeZ()));
            sources.add(new BakeLayout.Source(s.name, localBox.transformed(s.part.world())));
        }
        BakeLayout.Plan plan = BakeLayout.plan(sources);

        Map<String, SchematicRegion> outRegions = new LinkedHashMap<>();
        long blocks = fillAll(srcs, plan, outRegions);
        loaded.clear();
        srcs.clear();

        long now = System.currentTimeMillis();
        Schematic out = new Schematic(stem, author, "", now, now, 0, 0, 0, outRegions);
        Path outFile = ShapeSaver.fileFor(outDir, stem);
        try {
            SchematicIo.writeLitematic(out, outFile);
            SchematicCache.shared().invalidate(outFile);
        } catch (Exception e) {
            return new Result(null, plan.regions().size(), blocks, skipped, "Writing the file failed: " + e.getMessage());
        }
        return new Result(outFile, plan.regions().size(), blocks, skipped, null);
    }

    private static final int BAKE_THREADS = Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors() - 1));
    private static final AtomicInteger THREAD_NUM = new AtomicInteger(1);
    private static final ExecutorService BAKE_POOL = Executors.newFixedThreadPool(BAKE_THREADS, r -> {
        Thread t = new Thread(r, "vitruvius-bake-" + THREAD_NUM.getAndIncrement());
        t.setDaemon(true);
        return t;
    });

    private static long fillAll(List<Src> srcs, BakeLayout.Plan plan, Map<String, SchematicRegion> outRegions) {
        List<BakeLayout.Region> regions = plan.regions();
        if (regions.size() <= 1) {
            long blocks = 0;
            for (BakeLayout.Region r : regions) {
                BuiltRegion built = fill(srcs.get(r.source()), r, plan.origin());
                outRegions.put(r.name(), built.region);
                blocks += built.count;
            }
            return blocks;
        }
        AtomicLong blocks = new AtomicLong();
        List<CompletableFuture<BuiltRegion>> futures = new ArrayList<>(regions.size());
        for (BakeLayout.Region r : regions) {
            Src s = srcs.get(r.source());
            futures.add(CompletableFuture.supplyAsync(() -> {
                BuiltRegion built = fill(s, r, plan.origin());
                blocks.addAndGet(built.count);
                return built;
            }, BAKE_POOL));
        }
        CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
        for (CompletableFuture<BuiltRegion> f : futures) {
            BuiltRegion built = f.join();
            outRegions.put(built.region.name(), built.region);
        }
        return blocks.get();
    }

    private record BuiltRegion(SchematicRegion region, long count) {}

    private static BuiltRegion fill(Src s, BakeLayout.Region r, Vec3i origin) {
        BlockPaletteGrid from = s.region.blocks();
        int dsx = r.size().x(), dsy = r.size().y(), dsz = r.size().z();
        BlockPaletteGrid.Builder builder = BlockPaletteGrid.builder(dsx, dsy, dsz);
        Transform t = s.part.world().canonical();
        long count = 0;
        for (int y = 0; y < from.sizeY(); y++) {
            for (int z = 0; z < from.sizeZ(); z++) {
                for (int x = 0; x < from.sizeX(); x++) {
                    String st = from.get(x, y, z);
                    if (BlockPaletteGrid.isAir(st)) continue;
                    Vec3i moved = t.apply(new Vec3i(s.region.posX() + x, s.region.posY() + y, s.region.posZ() + z));
                    int dx = moved.x() - origin.x() - r.pos().x();
                    int dy = moved.y() - origin.y() - r.pos().y();
                    int dz = moved.z() - origin.z() - r.pos().z();
                    if (dx < 0 || dy < 0 || dz < 0 || dx >= dsx || dy >= dsy || dz >= dsz) continue;
                    builder.set(dx, dy, dz, BlockStateTransform.transform(st, t.rot(), t.mirror()));
                    count++;
                }
            }
        }
        List<CompoundTag> bes = new ArrayList<>();
        for (CompoundTag be : s.region.blockEntities()) {
            Vec3i moved = t.apply(new Vec3i(
                    s.region.posX() + be.getIntOr("x", 0),
                    s.region.posY() + be.getIntOr("y", 0),
                    s.region.posZ() + be.getIntOr("z", 0)));
            int dx = moved.x() - origin.x() - r.pos().x();
            int dy = moved.y() - origin.y() - r.pos().y();
            int dz = moved.z() - origin.z() - r.pos().z();
            if (dx < 0 || dy < 0 || dz < 0 || dx >= dsx || dy >= dsy || dz >= dsz) continue;
            CompoundTag copy = be.copy();
            copy.putInt("x", dx);
            copy.putInt("y", dy);
            copy.putInt("z", dz);
            bes.add(copy);
        }
        SchematicRegion reg = new SchematicRegion(r.name(), r.pos().x(), r.pos().y(), r.pos().z(), builder.build(), bes, List.of());
        return new BuiltRegion(reg, count);
    }
}
