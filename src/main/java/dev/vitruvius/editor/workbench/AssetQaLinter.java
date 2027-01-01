package dev.vitruvius.editor.workbench;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.Diagnostic.Severity;
import dev.vitruvius.editor.workbench.GraphEvaluator.Cell;
import dev.vitruvius.editor.workbench.GraphEvaluator.Geometry;

import java.util.*;

/**
 * Pure-Java state & connection linter for procedural {@link Geometry}: flags bare/unconnected
 * walls, iron bars, panes, and fences; isolated wall blocks; torches resting on railings;
 * unpaired rail ends; and (optionally) {@link StructuralValidator} floating/overlap issues.
 * <p>
 * Minecraft-free on purpose so it runs headlessly in {@link WorkbenchCli}, unit tests, and
 * viewport QA overlays without bootstrapping the game.
 */
public final class AssetQaLinter {
    private AssetQaLinter() {}

    private static final int MAX_LISTED = 32;
    private static final Vec3i[] CARDINAL = {
            new Vec3i(1, 0, 0), new Vec3i(-1, 0, 0),
            new Vec3i(0, 0, 1), new Vec3i(0, 0, -1)
    };

    /** Aggregated lint result suitable for CLI text, JSON/MCP payloads, and overlay markers. */
    public record Report(
            List<Diagnostic> diagnostics,
            Map<String, Integer> countsByKind,
            int errors,
            int warnings,
            long volume,
            int blockCount
    ) {
        public static final long WORKBENCH_VOLUME_LIMIT = 16_000_000L;

        public boolean overVolumeLimit() {
            return volume >= WORKBENCH_VOLUME_LIMIT;
        }

        public String summaryLine() {
            return "blocks=" + blockCount
                    + ", vol=" + volume + (overVolumeLimit() ? " (OVER 16M LIMIT)" : "")
                    + ", errors=" + errors
                    + ", warnings=" + warnings
                    + (countsByKind.isEmpty() ? "" : ", kinds=" + countsByKind);
        }

        public JsonObject toJson() {
            JsonObject out = new JsonObject();
            out.addProperty("blocks", blockCount);
            out.addProperty("volume", volume);
            out.addProperty("over_volume_limit", overVolumeLimit());
            out.addProperty("errors", errors);
            out.addProperty("warnings", warnings);
            JsonObject kinds = new JsonObject();
            countsByKind.forEach(kinds::addProperty);
            out.add("counts_by_kind", kinds);
            JsonArray items = new JsonArray();
            for (Diagnostic d : diagnostics) {
                JsonObject o = new JsonObject();
                o.addProperty("id", d.id());
                o.addProperty("severity", d.severity().name());
                o.addProperty("title", d.title());
                o.addProperty("message", d.message());
                o.addProperty("suggestion", d.suggestion());
                o.addProperty("blocks", d.blocks());
                JsonArray pos = new JsonArray();
                int limit = Math.min(MAX_LISTED, d.positions().size());
                for (int i = 0; i < limit; i++) {
                    Vec3d p = d.positions().get(i);
                    JsonArray xyz = new JsonArray();
                    xyz.add((int) Math.round(p.x()));
                    xyz.add((int) Math.round(p.y()));
                    xyz.add((int) Math.round(p.z()));
                    pos.add(xyz);
                }
                o.add("positions", pos);
                items.add(o);
            }
            out.add("diagnostics", items);
            return out;
        }
    }

    /** Runs connection/state lint checks only (fast, no flood-fill). */
    public static Report lint(Geometry geometry) {
        return lint(geometry, null, false);
    }

