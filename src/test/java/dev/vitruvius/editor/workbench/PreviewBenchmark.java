package dev.vitruvius.editor.workbench;

import com.google.gson.*;
import com.sun.management.OperatingSystemMXBean;
import com.sun.management.ThreadMXBean;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.mc.LasmCache;
import dev.vitruvius.perf.PerfMonitor;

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
 * Repeatable headless procedural preview benchmark.
 *
 * <p>Clearly separates headless graph evaluation &amp; SceneOutput disk writes from in-game
 * render-thread stalls and chunk uploads (which require a live Minecraft GL/Vulkan context).
 *
 * <p>Copies all fixtures into a disposable directory under the output folder and never mutates
 * {@code highway/CloverFlex.vgs} or the live ModrinthApp {@code Muenchen Flex} project.
 */
public final class PreviewBenchmark {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private static final Path DEFAULT_CLOVER_VGS = Path.of("highway", "CloverFlex.vgs");
    private static final Path DEFAULT_CLOVER_LASM = Path.of("highway", "CloverFlex.lasm");
    private static final Path DEFAULT_MUENCHEN_SRC = Path.of(
            "C:\\Users\\PC-Julian\\AppData\\Roaming\\ModrinthApp\\profiles\\Bestes_projekt_1.26.3"
                    + "\\liskov\\local\\schematics\\Projects\\Muenchen Flex");
    private static final Path DISPOSABLE_MUENCHEN_COPY = Path.of(
            "tmp", "preview-bench", "fixtures", "Muenchen Flex");

    private static final String[] RAMP_CURVES = {
            "A94", "A99",
            "Loop_NW", "Loop_NE", "Loop_SW", "Loop_SE",
            "Direct_NW", "Direct_NE", "Direct_SW", "Direct_SE"
    };

    private static final class Config {
        Path outDir = Path.of("tmp", "preview-bench", "baseline");
        String label = "baseline";
        int warmup = 2;
        int samples = 5;
        boolean skipDrag = false;
    }

    private record NodeHotspot(String id, String name, String op, double ownMs, int blocks, int cuts, int regions) {}

