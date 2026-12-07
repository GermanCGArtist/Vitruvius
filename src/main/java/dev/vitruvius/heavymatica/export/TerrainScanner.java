package dev.vitruvius.heavymatica.export;

import dev.vitruvius.heavymatica.Heavymatica;
import dev.vitruvius.heavymatica.core.Box3i;
import dev.vitruvius.heavymatica.core.HeavymaticRegion;
import dev.vitruvius.heavymatica.manhattan.ManhattanBridge;
import dev.vitruvius.heavymatica.place.HeavymaticPlacement;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.FluidState;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Multi-threaded chunk-section terrain scan of placements.
 *
 * <p>On the client thread, snapshots the loaded {@link LevelChunkSection} arrays for the chunks intersecting the
 * placement's boxes, then scans them across a bounded worker pool skipping air-only sections in O(1). Results are
 * delivered on the client thread via {@code Minecraft.getInstance().execute}.
 */
public final class TerrainScanner {
    private static final int WORKER_THREADS = Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors() - 1));
    private static final AtomicInteger THREAD_NUM = new AtomicInteger(1);
    private static final ExecutorService POOL = Executors.newFixedThreadPool(WORKER_THREADS, r -> {
        Thread t = new Thread(r, "heavymatica-scan-" + THREAD_NUM.getAndIncrement());
        t.setDaemon(true);
        return t;
    });

    private static final Map<UUID, Scan> SCANS = new ConcurrentHashMap<>();

    private TerrainScanner() {}

    /** Starts (or restarts) the scan of a placement; {@code onDone} gets one RegionScan per region, in spec order. */
    public static void start(HeavymaticPlacement p, Consumer<List<RegionScan>> onDone) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) return;

        Scan prev = SCANS.remove(p.id());
        if (prev != null) prev.cancel();

        Scan scan = new Scan(p, level, mc, onDone);
        SCANS.put(p.id(), scan);
        scan.launch(mc);
    }

    public static boolean isScanning(HeavymaticPlacement p) {
        return SCANS.containsKey(p.id());
    }

    /** 0..1 while scanning, -1 otherwise. */
    public static float progress(HeavymaticPlacement p) {
        Scan s = SCANS.get(p.id());
        return s == null ? -1f : s.progress();
    }

    public static void cancelAll() {
        for (Scan s : SCANS.values()) s.cancel();
        SCANS.clear();
    }

    /** Kept for lifecycle compatibility; worker threads post results directly to the client thread. */
    public static void tick() {
        if (!SCANS.isEmpty() && Minecraft.getInstance().level == null) {
            cancelAll();
        }
    }

    // ---- chunk snapshot ----

    private record LevelSnapshot(
            int minY,
            int maxY,
            int minSectionY,
            int sectionCount,
            Map<Long, LevelChunkSection[]> chunks) {

        LevelChunkSection section(int cx, int sy, int cz) {
            int idx = sy - minSectionY;
            if (idx < 0 || idx >= sectionCount) return null;
            LevelChunkSection[] secs = chunks.get(chunkKey(cx, cz));
            return secs == null || idx >= secs.length ? null : secs[idx];
        }

        boolean hasChunk(int cx, int cz) {
            return chunks.containsKey(chunkKey(cx, cz));
        }
    }

    private static long chunkKey(int cx, int cz) {
        return ((long) cx & 0xFFFFFFFFL) | (((long) cz & 0xFFFFFFFFL) << 32);
    }

    private static LevelSnapshot snapshot(ClientLevel level, Minecraft mc, List<List<Box3i>> allRegionBoxes) {
        int minY = level.getMinY();
        int maxY = level.getMaxY();
        int minSectionY = level.getMinSectionY();
        int sectionCount = level.getSectionsCount();

        int centerCx = mc.player != null ? mc.player.chunkPosition().x() : 0;
        int centerCz = mc.player != null ? mc.player.chunkPosition().z() : 0;
        int range = Math.max(32, mc.options.getEffectiveRenderDistance() + 4);
        int clampMinCx = centerCx - range, clampMaxCx = centerCx + range;
        int clampMinCz = centerCz - range, clampMaxCz = centerCz + range;

        Map<Long, LevelChunkSection[]> chunks = new HashMap<>();
        for (List<Box3i> boxes : allRegionBoxes) {
            for (Box3i b : boxes) {
                int cMinX = Math.max(clampMinCx, (b.minX() - 1) >> 4);
                int cMaxX = Math.min(clampMaxCx, (b.maxX() + 1) >> 4);
                int cMinZ = Math.max(clampMinCz, (b.minZ() - 1) >> 4);
                int cMaxZ = Math.min(clampMaxCz, (b.maxZ() + 1) >> 4);
                for (int cz = cMinZ; cz <= cMaxZ; cz++) {
                    for (int cx = cMinX; cx <= cMaxX; cx++) {
                        long key = chunkKey(cx, cz);
                        if (chunks.containsKey(key)) continue;
                        if (!level.hasChunk(cx, cz)) continue;
                        LevelChunk chunk = level.getChunk(cx, cz);
                        chunks.put(key, chunk.getSections());
                    }
                }
            }
        }
        return new LevelSnapshot(minY, maxY, minSectionY, sectionCount, chunks);
    }

    // ---- one scan ----

    private static final class Scan {
        final UUID id;
        final Consumer<List<RegionScan>> onDone;
        final LevelSnapshot snap;
        final List<RegionTask> regions = new ArrayList<>();
        final long totalInside;
        final AtomicLong insideVisited = new AtomicLong();
        final AtomicBoolean cancelled = new AtomicBoolean(false);

        Scan(HeavymaticPlacement p, ClientLevel level, Minecraft mc, Consumer<List<RegionScan>> onDone) {
            this.id = p.id();
            this.onDone = onDone;

            List<ManhattanBridge.NamedBoxes> protectedAreas;
            try {
                protectedAreas = ManhattanBridge.protectedAreas();
            } catch (RuntimeException ex) {
                protectedAreas = List.of();
            }

            List<HeavymaticRegion> specRegions = p.spec().regions();
            List<List<Box3i>> allBoxes = new ArrayList<>(specRegions.size());
            long total = 0;
            for (HeavymaticRegion r : specRegions) {
                List<Box3i> boxes = p.worldBoxes(r.name());
                allBoxes.add(boxes);
                long vol = 0;
                for (Box3i b : boxes) vol += b.volume();
                total += vol;
                regions.add(new RegionTask(r.name(), boxes, protectedAreas, insideVisited, cancelled));
            }
            this.totalInside = total;
            this.snap = snapshot(level, mc, allBoxes);
        }

        void cancel() {
            cancelled.set(true);
        }

        float progress() {
            if (totalInside <= 0) return 0f;
            return Math.min(0.99f, (float) insideVisited.get() / totalInside);
        }

        void launch(Minecraft mc) {
            List<CompletableFuture<RegionScan>> futures = new ArrayList<>(regions.size());
            for (RegionTask rt : regions) {
                futures.add(CompletableFuture.supplyAsync(() -> rt.run(snap), POOL));
            }
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).whenComplete((v, err) -> {
                if (cancelled.get()) return;
                List<RegionScan> results = new ArrayList<>(futures.size());
                if (err == null) {
                    for (CompletableFuture<RegionScan> f : futures) results.add(f.join());
                } else {
                    Heavymatica.LOGGER.warn("terrain scan failed", err);
                }
                mc.execute(() -> {
                    if (cancelled.get()) return;
                    if (SCANS.get(id) == this) SCANS.remove(id);
                    if (err == null) {
                        try {
                            onDone.accept(results);
                        } catch (RuntimeException ex) {
                            Heavymatica.LOGGER.warn("export callback failed", ex);
                        }
                    }
                });
            });
        }
    }

    private static final class RegionTask {
        final String name;
        final List<Box3i> boxes;
        final List<String> overlaps = new ArrayList<>();
        final AtomicLong insideVisited;
        final AtomicBoolean cancelled;

        long total, scanned, water, lava, air, falling, lavaAdjacent;
        final Map<Block, long[]> counts = new HashMap<>();

        RegionTask(String name, List<Box3i> boxes, List<ManhattanBridge.NamedBoxes> protectedAreas,
                   AtomicLong insideVisited, AtomicBoolean cancelled) {
            this.name = name;
            this.boxes = boxes;
            this.insideVisited = insideVisited;
            this.cancelled = cancelled;
            for (Box3i b : boxes) this.total += b.volume();
            for (ManhattanBridge.NamedBoxes pa : protectedAreas) {
                if (intersectsAny(pa.boxes())) overlaps.add(pa.name());
            }
        }

        private boolean intersectsAny(List<Box3i> others) {
            for (Box3i a : boxes) for (Box3i o : others) if (a.intersects(o)) return true;
            return false;
        }

        private boolean insideRegion(int x, int y, int z) {
            if (boxes.size() > 64) return false;
            for (Box3i b : boxes) if (b.contains(x, y, z)) return true;
            return false;
        }

        RegionScan run(LevelSnapshot snap) {
            for (Box3i b : boxes) {
                if (cancelled.get()) break;
                scanInsideBox(snap, b);
                for (Box3i sb : BoxCursor.shellWithoutTop(b)) {
                    if (cancelled.get()) break;
                    scanEdgeBox(snap, sb, false);
                }
                if (!cancelled.get()) {
                    scanEdgeBox(snap, BoxCursor.above(b), true);
                }
            }
            Map<String, Long> byId = new HashMap<>();
            for (Map.Entry<Block, long[]> e : counts.entrySet()) {
                String id = BuiltInRegistries.BLOCK.getKey(e.getKey()).toString();
                if (id.startsWith("minecraft:")) id = id.substring("minecraft:".length());
                byId.merge(id, e.getValue()[0], Long::sum);
            }
            return new RegionScan(name, total, scanned, byId, water, lava, air, falling, lavaAdjacent, overlaps);
        }

        private void scanInsideBox(LevelSnapshot snap, Box3i b) {
            int cMinX = b.minX() >> 4, cMaxX = b.maxX() >> 4;
            int cMinZ = b.minZ() >> 4, cMaxZ = b.maxZ() >> 4;
            int sMinY = Math.max(snap.minSectionY, Math.max(b.minY(), snap.minY) >> 4);
            int sMaxY = Math.min(snap.minSectionY + snap.sectionCount - 1, Math.min(b.maxY(), snap.maxY) >> 4);

            for (int cz = cMinZ; cz <= cMaxZ; cz++) {
                int z0 = Math.max(b.minZ(), cz << 4) - (cz << 4);
                int z1 = Math.min(b.maxZ(), (cz << 4) + 15) - (cz << 4);
                for (int cx = cMinX; cx <= cMaxX; cx++) {
                    if (cancelled.get()) return;
                    int x0 = Math.max(b.minX(), cx << 4) - (cx << 4);
                    int x1 = Math.min(b.maxX(), (cx << 4) + 15) - (cx << 4);
                    long colArea = (long) (x1 - x0 + 1) * (z1 - z0 + 1);

                    if (!snap.hasChunk(cx, cz)) {
                        insideVisited.addAndGet(colArea * (b.maxY() - b.minY() + 1L));
                        continue;
                    }

                    // account for any part of the box outside build height as visited (unscanned)
                    int validYMin = Math.max(b.minY(), snap.minY);
                    int validYMax = Math.min(b.maxY(), snap.maxY);
                    int validH = validYMax >= validYMin ? (validYMax - validYMin + 1) : 0;
                    long outOfBoundsH = (b.maxY() - b.minY() + 1L) - validH;
                    if (outOfBoundsH > 0) insideVisited.addAndGet(colArea * outOfBoundsH);
                    if (validH == 0) continue;

                    for (int sy = sMinY; sy <= sMaxY; sy++) {
                        int y0 = Math.max(validYMin, sy << 4) - (sy << 4);
                        int y1 = Math.min(validYMax, (sy << 4) + 15) - (sy << 4);
                        long cellCount = colArea * (y1 - y0 + 1);
                        LevelChunkSection sec = snap.section(cx, sy, cz);
                        if (sec == null || sec.hasOnlyAir()) {
                            scanned += cellCount;
                            air += cellCount;
                            insideVisited.addAndGet(cellCount);
                            continue;
                        }
                        int baseWx = cx << 4, baseWy = sy << 4, baseWz = cz << 4;
                        for (int ly = y0; ly <= y1; ly++) {
                            int wy = baseWy + ly;
                            boolean boundaryY = wy == b.minY() || wy == b.maxY();
                            for (int lz = z0; lz <= z1; lz++) {
                                int wz = baseWz + lz;
                                boolean boundaryYZ = boundaryY || wz == b.minZ() || wz == b.maxZ();
                                for (int lx = x0; lx <= x1; lx++) {
                                    BlockState st = sec.getBlockState(lx, ly, lz);
                                    if (st.isAir()) {
                                        air++;
                                    } else {
                                        counts.computeIfAbsent(st.getBlock(), k -> new long[1])[0]++;
                                        FluidState fs = st.getFluidState();
                                        if (!fs.isEmpty()) {
                                            if (fs.is(FluidTags.WATER)) water++;
                                            else if (fs.is(FluidTags.LAVA)) lava++;
                                        }
                                        if (st.getBlock() instanceof FallingBlock
                                                && (boundaryYZ || (baseWx + lx) == b.minX() || (baseWx + lx) == b.maxX())) {
                                            falling++;
                                        }
                                    }
                                }
                            }
                        }
                        scanned += cellCount;
                        insideVisited.addAndGet(cellCount);
                    }
                }
            }
        }

        private void scanEdgeBox(LevelSnapshot snap, Box3i b, boolean checkFalling) {
            int validYMin = Math.max(b.minY(), snap.minY);
            int validYMax = Math.min(b.maxY(), snap.maxY);
            if (validYMax < validYMin) return;

            int cMinX = b.minX() >> 4, cMaxX = b.maxX() >> 4;
            int cMinZ = b.minZ() >> 4, cMaxZ = b.maxZ() >> 4;
            int sMinY = Math.max(snap.minSectionY, validYMin >> 4);
            int sMaxY = Math.min(snap.minSectionY + snap.sectionCount - 1, validYMax >> 4);

            for (int cz = cMinZ; cz <= cMaxZ; cz++) {
                int z0 = Math.max(b.minZ(), cz << 4) - (cz << 4);
                int z1 = Math.min(b.maxZ(), (cz << 4) + 15) - (cz << 4);
                for (int cx = cMinX; cx <= cMaxX; cx++) {
                    if (cancelled.get() || !snap.hasChunk(cx, cz)) continue;
                    int x0 = Math.max(b.minX(), cx << 4) - (cx << 4);
                    int x1 = Math.min(b.maxX(), (cx << 4) + 15) - (cx << 4);
                    for (int sy = sMinY; sy <= sMaxY; sy++) {
                        LevelChunkSection sec = snap.section(cx, sy, cz);
                        if (sec == null || sec.hasOnlyAir()) continue;
                        int y0 = Math.max(validYMin, sy << 4) - (sy << 4);
                        int y1 = Math.min(validYMax, (sy << 4) + 15) - (sy << 4);
                        int baseWx = cx << 4, baseWy = sy << 4, baseWz = cz << 4;
                        for (int ly = y0; ly <= y1; ly++) {
                            int wy = baseWy + ly;
                            for (int lz = z0; lz <= z1; lz++) {
                                int wz = baseWz + lz;
                                for (int lx = x0; lx <= x1; lx++) {
                                    int wx = baseWx + lx;
                                    if (insideRegion(wx, wy, wz)) continue;
                                    BlockState st = sec.getBlockState(lx, ly, lz);
                                    if (st.isAir()) continue;
                                    if (st.getFluidState().is(FluidTags.LAVA)) lavaAdjacent++;
                                    if (checkFalling && st.getBlock() instanceof FallingBlock) falling++;
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
