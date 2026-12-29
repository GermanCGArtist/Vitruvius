package dev.vitruvius.editor.workbench;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.*;

/**
 * Machine-readable evaluation and validation report shared by {@link WorkbenchCli} and editor diagnostics.
 */
public record EvaluationReport(
        String status,
        boolean placeable,
        int blocks,
        int regions,
        int overlaps,
        long evalMs,
        Map<String, Integer> componentCounts,
        List<DiagnosticEntry> diagnostics,
        String error
) {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public record DiagnosticEntry(
            String severity,
            String code,
            boolean blocking,
            String node,
            String input,
            List<double[]> coordinates,
            String title,
            String message,
            String suggestion
    ) {}

    public EvaluationReport {
        componentCounts = Collections.unmodifiableMap(new TreeMap<>(componentCounts == null ? Map.of() : componentCounts));
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
    }

    /** Builds a report from an evaluated {@link GraphEvaluator.Geometry}. */
    public static EvaluationReport fromGeometry(AssemblyGraph graph, GraphEvaluator.Geometry geo, long evalMs) {
        List<Diagnostic> dedup = deduplicate(geo.notes.diagnostics);
        boolean blocked = dedup.stream().anyMatch(Diagnostic::blocks);
        boolean warned = dedup.stream().anyMatch(d -> d.severity() == Diagnostic.Severity.WARNING);
        String status = blocked ? "BLOCKED" : warned ? "WARNING" : "OK";

        Map<String, Integer> counts = new TreeMap<>();
        var primary = SceneOutput.assignPrimaryGroups(geo);
        for (var p : geo.blocks.keySet()) {
            String key = primary.getOrDefault(p, primary.isEmpty() ? "(ungrouped)" : "Other");
            counts.merge(key, 1, Integer::sum);
        }

        List<DiagnosticEntry> entries = new ArrayList<>(dedup.size());
        for (Diagnostic d : dedup) {
            var node = (d.source() == null || graph == null) ? null : d.source().find(graph);
            String nodeName = node != null ? node.name : (d.source() == null ? null : d.source().node());
            String input = resolveInputControl(graph, d);
            List<double[]> coords = new ArrayList<>();
            for (Vec3d pos : d.positions()) {
                Vec3d moved = d.frame().point(pos);
                coords.add(new double[]{moved.x(), moved.y(), moved.z()});
            }
            entries.add(new DiagnosticEntry(
                    d.severity().name(),
                    d.id(),
                    d.blocks(),
                    nodeName,
                    input,
                    coords,
                    d.title(),
                    d.message(),
                    d.suggestion()));
        }
        return new EvaluationReport(status, !blocked, geo.blocks.size(), geo.regions.size(),
                geo.overlaps, evalMs, counts, entries, null);
    }

    /** Builds an error report for unreadable, parse-failed, or node-failed files. */
    public static EvaluationReport fromError(String status, String message) {
        return new EvaluationReport(status, false, 0, 0, 0, 0L, Map.of(), List.of(), message);
    }

    /**
     * Deduplicates diagnostics by {@code (source, id, severity, title, message)} while preserving order.
     */
    public static List<Diagnostic> deduplicate(List<Diagnostic> raw) {
        if (raw == null || raw.isEmpty()) return List.of();
        record DedupKey(Origin source, String id, Diagnostic.Severity severity, String title, String message) {}
        Set<DedupKey> seen = new LinkedHashSet<>();
        List<Diagnostic> out = new ArrayList<>(raw.size());
        for (Diagnostic d : raw) {
            if (seen.add(new DedupKey(d.source(), d.id(), d.severity(), d.title(), d.message()))) {
                out.add(d);
            }
        }
        return List.copyOf(out);
    }

    /**
     * Best-effort resolution of the exposed parameter/input control associated with a diagnostic.
     * Checks explicit curve source, {@code SET_PARAMETER} fixes, and upstream input nodes feeding {@code d.source()}.
     */
    public static String resolveInputControl(AssemblyGraph graph, Diagnostic d) {
        if (graph == null || d == null) return null;
        if (d.curve() != null) {
            var c = d.curve().find(graph);
            if (c != null && c.name != null && !c.name.isBlank()) return c.name;
            return d.curve().node();
        }
        for (Diagnostic.Fix fix : d.fixes()) {
            if (fix.kind() == Diagnostic.FixKind.SET_PARAMETER && fix.parameter() != null && !fix.parameter().isBlank()) {
                String p = fix.parameter();
                int slash = p.indexOf('/');
                String id = slash > 0 ? p.substring(0, slash) : p;
                var n = findNodeDeep(graph, id);
                return n != null && n.name != null && !n.name.isBlank() ? n.name : id;
            }
        }
        if (d.source() != null) {
            List<String> upstream = findUpstreamInputs(graph, d.source());
            if (!upstream.isEmpty()) return upstream.getFirst();
        }
        return null;
    }

    /** Resolves all distinct affected input control IDs for a diagnostic (for focus and per-control reset). */
    public static List<String> resolveAffectedControlIds(AssemblyGraph graph, Diagnostic d) {
        if (graph == null || d == null) return List.of();
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        if (d.curve() != null) {
            String cid = findRootInputIdForPath(graph, d.curve());
            if (cid != null) ids.add(cid);
        }
        for (Diagnostic.Fix fix : d.fixes()) {
            if (fix.kind() == Diagnostic.FixKind.SET_PARAMETER && fix.parameter() != null && !fix.parameter().isBlank()) {
                String p = fix.parameter();
                int slash = p.indexOf('/');
                String ref = slash > 0 ? p.substring(0, slash) : p;
                for (AssemblyGraph.Node n : graph.nodes) {
                    if (n.parameter() && (n.id.equals(ref) || ref.equals(n.name))) ids.add(n.id);
                }
            }
        }
        if (ids.isEmpty() && d.source() != null) {
            ids.addAll(findRootUpstreamInputIds(graph, d.source()));
        }
        return List.copyOf(ids);
    }

    private static String findRootInputIdForPath(AssemblyGraph root, Origin origin) {
        var n = origin.find(root);
        if (n != null && n.parameter() && origin.path().isEmpty()) return n.id;
        return findRootUpstreamInputIds(root, origin).stream().findFirst().orElse(null);
    }

    private static List<String> findUpstreamInputs(AssemblyGraph root, Origin origin) {
        List<String> ids = findRootUpstreamInputIds(root, origin);
        List<String> names = new ArrayList<>(ids.size());
        for (String id : ids) {
            var n = root.find(id);
            names.add(n != null && n.name != null && !n.name.isBlank() ? n.name : id);
        }
        return names;
    }

    private static List<String> findRootUpstreamInputIds(AssemblyGraph root, Origin origin) {
        LinkedHashSet<String> found = new LinkedHashSet<>();
        // Walk into the assembly containing the diagnostic node, collect wired parameter ports,
        // and map them back up to root input IDs.
        List<String> path = origin.path();
        AssemblyGraph cur = root;
        for (String asmId : path) {
            var asmNode = cur.nodes.stream().filter(n -> n.id.equals(asmId)).findFirst().orElse(null);
            if (asmNode == null || asmNode.assembly == null) return List.of();
            cur = asmNode.assembly;
        }
        var target = cur.nodes.stream().filter(n -> n.id.equals(origin.node())).findFirst().orElse(null);
        if (target == null) return List.of();

        Set<String> localInputs = new LinkedHashSet<>();
        Deque<AssemblyGraph.Node> q = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        q.add(target);
        visited.add(target.id);
        while (!q.isEmpty()) {
            AssemblyGraph.Node n = q.poll();
            if (n.parameter()) { localInputs.add(n.id); continue; }
            for (String wire : n.inputs.values()) {
                String srcId = AssemblyGraph.sourceId(wire);
                if (visited.add(srcId)) {
                    var src = cur.nodes.stream().filter(x -> x.id.equals(srcId)).findFirst().orElse(null);
                    if (src != null) q.add(src);
                }
            }
        }
        if (path.isEmpty()) {
            found.addAll(localInputs);
        } else {
            // Map local input IDs back up through parent assembly node sockets
            Set<String> currentPorts = localInputs;
            for (int depth = path.size() - 1; depth >= 0; depth--) {
                AssemblyGraph parent = root;
                for (int k = 0; k < depth; k++) {
                    String aid = path.get(k);
                    var an = parent.nodes.stream().filter(x -> x.id.equals(aid)).findFirst().orElse(null);
                    if (an == null || an.assembly == null) return List.of();
                    parent = an.assembly;
                }
                String asmId = path.get(depth);
                var asmNode = parent.nodes.stream().filter(x -> x.id.equals(asmId)).findFirst().orElse(null);
                if (asmNode == null) break;
                Set<String> nextPorts = new LinkedHashSet<>();
                for (String portId : currentPorts) {
                    String wire = asmNode.inputs.get(portId);
                    if (wire == null) continue;
                    String srcId = AssemblyGraph.sourceId(wire);
                    var srcNode = parent.nodes.stream().filter(x -> x.id.equals(srcId)).findFirst().orElse(null);
                    if (srcNode != null && srcNode.parameter()) nextPorts.add(srcNode.id);
                }
                currentPorts = nextPorts;
            }
            found.addAll(currentPorts);
        }
        return List.copyOf(found);
    }

    private static AssemblyGraph.Node findNodeDeep(AssemblyGraph g, String idOrName) {
        for (AssemblyGraph.Node n : g.nodes) {
            if (n.id.equals(idOrName) || idOrName.equals(n.name)) return n;
        }
        for (AssemblyGraph.Node n : g.nodes) {
            if (n.assembly != null) {
                var sub = findNodeDeep(n.assembly, idOrName);
                if (sub != null) return sub;
            }
        }
        return null;
    }

    public String toJson() {
        return GSON.toJson(toJsonObject());
    }

    public JsonObject toJsonObject() {
        JsonObject o = new JsonObject();
        o.addProperty("status", status);
        o.addProperty("placeable", placeable);
        o.addProperty("blocks", blocks);
        o.addProperty("regions", regions);
        o.addProperty("overlaps", overlaps);
        o.addProperty("evalMs", evalMs);
        JsonObject cc = new JsonObject();
        componentCounts.forEach(cc::addProperty);
        o.add("componentCounts", cc);
        JsonArray arr = new JsonArray();
        for (DiagnosticEntry d : diagnostics) {
            JsonObject dj = new JsonObject();
            dj.addProperty("severity", d.severity());
            dj.addProperty("code", d.code());
            dj.addProperty("blocking", d.blocking());
            if (d.node() != null) dj.addProperty("node", d.node());
            else dj.add("node", com.google.gson.JsonNull.INSTANCE);
            if (d.input() != null) dj.addProperty("input", d.input());
            else dj.add("input", com.google.gson.JsonNull.INSTANCE);
            if (!d.coordinates().isEmpty()) {
                JsonArray cs = new JsonArray();
                for (double[] c : d.coordinates()) {
                    JsonArray pt = new JsonArray();
                    pt.add(c[0]);
                    pt.add(c[1]);
                    pt.add(c[2]);
                    cs.add(pt);
                }
                dj.add("coordinates", cs);
            }
            dj.addProperty("title", d.title());
            dj.addProperty("message", d.message());
            dj.addProperty("suggestion", d.suggestion());
            arr.add(dj);
        }
        o.add("diagnostics", arr);
        if (error != null) o.addProperty("error", error);
        return o;
    }
}
