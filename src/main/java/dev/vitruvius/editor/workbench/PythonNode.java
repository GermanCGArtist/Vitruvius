package dev.vitruvius.editor.workbench;

import com.google.gson.JsonObject;
import dev.vitruvius.heavymatica.core.RegionRole;
import dev.vitruvius.editor.workbench.GraphEvaluator.Region;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.GraphEvaluator.Cell;
import dev.vitruvius.editor.workbench.GraphEvaluator.Geometry;
import dev.vitruvius.editor.workbench.PyScript.Builtin;
import dev.vitruvius.editor.workbench.PyScript.Tuple;

import java.util.*;
import java.util.function.BooleanSupplier;

/**
 * Houdini's Python SOP for the workbench: a script edits {@code geo}, which starts as a copy of the first input.
 * See {@link #DEFAULT_CODE} and {@link #HELP} for what a script can use.
 */
public final class PythonNode {
    private PythonNode() {}

    /** Most steps (statements, loop turns, calls) one run may take. */
    public static final long BUDGET = 50_000_000L;

    public static final String DEFAULT_CODE = """
            # geo starts as a copy of the first input; change it here.
            # Inputs: geo1, geo2 (read only), a, b, c (numbers), seed. Help: see the node's tooltip.
            import math

            for x in range(16):
                for z in range(16):
                    h = int(3 + 2 * math.sin(x * 0.5) + 2 * math.cos(z * 0.4))
                    for y in range(h):
                        geo.set(x, y, z, "minecraft:stone_bricks" if y < h - 1 else "minecraft:moss_block")
            """;

    public static final String HELP = """
            Python (a built-in subset: no imports but math and random).
            geo: the output, a copy of input 1. geo1, geo2: the inputs (read only). a, b, c: number inputs. seed.
            Custom UI params (replaces A/B/C & exposes sockets):
              # @param style choice "Tree Type" Oak Pine Willow
              # @param height int "Height" 20 4 48   |   # @param spread float "Spread" 1.0 0.5 2.2
              # @param details bool "Details" true   |   # @param bark block "Bark" "minecraft:oak_wood"
            geo.set(x, y, z, "minecraft:stone")   geo.get(x, y, z) -> block or None   geo.remove(x, y, z)
            geo.has(x, y, z)   geo.fill(x1, y1, z1, x2, y2, z2, block)   geo.clear()   geo.count()
            terrain.has_data, loaded(x,z), surface_y, solid_y, water_y, stats(x0,z0,x1,z1)
            alignment.stations (index,x,y,z,dx,dz,mode,half,style,previous,next,previous_dx,previous_dz)
            alignment.zones, chunk, mode_at(i), deck_y(i), grade_steps
            geo.role_column(x,y0,y1,z,role,name), geo.compact_roles()
            geo.role_box(x1,y1,z1,x2,y2,z2,"DIG","Pit") adds an inclusive Heavymatic box.
            geo.assign_role("DIG") converts blocks to boxes. geo.clear_roles() removes role boxes.
            geo.blocks() -> [(x, y, z, block), ...]   geo.bounds() -> (minx, miny, minz, maxx, maxy, maxz) or None
            geo.merge(other, dx=0, dy=0, dz=0)   geo.copy()   new_geo()   geo.group(name) -> [(x, y, z)]
            geo.add_to_group(name, x, y, z) (set and fill keep a block's groups)   noise(x, y, z, scale=16, seed=0) -> 0..1   hash(x, y, z, seed) -> 0..1
            curve1: the curve wired into Curve 1, or None: .points .segments .cells .length .at(d) .trim(start, end)
            guides.line/arrow/label/point/box/ring/dimension(...) draw over the model; they are never blocks.
            handles.axis("length", position=(9, 0, 0), axis="x", parameter="length", snap=1, minimum=4) edits a # @param in the viewport.
            Also handles.position, radius, rotation, scale, toggle, direction, choice, connection, curve(id, curve=curve1).
            validation.error("id", "Title", "Why", points=[2, 3], suggestion="What to do") blocks placement; also warning, info,
            require(condition, "id", "Title"), curve(curve1, checks=["duplicates", "retrace"]), is_valid().
            print(...) shows under the code.
            Optional first line: # @parallel 16 workers=4
            Each task starts with empty geo. Use task_index (0..15), task_count and task_seed.
            Outputs overlay input 1 in index order. See the Workbench guide for limits.""";

    /** Kinds of script-declared Houdini-style spare parameters (# @param ...). */
    public enum ParamType { INT, FLOAT, BOOL, CHOICE, BLOCK }

