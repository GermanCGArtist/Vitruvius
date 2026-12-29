package dev.vitruvius.editor.workbench;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.vitruvius.editor.core.AssemblyNode;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.io.AssemblyIo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Replayable, engine-generic regression runner for linked procedural assemblies.
 *
 * <p>Supports saved curve points, parameter/lane changes, independent endpoint edits, point reversal,
 * undo, redo, reset, reload, linked-source upgrades, deterministic delta-debugging minimization of
 * failing edit sequences, and a generic curve-shift scaling invariant check (detecting double-offset
 * bugs without hardcoding any motorway or asset-specific logic).
 */
public final class AssemblyReplayRunner {
    private AssemblyReplayRunner() {}

    public sealed interface Step permits SetInt, SetCurve, MoveCurvePoint, ReverseCurve,
            ResetControl, ResetAll, Undo, Redo, Reload, UpgradeSource {}

    public record SetInt(String control, int value) implements Step {}
    public record SetCurve(String control, JsonObject curveJson) implements Step {}
    public record MoveCurvePoint(String control, int index, double dx, double dy, double dz) implements Step {}
    public record ReverseCurve(String control) implements Step {}
    public record ResetControl(String control) implements Step {}
    public record ResetAll() implements Step {}
    public record Undo() implements Step {}
    public record Redo() implements Step {}
    public record Reload() implements Step {}
    public record UpgradeSource(Path newLasmFile) implements Step {}

    @FunctionalInterface
    public interface Invariant {
        /** Returns null when the invariant holds, or a failure message. */
        String check(State state, GraphEvaluator.Geometry geometry, Step step);
    }

    public static final class State {
        public Path lasmFile;
        public AssemblyIo.Lasm assembly;
        public Map<String, String> nameToId;
        public Map<String, JsonElement> overrides = new LinkedHashMap<>();
        public final Deque<Map<String, JsonElement>> undoStack = new ArrayDeque<>();
        public final Deque<Map<String, JsonElement>> redoStack = new ArrayDeque<>();

        State(Path lasmFile, AssemblyIo.Lasm assembly, Map<String, JsonElement> initial) {
            this.lasmFile = lasmFile;
            this.assembly = assembly;
            this.nameToId = TestFixtures.mapInputNamesToIds(assembly.graph);
            if (initial != null) this.overrides = TestFixtures.copyOverrides(initial);
        }

        String resolveId(String nameOrId) {
            return nameToId.getOrDefault(nameOrId, nameOrId);
        }

        void pushUndo() {
            undoStack.push(TestFixtures.copyOverrides(overrides));
            redoStack.clear();
        }
    }

    public record ReplayResult(boolean passed, int failedStepIndex, Step failedStep, String reason,
                               GraphEvaluator.Geometry finalGeometry, Map<String, JsonElement> finalOverrides) {}

