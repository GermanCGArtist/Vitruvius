package dev.vitruvius.editor.workbench;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.vitruvius.editor.core.Vec3i;

import java.util.*;

/**
 * Pure-Java inspection overlay model: changed blocks, broken boundaries, clearance violations,
 * simulated block-light coverage estimates, saved test poses, and one-click before/after comparison.
 */
public record InspectionOverlayData(
        Set<Vec3i> changedAdded,
        Set<Vec3i> changedRemoved,
        Set<Vec3i> changedModified,
        Set<Vec3i> brokenBoundaries,
        Set<Vec3i> clearanceViolations,
        Set<Vec3i> darkCells
) {
    /** Explicit disclaimer shown whenever simulated light coverage is displayed. */
    public static final String LIGHT_ESTIMATE_LABEL =
            "Simulated light estimate (approximate block-light flood; verify actual in-game light separately)";

    private static final Vec3i[] DIRS = {
            new Vec3i(1, 0, 0), new Vec3i(-1, 0, 0),
            new Vec3i(0, 0, 1), new Vec3i(0, 0, -1),
            new Vec3i(0, 1, 0), new Vec3i(0, -1, 0)
    };

    /** Saved named parameter override preset for repeatable pose testing and before/after diffs. */
    public record SavedPose(String name, Map<String, JsonElement> overrides) {
        public SavedPose {
            Map<String, JsonElement> copy = new LinkedHashMap<>();
            if (overrides != null) overrides.forEach((k, v) -> copy.put(k, v.deepCopy()));
            overrides = Collections.unmodifiableMap(copy);
        }

        public JsonObject toJson() {
            JsonObject root = new JsonObject();
            root.addProperty("name", name);
            JsonObject ov = new JsonObject();
            overrides.forEach((k, v) -> ov.add(k, v.deepCopy()));
            root.add("overrides", ov);
            return root;
        }

        public static SavedPose fromJson(JsonObject obj) {
            String name = obj.has("name") ? obj.get("name").getAsString() : "Pose";
            Map<String, JsonElement> ov = new LinkedHashMap<>();
            if (obj.has("overrides") && obj.get("overrides").isJsonObject()) {
                for (var e : obj.getAsJsonObject("overrides").entrySet()) {
                    ov.put(e.getKey(), e.getValue().deepCopy());
                }
            }
            return new SavedPose(name, ov);
        }
    }

    /** Human-readable before/after comparison summary. */
    public String comparisonSummary() {
        return "+" + changedAdded.size() + " -" + changedRemoved.size() + " ~" + changedModified.size()
                + " | broken=" + brokenBoundaries.size()
                + " clearance=" + clearanceViolations.size()
                + " dark(sim)=" + darkCells.size();
    }

    public static InspectionOverlayData compute(
            GraphEvaluator.Geometry current,
            GraphEvaluator.Geometry baseline,
            int minClearance,
            int minLightLevel
    ) {
        Set<Vec3i> added = new LinkedHashSet<>();
        Set<Vec3i> removed = new LinkedHashSet<>();
        Set<Vec3i> modified = new LinkedHashSet<>();
        if (baseline != null && current != null) {
            for (var e : current.blocks.entrySet()) {
                var old = baseline.blocks.get(e.getKey());
                if (old == null) added.add(e.getKey());
                else if (!old.state().equals(e.getValue().state())) modified.add(e.getKey());
            }
            for (var p : baseline.blocks.keySet()) {
                if (!current.blocks.containsKey(p)) removed.add(p);
            }
        }

        Set<Vec3i> broken = new LinkedHashSet<>();
        Set<Vec3i> clearance = new LinkedHashSet<>();
        Set<Vec3i> dark = new LinkedHashSet<>();
        if (current != null && !current.blocks.isEmpty()) {
            // Broken barrier/boundary gaps via GeometryAnalyzer
            GeometryAnalyzer analyzer = new GeometryAnalyzer();
            for (var issue : analyzer.scan(current)) {
                if (issue.kind().endsWith("_gap") || issue.kind().equals("isolated_post")) {
                    broken.add(issue.box().min());
                }
            }

            // Clearance check above exposed tops
            int clr = Math.max(0, minClearance);
            if (clr > 0) {
                for (Vec3i p : current.blocks.keySet()) {
                    if (current.blocks.containsKey(p.add(DIRS[4]))) continue;
                    for (int y = 1; y <= clr; y++) {
                        if (current.blocks.containsKey(new Vec3i(p.x(), p.y() + y, p.z()))) {
                            clearance.add(p);
                            break;
                        }
                    }
                }
            }

            // Simulated block-light BFS flood (approximate screening estimate only!)
            if (minLightLevel > 0) {
                Map<Vec3i, Integer> light = new HashMap<>();
                ArrayDeque<Vec3i> q = new ArrayDeque<>();
                for (var e : current.blocks.entrySet()) {
                    int emit = emissionOf(e.getValue().state());
                    if (emit > 0) {
                        Vec3i p = e.getKey();
                        light.put(p, emit);
                        q.add(p);
                    }
                }
                while (!q.isEmpty()) {
                    Vec3i p = q.poll();
                    int lv = light.get(p);
                    if (lv <= 1) continue;
                    for (Vec3i d : DIRS) {
                        Vec3i n = p.add(d);
                        var cell = current.blocks.get(n);
                        if (cell != null && !GeometryAnalyzer.partial(cell) && emissionOf(cell.state()) == 0) continue;
                        if (light.getOrDefault(n, 0) < lv - 1) {
                            light.put(n, lv - 1);
                            q.add(n);
                        }
                    }
                }
                for (Vec3i p : current.blocks.keySet()) {
                    Vec3i above = p.add(DIRS[4]);
                    if (current.blocks.containsKey(above)) continue;
                    if (light.getOrDefault(above, 0) < minLightLevel) {
                        dark.add(above);
                    }
                }
            }
        }
        return new InspectionOverlayData(added, removed, modified, broken, clearance, dark);
    }

    private static int emissionOf(String state) {
        if (state == null) return 0;
        String id = state;
        int br = id.indexOf('[');
        if (br >= 0) id = id.substring(0, br);
        if (id.contains("glowstone") || id.contains("sea_lantern") || id.contains("shroomlight")
                || id.contains("lantern") || id.contains("end_rod") || id.contains("beacon")
                || id.contains("redstone_lamp") && state.contains("lit=true")) return 15;
        if (id.contains("torch")) return 14;
        if (id.contains("soul_torch") || id.contains("soul_lantern")) return 10;
        return 0;
    }
}
