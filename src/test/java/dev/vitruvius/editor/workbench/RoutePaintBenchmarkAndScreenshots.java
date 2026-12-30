package dev.vitruvius.editor.workbench;

import com.google.gson.JsonElement;
import dev.vitruvius.editor.core.*;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.io.ProjectIo;

import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.util.*;

import static dev.vitruvius.editor.workbench.RouteModel.*;

/**
 * Measures headless Route Paint & Elevation performance and renders before/after PNG previews
 * from an isolated disposable copy of CloverFlex and the non-road wall example HDA.
 */
public final class RoutePaintBenchmarkAndScreenshots {
    private static final Path OUT_DIR = Path.of("docs", "route-painting", "screenshots");

    public static void main(String[] args) throws Exception {
        Files.createDirectories(OUT_DIR);
        var os = ManagementFactory.getOperatingSystemMXBean();
        var rt = Runtime.getRuntime();
        System.out.printf(Locale.ROOT,
                "Hardware: %s / %s / %d logical cores / Java %s / maxHeap=%.0f MB%n",
                os.getArch(), os.getName(), os.getAvailableProcessors(),
                System.getProperty("java.version"), rt.maxMemory() / (1024.0 * 1024.0));

        // 1. Non-road wall HDA before/after screenshots + timing
        Path wallFile = Path.of("examples", "route_paint_wall_hda.lasm").toAbsolutePath();
        var wallLasm = AssemblyIo.read(wallFile);
        var wallSrc = new WorkbenchFiles(wallFile.getParent());
        var wallPaint = PaintData.EMPTY
                .withSpan(new PaintSpan("wall_main", "moss_weight", "start", 6, "start", 30, 0.85, 1.0, Falloff.SMOOTH), 6, 30)
                .withSpan(new PaintSpan("wall_main", "battlement_style", "start", 0, "start", 20, 1.0, 1.0, Falloff.HARD), 0, 20)
                .withSpan(new PaintSpan("wall_main", "battlement_style", "start", 28, "start", 44, 2.0, 1.0, Falloff.HARD), 28, 44);
        var wallOv = Map.<String, JsonElement>of(RouteModel.OVERRIDE_KEY, RouteModel.toJson(wallPaint));
        var wallBefore = bench("wall_unpainted", wallLasm, wallSrc, Map.of(), 0, 3);
        var wallAfter = bench("wall_painted", wallLasm, wallSrc, wallOv, 0, 3);
        Files.write(OUT_DIR.resolve("wall_before.png"), PreviewImage.render(wallBefore, PreviewImage.View.ISO_SE, 640));
        Files.write(OUT_DIR.resolve("wall_after.png"), PreviewImage.render(wallAfter, PreviewImage.View.ISO_SE, 640));

        // 2. CloverFlex isolated scene copy + benchmark scenarios
        Path cfFile = Path.of("highway", "CloverFlex.lasm").toAbsolutePath();
        var cfLasm = AssemblyIo.read(cfFile);
        var cfSrc = new WorkbenchFiles(cfFile.getParent());

        // Scenario A: unpainted baseline (instance at Y14)
        var baseGeo = bench("cloverflex_baseline_y14", cfLasm, cfSrc, Map.of(), 14, 3);
        Files.write(OUT_DIR.resolve("cloverflex_before.png"), cropIso(baseGeo, 140, 16, 140));

        // Scenario B: painted BRIDGE over dam on A99.NB
        var bridgePaint = PaintData.EMPTY.withSpan(
                new PaintSpan("A99.NB", CHANNEL_STRUCTURE_MODE, "center", -35, "center", 35, 3, 1.0, Falloff.HARD),
                243, 313);
        var bridgeGeo = bench("cloverflex_painted_bridge_a99nb", cfLasm, cfSrc,
                Map.of(RouteModel.OVERRIDE_KEY, RouteModel.toJson(bridgePaint)), 14, 3);
        Files.write(OUT_DIR.resolve("cloverflex_painted_bridge.png"), cropIso(bridgeGeo, 140, 16, 140));

        // Scenario C: world-space fallback Y56 at instance Y39 -> local 17 (mixed cut-and-cover + open upper deck)
        var fbPaint = PaintData.EMPTY.withFallbackWorldY(56, true);
        var fbGeo = bench("cloverflex_world_y56_at_y39", cfLasm, cfSrc,
                Map.of(RouteModel.OVERRIDE_KEY, RouteModel.toJson(fbPaint)), 39, 3);
        Files.write(OUT_DIR.resolve("cloverflex_y39_world_y56.png"), cropIso(fbGeo, 140, 20, 140));

        // Scenario D: asymmetric hillside upper road (+10 -> +10 / 0)
        var hillElev = new ElevationConfig(false, 14, 0, 10, 10, 0, 96, 96, 0, 0, 0, 0, 6, 12, 7);
        var hillPaint = PaintData.EMPTY.withElevation(hillElev);
        var hillGeo = bench("cloverflex_hillside_profile", cfLasm, cfSrc,
                Map.of(RouteModel.OVERRIDE_KEY, RouteModel.toJson(hillPaint)), 14, 3);
        Files.write(OUT_DIR.resolve("cloverflex_hillside.png"), PreviewImage.render(hillGeo, PreviewImage.View.SIDE, 960));

        // 3. Copy Muenchen Flex project (if present) into disposable tmp/demo-scene/ without mutating original
        Path liveProject = Path.of(
                "C:\\Users\\PC-Julian\\AppData\\Roaming\\ModrinthApp\\profiles\\Bestes_projekt_1.26.3"
                        + "\\liskov\\local\\schematics\\Projects\\Muenchen Flex\\project.vproj");
        if (Files.isRegularFile(liveProject)) {
            Path demoDir = Path.of("tmp", "demo-scene");
            Files.createDirectories(demoDir);
            var proj = ProjectIo.read(liveProject);
            ProjectIo.write(proj, demoDir.resolve("project.vproj"));
            Files.copy(cfFile, demoDir.resolve("CloverFlex.lasm"), StandardCopyOption.REPLACE_EXISTING);
            System.out.println("Copied isolated Muenchen Flex demo scene to " + demoDir.toAbsolutePath());
        }
        System.out.println("Saved screenshots to " + OUT_DIR.toAbsolutePath());
    }

