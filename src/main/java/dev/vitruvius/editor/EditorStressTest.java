package dev.vitruvius.editor;

import dev.vitruvius.editor.core.FolderNode;
import dev.vitruvius.editor.core.ProjectNode;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.ops.AddObject;
import dev.vitruvius.editor.ops.NewFolder;
import dev.vitruvius.shape.VoxelResult;
import dev.vitruvius.shape.mc.ShapeSaver;
import net.minecraft.client.Minecraft;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A load test for automated runs only: {@code -Dvitruvius.stresstest=<projects>x<objects>} (for example 30x40) builds
 * that many projects with that many small objects each (in folders of ten) once the editor self-test world is up
 * ({@link EditorSelfTest} creates it; run both together), then measures frame times for 20 seconds with the editor
 * open and again with it closed, while a sampler thread records where the render thread spends its time. Prints
 * {@code VITSTRESS ...} lines and {@code VITSTRESS DONE}.
 */
public final class EditorStressTest {
    private static final String SPEC = System.getProperty("vitruvius.stresstest");
    public static final boolean ON = SPEC != null;
    private static final long MEASURE_NANOS = 20_000_000_000L;

    private static int phase = -1, ticks;
    private static long phaseStart, lastFrame;
    private static final List<Long> frames = new ArrayList<>();
    private static volatile Thread renderThread;
    private static volatile boolean sampling;
    private static final Map<String, int[]> inclusive = new HashMap<>(), self = new HashMap<>();
    private static int samples;

    private EditorStressTest() {}

    /** Minecraft logs only println from System.out, so lines are formatted first. */
    private static void out(String fmt, Object... args) {
        System.out.println(String.format(java.util.Locale.ROOT, fmt, args));
    }

    /** Every frame, from the editor layer's draw and from the client tick (the editor may be closed). */
    public static void frame() {
        if (!ON || phase < 1 || phase > 3) return;
        long now = System.nanoTime();
        renderThread = Thread.currentThread();
        if (lastFrame != 0) frames.add(now - lastFrame);
        lastFrame = now;
    }

    /** Client tick: builds the scene after the self-test's world is up, then runs the two measurements. */
    public static void tick(Minecraft mc) {
        if (!ON || mc.level == null) return;
        ticks++;
        EditorSession s = EditorSession.get();
        if (s == null) return;
        switch (phase) {
            case -1 -> {
                if (!EditorSelfTest.finished()) return;                    // after the self-test (it makes the world)
                build(s);
                phase = 0;
                phaseStart = System.nanoTime();
            }
            case 0 -> {
                if (System.nanoTime() - phaseStart < 10_000_000_000L) return;   // let the reconciler place everything
                if (!EditorMode.isActive()) EditorMode.enter(mc);
                s.showScene = true;
                start(1);
            }
            case 1 -> {
                renderThread = Thread.currentThread();
                if (System.nanoTime() - phaseStart < MEASURE_NANOS) return;
                report("editor open (frame times)");
                EditorMode.exit(mc, false);
                start(2);
            }
            case 2 -> {
                frame();
                if (System.nanoTime() - phaseStart < MEASURE_NANOS) return;
                report("editor closed (tick intervals, 50 ms is normal)");
                // the same with Litematica's placement boxes off (Visuals > Enable Placement Boxes Rendering)
                fi.dy.masa.litematica.config.Configs.Visuals.ENABLE_PLACEMENT_BOXES_RENDERING.setBooleanValue(false);
                EditorMode.enter(mc);
                start(3);
            }
            case 3 -> {
                renderThread = Thread.currentThread();
                if (System.nanoTime() - phaseStart < MEASURE_NANOS) return;
                report("editor open, Litematica placement boxes off (frame times)");
                System.out.println("VITSTRESS DONE");
                phase = 4;
            }
            default -> { }
        }
    }

    static void beginGesture() {
        renderThread = Thread.currentThread();
        start(1);
    }

    static void gestureFrame() {
        long now = System.nanoTime();
        if (lastFrame != 0) frames.add(now - lastFrame);
        lastFrame = now;
    }

    static void endGesture(String label) {
        phase = 4;
        report(label);
    }

    private static void start(int p) {
        phase = p;
        phaseStart = System.nanoTime();
        lastFrame = 0;
        frames.clear();
        synchronized (inclusive) {
            inclusive.clear();
            self.clear();
            samples = 0;
        }
        if (!sampling) {
            sampling = true;
            Thread t = new Thread(EditorStressTest::sample, "Vitruvius stress sampler");
            t.setDaemon(true);
            t.start();
        }
    }