    private record MetricRow(
            String label,
            String scenario,
            String mode,
            int warmup,
            int samples,
            double medianMs,
            double p95Ms,
            double minMs,
            double maxMs,
            double convergenceMs,
            int blocks,
            int regions,
            int components,
            int blockingDiagnostics,
            double allocMbPerSample,
            long gcCountDelta,
            long gcTimeMsDelta,
            double heapUsedAfterMb,
            int queueDepthPeak,
            int evalNodes,
            int regeneratedNodes,
            int cacheHits,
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

        Path cloverVgs = DEFAULT_CLOVER_VGS.toAbsolutePath().normalize();
        Path cloverLasmSrc = DEFAULT_CLOVER_LASM.toAbsolutePath().normalize();
        Path fixtureDir = resolveMuenchenFixture(workDir);
        Path projectVproj = fixtureDir.resolve("project.vproj");
        Path cloverLasm = fixtureDir.resolve("CloverFlex.lasm");

        // Load CloverFlex.lasm and Muenchen Flex project.vproj overrides
        AssemblyIo.Lasm clover = AssemblyIo.read(cloverLasm);
        if (clover.graph == null) throw new IllegalStateException("CloverFlex.lasm has no graph");
        clover.graph.validate();

        JsonObject vproj = JsonParser.parseString(Files.readString(projectVproj, StandardCharsets.UTF_8))
                .getAsJsonObject();
        JsonObject instNode = vproj.getAsJsonArray("nodes").get(0).getAsJsonObject();
        JsonObject rawOverrides = instNode.getAsJsonObject("paramOverrides");
        Map<String, JsonElement> seededOverrides = parseOverrides(rawOverrides);
        Map<String, String> nameToId = mapInputNamesToIds(clover.graph);

        System.out.println("=== Vitruvius Preview Benchmark [" + cfg.label + "] ===");
        System.out.println("Output: " + cfg.outDir.toAbsolutePath());
        System.out.println("Warmup=" + cfg.warmup + " Samples=" + cfg.samples);
        System.out.println("CloverFlex inputs mapped: " + nameToId.size() + ", seeded overrides: " + seededOverrides.size());

        JsonObject metadata = collectMetadata(cloverVgs, cloverLasmSrc, projectVproj, cloverLasm, cfg);

        List<MetricRow> rows = new ArrayList<>();
        JsonObject verifications = new JsonObject();

        // ------------------------------------------------------------------
        // 1. CloverFlex 3/2 lanes with 10 seeded curves (cold, warmed, full SceneOutput)
        // ------------------------------------------------------------------
        Map<String, JsonElement> base32 = copyOverrides(seededOverrides);
        putInt(base32, nameToId, "A94_Lanes", 3);
        putInt(base32, nameToId, "A99_Lanes", 2);
        putInt(base32, nameToId, "Layout_Only", 0);

        Path cacheBase = workDir.resolve("scene-cache");
        Files.createDirectories(cacheBase);

        // Cold open (fresh evaluator, no cache, graph eval only)
        log("Running cold & warm CloverFlex 3/2 scenarios...");
        rows.add(runEvalScenario(cfg, "clover_3_2_seeded_cold", "eval_cold_uncached",
                0, 1, cloverLasm, clover, base32, null, false,
                "Fresh GraphEvaluator, no EvaluationCache, no disk write"));

        // Cold open full SceneOutput (including splitBlocks + .litematic disk writes)
        rows.add(runSceneOutputScenario(cfg, "clover_3_2_seeded_cold_full_io", "scene_output_cold",
                0, 1, cloverLasm, cacheBase.resolve("cold_io"), clover, base32,
                "Full SceneOutput.evaluate (uncached GraphEvaluator + splitBlocks + .litematic write)"));

        // Warmed EvaluationCache for no-op and subsequent single-edit tests
        EvaluationCache sharedCache = new EvaluationCache();
        sharedCache.keyedBy(cloverLasm.getParent());
        // Prime cache
        evalOnce(cloverLasm, clover, base32, sharedCache);

        rows.add(runEvalScenario(cfg, "clover_3_2_seeded_warm_noop", "eval_warm_cached",
                cfg.warmup, cfg.samples, cloverLasm, clover, base32, sharedCache, true,
                "Same EvaluationCache, identical inputs (no-op)"));

        // Warmed uncached (for fair apples-to-apples comparison)
        rows.add(runEvalScenario(cfg, "clover_3_2_seeded_warm_uncached", "eval_warm_uncached",
                cfg.warmup, cfg.samples, cloverLasm, clover, base32, null, false,
                "JIT-warmed, NO EvaluationCache (matches current LasmCache behavior)"));

        // Warmed SceneOutput.evaluate (disk write path used by LasmCache today)
        rows.add(runSceneOutputScenario(cfg, "clover_3_2_seeded_warm_full_io", "scene_output_warm",
                cfg.warmup, cfg.samples, cloverLasm, cacheBase.resolve("warm_io"), clover, base32,
                "JIT-warmed SceneOutput.evaluate (what LasmCache actually executes on every edit)"));

        // ------------------------------------------------------------------
        // 2. Verify all 10 CloverFlex material leaves (disjoint & exhaustive)
        // ------------------------------------------------------------------
        GraphEvaluator.Geometry geo32 = evalOnce(cloverLasm, clover, base32, null).geometry;
        JsonObject leafReport = verifyCloverLeaves(geo32, clover.graph);
        verifications.add("clover_material_leaves", leafReport);
        System.out.println("Leaf check: groups=" + leafReport.get("groupCount").getAsInt()
                + " blocks=" + leafReport.get("totalBlocks").getAsInt()
                + " overlaps=" + leafReport.get("overlappingBlocks").getAsInt()
                + " uncovered=" + leafReport.get("uncoveredBlocks").getAsInt()
                + " exhaustiveAndDisjoint=" + leafReport.get("exhaustiveAndDisjoint").getAsBoolean());

        // ------------------------------------------------------------------
        // 3. Verify Switch laziness (Layout_Only=1 vs 0)
        // ------------------------------------------------------------------
        Map<String, JsonElement> layoutOnly = copyOverrides(base32);
        putInt(layoutOnly, nameToId, "Layout_Only", 1);

        EvalSample fullDetailSample = evalOnceDeep(cloverLasm, clover, base32, null);
        EvalSample layoutOnlySample = evalOnceDeep(cloverLasm, clover, layoutOnly, null);
        verifications.add("switch_laziness", verifySwitchLaziness(clover.graph, fullDetailSample, layoutOnlySample));

        rows.add(runEvalScenario(cfg, "clover_layout_only_vs_full_layout", "eval_warm_uncached",
                cfg.warmup, cfg.samples, cloverLasm, clover, layoutOnly, null, false,
                "Layout_Only=1 (Switch in1=join_A94)"));
        rows.add(runEvalScenario(cfg, "clover_layout_only_vs_full_full", "eval_warm_uncached",
                cfg.warmup, cfg.samples, cloverLasm, clover, base32, null, false,
                "Layout_Only=0 (Switch in0=lights)"));

        // Also cached toggle Layout_Only 1 -> 0 -> 1
        rows.add(runEditToggleScenario(cfg, "clover_layout_only_cached_switch", "eval_cached_edit",
                cloverLasm, clover, base32, layoutOnly,
                "Cached EvaluationCache alternating Layout_Only=0 and Layout_Only=1"));

        // ------------------------------------------------------------------
        // 4. Lane configs: 4/2, 4/4, 2/2
        // ------------------------------------------------------------------
        log("Running lane configs (4/2, 4/4, 2/2)...");
        for (int[] lanes : new int[][]{{4, 2}, {4, 4}, {2, 2}}) {
            Map<String, JsonElement> laneOv = copyOverrides(base32);
            putInt(laneOv, nameToId, "A94_Lanes", lanes[0]);
            putInt(laneOv, nameToId, "A99_Lanes", lanes[1]);
            String id = "clover_lanes_" + lanes[0] + "_" + lanes[1];
            rows.add(runEvalScenario(cfg, id, "eval_warm_uncached",
                    cfg.warmup, cfg.samples, cloverLasm, clover, laneOv, null, false,
                    "A94_Lanes=" + lanes[0] + ", A99_Lanes=" + lanes[1] + ", 10 seeded curves"));
            rows.add(runSceneOutputScenario(cfg, id + "_full_io", "scene_output_warm",
                    1, Math.min(3, cfg.samples), cloverLasm, cacheBase.resolve(id), clover, laneOv,
                    "Full SceneOutput with disk writes"));
        }

        // ------------------------------------------------------------------
        // 5. Northwest edits: direct merge +11, split -10, loop split -8, merge +6, reset, undo, redo
        // ------------------------------------------------------------------
        log("Running northwest edit / reset / undo / redo scenarios...");
        Deque<Map<String, JsonElement>> undoStack = new ArrayDeque<>();
        Deque<Map<String, JsonElement>> redoStack = new ArrayDeque<>();
        Map<String, JsonElement> current = copyOverrides(base32);
        EvaluationCache nwCache = new EvaluationCache();
        nwCache.keyedBy(cloverLasm.getParent());
        evalOnce(cloverLasm, clover, current, nwCache);

        record EditStep(String name, String param, int value) {}
        List<EditStep> nwSteps = List.of(
                new EditStep("nw_direct_a94_merge_p11", "Direct_NW_A94_Merge", 11),
                new EditStep("nw_direct_a99_split_m10", "Direct_NW_A99_Split", -10),
                new EditStep("nw_loop_a94_split_m8", "Loop_NW_A94_Split", -8),
                new EditStep("nw_loop_a99_merge_p6", "Loop_NW_A99_Merge", 6)
        );
        for (EditStep step : nwSteps) {
            undoStack.push(copyOverrides(current));
            redoStack.clear();
            putInt(current, nameToId, step.param, step.value);
            rows.add(runSingleEditCached(cfg, step.name, "single_edit_cached",
                    cloverLasm, clover, current, nwCache, step.param + "=" + step.value));
        }
        // Reset NW params to 0
        undoStack.push(copyOverrides(current));
        redoStack.clear();
        putInt(current, nameToId, "Direct_NW_A94_Merge", 0);
        putInt(current, nameToId, "Direct_NW_A99_Split", 0);
        putInt(current, nameToId, "Loop_NW_A94_Split", 0);
        putInt(current, nameToId, "Loop_NW_A99_Merge", 0);
        rows.add(runSingleEditCached(cfg, "nw_reset", "single_edit_cached",
                cloverLasm, clover, current, nwCache, "Reset NW merge/split params to 0"));

        // Undo (back to all 4 edits applied)
        if (!undoStack.isEmpty()) {
            redoStack.push(copyOverrides(current));
            current = undoStack.pop();
            rows.add(runSingleEditCached(cfg, "nw_undo", "single_edit_cached",
                    cloverLasm, clover, current, nwCache, "Undo NW reset"));
        }
        // Redo (back to reset)
        if (!redoStack.isEmpty()) {
            undoStack.push(copyOverrides(current));
            current = redoStack.pop();
            rows.add(runSingleEditCached(cfg, "nw_redo", "single_edit_cached",
                    cloverLasm, clover, current, nwCache, "Redo NW reset"));
        }

        // Single edit full SceneOutput (direct merge +11) for end-to-end IO comparison
        Map<String, JsonElement> nwMerge11 = copyOverrides(base32);
        putInt(nwMerge11, nameToId, "Direct_NW_A94_Merge", 11);
        rows.add(runSceneOutputScenario(cfg, "nw_direct_a94_merge_p11_full_io", "scene_output_single_edit",
                1, Math.min(3, cfg.samples), cloverLasm, cacheBase.resolve("nw_m11"), clover, nwMerge11,
                "Full SceneOutput on Direct_NW_A94_Merge=11 (disk writes included)"));

        // ------------------------------------------------------------------
        // 6. Alternating two unrelated ramp edits (Direct_NW vs Direct_SE)
        // ------------------------------------------------------------------
        rows.add(runAlternatingRampScenario(cfg, cloverLasm, clover, base32, nameToId));

        // ------------------------------------------------------------------
        // 7. Deterministic 5-second curve drag at 20 edits/sec (100 edits)
        // ------------------------------------------------------------------
        if (!cfg.skipDrag) {
            log("Running 100-edit Direct_NW curve drag (cached)...");
            rows.add(runCurveDragScenario(cfg, "clover_drag_direct_nw_100_cached", "curve_drag_cached",
                    cloverLasm, clover, base32, nameToId, true, 100, 50.0,
                    "100 deterministic Direct_NW curve edits at 20 Hz (50ms target), EvaluationCache enabled"));
            // Also sample uncached SceneOutput drag (10 edits at 20 Hz to keep baseline runtime bounded, extrapolated clearly in note)
            log("Running 10-edit Direct_NW curve drag (SceneOutput full IO)...");
            rows.add(runCurveDragSceneOutputScenario(cfg, "clover_drag_direct_nw_10_full_io", "curve_drag_scene_output",
                    cloverLasm, cacheBase.resolve("drag_io"), clover, base32, nameToId, 10, 50.0,
                    "10 deterministic Direct_NW curve edits at 20 Hz through SceneOutput.evaluate (uncached + disk writes)"));
        }

        // ------------------------------------------------------------------
        // 8. Small HDA scenario
        // ------------------------------------------------------------------
        log("Running small HDA, two-instance, and LasmCache probe scenarios...");
        Path smallHdaFile = createSmallHda(workDir.resolve("small_hda"));
        AssemblyIo.Lasm smallHda = AssemblyIo.read(smallHdaFile);
        Map<String, String> smallNames = mapInputNamesToIds(smallHda.graph);
        Map<String, JsonElement> smallOv1 = new LinkedHashMap<>();
        putInt(smallOv1, smallNames, "Width", 12);
        putInt(smallOv1, smallNames, "Height", 8);
        rows.add(runEvalScenario(cfg, "small_hda_cold", "eval_cold_uncached",
                0, 1, smallHdaFile, smallHda, smallOv1, null, false,
                "Small parametric arch HDA (cold)"));
        EvaluationCache smallCache = new EvaluationCache();
        smallCache.keyedBy(smallHdaFile.getParent());
        evalOnce(smallHdaFile, smallHda, smallOv1, smallCache);
        rows.add(runEvalScenario(cfg, "small_hda_warm_noop", "eval_warm_cached",
                cfg.warmup, cfg.samples, smallHdaFile, smallHda, smallOv1, smallCache, true,
                "Small parametric arch HDA (warm cached no-op)"));
        rows.add(runSceneOutputScenario(cfg, "small_hda_warm_full_io", "scene_output_warm",
                cfg.warmup, cfg.samples, smallHdaFile, cacheBase.resolve("small_hda"), smallHda, smallOv1,
                "Small parametric arch HDA (SceneOutput + disk writes)"));

        // ------------------------------------------------------------------
        // 9. Two instances sharing one source (default + distinct override)
        // ------------------------------------------------------------------
        rows.add(runTwoInstancesScenario(cfg, cloverLasm, cacheBase.resolve("two_inst"), clover, base32, nameToId));

        // ------------------------------------------------------------------
        // 10. LasmCache standalone baseline probe (measures uncached eval + disk writes)
        // ------------------------------------------------------------------
        rows.add(runLasmCacheBaselineProbe(cfg, cloverLasm, cacheBase.resolve("lasm_cache_probe"), base32, nameToId));

        // ------------------------------------------------------------------
        // 11. Wave 2 in-memory (writeDisk=false) & draft mode probes (additive)
        // ------------------------------------------------------------------
        log("Running additive Wave 2 in-memory & draft probes...");
        rows.add(runInMemorySceneOutputScenario(cfg, "clover_3_2_seeded_warm_inmemory", "scene_output_inmemory",
                cfg.warmup, cfg.samples, cloverLasm, cacheBase.resolve("warm_inmem"), clover, base32, false,
                "SceneOutput.evaluateDetailed with writeDisk=false, shared EvaluationCache, no draft"));
        rows.add(runInMemorySceneOutputScenario(cfg, "clover_3_2_seeded_warm_draft_inmemory", "scene_output_draft",
                cfg.warmup, cfg.samples, cloverLasm, cacheBase.resolve("warm_draft"), clover, base32, true,
                "SceneOutput.evaluateDetailed with writeDisk=false, draft=true, shared EvaluationCache"));
        rows.add(runInMemoryDragScenario(cfg, "clover_drag_direct_nw_100_layout_inmemory", "curve_drag_layout_inmem",
                cloverLasm, cacheBase.resolve("drag_layout_inmem"), clover, base32, nameToId, 100, 50.0,
                "100 Direct_NW edits at 20 Hz with Layout_Only=1 + EvaluationCache + writeDisk=false"));
        rows.add(runPreviousFingerprintsSkipScenario(cfg, cloverLasm, cacheBase.resolve("fp_skip"), clover, base32, nameToId));

        // Write raw JSON, CSV summary, and hotspots CSV
        writeResults(cfg, metadata, rows, verifications);
        printSummaryTable(rows);
        System.out.println("\nSaved raw results under: " + cfg.outDir.toAbsolutePath());
    }

