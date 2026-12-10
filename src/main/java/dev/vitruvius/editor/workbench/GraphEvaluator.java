package dev.vitruvius.editor.workbench;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.shape.Axis;
import dev.vitruvius.shape.BlockSlot;
import dev.vitruvius.shape.ShapeGenerator;
import dev.vitruvius.shape.ShapeSpec;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;

/** Memoized, demand-driven evaluation. Cut cells survive composition as explicit erasures. */
public final class GraphEvaluator {
    public record Cell(String state, Object blockEntity) {}
    public record Region(JsonObject metadata, Box box) {}
    public static final Vec3i ONE = new Vec3i(1,1,1);
    public static final int LIMIT = 1_000_000;
    /** Most iterations one Repeat node may run. */
    public static final int MAX_ITERATIONS = 4096;
    public static final class Geometry {
        public final Map<Vec3i,Cell> blocks = new LinkedHashMap<>();
        public final Set<Vec3i> cuts = new LinkedHashSet<>();
        public final Map<Vec3i,String> winners = new HashMap<>();
        public final List<Region> regions = new ArrayList<>();
        /** Guide curves drawn in the preview only (a flagged curve node, or the curve an instance follows). */
        public final List<Curve> curves = new ArrayList<>();
        /** A flagged field node's preview: drawn in the viewport as a flat (or lifted) image, never placed as blocks. */
        public Field.Image field;
        public double fieldRelief;
        public int overlaps;
        public Box bounds() {
            Box bounds = Box.ofSize(Vec3i.ZERO);
            if (!blocks.isEmpty()) {
                int minX=Integer.MAX_VALUE,minY=Integer.MAX_VALUE,minZ=Integer.MAX_VALUE;
                int maxX=Integer.MIN_VALUE,maxY=Integer.MIN_VALUE,maxZ=Integer.MIN_VALUE;
                for (Vec3i p : blocks.keySet()) {
                    minX=Math.min(minX,p.x()); minY=Math.min(minY,p.y()); minZ=Math.min(minZ,p.z());
                    maxX=Math.max(maxX,p.x()); maxY=Math.max(maxY,p.y()); maxZ=Math.max(maxZ,p.z());
                }
                bounds = new Box(new Vec3i(minX,minY,minZ),new Vec3i(maxX+1,maxY+1,maxZ+1));
            }
            for (Region r : regions) bounds = bounds.union(r.box);
            if (field != null) {
                Box image = new Box(new Vec3i(field.originX(),field.y(),field.originZ()),
                        new Vec3i(field.originX()+field.size(),field.y()+1+(int)Math.ceil(Math.max(0,fieldRelief)),field.originZ()+field.size()));
                bounds = blocks.isEmpty() && regions.isEmpty() ? image : bounds.union(image);
            }
            return bounds;
        }
        void erase(Vec3i p) { blocks.remove(p); winners.remove(p); cuts.add(p); }
        public void put(Vec3i p, Cell cell) { cuts.remove(p); winners.remove(p); blocks.put(p,cell); }
    }
    public interface Sources {
        Geometry load(String path);
        default UnaryOperator<String> blockRotation(GridRotation rotation) { return state -> state; }
        default void completeBlock(Geometry geometry, Cell anchor, boolean beds, boolean doors) {}
        default void connectNeighbors(Geometry geometry) {}
        /**
         * Identifies the current content of a source file, such as its modification times, so a cached result
         * of a source node is reused only while the file is unchanged. Null means the source is never cached.
         */
        default Object stamp(String path) { return null; }
    }
    /**
     * What one node produced in the last evaluation, for the node editor's info line.
     * blocks is -1 for nodes that do not make geometry; points is -1 for nodes that do not make locations.
     * nanos is the node's own time, without the time spent pulling its inputs. Nodes that failed have no entry.
     */
    public record NodeStats(int blocks, int cuts, int regions, int points, Box bounds, long nanos) {
        public boolean geometry() { return blocks >= 0; }
    }
    /**
     * An evaluation failure pinned to the node that caused it. {@code socket} names the input to blame
     * (missing, wrongly typed, or the divisor), or is null when the node as a whole failed. {@code graph}
     * is the graph (by identity) that holds the node; failures inside a nested assembly are re-pinned to
     * the assembly node one level up.
     */
    public static final class NodeError extends IllegalArgumentException {
        public final transient AssemblyGraph graph;
        public final String nodeId, socket, reason;
        NodeError(AssemblyGraph graph, Node node, String socket, String reason, Throwable cause) {
            super(node.name + ": " + reason, cause);
            this.graph = graph; this.nodeId = node.id; this.socket = socket; this.reason = reason;
        }
    }
    /** A failure tied to one input socket; evaluateNode pins it to the node being computed. */
    private static final class SocketError extends IllegalArgumentException {
        final String socket;
        SocketError(String socket, String message) { super(message); this.socket = socket; }
    }
    private final AssemblyGraph graph;
    private final Sources sources;
    private final Map<String,Object> memo = new HashMap<>();
    private final Map<String,NodeStats> stats = new LinkedHashMap<>();
    /** Thumbnails of the field nodes this evaluator computed; null unless asked for with {@link #withFieldImages()}. */
    private Map<String,Field.Image> images;
    /** Time spent in nodes pulled by the node being computed, one entry per node on the evaluation stack. */
    private final Deque<long[]> inputTime = new ArrayDeque<>();
    private final Set<String> visiting = new HashSet<>();
    /** The evaluator of the assembly that holds this one (for {@code ..} in references), and the ones it opened. */
    private final GraphEvaluator parent;
    private final Map<String,GraphEvaluator> children = new HashMap<>();
    /** Parameter references being resolved, across the whole evaluator family: a reference loop is an error, not a hang. */
    private final Set<Object> resolving;
    private record Resolving(GraphEvaluator evaluator, String node, String key) {}
    /** Cells spent so far; shared by the iterations of a Repeat node so a loop cannot multiply the budget. */
    private int[] work = new int[1];
    private java.util.function.Function<Node,Object> parameter;
    private EvaluationCache cache;
    /** Polled during evaluation: a superseded preview stops early instead of finishing work nobody will see. */
    private BooleanSupplier cancelled = () -> false;
    /** One frame per node being evaluated: the inputs it reads, the work its inputs did, and whether it may be cached. */
    private static final class Frame {
        final Node node; final List<EvaluationCache.Dep> deps = new ArrayList<>(); long inputWork; boolean opaque;
        Frame(Node node) { this.node = node; }
    }
    private final Deque<Frame> frames = new ArrayDeque<>();
    /** IDs of the nodes this evaluator computed rather than took from the cache, in order. */
    final List<String> computed = new ArrayList<>();
    /** Budget used so far, reused results included. */
    int work() { return work[0]; }
    /** The evaluator of an assembly node's insides; one per node, so references into it share its results. */
    public GraphEvaluator child(Node node) {
        GraphEvaluator known = children.get(node.id);
        if (known != null) return known;
        var child=new GraphEvaluator(node.assembly,sources,this);
        child.parameter=port->{
            Object value;
            try { value=input(node,port.id,null,()->child.portDefault(port)); }
            catch (SocketError e) { throw new NodeError(graph,node,e.socket,e.getMessage(),e); }  // blame the assembly node's input
            return port.integer && value instanceof Number number ? (double)Math.round(number.doubleValue()) : value;
        };
        if (cache!=null) child.cache=cache.child(node.id);
        children.put(node.id,child);
        return child;
    }
    /** Reuses and fills the cache: results of unchanged nodes carry over between runs. */
    public GraphEvaluator cached(EvaluationCache cache) { this.cache=cache; return this; }
    /** Samples every field node it computes over the node's preview square, for thumbnails (see {@link #fieldImages()}). */
    public GraphEvaluator withFieldImages() { if (images == null) images = new LinkedHashMap<>(); return this; }
    /** The preview images of this evaluator's field nodes, keyed by node id; empty unless {@link #withFieldImages()}. */
    public Map<String,Field.Image> fieldImages() { return images == null ? Map.of() : Collections.unmodifiableMap(images); }
    /** Stops the evaluation with a CancellationException soon after this turns true. */
    public GraphEvaluator cancelWhen(BooleanSupplier stop) { cancelled = stop == null ? () -> false : stop; return this; }
    private void checkCancelled() {
        if (cancelled.getAsBoolean()) throw new CancellationException("Evaluation cancelled");
    }
    /** One pass of a Repeat body: the index port gets {@code index}, a fed-back port gets {@code carried}. */
    private GraphEvaluator iteration(Node node, int index, Node feedbackPort, Geometry carried) {
        var body=new GraphEvaluator(node.assembly,sources,this);
        body.work=work;
        body.parameter=port->{
            if (port.id.equals(node.loopIndex)) return (double)index;
            if (port==feedbackPort && carried!=null) return carried;
            Object value=input(node,port.id,null,()->body.portDefault(port));
            return port.integer && value instanceof Number number ? (double)Math.round(number.doubleValue()) : value;
        };
        return body;
    }
    private static Object defaultParameter(Node port) {
        return switch(port.type()) {
            case NUMBER -> port.integer ? (double)Math.round(port.value) : port.value;
            case VECTOR -> port.vector;
            case BLOCK_STATE -> port.block;
            default -> empty(port.type());
        };
    }
    /** An assembly input's own default: its value, or what its reference points at. */
    private Object portDefault(Node port) {
        String ref = port.refs.get(NodeRefs.VALUE);
        if (ref == null) return defaultParameter(port);
        Object value = reference(port, NodeRefs.VALUE, ref);
        return port.integer && value instanceof Number number ? (double)Math.round(number.doubleValue()) : value;
    }
    /** What an unconnected input of a type stands for (a Switch input with nothing wired, say). */
    static Object empty(Type type) {
        return switch (type) {
            case GEOMETRY -> new Geometry();
            case NUMBER -> 0.0;
            case VECTOR -> Vec3d.ZERO;
            case BLOCK_STATE -> "minecraft:air";
            case CURVE -> Curve.EMPTY;
            case SURFACE, POINTS -> new Locations(List.of());
            case FIELD -> Field.constant(0);
        };
    }
    public GraphEvaluator(AssemblyGraph graph, Sources sources) {
        this(graph, sources, (Map<String, JsonElement>) null);
    }

