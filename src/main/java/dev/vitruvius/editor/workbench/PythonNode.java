package dev.vitruvius.editor.workbench;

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
            geo.set(x, y, z, "minecraft:stone")   geo.get(x, y, z) -> block or None   geo.remove(x, y, z)
            geo.has(x, y, z)   geo.fill(x1, y1, z1, x2, y2, z2, block)   geo.clear()   geo.count()
            geo.blocks() -> [(x, y, z, block), ...]   geo.bounds() -> (minx, miny, minz, maxx, maxy, maxz) or None
            geo.merge(other, dx=0, dy=0, dz=0)   geo.copy()   new_geo()   geo.group(name) -> [(x, y, z)]
            geo.add_to_group(name, x, y, z)   noise(x, y, z, scale=16, seed=0) -> 0..1   hash(x, y, z, seed) -> 0..1
            print(...) shows under the code.
            Optional first line: # @parallel 16 workers=4
            Each task starts with empty geo. Use task_index (0..15), task_count and task_seed.
            Outputs overlay input 1 in index order. See the Workbench guide for limits.""";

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
        var plan = PythonTasks.parse(code);
        if (plan == null)
            return execute(code,input1,input2,a,b,c,seed,cancelled,nodeId,0,1,false);
        if (nodeId != null) PRINTED.remove(nodeId);
        Result result = plan.run(input1, cancelled, (index, stop) ->
                execute(code,input1,input2,a,b,c,seed,stop,null,index,plan.count(),true));
        if (nodeId != null && !result.printed().isEmpty()) PRINTED.put(nodeId,result.printed());
        return result;
    }

    private static Result execute(String code, Geometry input1, Geometry input2, double a, double b, double c,
                                  int seed, BooleanSupplier cancelled, String nodeId, int index, int count, boolean partitioned) {
        int taskSeed = seed + index * 0x9e3779b9;
        PyScript py = new PyScript(BUDGET / count, taskSeed, cancelled);
        py.set("task_index",(long)index).set("task_count",(long)count).set("task_seed",(long)taskSeed);
        Geometry out = partitioned ? new Geometry() : copy(input1);
        GeoObject geo = new GeoObject(out, false, py);
        py.set("geo", geo);
        py.set("geo1", new GeoObject(input1, true, py));
        py.set("geo2", new GeoObject(input2, true, py));
        py.set("a", whole(a)).set("b", whole(b)).set("c", whole(c)).set("seed", (long) seed);
        py.define("new_geo", (args, kw) -> new GeoObject(new Geometry(), false, py));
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
        out.cuts.addAll(source.cuts);
        out.winners.putAll(source.winners);
        out.regions.addAll(source.regions);
        out.curves.addAll(source.curves);
        out.overlaps = source.overlaps;
        source.groups.forEach((k, v) -> out.groups.put(k, new LinkedHashSet<>(v)));
        return out;
    }

    /** A geometry as a script sees it. */
    static final class GeoObject implements PyScript.PyObject {
        final Geometry g;
        final boolean readOnly;
        private final PyScript py;

        GeoObject(Geometry g, boolean readOnly, PyScript py) {
            this.g = g == null ? new Geometry() : g;
            this.readOnly = readOnly;
            this.py = py;
        }

        @Override public String typeName() { return "Geometry"; }

        private void writable(String what) {
            if (readOnly) throw new IllegalArgumentException("geo1 and geo2 are read only: " + what + " on geo, or on new_geo()");
        }

        private static Vec3i pos(List<Object> a, int at, String fn) {
            if (a.size() < at + 3) throw new IllegalArgumentException(fn + "() needs x, y, z");
            return new Vec3i(coord(a.get(at)), coord(a.get(at + 1)), coord(a.get(at + 2)));
        }

        private static int coord(Object o) {
            double d = PyScript.num(o);
            if (!Double.isFinite(d) || Math.abs(d) > 30_000_000) throw new IllegalArgumentException("coordinate out of range: " + d);
            return (int) Math.floor(d);
        }

        // Script-created cells have no block entities and can share their immutable value.
        private Cell lastCell;
        private void put(Vec3i p, String state) {
            if (g.blocks.size() >= GraphEvaluator.LIMIT && !g.blocks.containsKey(p))
                throw new IllegalArgumentException("more than " + GraphEvaluator.LIMIT + " blocks");
            if (lastCell == null || !state.equals(lastCell.state())) lastCell = new Cell(state, null);
            g.put(p, lastCell);
        }

        private String previousBlock, normalizedBlock;
        private String block(Object o) {
            if (o == previousBlock && previousBlock != null) return normalizedBlock;
            if (!(o instanceof String s) || s.isBlank()) throw new IllegalArgumentException("a block is text such as \"minecraft:stone\", not " + PyScript.repr(o));
            previousBlock = s;
            normalizedBlock = s.contains(":") ? s : "minecraft:" + s;
            return normalizedBlock;
        }

        @Override public Object attribute(String name) {
            return switch (name) {
                case "set" -> (Builtin) (a, k) -> {
                    writable("set");
                    if (a.size() < 4) throw new IllegalArgumentException("set(x, y, z, block)");
                    put(pos(a, 0, "set"), block(a.get(3)));
                    return null;
                };
                case "get" -> (Builtin) (a, k) -> { Cell c = g.blocks.get(pos(a, 0, "get")); return c == null ? null : c.state(); };
                case "has" -> (Builtin) (a, k) -> g.blocks.containsKey(pos(a, 0, "has"));
                case "remove" -> (Builtin) (a, k) -> {
                    writable("remove");
                    Vec3i p = pos(a, 0, "remove");
                    g.blocks.remove(p);
                    g.winners.remove(p);
                    for (Set<Vec3i> grp : g.groups.values()) grp.remove(p);
                    return null;
                };
                case "fill" -> (Builtin) (a, k) -> {
                    writable("fill");
                    if (a.size() < 7) throw new IllegalArgumentException("fill(x1, y1, z1, x2, y2, z2, block)");
                    Vec3i p = pos(a, 0, "fill"), q = pos(a, 3, "fill");
                    String state = a.get(6) == null ? null : block(a.get(6));
                    long cells = (long) (Math.abs(q.x() - p.x()) + 1) * (Math.abs(q.y() - p.y()) + 1) * (Math.abs(q.z() - p.z()) + 1);
                    if (cells > GraphEvaluator.LIMIT) throw new IllegalArgumentException("fill() covers more than " + GraphEvaluator.LIMIT + " blocks");
                    int visited = 0;
                    for (int x = Math.min(p.x(), q.x()); x <= Math.max(p.x(), q.x()); x++)
                        for (int y = Math.min(p.y(), q.y()); y <= Math.max(p.y(), q.y()); y++)
                            for (int z = Math.min(p.z(), q.z()); z <= Math.max(p.z(), q.z()); z++) {
                                if ((visited++ & 4095) == 0) py.checkCancellation();
                                Vec3i at = new Vec3i(x, y, z);
                                if (state == null) g.blocks.remove(at); else put(at, state);
                            }
                    return null;
                };
                case "clear" -> (Builtin) (a, k) -> { writable("clear"); g.blocks.clear(); g.groups.clear(); g.winners.clear(); return null; };
                case "count", "__len__" -> (Builtin) (a, k) -> (long) g.blocks.size();
                case "blocks", "__iter__" -> (Builtin) (a, k) -> {
                    if (g.blocks.size() > 4_000_000) throw new IllegalArgumentException("too many blocks to list");
                    List<Object> out = new ArrayList<>(g.blocks.size());
                    for (var e : g.blocks.entrySet()) {
                        Vec3i p = e.getKey();
                        out.add(new Tuple(List.of((long) p.x(), (long) p.y(), (long) p.z(), e.getValue().state())));
                    }
                    return out;
                };
                case "positions" -> (Builtin) (a, k) -> {
                    List<Object> out = new ArrayList<>(g.blocks.size());
                    for (Vec3i p : g.blocks.keySet()) out.add(new Tuple(List.of((long) p.x(), (long) p.y(), (long) p.z())));
                    return out;
                };
                case "bounds" -> (Builtin) (a, k) -> {
                    if (g.blocks.isEmpty()) return null;
                    Box b = g.bounds();
                    return new Tuple(List.of((long) b.min().x(), (long) b.min().y(), (long) b.min().z(),
                            (long) b.maxExclusive().x() - 1, (long) b.maxExclusive().y() - 1, (long) b.maxExclusive().z() - 1));
                };
                case "copy" -> (Builtin) (a, k) -> new GeoObject(copy(g), false, py);
                case "merge" -> (Builtin) (a, k) -> {
                    writable("merge");
                    if (a.isEmpty() || !(a.getFirst() instanceof GeoObject other)) throw new IllegalArgumentException("merge(other_geo, dx=0, dy=0, dz=0)");
                    int dx = offset(a, k, 1, "dx"), dy = offset(a, k, 2, "dy"), dz = offset(a, k, 3, "dz");
                    for (var e : other.g.blocks.entrySet()) {
                        Vec3i p = e.getKey();
                        put(new Vec3i(p.x() + dx, p.y() + dy, p.z() + dz), e.getValue().state());
                    }
                    return null;
                };
                case "group" -> (Builtin) (a, k) -> {
                    Set<Vec3i> grp = g.groups.getOrDefault(PyScript.str(a.isEmpty() ? "" : a.getFirst()), Set.of());
                    List<Object> out = new ArrayList<>();
                    for (Vec3i p : grp) if (g.blocks.containsKey(p)) out.add(new Tuple(List.of((long) p.x(), (long) p.y(), (long) p.z())));
                    return out;
                };
                case "groups" -> (Builtin) (a, k) -> new ArrayList<Object>(g.groups.keySet());
                case "add_to_group" -> (Builtin) (a, k) -> {
                    writable("add_to_group");
                    if (a.size() < 4) throw new IllegalArgumentException("add_to_group(name, x, y, z)");
                    g.groups.computeIfAbsent(PyScript.str(a.getFirst()), n -> new LinkedHashSet<>()).add(pos(a, 1, "add_to_group"));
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
