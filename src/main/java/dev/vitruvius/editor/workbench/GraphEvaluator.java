package dev.vitruvius.editor.workbench;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.shape.Axis;
import dev.vitruvius.shape.BlockSlot;
import dev.vitruvius.shape.ShapeGenerator;
import dev.vitruvius.shape.ShapeSpec;
import java.util.*;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;

/** Memoized, demand-driven evaluation. Cut cells survive composition as explicit erasures. */
public final class GraphEvaluator {
    public record Cell(String state, Object blockEntity) {}
    public record Region(JsonObject metadata, Box box) {}
    public static final Vec3i ONE = new Vec3i(1,1,1);
    public static final int LIMIT = 1_000_000;
    public static final class Geometry {
        public final Map<Vec3i,Cell> blocks = new LinkedHashMap<>();
        public final Set<Vec3i> cuts = new LinkedHashSet<>();
        public final Map<Vec3i,String> winners = new HashMap<>();
        public final List<Region> regions = new ArrayList<>();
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
    }
    private final AssemblyGraph graph;
    private final Sources sources;
    private final Map<String,Object> memo = new HashMap<>();
    private final Set<String> visiting = new HashSet<>();
    private int work;
    private java.util.function.Function<Node,Object> parameter;
    /** The evaluator of the graph that holds this one's assembly node, and that node; null at the top. */
    private GraphEvaluator parent;
    private Node owner;
    private final Map<String,GraphEvaluator> children = new HashMap<>();
    private final Map<String,Object> params = new HashMap<>();
    private final Set<String> resolving = new HashSet<>();
    /** The evaluator of an assembly node's subnet. One per node, so references into it share its results. */
    public GraphEvaluator child(Node node) {
        GraphEvaluator cached = children.get(node.id);
        if (cached != null) return cached;
        var child=new GraphEvaluator(node.assembly,sources);
        child.parameter=port->input(node,port.id,defaultParameter(port));
        child.parent=this;
        child.owner=node;
        children.put(node.id,child);
        return child;
    }
    private GraphEvaluator top() { return parent == null ? this : parent.top(); }
    private List<Node> chain() {
        List<Node> chain = new ArrayList<>();
        for (GraphEvaluator e = this; e.parent != null; e = e.parent) chain.addFirst(e.owner);
        return chain;
    }
    private GraphEvaluator at(List<Node> chain) {
        GraphEvaluator e = top();
        for (Node n : chain) e = e.child(n);
        return e;
    }
    private static Object defaultParameter(Node port) {
        return switch(port.type()) {
            case NUMBER -> port.value;
            case VECTOR -> port.vector;
            case BLOCK_STATE -> port.block;
            case GEOMETRY -> new Geometry();
            default -> new Locations(List.of());
        };
    }
    public GraphEvaluator(AssemblyGraph graph, Sources sources) {
        this(graph, sources, null);
    }

    public GraphEvaluator(AssemblyGraph graph, Sources sources, Map<String, JsonElement> paramOverrides) {
        graph.validate();
        this.graph = graph;
        this.sources = sources;
        if (paramOverrides != null && !paramOverrides.isEmpty()) {
            this.parameter = port -> resolveOverride(port, paramOverrides);
        }
    }