    public GraphEvaluator(AssemblyGraph graph, Sources sources, Map<String, JsonElement> paramOverrides) {
        graph.validate();
        this.graph = graph;
        this.sources = sources;
        this.parent = null;
        this.resolving = new HashSet<>();
        if (paramOverrides != null && !paramOverrides.isEmpty()) {
            this.parameter = port -> resolveOverride(port, paramOverrides);
        }
    }

    /** A subnet's evaluator: the root already validated every level. */
    private GraphEvaluator(AssemblyGraph graph, Sources sources, GraphEvaluator parent) {
        this.graph = graph;
        this.sources = sources;
        this.parent = parent;
        this.resolving = parent.resolving;
        this.cancelled = parent.cancelled;
        if (parent.images != null) this.images = new LinkedHashMap<>();
    }

    private static Object resolveOverride(Node port, Map<String, JsonElement> overrides) {
        JsonElement el = overrides.get(port.id);
        if (el == null && port.name != null) el = overrides.get(port.name);
        if (el == null || el.isJsonNull()) return defaultParameter(port);
        try {
            return switch (port.type()) {
                case NUMBER -> el.isJsonPrimitive()
                        ? (port.integer ? (double)Math.round(el.getAsDouble()) : el.getAsDouble()) : defaultParameter(port);
                case VECTOR -> {
                    if (el.isJsonArray()) {
                        JsonArray arr = el.getAsJsonArray();
                        if (arr.size() >= 3) {
                            yield new Vec3d(arr.get(0).getAsDouble(), arr.get(1).getAsDouble(), arr.get(2).getAsDouble());
                        }
                    } else if (el.isJsonObject()) {
                        JsonObject obj = el.getAsJsonObject();
                        yield new Vec3d(
                                obj.has("x") ? obj.get("x").getAsDouble() : port.vector.x(),
                                obj.has("y") ? obj.get("y").getAsDouble() : port.vector.y(),
                                obj.has("z") ? obj.get("z").getAsDouble() : port.vector.z());
                    }
                    yield defaultParameter(port);
                }
                case BLOCK_STATE -> el.isJsonPrimitive() ? el.getAsString() : defaultParameter(port);
                default -> defaultParameter(port);
            };
        } catch (RuntimeException e) {
            return defaultParameter(port);
        }
    }
    public Geometry geometry(String id) { return (Geometry)evaluate(id); }
    public Object evaluate(String wire) {
        String id = sourceId(wire);
        Node n = graph.find(id);
        Object value = evaluateNode(n);
        Object out = n.op == Op.SEPARATE_XYZ ? ((Vec3d)value).get(sourceIndex(wire)) : value;
        Frame caller = frames.peek();
        if (caller != null) caller.deps.add(new EvaluationCache.Dep(wire, null, out));
        return out;
    }