    /** A parameter declared via {@code # @param <name> <type> "<Label>" ...} in a Python script. */
    public record Param(
            String name,
            ParamType type,
            String label,
            String defaultValue,
            Double min,
            Double max,
            List<String> choices
    ) {
        public AssemblyGraph.Type socketType() {
            return type == ParamType.BLOCK ? AssemblyGraph.Type.BLOCK_STATE : AssemblyGraph.Type.NUMBER;
        }
    }

    static Param socketControl(AssemblyGraph.Node node, String socket) {
        if (node.op != AssemblyGraph.Op.PYTHON) return null;
        return parseParams(node.code).stream().filter(param -> param.name().equals(socket)).findFirst().orElse(null);
    }

    /** Follow an exposed input to a Python control, including through nested group interfaces. */
    public static Param exposedControl(AssemblyGraph graph, AssemblyGraph.Node input) {
        Param found = null;
        for (var node : graph.nodes) {
            for (var wire : node.inputs.entrySet()) {
                if (!AssemblyGraph.sourceId(wire.getValue()).equals(input.id)) continue;
                String socket = wire.getKey();
                Param next = node.bodySocket(socket)
                        ? exposedControl(node.assembly, node.assembly.find(socket))
                        : socketControl(node, socket);
                if (next == null) continue;
                if (found != null && (!found.type().equals(next.type()) || !found.choices().equals(next.choices())
                        || !Objects.equals(found.min(), next.min()) || !Objects.equals(found.max(), next.max()))) return null;
                found = next;
            }
        }
        return found;
    }

    private static final Set<String> RESERVED_PARAM_NAMES = Set.of(
            "geo", "geo1", "geo2", "geometry", "geometry2", "seed", "new_geo", "noise", "hash");

    /**
     * Parses {@code # @param ...} comment directives from {@code code}.
     * Supported forms:
     * <ul>
     *   <li>{@code # @param name int "Label" default [min] [max]}</li>
     *   <li>{@code # @param name float "Label" default [min] [max]}</li>
     *   <li>{@code # @param name bool "Label" true|false}</li>
     *   <li>{@code # @param name choice "Label" Opt1 "Opt 2" ... [default=0|Opt1]}</li>
     *   <li>{@code # @param name block "Label" ["minecraft:oak_wood"]}</li>
     * </ul>
     */
    public static List<Param> parseParams(String code) {
        if (code == null || !code.contains("@param")) return List.of();
        // The graph asks for every socket's type and label each frame: parse each script once.
        List<Param> cached = PARAMS.get(code);
        if (cached != null) return cached;
        List<Param> parsed = List.copyOf(parse(code));
        PARAMS.put(code, parsed);
        return parsed;
    }