    private static Object resolveOverride(Node port, Map<String, JsonElement> overrides) {
        JsonElement el = overrides.get(port.id);
        if (el == null && port.name != null) el = overrides.get(port.name);
        if (el == null || el.isJsonNull()) return defaultParameter(port);
        try {
            return switch (port.type()) {
                case NUMBER -> el.isJsonPrimitive() ? el.getAsDouble() : defaultParameter(port);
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
        return n.op == Op.SEPARATE_XYZ ? ((Vec3d)value).get(sourceIndex(wire)) : value;
    }

    private Object evaluateNode(Node n) {
        String id = n.id;
        if (memo.containsKey(id)) return memo.get(id);
        if (!visiting.add(id)) throw new IllegalArgumentException("Cycle at " + n.name);
        try {
            Object value = compute(resolved(n));
            memo.put(id,value);
            return value;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(n.name + ": " + e.getMessage(), e);
        } finally { visiting.remove(id); }
    }
    private Object input(Node n,String key,Object fallback) {
        String id = n.inputs.get(key);
        if (id == null && fallback != null) return fallback;
        if (id == null) throw new IllegalArgumentException("Connect " + key);
        if (graph.find(id).type() != n.inputType(key)) throw new IllegalArgumentException("Wrong type for " + key);
        return evaluate(id);
    }
    // ------------------------------------------------------------------ parameter expressions

    /** {@code n} with its expression-driven parameters replaced by their values; {@code n} itself when it has none. */
    private Node resolved(Node n) {
        if (n.expressions == null || n.expressions.isEmpty()) return n;
        Node copy = n.resolvedCopy();
        for (String key : n.expressions.keySet()) {
            var k = NodeParams.Key.parse(key);
            if (n.inputs.containsKey(k.name())) continue;                     // a wire overrides the field and its expression
            var param = NodeParams.find(n,k.name()).orElseThrow(() -> new IllegalArgumentException("No parameter " + key));
            double value = expression(n,key);
            if (k.component() >= 0) param.set().accept(copy,param.vec(copy).with(k.component(),value));
            else param.set().accept(copy,value);
        }
        return copy;
    }

    /** The value of the expression on {@code holder}'s parameter {@code key}. */
    public double expression(Node holder,String key) {
        String source = holder.expressions.get(key);
        if (source == null) throw new IllegalArgumentException("No expression on " + key);
        return (Double)once(holder.id + "=" + key, holder.name + "/" + key,
                () -> Expression.parse(source).evaluate(path -> reference(holder,path)));
    }

    /** Resolves a ch() path written on {@code holder}, a node of this evaluator's graph. */
    public double reference(Node holder,String path) {
        var target = ParamPaths.resolve(top().graph,chain(),holder,path);
        var key = NodeParams.Key.parse(target.key());
        Object value = at(target.location().chain()).parameter(target.location().node(),key);
        if (value instanceof Vec3d v) {
            if (key.component() < 0) throw new IllegalArgumentException("ch(\"" + path + "\") is a vector: add .x, .y or .z");
            return v.get(key.component());
        }
        if (key.component() >= 0) throw new IllegalArgumentException("ch(\"" + path + "\") is not a vector");
        return ((Number)value).doubleValue();
    }

    /** The value a node's parameter has during evaluation: its wire if connected, else its expression or field. */
    private Object parameter(Node n,NodeParams.Key key) {
        String name = key.name();
        return once(n.id + "/" + name, n.name + "/" + name, () -> {
            if (name.equals("out") || n.op == Op.NUMBER_INPUT && name.equals("value") || n.op == Op.VECTOR_INPUT && name.equals("vector")) {
                Object out = evaluateNode(n);
                if (!(out instanceof Number) && !(out instanceof Vec3d)) throw new IllegalArgumentException(n.name + " has no numeric output");
                return out;
            }
            var param = NodeParams.find(n,name).orElseThrow(() -> new IllegalArgumentException(n.name + " has no parameter " + name));
            String wire = n.inputs.get(name);
            if (wire != null) {
                Object v = evaluate(wire);
                return v instanceof Vec3i vi ? Vec3d.of(vi) : v;
            }
            if (!param.vector()) return n.expressions.containsKey(name) ? expression(n,name) : param.scalar(n);
            Vec3d v = param.vec(n);
            for (int axis = 0; axis < 3; axis++) {
                String component = name + "." + "xyz".charAt(axis);
                if (n.expressions.containsKey(component)) v = v.with(axis,expression(n,component));
            }
            return v;
        });
    }

    private Object once(String memoKey,String label,java.util.function.Supplier<Object> compute) {
        Object known = params.get(memoKey);
        if (known != null) return known;
        if (!resolving.add(memoKey)) throw new IllegalArgumentException("Reference cycle at " + label);
        try {
            Object value = compute.get();
            params.put(memoKey,value);
            return value;
        } finally { resolving.remove(memoKey); }
    }

    /** Each expression of {@code n} with its value, or "error: ..." when it fails. For the inspector. */
    public Map<String,String> describeExpressions(Node n) {
        Map<String,String> out = new LinkedHashMap<>();
        if (n.expressions == null) return out;
        for (String key : n.expressions.keySet()) {
            try { out.put(key,Vec3d.fmt(expression(n,key))); }
            catch (RuntimeException e) { out.put(key,"error: " + e.getMessage()); }
        }
        return out;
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
        if (cells < 0 || cells > LIMIT - work) throw new IllegalArgumentException("Assembly exceeds evaluation budget");
        work += (int)cells;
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
    private record Locations(List<Vec3i> points) {}
    private Object compute(Node n) {
        Geometry result = new Geometry();
        switch (n.op) {
            case ASSEMBLY -> { return child(n).geometry(n.assembly.output); }
            case NUMBER_INPUT, VECTOR_INPUT, GEOMETRY_INPUT, SURFACE_INPUT, POINTS_INPUT, BLOCK_STATE_INPUT -> {
                return parameter == null ? defaultParameter(n) : parameter.apply(n);
            }
            case SOURCE -> { return sources.load(n.path); }
            case BLOCK_STATE -> { return n.block; }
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
                var voxels = ShapeGenerator.generate(spec, shapeSlot(outline), shapeSlot(fill), () -> false);
                var palette = voxels.palette().stream().map(state -> new Cell(state, null)).toList();
                for (int y=0;y<voxels.sizeY();y++) for (int z=0;z<voxels.sizeZ();z++) for (int x=0;x<voxels.sizeX();x++) {
                    int index = voxels.get(x, y, z);
                    if (index != 0) result.put(new Vec3i(x, y, z), palette.get(index - 1));
                }
            }
            case NUMBER -> { return n.value; }
            case ADD, SUBTRACT, MULTIPLY, DIVIDE -> {
                double a = scalar(n,"a",0), b = scalar(n,"b",n.value);
                yieldCheckFinite: {
                    double out = switch (n.op) {
                        case ADD -> a + b;
                        case SUBTRACT -> a - b;
                        case MULTIPLY -> a * b;
                        default -> {
                            if (b == 0.0) throw new IllegalArgumentException("Division by zero");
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
                    for (int y=b.min().y();y<b.maxExclusive().y();y++)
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
                Collections.shuffle(points,new Random(intNumber(n,"seed",n.seed)));
                return new Locations(points.subList(0,Math.clamp(intNumber(n,"count",n.count),0,points.size())));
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
            case SWITCH -> {
                int count = Math.clamp(n.switchInputs,1,MAX_SWITCH_INPUTS);
                int index = Math.clamp(intNumber(n,"index",n.value),0,count-1);
                String socket = switchInput(index);
                if (n.inputs.containsKey(socket)) return input(n,socket,null);
                return switch (n.type()) {
                    case GEOMETRY -> result;
                    case POINTS -> new Locations(List.of());
                    default -> throw new IllegalArgumentException("Connect input " + index);
                };
            }
        }
        if (n.connectPanes && supportsNeighborConnections(n.op)) sources.connectNeighbors(result);
        return result;
    }
    static boolean supportsNeighborConnections(Op op) {
        return op == Op.MERGE || op == Op.ARRAY || op == Op.INSTANCE || op == Op.CUT || op == Op.CLIP || op == Op.EDIT;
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