    private static GraphEvaluator.Geometry bench(
            String label,
            AssemblyIo.Lasm lasm,
            GraphEvaluator.Sources src,
            Map<String, JsonElement> ov,
            int worldY,
            int warmRuns
    ) {
        var rt = Runtime.getRuntime();
        long t0 = System.nanoTime();
        var cold = new GraphEvaluator(lasm.graph, src, ov, 16_000_000).instanceWorldY(worldY).geometry(lasm.graph.output);
        double coldMs = (System.nanoTime() - t0) / 1_000_000.0;

        var cache = new EvaluationCache();
        new GraphEvaluator(lasm.graph, src, ov, 16_000_000).instanceWorldY(worldY).cached(cache).geometry(lasm.graph.output);
        double[] warm = new double[warmRuns];
        for (int i = 0; i < warmRuns; i++) {
            long s = System.nanoTime();
            new GraphEvaluator(lasm.graph, src, ov, 16_000_000).instanceWorldY(worldY).cached(cache).geometry(lasm.graph.output);
            warm[i] = (System.nanoTime() - s) / 1_000_000.0;
        }
        Arrays.sort(warm);
        double p50 = warm[warm.length / 2];
        double p95 = warm[Math.min(warm.length - 1, (int) Math.ceil(warm.length * 0.95) - 1)];
        long usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L);
        long vol = 0L;
        for (var r : cold.regions) {
            var sz = r.box().size();
            vol += (long) sz.x() * sz.y() * sz.z();
        }
        System.out.printf(Locale.ROOT,
                "BENCH %-34s cold=%7.1fms  warm_p50=%6.2fms  warm_p95=%6.2fms  blocks=%7d  regions=%6d  excav_vol=%9d  heap=%4dMB%n",
                label, coldMs, p50, p95, cold.blocks.size(), cold.regions.size(), vol, usedMb);
        return cold;
    }

    private static byte[] cropIso(GraphEvaluator.Geometry geo, int rx, int ry, int rz) {
        var sub = new GraphEvaluator.Geometry();
        for (var e : geo.blocks.entrySet()) {
            var p = e.getKey();
            if (Math.abs(p.x()) <= rx && Math.abs(p.y()) <= ry && Math.abs(p.z()) <= rz) {
                sub.blocks.put(p, e.getValue());
            }
        }
        return PreviewImage.render(sub, PreviewImage.View.ISO_SE, 960);
    }
}