    /**
     * Runs connection/state lint checks on {@code geometry}. When {@code includeStructural} is true,
     * also merges {@link StructuralValidator#floatingBlocks} and {@link StructuralValidator#mergeOverlaps}.
     */
    public static Report lint(Geometry geometry, Origin source, boolean includeStructural) {
        if (geometry == null) {
            return new Report(List.of(), Map.of(), 0, 0, 0L, 0);
        }
        if (geometry.blocks.isEmpty()) {
            if (geometry.notes == null || geometry.notes.diagnostics.isEmpty()) {
                return new Report(List.of(), Map.of(), 0, 0, 0L, 0);
            }
            List<Diagnostic> evalOnly = List.copyOf(geometry.notes.diagnostics);
            Map<String, Integer> evalCounts = new LinkedHashMap<>();
            int errs = 0, warns = 0;
            for (Diagnostic d : evalOnly) {
                evalCounts.merge("eval:" + d.id(), Math.max(1, d.positions().size()), Integer::sum);
                if (d.severity() == Severity.ERROR) errs++;
                else if (d.severity() == Severity.WARNING) warns++;
            }
            return new Report(evalOnly, Collections.unmodifiableMap(evalCounts), errs, warns, 0L, 0);
        }

        Box bounds = geometry.bounds();
        long volume = (long) Math.max(0, bounds.size().x())
                * Math.max(0, bounds.size().y())
                * Math.max(0, bounds.size().z());
        int minX = bounds.min().x(), maxX = bounds.maxExclusive().x() - 1;
        int minZ = bounds.min().z(), maxZ = bounds.maxExclusive().z() - 1;

        List<Vec3i> bareWalls = new ArrayList<>();
        List<Vec3i> isolatedWalls = new ArrayList<>();
        List<Vec3i> bareConnectors = new ArrayList<>();
        List<Vec3i> torchesOnWalls = new ArrayList<>();
        List<Vec3i> unpairedRails = new ArrayList<>();

        for (var entry : geometry.blocks.entrySet()) {
            Vec3i p = entry.getKey();
            String state = entry.getValue().state();
            String id = shortId(state);

            if (isWallBlock(id)) {
                if (!hasExplicitWallProperties(state)) {
                    bareWalls.add(p);
                }
                // Edge walls may intentionally continue into adjacent world terrain or roads.
                boolean onEdge = p.x() == minX || p.x() == maxX || p.z() == minZ || p.z() == maxZ;
                if (!onEdge && !hasWallOrSolidNeighbor(geometry, p)) {
                    isolatedWalls.add(p);
                }
                String aboveState = stateAt(geometry, p.x(), p.y() + 1, p.z());
                if (aboveState != null && isStandingTorch(shortId(aboveState))) {
                    torchesOnWalls.add(new Vec3i(p.x(), p.y() + 1, p.z()));
                }
            } else if (isCrossConnector(id)) {
                if (!hasAnyProperties(state) && hasCrossNeighbor(geometry, p)) {
                    bareConnectors.add(p);
                }
                String aboveState = stateAt(geometry, p.x(), p.y() + 1, p.z());
                if (aboveState != null && isStandingTorch(shortId(aboveState))) {
                    torchesOnWalls.add(new Vec3i(p.x(), p.y() + 1, p.z()));
                }
            } else if (isRail(id)) {
                if (!hasRailNeighbor(geometry, p)) {
                    unpairedRails.add(p);
                }
            }
        }

        List<Diagnostic> out = new ArrayList<>();
        Map<String, Integer> counts = new LinkedHashMap<>();

        // Include Python/node validation diagnostics emitted during graph evaluation.
        Set<Diagnostic.Key> seenKeys = new HashSet<>();
        if (geometry.notes != null && !geometry.notes.diagnostics.isEmpty()) {
            for (Diagnostic d : geometry.notes.diagnostics) {
                if (seenKeys.add(d.key())) {
                    out.add(d);
                    counts.merge("eval:" + d.id(), Math.max(1, d.positions().size()), Integer::sum);
                }
            }
        }

        addList(out, counts, source, "bare-wall", Severity.WARNING,
                "Bare unconnected wall state",
                "Wall block is missing explicit connection properties (up/north/east/south/west).",
                bareWalls,
                "Run NeighborConnections.connect() or emit explicit wall state properties.");
        addList(out, counts, source, "isolated-wall", Severity.WARNING,
                "Isolated wall block",
                "Wall block has no neighboring wall, connector, or solid block within 1 block horizontally.",
                isolatedWalls,
                "Connect it to an adjacent railing/block or remove the stray post.");
        addList(out, counts, source, "bare-connector", Severity.WARNING,
                "Bare unconnected iron bars/pane/fence",
                "Connector block omits directional properties despite having adjacent connectable blocks.",
                bareConnectors,
                "Run NeighborConnections.connect() or set explicit north/east/south/west booleans.");
        addList(out, counts, source, "torch-on-railing", Severity.WARNING,
                "Torch placed on top of railing",
                "Standing torch sits directly on a wall/fence/iron_bars/pane post.",
                torchesOnWalls,
                "Offset the torch onto a dedicated curb, deck, or lamp post.");
        addList(out, counts, source, "unpaired-rail", Severity.WARNING,
                "Unpaired rail block",
                "Rail has no adjacent rail block horizontally (or +/-1 vertically).",
                unpairedRails,
                "Connect the rail run or remove the stray rail segment.");

        if (volume >= Report.WORKBENCH_VOLUME_LIMIT) {
            counts.put("volume-limit", 1);
            out.add(new Diagnostic(
                    "volume-limit", Severity.ERROR,
                    "Bounding volume exceeds 16M Workbench limit",
                    "Volume is " + volume + " cells (limit " + Report.WORKBENCH_VOLUME_LIMIT + ").",
                    source, null, List.of(), List.of(), List.of(),
                    List.of(Vec3d.of(bounds.min())), List.of(Vec3d.of(bounds.min()), Vec3d.of(bounds.maxExclusive())),
                    "Split the asset into smaller assemblies or tighten the bounding box.",
                    List.of(), true, Placement.IDENTITY));
        }

        if (includeStructural) {
            List<Diagnostic> structural = new ArrayList<>();
            structural.addAll(StructuralValidator.floatingBlocks(source, geometry));
            structural.addAll(StructuralValidator.mergeOverlaps(source, geometry));
            for (Diagnostic d : structural) {
                out.add(d);
                counts.merge(d.id(), Math.max(1, d.positions().size()), Integer::sum);
            }
        }

        int errors = 0, warnings = 0;
        for (Diagnostic d : out) {
            if (d.severity() == Severity.ERROR) errors++;
            else if (d.severity() == Severity.WARNING) warnings++;
        }
        return new Report(List.copyOf(out), Collections.unmodifiableMap(counts), errors, warnings, volume, geometry.blocks.size());
    }

