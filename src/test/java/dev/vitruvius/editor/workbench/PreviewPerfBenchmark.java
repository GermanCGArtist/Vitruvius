package dev.vitruvius.editor.workbench;

import com.google.gson.*;
import com.sun.management.OperatingSystemMXBean;
import com.sun.management.ThreadMXBean;
import dev.vitruvius.editor.core.AssemblyNode;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.mc.LasmCache;

import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.stream.Stream;

/**
 * Repeatable headless procedural preview profiler required by the P1 plan.
 *
 * <p>Records commit, runtime, hardware, render settings, heap, fixture sizes/hashes, and sample counts.
 * Measures cold open separately from warm p50/p95 across >=30 warm edits, a 5-second 20 Hz curve drag
 * (100 edits), a no-op edit, two independent instances sharing one source, and memory/GC after 100 edits.
 *
 * <p>All measurements are headless CPU + disk I/O only. Live GL/Vulkan render-thread stalls and chunk
 * uploads are explicitly marked {@code N/A (HEADLESS_ONLY)}.
 */
public final class PreviewPerfBenchmark {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private static final class Config {
        Path outDir = Path.of("tmp", "bench", "baseline");
        String label = "baseline";
        int warmup = 3;
        int warmEdits = 30;
        int dragEdits = 100;
        double dragIntervalMs = 50.0;
        int memoryEdits = 100;
    }

    private record NodeHotspot(String id, String name, String op, double ownMs, int blocks) {}

    private record MetricRow(
            String label,
            String scenario,
            String mode,
            int warmup,
            int samples,
            double p50Ms,
            double p95Ms,
            double minMs,
            double maxMs,
            double releaseToFinalMs,
            int blocks,
            int parts,
            int blockingDiagnostics,
            double allocMbPerSample,
            long gcCountDelta,
            long gcTimeMsDelta,
            double heapUsedAfterMb,
            int queueDepthPeak,
            int coalescedEdits,
            int evalNodes,
            int regeneratedNodes,
            int cacheHits,
            double cacheHitRate,
            int diskWrites,
            long diskBytes,
            String renderThreadStallsMs,
            String chunkUploads,
            List<Double> rawMs,
            List<NodeHotspot> topNodes,
            String note
    ) {}

