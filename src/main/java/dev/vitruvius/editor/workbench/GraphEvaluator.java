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
    private int limit=LIMIT;
    private Curve.OverrideData route;
    private JsonElement routeKey;
    private RouteModel.PaintData paintData = RouteModel.PaintData.EMPTY;
    private JsonElement paintKey;
    private int instanceWorldY;
    private AlignmentChunker.Slice slice;

    GraphEvaluator slice(AlignmentChunker.Slice value){slice=value; return this;}
    public GraphEvaluator instanceWorldY(int worldY){this.instanceWorldY=worldY; return this;}
    public GraphEvaluator routePaint(RouteModel.PaintData data){
        this.paintData = data == null ? RouteModel.PaintData.EMPTY : data;
        this.paintKey = this.paintData.isEmpty() ? null : RouteModel.toJson(this.paintData);
        return this;
    }

    public static List<Region> compactRegions(List<Region> input) {
        record Row(JsonObject meta,int a,int b,int c,int d) {}
        List<Region> result=new ArrayList<>(input);
        for(int axis:new int[]{0,2,1}) {
            int u=(axis+1)%3,v=(axis+2)%3;
            var rows=new LinkedHashMap<Row,List<Region>>();
            for(var r:result){
                var lo=r.box.min();
                var hi=r.box.maxExclusive();
                var key=new Row(r.metadata,lo.get(u),hi.get(u),lo.get(v),hi.get(v));
                rows.computeIfAbsent(key,k->new ArrayList<>()).add(r);
            }
            result.clear();
            for(var row:rows.values()){
                row.sort(Comparator.comparingInt(r->r.box.min().get(axis)));
                Region last=null;
                for(var r:row){
                    if(last!=null && last.box.maxExclusive().get(axis)>=r.box.min().get(axis)){
                        result.removeLast();
                        last=new Region(last.metadata,last.box.union(r.box));
                    } else last=r;
                    result.add(last);
                }
            }
        }
        return result;
    }
    /** Most iterations one Repeat node may run. */
    public static final int MAX_ITERATIONS = 4096;
    // Full position multiplicities are only needed by MCP. Keep ordinary viewport samples bounded.
    static final ScopedValue<Boolean> INSPECT = ScopedValue.newInstance();
    public static final class Geometry {
        final Map<Vec3i,Integer> collisions = INSPECT.isBound() ? new LinkedHashMap<>() : null;
        final Map<Vec3i,String> sourcesAtCollision = INSPECT.isBound() ? new HashMap<>() : null;
        void indexCollision(Vec3i p, int count, String source) {
            if (collisions == null) return;
            collisions.merge(p, count, Integer::sum);
            if (source != null) sourcesAtCollision.put(p, source);
        }
        public final Map<Vec3i,Cell> blocks = new LinkedHashMap<>();
        public final Set<Vec3i> cuts = new LinkedHashSet<>();
        public final Map<Vec3i,String> winners = new HashMap<>();
        public final List<Region> regions = new ArrayList<>();
        /** Guide curves drawn in the preview only (a flagged curve node, or the curve an instance follows). */
        public final List<Curve> curves = new ArrayList<>();
        /** A flagged field node's preview: drawn in the viewport as a flat (or lifted) image, never placed as blocks. */
        public Field.Image field;
        public double fieldRelief;
        /** Guides, handles and findings about this geometry: shown in the workbench, never placed, baked or exported. */
        public final Annotations notes = new Annotations();
        public int overlaps;
        public static final int MAX_OVERLAP_POSITIONS = 256;
        public final List<Vec3i> overlapPositions = new ArrayList<>();
        public final Map<Vec3i,String> overlapNodes = new LinkedHashMap<>();
        private final Set<Vec3i> overlapPosSet = new HashSet<>();
        transient String initialSource;
        /** Houdini-style named groups of block positions; a group only counts positions that still hold a block. */
        public final Map<String,Set<Vec3i>> groups = new LinkedHashMap<>();
        private volatile boolean immutable;
        private volatile boolean draft;
        public boolean isImmutable() { return immutable; }
        public boolean isDraft() { return draft; }
        void freeze() { immutable = true; }
        void markDraft(boolean value) {
            if (immutable && draft != value) throw new IllegalStateException("Cannot change draft flag on immutable Geometry");
            draft = value;
        }
        private void ensureMutable() {
            if (immutable) throw new IllegalStateException("Cached Geometry is immutable");
        }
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
        void erase(Vec3i p) { ensureMutable(); blocks.remove(p); winners.remove(p); cuts.add(p); ungroup(p); }
        public void put(Vec3i p, Cell cell) { ensureMutable(); cuts.remove(p); winners.remove(p); blocks.put(p,cell); ungroup(p); }
        /** Deletes a block outright (Blast): unlike a cut, nothing below it is erased when merged. */
        void delete(Vec3i p) { ensureMutable(); blocks.remove(p); winners.remove(p); ungroup(p); }
        private void ungroup(Vec3i p) { if (!groups.isEmpty()) for (Set<Vec3i> g : groups.values()) g.remove(p); }
        void group(String name, Vec3i p) { ensureMutable(); groups.computeIfAbsent(name, k -> new LinkedHashSet<>()).add(p); }
        void recordOverlap(Vec3i p) { recordOverlap(p, null); }
        void recordOverlap(Vec3i p, String nodeName) {
            ensureMutable();
            overlaps++;
            indexCollision(p, 1, nodeName);
            if (overlapPositions.size() < MAX_OVERLAP_POSITIONS && overlapPosSet.add(p)) overlapPositions.add(p);
            if (nodeName != null && !nodeName.isBlank()
                    && (overlapNodes.containsKey(p) || overlapNodes.size() < MAX_OVERLAP_POSITIONS)) {
                overlapNodes.put(p, nodeName);
            }
        }
        void copyOverlap(Vec3i p, String nodeName) {
            ensureMutable();
            if (overlapPositions.size() < MAX_OVERLAP_POSITIONS && overlapPosSet.add(p)) overlapPositions.add(p);
            if (nodeName != null && !nodeName.isBlank()
                    && (overlapNodes.containsKey(p) || overlapNodes.size() < MAX_OVERLAP_POSITIONS)) {
                overlapNodes.putIfAbsent(p, nodeName);
            }
        }
    }
    public interface Sources {
        Geometry load(String path);
        default UnaryOperator<String> blockRotation(GridRotation rotation) { return state -> state; }
        default void completeBlock(Geometry geometry, Cell anchor, boolean beds, boolean doors) {}
        default void completeBlock(Geometry geometry, Cell anchor, boolean beds, boolean doors, boolean chests) {
            completeBlock(geometry, anchor, beds, doors);
        }
        default void connectNeighbors(Geometry geometry) {}
        /** A block state mirrored across axis 0 (X), 1 (Y) or 2 (Z): stairs, doors and logs turn to match. */
        default UnaryOperator<String> blockMirror(int axis) { return state -> state; }
        /** {@code block} with the properties of {@code from} that it also has (facing, half...), for Replace. */
        default String withProperties(String block, String from) { return block; }
        /** Sets properties and/or swaps block ID while optionally keeping compatible properties. */
        default String setProperties(String state, String targetBlock, String properties, boolean keepProperties) {
            return BlockPropertyOps.applyHeadless(state, targetBlock, properties, keepProperties);
        }
        /** Builds block entity data for a block placed by a BLOCK node (for example, waxed sign text), or null. */
        default Object blockEntity(String state, String signText, String signColor, boolean signGlow) { return null; }
        /**
         * Identifies the current content of a source file, such as its modification times, so a cached result
         * of a source node is reused only while the file is unchanged. Null means the source is never cached.
         */
        default Object stamp(String path) { return null; }
        /** Identifies the source implementation so cached results never collide across incompatible source loaders. */
        default Object cacheKey() { return getClass().getName(); }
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
    private long generation;
    private boolean draft;
    private EvaluationTelemetry telemetry;
    /** One frame per node being evaluated: the inputs it reads, the work its inputs did, and whether it may be cached. */
    private static final class Frame {
        final Node node; final List<EvaluationCache.Dep> deps = new ArrayList<>(); long inputWork; boolean opaque;
        Frame(Node node) { this.node = node; }
    }
    private final Deque<Frame> frames = new ArrayDeque<>();
    /** IDs of the nodes this evaluator computed rather than took from the cache, in order. */
    final List<String> computed = new ArrayList<>();
    /** Count of non-parameter nodes actually recomputed in this evaluator (used to detect fully-reused assemblies). */
    private int realComputed;
    /** Budget used so far, reused results included. */
    int work() { return work[0]; }
    /** The assembly node this evaluator is inside of; null at the root. */
    private String inside;
    /** Where a node of this evaluator's graph sits in the whole document. */
    Origin origin(Node n) {
        List<String> path = new ArrayList<>();
        for (GraphEvaluator e = this; e.parent != null; e = e.parent) path.addFirst(e.inside);
        return new Origin(path, n.id);
    }
    /** The evaluator of an assembly node's insides; one per node, so references into it share its results. */
    public GraphEvaluator child(Node node) {
        GraphEvaluator known = children.get(node.id);
        if (known != null) return known;
        var child=new GraphEvaluator(node.assembly,sources,this);
        child.inside=node.id;
        child.parameter=port->{
            if (port.paramUi != null && port.paramUi.readOnly) {
                return clampPort(port, child.portDefault(port));
            }
            Object value;
            try { value=input(node,port.id,null,()->child.portDefault(port)); }
            catch (SocketError e) { throw new NodeError(graph,node,e.socket,e.getMessage(),e); }  // blame the assembly node's input
            return clampPort(port, value);
        };
        if (cache!=null) child.cache=cache.child(node.id);
        children.put(node.id,child);
        return child;
    }
    /** Reuses and fills the cache: results of unchanged nodes carry over between runs. */
    public GraphEvaluator cached(EvaluationCache cache) { this.cache=cache; return this; }
    /** Applies shared evaluation options (generation ID, cancellation, cache, draft mode, telemetry). */
    public GraphEvaluator options(EvaluationOptions options) {
        if (options == null) return this;
        this.generation = options.generation();
        this.cancelled = options.cancelled();
        this.cache = options.cache();
        this.draft = options.draft();
        this.telemetry = options.telemetry();
        this.instanceWorldY = options.instanceWorldY();
        return this;
    }
    /** Sets the monotonic generation ID associated with this evaluation. */
    public GraphEvaluator generation(long generation) { this.generation = generation; return this; }
    public long generation() { return generation; }
    /** Enables lightweight non-exportable draft evaluation (skips decorative neighbor passes, coarser curves). */
    public GraphEvaluator draft(boolean draft) { this.draft = draft; return this; }
    public boolean isDraft() { return draft; }
    /** Attaches a thread-safe telemetry collector for hits, misses, regenerated nodes, skips, and timings. */
    public GraphEvaluator telemetry(EvaluationTelemetry telemetry) { this.telemetry = telemetry; return this; }
    /** Samples every field node it computes over the node's preview square, for thumbnails (see {@link #fieldImages()}). */
    public GraphEvaluator withFieldImages() { if (images == null) images = new LinkedHashMap<>(); return this; }
    /** The preview images of this evaluator's field nodes, keyed by node id; empty unless {@link #withFieldImages()}. */
    public Map<String,Field.Image> fieldImages() { return images == null ? Map.of() : Collections.unmodifiableMap(images); }
    /** Stops the evaluation with a CancellationException soon after this turns true. */
    public GraphEvaluator cancelWhen(BooleanSupplier stop) { cancelled = stop == null ? () -> false : stop; return this; }
    static JsonObject roleMetadata(String name, dev.vitruvius.heavymatica.core.RegionRole role) {
        JsonObject meta = new JsonObject();
        meta.addProperty("name", name);
        meta.addProperty("role", role.name());
        return meta;
    }

    // Grow disjoint boxes in X, then Z, then Y. Only extend across complete rows or layers.
    static void assignRole(JsonObject meta, Geometry source, Geometry result, Runnable check) {
        if (source.blocks.isEmpty()) throw new IllegalArgumentException("Assign Role needs input blocks");
        var remaining = new HashSet<>(source.blocks.keySet());
        var starts = new ArrayList<>(remaining);
        starts.sort(Comparator.comparingInt(Vec3i::y).thenComparingInt(Vec3i::z).thenComparingInt(Vec3i::x));
        for (var p : starts) {
            if (!remaining.contains(p)) continue;
            check.run();
            int x1 = Math.incrementExact(p.x()), z1 = Math.incrementExact(p.z()), y1 = Math.incrementExact(p.y());
            while (remaining.contains(new Vec3i(x1,p.y(),p.z()))) x1 = Math.incrementExact(x1);
            rows: while (true) {
                for (int x=p.x(); x<x1; x++)
                    if (!remaining.contains(new Vec3i(x,p.y(),z1))) break rows;
                z1 = Math.incrementExact(z1);
            }
            layers: while (true) {
                for (int z=p.z(); z<z1; z++)
                    for (int x=p.x(); x<x1; x++)
                        if (!remaining.contains(new Vec3i(x,y1,z))) break layers;
                y1 = Math.incrementExact(y1);
            }
            for (int y=p.y(); y<y1; y++)
                for (int z=p.z(); z<z1; z++)
                    for (int x=p.x(); x<x1; x++) remaining.remove(new Vec3i(x,y,z));
            if (result.regions.size() >= LIMIT) throw new IllegalArgumentException("Too many role boxes");
            result.regions.add(new Region(meta,new Box(p,new Vec3i(x1,y1,z1))));
        }
    }

    private void checkCancelled() {
        if (cancelled.getAsBoolean()) {
            if (telemetry != null) telemetry.recordCancellation();
            throw new CancellationException("Evaluation cancelled");
        }
    }
    /** One pass of a Repeat body: the index port gets {@code index}, a fed-back port gets {@code carried}. */
    private GraphEvaluator iteration(Node node, int index, Node feedbackPort, Geometry carried) {
        var body=new GraphEvaluator(node.assembly,sources,this);
        body.inside=node.id;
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
        this(graph,sources,paramOverrides,LIMIT);
    }

    public GraphEvaluator(AssemblyGraph graph,Sources sources,Map<String,JsonElement> paramOverrides,int budget) {
        if(budget<1 || budget>16_000_000) throw new IllegalArgumentException("Invalid evaluation budget");
        limit=budget;
        if (paramOverrides != null) {
            if (paramOverrides.containsKey(RouteModel.OVERRIDE_KEY)) {
                var pEl = paramOverrides.get(RouteModel.OVERRIDE_KEY);
                if (pEl != null && pEl.isJsonObject()) {
                    paintKey = pEl.deepCopy();
                    paintData = RouteModel.fromJson(pEl);
                }
            }
            for (var value : paramOverrides.values()) {
                if (value.isJsonObject() && (value.getAsJsonObject().has("alignment") || value.getAsJsonObject().has("terrain"))) {
                    routeKey = value.deepCopy();
                    route = Curve.parseOverride(value);
                    break;
                }
            }
        }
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
        limit=parent.limit;
        route=parent.route;
        routeKey=parent.routeKey;
        paintData=parent.paintData;
        paintKey=parent.paintKey;
        instanceWorldY=parent.instanceWorldY;
        slice=parent.slice;
        this.resolving = parent.resolving;
        this.cancelled = parent.cancelled;
        this.generation = parent.generation;
        this.draft = parent.draft;
        this.telemetry = parent.telemetry;
        if (parent.images != null) this.images = new LinkedHashMap<>();
    }

    private Object resolveOverride(Node port, Map<String, JsonElement> overrides) {
        if (port.paramUi != null && port.paramUi.readOnly) {
            return clampPort(port, portDefault(port));
        }
        JsonElement el = overrides.get(port.id);
        if (el == null && port.name != null) el = overrides.get(port.name);
        if (el == null || el.isJsonNull()) return clampPort(port, portDefault(port));
        if(port.op==Op.GEOMETRY_INPUT && sources instanceof WorkbenchFiles files && el.isJsonPrimitive()
            && Set.of("Custom_Portal","Custom_Pier","Custom_Road_Overlay").contains(port.name))
            return files.customSchematic(el.getAsString());
        try {
            Object resolved = switch (port.type()) {
                case NUMBER -> el.isJsonPrimitive()
                        ? (port.integer ? (double)Math.round(el.getAsDouble()) : el.getAsDouble()) : portDefault(port);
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
                    yield portDefault(port);
                }
                case BLOCK_STATE -> el.isJsonPrimitive() ? el.getAsString() : portDefault(port);
                case CURVE -> Curve.fromOverrideJson(el, draft ? Curve.DRAFT_SMOOTH_STEPS : Curve.SMOOTH_STEPS);
                default -> portDefault(port);
            };
            return clampPort(port, resolved);
        } catch (RuntimeException e) {
            return clampPort(port, portDefault(port));
        }
    }

    private static Object clampPort(Node port, Object value) {
        if (port.op == Op.NUMBER_INPUT && value instanceof Number number) {
            double v = number.doubleValue();
            if (!Double.isFinite(v)) v = port.value;
            if (port.paramUi != null) v = port.paramUi.clamp(v, port.integer);
            else if (port.integer) v = (double) Math.round(v);
            return v == 0.0 ? 0.0 : v;
        }
        if (port.op == Op.VECTOR_INPUT && value instanceof Vec3d vec && port.paramUi != null) {
            return port.paramUi.clamp(vec);
        }
        return value;
    }
    public Geometry geometry(String id) {
        if (parent != null || telemetry == null) return (Geometry) evaluate(id);
        long start = System.nanoTime();
        try {
            return (Geometry) evaluate(id);
        } finally {
            telemetry.addEvalNanos(System.nanoTime() - start);
        }
    }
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

    /** Resolves a channel path for dynamic signText, supporting numbers, vector components, vectors, and strings. */
    private Object signChannel(Node holder, String path) {
        if (path == null || path.isBlank()) throw new IllegalArgumentException("Empty channel path in signText");
        String clean = path.strip();
        int slash = clean.lastIndexOf('/');
        var key = NodeRefs.Key.parse(clean.substring(slash + 1));
        Located target = locate(holder, clean.substring(0, slash + 1) + key.name());
        Object value = target.at().param(target.node(), target.key());
        if (value instanceof Vec3i v) value = Vec3d.of(v);
        if (value instanceof Vec3d v) {
            return key.component() >= 0 ? v.get(key.component()) : v;
        }
        if (key.component() >= 0) throw new IllegalArgumentException("ch(\"" + clean + "\") is not a vector");
        return value;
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
                case "a" -> n.op == Op.MATH || n.op == Op.PYTHON ? n.mathA : 0.0;
                case "min" -> n.mathA;
                case "c", "show", "condition" -> n.mathC;
                case "along" -> n.mathA;
                case "scale" -> n.noiseScale;
                case "octaves" -> (double) n.octaves;
                case "roughness" -> n.roughness;
                case "low" -> n.mathA;
                case "high" -> n.mathC;
                case "x" -> n.vector.x();
                case "y" -> n.vector.y();
                case "z" -> n.vector.z();
                case "steps" -> (double) n.stairSteps;
                case "width" -> (double) n.stairWidth;
                default -> n.value;
            };
            case VECTOR -> switch (key) {
                case "other", "direction", "end", "heading" -> n.otherVector;
                case "third" -> n.thirdVector;
                case "pivot" -> n.pivot;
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
            Object held = n.frozen && cache != null ? cache.getFrozen(id, draft) : null;
            boolean skipParentCache = n.op == Op.ASSEMBLY && !n.bypassed && !n.frozen;
            EvaluationCache.Signature signature = cache == null || held != null || skipParentCache ? null : signature(n);
            Object value = held != null ? held : signature == null ? null : reuse(n, cache.candidates(id, signature));
            if (held != null) {
                if (cache != null) cache.recordHit(id, new EvaluationCache.Entry(signature, held, List.of(), 0L, 0L, -1L));
                if (telemetry != null) telemetry.recordCacheHit();
            } else if (value != null && telemetry != null) {
                telemetry.recordCacheHit();
            }
            if (n.frozen && cache != null && held == null && value != null) cache.putFrozen(id, value, draft);
            if (value == null) {
                int childComputedBefore = -1;
                if (skipParentCache && n.assembly != null) {
                    GraphEvaluator c = child(n);
                    childComputedBefore = c.realComputed;
                }
                if (signature != null && cache != null) cache.recordMiss();
                if (signature != null && telemetry != null) telemetry.recordCacheMiss();
                frame.deps.clear();
                value = compute(n);
                if (draft && value instanceof Geometry g && !g.isImmutable()) g.markDraft(true);
                boolean assemblyReusedAll = false;
                if (skipParentCache && childComputedBefore >= 0) {
                    GraphEvaluator c = children.get(n.id);
                    assemblyReusedAll = c != null && c.realComputed == childComputedBefore;
                }
                if (!assemblyReusedAll) {
                    computed.add(id);
                    if (!(n.parameter() && parameter != null)) realComputed++;
                    if (telemetry != null && !(n.parameter() && parameter != null)) telemetry.recordRegeneratedNode();
                }
                if (n.frozen && cache != null) cache.putFrozen(id, value, draft);
                if (signature != null && !frame.opaque)
                    cache.put(id, signature, value, List.copyOf(frame.deps), work[0] - before - frame.inputWork);
                else if (cache != null && !skipParentCache) cache.remove(id);
            }
            memo.put(id,value);
            stats.put(id, describe(value, ownTime(start, inputs)));
            if (images != null && value instanceof Field field)
                images.put(id, Field.Image.sample(field, n.previewX, n.previewY, n.previewZ, n.previewSize));
            return value;
        } catch (NodeError e) {
            if (cache != null) cache.remove(id);
            if (e.graph == graph || ownedByAncestor(e)) throw e;          // an upstream node already owns it
            throw new NodeError(graph, n, null, e.getMessage(), e);        // failed inside this nested assembly
        } catch (SocketError e) {
            if (cache != null) cache.remove(id);
            throw new NodeError(graph, n, e.socket, e.getMessage(), e);
        } catch (CancellationException e) {
            throw e;                                                       // superseded preview, not a node failure
        } catch (RuntimeException e) {
            if (cache != null) cache.remove(id);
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
    private Object reuse(Node n, List<EvaluationCache.Entry> candidates) {
        if (candidates.isEmpty()) return null;
        for (EvaluationCache.Entry entry : candidates) {
            boolean matched = true;
            for (var dep : entry.deps()) {
                Object now = dep.reference() == null ? evaluate(dep.wire()) : reference(n, dep.reference(), n.refs.get(dep.reference()));
                if (!sameValue(now, dep.value())) { matched = false; break; }
            }
            if (matched) {
                cache.recordHit(n.id, entry);
                budget(entry.cost());                                  // the budget counts reused work as if it ran again
                return entry.value();
            }
        }
        return null;
    }
    /** Geometry is compared by identity (an unchanged node keeps its object), plain values by equality. */
    static boolean sameValue(Object now, Object before) {
        return now == before || (!(now instanceof Geometry) && Objects.equals(now, before));
    }
    static void freezeIfGeometry(Object value) {
        if (value instanceof Geometry g) g.freeze();
    }
    private boolean nodeUsesDraft(Node n) {
        return n.op == Op.CURVE || n.op == Op.CURVE_CIRCLE || (n.connectPanes && supportsNeighborConnections(n.op));
    }
    private static final java.util.Set<String> LAYOUT_FIELDS =
            java.util.Set.of("canvasX", "canvasY", "collapsed", "boxes", "layout");
    private static final java.lang.reflect.Field[] NODE_SIG_FIELDS = collectNodeSignatureFields();
    private static java.lang.reflect.Field[] collectNodeSignatureFields() {
        List<java.lang.reflect.Field> fields = new ArrayList<>();
        for (Class<?> c = Node.class; c != null && c != Object.class; c = c.getSuperclass()) {
            for (var f : c.getDeclaredFields()) {
                int mod = f.getModifiers();
                if (java.lang.reflect.Modifier.isStatic(mod) || java.lang.reflect.Modifier.isTransient(mod)) continue;
                if (LAYOUT_FIELDS.contains(f.getName())) continue;
                f.setAccessible(true);
                fields.add(f);
            }
        }
        return fields.toArray(new java.lang.reflect.Field[0]);
    }

    /**
     * Everything compute() reads from the node itself, or null when the node must not be cached. Canvas layout
     * is left out, so moving or collapsing nodes reuses their results.
     * Snapshots non-layout fields directly without Gson reflection for fast warm cache validation.
     */
    private EvaluationCache.Signature signature(Node n) {
        if (n.parameter() && parameter != null) return null;  // its value comes from outside this graph
        Object stamp = null;
        if (n.op == Op.SOURCE) {
            stamp = sources.stamp(n.path);
            if (stamp == null) return null;
        }
        int baseLen = NODE_SIG_FIELDS.length;
        int extra = 7; // routeKey, paintKey, instanceWorldY, slice, limit, sources.cacheKey, draft flag, (plus upstream, stamp)
        Object[] snap = new Object[baseLen + extra + 2];
        for (int i = 0; i < baseLen; i++) {
            try {
                snap[i] = snapshotFieldValue(NODE_SIG_FIELDS[i].get(n));
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("Failed to read node field for cache signature", e);
            }
        }
        int idx = baseLen;
        snap[idx++] = routeKey;
        snap[idx++] = paintKey;
        snap[idx++] = instanceWorldY;
        snap[idx++] = slice;
        snap[idx++] = limit;
        snap[idx++] = sources.cacheKey();
        snap[idx++] = (draft && nodeUsesDraft(n)) ? Boolean.TRUE : Boolean.FALSE;
        if (n.op != Op.SWITCH && !n.inputs.isEmpty()) {
            Map<String, String> upstream = new HashMap<>(n.inputs.size() * 2);
            for (var input : n.inputs.entrySet()) {
                Node from = graph.find(input.getValue());
                upstream.put(input.getKey(), from.op + " " + from.name);
            }
            snap[idx++] = upstream;
        } else {
            snap[idx++] = null;
        }
        snap[idx] = stamp == null ? null : stamp.toString();
        return new EvaluationCache.Signature(snap);
    }

    private static Object snapshotFieldValue(Object val) {
        if (val == null || val instanceof String || val instanceof Number || val instanceof Boolean
                || val instanceof Enum<?> || val instanceof Vec3d || val instanceof Vec3i) {
            return val;
        }
        if (val instanceof Map<?, ?> m) {
            return m.isEmpty() ? Map.of() : new LinkedHashMap<>(m);
        }
        if (val instanceof List<?> l) {
            return l.isEmpty() ? List.of() : new ArrayList<>(l);
        }
        if (val instanceof Set<?> s) {
            return s.isEmpty() ? Set.of() : new LinkedHashSet<>(s);
        }
        // Fallback for nested mutable spec/config objects (guide, check, spline, paramUi, assembly).
        JsonElement json = AssemblyGraph.JSON.toJsonTree(val);
        stripLayout(json);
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
        if (cells < 0 || cells > limit - work[0]) throw new IllegalArgumentException("Assembly exceeds evaluation budget");
        work[0] += (int)cells;
    }
    private void overlay(Geometry dest, Geometry source, Vec3i offset) {
        overlay(dest,source,offset,GridRotation.NONE,p -> true,true,null);
    }
    private void overlay(Geometry dest, Geometry source, Vec3i offset, GridRotation rotation, Predicate<Vec3i> includes) {
        overlay(dest,source,offset,rotation,includes,true,null);
    }
    private void overlay(Geometry dest, Geometry source, Vec3i offset, GridRotation rotation, Predicate<Vec3i> includes, boolean copyRegions) {
        overlay(dest,source,offset,rotation,includes,copyRegions,null);
    }
    private void overlay(Geometry dest, Geometry source, Vec3i offset, GridRotation rotation, Predicate<Vec3i> includes, boolean copyRegions, String sourceName) {
        UnaryOperator<Vec3i> move = rotation.equals(GridRotation.NONE) && offset.equals(Vec3i.ZERO)
                ? UnaryOperator.identity()
                : p -> rotation.apply(p).add(offset);
        var rotateState = rotation.equals(GridRotation.NONE) ? null : sources.blockRotation(rotation);
        overlayTransformed(dest, source, move, rotateState, includes, copyRegions, sourceName);
    }
    void overlayTransformed(Geometry dest, Geometry source, UnaryOperator<Vec3i> move, UnaryOperator<String> stateTransform,
                            Predicate<Vec3i> includes, boolean copyRegions) {
        overlayTransformed(dest, source, move, stateTransform, includes, copyRegions, null);
    }
    void overlayTransformed(Geometry dest, Geometry source, UnaryOperator<Vec3i> move, UnaryOperator<String> stateTransform,
                            Predicate<Vec3i> includes, boolean copyRegions, String sourceName) {
        budget((long)source.blocks.size() + source.cuts.size() + source.regions.size());
        if (dest.blocks.isEmpty() && sourceName != null) dest.initialSource = sourceName;
        Map<String,String> states = stateTransform == null ? null : new HashMap<>();
        int survivingSourceOverlaps = 0;
        boolean indexed = dest.collisions != null && source.collisions != null && !source.collisions.isEmpty();
        for (Vec3i op : indexed ? source.collisions.keySet() : source.overlapPositions) {
            Vec3i moved = move.apply(op);
            if (!includes.test(moved)) continue;
            int events = indexed ? source.collisions.get(op) : 1;
            String who = indexed ? source.sourcesAtCollision.get(op) : source.overlapNodes.get(op);
            survivingSourceOverlaps += events;
            dest.indexCollision(moved, events, who);
            dest.copyOverlap(moved, who);
        }
        if (source.overlaps > 0) {
            if (indexed || source.overlapPositions.size() >= source.overlaps) dest.overlaps += survivingSourceOverlaps;
            else dest.overlaps += copyRegions ? source.overlaps : survivingSourceOverlaps;
        }
        int visited = 0;
        for (var entry : source.blocks.entrySet()) {
            if ((visited++ & 4095) == 0) checkCancelled();
            Vec3i p = move.apply(entry.getKey());
            if (!includes.test(p)) continue;
            if (dest.blocks.containsKey(p)) {
                String prev = dest.winners.get(p);
                if (prev == null) prev = dest.initialSource;
                String incoming = source.winners.getOrDefault(entry.getKey(), sourceName);
                dest.recordOverlap(p, formatOverlapNode(prev, incoming));
            }
            Cell cell = entry.getValue();
            if (states != null) cell = new Cell(states.computeIfAbsent(cell.state(),stateTransform),cell.blockEntity());
            dest.put(p,cell);
            String winner=source.winners.get(entry.getKey());
            if (winner!=null) dest.winners.put(p,winner);
        }
        for (var group : source.groups.entrySet()) {
            Set<Vec3i> into = dest.groups.computeIfAbsent(group.getKey(), k -> new LinkedHashSet<>());
            for (Vec3i p : group.getValue()) {
                if ((visited++ & 4095) == 0) checkCancelled();
                if (!source.blocks.containsKey(p)) continue;
                Vec3i target = move.apply(p);
                if (includes.test(target)) into.add(target);
            }
        }
        for (Vec3i p : source.cuts) {
            if ((visited++ & 4095) == 0) checkCancelled();
            Vec3i target = move.apply(p);
            if (includes.test(target)) dest.erase(target);
        }
        if (!source.notes.isEmpty())
            dest.notes.addAll(source.notes, move == UnaryOperator.<Vec3i>identity() && stateTransform == null ? Placement.IDENTITY : Placement.of(move));
        if (copyRegions) for (Region r : source.regions) dest.regions.add(new Region(r.metadata,r.box.transformed(move)));
    }
    record Locations(List<Vec3i> points) {
        Locations { points = List.copyOf(points); }
    }
    /**
     * Houdini's bypass flag: the first wired input of the node's own output type passes through unchanged, and with no
     * such input the node gives an empty value (no blocks, 0, air). A bypassed Switch passes its first wired input.
     */
    private Object bypass(Node n) {
        for (String socket : n.sockets()) {
            if (n.op == Op.SWITCH && socket.equals("index")) continue;
            if (n.inputs.containsKey(socket) && n.inputType(socket) == n.type()) return input(n,socket,null);
        }
        return empty(n.type());
    }
    /** Houdini's connected pieces: blocks touching by a face, in order of each piece's lowest, then first, block. */
    List<Geometry> pieces(Geometry whole) {
        budget(whole.blocks.size());
        List<Geometry> out = new ArrayList<>();
        Set<Vec3i> seen = new HashSet<>();
        List<Vec3i> order = new ArrayList<>(whole.blocks.keySet());
        order.sort(Comparator.comparingInt(Vec3i::y).thenComparingInt(Vec3i::x).thenComparingInt(Vec3i::z));
        for (Vec3i start : order) {
            if (!seen.add(start)) continue;
            Geometry piece = new Geometry();
            Deque<Vec3i> queue = new ArrayDeque<>(List.of(start));
            while (!queue.isEmpty()) {
                Vec3i p = queue.poll();
                piece.put(p,whole.blocks.get(p));
                for (Vec3i side : SIDES) {
                    Vec3i q = p.add(side);
                    if (whole.blocks.containsKey(q) && seen.add(q)) queue.add(q);
                }
            }
            for (var g : whole.groups.entrySet())
                for (Vec3i p : g.getValue()) if (piece.blocks.containsKey(p)) piece.group(g.getKey(),p);
            out.add(piece);
        }
        return out;
    }
    /** The positions of a named group that still hold a block; a blank name means every block. */
    static Set<Vec3i> selection(Geometry g, String name) {
        String group = name == null ? "" : name.strip();
        if (group.isEmpty()) return g.blocks.keySet();
        Set<Vec3i> members = g.groups.get(group);
        if (members == null) throw new IllegalArgumentException("No group named " + group);
        Set<Vec3i> present = new LinkedHashSet<>();
        for (Vec3i p : members) if (g.blocks.containsKey(p)) present.add(p);
        return present;
    }
    /** "stone_bricks[...]" to "minecraft:stone_bricks"; null for a blank filter. */
    static String blockId(String state) { return BlockPropertyOps.blockId(state); }
    /** A stable random number in [0, 1) for a position and seed, the same in every evaluation. */
    static double chance(long seed, Vec3i p) {
        long h = seed * 0x9E3779B97F4A7C15L + p.x() * 0xC2B2AE3D27D4EB4FL + p.y() * 0x165667B19E3779F9L + p.z() * 0x27D4EB2F165667C5L;
        return new SplittableRandom(h).nextDouble();
    }
    static String formatOverlapNode(String prev, String incoming) {
        if (prev == null || prev.isBlank()) return incoming;
        if (incoming == null || incoming.isBlank() || prev.equals(incoming)) return prev;
        return prev + " vs " + incoming;
    }
    private String nodeName(Node n, String socket) {
        String wire = n.inputs.get(socket);
        return wire == null ? null : graph.find(wire).name;
    }
    private static final Vec3i[] SIDES = {new Vec3i(1,0,0),new Vec3i(-1,0,0),new Vec3i(0,0,1),new Vec3i(0,0,-1),new Vec3i(0,1,0),new Vec3i(0,-1,0)};
    /** Keeps the blocks within thickness steps of the surface (layer by layer: the outline of each Y layer). */
    private void hollow(Node n, Geometry g) {
        int thickness = Math.clamp(intNumber(n,"thickness",n.thickness),1,256);
        int sides = n.perLayer ? 4 : 6;
        budget(g.blocks.size());
        Map<Vec3i,Integer> depth = new HashMap<>();
        Deque<Vec3i> queue = new ArrayDeque<>();
        for (Vec3i p : g.blocks.keySet()) {
            for (int i = 0; i < sides; i++) if (!g.blocks.containsKey(p.add(SIDES[i]))) { depth.put(p,0); queue.add(p); break; }
        }
        while (!queue.isEmpty()) {
            Vec3i p = queue.poll();
            int d = depth.get(p);
            if (d + 1 >= thickness) continue;
            for (int i = 0; i < sides; i++) {
                Vec3i q = p.add(SIDES[i]);
                if (g.blocks.containsKey(q) && !depth.containsKey(q)) { depth.put(q,d+1); queue.add(q); }
            }
        }
        for (Vec3i p : new ArrayList<>(g.blocks.keySet())) if (!depth.containsKey(p)) g.delete(p);
    }
    /** Fills every empty cell that air from outside the bounds cannot reach (per Y layer: open tops still fill). */
    private void fillInside(Node n, Geometry g) {
        if (g.blocks.isEmpty()) return;
        String block = (String)input(n,"block",n.block);
        Box b = g.bounds();
        Vec3i lo = b.min().sub(GraphEvaluator.ONE), hi = b.maxExclusive();      // one empty cell of margin, inclusive
        Vec3i size = hi.sub(lo).add(GraphEvaluator.ONE);
        long volume = Math.multiplyExact(Math.multiplyExact((long)size.x(),size.y()),size.z());
        budget(volume);
        int sides = n.perLayer ? 4 : 6;
        Set<Vec3i> outside = new HashSet<>();
        Deque<Vec3i> queue = new ArrayDeque<>();
        if (n.perLayer) {
            for (int y = lo.y(); y <= hi.y(); y++) {
                for (int x = lo.x(); x <= hi.x(); x++) { seed(g,outside,queue,new Vec3i(x,y,lo.z())); seed(g,outside,queue,new Vec3i(x,y,hi.z())); }
                for (int z = lo.z(); z <= hi.z(); z++) { seed(g,outside,queue,new Vec3i(lo.x(),y,z)); seed(g,outside,queue,new Vec3i(hi.x(),y,z)); }
            }
        } else seed(g,outside,queue,lo);
        while (!queue.isEmpty()) {
            Vec3i p = queue.poll();
            if ((outside.size() & 4095) == 0) checkCancelled();
            for (int i = 0; i < sides; i++) {
                Vec3i q = p.add(SIDES[i]);
                if (q.x() < lo.x() || q.y() < lo.y() || q.z() < lo.z() || q.x() > hi.x() || q.y() > hi.y() || q.z() > hi.z()) continue;
                seed(g,outside,queue,q);
            }
        }
        Cell fill = new Cell(block,null);
        for (int y = b.min().y(); y < b.maxExclusive().y(); y++, checkCancelled())
            for (int z = b.min().z(); z < b.maxExclusive().z(); z++)
                for (int x = b.min().x(); x < b.maxExclusive().x(); x++) {
                    Vec3i p = new Vec3i(x,y,z);
                    if (!g.blocks.containsKey(p) && !outside.contains(p)) g.put(p,fill);
                }
    }
    private static void seed(Geometry g, Set<Vec3i> outside, Deque<Vec3i> queue, Vec3i p) {
        if (!g.blocks.containsKey(p) && outside.add(p)) queue.add(p);
    }
    /**
     * Houdini's Object Merge: the output of the node at {@code path}, such as {@code OUT_walls}, {@code ../OUT_walls}
     * or {@code Walls/OUT_trim} (into an assembly). Steps are node names or IDs.
     */
    private Object objectMerge(Node n) {
        String path = n.path == null ? "" : n.path.strip();
        if (path.isEmpty()) return new Geometry();
        String[] steps = path.split("/");
        GraphEvaluator at = this;
        int i = 0;
        for (; i < steps.length - 1 && steps[i].equals(".."); i++) {
            at = at.parent;
            if (at == null) throw new IllegalArgumentException("Object merge " + path + " climbs above the top assembly");
        }
        for (; i < steps.length - 1; i++) {
            Node step = NodeRefs.find(at.graph, steps[i]);
            if (step == null || step.assembly == null) throw new IllegalArgumentException("Object merge " + path + ": no assembly " + steps[i]);
            at = at.child(step);
        }
        Node target = NodeRefs.find(at.graph, steps[steps.length - 1]);
        if (target == null) throw new IllegalArgumentException("Object merge " + path + ": no node " + steps[steps.length - 1]);
        if (target == n) throw new IllegalArgumentException("Object merge points at itself");
        if (target.type() != Type.GEOMETRY) throw new IllegalArgumentException("Object merge " + path + " makes no geometry");
        // the cache cannot see this dependency: never reuse this node, or assemblies around it, from it
        for (GraphEvaluator up = this; up != null; up = up.parent) {
            Frame open = up.frames.peek();
            if (open != null) open.opaque = true;
        }
        return at.evaluate(target.id);
    }
    private Curve optionalCurve(Node n) { return (Curve) input(n,"curve",null,()->null); }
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
        if (n.bypassed && n.bypassable()) return bypass(n);
        Geometry result = new Geometry();
        switch (n.op) {
            case ASSEMBLY -> { return child(n).geometry(n.assembly.output); }
            case REPEAT -> {
                int count = intNumber(n,"count",n.count);
                if (count < 0 || count > MAX_ITERATIONS)
                    throw new IllegalArgumentException("Repeat count must be between 0 and " + MAX_ITERATIONS);
                if (n.eachPiece) {
                    Node port = n.assembly.nodes.stream().filter(p -> p.op == Op.GEOMETRY_INPUT).findFirst()
                            .orElseThrow(() -> new IllegalArgumentException("For each piece needs a geometry input in the body"));
                    Geometry whole = (Geometry)input(n,port.id,new Geometry());
                    result.notes.addAll(whole.notes,Placement.IDENTITY);
                    List<Geometry> pieces = pieces(whole);
                    if (pieces.size() > MAX_ITERATIONS)
                        throw new IllegalArgumentException(pieces.size() + " pieces: at most " + MAX_ITERATIONS);
                    for (int i = 0; i < pieces.size(); i++) {
                        if (cancelled.getAsBoolean()) throw new java.util.concurrent.CancellationException("Superseded");
                        overlay(result,iteration(n,i,port,pieces.get(i)).geometry(n.assembly.output),Vec3i.ZERO);
                    }
                    return result;
                }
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
                return parameter == null ? clampPort(n, portDefault(n)) : parameter.apply(n);
            }
            case SOURCE -> {
                Geometry linked = sources.load(n.path);
                if (linked.notes.isEmpty()) return linked;
                result = PythonNode.copy(linked);
                result.notes.clear();
                result.notes.addAll(linked.notes.foreign(origin(n)),Placement.IDENTITY);
                return result;
            }
            case BLOCK_STATE -> { return n.refs.containsKey(NodeRefs.VALUE) ? reference(n,NodeRefs.VALUE,n.refs.get(NodeRefs.VALUE)) : n.block; }
            case NULL, DOT -> { return input(n,"input",null,()->empty(n.type())); }
            case OBJECT_MERGE -> { return objectMerge(n); }
            case ASSIGN_ROLE -> {
                assignRole(roleMetadata(n.name,n.role),geo(n,"geometry"),result,this::checkCancelled);
                result.notes.addAll(geo(n,"geometry").notes,Placement.IDENTITY);
            }
            case MIRROR -> {
                Geometry source = geo(n,"geometry");
                Vec3d pivot = SymmetryOps.resolvePivot(n, source, () -> vec3d(n, "pivot", n.pivot));
                String srcName = nodeName(n, "geometry");
                Geometry mirrored = SymmetryOps.mirror(n, source, pivot, sources, this::overlayTransformed, srcName);
                if (n.keep) overlay(result, source, Vec3i.ZERO, GridRotation.NONE, p -> true, true, srcName);
                overlay(result, mirrored, Vec3i.ZERO, GridRotation.NONE, p -> true, true, n.keep ? n.name : srcName);
            }
            case SYMMETRY_ARRAY -> {
                Geometry source = geo(n,"geometry");
                Vec3d pivot = SymmetryOps.resolvePivot(n, source, () -> vec3d(n, "pivot", n.pivot));
                SymmetryOps.symmetryArray(n, source, pivot, result, sources, this::overlayTransformed, n.name);
            }
            case GROUP -> {
                Geometry source = geo(n,"geometry");
                overlay(result,source,Vec3i.ZERO);
                String name = n.group.strip();
                if (name.isEmpty()) throw new IllegalArgumentException("Name the group");
                Geometry mask = n.inputs.containsKey("mask") ? geo(n,"mask") : null;
                double share = scalar(n,"percent",n.value) / 100;
                long seed = Math.round(scalar(n,"seed",n.seed));
                Vec3i lo = null, hi = null;
                if (n.useBox) {
                    Vec3i a = n.vector.toVec3i(), b = n.otherVector.toVec3i();
                    lo = new Vec3i(Math.min(a.x(),b.x()),Math.min(a.y(),b.y()),Math.min(a.z(),b.z()));
                    hi = new Vec3i(Math.max(a.x(),b.x()),Math.max(a.y(),b.y()),Math.max(a.z(),b.z()));
                }
                String match = blockId(n.match);
                Set<Vec3i> members = new LinkedHashSet<>();
                for (var cell : result.blocks.entrySet()) {
                    Vec3i p = cell.getKey();
                    if (match != null && !match.equals(blockId(cell.getValue().state()))) continue;
                    if (lo != null && (p.x() < lo.x() || p.y() < lo.y() || p.z() < lo.z() || p.x() > hi.x() || p.y() > hi.y() || p.z() > hi.z())) continue;
                    if (mask != null && !mask.blocks.containsKey(p)) continue;
                    if (share < 1 && chance(seed,p) >= share) continue;
                    members.add(p);
                }
                result.groups.put(name,members);
            }
            case BLAST -> {
                Geometry source = geo(n,"geometry");
                overlay(result,source,Vec3i.ZERO);
                Set<Vec3i> chosen = selection(source,n.group);
                for (Vec3i p : new ArrayList<>(result.blocks.keySet()))
                    if (chosen.contains(p) != n.keepOnly) result.delete(p);
            }
            case REPLACE -> {
                Geometry source = geo(n,"geometry");
                overlay(result,source,Vec3i.ZERO);
                String to = (String)input(n,"block",n.block);
                double share = scalar(n,"percent",n.value) / 100;
                long seed = Math.round(scalar(n,"seed",n.seed));
                String match = blockId(n.match);
                Map<String,String> states = new HashMap<>();
                for (Vec3i p : selection(source,n.group)) {
                    Cell old = result.blocks.get(p);
                    if (old == null || match != null && !match.equals(blockId(old.state()))) continue;
                    if (share < 1 && chance(seed,p) >= share) continue;
                    String state = !n.keepProperties || to.contains("[") ? to
                            : states.computeIfAbsent(old.state(), from -> sources.withProperties(to,from));
                    putPreservingGroups(result, p, new Cell(state, null));
                }
                Diagnostic warning = BlockPropertyOps.replaceKeepPropsWarning(n, origin(n), to);
                if (warning != null) result.notes.add(warning);
            }
            case SET_PROPERTY -> {
                Geometry source = geo(n, "geometry");
                overlay(result, source, Vec3i.ZERO);
                String targetBlock = (String) input(n, "block", n.block);
                String props = n.properties == null ? "" : n.properties;
                BlockPropertyOps.parseProperties(props);
                String match = blockId(n.match);
                Map<String, String> states = new HashMap<>();
                for (Vec3i p : selection(source, n.group)) {
                    Cell old = result.blocks.get(p);
                    if (old == null || (match != null && !match.equals(blockId(old.state())))) continue;
                    String state = states.computeIfAbsent(old.state(),
                            from -> sources.setProperties(from, targetBlock, props, n.keepProperties));
                    boolean keepBe = targetBlock == null || targetBlock.isBlank()
                            || Objects.equals(blockId(targetBlock), blockId(old.state()));
                    putPreservingGroups(result, p, new Cell(state, keepBe ? old.blockEntity() : null));
                }
            }
            case PYTHON -> {
                Geometry first = (Geometry) input(n,"geometry",null,Geometry::new);
                Geometry second = (Geometry) input(n,"geometry2",null,Geometry::new);
                int resolvedSeed = intNumber(n,"seed",n.seed);
                List<PythonNode.Param> params = PythonNode.parseParams(n.code);
                Map<String, Object> extra = params.isEmpty() ? Map.of() : new LinkedHashMap<>();
                for (PythonNode.Param p : params) {
                    String stored = n.pyParams != null ? n.pyParams.get(p.name()) : null;
                    if (p.type() == PythonNode.ParamType.BLOCK) {
                        String def = stored != null ? stored : p.defaultValue();
                        extra.put(p.name(), (String) input(n, p.name(), def));
                    } else {
                        double def = PythonNode.paramDouble(p, stored);
                        extra.put(p.name(), scalar(n, p.name(), def));
                    }
                }
                var run = PythonNode.run(n.code, first, second, scalar(n,"a",n.mathA), scalar(n,"b",n.value), scalar(n,"c",n.mathC),
                        resolvedSeed, extra, cancelled, n.id,
                        new PythonNode.Context(
                                n.sockets().contains("curve1") ? (Curve) input(n, "curve1", null, () -> Curve.EMPTY) : Curve.EMPTY,
                                origin(n), route, slice, limit, paintData, instanceWorldY));
                return run.geometry();
            }
            case SHELL -> {
                Geometry source = geo(n,"geometry");
                overlay(result,source,Vec3i.ZERO);
                if (n.fillInside) fillInside(n,result);
                else hollow(n,result);
            }
            case SWITCH -> {
                int inputs = Math.clamp(n.switchInputs,1,MAX_SWITCH_INPUTS);
                int index = Math.clamp(intNumber(n,"index",n.value),0,inputs-1);
                if (telemetry != null && inputs > 1) telemetry.recordSkippedBranches(inputs - 1L);
                return input(n,"in"+index,null,()->empty(n.type()));
            }
            case CURVE -> {
                if (n.curvePoints.size() > 4096) throw new IllegalArgumentException("Too many curve points");
                return SplineData.of(n).curve(SplineSpec.type(n),origin(n),draft ? Curve.DRAFT_SMOOTH_STEPS : Curve.SMOOTH_STEPS);
            }
            case CURVE_LINE -> { return new Curve(List.of(vec3d(n,"start",n.vector),vec3d(n,"end",n.otherVector)),false); }
            case CURVE_CIRCLE -> { return Curve.circle(vec3d(n,"center",n.vector),scalar(n,"radius",n.value),Math.clamp(n.axis,0,2),n.mathC); }
            case CURVE_POINTS -> {
                List<Vec3i> points = new ArrayList<>();
                for (Curve.Sample sample : curve(n).resample(scalar(n,"spacing",n.value),scalar(n,"along",n.mathA),limit)) {
                    Vec3i p = sample.block();
                    if (points.isEmpty() || !points.getLast().equals(p)) points.add(p);
                }
                return new Locations(points);
            }
            case CURVE_INSTANCE -> {
                Geometry asset = geo(n,"asset");
                Curve path = curve(n);
                for (Curve.Sample sample : path.resample(scalar(n,"spacing",n.value),scalar(n,"along",n.mathA),limit)) {
                    var rotation = n.curveAlign ? new GridRotation(0,sample.yTurns(),0) : GridRotation.NONE;
                    overlay(result,asset,sample.block(),rotation,p -> true);
                }
                result.curves.add(path);
            }
            case CURVE_BLOCKS -> {
                Curve path = curve(n);
                Cell block = new Cell((String)input(n,"block",n.block),null);
                Set<Vec3i> cells = path.rasterize(limit);
                budget(cells.size());
                for (Vec3i p : cells) result.put(p,block);
                result.curves.add(path);
            }
            case BLOCK -> {
                String state = (String)input(n,"block",n.block);
                String signText = n.signText;
                if (SignTextEvaluator.isDynamic(signText)) {
                    // Dynamic signs read arbitrary channels without declaring Frame.deps refs, so never cache them.
                    Frame frame = frames.peek();
                    if (frame != null) frame.opaque = true;
                    signText = SignTextEvaluator.evaluate(signText, path -> signChannel(n, path));
                }
                Object be = (signText != null && !signText.isBlank())
                        ? sources.blockEntity(state, signText, n.signColor, n.signGlow) : null;
                Cell block = new Cell(state,be);
                result.put(Vec3i.ZERO,block);
                if (n.completeBeds || !n.singleDoorHalf || n.completeChests)
                    sources.completeBlock(result,block,n.completeBeds,!n.singleDoorHalf,n.completeChests);
            }
            case STAIR_FLIGHT -> {
                int steps = intNumber(n, "steps", n.stairSteps);
                int width = intNumber(n, "width", n.stairWidth);
                String tread = (String) input(n, "block", n.block);
                String fill = (String) input(n, "fill", n.fill);
                StairFlightGenerator.generate(result, steps, width, n.stairFacing, n.stairSolid,
                        n.stairLandingStart, n.stairLandingEnd, tread, fill, this::budget);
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
                Geometry source = geo(n,"geometry");
                var rotation = new GridRotation(intNumber(n,"turnsX",n.turnsX),intNumber(n,"turns",n.turns),
                        intNumber(n,"turnsZ",n.turnsZ));
                Vec3i offset = vec3i(n,"offset",n.vector);
                Vec3d pivot = SymmetryOps.resolvePivot(n, source, () -> vec3d(n, "pivot", n.pivot));
                UnaryOperator<Vec3i> move = SymmetryOps.rotationMove(rotation, pivot, offset);
                overlayTransformed(result, source, move, rotation.equals(GridRotation.NONE) ? null : sources.blockRotation(rotation), p -> true, true, nodeName(n, "geometry"));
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
                if (n.mergeInputs == 0) {
                    Geometry lower=geo(n,"lower"), upper=geo(n,"upper");
                    Geometry mask = n.inputs.containsKey("mask") ? geo(n,"mask") : null;
                    Predicate<Vec3i> includes = p -> mask == null || mask.blocks.containsKey(p) != n.invertMask;
                    if (mask != null) result.notes.addAll(mask.notes,Placement.IDENTITY);
                    overlay(result,lower,Vec3i.ZERO,GridRotation.NONE,p -> true,true,nodeName(n,"lower"));
                    overlay(result,upper,Vec3i.ZERO,GridRotation.NONE,includes,true,nodeName(n,"upper"));
                    String winner=graph.find(n.inputs.get("upper")).name;
                    for (Vec3i p:upper.blocks.keySet())
                        if (lower.blocks.containsKey(p) && includes.test(p))
                            result.winners.put(p,winner);
                } else {
                    Geometry out = result;
                    MergeInputs.mergeVariadic(n, graph, out,
                            key -> geo(n, key),
                            (layer, includes, sourceName) -> overlay(out, layer, Vec3i.ZERO, GridRotation.NONE, includes, true, sourceName));
                }
            }
            case CUT -> {
                overlay(result,geo(n,"geometry"),Vec3i.ZERO);
                Geometry cutter = geo(n,"cutter");
                result.notes.addAll(cutter.notes,Placement.IDENTITY);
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
                if (count < 0 || count > limit) throw new IllegalArgumentException("Invalid array count");
                budget(count);
                Vec3i step = vec3i(n,"step",n.vector), pos = Vec3i.ZERO;
                for (int i=0;i<count;i++,pos=pos.add(step)) overlay(result,shape,pos,GridRotation.NONE,p -> true,true,n.name);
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
            case MASK -> {
                Geometry g = geo(n,"geometry");
                BlockMask mask = BlockMask.parse(n.pattern);
                int clearance = Math.max(0, intNumber(n,"clearance",n.value));
                budget((long)g.blocks.size() * Math.max(1, Integer.bitCount(n.faces & BlockMask.ALL_FACES)));
                Set<Vec3i> points = new LinkedHashSet<>();
                for (var entry : g.blocks.entrySet()) {
                    String state = entry.getValue().state();
                    if (BlockMask.air(state) || mask.matches(state) == n.invertMask) continue;
                    Vec3i p = entry.getKey();
                    for (BlockMask.Face face : BlockMask.Face.values()) {
                        if (!face.in(n.faces)) continue;
                        if (clear(g, p, face.normal, clearance)) points.add(p.add(face.normal));
                    }
                }
                List<Vec3i> sorted = new ArrayList<>(points);
                sorted.sort(Comparator.comparingInt(Vec3i::y).thenComparingInt(Vec3i::z).thenComparingInt(Vec3i::x));
                return new Locations(sorted);
            }
            case SCATTER -> {
                List<Vec3i> points = new ArrayList<>(((Locations)input(n,"surface",null)).points);
                int seed = intNumber(n,"seed",n.seed);
                if (n.inputs.containsKey("density")) points = weightedOrder(points,field(n,"density"),seed);
                else Collections.shuffle(points,new Random(seed));
                int count = Math.clamp(intNumber(n,"count",n.count),0,points.size());
                double spacing = scalar(n,"spacing",n.value);
                if (spacing <= 1) return new Locations(points.subList(0,count));
                return new Locations(spaced(points,count,spacing));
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
                String assetName = nodeName(n,"asset");
                for (Vec3i p : ((Locations)input(n,"points",null)).points) {
                    if (!n.randomTurns) { overlay(result,asset,p,GridRotation.NONE,q -> true,true,assetName); continue; }
                    int turns = (int)Math.floor(chance(n.seed,p) * 4);
                    overlay(result,asset,p,new GridRotation(0,turns,0),q -> true,true,assetName);
                }
            }
            case EDIT -> {
                overlay(result,(Geometry)input(n,"geometry",new Geometry()),Vec3i.ZERO);
                for (Stroke s : n.edits) {
                    if (s.block().isEmpty()) result.erase(s.position());
                    else result.put(s.position(),new Cell(s.block(),null));
                }
            }
            case GUIDE, HANDLE, HANDLE_OUTPUT, VALIDATE, VALIDATION_GATE -> {
                Geometry source = (Geometry)input(n,"geometry",null,Geometry::new);
                overlay(result,source,Vec3i.ZERO);
                result.curves.addAll(source.curves);
                Origin here = origin(n);
                switch (n.op) {
                    case GUIDE -> {
                        if (scalar(n,"show",n.mathC) != 0 && n.guide.visible)
                            result.notes.add(AnnotationNodes.guide(n,here,optionalCurve(n),vec3d(n,"position",n.vector),vec3d(n,"end",n.otherVector),
                                    scalar(n,"radius",n.value),source));
                    }
                    case HANDLE -> result.notes.add(AnnotationNodes.handle(n,here,optionalCurve(n),vec3d(n,"position",n.vector),
                            vec3d(n,"heading",n.otherVector),scalar(n,"radius",n.value),scalar(n,"show",n.mathC) != 0));
                    case HANDLE_OUTPUT -> { for (int i = 1; i <= 4; i++) if (n.inputs.containsKey("in"+i)) result.notes.addAll(geo(n,"in"+i).notes,Placement.IDENTITY); }
                    case VALIDATE -> {
                        Curve path = optionalCurve(n);
                        if (n.check.kind.curve() && path == null) throw new SocketError("curve","Connect Curve");
                        Geometry support = n.inputs.containsKey("support") ? geo(n,"support") : null;
                        for (Diagnostic d : AnnotationNodes.check(n,here,path,source,support,vec3d(n,"position",n.vector),vec3d(n,"end",n.otherVector),
                                scalar(n,"minimum",n.value),scalar(n,"condition",n.mathC),this)) result.notes.add(d);
                    }
                    default -> result.notes.gate(n.check.gate);
                }
                return result;
            }
            case CURVE_MEASURE -> { return AnnotationNodes.measure(curve(n),n.measure,intNumber(n,"index",n.value)); }
            case CURVE_SAMPLE -> { return AnnotationNodes.sample(curve(n),n.measure,scalar(n,"distance",n.value)); }
            case CURVE_TRIM -> {
                double start = scalar(n,"along",n.mathA);
                return curve(n).trim(start,Math.max(0,start)+Math.max(0,scalar(n,"distance",n.value)));
            }
            case OUTPUT -> { return geo(n,"geometry"); }
        }
        if (!draft && n.connectPanes && supportsNeighborConnections(n.op)) sources.connectNeighbors(result);
        return result;
    }
    /** Whether the {@code cells} cells in front of {@code p} along {@code normal} hold no block (air counts as free). */
    private static boolean clear(Geometry g, Vec3i p, Vec3i normal, int cells) {
        Vec3i at = p;
        for (int i = 0; i < cells; i++) {
            at = at.add(normal);
            Cell cell = g.blocks.get(at);
            if (cell != null && !BlockMask.air(cell.state())) return false;
        }
        return true;
    }
    /**
     * Takes points in the given (shuffled) order, skipping any closer than {@code spacing} to one already taken,
     * until {@code count} are taken. A grid of buckets {@code spacing} wide keeps the check to nearby points.
     */
    private List<Vec3i> spaced(List<Vec3i> points, int count, double spacing) {
        int cell = (int)Math.ceil(spacing);
        double limit = spacing * spacing;
        Map<Vec3i,List<Vec3i>> buckets = new HashMap<>();
        List<Vec3i> taken = new ArrayList<>();
        int checked = 0;
        for (Vec3i p : points) {
            if (taken.size() >= count) break;
            if ((++checked & 1023) == 0) checkCancelled();
            Vec3i key = new Vec3i(Math.floorDiv(p.x(),cell),Math.floorDiv(p.y(),cell),Math.floorDiv(p.z(),cell));
            boolean near = false;
            search:
            for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) {
                List<Vec3i> bucket = buckets.get(new Vec3i(key.x()+dx,key.y()+dy,key.z()+dz));
                if (bucket == null) continue;
                for (Vec3i q : bucket) {
                    double ddx = p.x()-q.x(), ddy = p.y()-q.y(), ddz = p.z()-q.z();
                    if (ddx*ddx + ddy*ddy + ddz*ddz < limit) { near = true; break search; }
                }
            }
            if (near) continue;
            taken.add(p);
            buckets.computeIfAbsent(key,k -> new ArrayList<>()).add(p);
        }
        return taken;
    }
    static boolean supportsNeighborConnections(Op op) {
        return op == Op.MERGE || op == Op.ARRAY || op == Op.SYMMETRY_ARRAY || op == Op.INSTANCE || op == Op.CUT
                || op == Op.CLIP || op == Op.EDIT || op == Op.CURVE_INSTANCE || op == Op.CURVE_BLOCKS;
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
    /** Replaces {@code p} without dropping any group memberships that {@link Geometry#put} clears. */
    private static void putPreservingGroups(Geometry result, Vec3i p, Cell cell) {
        List<Set<Vec3i>> in = new ArrayList<>();
        for (Set<Vec3i> g : result.groups.values()) if (g.contains(p)) in.add(g);
        result.put(p, cell);
        for (Set<Vec3i> g : in) g.add(p);
    }

    private static BlockSlot shapeSlot(String state) {
        return state.isBlank() ? BlockSlot.air() : BlockSlot.single(state);
    }
}