    /** Per-node results of this evaluator's graph, keyed by node id; nodes that were never pulled are absent. */
    public Map<String,NodeStats> stats() { return Collections.unmodifiableMap(stats); }

    /** The current value of a node's parameter: its wire, its reference, or its own setting. */
    public Object param(Node n, String key) {
        if (NodeRefs.VALUE.equals(key) && NodeRefs.hasValue(n)) return evaluate(n.id);
        return input(n, key, null, () -> localValue(n, key));
    }

    /** Follows a reference path from this evaluator's graph and reads the parameter it ends on. */
    private Object reference(Node holder, String key, String path) {
        var guard = new Resolving(this, holder.id, key);
        if (!resolving.add(guard)) throw new IllegalArgumentException("Reference loop at " + NodeRefs.label(holder, key));
        try {
            Object expression = null;
            if (NodeRefs.isExpression(path)) {
                if (NodeRefs.paramType(holder, key) != Type.NUMBER)
                    throw new IllegalArgumentException(NodeRefs.label(holder, key) + ": only number parameters take expressions");
                expression = Expression.parse(NodeRefs.expressionText(path)).evaluate(p -> channel(holder, p));
            }
            Object value;
            if (expression != null) value = expression;
            else {
                Located target = locate(holder, path);
                Type want = NodeRefs.paramType(holder, key), got = NodeRefs.paramType(target.node(), target.key());
                if (want != got) throw new IllegalArgumentException(NodeRefs.label(holder, key) + " needs " + want.name().toLowerCase(Locale.ROOT)
                        + " but its reference gives " + got.name().toLowerCase(Locale.ROOT));
                value = target.at().param(target.node(), target.key());
            }
            Frame holding = frames.peek();
            if (holding != null && holding.node == holder) holding.deps.add(new EvaluationCache.Dep(null, key, value));
            return value;
        } catch (java.util.concurrent.CancellationException e) {
            throw e;
        } catch (NodeError e) {
            if (e.graph == graph) throw e;                                 // a node on this level failed: badge it, not the reference
            throw new SocketError(key, e.getMessage());
        } catch (SocketError e) {
            if (e.socket.equals(key)) throw e;
            throw new SocketError(key, e.getMessage());
        } catch (RuntimeException e) {                                     // a broken reference blames the socket that holds it
            throw new SocketError(key, Objects.toString(e.getMessage(), e.getClass().getSimpleName()));
        } finally {
            resolving.remove(guard);
        }
    }

    private record Located(GraphEvaluator at, Node node, String key) {}

    /** The evaluator, node and parameter a path ends on. A one-step path names a parameter of {@code holder} itself. */
    private Located locate(Node holder, String path) {
        String[] steps = path.split("/");
        if (steps.length == 1 && !steps[0].isBlank()) {
            if (!NodeRefs.params(holder).contains(steps[0])) throw new IllegalArgumentException("Reference " + path + ": no parameter " + steps[0]);
            return new Located(this, holder, steps[0]);
        }
        if (steps.length < 2) throw new IllegalArgumentException("Bad reference " + path);
        GraphEvaluator at = this;
        int i = 0;
        for (; i < steps.length - 2 && steps[i].equals(".."); i++) {
            at = at.parent;
            if (at == null) throw new IllegalArgumentException("Reference " + path + " climbs above the top assembly");
        }
        // A cached assembly node only checks the wires into it, not what its insides read from outside.
        if (i > 0) for (GraphEvaluator up = parent; up != null; up = up.parent) {
            Frame open = up.frames.peek();
            if (open != null) open.opaque = true;
        }
        for (; i < steps.length - 2; i++) {
            Node step = NodeRefs.find(at.graph, steps[i]);
            if (step == null || step.assembly == null) throw new IllegalArgumentException("Reference " + path + ": no assembly " + steps[i]);
            at = at.child(step);
        }
        Node target = NodeRefs.find(at.graph, steps[steps.length - 2]);
        String targetKey = steps[steps.length - 1];
        if (target == null) throw new IllegalArgumentException("Reference " + path + ": node is missing");
        if (!NodeRefs.params(target).contains(targetKey)) throw new IllegalArgumentException("Reference " + path + ": no parameter " + targetKey);
        return new Located(at, target, targetKey);
    }

    /** The number a {@code ch()} in an expression reads; a vector parameter needs a component, as in {@code size.y}. */
    private double channel(Node holder, String path) {
        int slash = path.lastIndexOf('/');
        var key = NodeRefs.Key.parse(path.substring(slash + 1));
        Located target = locate(holder, path.substring(0, slash + 1) + key.name());
        Object value = target.at().param(target.node(), target.key());
        if (value instanceof Vec3i v) value = Vec3d.of(v);
        if (value instanceof Vec3d v) {
            if (key.component() < 0) throw new IllegalArgumentException("ch(\"" + path + "\") is a vector: add .x, .y or .z");
            return v.get(key.component());
        }
        if (!(value instanceof Number number)) throw new IllegalArgumentException("ch(\"" + path + "\") is not a number");
        if (key.component() >= 0) throw new IllegalArgumentException("ch(\"" + path + "\") is not a vector");
        return number.doubleValue();
    }

    /** The setting an unwired, unreferenced socket falls back to (the same fallbacks {@link #compute} uses). */
    static Object localValue(Node n, String key) {
        if (n.bodySocket(key)) return defaultParameter(n.assembly.find(key));
        return switch (n.inputType(key)) {
            case NUMBER -> switch (key) {
                case "count" -> (double) n.count;
                case "seed" -> (double) n.seed;
                case "turns" -> (double) n.turns;
                case "turnsX" -> (double) n.turnsX;
                case "turnsZ" -> (double) n.turnsZ;
                case "thickness" -> (double) n.thickness;
                case "param1" -> (double) n.param1;
                case "param2" -> (double) n.param2;
                case "axis" -> (double) n.axis;
                case "a" -> n.op == Op.MATH ? n.mathA : 0.0;
                case "min" -> n.mathA;
                case "c" -> n.mathC;
                case "along" -> n.mathA;
                case "scale" -> n.noiseScale;
                case "octaves" -> (double) n.octaves;
                case "roughness" -> n.roughness;
                case "low" -> n.mathA;
                case "high" -> n.mathC;
                case "x" -> n.vector.x();
                case "y" -> n.vector.y();
                case "z" -> n.vector.z();
                default -> n.value;
            };
            case VECTOR -> switch (key) {
                case "other", "direction", "end" -> n.otherVector;
                case "third" -> n.thirdVector;
                case "vector" -> n.op == Op.COMPONENT ? Vec3d.ZERO : n.vector;
                default -> n.vector;
            };
            case BLOCK_STATE -> key.equals("fill") ? n.fill : n.block;
            default -> empty(n.inputType(key));
        };
    }