    /** Parsed {@code @param} lines by script text, for the scripts in use (an edit adds a new entry). */
    private static final Map<String, List<Param>> PARAMS = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<>(16, .75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, List<Param>> eldest) {
                    return size() > 64;
                }
            });

    private static List<Param> parse(String code) {
        List<Param> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String rawLine : code.split("\r?\n")) {
            String line = rawLine.strip();
            if (!line.startsWith("#")) continue;
            String rest = line.substring(1).strip();
            if (!rest.startsWith("@param")) continue;
            if (rest.length() > 6 && !Character.isWhitespace(rest.charAt(6))) continue;
            List<String> toks = tokenizeDirective(rest.substring(6));
            if (toks.size() < 2) continue;
            String name = toks.get(0);
            if (!isIdentifier(name) || RESERVED_PARAM_NAMES.contains(name) || !seen.add(name)) continue;
            ParamType type = switch (toks.get(1).toLowerCase(Locale.ROOT)) {
                case "int", "integer" -> ParamType.INT;
                case "float", "number" -> ParamType.FLOAT;
                case "bool", "boolean", "toggle" -> ParamType.BOOL;
                case "choice", "enum", "dropdown", "menu" -> ParamType.CHOICE;
                case "block", "block_state", "blockstate" -> ParamType.BLOCK;
                default -> null;
            };
            if (type == null) continue;
            String label = toks.size() >= 3 && !toks.get(2).isEmpty() ? toks.get(2) : prettify(name);
            List<String> args = toks.size() > 3 ? toks.subList(3, toks.size()) : List.of();
            switch (type) {
                case INT, FLOAT -> {
                    String def = !args.isEmpty() ? args.get(0) : "0";
                    Double min = args.size() >= 2 ? tryDouble(args.get(1)) : null;
                    Double max = args.size() >= 3 ? tryDouble(args.get(2)) : null;
                    if (min != null && max != null && max < min) { Double tmp = min; min = max; max = tmp; }
                    out.add(new Param(name, type, label, def, min, max, List.of()));
                }
                case BOOL -> {
                    String def = !args.isEmpty() && parseBool(args.get(0), false) ? "true" : "false";
                    out.add(new Param(name, type, label, def, 0.0, 1.0, List.of()));
                }
                case CHOICE -> {
                    List<String> choices = new ArrayList<>();
                    String defSpec = null;
                    for (String a : args) {
                        if (a.startsWith("default=")) defSpec = a.substring("default=".length());
                        else choices.add(a);
                    }
                    if (choices.isEmpty()) continue;
                    int defIdx = 0;
                    if (defSpec != null) {
                        Double d = tryDouble(defSpec);
                        if (d != null) defIdx = Math.clamp((int) Math.round(d), 0, choices.size() - 1);
                        else {
                            for (int i = 0; i < choices.size(); i++) {
                                if (choices.get(i).equalsIgnoreCase(defSpec)) { defIdx = i; break; }
                            }
                        }
                    }
                    out.add(new Param(name, type, label, Integer.toString(defIdx), 0.0, (double) (choices.size() - 1), List.copyOf(choices)));
                }
                case BLOCK -> {
                    String def = !args.isEmpty() ? args.get(0) : "";
                    out.add(new Param(name, type, label, def, null, null, List.of()));
                }
            }
        }
        return out;
    }

    public static double paramDouble(Param p, String raw) {
        String s = raw != null ? raw : p.defaultValue();
        double v;
        if (p.type() == ParamType.BOOL) {
            v = parseBool(s, parseBool(p.defaultValue(), false)) ? 1.0 : 0.0;
        } else if (p.type() == ParamType.CHOICE) {
            Double d = tryDouble(s);
            if (d != null) v = d;
            else {
                int idx = 0;
                for (int i = 0; i < p.choices().size(); i++) {
                    if (p.choices().get(i).equalsIgnoreCase(s)) { idx = i; break; }
                }
                v = idx;
            }
        } else {
            Double d = tryDouble(s);
            if (d == null) d = tryDouble(p.defaultValue());
            v = d != null ? d : 0.0;
        }
        return clampParam(p, v);
    }

    public static double clampParam(Param p, double v) {
        if (!Double.isFinite(v)) v = 0.0;
        if (p.min() != null) v = Math.max(p.min(), v);
        if (p.max() != null) v = Math.min(p.max(), v);
        if (p.type() == ParamType.INT || p.type() == ParamType.CHOICE) v = Math.rint(v);
        return v;
    }

    public static boolean parseBool(String s, boolean fallback) {
        if (s == null || s.isBlank()) return fallback;
        String t = s.strip().toLowerCase(Locale.ROOT);
        if (t.equals("true") || t.equals("1") || t.equals("yes") || t.equals("on")) return true;
        if (t.equals("false") || t.equals("0") || t.equals("no") || t.equals("off")) return false;
        Double d = tryDouble(t);
        return d != null ? d != 0.0 : fallback;
    }

    private static Double tryDouble(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            double v = Double.parseDouble(s.strip());
            return Double.isFinite(v) ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean isIdentifier(String s) {
        if (s == null || s.isEmpty()) return false;
        if (!Character.isLetter(s.charAt(0)) && s.charAt(0) != '_') return false;
        for (int i = 1; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isLetterOrDigit(c) && c != '_') return false;
        }
        return true;
    }

    private static String prettify(String name) {
        String[] parts = name.split("_+");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return sb.isEmpty() ? name : sb.toString();
    }

    private static List<String> tokenizeDirective(String s) {
        List<String> out = new ArrayList<>();
        int i = 0, n = s.length();
        while (i < n) {
            while (i < n && Character.isWhitespace(s.charAt(i))) i++;
            if (i >= n) break;
            char c = s.charAt(i);
            if (c == '"' || c == '\'') {
                char q = c;
                i++;
                StringBuilder sb = new StringBuilder();
                while (i < n && s.charAt(i) != q) {
                    if (s.charAt(i) == '\\' && i + 1 < n) i++;
                    sb.append(s.charAt(i++));
                }
                if (i < n) i++;
                out.add(sb.toString());
            } else {
                int start = i;
                while (i < n && !Character.isWhitespace(s.charAt(i))) i++;
                out.add(s.substring(start, i));
            }
        }
        return out;
    }

    /** Runs {@code code}; returns the output geometry and what it printed. */
    public record Result(Geometry geometry, String printed) {}

    public static Result run(String code, Geometry input1, Geometry input2, double a, double b, double c, int seed, BooleanSupplier cancelled) {
        return run(code, input1, input2, a, b, c, seed, cancelled, null);
    }

    private static final Map<String,String> PRINTED = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<>(128, .75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String,String> eldest) {
                    return size() > 256;
                }
            });

    /** What the node with this ID printed the last time it ran (also when it failed); empty if never. */
    public static String printed(String nodeId) { return PRINTED.getOrDefault(nodeId, ""); }

    private static final java.util.regex.Pattern CODE_BLOCK =
            java.util.regex.Pattern.compile("(?m)^[ \\t]*code[ \\t]+\\S+[ \\t]*<<<[ \\t]*$");

    /**
     * A whole graph script pasted into a Python node: keeps only the Python of its first
     * {@code code <node> <<<} ... {@code >>>} block. Other text is returned unchanged
     * ({@code code x <<<} is never valid Python, so real scripts are not touched).
     */
    public static String unwrapGraphScript(String code) {
        if (code == null || !code.contains("<<<")) return code;
        var m = CODE_BLOCK.matcher(code);
        if (!m.find()) return code;
        String rest = code.substring(m.end());
        if (rest.startsWith("\r\n")) rest = rest.substring(2);
        else if (rest.startsWith("\n")) rest = rest.substring(1);
        StringBuilder out = new StringBuilder();
        for (String line : rest.split("\n", -1)) {
            if (line.strip().equals(">>>")) break;
            out.append(line).append('\n');
        }
        return out.toString().stripTrailing() + "\n";
    }

    /** The first comment or line of a script, for the node's pill. */
    static String summary(String code) {
        if (code == null) return "";
        for (String line : code.split("\n")) {
            String t = line.strip();
            if (t.isEmpty()) continue;
            if (t.startsWith("#")) t = t.substring(1).strip();
            return t.length() > 24 ? t.substring(0, 23) + "…" : t;
        }
        return "empty";
    }

    public static Result run(String code, Geometry input1, Geometry input2, double a, double b, double c, int seed, BooleanSupplier cancelled, String nodeId) {
        return run(code, input1, input2, a, b, c, seed, Map.of(), cancelled, nodeId);
    }

    public static Result run(String code, Geometry input1, Geometry input2, double a, double b, double c, int seed,
                             Map<String, Object> extraParams, BooleanSupplier cancelled, String nodeId) {
        return run(code, input1, input2, a, b, c, seed, extraParams, cancelled, nodeId, Context.NONE);
    }

    /** What a script knows about its place: the curve wired into it and which node it is, for the handles it declares. */
    record Context(
            Curve curve,
            Origin origin,
            Curve.OverrideData route,
            AlignmentChunker.Slice slice,
            int limit,
            RouteModel.PaintData paint,
            int instanceWorldY
    ) {
        Context(Curve curve, Origin origin, Curve.OverrideData route, AlignmentChunker.Slice slice, int limit) {
            this(curve, origin, route, slice, limit, RouteModel.PaintData.EMPTY, 0);
        }
        Context(Curve curve, Origin origin) { this(curve, origin, null, null, GraphEvaluator.LIMIT, RouteModel.PaintData.EMPTY, 0); }
        static final Context NONE = new Context(Curve.EMPTY, new Origin(List.of(), ""));
    }

    static Result run(String code, Geometry input1, Geometry input2, double a, double b, double c, int seed,
                      Map<String, Object> extraParams, BooleanSupplier cancelled, String nodeId, Context context) {
        var plan = PythonTasks.parse(code);
        if (plan == null)
            return execute(code, input1, input2, a, b, c, seed, extraParams, cancelled, nodeId, 0, 1, false, context);
        if (nodeId != null) PRINTED.remove(nodeId);
        Result result = plan.run(input1, cancelled, (index, stop) ->
                execute(code, input1, input2, a, b, c, seed, extraParams, stop, null, index, plan.count(), true, context));
        if (nodeId != null && !result.printed().isEmpty()) PRINTED.put(nodeId, result.printed());
        return result;
    }

    private static Result execute(String code, Geometry input1, Geometry input2, double a, double b, double c,
                                  int seed, Map<String, Object> extraParams, BooleanSupplier cancelled, String nodeId, int index, int count, boolean partitioned, Context context) {
        int taskSeed = seed + index * 0x9e3779b9;
        PyScript py = new PyScript(BUDGET / count, taskSeed, cancelled);
        py.set("task_index", (long) index).set("task_count", (long) count).set("task_seed", (long) taskSeed);
        Geometry out = partitioned ? new Geometry() : copy(input1);
        GeoObject geo = new GeoObject(out, false, py,context.limit());
        py.set("geo", geo);
        py.set("geo1", new GeoObject(input1, true, py));
        py.set("geo2", new GeoObject(input2, true, py));
        Curve curve = context.curve().points().isEmpty() ? null : context.curve();
        py.set("terrain", new PythonTerrain(context.route() == null ? null : context.route().terrain(), context.instanceWorldY()));
        py.set("alignment", new PythonTerrain.Route(context));
        py.set("routes", new PythonRoutePaint(context.paint(), context.instanceWorldY(), out.notes));
        py.set("curve1", curve == null ? null : new PythonAnnotations.CurveObject(curve, py, out.notes, context.origin()));
        // a control named like one of these wins, as in scripts written before they existed
        py.set("guides", new PythonAnnotations.Guides(out.notes, context.origin(), py, new int[1]));
        py.set("handles", new PythonAnnotations.Handles(out.notes, context.origin(), py, curve));
        py.set("validation", new PythonAnnotations.Validation(out.notes, context.origin(), py, curve));
        py.set("a", whole(a)).set("b", whole(b)).set("c", whole(c)).set("seed", (long) seed);
        for (Param p : parseParams(code)) {
            Object val = extraParams != null ? extraParams.get(p.name()) : null;
            switch (p.type()) {
                case INT -> {
                    double d = val instanceof Number num ? clampParam(p, num.doubleValue())
                            : paramDouble(p, val != null ? val.toString() : null);
                    py.set(p.name(), (long) Math.rint(d));
                }
                case FLOAT -> {
                    double d = val instanceof Number num ? clampParam(p, num.doubleValue())
                            : paramDouble(p, val != null ? val.toString() : null);
                    py.set(p.name(), d);
                }
                case BOOL -> {
                    boolean bv = val instanceof Boolean bval ? bval
                            : val instanceof Number num ? num.doubleValue() != 0.0
                            : parseBool(val != null ? val.toString() : p.defaultValue(), false);
                    py.set(p.name(), bv);
                }
                case CHOICE -> {
                    double d = val instanceof Number num ? clampParam(p, num.doubleValue())
                            : paramDouble(p, val != null ? val.toString() : null);
                    int idx = Math.clamp((int) Math.rint(d), 0, Math.max(0, p.choices().size() - 1));
                    py.set(p.name(), (long) idx);
                }
                case BLOCK -> {
                    String s = val != null ? val.toString().strip() : p.defaultValue().strip();
                    py.set(p.name(), s.isEmpty() ? "" : (s.contains(":") ? s : "minecraft:" + s));
                }
            }
        }
        py.define("new_geo", (args, kw) -> new GeoObject(new Geometry(), false, py,context.limit()));
        py.define("noise", (args, kw) -> {
            double x = PyScript.num(args.get(0)), y = PyScript.num(args.get(1)), z = PyScript.num(args.get(2));
            double scale = kw.containsKey("scale") ? PyScript.num(kw.get("scale")) : args.size() > 3 ? PyScript.num(args.get(3)) : 16;
            int s = (int) (kw.containsKey("seed") ? PyScript.num(kw.get("seed")) : args.size() > 4 ? PyScript.num(args.get(4)) : 0);
            int octaves = kw.containsKey("octaves") ? (int) PyScript.num(kw.get("octaves")) : 1;
            var settings = new Noise.Settings(Noise.Kind.PERLIN, scale, Vec3d.ZERO, s, octaves, 0.5, false, false);
            double inv = 1 / settings.scale();
            return Noise.sample(settings, (x + .5) * inv, (y + .5) * inv, (z + .5) * inv);
        });
        py.define("hash", (args, kw) -> {
            int[] v = new int[4];
            for (int i = 0; i < Math.min(4, args.size()); i++) v[i] = (int) Math.floor(PyScript.num(args.get(i)));
            return Noise.unit(Noise.hash(v[0], v[1], v[2], v[3]));
        });
        try {
            py.run(code == null ? "" : code);
        } finally {
            if (nodeId != null) {
                String output = py.printed();
                if (output.isEmpty()) PRINTED.remove(nodeId);
                else PRINTED.put(nodeId, output);
            }
        }
        return new Result(out, py.printed());
    }

    private static Object whole(double v) { return v == Math.rint(v) && Math.abs(v) < 1e15 ? (Object) (long) v : (Object) v; }

    static Geometry copy(Geometry source) {
        Geometry out = new Geometry();
        if (source == null) return out;
        out.blocks.putAll(source.blocks);
        if (!source.cuts.isEmpty()) out.cuts.addAll(source.cuts);
        if (!source.winners.isEmpty()) out.winners.putAll(source.winners);
        if (!source.regions.isEmpty()) out.regions.addAll(source.regions);
        if (!source.curves.isEmpty()) out.curves.addAll(source.curves);
        out.overlaps = source.overlaps;
        if (source.collisions != null && out.collisions != null && !source.collisions.isEmpty()) {
            out.collisions.putAll(source.collisions);
            out.sourcesAtCollision.putAll(source.sourcesAtCollision);
        }
        if (!source.overlapPositions.isEmpty()) {
            for (Vec3i p : source.overlapPositions) out.copyOverlap(p, source.overlapNodes.get(p));
        }
        if (!source.groups.isEmpty()) {
            source.groups.forEach((k, v) -> out.groups.put(k, new LinkedHashSet<>(v)));
        }
        if (!source.notes.isEmpty()) out.notes.addAll(source.notes, Placement.IDENTITY);
        return out;
    }

    /** A geometry as a script sees it. */
    static final class GeoObject implements PyScript.PyObject {
        final Geometry g;
        final boolean readOnly;
        private final PyScript py;

        private final int limit;
        GeoObject(Geometry g,boolean readOnly,PyScript py){this(g,readOnly,py,GraphEvaluator.LIMIT);}
        GeoObject(Geometry g, boolean readOnly, PyScript py,int limit) {
            this.limit=limit;
            this.g = g == null ? new Geometry() : g;
            this.readOnly = readOnly;
            this.py = py;
        }

        @Override public String typeName() { return "Geometry"; }

        private void writable(String what) {
            if (readOnly) throw new IllegalArgumentException("geo1 and geo2 are read only: " + what + " on geo, or on new_geo()");
        }

        private Vec3i lastVec;
        private String lastGroupName;
        private Set<Vec3i> lastGroupSet;

        private Vec3i pos(List<Object> a, int at, String fn) {
            if (a.size() < at + 3) throw new IllegalArgumentException(fn + "() needs x, y, z");
            int x = coord(a.get(at)), y = coord(a.get(at + 1)), z = coord(a.get(at + 2));
            Vec3i lv = lastVec;
            if (lv != null && lv.x() == x && lv.y() == y && lv.z() == z) return lv;
            Vec3i v = new Vec3i(x, y, z);
            lastVec = v;
            return v;
        }

        private static JsonObject metadata(List<Object> args, Map<String,Object> kw, int start) {
            if (args.size() > start + 2 || args.size() < start || kw.keySet().stream().anyMatch(k -> !k.equals("role") && !k.equals("name")))
                throw new IllegalArgumentException("Expected role and optional region name");
            Object value = args.size() > start ? args.get(start) : kw.get("role");
            RegionRole role;
            try {
                role = RegionRole.valueOf(String.valueOf(value).strip().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("Choose a role from " + Arrays.toString(RegionRole.values()));
            }
            Object name = args.size() > start + 1 ? args.get(start+1) : kw.getOrDefault("name",role.name());
            if (!(name instanceof String text) || text.isBlank()) throw new IllegalArgumentException("Expected a region name");
            return GraphEvaluator.roleMetadata(text.strip(),role);
        }

        private static int coord(Object o) {
            if (o instanceof Long l) {
                long v = l;
                if (v >= -30_000_000L && v <= 30_000_000L) return (int) v;
                throw new IllegalArgumentException("coordinate out of range: " + v);
            }
            double d = PyScript.num(o);
            if (!Double.isFinite(d) || Math.abs(d) > 30_000_000) throw new IllegalArgumentException("coordinate out of range: " + d);
            return (int) Math.floor(d);
        }

        // Script-created cells have no block entities and can share their immutable value.
        private Cell lastCell;
        /**
         * Places a block. set() and fill() keep the position in its groups, as Replace does, so a script
         * can repaint tagged blocks without untagging them for the nodes downstream; merge() replaces the
         * block and its groups, as the Merge node does.
         */
        private void put(Vec3i p, String state, boolean keepGroups) {
            if (g.blocks.size() >= limit && !g.blocks.containsKey(p))
                throw new IllegalArgumentException("more than " + limit + " blocks");
            if (lastCell == null || !state.equals(lastCell.state())) lastCell = new Cell(state, null);
            if (!keepGroups) { g.put(p, lastCell); return; }
            g.cuts.remove(p);
            g.winners.remove(p);
            g.blocks.put(p, lastCell);
        }

        private void delete(Vec3i p) {
            g.blocks.remove(p);
            g.winners.remove(p);
            for (Set<Vec3i> grp : g.groups.values()) grp.remove(p);
        }

        private String previousBlock, normalizedBlock;
        private String block(Object o) {
            if (o == previousBlock && previousBlock != null) return normalizedBlock;
            if (!(o instanceof String s) || s.isBlank()) throw new IllegalArgumentException("a block is text such as \"minecraft:stone\", not " + PyScript.repr(o));
            previousBlock = s;
            normalizedBlock = s.contains(":") ? s : "minecraft:" + s;
            return normalizedBlock;
        }

        @Override public Object callMethod(String name, List<Object> a) {
            return switch (name) {
                case "set" -> {
                    writable("set");
                    if (a.size() < 4) throw new IllegalArgumentException("set(x, y, z, block)");
                    put(pos(a, 0, "set"), block(a.get(3)), true);
                    yield null;
                }
                case "get" -> {
                    Cell c = g.blocks.get(pos(a, 0, "get"));
                    yield c == null ? null : c.state();
                }
                case "has" -> g.blocks.containsKey(pos(a, 0, "has"));
                case "remove" -> {
                    writable("remove");
                    delete(pos(a, 0, "remove"));
                    yield null;
                }
                case "add_to_group" -> {
                    writable("add_to_group");
                    if (a.size() < 4) throw new IllegalArgumentException("add_to_group(name, x, y, z)");
                    String grpName = PyScript.str(a.getFirst());
                    Set<Vec3i> set = grpName.equals(lastGroupName) ? lastGroupSet : null;
                    if (set == null) {
                        set = g.groups.computeIfAbsent(grpName, n -> new LinkedHashSet<>());
                        lastGroupName = grpName;
                        lastGroupSet = set;
                    }
                    set.add(pos(a, 1, "add_to_group"));
                    yield null;
                }
                case "count", "__len__" -> (long) g.blocks.size();
                default -> NO_FAST_CALL;
            };
        }

        @Override public Object attribute(String name) {
            return switch (name) {
                case "set" -> (Builtin) (a, k) -> {
                    writable("set");
                    if (a.size() < 4) throw new IllegalArgumentException("set(x, y, z, block)");
                    put(pos(a, 0, "set"), block(a.get(3)), true);
                    return null;
                };
                case "get" -> (Builtin) (a, k) -> { Cell c = g.blocks.get(pos(a, 0, "get")); return c == null ? null : c.state(); };
                case "has" -> (Builtin) (a, k) -> g.blocks.containsKey(pos(a, 0, "has"));
                case "remove" -> (Builtin) (a, k) -> {
                    writable("remove");
                    delete(pos(a, 0, "remove"));
                    return null;
                };
                case "compact_roles" -> (Builtin)(a,k)->{
                    writable("compact_roles");
                    var merged=GraphEvaluator.compactRegions(g.regions);
                    g.regions.clear();
                    g.regions.addAll(merged);
                    return null;
                };
                case "role_column" -> (Builtin)(a,k)->{
                    var args=new ArrayList<Object>(List.of(a.get(0),a.get(1),a.get(3),a.get(0),a.get(2),a.get(3)));
                    args.addAll(a.subList(4,a.size()));
                    return ((Builtin)attribute("role_box")).call(args,k);
                };
                case "role_box" -> (Builtin) (a, k) -> {
                    writable("role_box");
                    var p = pos(a,0,"role_box");
                    var q = pos(a,3,"role_box");
                    var lo = new Vec3i(Math.min(p.x(),q.x()),Math.min(p.y(),q.y()),Math.min(p.z(),q.z()));
                    var hi = new Vec3i(Math.max(p.x(),q.x())+1,Math.max(p.y(),q.y())+1,Math.max(p.z(),q.z())+1);
                    if (g.regions.size() >= limit) throw new IllegalArgumentException("Too many role boxes");
                    g.regions.add(new Region(metadata(a,k,6),new Box(lo,hi)));
                    return null;
                };
                case "assign_role" -> (Builtin) (a, k) -> {
                    writable("assign_role");
                    GraphEvaluator.assignRole(metadata(a,k,0),g,g,py::checkCancellation);
                    g.blocks.clear();
                    g.groups.clear();
                    g.winners.clear();
                    return null;
                };
                case "clear_roles" -> (Builtin) (a, k) -> {
                    writable("clear_roles");
                    g.regions.clear();
                    return null;
                };
                case "fill" -> (Builtin) (a, k) -> {
                    writable("fill");
                    if (a.size() < 7) throw new IllegalArgumentException("fill(x1, y1, z1, x2, y2, z2, block)");
                    Vec3i p = pos(a, 0, "fill"), q = pos(a, 3, "fill");
                    String state = a.get(6) == null ? null : block(a.get(6));
                    long cells = (long) (Math.abs(q.x() - p.x()) + 1) * (Math.abs(q.y() - p.y()) + 1) * (Math.abs(q.z() - p.z()) + 1);
                    if (cells > limit) throw new IllegalArgumentException("fill() covers more than " + limit + " blocks");
                    int visited = 0;
                    for (int x = Math.min(p.x(), q.x()); x <= Math.max(p.x(), q.x()); x++)
                        for (int y = Math.min(p.y(), q.y()); y <= Math.max(p.y(), q.y()); y++)
                            for (int z = Math.min(p.z(), q.z()); z <= Math.max(p.z(), q.z()); z++) {
                                if ((visited++ & 4095) == 0) py.checkCancellation();
                                Vec3i at = new Vec3i(x, y, z);
                                if (state == null) delete(at); else put(at, state, true);
                            }
                    return null;
                };
                case "clear" -> (Builtin) (a, k) -> { writable("clear"); g.blocks.clear(); g.groups.clear(); g.winners.clear(); return null; };
                case "count", "__len__" -> (Builtin) (a, k) -> (long) g.blocks.size();
                case "blocks", "__iter__" -> (Builtin) (a, k) -> {
                    if (g.blocks.size() > 4_000_000) throw new IllegalArgumentException("too many blocks to list");
                    List<Object> out = new ArrayList<>(g.blocks.size());
                    int visited = 0;
                    for (var e : g.blocks.entrySet()) {
                        if ((visited++ & 4095) == 0) py.checkCancellation();
                        Vec3i p = e.getKey();
                        out.add(Tuple.of(PyScript.boxed(p.x()), PyScript.boxed(p.y()), PyScript.boxed(p.z()), e.getValue().state()));
                    }
                    return out;
                };
                case "positions" -> (Builtin) (a, k) -> {
                    List<Object> out = new ArrayList<>(g.blocks.size());
                    int visited = 0;
                    for (Vec3i p : g.blocks.keySet()) {
                        if ((visited++ & 4095) == 0) py.checkCancellation();
                        out.add(Tuple.of(PyScript.boxed(p.x()), PyScript.boxed(p.y()), PyScript.boxed(p.z())));
                    }
                    return out;
                };
                case "bounds" -> (Builtin) (a, k) -> {
                    if (g.blocks.isEmpty() && g.regions.isEmpty()) return null;
                    Box b = g.bounds();
                    return Tuple.ofTrusted(new Object[]{(long) b.min().x(), (long) b.min().y(), (long) b.min().z(),
                            (long) b.maxExclusive().x() - 1, (long) b.maxExclusive().y() - 1, (long) b.maxExclusive().z() - 1});
                };
                case "copy" -> (Builtin) (a, k) -> new GeoObject(copy(g), false, py,limit);
                case "merge" -> (Builtin) (a, k) -> {
                    writable("merge");
                    if (a.isEmpty() || !(a.getFirst() instanceof GeoObject other)) throw new IllegalArgumentException("merge(other_geo, dx=0, dy=0, dz=0)");
                    int dx = offset(a, k, 1, "dx"), dy = offset(a, k, 2, "dy"), dz = offset(a, k, 3, "dz");
                    int count = other.g.regions.size();
                    if (g.regions.size() + count > limit) throw new IllegalArgumentException("Too many role boxes");
                    Vec3i delta = new Vec3i(dx,dy,dz);
                    for (int i=0; i<count; i++) {
                        if ((i & 4095) == 0) py.checkCancellation();
                        var r = other.g.regions.get(i);
                        g.regions.add(new Region(r.metadata(),new Box(r.box().min().add(delta),r.box().maxExclusive().add(delta))));
                    }
                    int visited = 0;
                    for (var e : other.g.blocks.entrySet()) {
                        if ((visited++ & 4095) == 0) py.checkCancellation();
                        Vec3i p = e.getKey();
                        put(new Vec3i(p.x() + dx, p.y() + dy, p.z() + dz), e.getValue().state(), false);
                    }
                    g.notes.addAll(other.g.notes, Placement.of(p -> p.add(delta)));
                    return null;
                };
                case "group" -> (Builtin) (a, k) -> {
                    Set<Vec3i> grp = g.groups.getOrDefault(PyScript.str(a.isEmpty() ? "" : a.getFirst()), Set.of());
                    List<Object> out = new ArrayList<>(grp.size());
                    for (Vec3i p : grp) if (g.blocks.containsKey(p)) out.add(Tuple.of(PyScript.boxed(p.x()), PyScript.boxed(p.y()), PyScript.boxed(p.z())));
                    return out;
                };
                case "groups" -> (Builtin) (a, k) -> new ArrayList<Object>(g.groups.keySet());
                case "add_to_group" -> (Builtin) (a, k) -> {
                    writable("add_to_group");
                    if (a.size() < 4) throw new IllegalArgumentException("add_to_group(name, x, y, z)");
                    String grpName = PyScript.str(a.getFirst());
                    Set<Vec3i> set = grpName.equals(lastGroupName) ? lastGroupSet : null;
                    if (set == null) {
                        set = g.groups.computeIfAbsent(grpName, n -> new LinkedHashSet<>());
                        lastGroupName = grpName;
                        lastGroupSet = set;
                    }
                    set.add(pos(a, 1, "add_to_group"));
                    return null;
                };
                case "__contains__" -> (Builtin) (a, k) -> {
                    List<Object> xyz = new ArrayList<>();
                    for (Object o : py.iterate(a.getFirst())) xyz.add(o);
                    return g.blocks.containsKey(pos(xyz, 0, "in"));
                };
                default -> throw new IllegalArgumentException("Geometry has no attribute '" + name + "' (see the node's help)");
            };
        }

        private static int offset(List<Object> a, Map<String,Object> k, int index, String key) {
            if (a.size() > index) return coord(a.get(index));
            return k.containsKey(key) ? coord(k.get(key)) : 0;
        }
    }
}