    public static void main(String[] args) throws Exception {
        Config cfg = parseArgs(args);
        Files.createDirectories(cfg.outDir);
        Path workDir = cfg.outDir.resolve("work");
        deleteRecursive(workDir);
        Files.createDirectories(workDir);

        Optional<TestFixtures.CloverFixture> cloverOpt = TestFixtures.copyCloverFlex(workDir);
        Path cloverDir = workDir.resolve("cache_clover");
        Path synthFile = TestFixtures.writeSyntheticHda(workDir.resolve("synthetic"), "synthetic_fork_bridge.lasm");
        Path archFile = TestFixtures.writeSmallArchHda(workDir.resolve("small_arch"), "small_arch.lasm");
        Files.createDirectories(cloverDir);

        System.out.println("=== Vitruvius PreviewPerfBenchmark [" + cfg.label + "] ===");
        System.out.println("Output: " + cfg.outDir.toAbsolutePath());
        System.out.println("Warmup=" + cfg.warmup + " WarmEdits=" + cfg.warmEdits
                + " DragEdits=" + cfg.dragEdits + " MemoryEdits=" + cfg.memoryEdits);

        JsonObject metadata = collectMetadata(cfg, cloverOpt, synthFile, archFile);
        List<MetricRow> rows = new ArrayList<>();

        if (cloverOpt.isPresent()) {
            TestFixtures.CloverFixture cf = cloverOpt.get();
            System.out.println("Fixture: " + cf.sourceLabel() + " (" + cf.lasmFile() + ")");
            Map<String, JsonElement> base = TestFixtures.copyOverrides(cf.overrides());
            TestFixtures.putInt(base, cf.nameToId(), "A94_Lanes", 3);
            TestFixtures.putInt(base, cf.nameToId(), "A99_Lanes", 2);
            TestFixtures.putInt(base, cf.nameToId(), "Layout_Only", 0);

            Map<String, JsonElement> draft = TestFixtures.copyOverrides(base);
            TestFixtures.putInt(draft, cf.nameToId(), "Layout_Only", 1);

            // 1. Cold open (separate from warm)
            log("[1/8] Cold open (uncached GraphEvaluator + SceneOutput)...");
            rows.add(measureColdEval(cfg, "clover_cold_eval", cf.lasmFile(), cf.assembly(), base,
                    "Cold open: fresh GraphEvaluator, no cache, no disk write"));
            rows.add(measureColdSceneOutput(cfg, "clover_cold_scene_output", cf.lasmFile(),
                    workDir.resolve("cold_io"), cf.assembly(), base,
                    "Cold open: full SceneOutput + splitBlocks + .litematic writes"));

            // 2. Warm no-op via LasmCache
            log("[2/8] Warm no-op (LasmCache)...");
            rows.add(measureLasmCacheNoop(cfg, "clover_warm_noop_lasm_cache", cf.lasmFile(),
                    workDir.resolve("noop_io"), base,
                    "LasmCache repeated lookup with identical overrides"));

            // 3. Warm full rebuilds (>=30 edits) via LasmCache (traces input->eval->split->disk write)
            log("[3/8] Warm edits (n=" + cfg.warmEdits + ") via LasmCache...");
            rows.add(measureWarmEditsLasmCache(cfg, "clover_warm_30_edits_lasm_cache", cf.lasmFile(),
                    workDir.resolve("warm30_io"), cf.nameToId(), base, cfg.warmEdits,
                    "Alternating ramp endpoint edits through LasmCache.parts() (full pipeline)"));

            // 4. Warm draft/layout-only feedback (>=30 edits) via GraphEvaluator + EvaluationCache
            log("[4/8] Warm draft edits (Layout_Only=1, n=" + cfg.warmEdits + ")...");
            rows.add(measureWarmDraftEdits(cfg, "clover_warm_30_draft_edits", cf.lasmFile(),
                    cf.assembly(), cf.nameToId(), draft, cfg.warmEdits,
                    "Layout_Only=1 alternating ramp edits (cached GraphEvaluator)"));

            // 5. 5-second 20 Hz curve drag (100 edits at 50 ms cadence) through LasmCache (single edit per tick)
            log("[5/8] 5s 20Hz curve drag (n=" + cfg.dragEdits + ")...");
            rows.add(measureCurveDragLasmCache(cfg, "clover_drag_5s_20hz_lasm_cache", cf.lasmFile(),
                    workDir.resolve("drag_io"), cf.assembly(), cf.nameToId(), base,
                    cfg.dragEdits, cfg.dragIntervalMs, false,
                    "100 curve edits at 20 Hz through LasmCache (full detail)"));
            rows.add(measureCurveDragLasmCache(cfg, "clover_drag_5s_20hz_draft_mode", cf.lasmFile(),
                    workDir.resolve("drag_draft_io"), cf.assembly(), cf.nameToId(), base,
                    cfg.dragEdits, cfg.dragIntervalMs, true,
                    "100 curve edits at 20 Hz with Layout_Only=1 draft + full rebuild on release"));

            // 6. Two independent instances sharing one source .lasm
            log("[6/8] Two independent instances sharing one source...");
            rows.add(measureTwoInstancesLasmCache(cfg, "clover_two_instances_lasm_cache", cf.lasmFile(),
                    workDir.resolve("two_inst_io"), cf.nameToId(), base,
                    "Two AssemblyNode instances sharing one CloverFlex.lasm via LasmCache"));

            // 7. Memory & GC after 100 edits
            log("[7/8] Memory/GC after " + cfg.memoryEdits + " edits...");
            rows.add(measureMemoryAfterEdits(cfg, "clover_memory_100_edits", cf.lasmFile(),
                    workDir.resolve("mem_io"), cf.nameToId(), base, cfg.memoryEdits,
                    "100 sequential edits through LasmCache; tracks heap after GC"));
        } else {
            System.out.println("CloverFlex not found; using synthetic HDA fallback.");
        }

        // 8. Small unrelated parametric arch HDA
        log("[8/8] Synthetic & small arch HDA scenarios...");
        AssemblyIo.Lasm synthAsm = AssemblyIo.read(synthFile);
        Map<String, String> synthNames = TestFixtures.mapInputNamesToIds(synthAsm.graph);
        Map<String, JsonElement> synthOv = new LinkedHashMap<>();
        synthOv.put(synthNames.get("Branch_Curve"), TestFixtures.syntheticCurveOverride());
        rows.add(measureWarmEditsLasmCache(cfg, "synthetic_warm_30_edits_lasm_cache", synthFile,
                workDir.resolve("synth_io"), synthNames, synthOv, cfg.warmEdits,
                "Synthetic two-strip fork+bridge HDA warm edits"));

        AssemblyIo.Lasm archAsm = AssemblyIo.read(archFile);
        Map<String, String> archNames = TestFixtures.mapInputNamesToIds(archAsm.graph);
        Map<String, JsonElement> archOv = new LinkedHashMap<>();
        TestFixtures.putInt(archOv, archNames, "Width", 12);
        TestFixtures.putInt(archOv, archNames, "Height", 8);
        rows.add(measureColdEval(cfg, "small_arch_cold_eval", archFile, archAsm, archOv,
                "Small unrelated parametric arch HDA (cold)"));
        rows.add(measureWarmEditsLasmCache(cfg, "small_arch_warm_30_edits_lasm_cache", archFile,
                workDir.resolve("arch_io"), archNames, archOv, cfg.warmEdits,
                "Small unrelated parametric arch HDA (warm edits)"));

        writeOutputs(cfg, metadata, rows);
        printTable(rows);
        System.out.println("\nRaw outputs written to: " + cfg.outDir.toAbsolutePath());
    }