    /** Executes {@code steps} against a disposable copy of {@code sourceLasm}. */
    public static ReplayResult replay(Path workDir, Path sourceLasm, Map<String, JsonElement> initialOverrides,
                                      List<Step> steps, List<Invariant> invariants) throws IOException {
        Files.createDirectories(workDir);
        Path copy = workDir.resolve(sourceLasm.getFileName());
        Files.copy(sourceLasm, copy, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        State state = new State(copy, AssemblyIo.read(copy), initialOverrides);
        GraphEvaluator.Geometry lastGeo = null;

        for (int i = 0; i < steps.size(); i++) {
            Step step = steps.get(i);
            apply(state, step);
            try {
                lastGeo = evaluate(state);
            } catch (RuntimeException ex) {
                return new ReplayResult(false, i, step, "Evaluation threw: " + ex.getMessage(), lastGeo, state.overrides);
            }
            for (Invariant inv : invariants) {
                String err = inv.check(state, lastGeo, step);
                if (err != null) {
                    return new ReplayResult(false, i, step, err, lastGeo, state.overrides);
                }
            }
        }
        if (lastGeo == null) lastGeo = evaluate(state);
        return new ReplayResult(true, -1, null, null, lastGeo, state.overrides);
    }

    private static void apply(State s, Step step) throws IOException {
        switch (step) {
            case SetInt p -> {
                s.pushUndo();
                s.overrides.put(s.resolveId(p.control()), new JsonPrimitive(p.value()));
            }
            case SetCurve c -> {
                s.pushUndo();
                s.overrides.put(s.resolveId(c.control()), c.curveJson().deepCopy());
            }
            case MoveCurvePoint m -> {
                String key = s.resolveId(m.control());
                JsonElement el = s.overrides.get(key);
                if (el != null && el.isJsonObject()) {
                    s.pushUndo();
                    JsonObject obj = el.getAsJsonObject().deepCopy();
                    JsonArray pts = obj.getAsJsonArray("points");
                    int idx = Math.clamp(m.index(), 0, pts.size() - 1);
                    JsonArray pt = pts.get(idx).getAsJsonArray();
                    pt.set(0, new JsonPrimitive(pt.get(0).getAsDouble() + m.dx()));
                    pt.set(1, new JsonPrimitive(pt.get(1).getAsDouble() + m.dy()));
                    pt.set(2, new JsonPrimitive(pt.get(2).getAsDouble() + m.dz()));
                    s.overrides.put(key, obj);
                }
            }
            case ReverseCurve r -> {
                String key = s.resolveId(r.control());
                JsonElement el = s.overrides.get(key);
                if (el != null && el.isJsonObject()) {
                    s.pushUndo();
                    JsonObject obj = el.getAsJsonObject().deepCopy();
                    JsonArray pts = obj.getAsJsonArray("points");
                    JsonArray rev = new JsonArray();
                    for (int i = pts.size() - 1; i >= 0; i--) rev.add(pts.get(i).deepCopy());
                    obj.add("points", rev);
                    s.overrides.put(key, obj);
                }
            }
            case ResetControl r -> {
                s.pushUndo();
                s.overrides.remove(s.resolveId(r.control()));
            }
            case ResetAll ignored -> {
                s.pushUndo();
                s.overrides.clear();
            }
            case Undo ignored -> {
                if (!s.undoStack.isEmpty()) {
                    s.redoStack.push(TestFixtures.copyOverrides(s.overrides));
                    s.overrides = s.undoStack.pop();
                }
            }
            case Redo ignored -> {
                if (!s.redoStack.isEmpty()) {
                    s.undoStack.push(TestFixtures.copyOverrides(s.overrides));
                    s.overrides = s.redoStack.pop();
                }
            }
            case Reload ignored -> {
                s.assembly = AssemblyIo.read(s.lasmFile);
                s.nameToId = TestFixtures.mapInputNamesToIds(s.assembly.graph);
            }
            case UpgradeSource up -> {
                Files.copy(up.newLasmFile(), s.lasmFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                s.assembly = AssemblyIo.read(s.lasmFile);
                s.nameToId = TestFixtures.mapInputNamesToIds(s.assembly.graph);
            }
        }
    }

    private static GraphEvaluator.Geometry evaluate(State s) {
        return new GraphEvaluator(s.assembly.graph, new WorkbenchFiles(s.lasmFile.getParent()), s.overrides)
                .geometry(s.assembly.graph.output);
    }

    /** Deterministic invariant: output must be nonempty and have no blocking diagnostics. */
    public static Invariant noBlockingDiagnostics() {
        return (s, g, step) -> {
            if (g == null) return "Null geometry";
            String block = Diagnostic.blockReason(g);
            return block == null ? null : "Blocking diagnostic: " + block;
        };
    }

    /**
     * Generic double-offset detector (no motorway logic): given a width/spacing parameter and the
     * expected per-unit shift along {@code axis} (0=X, 1=Y, 2=Z), checks that changing the parameter
     * shifts the minimum bound of geometry driven by a saved curve by at most {@code expectedShiftPerUnit * delta + tolerance}.
     */
    public static String checkSingleOffsetInvariant(Path workDir, Path lasmFile, String paramName,
                                                    int baseVal, int bumpedVal,
                                                    String curveName, JsonObject curveJson,
                                                    int axis, double expectedShiftPerUnit, double tolerance) throws IOException {
        AssemblyIo.Lasm asm = AssemblyIo.read(lasmFile);
        Map<String, String> ids = TestFixtures.mapInputNamesToIds(asm.graph);
        Map<String, JsonElement> base = new LinkedHashMap<>();
        base.put(ids.get(curveName), curveJson.deepCopy());
        base.put(ids.get(paramName), new JsonPrimitive(baseVal));

        Map<String, JsonElement> bumped = TestFixtures.copyOverrides(base);
        bumped.put(ids.get(paramName), new JsonPrimitive(bumpedVal));

        GraphEvaluator.Geometry g0 = new GraphEvaluator(asm.graph, new WorkbenchFiles(lasmFile.getParent()), base)
                .geometry(asm.graph.output);
        GraphEvaluator.Geometry g1 = new GraphEvaluator(asm.graph, new WorkbenchFiles(lasmFile.getParent()), bumped)
                .geometry(asm.graph.output);

        double actualShift = g1.bounds().min().get(axis) - g0.bounds().min().get(axis);
        double expected = (bumpedVal - baseVal) * expectedShiftPerUnit;
        if (Math.abs(actualShift - expected) > tolerance) {
            return String.format(Locale.ROOT,
                    "Offset invariant violated for %s (%d->%d) on curve %s axis=%d: expected shift %.1f (+/-%.1f), got %.1f",
                    paramName, baseVal, bumpedVal, curveName, axis, expected, tolerance, actualShift);
        }
        return null;
    }

    /**
     * Greedy delta-debugging shrinker returning the smallest failing subsequence of {@code steps}.
     */
    public static List<Step> minimizeFailingSequence(Path workDir, Path sourceLasm,
                                                     Map<String, JsonElement> initialOverrides,
                                                     List<Step> failingSteps,
                                                     List<Invariant> invariants) throws IOException {
        List<Step> current = new ArrayList<>(failingSteps);
        boolean reduced = true;
        int attempt = 0;
        while (reduced && current.size() > 1) {
            reduced = false;
            for (int i = 0; i < current.size(); i++) {
                List<Step> candidate = new ArrayList<>(current);
                candidate.remove(i);
                ReplayResult r = replay(workDir.resolve("min_" + attempt++), sourceLasm, initialOverrides, candidate, invariants);
                if (!r.passed()) {
                    current = candidate;
                    reduced = true;
                    break;
                }
            }
        }
        return List.copyOf(current);
    }

    /** Compares two geometries for exact block positions and block states. */
    public static boolean sameBlocks(GraphEvaluator.Geometry a, GraphEvaluator.Geometry b) {
        if (a.blocks.size() != b.blocks.size()) return false;
        for (var e : a.blocks.entrySet()) {
            GraphEvaluator.Cell other = b.blocks.get(e.getKey());
            if (other == null || !e.getValue().state().equals(other.state())) return false;
        }
        return true;
    }
}