    private Object evaluateNode(Node n) {
        String id = n.id;
        if (memo.containsKey(id)) return memo.get(id);
        checkCancelled();
        if (!visiting.add(id)) throw new NodeError(graph, n, null, "Cycle at " + n.name, null);
        long before = work[0];
        Frame frame = new Frame(n);
        frames.push(frame);
        long[] inputs = new long[1];
        inputTime.push(inputs);
        long start = System.nanoTime();
        try {
            JsonElement signature = cache == null ? null : signature(n);
            Object value = signature == null ? null : reuse(n, cache.entries.get(id), signature);
            if (value == null) {
                frame.deps.clear();
                value = compute(n);
                computed.add(id);
                if (signature != null && !frame.opaque)
                    cache.entries.put(id, new EvaluationCache.Entry(signature, value, List.copyOf(frame.deps),
                            work[0] - before - frame.inputWork));
                else if (cache != null) cache.entries.remove(id);
            }
            memo.put(id,value);
            stats.put(id, describe(value, ownTime(start, inputs)));
            if (images != null && value instanceof Field field)
                images.put(id, Field.Image.sample(field, n.previewX, n.previewY, n.previewZ, n.previewSize));
            return value;
        } catch (NodeError e) {
            if (cache != null) cache.entries.remove(id);
            if (e.graph == graph || ownedByAncestor(e)) throw e;          // an upstream node already owns it
            throw new NodeError(graph, n, null, e.getMessage(), e);        // failed inside this nested assembly
        } catch (SocketError e) {
            if (cache != null) cache.entries.remove(id);
            throw new NodeError(graph, n, e.socket, e.getMessage(), e);
        } catch (CancellationException e) {
            throw e;                                                       // superseded preview, not a node failure
        } catch (RuntimeException e) {
            if (cache != null) cache.entries.remove(id);
            throw new NodeError(graph, n, null, Objects.toString(e.getMessage(), e.getClass().getSimpleName()), e);
        } finally {
            frames.pop();
            visiting.remove(id);
            Frame caller = frames.peek();
            if (caller != null) caller.inputWork += work[0] - before;
            inputTime.pop();
            long[] callerTime = inputTime.peek();
            if (callerTime != null) callerTime[0] += System.nanoTime() - start;
        }
    }
    private static long ownTime(long start, long[] inputs) { return Math.max(0, System.nanoTime() - start - inputs[0]); }
    private static NodeStats describe(Object value, long nanos) {
        if (value instanceof Geometry g)
            return new NodeStats(g.blocks.size(), g.cuts.size(), g.regions.size(), -1,
                    g.blocks.isEmpty() && g.regions.isEmpty() ? null : g.bounds(), nanos);
        if (value instanceof Locations l) return new NodeStats(-1, 0, 0, l.points.size(), null, nanos);
        return new NodeStats(-1, 0, 0, -1, null, nanos);
    }
    private boolean ownedByAncestor(NodeError e) {
        for (GraphEvaluator p = parent; p != null; p = p.parent) if (p.graph == e.graph) return true;
        return false;
    }
    /** The cached value when every input read last time still gives the same value, else null. */
    private Object reuse(Node n, EvaluationCache.Entry entry, JsonElement signature) {
        if (entry == null || !entry.signature().equals(signature)) return null;
        for (var dep : entry.deps()) {
            Object now = dep.reference() == null ? evaluate(dep.wire()) : reference(n, dep.reference(), n.refs.get(dep.reference()));
            if (!same(now, dep.value())) return null;
        }
        budget(entry.cost());                                  // the budget counts reused work as if it ran again
        return entry.value();
    }
    /** Geometry is compared by identity (an unchanged node keeps its object), plain values by equality. */
    private static boolean same(Object now, Object before) {
        return now == before || (!(now instanceof Geometry) && Objects.equals(now, before));
    }
    /**
     * Everything compute() reads from the node itself, or null when the node must not be cached. Canvas layout
     * is left out, so moving or collapsing nodes reuses their results.
     */
    private JsonElement signature(Node n) {
        if (n.parameter() && parameter != null) return null;  // its value comes from outside this graph
        JsonObject json = AssemblyGraph.JSON.toJsonTree(n).getAsJsonObject();
        stripLayout(json);
        JsonObject upstream = new JsonObject();                // merge winners use the upstream node's name
        for (var input : n.inputs.entrySet()) {
            Node from = graph.find(input.getValue());
            upstream.addProperty(input.getKey(), from.op + " " + from.name);
        }
        json.add("#upstream", upstream);
        if (n.op == Op.SOURCE) {
            Object stamp = sources.stamp(n.path);
            if (stamp == null) return null;
            json.add("#stamp", new JsonPrimitive(stamp.toString()));
        }
        return json;
    }
    private static void stripLayout(JsonElement json) {
        if (json.isJsonObject()) {
            JsonObject o = json.getAsJsonObject();
            o.remove("canvasX"); o.remove("canvasY"); o.remove("collapsed"); o.remove("boxes"); o.remove("layout");
            for (var e : o.entrySet()) stripLayout(e.getValue());
        } else if (json.isJsonArray()) {
            for (JsonElement e : json.getAsJsonArray()) stripLayout(e);
        }
    }
    private Object input(Node n,String key,Object fallback) { return input(n,key,fallback,null); }
    private Object input(Node n,String key,Object fallback,java.util.function.Supplier<Object> lazyFallback) {
        String id = n.inputs.get(key);
        if (id == null) {
            String ref = n.refs.get(key);
            if (ref != null) return reference(n,key,ref);
        }
        if (id == null && fallback != null) return fallback;
        if (id == null && lazyFallback != null) return lazyFallback.get();
        if (id == null) throw new SocketError(key, "Connect " + n.socketLabel(key));
        if (graph.find(id).type() != n.inputType(key))
            throw new SocketError(key, n.socketLabel(key) + " needs " + n.inputType(key).name().toLowerCase(Locale.ROOT));
        return evaluate(id);
    }
    private Geometry geo(Node n,String key) { return (Geometry) input(n,key,null); }
    private double scalar(Node n,String key,double fallback) { return ((Number)input(n,key,fallback)).doubleValue(); }
    private int intNumber(Node n,String key,double fallback) { return (int)Math.round(scalar(n,key,fallback)); }
    private Vec3d vec3d(Node n,String key,Vec3d fallback) {
        Object val = input(n,key,fallback);
        return val instanceof Vec3i v ? Vec3d.of(v) : (Vec3d)val;
    }
    private Vec3i vec3i(Node n,String key,Vec3d fallback) { return vec3d(n,key,fallback).toVec3i(); }
    private int axis(Node n) { return Math.clamp(intNumber(n,"axis",n.axis),0,2); }
    private void budget(long cells) {
        checkCancelled();
        if (cells < 0 || cells > LIMIT - work[0]) throw new IllegalArgumentException("Assembly exceeds evaluation budget");
        work[0] += (int)cells;
    }
    private void overlay(Geometry dest, Geometry source, Vec3i offset) {
        overlay(dest,source,offset,GridRotation.NONE,p -> true,true);
    }
    private void overlay(Geometry dest, Geometry source, Vec3i offset, GridRotation rotation, Predicate<Vec3i> includes) {
        overlay(dest,source,offset,rotation,includes,true);
    }
    private void overlay(Geometry dest, Geometry source, Vec3i offset, GridRotation rotation, Predicate<Vec3i> includes, boolean copyRegions) {
        budget((long)source.blocks.size() + source.cuts.size() + source.regions.size());
        UnaryOperator<Vec3i> move = p -> rotation.apply(p).add(offset);
        var rotateState = rotation.equals(GridRotation.NONE) ? null : sources.blockRotation(rotation);
        Map<String,String> states = rotateState == null ? null : new HashMap<>();
        for (var entry : source.blocks.entrySet()) {
            Vec3i p = move.apply(entry.getKey());
            if (!includes.test(p)) continue;
            if (dest.blocks.containsKey(p)) dest.overlaps++;
            Cell cell = entry.getValue();
            if (states != null) cell = new Cell(states.computeIfAbsent(cell.state(),rotateState),cell.blockEntity());
            dest.put(p,cell);
            String winner=source.winners.get(entry.getKey());
            if (winner!=null) dest.winners.put(p,winner);
        }
        for (Vec3i p : source.cuts) {
            Vec3i target = move.apply(p);
            if (includes.test(target)) dest.erase(target);
        }
        if (copyRegions) for (Region r : source.regions) dest.regions.add(new Region(r.metadata,r.box.transformed(move)));
    }
    record Locations(List<Vec3i> points) {}
    private Curve curve(Node n) { return (Curve) input(n,"curve",null); }
    private Field field(Node n, String key) { return (Field) input(n,key,null); }
    /**
     * Weighted random order without replacement (Efraimidis and Spirakis): each point draws an exponential key
     * scaled by its density, smallest first. Points with no density are dropped.
     */
    private List<Vec3i> weightedOrder(List<Vec3i> points, Field density, int seed) {
        budget(points.size());
        Random random = new Random(seed);
        record Keyed(Vec3i point, double key) {}
        List<Keyed> keyed = new ArrayList<>(points.size());
        for (Vec3i p : points) {
            double u = random.nextDouble();                               // drawn for every point: stable when weights change
            double w = density.at(p.x(),p.y(),p.z());
            if (!(w > 0)) continue;
            keyed.add(new Keyed(p, -Math.log(1 - u) / Math.min(w, 1)));
        }
        keyed.sort(Comparator.comparingDouble(Keyed::key));
        List<Vec3i> out = new ArrayList<>(keyed.size());
        for (Keyed k : keyed) out.add(k.point());
        return out;
    }
    private Object compute(Node n) {
        Geometry result = new Geometry();
        switch (n.op) {
            case ASSEMBLY -> { return child(n).geometry(n.assembly.output); }
            case REPEAT -> {
                int count = intNumber(n,"count",n.count);
                if (count < 0 || count > MAX_ITERATIONS)
                    throw new IllegalArgumentException("Repeat count must be between 0 and " + MAX_ITERATIONS);
                Node feedbackPort = n.feedback ? n.assembly.nodes.stream()
                        .filter(p -> p.op == Op.GEOMETRY_INPUT).findFirst().orElse(null) : null;
                Geometry carried = null;
                for (int i = 0; i < count; i++) {
                    if (cancelled.getAsBoolean()) throw new java.util.concurrent.CancellationException("Superseded");
                    Geometry pass = iteration(n,i,feedbackPort,carried).geometry(n.assembly.output);
                    if (feedbackPort != null) carried = pass;
                    else overlay(result,pass,Vec3i.ZERO);
                }
                if (feedbackPort != null) return carried != null ? carried : input(n,feedbackPort.id,new Geometry());
            }
            case RANDOM -> {
                double min = scalar(n,"min",n.mathA), max = scalar(n,"max",n.value);
                double seed = scalar(n,"seed",n.seed);
                double u = new SplittableRandom(Double.doubleToLongBits(seed + 0.0)).nextDouble();
                if (!n.randomInteger) return min + u * (max - min);
                double lo = Math.ceil(Math.min(min,max)), hi = Math.floor(Math.max(min,max));
                if (lo > hi) throw new IllegalArgumentException("No whole number between min and max");
                return Math.min(hi, lo + Math.floor(u * (hi - lo + 1)));
            }
            case NUMBER_INPUT, VECTOR_INPUT, GEOMETRY_INPUT, SURFACE_INPUT, POINTS_INPUT, BLOCK_STATE_INPUT, CURVE_INPUT, FIELD_INPUT -> {
                return parameter == null ? portDefault(n) : parameter.apply(n);
            }
            case SOURCE -> { return sources.load(n.path); }
            case BLOCK_STATE -> { return n.refs.containsKey(NodeRefs.VALUE) ? reference(n,NodeRefs.VALUE,n.refs.get(NodeRefs.VALUE)) : n.block; }
            case SWITCH -> {
                int inputs = Math.clamp(n.switchInputs,1,MAX_SWITCH_INPUTS);
                int index = Math.clamp(intNumber(n,"index",n.value),0,inputs-1);
                return input(n,"in"+index,null,()->empty(n.type()));
            }
            case CURVE -> {
                if (n.curvePoints.size() > 4096) throw new IllegalArgumentException("Too many curve points");
                return n.curveSmooth ? Curve.smooth(n.curvePoints,n.curveClosed) : new Curve(n.curvePoints,n.curveClosed);
            }
            case CURVE_LINE -> { return new Curve(List.of(vec3d(n,"start",n.vector),vec3d(n,"end",n.otherVector)),false); }
            case CURVE_CIRCLE -> { return Curve.circle(vec3d(n,"center",n.vector),scalar(n,"radius",n.value),Math.clamp(n.axis,0,2),n.mathC); }
            case CURVE_POINTS -> {
                List<Vec3i> points = new ArrayList<>();
                for (Curve.Sample sample : curve(n).resample(scalar(n,"spacing",n.value),scalar(n,"along",n.mathA),LIMIT)) {
                    Vec3i p = sample.block();
                    if (points.isEmpty() || !points.getLast().equals(p)) points.add(p);
                }
                return new Locations(points);
            }
            case CURVE_INSTANCE -> {
                Geometry asset = geo(n,"asset");
                Curve path = curve(n);
                for (Curve.Sample sample : path.resample(scalar(n,"spacing",n.value),scalar(n,"along",n.mathA),LIMIT)) {
                    var rotation = n.curveAlign ? new GridRotation(0,sample.yTurns(),0) : GridRotation.NONE;
                    overlay(result,asset,sample.block(),rotation,p -> true);
                }
                result.curves.add(path);
            }
            case CURVE_BLOCKS -> {
                Curve path = curve(n);
                Cell block = new Cell((String)input(n,"block",n.block),null);
                Set<Vec3i> cells = path.rasterize(LIMIT);
                budget(cells.size());
                for (Vec3i p : cells) result.put(p,block);
                result.curves.add(path);
            }
            case BLOCK -> {
                Cell block = new Cell((String)input(n,"block",n.block),null);
                result.put(Vec3i.ZERO,block);
                if (n.completeBeds || !n.singleDoorHalf) sources.completeBlock(result,block,n.completeBeds,!n.singleDoorHalf);
            }
            case SHAPE -> {
                Vec3i size = vec3i(n, "size", n.vector);
                ShapeSpec spec = new ShapeSpec(n.shape, size.x(), size.y(), size.z(),
                        Axis.values()[axis(n)], intNumber(n, "thickness", n.thickness),
                        intNumber(n, "param1", n.param1), intNumber(n, "param2", n.param2), false).clamped();
                budget((long) spec.sizeX() * spec.sizeY() * spec.sizeZ());
                String outline = (String) input(n, "block", n.block);
                String fill = (String) input(n, "fill", n.fill);
                var voxels = ShapeGenerator.generate(spec, shapeSlot(outline), shapeSlot(fill), cancelled);
                if (voxels == null) { checkCancelled(); throw new IllegalArgumentException("Shape generation stopped"); }
                var palette = voxels.palette().stream().map(state -> new Cell(state, null)).toList();
                for (int y=0;y<voxels.sizeY();y++) for (int z=0;z<voxels.sizeZ();z++) for (int x=0;x<voxels.sizeX();x++) {
                    int index = voxels.get(x, y, z);
                    if (index != 0) result.put(new Vec3i(x, y, z), palette.get(index - 1));
                }
            }
            case NUMBER -> {
                double v = n.refs.containsKey(NodeRefs.VALUE)
                        ? ((Number) reference(n,NodeRefs.VALUE,n.refs.get(NodeRefs.VALUE))).doubleValue() : n.value;
                return n.integer ? (double) Math.round(v) : v;
            }
            case ADD, SUBTRACT, MULTIPLY, DIVIDE -> {
                double a = scalar(n,"a",0), b = scalar(n,"b",n.value);
                yieldCheckFinite: {
                    double out = switch (n.op) {
                        case ADD -> a + b;
                        case SUBTRACT -> a - b;
                        case MULTIPLY -> a * b;
                        default -> {
                            if (b == 0.0) throw new SocketError("b", "Division by zero");
                            yield a / b;
                        }
                    };
                    if (!Double.isFinite(out)) throw new IllegalArgumentException("Arithmetic produced a non-finite value");
                    return out == 0.0 ? 0.0 : out;
                }
            }
            case MATH -> {
                var mode = n.math;
                double a = scalar(n,"a",n.mathA);
                double b = mode.arity > 1 ? scalar(n,"b",n.value) : 0;
                double c = mode.arity > 2 ? scalar(n,"c",n.mathC) : 0;
                double out = mode.apply(a,b,c);
                return n.mathClamp ? Math.clamp(out, 0.0, 1.0) : out;
            }
            case VECTOR_MATH -> {
                var mode = n.vectorMath;
                Vec3d a = vec3d(n,"vector",n.vector);
                Vec3d b = mode.sockets.contains("other") ? vec3d(n,"other",n.otherVector) : Vec3d.ZERO;
                Vec3d c = mode.sockets.contains("third") ? vec3d(n,"third",n.thirdVector) : Vec3d.ZERO;
                double factor = mode.sockets.contains("factor") ? scalar(n,"factor",n.value) : 1.0;
                return mode.apply(a,b,c,factor);
            }
            case VECTOR_MEASURE -> {
                Vec3d a = vec3d(n,"vector",n.vector);
                Vec3d b = n.vectorMeasure == NodeMath.Measure.LENGTH ? Vec3d.ZERO : vec3d(n,"other",n.otherVector);
                return n.vectorMeasure.apply(a,b);
            }
            case VECTOR -> { return new Vec3d(scalar(n,"x",n.vector.x()),scalar(n,"y",n.vector.y()),scalar(n,"z",n.vector.z())); }
            case COMPONENT -> { return vec3d(n,"vector",Vec3d.ZERO).get(axis(n)); }
            case SEPARATE_XYZ -> { return vec3d(n,"vector",n.vector); }
            case BOUNDS -> {
                Box b = geo(n,"geometry").bounds();
                return Vec3d.of(switch(n.measure) { case "min" -> b.min(); case "max" -> b.maxExclusive(); default -> b.size(); });
            }
            case TRANSFORM -> {
                var rotation = new GridRotation(intNumber(n,"turnsX",n.turnsX),intNumber(n,"turns",n.turns),
                        intNumber(n,"turnsZ",n.turnsZ));
                overlay(result,geo(n,"geometry"),vec3i(n,"offset",n.vector),rotation,p -> true);
            }
            case ALIGN_TOP -> {
                Geometry asset = geo(n,"asset");
                Box a = asset.bounds(), b = geo(n,"support").bounds();
                AlignmentSide side = n.alignmentSide == null ? AlignmentSide.TOP : n.alignmentSide;
                Vec3i delta = b.size().sub(a.size());
                Vec3i centered = b.min().sub(a.min()).add(new Vec3i(
                        Math.floorDiv(delta.x(),2),Math.floorDiv(delta.y(),2),Math.floorDiv(delta.z(),2)));
                int axis = side.axis;
                int flush = side.positive ? b.maxExclusive().get(axis)-a.min().get(axis)
                        : b.min().get(axis)-a.maxExclusive().get(axis);
                Vec3i offset = centered.with(axis,flush);
                overlay(result,asset,offset);
            }
            case MERGE -> {
                Geometry lower=geo(n,"lower"), upper=geo(n,"upper");
                Geometry mask = n.inputs.containsKey("mask") ? geo(n,"mask") : null;
                Predicate<Vec3i> includes = p -> mask == null || mask.blocks.containsKey(p) != n.invertMask;
                overlay(result,lower,Vec3i.ZERO);
                overlay(result,upper,Vec3i.ZERO,GridRotation.NONE,includes);
                String winner=graph.find(n.inputs.get("upper")).name;
                for (Vec3i p:upper.blocks.keySet())
                    if (lower.blocks.containsKey(p) && includes.test(p))
                        result.winners.put(p,winner);
            }
            case CUT -> {
                overlay(result,geo(n,"geometry"),Vec3i.ZERO);
                Geometry cutter = geo(n,"cutter");
                for (Vec3i p : cutter.blocks.keySet()) result.erase(p);
                for (Region region : cutter.regions) {
                    Box b = region.box;
                    Vec3i size=b.size();
                    budget(Math.multiplyExact(Math.multiplyExact((long)size.x(),size.y()),size.z()));
                    for (int y=b.min().y();y<b.maxExclusive().y();y++,checkCancelled())
                        for (int z=b.min().z();z<b.maxExclusive().z();z++)
                            for (int x=b.min().x();x<b.maxExclusive().x();x++) result.erase(new Vec3i(x,y,z));
                }
            }
            case ARRAY -> {
                Geometry shape = geo(n,"geometry");
                int count = intNumber(n,"count",n.count);
                if (count < 0 || count > LIMIT) throw new IllegalArgumentException("Invalid array count");
                budget(count);
                Vec3i step = vec3i(n,"step",n.vector), pos = Vec3i.ZERO;
                for (int i=0;i<count;i++,pos=pos.add(step)) overlay(result,shape,pos);
            }
            case CLIP -> {
                Geometry src = geo(n,"geometry");
                Vec3d centerOffset = vec3d(n,"center",n.vector);
                Vec3d origin;
                if (n.clipRelativeToBounds && (!src.blocks.isEmpty() || !src.regions.isEmpty())) {
                    Box b = src.bounds();
                    origin = new Vec3d(
                            (b.min().x() + b.maxExclusive().x()) * 0.5 + centerOffset.x(),
                            (b.min().y() + b.maxExclusive().y()) * 0.5 + centerOffset.y(),
                            (b.min().z() + b.maxExclusive().z()) * 0.5 + centerOffset.z());
                } else {
                    origin = centerOffset;
                }
                ClipMode clipMode = n.clipMode == null ? ClipMode.AXES : n.clipMode;
                Predicate<Vec3i> keep;
                if (clipMode == ClipMode.AXES) {
                    ClipSide sx = n.clipX == null ? ClipSide.OFF : n.clipX;
                    ClipSide sy = n.clipY == null ? ClipSide.KEEP_NEGATIVE : n.clipY;
                    ClipSide sz = n.clipZ == null ? ClipSide.OFF : n.clipZ;
                    keep = p -> {
                        if (sx == ClipSide.KEEP_POSITIVE && p.x() + 0.5 < origin.x() - 1e-9) return false;
                        if (sx == ClipSide.KEEP_NEGATIVE && p.x() + 0.5 > origin.x() + 1e-9) return false;
                        if (sy == ClipSide.KEEP_POSITIVE && p.y() + 0.5 < origin.y() - 1e-9) return false;
                        if (sy == ClipSide.KEEP_NEGATIVE && p.y() + 0.5 > origin.y() + 1e-9) return false;
                        if (sz == ClipSide.KEEP_POSITIVE && p.z() + 0.5 < origin.z() - 1e-9) return false;
                        if (sz == ClipSide.KEEP_NEGATIVE && p.z() + 0.5 > origin.z() + 1e-9) return false;
                        return true;
                    };
                } else {
                    Vec3d rawDir = vec3d(n,"direction",n.otherVector);
                    double len = rawDir.length();
                    if (len < 1e-9) throw new IllegalArgumentException("Clip direction cannot be zero");
                    Vec3d dir = rawDir.scale(1.0 / len);
                    double dist = scalar(n,"distance",n.value);
                    boolean keepPos = n.clipKeepPositive;
                    keep = p -> {
                        double signed = (p.x() + 0.5 - origin.x()) * dir.x()
                                + (p.y() + 0.5 - origin.y()) * dir.y()
                                + (p.z() + 0.5 - origin.z()) * dir.z() - dist;
                        return keepPos ? signed >= -1e-9 : signed <= 1e-9;
                    };
                }
                overlay(result,src,Vec3i.ZERO,GridRotation.NONE,keep,false);
                for (Region r : src.regions) {
                    Box clipped = clipBox(r.box,clipMode,origin,n,keep);
                    if (clipped != null) result.regions.add(new Region(r.metadata,clipped));
                }
            }
            case SURFACE -> {
                Geometry g = geo(n,"geometry");
                Vec3i normal = Vec3i.ZERO.with(axis(n),scalar(n,"direction",n.value) < 0 ? -1 : 1);
                List<Vec3i> points = new ArrayList<>();
                for (Vec3i p : g.blocks.keySet()) if (!g.blocks.containsKey(p.add(normal))) points.add(p.add(normal));
                points.sort(Comparator.comparingInt(Vec3i::y).thenComparingInt(Vec3i::z).thenComparingInt(Vec3i::x));
                return new Locations(points);
            }
            case SCATTER -> {
                List<Vec3i> points = new ArrayList<>(((Locations)input(n,"surface",null)).points);
                int seed = intNumber(n,"seed",n.seed);
                if (n.inputs.containsKey("density")) points = weightedOrder(points,field(n,"density"),seed);
                else Collections.shuffle(points,new Random(seed));
                return new Locations(points.subList(0,Math.clamp(intNumber(n,"count",n.count),0,points.size())));
            }
            case NOISE -> {
                return Noise.field(new Noise.Settings(n.noise,scalar(n,"scale",n.noiseScale),vec3d(n,"offset",n.vector),
                        intNumber(n,"seed",n.seed),intNumber(n,"octaves",n.octaves),scalar(n,"roughness",n.roughness),
                        n.noiseFlat,n.noiseRidged));
            }
            case FIELD_MATH -> {
                Field a = field(n,"field");
                Field b = n.inputs.containsKey("field2") ? field(n,"field2") : Field.constant(n.mathC);
                double factor = n.fieldCombine == Field.Combine.MIX ? scalar(n,"factor",n.value) : 0;
                Field.Combine combine = n.fieldCombine;
                boolean clamp = n.mathClamp;
                return (Field)(x,y,z) -> {
                    double v = combine.apply(a.at(x,y,z),b.at(x,y,z),factor);
                    return clamp ? Math.clamp(v,0.0,1.0) : v;
                };
            }
            case FIELD_REMAP -> {
                Field source = field(n,"field");
                double low = scalar(n,"low",n.mathA), high = scalar(n,"high",n.mathC);
                Field.Remap mode = n.fieldRemap;
                boolean invert = n.fieldInvert;
                return (Field)(x,y,z) -> {
                    double v = Math.clamp(mode.apply(source.at(x,y,z),low,high),0.0,1.0);
                    return invert ? 1 - v : v;
                };
            }
            case SAMPLE_FIELD -> {
                Vec3d p = vec3d(n,"vector",n.vector);
                return field(n,"field").at((int)Math.floor(p.x()),(int)Math.floor(p.y()),(int)Math.floor(p.z()));
            }
            case FILTER_POINTS -> {
                List<Vec3i> points = ((Locations)input(n,"points",null)).points;
                Field f = field(n,"field");
                double threshold = scalar(n,"threshold",n.value);
                int seed = intNumber(n,"seed",n.seed);
                budget(points.size());
                List<Vec3i> kept = new ArrayList<>();
                for (Vec3i p : points) {
                    double v = f.at(p.x(),p.y(),p.z());
                    // chance mode hashes the point itself, so a point's fate does not depend on the others
                    if (n.fieldChance ? Noise.unit(Noise.hash(p.x(),p.y(),p.z(),seed)) < v : v >= threshold) kept.add(p);
                }
                return new Locations(kept);
            }
            case PAINT_BY_FIELD -> {
                overlay(result,geo(n,"geometry"),Vec3i.ZERO);
                Field f = field(n,"field");
                List<PaintStop> palette = new ArrayList<>(n.paint);
                palette.sort(Comparator.comparingDouble(PaintStop::at));
                if (!palette.isEmpty()) for (var entry : result.blocks.entrySet()) {
                    Vec3i p = entry.getKey();
                    double v = f.at(p.x(),p.y(),p.z());
                    PaintStop chosen = null;
                    for (PaintStop stop : palette) if (v >= stop.at()) chosen = stop; else break;
                    if (chosen != null && !chosen.block().isBlank()) entry.setValue(new Cell(chosen.block(),null));
                }
            }
            case INSTANCE -> {
                Geometry asset = geo(n,"asset");
                for (Vec3i p : ((Locations)input(n,"points",null)).points) overlay(result,asset,p);
            }
            case EDIT -> {
                overlay(result,(Geometry)input(n,"geometry",new Geometry()),Vec3i.ZERO);
                for (Stroke s : n.edits) {
                    if (s.block().isEmpty()) result.erase(s.position());
                    else result.put(s.position(),new Cell(s.block(),null));
                }
            }
            case OUTPUT -> { return geo(n,"geometry"); }
        }
        if (n.connectPanes && supportsNeighborConnections(n.op)) sources.connectNeighbors(result);
        return result;
    }
    static boolean supportsNeighborConnections(Op op) {
        return op == Op.MERGE || op == Op.ARRAY || op == Op.INSTANCE || op == Op.CUT || op == Op.CLIP || op == Op.EDIT
                || op == Op.CURVE_INSTANCE || op == Op.CURVE_BLOCKS;
    }
    private static Box clipBox(Box box, ClipMode mode, Vec3d origin, Node n, Predicate<Vec3i> keep) {
        if (mode == ClipMode.AXES) {
            int minX = box.min().x(), minY = box.min().y(), minZ = box.min().z();
            int maxX = box.maxExclusive().x(), maxY = box.maxExclusive().y(), maxZ = box.maxExclusive().z();
            ClipSide sx = n.clipX == null ? ClipSide.OFF : n.clipX;
            ClipSide sy = n.clipY == null ? ClipSide.KEEP_NEGATIVE : n.clipY;
            ClipSide sz = n.clipZ == null ? ClipSide.OFF : n.clipZ;
            if (sx == ClipSide.KEEP_POSITIVE) minX = Math.max(minX, (int) Math.ceil(origin.x() - 0.5 - 1e-9));
            if (sx == ClipSide.KEEP_NEGATIVE) maxX = Math.min(maxX, (int) Math.floor(origin.x() - 0.5 + 1e-9) + 1);
            if (sy == ClipSide.KEEP_POSITIVE) minY = Math.max(minY, (int) Math.ceil(origin.y() - 0.5 - 1e-9));
            if (sy == ClipSide.KEEP_NEGATIVE) maxY = Math.min(maxY, (int) Math.floor(origin.y() - 0.5 + 1e-9) + 1);
            if (sz == ClipSide.KEEP_POSITIVE) minZ = Math.max(minZ, (int) Math.ceil(origin.z() - 0.5 - 1e-9));
            if (sz == ClipSide.KEEP_NEGATIVE) maxZ = Math.min(maxZ, (int) Math.floor(origin.z() - 0.5 + 1e-9) + 1);
            if (minX >= maxX || minY >= maxY || minZ >= maxZ) return null;
            return new Box(new Vec3i(minX, minY, minZ), new Vec3i(maxX, maxY, maxZ));
        }
        Vec3i min = box.min(), max = box.maxExclusive();
        Vec3i center = new Vec3i((min.x() + max.x() - 1) / 2, (min.y() + max.y() - 1) / 2, (min.z() + max.z() - 1) / 2);
        return keep.test(center) ? box : null;
    }
    private static BlockSlot shapeSlot(String state) {
        return state.isBlank() ? BlockSlot.air() : BlockSlot.single(state);
    }
}