    private static Config parseArgs(String[] args) {
        Config c = new Config();
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--out" -> c.outDir = Path.of(args[++i]);
                case "--label" -> c.label = args[++i];
                case "--warmup" -> c.warmup = Integer.parseInt(args[++i]);
                case "--warm-edits" -> c.warmEdits = Integer.parseInt(args[++i]);
                case "--drag-edits" -> c.dragEdits = Integer.parseInt(args[++i]);
                case "--memory-edits" -> c.memoryEdits = Integer.parseInt(args[++i]);
                default -> throw new IllegalArgumentException("Unknown arg: " + args[i]);
            }
        }
        return c;
    }

    private static MetricRow measureColdEval(Config cfg, String scenario, Path file, AssemblyIo.Lasm asm,
                                             Map<String, JsonElement> ov, String note) {
        long[] gc0 = gcSnapshot();
        long alloc0 = threadAllocatedBytes();
        long t0 = System.nanoTime();
        GraphEvaluator eval = new GraphEvaluator(asm.graph, new WorkbenchFiles(file.getParent()), ov);
        GraphEvaluator.Geometry g = eval.geometry(asm.graph.output);
        long t1 = System.nanoTime();
        long alloc1 = threadAllocatedBytes();
        long[] gc1 = gcSnapshot();
        double ms = (t1 - t0) / 1e6;
        int[] counts = countDeep(eval, asm.graph);
        return new MetricRow(cfg.label, scenario, "eval_cold", 0, 1,
                round2(ms), round2(ms), round2(ms), round2(ms), round2(ms),
                g.blocks.size(), g.groups.size(), countBlocking(g),
                round2(Math.max(0, alloc1 - alloc0) / (1024.0 * 1024.0)),
                gc1[0] - gc0[0], gc1[1] - gc0[1], round2(heapUsedMb()),
                0, 0, counts[0], counts[1], 0, 0.0, 0, 0L,
                "N/A (HEADLESS_ONLY)", "N/A (HEADLESS_ONLY)",
                List.of(round2(ms)), collectHotspots(eval, asm.graph, "", 10), note);
    }

    private static MetricRow measureColdSceneOutput(Config cfg, String scenario, Path file, Path outDir,
                                                    AssemblyIo.Lasm asm, Map<String, JsonElement> ov, String note) throws IOException {
        Files.createDirectories(outDir);
        long[] gc0 = gcSnapshot();
        long alloc0 = threadAllocatedBytes();
        long t0 = System.nanoTime();
        SceneOutput.Result r = SceneOutput.evaluate(file, outDir, asm, ov);
        long t1 = System.nanoTime();
        long alloc1 = threadAllocatedBytes();
        long[] gc1 = gcSnapshot();
        double ms = (t1 - t0) / 1e6;
        long[] io = countFilesAndBytes(outDir.resolve(".cache"));
        return new MetricRow(cfg.label, scenario, "scene_output_cold", 0, 1,
                round2(ms), round2(ms), round2(ms), round2(ms), round2(ms),
                r.blockCount(), r.parts().size(), 0,
                round2(Math.max(0, alloc1 - alloc0) / (1024.0 * 1024.0)),
                gc1[0] - gc0[0], gc1[1] - gc0[1], round2(heapUsedMb()),
                0, 0, 0, 0, 0, 0.0, (int) io[0], io[1],
                "N/A (HEADLESS_ONLY)", "N/A (HEADLESS_ONLY)",
                List.of(round2(ms)), List.of(), note);
    }

    private static MetricRow measureLasmCacheNoop(Config cfg, String scenario, Path file, Path outDir,
                                                  Map<String, JsonElement> base, String note) throws IOException {
        Files.createDirectories(outDir);
        LasmCache cache = new LasmCache();
        AssemblyNode inst = new AssemblyNode(UUID.nameUUIDFromBytes("noop-inst".getBytes(StandardCharsets.UTF_8)), "Noop");
        inst.setParamOverrides(base);
        cache.parts(file, outDir, inst);
        for (int i = 0; i < cfg.warmup; i++) cache.parts(file, outDir, inst);
        long[] gc0 = gcSnapshot();
        long alloc0 = threadAllocatedBytes();
        List<Double> times = new ArrayList<>();
        int samples = 30;
        for (int i = 0; i < samples; i++) {
            long t0 = System.nanoTime();
            cache.parts(file, outDir, inst);
            times.add(round2((System.nanoTime() - t0) / 1e6));
        }
        long alloc1 = threadAllocatedBytes();
        long[] gc1 = gcSnapshot();
        var meta = cache.metadata(file, inst);
        return new MetricRow(cfg.label, scenario, "lasm_cache_noop", cfg.warmup, samples,
                round2(pct(times, 0.5)), round2(pct(times, 0.95)), round2(min(times)), round2(max(times)), round2(pct(times, 0.5)),
                meta == null ? 0 : meta.blockCount(), 0, 0,
                round2(Math.max(0, alloc1 - alloc0) / (double) samples / (1024.0 * 1024.0)),
                gc1[0] - gc0[0], gc1[1] - gc0[1], round2(heapUsedMb()),
                0, 0, 0, 0, samples, 1.0, 0, 0L,
                "N/A (HEADLESS_ONLY)", "N/A (HEADLESS_ONLY)",
                times, List.of(), note);
    }

    private static MetricRow measureWarmEditsLasmCache(Config cfg, String scenario, Path file, Path outDir,
                                                       Map<String, String> nameToId, Map<String, JsonElement> base,
                                                       int editCount, String note) throws IOException {
        Files.createDirectories(outDir);
        LasmCache cache = new LasmCache();
        AssemblyNode inst = new AssemblyNode(UUID.nameUUIDFromBytes(scenario.getBytes(StandardCharsets.UTF_8)), "Warm");
        Map<String, JsonElement> cur = TestFixtures.copyOverrides(base);
        inst.setParamOverrides(cur);
        cache.parts(file, outDir, inst);

        // Pick an editable integer parameter generically
        String[] candidates = {"Direct_NW_A94_Merge", "Direct_SE_A94_Merge", "Fork_Offset", "Width"};
        List<String> editKeys = new ArrayList<>();
        for (String c : candidates) if (nameToId.containsKey(c)) editKeys.add(c);
        if (editKeys.isEmpty()) editKeys.addAll(nameToId.keySet().stream().limit(2).toList());

        for (int i = 0; i < cfg.warmup; i++) {
            String k = editKeys.get(i % editKeys.size());
            int v = (k.equals("Width") ? 8 + (i % 10) : ((i % 2 == 0) ? 1 : -1) * (1 + (i % 5)));
            TestFixtures.putInt(cur, nameToId, k, v);
            inst.setParamOverrides(cur);
            cache.parts(file, outDir, inst);
        }

        long[] gc0 = gcSnapshot();
        long alloc0 = threadAllocatedBytes();
        List<Double> times = new ArrayList<>(editCount);
        int writes = 0;
        long bytes = 0;
        int lastParts = 0;
        for (int i = 0; i < editCount; i++) {
            String k = editKeys.get(i % editKeys.size());
            int v = k.equals("Width") ? 6 + (i % 16) : ((i % 2 == 0) ? 1 : -1) * (1 + (i % 6));
            TestFixtures.putInt(cur, nameToId, k, v);
            inst.setParamOverrides(cur);
            long t0 = System.nanoTime();
            var parts = cache.parts(file, outDir, inst);
            times.add(round2((System.nanoTime() - t0) / 1e6));
            lastParts = parts == null ? 0 : parts.size();
        }
        long alloc1 = threadAllocatedBytes();
        long[] gc1 = gcSnapshot();
        long[] io = countFilesAndBytes(outDir.resolve(".cache"));
        writes = (int) io[0];
        bytes = io[1];
        var meta = cache.metadata(file, inst);
        return new MetricRow(cfg.label, scenario, "lasm_cache_warm_edit", cfg.warmup, editCount,
                round2(pct(times, 0.5)), round2(pct(times, 0.95)), round2(min(times)), round2(max(times)), round2(pct(times, 0.95)),
                meta == null ? 0 : meta.blockCount(), lastParts, 0,
                round2(Math.max(0, alloc1 - alloc0) / (double) editCount / (1024.0 * 1024.0)),
                gc1[0] - gc0[0], gc1[1] - gc0[1], round2(heapUsedMb()),
                0, 0, 0, 0, 0, 0.0, writes, bytes,
                "N/A (HEADLESS_ONLY)", "N/A (HEADLESS_ONLY)",
                times, List.of(), note + " (cacheDirTotalFiles=" + writes + ", bytes=" + bytes + ")");
    }

    private static MetricRow measureWarmDraftEdits(Config cfg, String scenario, Path file, AssemblyIo.Lasm asm,
                                                   Map<String, String> nameToId, Map<String, JsonElement> draftBase,
                                                   int editCount, String note) {
        EvaluationCache cache = new EvaluationCache();
        cache.keyedBy(file.getParent());
        WorkbenchFiles sources = new WorkbenchFiles(file.getParent());
        Map<String, JsonElement> cur = TestFixtures.copyOverrides(draftBase);
        for (int i = 0; i < cfg.warmup; i++) {
            TestFixtures.putInt(cur, nameToId, "Direct_NW_A94_Merge", (i % 7) - 3);
            new GraphEvaluator(asm.graph, sources, cur).cached(cache).geometry(asm.graph.output);
        }
        long[] gc0 = gcSnapshot();
        long alloc0 = threadAllocatedBytes();
        List<Double> times = new ArrayList<>(editCount);
        int totalNodes = 0, totalRegen = 0, totalHits = 0;
        GraphEvaluator.Geometry lastGeo = null;
        GraphEvaluator lastEval = null;
        for (int i = 0; i < editCount; i++) {
            String k = (i % 2 == 0) ? "Direct_NW_A94_Merge" : "Direct_SE_A94_Merge";
            TestFixtures.putInt(cur, nameToId, k, ((i % 2 == 0) ? 1 : -1) * (1 + (i % 6)));
            long t0 = System.nanoTime();
            GraphEvaluator ev = new GraphEvaluator(asm.graph, sources, cur).cached(cache);
            lastGeo = ev.geometry(asm.graph.output);
            times.add(round2((System.nanoTime() - t0) / 1e6));
            int[] c = countDeep(ev, asm.graph);
            totalNodes += c[0];
            totalRegen += c[1];
            totalHits += Math.max(0, c[0] - c[1]);
            lastEval = ev;
        }
        long alloc1 = threadAllocatedBytes();
        long[] gc1 = gcSnapshot();
        double hitRate = totalNodes == 0 ? 0.0 : round2((double) totalHits / totalNodes);
        return new MetricRow(cfg.label, scenario, "draft_eval_cached", cfg.warmup, editCount,
                round2(pct(times, 0.5)), round2(pct(times, 0.95)), round2(min(times)), round2(max(times)), round2(pct(times, 0.95)),
                lastGeo.blocks.size(), lastGeo.groups.size(), countBlocking(lastGeo),
                round2(Math.max(0, alloc1 - alloc0) / (double) editCount / (1024.0 * 1024.0)),
                gc1[0] - gc0[0], gc1[1] - gc0[1], round2(heapUsedMb()),
                0, 0, totalNodes / editCount, totalRegen / editCount, totalHits / editCount, hitRate,
                0, 0L, "N/A (HEADLESS_ONLY)", "N/A (HEADLESS_ONLY)",
                times, collectHotspots(lastEval, asm.graph, "", 10), note);
    }

    private static MetricRow measureCurveDragLasmCache(Config cfg, String scenario, Path file, Path outDir,
                                                       AssemblyIo.Lasm asm, Map<String, String> nameToId,
                                                       Map<String, JsonElement> base, int editCount,
                                                       double intervalMs, boolean draftFlag, String note) throws IOException {
        Files.createDirectories(outDir);
        LasmCache cache = new LasmCache();
        AssemblyNode inst = new AssemblyNode(UUID.nameUUIDFromBytes(scenario.getBytes(StandardCharsets.UTF_8)), "Drag");
        Map<String, JsonElement> cur = TestFixtures.copyOverrides(base);
        if (draftFlag) TestFixtures.putInt(cur, nameToId, "Layout_Only", 1);
        inst.setParamOverrides(cur);
        cache.parts(file, outDir, inst);

        String curveId = nameToId.get("Direct_NW");
        JsonObject origCurve = base.get(curveId).getAsJsonObject();

        long[] gc0 = gcSnapshot();
        long alloc0 = threadAllocatedBytes();
        List<Double> times = new ArrayList<>(editCount);
        double finishMs = 0.0;
        int peakQ = 0;
        int lastParts = 0;

        for (int i = 0; i < editCount; i++) {
            double arrivalMs = i * intervalMs;
            double startMs = Math.max(arrivalMs, finishMs);
            int q = (int) Math.max(0, Math.floor((startMs - arrivalMs) / intervalMs));
            if (q > peakQ) peakQ = q;
            Map<String, JsonElement> step = TestFixtures.copyOverrides(cur);
            step.put(curveId, perturbCurve(origCurve, i));
            inst.setParamOverrides(step);
            long t0 = System.nanoTime();
            var parts = cache.parts(file, outDir, inst);
            double ms = (System.nanoTime() - t0) / 1e6;
            times.add(round2(ms));
            finishMs = startMs + ms;
            lastParts = parts == null ? 0 : parts.size();
        }
        // Release: if draft mode was used, trigger full final rebuild
        double releaseToFinalMs = 0.0;
        if (draftFlag) {
            Map<String, JsonElement> finalOv = TestFixtures.copyOverrides(base);
            finalOv.put(curveId, perturbCurve(origCurve, editCount - 1));
            inst.setParamOverrides(finalOv);
            long t0 = System.nanoTime();
            var parts = cache.parts(file, outDir, inst);
            releaseToFinalMs = (System.nanoTime() - t0) / 1e6;
            lastParts = parts == null ? 0 : parts.size();
        } else {
            releaseToFinalMs = Math.max(0.0, finishMs - (editCount - 1) * intervalMs);
        }
        long alloc1 = threadAllocatedBytes();
        long[] gc1 = gcSnapshot();
        long[] io = countFilesAndBytes(outDir.resolve(".cache"));
        var meta = cache.metadata(file, inst);
        return new MetricRow(cfg.label, scenario, draftFlag ? "curve_drag_draft" : "curve_drag_full",
                1, editCount,
                round2(pct(times, 0.5)), round2(pct(times, 0.95)), round2(min(times)), round2(max(times)),
                round2(releaseToFinalMs),
                meta == null ? 0 : meta.blockCount(), lastParts, 0,
                round2(Math.max(0, alloc1 - alloc0) / (double) editCount / (1024.0 * 1024.0)),
                gc1[0] - gc0[0], gc1[1] - gc0[1], round2(heapUsedMb()),
                peakQ, 0, 0, 0, 0, 0.0, (int) io[0], io[1],
                "N/A (HEADLESS_ONLY)", "N/A (HEADLESS_ONLY)",
                times, List.of(), note);
    }

    private static MetricRow measureTwoInstancesLasmCache(Config cfg, String scenario, Path file, Path outDir,
                                                          Map<String, String> nameToId, Map<String, JsonElement> base,
                                                          String note) throws IOException {
        Files.createDirectories(outDir);
        LasmCache cache = new LasmCache();
        AssemblyNode a = new AssemblyNode(UUID.nameUUIDFromBytes("inst-a".getBytes(StandardCharsets.UTF_8)), "InstA");
        AssemblyNode b = new AssemblyNode(UUID.nameUUIDFromBytes("inst-b".getBytes(StandardCharsets.UTF_8)), "InstB");
        Map<String, JsonElement> ovA = TestFixtures.copyOverrides(base);
        Map<String, JsonElement> ovB = TestFixtures.copyOverrides(base);
        TestFixtures.putInt(ovB, nameToId, "Direct_SE_A94_Merge", 4);
        a.setParamOverrides(ovA);
        b.setParamOverrides(ovB);

        long[] gc0 = gcSnapshot();
        long alloc0 = threadAllocatedBytes();
        long t0 = System.nanoTime();
        var partsA = cache.parts(file, outDir, a);
        double msA = (System.nanoTime() - t0) / 1e6;
        long t1 = System.nanoTime();
        var partsB = cache.parts(file, outDir, b);
        double msB = (System.nanoTime() - t1) / 1e6;
        long alloc1 = threadAllocatedBytes();
        long[] gc1 = gcSnapshot();
        long[] io = countFilesAndBytes(outDir.resolve(".cache"));
        var metaB = cache.metadata(file, b);
        return new MetricRow(cfg.label, scenario, "two_instances_lasm_cache", 0, 2,
                round2(pct(List.of(msA, msB), 0.5)), round2(Math.max(msA, msB)),
                round2(Math.min(msA, msB)), round2(Math.max(msA, msB)), round2(msA + msB),
                metaB == null ? 0 : metaB.blockCount(), (partsA == null ? 0 : partsA.size()) + (partsB == null ? 0 : partsB.size()), 0,
                round2(Math.max(0, alloc1 - alloc0) / 2.0 / (1024.0 * 1024.0)),
                gc1[0] - gc0[0], gc1[1] - gc0[1], round2(heapUsedMb()),
                0, 0, 0, 0, 0, 0.0, (int) io[0], io[1],
                "N/A (HEADLESS_ONLY)", "N/A (HEADLESS_ONLY)",
                List.of(round2(msA), round2(msB)), List.of(), note);
    }

    private static MetricRow measureMemoryAfterEdits(Config cfg, String scenario, Path file, Path outDir,
                                                     Map<String, String> nameToId, Map<String, JsonElement> base,
                                                     int editCount, String note) throws IOException {
        Files.createDirectories(outDir);
        LasmCache cache = new LasmCache();
        AssemblyNode inst = new AssemblyNode(UUID.nameUUIDFromBytes("mem-inst".getBytes(StandardCharsets.UTF_8)), "Mem");
        Map<String, JsonElement> cur = TestFixtures.copyOverrides(base);
        inst.setParamOverrides(cur);
        cache.parts(file, outDir, inst);
        System.gc();
        double heapBefore = heapUsedMb();
        long[] gc0 = gcSnapshot();
        List<Double> times = new ArrayList<>(editCount);
        for (int i = 0; i < editCount; i++) {
            TestFixtures.putInt(cur, nameToId, (i % 2 == 0) ? "Direct_NW_A94_Merge" : "Direct_NE_A94_Split", (i % 13) - 6);
            inst.setParamOverrides(cur);
            long t0 = System.nanoTime();
            cache.parts(file, outDir, inst);
            times.add(round2((System.nanoTime() - t0) / 1e6));
        }
        long[] gc1 = gcSnapshot();
        System.gc();
        double heapAfter = heapUsedMb();
        var meta = cache.metadata(file, inst);
        return new MetricRow(cfg.label, scenario, "memory_100_edits", 1, editCount,
                round2(pct(times, 0.5)), round2(pct(times, 0.95)), round2(min(times)), round2(max(times)), round2(pct(times, 0.95)),
                meta == null ? 0 : meta.blockCount(), 0, 0,
                0.0, gc1[0] - gc0[0], gc1[1] - gc0[1], round2(heapAfter),
                0, 0, 0, 0, 0, 0.0, 0, 0L,
                "N/A (HEADLESS_ONLY)", "N/A (HEADLESS_ONLY)",
                times, List.of(), note + " (heapBeforeGcMb=" + round2(heapBefore) + ", heapAfterGcMb=" + round2(heapAfter)
                + ", deltaMb=" + round2(heapAfter - heapBefore) + ")");
    }

    private static JsonObject perturbCurve(JsonObject orig, int step) {
        JsonObject copy = orig.deepCopy();
        JsonArray pts = copy.getAsJsonArray("points");
        int mid = pts.size() / 2;
        JsonArray p = pts.get(mid).getAsJsonArray();
        double dx = Math.sin(step * 0.15) * 4.0;
        double dz = Math.cos(step * 0.15) * 4.0;
        p.set(0, new JsonPrimitive(Math.round((p.get(0).getAsDouble() + dx) * 100.0) / 100.0));
        p.set(2, new JsonPrimitive(Math.round((p.get(2).getAsDouble() + dz) * 100.0) / 100.0));
        return copy;
    }

    private static int[] countDeep(GraphEvaluator eval, AssemblyGraph graph) {
        int stats = eval.stats().size();
        int comp = eval.computed.size();
        for (AssemblyGraph.Node n : graph.nodes) {
            if (n.op == AssemblyGraph.Op.ASSEMBLY && n.assembly != null && eval.stats().containsKey(n.id)) {
                int[] sub = countDeep(eval.child(n), n.assembly);
                stats += sub[0];
                comp += sub[1];
            }
        }
        return new int[]{stats, comp};
    }

    private static List<NodeHotspot> collectHotspots(GraphEvaluator eval, AssemblyGraph graph, String prefix, int limit) {
        List<NodeHotspot> out = new ArrayList<>();
        collectHotspotsRec(eval, graph, prefix, out);
        out.sort(Comparator.comparingDouble(NodeHotspot::ownMs).reversed());
        return out.size() > limit ? List.copyOf(out.subList(0, limit)) : List.copyOf(out);
    }

    private static void collectHotspotsRec(GraphEvaluator eval, AssemblyGraph graph, String prefix, List<NodeHotspot> out) {
        for (var e : eval.stats().entrySet()) {
            AssemblyGraph.Node n = graph.find(e.getKey());
            var st = e.getValue();
            String label = prefix + (n != null && n.name != null ? n.name : e.getKey());
            out.add(new NodeHotspot(e.getKey(), label, n != null ? n.op.name() : "?", round2(st.nanos() / 1e6), st.blocks()));
            if (n != null && n.op == AssemblyGraph.Op.ASSEMBLY && n.assembly != null) {
                try { collectHotspotsRec(eval.child(n), n.assembly, label + "/", out); } catch (RuntimeException ignored) {}
            }
        }
    }

    private static int countBlocking(GraphEvaluator.Geometry g) {
        int c = 0;
        for (Diagnostic d : g.notes.diagnostics) if (d.blocks()) c++;
        return c;
    }

    private static JsonObject collectMetadata(Config cfg, Optional<TestFixtures.CloverFixture> cf, Path synth, Path arch) {
        JsonObject m = new JsonObject();
        m.addProperty("timestampUtc", Instant.now().toString());
        m.addProperty("label", cfg.label);
        m.addProperty("gitCommit", runCmd("git", "rev-parse", "HEAD"));
        m.addProperty("osName", System.getProperty("os.name"));
        m.addProperty("osVersion", System.getProperty("os.version"));
        m.addProperty("osArch", System.getProperty("os.arch"));
        m.addProperty("cpuCores", Runtime.getRuntime().availableProcessors());
        var os = ManagementFactory.getOperatingSystemMXBean();
        if (os instanceof OperatingSystemMXBean s) m.addProperty("totalMemMb", Math.round(s.getTotalMemorySize() / (1024.0 * 1024.0)));
        m.addProperty("jvmName", System.getProperty("java.vm.name"));
        m.addProperty("jvmVersion", System.getProperty("java.version"));
        JsonArray args = new JsonArray();
        for (String a : ManagementFactory.getRuntimeMXBean().getInputArguments()) args.add(a);
        m.add("jvmArgs", args);
        m.addProperty("heapMaxMb", round2(Runtime.getRuntime().maxMemory() / (1024.0 * 1024.0)));
        m.addProperty("heapStartUsedMb", round2(heapUsedMb()));
        m.addProperty("renderSettings", "HEADLESS_ONLY (GPU upload & render-thread stalls N/A)");
        JsonObject fixtures = new JsonObject();
        cf.ifPresent(c -> {
            fixtures.addProperty("cloverSource", c.sourceLabel());
            fixtures.addProperty("cloverLasmBytes", fileSize(c.lasmFile()));
            fixtures.addProperty("cloverLasmSha256", sha256(c.lasmFile()));
            if (c.vprojFile() != null) {
                fixtures.addProperty("muenchenVprojBytes", fileSize(c.vprojFile()));
                fixtures.addProperty("muenchenVprojSha256", sha256(c.vprojFile()));
            }
        });
        fixtures.addProperty("syntheticHdaBytes", fileSize(synth));
        fixtures.addProperty("smallArchHdaBytes", fileSize(arch));
        m.add("fixtures", fixtures);
        return m;
    }

    private static void writeOutputs(Config cfg, JsonObject metadata, List<MetricRow> rows) throws IOException {
        JsonObject root = new JsonObject();
        root.add("metadata", metadata);
        root.add("scenarios", GSON.toJsonTree(rows));
        Files.writeString(cfg.outDir.resolve("results.json"), GSON.toJson(root), StandardCharsets.UTF_8);

        StringBuilder csv = new StringBuilder();
        csv.append("label,scenario,mode,warmup,samples,p50_ms,p95_ms,min_ms,max_ms,release_to_final_ms,")
                .append("blocks,parts,blocking,alloc_mb_per_sample,gc_count_delta,gc_time_ms_delta,")
                .append("heap_used_after_mb,queue_depth_peak,eval_nodes,regen_nodes,cache_hits,hit_rate,")
                .append("disk_writes,disk_bytes,render_thread_stalls_ms,chunk_uploads\n");
        for (MetricRow r : rows) {
            csv.append(String.join(",",
                    r.label, r.scenario, r.mode, String.valueOf(r.warmup), String.valueOf(r.samples),
                    String.valueOf(r.p50Ms), String.valueOf(r.p95Ms), String.valueOf(r.minMs), String.valueOf(r.maxMs),
                    String.valueOf(r.releaseToFinalMs), String.valueOf(r.blocks), String.valueOf(r.parts),
                    String.valueOf(r.blockingDiagnostics), String.valueOf(r.allocMbPerSample),
                    String.valueOf(r.gcCountDelta), String.valueOf(r.gcTimeMsDelta),
                    String.valueOf(r.heapUsedAfterMb), String.valueOf(r.queueDepthPeak),
                    String.valueOf(r.evalNodes), String.valueOf(r.regeneratedNodes),
                    String.valueOf(r.cacheHits), String.valueOf(r.cacheHitRate),
                    String.valueOf(r.diskWrites), String.valueOf(r.diskBytes),
                    "\"" + r.renderThreadStallsMs + "\"", "\"" + r.chunkUploads + "\"")).append('\n');
        }
        Files.writeString(cfg.outDir.resolve("summary.csv"), csv.toString(), StandardCharsets.UTF_8);
    }

    private static void printTable(List<MetricRow> rows) {
        System.out.printf("%n%-36s %-24s %8s %8s %9s %7s %5s %5s %6s %7s%n",
                "scenario", "mode", "p50_ms", "p95_ms", "final_ms", "blocks", "regen", "hits", "hitRt", "qPeak");
        for (MetricRow r : rows) {
            System.out.printf("%-36s %-24s %8.2f %8.2f %9.2f %7d %5d %5d %6.2f %7d%n",
                    r.scenario, r.mode, r.p50Ms, r.p95Ms, r.releaseToFinalMs,
                    r.blocks, r.regeneratedNodes, r.cacheHits, r.cacheHitRate, r.queueDepthPeak);
        }
    }

    private static void deleteRecursive(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }

    private static long[] countFilesAndBytes(Path dir) {
        if (!Files.isDirectory(dir)) return new long[]{0, 0};
        long count = 0, bytes = 0;
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.toList()) {
                if (Files.isRegularFile(p)) { count++; bytes += Files.size(p); }
            }
        } catch (IOException ignored) {}
        return new long[]{count, bytes};
    }

    private static long fileSize(Path f) {
        try { return Files.size(f); } catch (IOException e) { return -1L; }
    }

    private static String sha256(Path file) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) { return "missing"; }
    }

    private static String runCmd(String... cmd) {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            String s = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            p.waitFor();
            return s;
        } catch (Exception e) { return "unknown"; }
    }

    private static long threadAllocatedBytes() {
        var b = ManagementFactory.getThreadMXBean();
        if (b instanceof ThreadMXBean s) {
            try { return s.getThreadAllocatedBytes(Thread.currentThread().threadId()); } catch (UnsupportedOperationException ignored) {}
        }
        return 0L;
    }

    private static long[] gcSnapshot() {
        long c = 0, t = 0;
        for (GarbageCollectorMXBean b : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (b.getCollectionCount() > 0) c += b.getCollectionCount();
            if (b.getCollectionTime() > 0) t += b.getCollectionTime();
        }
        return new long[]{c, t};
    }

    private static double heapUsedMb() {
        Runtime rt = Runtime.getRuntime();
        return (rt.totalMemory() - rt.freeMemory()) / (1024.0 * 1024.0);
    }

    private static double pct(List<Double> vals, double q) {
        if (vals.isEmpty()) return 0.0;
        List<Double> s = new ArrayList<>(vals);
        Collections.sort(s);
        return s.get(Math.max(0, Math.min(s.size() - 1, (int) Math.ceil(q * s.size()) - 1)));
    }

    private static double min(List<Double> vals) { return vals.stream().mapToDouble(Double::doubleValue).min().orElse(0.0); }
    private static double max(List<Double> vals) { return vals.stream().mapToDouble(Double::doubleValue).max().orElse(0.0); }
    private static void log(String s) { System.out.println(s); System.out.flush(); }
    private static double round2(double v) { return Math.round(v * 100.0) / 100.0; }
}