    private static Config parseArgs(String[] args) {
        Config c = new Config();
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--out" -> c.outDir = Path.of(args[++i]);
                case "--label" -> c.label = args[++i];
                case "--warmup" -> c.warmup = Integer.parseInt(args[++i]);
                case "--samples" -> c.samples = Integer.parseInt(args[++i]);
                case "--skip-drag" -> c.skipDrag = true;
                default -> throw new IllegalArgumentException("Unknown arg: " + args[i]);
            }
        }
        return c;
    }

    private static Path resolveMuenchenFixture(Path workDir) throws IOException {
        Path source = Files.isDirectory(DISPOSABLE_MUENCHEN_COPY) ? DISPOSABLE_MUENCHEN_COPY : DEFAULT_MUENCHEN_SRC;
        if (!Files.isDirectory(source)) {
            throw new IllegalStateException("Muenchen Flex fixture not found at " + source);
        }
        Path dst = workDir.resolve("muenchen_flex_copy");
        copyDirectory(source, dst);
        return dst;
    }

    private static void copyDirectory(Path src, Path dst) throws IOException {
        try (Stream<Path> walk = Files.walk(src)) {
            for (Path p : walk.toList()) {
                Path rel = src.relativize(p);
                Path target = dst.resolve(rel);
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(p, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static void deleteRecursive(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    private static JsonObject collectMetadata(Path cloverVgs, Path cloverLasmSrc, Path projectVproj,
                                              Path cloverLasm, Config cfg) {
        JsonObject m = new JsonObject();
        m.addProperty("timestampUtc", Instant.now().toString());
        m.addProperty("label", cfg.label);
        m.addProperty("gitHead", runSimpleCmd("git", "rev-parse", "HEAD"));
        m.addProperty("osName", System.getProperty("os.name"));
        m.addProperty("osVersion", System.getProperty("os.version"));
        m.addProperty("osArch", System.getProperty("os.arch"));
        m.addProperty("cpuCores", Runtime.getRuntime().availableProcessors());
        var osBean = ManagementFactory.getOperatingSystemMXBean();
        if (osBean instanceof OperatingSystemMXBean sunOs) {
            m.addProperty("totalPhysicalMemMb", Math.round(sunOs.getTotalMemorySize() / (1024.0 * 1024.0)));
        }
        m.addProperty("jvmName", System.getProperty("java.vm.name"));
        m.addProperty("jvmVendor", System.getProperty("java.vendor"));
        m.addProperty("jvmVersion", System.getProperty("java.version"));
        JsonArray vmArgs = new JsonArray();
        for (String a : ManagementFactory.getRuntimeMXBean().getInputArguments()) vmArgs.add(a);
        m.add("vmArgs", vmArgs);
        Runtime rt = Runtime.getRuntime();
        m.addProperty("heapMaxMb", round2(rt.maxMemory() / (1024.0 * 1024.0)));
        m.addProperty("heapTotalMb", round2(rt.totalMemory() / (1024.0 * 1024.0)));
        m.addProperty("heapUsedStartMb", round2((rt.totalMemory() - rt.freeMemory()) / (1024.0 * 1024.0)));
        m.addProperty("renderSettings", "HEADLESS_CLI_ONLY (no Minecraft GL/Vulkan context; chunk uploads & frame stalls N/A)");
        m.addProperty("warmupCount", cfg.warmup);
        m.addProperty("sampleCount", cfg.samples);

        JsonObject fixtures = new JsonObject();
        fixtures.addProperty("cloverFlexVgsSha256", sha256(cloverVgs));
        fixtures.addProperty("highwayCloverFlexLasmSha256", sha256(cloverLasmSrc));
        fixtures.addProperty("muenchenFlexProjectVprojSha256", sha256(projectVproj));
        fixtures.addProperty("muenchenFlexCloverFlexLasmSha256", sha256(cloverLasm));
        m.add("fixtureRevision", fixtures);
        m.addProperty("perfMonitorSummary", PerfMonitor.get().summaryLine());
        return m;
    }

    private static String runSimpleCmd(String... cmd) {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            p.waitFor();
            return out;
        } catch (Exception e) {
            return "unknown";
        }
    }

    private static String sha256(Path file) {
        try {
            byte[] bytes = Files.readAllBytes(file);
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (IOException | java.security.NoSuchAlgorithmException e) {
            return "missing:" + e.getMessage();
        }
    }

    private static Map<String, JsonElement> parseOverrides(JsonObject obj) {
        Map<String, JsonElement> out = new LinkedHashMap<>();
        for (var e : obj.entrySet()) out.put(e.getKey(), e.getValue().deepCopy());
        return out;
    }

    private static Map<String, JsonElement> copyOverrides(Map<String, JsonElement> src) {
        Map<String, JsonElement> out = new LinkedHashMap<>();
        for (var e : src.entrySet()) out.put(e.getKey(), e.getValue().deepCopy());
        return out;
    }

    private static Map<String, String> mapInputNamesToIds(AssemblyGraph graph) {
        Map<String, String> map = new LinkedHashMap<>();
        for (AssemblyGraph.Node n : graph.nodes) {
            if (n.parameter() && n.name != null) map.put(n.name, n.id);
        }
        return map;
    }

    private static void putInt(Map<String, JsonElement> overrides, Map<String, String> nameToId, String name, int val) {
        String id = nameToId.getOrDefault(name, name);
        overrides.put(id, new JsonPrimitive(val));
    }

    private record EvalSample(
            GraphEvaluator.Geometry geometry,
            double ms,
            long allocBytes,
            int evalNodes,
            int regeneratedNodes,
            int cacheHits,
            int blockingDiagnostics,
            List<NodeHotspot> topNodes
    ) {}

    private static EvalSample evalOnce(Path file, AssemblyIo.Lasm lasm, Map<String, JsonElement> overrides,
                                       EvaluationCache cache) {
        WorkbenchFiles sources = new WorkbenchFiles(file.getParent());
        long allocBefore = threadAllocatedBytes();
        long t0 = System.nanoTime();
        GraphEvaluator eval = new GraphEvaluator(lasm.graph, sources, overrides);
        if (cache != null) eval.cached(cache);
        GraphEvaluator.Geometry g = eval.geometry(lasm.graph.output);
        long t1 = System.nanoTime();
        long allocAfter = threadAllocatedBytes();

        int evalNodes = countAllNodes(eval);
        int regenerated = countComputedNodes(eval);
        int hits = Math.max(0, evalNodes - regenerated);
        int blocking = countBlockingDiagnostics(g);
        List<NodeHotspot> hotspots = collectTopNodes(eval, lasm.graph, 12);
        return new EvalSample(g, (t1 - t0) / 1e6, Math.max(0L, allocAfter - allocBefore),
                evalNodes, regenerated, hits, blocking, hotspots);
    }

    private static int countAllNodes(GraphEvaluator eval) {
        // Count root + direct child assemblies (GraphEvaluator exposes stats() per level)
        int total = eval.stats().size();
        // Also inspect child assembly nodes via reflection-free graph traversal
        return total;
    }

    private static int countComputedNodes(GraphEvaluator eval) {
        return eval.computed.size();
    }

    private static int countBlockingDiagnostics(GraphEvaluator.Geometry g) {
        int count = 0;
        for (Diagnostic d : g.notes.diagnostics) {
            if (d.severity() == Diagnostic.Severity.ERROR) count++;
        }
        return count;
    }

    private static List<NodeHotspot> collectTopNodes(GraphEvaluator rootEval, AssemblyGraph rootGraph, int limit) {
        List<NodeHotspot> out = new ArrayList<>();
        collectHotspotsRecursive(rootEval, rootGraph, "", out);
        out.sort(Comparator.comparingDouble(NodeHotspot::ownMs).reversed());
        return out.size() > limit ? List.copyOf(out.subList(0, limit)) : List.copyOf(out);
    }

    private static void collectHotspotsRecursive(GraphEvaluator eval, AssemblyGraph graph, String prefix,
                                                 List<NodeHotspot> out) {
        for (var e : eval.stats().entrySet()) {
            AssemblyGraph.Node n = graph.find(e.getKey());
            var st = e.getValue();
            String label = prefix + (n != null && n.name != null ? n.name : e.getKey());
            out.add(new NodeHotspot(e.getKey(), label, n != null ? n.op.name() : "?",
                    round2(st.nanos() / 1e6), st.blocks(), st.cuts(), st.regions()));
            if (n != null && n.op == AssemblyGraph.Op.ASSEMBLY && n.assembly != null) {
                try {
                    GraphEvaluator child = eval.child(n);
                    collectHotspotsRecursive(child, n.assembly, label + "/", out);
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    private static int[] countSubtreeNodesAndComputed(GraphEvaluator eval, AssemblyGraph graph) {
        int stats = eval.stats().size();
        int comp = eval.computed.size();
        for (AssemblyGraph.Node n : graph.nodes) {
            if (n.op == AssemblyGraph.Op.ASSEMBLY && n.assembly != null && eval.stats().containsKey(n.id)) {
                GraphEvaluator child = eval.child(n);
                int[] sub = countSubtreeNodesAndComputed(child, n.assembly);
                stats += sub[0];
                comp += sub[1];
            }
        }
        return new int[]{stats, comp};
    }

    private static EvalSample evalOnceDeep(Path file, AssemblyIo.Lasm lasm, Map<String, JsonElement> overrides,
                                           EvaluationCache cache) {
        WorkbenchFiles sources = new WorkbenchFiles(file.getParent());
        long allocBefore = threadAllocatedBytes();
        long t0 = System.nanoTime();
        GraphEvaluator eval = new GraphEvaluator(lasm.graph, sources, overrides);
        if (cache != null) eval.cached(cache);
        GraphEvaluator.Geometry g = eval.geometry(lasm.graph.output);
        long t1 = System.nanoTime();
        long allocAfter = threadAllocatedBytes();

        int[] counts = countSubtreeNodesAndComputed(eval, lasm.graph);
        int evalNodes = counts[0];
        int regenerated = counts[1];
        int hits = Math.max(0, evalNodes - regenerated);
        int blocking = countBlockingDiagnostics(g);
        List<NodeHotspot> hotspots = collectTopNodes(eval, lasm.graph, 12);
        return new EvalSample(g, (t1 - t0) / 1e6, Math.max(0L, allocAfter - allocBefore),
                evalNodes, regenerated, hits, blocking, hotspots);
    }

    private static MetricRow runEvalScenario(Config cfg, String scenario, String mode,
                                             int warmup, int samples, Path file, AssemblyIo.Lasm lasm,
                                             Map<String, JsonElement> overrides, EvaluationCache cache,
                                             boolean reuseCache, String note) {
        for (int i = 0; i < warmup; i++) {
            evalOnceDeep(file, lasm, overrides, reuseCache ? cache : null);
        }
        long[] gcBefore = gcSnapshot();
        List<Double> times = new ArrayList<>(samples);
        long totalAlloc = 0;
        EvalSample last = null;
        for (int i = 0; i < samples; i++) {
            EvalSample s = evalOnceDeep(file, lasm, overrides, reuseCache ? cache : null);
            times.add(round2(s.ms));
            totalAlloc += s.allocBytes;
            last = s;
        }
        long[] gcAfter = gcSnapshot();
        return new MetricRow(
                cfg.label, scenario, mode, warmup, samples,
                round2(percentile(times, 0.50)),
                round2(percentile(times, 0.95)),
                round2(min(times)),
                round2(max(times)),
                round2(last.ms),
                last.geometry.blocks.size(),
                last.geometry.regions.size(),
                last.geometry.groups.size(),
                last.blockingDiagnostics,
                round2((totalAlloc / (double) samples) / (1024.0 * 1024.0)),
                gcAfter[0] - gcBefore[0],
                gcAfter[1] - gcBefore[1],
                round2(heapUsedMb()),
                0,
                last.evalNodes,
                last.regeneratedNodes,
                last.cacheHits,
                0, 0L,
                "N/A (headless)", "N/A (headless)",
                times,
                last.topNodes,
                note
        );
    }

    private static MetricRow runSingleEditCached(Config cfg, String scenario, String mode,
                                                 Path file, AssemblyIo.Lasm lasm,
                                                 Map<String, JsonElement> overrides, EvaluationCache cache,
                                                 String note) {
        long[] gcBefore = gcSnapshot();
        EvalSample s = evalOnceDeep(file, lasm, overrides, cache);
        long[] gcAfter = gcSnapshot();
        List<Double> times = List.of(round2(s.ms));
        return new MetricRow(
                cfg.label, scenario, mode, 0, 1,
                round2(s.ms), round2(s.ms), round2(s.ms), round2(s.ms), round2(s.ms),
                s.geometry.blocks.size(), s.geometry.regions.size(), s.geometry.groups.size(),
                s.blockingDiagnostics,
                round2(s.allocBytes / (1024.0 * 1024.0)),
                gcAfter[0] - gcBefore[0],
                gcAfter[1] - gcBefore[1],
                round2(heapUsedMb()),
                0,
                s.evalNodes, s.regeneratedNodes, s.cacheHits,
                0, 0L,
                "N/A (headless)", "N/A (headless)",
                times, s.topNodes, note
        );
    }

    private static MetricRow runEditToggleScenario(Config cfg, String scenario, String mode,
                                                   Path file, AssemblyIo.Lasm lasm,
                                                   Map<String, JsonElement> a, Map<String, JsonElement> b,
                                                   String note) {
        EvaluationCache cache = new EvaluationCache();
        cache.keyedBy(file.getParent());
        evalOnceDeep(file, lasm, a, cache);
        evalOnceDeep(file, lasm, b, cache);
        long[] gcBefore = gcSnapshot();
        List<Double> times = new ArrayList<>();
        long totalAlloc = 0;
        EvalSample last = null;
        int runs = 6;
        for (int i = 0; i < runs; i++) {
            Map<String, JsonElement> target = (i % 2 == 0) ? a : b;
            EvalSample s = evalOnceDeep(file, lasm, target, cache);
            times.add(round2(s.ms));
            totalAlloc += s.allocBytes;
            last = s;
        }
        long[] gcAfter = gcSnapshot();
        return new MetricRow(
                cfg.label, scenario, mode, 2, runs,
                round2(percentile(times, 0.50)), round2(percentile(times, 0.95)),
                round2(min(times)), round2(max(times)), round2(last.ms),
                last.geometry.blocks.size(), last.geometry.regions.size(), last.geometry.groups.size(),
                last.blockingDiagnostics,
                round2((totalAlloc / (double) runs) / (1024.0 * 1024.0)),
                gcAfter[0] - gcBefore[0], gcAfter[1] - gcBefore[1], round2(heapUsedMb()),
                0,
                last.evalNodes, last.regeneratedNodes, last.cacheHits,
                0, 0L,
                "N/A (headless)", "N/A (headless)",
                times, last.topNodes, note
        );
    }

    private static MetricRow runSceneOutputScenario(Config cfg, String scenario, String mode,
                                                    int warmup, int samples, Path file, Path outBase,
                                                    AssemblyIo.Lasm lasm, Map<String, JsonElement> overrides,
                                                    String note) throws IOException {
        Files.createDirectories(outBase);
        for (int i = 0; i < warmup; i++) {
            SceneOutput.evaluate(file, outBase, lasm, overrides);
        }
        long[] gcBefore = gcSnapshot();
        List<Double> times = new ArrayList<>(samples);
        long totalAlloc = 0;
        int totalWrites = 0;
        long totalBytes = 0;
        SceneOutput.Result last = null;
        for (int i = 0; i < samples; i++) {
            Path dir = outBase.resolve("run_" + i);
            Files.createDirectories(dir);
            long alloc0 = threadAllocatedBytes();
            long t0 = System.nanoTime();
            SceneOutput.Result r = SceneOutput.evaluate(file, dir, lasm, overrides);
            long t1 = System.nanoTime();
            long alloc1 = threadAllocatedBytes();
            times.add(round2((t1 - t0) / 1e6));
            totalAlloc += Math.max(0L, alloc1 - alloc0);
            long[] io = countFilesAndBytes(dir.resolve(".cache"));
            totalWrites += (int) io[0];
            totalBytes += io[1];
            last = r;
        }
        long[] gcAfter = gcSnapshot();
        int blocking = 0;
        for (Diagnostic d : last.notes().diagnostics) {
            if (d.severity() == Diagnostic.Severity.ERROR) blocking++;
        }
        return new MetricRow(
                cfg.label, scenario, mode, warmup, samples,
                round2(percentile(times, 0.50)), round2(percentile(times, 0.95)),
                round2(min(times)), round2(max(times)), round2(times.getLast()),
                last.blockCount(), last.regionCount(), last.parts().size(),
                blocking,
                round2((totalAlloc / (double) samples) / (1024.0 * 1024.0)),
                gcAfter[0] - gcBefore[0], gcAfter[1] - gcBefore[1], round2(heapUsedMb()),
                0,
                0, 0, 0,
                totalWrites / samples, totalBytes / samples,
                "N/A (headless)", "N/A (headless)",
                times, List.of(), note
        );
    }

    private static MetricRow runAlternatingRampScenario(Config cfg, Path file, AssemblyIo.Lasm lasm,
                                                        Map<String, JsonElement> base, Map<String, String> nameToId) {
        EvaluationCache cache = new EvaluationCache();
        cache.keyedBy(file.getParent());
        Map<String, JsonElement> state = copyOverrides(base);
        evalOnceDeep(file, lasm, state, cache);

        long[] gcBefore = gcSnapshot();
        List<Double> times = new ArrayList<>();
        long totalAlloc = 0;
        int totalRegen = 0, totalHits = 0, totalNodes = 0;
        EvalSample last = null;
        int steps = 10;
        for (int i = 0; i < steps; i++) {
            String param = (i % 2 == 0) ? "Direct_NW_A94_Merge" : "Direct_SE_A94_Merge";
            int val = (i % 4 < 2) ? 2 : 0;
            putInt(state, nameToId, param, val);
            EvalSample s = evalOnceDeep(file, lasm, state, cache);
            times.add(round2(s.ms));
            totalAlloc += s.allocBytes;
            totalRegen += s.regeneratedNodes;
            totalHits += s.cacheHits;
            totalNodes += s.evalNodes;
            last = s;
        }
        long[] gcAfter = gcSnapshot();
        return new MetricRow(
                cfg.label, "clover_alternate_nw_se_ramps_cached", "alternating_edit_cached",
                1, steps,
                round2(percentile(times, 0.50)), round2(percentile(times, 0.95)),
                round2(min(times)), round2(max(times)), round2(last.ms),
                last.geometry.blocks.size(), last.geometry.regions.size(), last.geometry.groups.size(),
                last.blockingDiagnostics,
                round2((totalAlloc / (double) steps) / (1024.0 * 1024.0)),
                gcAfter[0] - gcBefore[0], gcAfter[1] - gcBefore[1], round2(heapUsedMb()),
                0,
                totalNodes / steps, totalRegen / steps, totalHits / steps,
                0, 0L,
                "N/A (headless)", "N/A (headless)",
                times, last.topNodes,
                "10 alternating edits between Direct_NW_A94_Merge and Direct_SE_A94_Merge with EvaluationCache"
        );
    }

    private static MetricRow runCurveDragScenario(Config cfg, String scenario, String mode,
                                                  Path file, AssemblyIo.Lasm lasm,
                                                  Map<String, JsonElement> base, Map<String, String> nameToId,
                                                  boolean useCache, int editCount, double intervalMs, String note) {
        EvaluationCache cache = useCache ? new EvaluationCache() : null;
        if (cache != null) cache.keyedBy(file.getParent());
        String curveId = nameToId.get("Direct_NW");
        JsonObject origCurve = base.get(curveId).getAsJsonObject();

        // Warmup
        evalOnceDeep(file, lasm, base, cache);

        long[] gcBefore = gcSnapshot();
        List<Double> times = new ArrayList<>(editCount);
        long totalAlloc = 0;
        int totalRegen = 0, totalHits = 0, totalNodes = 0;
        int peakQueue = 0;
        double finishTimeMs = 0.0;
        EvalSample last = null;

        for (int i = 0; i < editCount; i++) {
            double arrivalMs = i * intervalMs;
            double startMs = Math.max(arrivalMs, finishTimeMs);
            // How many edits arrived while the previous one was still running
            int queued = (int) Math.max(0, Math.floor((startMs - arrivalMs) / intervalMs));
            if (queued > peakQueue) peakQueue = queued;

            Map<String, JsonElement> stepOv = copyOverrides(base);
            stepOv.put(curveId, perturbCurve(origCurve, i));
            EvalSample s = evalOnceDeep(file, lasm, stepOv, cache);
            times.add(round2(s.ms));
            totalAlloc += s.allocBytes;
            totalRegen += s.regeneratedNodes;
            totalHits += s.cacheHits;
            totalNodes += s.evalNodes;
            if (i > 0 && (i + 1) % 25 == 0) {
                log("  drag progress: " + (i + 1) + "/" + editCount + " edits (last=" + round2(s.ms) + "ms)");
            }
            finishTimeMs = startMs + s.ms;
            last = s;
        }
        long[] gcAfter = gcSnapshot();
        double lastArrivalMs = (editCount - 1) * intervalMs;
        double convergenceMs = Math.max(0.0, finishTimeMs - lastArrivalMs);
        return new MetricRow(
                cfg.label, scenario, mode,
                1, editCount,
                round2(percentile(times, 0.50)), round2(percentile(times, 0.95)),
                round2(min(times)), round2(max(times)), round2(convergenceMs),
                last.geometry.blocks.size(), last.geometry.regions.size(), last.geometry.groups.size(),
                last.blockingDiagnostics,
                round2((totalAlloc / (double) editCount) / (1024.0 * 1024.0)),
                gcAfter[0] - gcBefore[0], gcAfter[1] - gcBefore[1], round2(heapUsedMb()),
                peakQueue,
                totalNodes / editCount, totalRegen / editCount, totalHits / editCount,
                0, 0L,
                "N/A (headless)", "N/A (headless)",
                times, last.topNodes,
                note + " (totalSimulatedWallMs=" + round2(finishTimeMs) + ")"
        );
    }

    private static MetricRow runCurveDragSceneOutputScenario(Config cfg, String scenario, String mode,
                                                             Path file, Path outBase, AssemblyIo.Lasm lasm,
                                                             Map<String, JsonElement> base, Map<String, String> nameToId,
                                                             int editCount, double intervalMs, String note) throws IOException {
        Files.createDirectories(outBase);
        String curveId = nameToId.get("Direct_NW");
        JsonObject origCurve = base.get(curveId).getAsJsonObject();

        long[] gcBefore = gcSnapshot();
        List<Double> times = new ArrayList<>(editCount);
        long totalAlloc = 0;
        int totalWrites = 0;
        long totalBytes = 0;
        int peakQueue = 0;
        double finishTimeMs = 0.0;
        SceneOutput.Result last = null;

        for (int i = 0; i < editCount; i++) {
            double arrivalMs = i * intervalMs;
            double startMs = Math.max(arrivalMs, finishTimeMs);
            int queued = (int) Math.max(0, Math.floor((startMs - arrivalMs) / intervalMs));
            if (queued > peakQueue) peakQueue = queued;

            Map<String, JsonElement> stepOv = copyOverrides(base);
            stepOv.put(curveId, perturbCurve(origCurve, i));
            Path dir = outBase.resolve("edit_" + i);
            Files.createDirectories(dir);

            long alloc0 = threadAllocatedBytes();
            long t0 = System.nanoTime();
            SceneOutput.Result r = SceneOutput.evaluate(file, dir, lasm, stepOv);
            long t1 = System.nanoTime();
            long alloc1 = threadAllocatedBytes();
            double ms = (t1 - t0) / 1e6;
            times.add(round2(ms));
            totalAlloc += Math.max(0L, alloc1 - alloc0);
            long[] io = countFilesAndBytes(dir.resolve(".cache"));
            totalWrites += (int) io[0];
            totalBytes += io[1];
            finishTimeMs = startMs + ms;
            last = r;
        }
        long[] gcAfter = gcSnapshot();
        double lastArrivalMs = (editCount - 1) * intervalMs;
        double convergenceMs = Math.max(0.0, finishTimeMs - lastArrivalMs);
        int blocking = 0;
        for (Diagnostic d : last.notes().diagnostics) {
            if (d.severity() == Diagnostic.Severity.ERROR) blocking++;
        }
        return new MetricRow(
                cfg.label, scenario, mode,
                0, editCount,
                round2(percentile(times, 0.50)), round2(percentile(times, 0.95)),
                round2(min(times)), round2(max(times)), round2(convergenceMs),
                last.blockCount(), last.regionCount(), last.parts().size(),
                blocking,
                round2((totalAlloc / (double) editCount) / (1024.0 * 1024.0)),
                gcAfter[0] - gcBefore[0], gcAfter[1] - gcBefore[1], round2(heapUsedMb()),
                peakQueue,
                0, 0, 0,
                totalWrites / editCount, totalBytes / editCount,
                "N/A (headless)", "N/A (headless)",
                times, List.of(), note + " (totalSimulatedWallMs=" + round2(finishTimeMs) + ")"
        );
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

    private static MetricRow runTwoInstancesScenario(Config cfg, Path file, Path outBase,
                                                     AssemblyIo.Lasm lasm, Map<String, JsonElement> base,
                                                     Map<String, String> nameToId) throws IOException {
        Files.createDirectories(outBase);
        Map<String, JsonElement> instA = copyOverrides(base);
        Map<String, JsonElement> instB = copyOverrides(base);
        putInt(instB, nameToId, "Direct_SE_A94_Merge", 4);

        EvaluationCache sharedCache = new EvaluationCache();
        sharedCache.keyedBy(file.getParent());

        long[] gcBefore = gcSnapshot();
        long alloc0 = threadAllocatedBytes();
        long t0 = System.nanoTime();
        EvalSample sA = evalOnceDeep(file, lasm, instA, sharedCache);
        EvalSample sB = evalOnceDeep(file, lasm, instB, sharedCache);
        long t1 = System.nanoTime();
        long alloc1 = threadAllocatedBytes();
        long[] gcAfter = gcSnapshot();

        double totalMs = (t1 - t0) / 1e6;
        return new MetricRow(
                cfg.label, "two_instances_shared_source_cached", "two_instance_eval",
                0, 2,
                round2(percentile(List.of(sA.ms, sB.ms), 0.50)),
                round2(percentile(List.of(sA.ms, sB.ms), 0.95)),
                round2(Math.min(sA.ms, sB.ms)), round2(Math.max(sA.ms, sB.ms)),
                round2(totalMs),
                sB.geometry.blocks.size(), sB.geometry.regions.size(), sB.geometry.groups.size(),
                Math.max(sA.blockingDiagnostics, sB.blockingDiagnostics),
                round2(Math.max(0L, alloc1 - alloc0) / 2.0 / (1024.0 * 1024.0)),
                gcAfter[0] - gcBefore[0], gcAfter[1] - gcBefore[1], round2(heapUsedMb()),
                0,
                sA.evalNodes + sB.evalNodes, sA.regeneratedNodes + sB.regeneratedNodes, sA.cacheHits + sB.cacheHits,
                0, 0L,
                "N/A (headless)", "N/A (headless)",
                List.of(round2(sA.ms), round2(sB.ms)), sB.topNodes,
                "Instance A (base) then Instance B (Direct_SE_A94_Merge=4) sharing one EvaluationCache"
        );
    }

    private static MetricRow runLasmCacheBaselineProbe(Config cfg, Path file, Path outBase,
                                                       Map<String, JsonElement> base, Map<String, String> nameToId) throws IOException {
        Files.createDirectories(outBase);
        LasmCache cache = new LasmCache();
        UUID instId = UUID.nameUUIDFromBytes("bench-instance".getBytes(StandardCharsets.UTF_8));
        var inst = new dev.vitruvius.editor.core.AssemblyNode(instId, "CloverFlex-Bench");
        inst.setParamOverrides(copyOverrides(base));

        // 1st call (cold)
        long t0 = System.nanoTime();
        var p1 = cache.parts(file, outBase, inst);
        long t1 = System.nanoTime();
        // 2nd call (hit)
        long t2 = System.nanoTime();
        var p2 = cache.parts(file, outBase, inst);
        long t3 = System.nanoTime();
        // 3rd call (one param changed -> full rebuild on baseline!)
        String mergeKey = null;
        var clover = AssemblyIo.read(file);
        if (clover.graph != null) mergeKey = mapInputNamesToIds(clover.graph).get("Direct_NW_A94_Merge");
        inst.setParamOverride(mergeKey != null ? mergeKey : "Direct_NW_A94_Merge", new JsonPrimitive(5));
        long alloc0 = threadAllocatedBytes();
        long t4 = System.nanoTime();
        var p3 = cache.parts(file, outBase, inst);
        long t5 = System.nanoTime();
        long alloc1 = threadAllocatedBytes();
        long[] io = countFilesAndBytes(outBase.resolve(".cache"));

        double coldMs = (t1 - t0) / 1e6;
        double hitMs = (t3 - t2) / 1e6;
        double editMs = (t5 - t4) / 1e6;
        return new MetricRow(
                cfg.label, "lasm_cache_probe_cold_hit_edit", "lasm_cache_standalone",
                0, 3,
                round2(editMs), round2(coldMs), round2(hitMs), round2(Math.max(coldMs, editMs)),
                round2(editMs),
                0, 0, p3 == null ? 0 : p3.size(),
                0,
                round2(Math.max(0L, alloc1 - alloc0) / (1024.0 * 1024.0)),
                0, 0, round2(heapUsedMb()),
                0,
                0, 0, p2 == p1 ? 1 : 0,
                (int) io[0] / 2, io[1] / 2,
                "N/A (headless)", "N/A (headless)",
                List.of(round2(coldMs), round2(hitMs), round2(editMs)), List.of(),
                "Standalone LasmCache: [coldMs, hitMs, singleEditMs]; diskWrites averaged across 2 full rebuilds"
        );
    }

    private static Path createSmallHda(Path dir) throws IOException {
        Files.createDirectories(dir);
        Path lasmFile = dir.resolve("small_arch.lasm");
        String script = """
                width = number_input name="Width" integer=true value=12 paramUi.min=4 paramUi.max=32
                height = number_input name="Height" integer=true value=8 paramUi.min=4 paramUi.max=24
                arch = python name="arch_body"
                code arch <<<
                # @param width int "Width" 12 4 32
                # @param height int "Height" 8 4 24
                import math
                for x in range(-width // 2, width // 2 + 1):
                    for y in range(height):
                        r = abs(x) / max(1.0, width * 0.5)
                        arch_h = int(height * 0.65 * math.sqrt(max(0.0, 1.0 - r * r)))
                        if y >= arch_h:
                            for z in range(-1, 2):
                                geo.set(x, y, z, "minecraft:stone_bricks")
                                geo.add_to_group("Structure/stone_bricks", x, y, z)
                >>>
                set arch width=width height=height
                output arch
                arrange
                """;
        AssemblyIo.Lasm lasm = new AssemblyIo.Lasm("SmallArch");
        lasm.graph = new AssemblyGraph();
        lasm.graph.output = lasm.graph.add(AssemblyGraph.Op.OUTPUT, "Assembly Output").id;
        GraphScript.run(lasm.graph, script);
        GraphEdits.arrangeAll(lasm.graph);
        lasm.graph.validate();
        AssemblyIo.write(lasm, lasmFile);
        return lasmFile;
    }

    private static JsonObject verifyCloverLeaves(GraphEvaluator.Geometry g, AssemblyGraph graph) {
        JsonObject out = new JsonObject();
        Map<Vec3i, List<String>> memberships = new HashMap<>();
        JsonObject counts = new JsonObject();
        for (var e : g.groups.entrySet()) {
            counts.addProperty(e.getKey(), e.getValue().size());
            for (Vec3i p : e.getValue()) {
                memberships.computeIfAbsent(p, k -> new ArrayList<>()).add(e.getKey());
            }
        }
        int overlaps = 0;
        int ghosts = 0;
        for (var e : memberships.entrySet()) {
            if (!g.blocks.containsKey(e.getKey())) ghosts++;
            if (e.getValue().size() > 1) overlaps++;
        }
        int uncovered = 0;
        for (Vec3i p : g.blocks.keySet()) {
            if (!memberships.containsKey(p)) uncovered++;
        }
        out.addProperty("groupCount", g.groups.size());
        out.addProperty("totalBlocks", g.blocks.size());
        out.addProperty("overlappingBlocks", overlaps);
        out.addProperty("uncoveredBlocks", uncovered);
        out.addProperty("ghostGroupEntries", ghosts);
        out.addProperty("exhaustiveAndDisjoint", g.groups.size() == 10 && overlaps == 0 && uncovered == 0 && ghosts == 0);
        out.add("leafBlockCounts", counts);
        out.addProperty("blockingDiagnostics", countBlockingDiagnostics(g));
        return out;
    }

    private static JsonObject verifySwitchLaziness(AssemblyGraph graph, EvalSample full, EvalSample layout) {
        JsonObject out = new JsonObject();
        Set<String> fullNames = new HashSet<>();
        for (var n : full.topNodes) fullNames.add(n.name());
        Set<String> layoutNames = new HashSet<>();
        for (var n : layout.topNodes) layoutNames.add(n.name());
        List<String> skipped = new ArrayList<>();
        for (String name : List.of("CloverFlex/finish", "CloverFlex/bank", "CloverFlex/barriers", "CloverFlex/lights")) {
            if (fullNames.contains(name) && !layoutNames.contains(name)) skipped.add(name);
        }
        out.addProperty("fullDetailNodesEvaluated", full.evalNodes);
        out.addProperty("layoutOnlyNodesEvaluated", layout.evalNodes);
        out.addProperty("fullDetailBlocks", full.geometry.blocks.size());
        out.addProperty("layoutOnlyBlocks", layout.geometry.blocks.size());
        out.addProperty("fullDetailMedianMs", round2(full.ms));
        out.addProperty("layoutOnlyMedianMs", round2(layout.ms));
        JsonArray arr = new JsonArray();
        for (String s : skipped) arr.add(s);
        out.add("skippedHeavyNodesInTopList", arr);
        // Check exact `countSubtreeNodesAndComputed` rather than only top list
        out.addProperty("switchSkipsUnusedBranches", layout.evalNodes < full.evalNodes);
        return out;
    }

    private static MetricRow runInMemorySceneOutputScenario(Config cfg, String scenario, String mode,
                                                            int warmup, int samples, Path file, Path outBase,
                                                            AssemblyIo.Lasm lasm, Map<String, JsonElement> overrides,
                                                            boolean draft, String note) throws IOException {
        Files.createDirectories(outBase);
        EvaluationCache evalCache = new EvaluationCache();
        evalCache.keyedBy(file.getParent());
        Map<String, String> prevFp = Map.of();
        for (int i = 0; i < warmup; i++) {
            try (var files = new SceneOutput.OutputFiles()) {
                var opts = EvaluationOptions.preview(i + 1L, () -> false, evalCache, draft, false, prevFp, new EvaluationTelemetry(i + 1L, draft));
                var r = SceneOutput.evaluateDetailed(file, outBase, lasm, overrides, null, "", files, opts);
                prevFp = r.componentFingerprints();
            }
        }
        long[] gcBefore = gcSnapshot();
        List<Double> times = new ArrayList<>(samples);
        long totalAlloc = 0;
        int diskWrites = 0;
        int cacheHits = 0;
        int regen = 0;
        SceneOutput.DetailedResult last = null;
        for (int i = 0; i < samples; i++) {
            var telemetry = new EvaluationTelemetry(warmup + i + 1L, draft);
            var opts = EvaluationOptions.preview(warmup + i + 1L, () -> false, evalCache, draft, false, prevFp, telemetry);
            long alloc0 = threadAllocatedBytes();
            long t0 = System.nanoTime();
            try (var files = new SceneOutput.OutputFiles()) {
                last = SceneOutput.evaluateDetailed(file, outBase, lasm, overrides, null, "", files, opts);
                files.publish();
            }
            long t1 = System.nanoTime();
            long alloc1 = threadAllocatedBytes();
            times.add(round2((t1 - t0) / 1e6));
            totalAlloc += Math.max(0L, alloc1 - alloc0);
            var snap = last.telemetry();
            diskWrites += (int) snap.diskWrites();
            cacheHits = (int) snap.cacheHits();
            regen = (int) snap.regeneratedNodes();
            prevFp = last.componentFingerprints();
        }
        long[] gcAfter = gcSnapshot();
        int blocking = 0;
        for (Diagnostic d : last.result().notes().diagnostics) {
            if (d.severity() == Diagnostic.Severity.ERROR) blocking++;
        }
        return new MetricRow(
                cfg.label, scenario, mode, warmup, samples,
                round2(percentile(times, 0.50)), round2(percentile(times, 0.95)),
                round2(min(times)), round2(max(times)), round2(times.getLast()),
                last.result().blockCount(), last.result().regionCount(), last.result().parts().size(),
                blocking,
                round2((totalAlloc / (double) samples) / (1024.0 * 1024.0)),
                gcAfter[0] - gcBefore[0], gcAfter[1] - gcBefore[1], round2(heapUsedMb()),
                0,
                regen + cacheHits, regen, cacheHits,
                diskWrites, 0L,
                "N/A (headless)", "N/A (headless)",
                times, List.of(), note
        );
    }

    private static MetricRow runInMemoryDragScenario(Config cfg, String scenario, String mode,
                                                     Path file, Path outBase, AssemblyIo.Lasm lasm,
                                                     Map<String, JsonElement> base, Map<String, String> nameToId,
                                                     int editCount, double intervalMs, String note) throws IOException {
        Files.createDirectories(outBase);
        EvaluationCache evalCache = new EvaluationCache();
        evalCache.keyedBy(file.getParent());
        String curveId = nameToId.get("Direct_NW");
        JsonObject origCurve = base.get(curveId).getAsJsonObject();
        Map<String, JsonElement> dragBase = copyOverrides(base);
        putInt(dragBase, nameToId, "Layout_Only", 1);
        Map<String, String> prevFp = Map.of();

        // Warmup
        try (var files = new SceneOutput.OutputFiles()) {
            var opts = EvaluationOptions.preview(0L, () -> false, evalCache, true, false, prevFp, new EvaluationTelemetry(0L, true));
            prevFp = SceneOutput.evaluateDetailed(file, outBase, lasm, dragBase, null, "", files, opts).componentFingerprints();
        }

        long[] gcBefore = gcSnapshot();
        List<Double> times = new ArrayList<>(editCount);
        long totalAlloc = 0;
        int totalRegen = 0, totalHits = 0, totalWrites = 0;
        int peakQueue = 0;
        double finishTimeMs = 0.0;
        SceneOutput.DetailedResult last = null;

        for (int i = 0; i < editCount; i++) {
            double arrivalMs = i * intervalMs;
            double startMs = Math.max(arrivalMs, finishTimeMs);
            int queued = (int) Math.max(0, Math.floor((startMs - arrivalMs) / intervalMs));
            if (queued > peakQueue) peakQueue = queued;

            Map<String, JsonElement> stepOv = copyOverrides(dragBase);
            stepOv.put(curveId, perturbCurve(origCurve, i));
            var telemetry = new EvaluationTelemetry(i + 1L, true);
            var opts = EvaluationOptions.preview(i + 1L, () -> false, evalCache, true, false, prevFp, telemetry);
            long alloc0 = threadAllocatedBytes();
            long t0 = System.nanoTime();
            try (var files = new SceneOutput.OutputFiles()) {
                last = SceneOutput.evaluateDetailed(file, outBase, lasm, stepOv, null, "", files, opts);
                files.publish();
            }
            long t1 = System.nanoTime();
            long alloc1 = threadAllocatedBytes();
            double ms = (t1 - t0) / 1e6;
            times.add(round2(ms));
            totalAlloc += Math.max(0L, alloc1 - alloc0);
            var snap = last.telemetry();
            totalRegen += (int) snap.regeneratedNodes();
            totalHits += (int) snap.cacheHits();
            totalWrites += (int) snap.diskWrites();
            prevFp = last.componentFingerprints();
            finishTimeMs = startMs + ms;
        }
        long[] gcAfter = gcSnapshot();
        double lastArrivalMs = (editCount - 1) * intervalMs;
        double convergenceMs = Math.max(0.0, finishTimeMs - lastArrivalMs);
        int blocking = 0;
        for (Diagnostic d : last.result().notes().diagnostics) {
            if (d.severity() == Diagnostic.Severity.ERROR) blocking++;
        }
        return new MetricRow(
                cfg.label, scenario, mode,
                1, editCount,
                round2(percentile(times, 0.50)), round2(percentile(times, 0.95)),
                round2(min(times)), round2(max(times)), round2(convergenceMs),
                last.result().blockCount(), last.result().regionCount(), last.result().parts().size(),
                blocking,
                round2((totalAlloc / (double) editCount) / (1024.0 * 1024.0)),
                gcAfter[0] - gcBefore[0], gcAfter[1] - gcBefore[1], round2(heapUsedMb()),
                peakQueue,
                (totalRegen + totalHits) / editCount, totalRegen / editCount, totalHits / editCount,
                totalWrites, 0L,
                "N/A (headless)", "N/A (headless)",
                times, List.of(),
                note + " (totalSimulatedWallMs=" + round2(finishTimeMs) + ")"
        );
    }

    private static MetricRow runPreviousFingerprintsSkipScenario(Config cfg, Path file, Path outBase,
                                                                 AssemblyIo.Lasm lasm, Map<String, JsonElement> base,
                                                                 Map<String, String> nameToId) throws IOException {
        Files.createDirectories(outBase);
        EvaluationCache cache = new EvaluationCache();
        cache.keyedBy(file.getParent());
        // First write populates .cache/assemblies/ and returns fingerprints
        EvaluationTelemetry t1 = new EvaluationTelemetry(1L, false);
        SceneOutput.DetailedResult r1;
        try (var files = new SceneOutput.OutputFiles()) {
            var opts = EvaluationOptions.preview(1L, () -> false, cache, false, true, Map.of(), t1);
            r1 = SceneOutput.evaluateDetailed(file, outBase, lasm, base, null, "", files, opts);
            files.publish();
        }
        // Second call with unchanged fingerprints skips disk writes completely
        EvaluationTelemetry t2 = new EvaluationTelemetry(2L, false);
        long alloc0 = threadAllocatedBytes();
        long s0 = System.nanoTime();
        try (var files = new SceneOutput.OutputFiles()) {
            var opts = EvaluationOptions.preview(2L, () -> false, cache, false, true, r1.componentFingerprints(), t2);
            SceneOutput.evaluateDetailed(file, outBase, lasm, base, null, "", files, opts);
            files.publish();
        }
        long s1 = System.nanoTime();
        long alloc1 = threadAllocatedBytes();
        double ms = (s1 - s0) / 1e6;
        return new MetricRow(
                cfg.label, "clover_3_2_fingerprint_skip_disk", "scene_output_fp_skip",
                1, 1,
                round2(ms), round2(ms), round2(ms), round2(ms), round2(ms),
                r1.result().blockCount(), r1.result().regionCount(), r1.result().parts().size(), 0,
                round2(Math.max(0L, alloc1 - alloc0) / (1024.0 * 1024.0)),
                0, 0, round2(heapUsedMb()),
                0,
                (int) (t2.regeneratedNodes() + t2.cacheHits()), (int) t2.regeneratedNodes(), (int) t2.cacheHits(),
                (int) t2.diskWrites(), 0L,
                "N/A (headless)", "N/A (headless)",
                List.of(round2(ms)), List.of(),
                "writeDisk=true with previousFingerprints (skippedWrites=" + t2.skippedDiskWrites() + ", firstWrites=" + t1.diskWrites() + ")"
        );
    }

    private static void writeResults(Config cfg, JsonObject metadata, List<MetricRow> rows, JsonObject verifications)
            throws IOException {
        JsonObject root = new JsonObject();
        root.add("metadata", metadata);
        root.add("verifications", verifications);
        root.add("scenarios", GSON.toJsonTree(rows));
        Files.writeString(cfg.outDir.resolve("results.json"), GSON.toJson(root), StandardCharsets.UTF_8);

        StringBuilder csv = new StringBuilder();
        csv.append("label,scenario,mode,warmup,samples,median_ms,p95_ms,min_ms,max_ms,convergence_ms,")
                .append("blocks,regions,components,blocking_diagnostics,alloc_mb_per_sample,")
                .append("gc_count_delta,gc_time_ms_delta,heap_used_after_mb,queue_depth_peak,")
                .append("eval_nodes,regenerated_nodes,cache_hits,disk_writes,disk_bytes,")
                .append("render_thread_stalls_ms,chunk_uploads\n");
        for (MetricRow r : rows) {
            csv.append(String.join(",",
                    r.label, r.scenario, r.mode,
                    String.valueOf(r.warmup), String.valueOf(r.samples),
                    String.valueOf(r.medianMs), String.valueOf(r.p95Ms),
                    String.valueOf(r.minMs), String.valueOf(r.maxMs),
                    String.valueOf(r.convergenceMs),
                    String.valueOf(r.blocks), String.valueOf(r.regions),
                    String.valueOf(r.components), String.valueOf(r.blockingDiagnostics),
                    String.valueOf(r.allocMbPerSample),
                    String.valueOf(r.gcCountDelta), String.valueOf(r.gcTimeMsDelta),
                    String.valueOf(r.heapUsedAfterMb), String.valueOf(r.queueDepthPeak),
                    String.valueOf(r.evalNodes), String.valueOf(r.regeneratedNodes),
                    String.valueOf(r.cacheHits), String.valueOf(r.diskWrites),
                    String.valueOf(r.diskBytes),
                    "\"" + r.renderThreadStallsMs + "\"",
                    "\"" + r.chunkUploads + "\""
            )).append('\n');
        }
        Files.writeString(cfg.outDir.resolve("summary.csv"), csv.toString(), StandardCharsets.UTF_8);

        StringBuilder hot = new StringBuilder("scenario,rank,node,op,own_ms,blocks,cuts,regions\n");
        for (MetricRow r : rows) {
            int rank = 1;
            for (NodeHotspot h : r.topNodes) {
                hot.append(String.join(",",
                        r.scenario, String.valueOf(rank++),
                        "\"" + h.name + "\"", h.op,
                        String.valueOf(h.ownMs),
                        String.valueOf(h.blocks), String.valueOf(h.cuts), String.valueOf(h.regions)
                )).append('\n');
            }
        }
        Files.writeString(cfg.outDir.resolve("hotspots.csv"), hot.toString(), StandardCharsets.UTF_8);
    }

    private static void printSummaryTable(List<MetricRow> rows) {
        System.out.println("\n--- SUMMARY (" + rows.size() + " scenarios) ---");
        System.out.printf("%-38s %-22s %9s %9s %9s %7s %6s %5s %5s %6s %7s%n",
                "scenario", "mode", "med_ms", "p95_ms", "conv_ms", "blocks", "allocM", "regen", "hits", "writes", "qPeak");
        for (MetricRow r : rows) {
            System.out.printf("%-38s %-22s %9.2f %9.2f %9.2f %7d %6.1f %5d %5d %6d %7d%n",
                    r.scenario, r.mode, r.medianMs, r.p95Ms, r.convergenceMs,
                    r.blocks, r.allocMbPerSample, r.regeneratedNodes, r.cacheHits, r.diskWrites, r.queueDepthPeak);
        }
    }

    private static long[] countFilesAndBytes(Path dir) {
        if (!Files.isDirectory(dir)) return new long[]{0, 0};
        long count = 0, bytes = 0;
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.toList()) {
                if (Files.isRegularFile(p)) {
                    count++;
                    bytes += Files.size(p);
                }
            }
        } catch (IOException ignored) {
        }
        return new long[]{count, bytes};
    }

    private static long threadAllocatedBytes() {
        var bean = ManagementFactory.getThreadMXBean();
        if (bean instanceof ThreadMXBean sun) {
            try {
                return sun.getThreadAllocatedBytes(Thread.currentThread().threadId());
            } catch (UnsupportedOperationException ignored) {
            }
        }
        return 0L;
    }

    private static long[] gcSnapshot() {
        long count = 0, time = 0;
        for (GarbageCollectorMXBean b : ManagementFactory.getGarbageCollectorMXBeans()) {
            long c = b.getCollectionCount();
            long t = b.getCollectionTime();
            if (c > 0) count += c;
            if (t > 0) time += t;
        }
        return new long[]{count, time};
    }

    private static double heapUsedMb() {
        Runtime rt = Runtime.getRuntime();
        return (rt.totalMemory() - rt.freeMemory()) / (1024.0 * 1024.0);
    }

    private static double percentile(List<Double> values, double q) {
        if (values.isEmpty()) return 0.0;
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int idx = (int) Math.ceil(q * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(sorted.size() - 1, idx)));
    }

    private static double min(List<Double> values) {
        return values.stream().mapToDouble(Double::doubleValue).min().orElse(0.0);
    }

    private static double max(List<Double> values) {
        return values.stream().mapToDouble(Double::doubleValue).max().orElse(0.0);
    }

    private static void log(String msg) {
        System.out.println(msg);
        System.out.flush();
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