    private static void build(EditorSession s) {
        String[] parts = SPEC.split("x");
        int projects = Integer.parseInt(parts[0]), objects = Integer.parseInt(parts[1]);
        Path dir = s.schematicsDir().resolve("VitStress");
        short[] cells = new short[3 * 3 * 3];
        Arrays.fill(cells, (short) 1);
        ShapeSaver.write(new VoxelResult(3, 3, 3, cells, List.of("minecraft:stone_bricks"), cells.length), dir, "st_cube");
        var mc = Minecraft.getInstance();
        int bx = mc.player.getBlockX() + 40, by = mc.player.getBlockY(), bz = mc.player.getBlockZ();
        long t0 = System.nanoTime();
        int made = 0;
        for (int p = 0; p < projects; p++) {
            ProjectNode pn = s.projectsForTest().newProject("Stress " + p);
            FolderNode folder = null;
            for (int o = 0; o < objects; o++) {
                if (o % 10 == 0) {
                    NewFolder nf = new NewFolder(pn.id(), "Part " + (o / 10), -1);
                    s.actions.execute(nf);
                    folder = (FolderNode) s.scene().byId(nf.folderId());
                }
                Vec3i at = new Vec3i(bx + (o % 20) * 4, by + p * 4, bz + (o / 20) * 4 + p * 12);
                if (s.actions.execute(new AddObject(folder.id(), -1, "c" + o, "VitStress/st_cube.litematic", at))) made++;
            }
        }
        out("VITSTRESS built %d projects, %d objects, %d nodes in %.1f s", projects, made, s.scene().allNodes().size(),
                (System.nanoTime() - t0) / 1e9);
    }

    private static void sample() {
        while (true) {
            try {
                Thread.sleep(3);
            } catch (InterruptedException e) {
                return;
            }
            Thread rt = renderThread;
            if (rt == null || phase < 1 || phase > 3) continue;
            StackTraceElement[] st = rt.getStackTrace();
            if (st.length == 0) continue;
            synchronized (inclusive) {
                samples++;
                java.util.Set<String> seen = new java.util.HashSet<>();
                for (StackTraceElement e : st) {
                    String k = e.getClassName() + "." + e.getMethodName();
                    if (seen.add(k)) inclusive.computeIfAbsent(k, x -> new int[1])[0]++;
                }
                String top = st[0].getClassName() + "." + st[0].getMethodName();
                self.computeIfAbsent(top, x -> new int[1])[0]++;
            }
        }
    }

    private static void report(String what) {
        List<Long> f = new ArrayList<>(frames);
        f.sort(null);
        if (f.isEmpty()) {
            System.out.println("VITSTRESS " + what + ": no frames");
            return;
        }
        double ms = 1e6;
        long over50 = f.stream().filter(x -> x > 50_000_000L).count(), over100 = f.stream().filter(x -> x > 100_000_000L).count();
        out("VITSTRESS %s: %d frames, p50 %.1f ms, p95 %.1f ms, p99 %.1f ms, max %.1f ms, %d over 50 ms, %d over 100 ms",
                what, f.size(), f.get(f.size() / 2) / ms, f.get((int) (f.size() * 0.95)) / ms, f.get(Math.min(f.size() - 1, (int) (f.size() * 0.99))) / ms,
                f.get(f.size() - 1) / ms, over50, over100);
        out("VITSTRESS PERF %s", dev.vitruvius.perf.PerfMonitor.get().summaryLine());
        synchronized (inclusive) {
            out("VITSTRESS %s: %d samples of the render thread", what, samples);
            print(what, "inclusive (Vitruvius)", inclusive, k -> k.startsWith("dev.vitruvius"), 25);
            print(what, "inclusive (other mods)", inclusive, k -> k.startsWith("fi.dy.masa") || k.startsWith("dev.liskov"), 12);
            print(what, "self", self, k -> true, 15);
        }
    }

    private static void print(String what, String title, Map<String, int[]> m, java.util.function.Predicate<String> keep, int n) {
        System.out.println("VITSTRESS " + what + " top " + title + ":");
        m.entrySet().stream().filter(e -> keep.test(e.getKey())).sorted((a, b) -> b.getValue()[0] - a.getValue()[0]).limit(n)
                .forEach(e -> out("VITSTRESS   %5.1f%%  %s", 100.0 * e.getValue()[0] / Math.max(1, samples), e.getKey()));
    }
}