    private static void addList(List<Diagnostic> out, Map<String, Integer> counts, Origin source,
                                String id, Severity severity, String title, String message,
                                List<Vec3i> coords, String suggestion) {
        if (coords.isEmpty()) return;
        coords.sort(Comparator.comparingInt(Vec3i::y).thenComparingInt(Vec3i::x).thenComparingInt(Vec3i::z));
        counts.put(id, coords.size());
        List<Vec3d> positions = coords.stream().limit(MAX_LISTED).map(Vec3d::of).toList();
        Vec3i first = coords.getFirst();
        String fullTitle = coords.size() == 1 ? title : title + " (" + coords.size() + ")";
        String fullMsg = message + " First at (" + first.x() + ", " + first.y() + ", " + first.z() + ").";
        out.add(new Diagnostic(id, severity, fullTitle, fullMsg, source, null,
                List.of(), List.of(), List.of(), positions, null, suggestion, List.of(),
                severity == Severity.ERROR, Placement.IDENTITY));
    }

    private static boolean hasWallOrSolidNeighbor(Geometry geometry, Vec3i p) {
        for (Vec3i d : CARDINAL) {
            for (int dy = -1; dy <= 1; dy++) {
                String n = stateAt(geometry, p.x() + d.x(), p.y() + dy, p.z() + d.z());
                if (n == null) continue;
                String nid = shortId(n);
                if (isWallBlock(nid) || isCrossConnector(nid) || isLikelySolid(nid)) return true;
            }
        }
        return false;
    }

    private static boolean hasCrossNeighbor(Geometry geometry, Vec3i p) {
        for (Vec3i d : CARDINAL) {
            String n = stateAt(geometry, p.x() + d.x(), p.y(), p.z() + d.z());
            if (n == null) continue;
            String nid = shortId(n);
            if (isWallBlock(nid) || isCrossConnector(nid) || isLikelySolid(nid)) return true;
        }
        return false;
    }

    private static boolean hasRailNeighbor(Geometry geometry, Vec3i p) {
        for (Vec3i d : CARDINAL) {
            for (int dy = -1; dy <= 1; dy++) {
                String n = stateAt(geometry, p.x() + d.x(), p.y() + dy, p.z() + d.z());
                if (n != null && isRail(shortId(n))) return true;
            }
        }
        return false;
    }

    private static String stateAt(Geometry geometry, int x, int y, int z) {
        Cell c = geometry.blocks.get(new Vec3i(x, y, z));
        return c == null ? null : c.state();
    }

    private static boolean hasAnyProperties(String state) {
        return state != null && state.indexOf('[') >= 0 && state.indexOf(']') > state.indexOf('[');
    }

    private static boolean hasExplicitWallProperties(String state) {
        return hasAnyProperties(state) && state.contains("up=");
    }

    static String shortId(String state) {
        if (state == null) return "";
        int bracket = state.indexOf('[');
        String id = bracket >= 0 ? state.substring(0, bracket) : state;
        int colon = id.indexOf(':');
        return colon >= 0 ? id.substring(colon + 1) : id;
    }

    static boolean isWallBlock(String id) {
        if (id == null || !id.endsWith("_wall")) return false;
        return !id.endsWith("_wall_sign") && !id.endsWith("_wall_torch")
                && !id.endsWith("_wall_banner") && !id.endsWith("_wall_fan")
                && !id.endsWith("_wall_head") && !id.endsWith("_wall_skull");
    }

    static boolean isCrossConnector(String id) {
        if (id == null) return false;
        return id.equals("iron_bars") || id.endsWith("_pane")
                || (id.endsWith("_fence") && !id.endsWith("_fence_gate"));
    }

    static boolean isRail(String id) {
        return id != null && (id.equals("rail") || id.equals("powered_rail")
                || id.equals("detector_rail") || id.equals("activator_rail"));
    }

    static boolean isStandingTorch(String id) {
        return "torch".equals(id) || "soul_torch".equals(id) || "redstone_torch".equals(id);
    }

    private static boolean isLikelySolid(String id) {
        if (id.isEmpty() || id.equals("air") || id.equals("cave_air") || id.equals("void_air")) return false;
        if (id.equals("water") || id.equals("lava") || isStandingTorch(id) || isRail(id)) return false;
        if (id.endsWith("_torch") || id.endsWith("_sign") || id.endsWith("_button")
                || id.endsWith("_pressure_plate") || id.endsWith("_carpet")) return false;
        return true;
    }
}
