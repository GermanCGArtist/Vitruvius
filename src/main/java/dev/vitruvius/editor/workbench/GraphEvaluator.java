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
    public GraphEvaluator child(Node node) {
        var child=new GraphEvaluator(node.assembly,sources);
        child.parameter=port->input(node,port.id,defaultParameter(port));
        return child;
    }
    private static Object defaultParameter(Node port) {
        return switch(port.op.type) {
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
            return switch (port.op.type) {
                case NUMBER -> el.isJsonPrimitive() ? el.getAsInt() : defaultParameter(port);
                case VECTOR -> {
                    if (el.isJsonArray()) {
                        JsonArray arr = el.getAsJsonArray();
                        if (arr.size() >= 3) {
                            yield new Vec3i(arr.get(0).getAsInt(), arr.get(1).getAsInt(), arr.get(2).getAsInt());
                        }
                    } else if (el.isJsonObject()) {
                        JsonObject obj = el.getAsJsonObject();
                        yield new Vec3i(
                                obj.has("x") ? obj.get("x").getAsInt() : port.vector.x(),
                                obj.has("y") ? obj.get("y").getAsInt() : port.vector.y(),
                                obj.has("z") ? obj.get("z").getAsInt() : port.vector.z());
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
        return n.op == Op.SEPARATE_XYZ ? ((Vec3i)value).get(sourceIndex(wire)) : value;
    }

    private Object evaluateNode(Node n) {
        String id = n.id;
        if (memo.containsKey(id)) return memo.get(id);
        if (!visiting.add(id)) throw new IllegalArgumentException("Cycle at " + n.name);
        try {
            Object value = compute(n);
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
        if (graph.find(id).op.type != n.inputType(key)) throw new IllegalArgumentException("Wrong type for " + key);
        return evaluate(id);
    }
    private Geometry geo(Node n,String key) { return (Geometry) input(n,key,null); }
    private int number(Node n,String key,int fallback) { return (int)input(n,key,fallback); }
    private int axis(Node n) { return Math.clamp(number(n,"axis",n.axis),0,2); }
    private void budget(long cells) {
        if (cells < 0 || cells > LIMIT - work) throw new IllegalArgumentException("Assembly exceeds evaluation budget");
        work += (int)cells;
    }
    private void overlay(Geometry dest, Geometry source, Vec3i offset) {
        overlay(dest,source,offset,GridRotation.NONE,p -> true);
    }
    private void overlay(Geometry dest, Geometry source, Vec3i offset, GridRotation rotation, Predicate<Vec3i> includes) {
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
        for (Region r : source.regions) dest.regions.add(new Region(r.metadata,r.box.transformed(move)));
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
                Vec3i size = (Vec3i) input(n, "size", n.vector);
                ShapeSpec spec = new ShapeSpec(n.shape, size.x(), size.y(), size.z(),
                        Axis.values()[axis(n)], number(n, "thickness", n.thickness),
                        number(n, "param1", n.param1), number(n, "param2", n.param2), false).clamped();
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
                int a = number(n,"a",0), b = number(n,"b",n.value);
                return switch (n.op) {
                    case ADD -> Math.addExact(a,b);
                    case SUBTRACT -> Math.subtractExact(a,b);
                    case MULTIPLY -> Math.multiplyExact(a,b);
                    default -> a / b;
                };
            }
            case MATH -> {
                var mode = n.math;
                int a = number(n,"a",n.mathA);
                int b = mode.arity > 1 ? number(n,"b",n.value) : 0;
                int c = mode.arity > 2 ? number(n,"c",n.mathC) : 0;
                return mode.apply(a,b,c);
            }
            case VECTOR_MATH -> {
                var mode = n.vectorMath;
                Vec3i a = (Vec3i)input(n,"vector",n.vector);
                Vec3i b = mode.sockets.contains("other") ? (Vec3i)input(n,"other",n.otherVector) : Vec3i.ZERO;
                int scale = mode == NodeMath.Vector.SCALE ? number(n,"factor",n.value) : 1;
                return mode.apply(a,b,scale);
            }
            case VECTOR_MEASURE -> {
                Vec3i a = (Vec3i)input(n,"vector",n.vector);
                Vec3i b = n.vectorMeasure == NodeMath.Measure.LENGTH ? Vec3i.ZERO : (Vec3i)input(n,"other",n.otherVector);
                return n.vectorMeasure.apply(a,b);
            }
            case VECTOR -> { return new Vec3i(number(n,"x",n.vector.x()),number(n,"y",n.vector.y()),number(n,"z",n.vector.z())); }
            case COMPONENT -> { return ((Vec3i)input(n,"vector",Vec3i.ZERO)).get(axis(n)); }
            case SEPARATE_XYZ -> { return input(n,"vector",n.vector); }
            case BOUNDS -> {
                Box b = geo(n,"geometry").bounds();
                return switch(n.measure) { case "min" -> b.min(); case "max" -> b.maxExclusive(); default -> b.size(); };
            }
            case TRANSFORM -> {
                var rotation = new GridRotation(number(n,"turnsX",n.turnsX),number(n,"turns",n.turns),
                        number(n,"turnsZ",n.turnsZ));
                overlay(result,geo(n,"geometry"),(Vec3i)input(n,"offset",n.vector),rotation,p -> true);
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
                int count = number(n,"count",n.count);
                if (count < 0 || count > LIMIT) throw new IllegalArgumentException("Invalid array count");
                budget(count);
                Vec3i step = (Vec3i)input(n,"step",n.vector), pos = Vec3i.ZERO;
                for (int i=0;i<count;i++,pos=pos.add(step)) overlay(result,shape,pos);
            }
            case SURFACE -> {
                Geometry g = geo(n,"geometry");
                Vec3i normal = Vec3i.ZERO.with(axis(n),number(n,"direction",n.value) < 0 ? -1 : 1);
                List<Vec3i> points = new ArrayList<>();
                for (Vec3i p : g.blocks.keySet()) if (!g.blocks.containsKey(p.add(normal))) points.add(p.add(normal));
                points.sort(Comparator.comparingInt(Vec3i::y).thenComparingInt(Vec3i::z).thenComparingInt(Vec3i::x));
                return new Locations(points);
            }
            case SCATTER -> {
                List<Vec3i> points = new ArrayList<>(((Locations)input(n,"surface",null)).points);
                Collections.shuffle(points,new Random(number(n,"seed",n.seed)));
                return new Locations(points.subList(0,Math.clamp(number(n,"count",n.count),0,points.size())));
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
        return op == Op.MERGE || op == Op.ARRAY || op == Op.INSTANCE || op == Op.CUT || op == Op.EDIT;
    }
    private static BlockSlot shapeSlot(String state) {
        return state.isBlank() ? BlockSlot.air() : BlockSlot.single(state);
    }
}
