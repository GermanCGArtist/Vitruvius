package dev.vitruvius.editor.workbench;

import com.google.gson.Gson;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.shape.ShapeType;
import java.util.*;

/** Saved wires address a stable source node and output, and a named input socket on the destination. */
public final class AssemblyGraph {
    public enum Type { GEOMETRY, NUMBER, VECTOR, SURFACE, POINTS, BLOCK_STATE }
    public enum Op {
        ASSEMBLY(Type.GEOMETRY), GEOMETRY_INPUT(Type.GEOMETRY), NUMBER_INPUT(Type.NUMBER),
        VECTOR_INPUT(Type.VECTOR), BLOCK_STATE_INPUT(Type.BLOCK_STATE), SURFACE_INPUT(Type.SURFACE), POINTS_INPUT(Type.POINTS),
        BLOCK_STATE(Type.BLOCK_STATE), BLOCK(Type.GEOMETRY, "block"),
        SHAPE(Type.GEOMETRY, "size", "thickness", "param1", "param2", "block", "fill", "axis"),
        SOURCE(Type.GEOMETRY), EDIT(Type.GEOMETRY, "geometry"),
        TRANSFORM(Type.GEOMETRY, "geometry", "offset", "turns", "turnsX", "turnsZ"), ARRAY(Type.GEOMETRY, "geometry", "step", "count"),
        ALIGN_TOP(Type.GEOMETRY, "asset", "support"), MERGE(Type.GEOMETRY, "upper", "lower", "mask"),
        CUT(Type.GEOMETRY, "geometry", "cutter"), CLIP(Type.GEOMETRY, "geometry", "center", "direction", "distance"),
        BOUNDS(Type.VECTOR, "geometry"),
        NUMBER(Type.NUMBER), ADD(Type.NUMBER, "a", "b"), SUBTRACT(Type.NUMBER, "a", "b"),
        MULTIPLY(Type.NUMBER, "a", "b"), DIVIDE(Type.NUMBER, "a", "b"),
        MATH(Type.NUMBER, "a", "b", "c"), VECTOR_MATH(Type.VECTOR, "vector", "other", "factor"),
        VECTOR_MEASURE(Type.NUMBER, "vector", "other"),
        VECTOR(Type.VECTOR, "x", "y", "z"), COMPONENT(Type.NUMBER, "vector", "axis"), SEPARATE_XYZ(Type.NUMBER, "vector"),
        SURFACE(Type.SURFACE, "geometry", "axis", "direction"), SCATTER(Type.POINTS, "surface", "count", "seed"),
        INSTANCE(Type.GEOMETRY, "asset", "points"), OUTPUT(Type.GEOMETRY, "geometry"),
        /** Blender/Houdini-style switch: passes on the input chosen by "index". Its type is per node (Node.switchType). */
        SWITCH(Type.GEOMETRY, "index");
        public final Type type;
        public final List<String> sockets;
        Op(Type type, String... sockets) { this.type = type; this.sockets = List.of(sockets); }
        public Type input(String socket) {
            return switch (socket) {
                case "a", "b", "c", "factor", "x", "y", "z", "seed", "count", "turns", "turnsX", "turnsZ", "index",
                        "thickness", "param1", "param2", "axis", "direction", "distance" -> Type.NUMBER;
                case "offset", "step", "vector", "other", "third", "size", "center" -> Type.VECTOR;
                case "surface" -> Type.SURFACE;
                case "points" -> Type.POINTS;
                case "block", "fill" -> Type.BLOCK_STATE;
                default -> Type.GEOMETRY;
            };
        }
    }
    public record Stroke(Vec3i position, String block) {}
    public enum AlignmentSide {
        TOP("Top (+Y)",1,true), BOTTOM("Bottom (-Y)",1,false),
        EAST("East (+X)",0,true), WEST("West (-X)",0,false),
        SOUTH("South (+Z)",2,true), NORTH("North (-Z)",2,false);

        final String label;
        final int axis;
        final boolean positive;

        AlignmentSide(String label, int axis, boolean positive) {
            this.label = label;
            this.axis = axis;
            this.positive = positive;
        }
    }

    public enum ClipMode {
        AXES("Axes"), PLANE("Plane");
        public final String label;
        ClipMode(String label) { this.label = label; }
    }

    public enum ClipSide {
        OFF("Off"), KEEP_POSITIVE("Keep +"), KEEP_NEGATIVE("Keep -");
        public final String label;
        ClipSide(String label) { this.label = label; }
    }

    /** Houdini-style network box for organizing regions of nodes on the canvas. */
    public static final class NetworkBox implements Cloneable {
        public String id = UUID.randomUUID().toString();
        public String title = "Group";
        public float x, y, width = 320, height = 220;
        public int color = 0x3B4A66;

        public NetworkBox() {}
        public NetworkBox(String title, float x, float y, float width, float height) {
            this.title = title;
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
        }

        NetworkBox copy() {
            try {
                return (NetworkBox) super.clone();
            } catch (CloneNotSupportedException impossible) {
                throw new AssertionError(impossible);
            }
        }
    }

    public static final class Node implements Cloneable {
        public String id = UUID.randomUUID().toString();
        public Op op;
        public String name, block = "minecraft:oak_planks", path = "", measure = "size";
        public double value = 1;
        public int axis = 1, turns, turnsX, turnsZ, count = 3, seed;
        public AlignmentSide alignmentSide = AlignmentSide.TOP;
        public ClipMode clipMode = ClipMode.AXES;
        public boolean clipRelativeToBounds = true, clipKeepPositive = true;
        public ClipSide clipX = ClipSide.OFF, clipY = ClipSide.KEEP_NEGATIVE, clipZ = ClipSide.OFF;
        public ShapeType shape;
        public String fill;
        public int thickness, param1, param2;
        public float canvasX, canvasY;
        /** Drawn as its title bar only (H in the node editor). */
        public boolean collapsed;
        public boolean connectPanes, completeBeds, singleDoorHalf, invertMask;
        public Vec3d vector = Vec3d.ZERO;
        public Vec3d otherVector = Vec3d.ZERO;
        public Vec3d thirdVector = Vec3d.ZERO;
        public double mathA, mathC = 1;
        public boolean mathClamp;
        public NodeMath.Scalar math = NodeMath.Scalar.ADD;
        public NodeMath.Vector vectorMath = NodeMath.Vector.ADD;
        public NodeMath.Measure vectorMeasure = NodeMath.Measure.DOT_PRODUCT;
        /** Switch nodes only: what the switch passes through, and how many inputs it offers. */
        public Type switchType = Type.GEOMETRY;
        public int switchInputs = 2;
        /** Houdini-style parameter expressions, keyed by parameter ("count", "size.y"); see {@link NodeParams}. */
        public Map<String,String> expressions = new LinkedHashMap<>();
        public Map<String,String> inputs = new LinkedHashMap<>();
        public List<Stroke> edits = new ArrayList<>();
        public AssemblyGraph assembly;
        public boolean parameter() { return op.name().endsWith("_INPUT"); }
        /** The type of this node's output: the op's, except for a switch, whose type is chosen per node. */
        public Type type() { return op == Op.SWITCH && switchType != null ? switchType : op.type; }
        public List<String> sockets() {
            if (assembly != null) return assembly.nodes.stream().filter(Node::parameter).map(n->n.id).toList();
            return switch (op) {
                case SWITCH -> {
                    List<String> sockets = new ArrayList<>();
                    for (int i = 0; i < Math.clamp(switchInputs, 1, MAX_SWITCH_INPUTS); i++) sockets.add(switchInput(i));
                    sockets.add("index");
                    yield sockets;
                }
                case MATH -> op.sockets.subList(0,math.arity);
                case VECTOR_MATH -> vectorMath.sockets;
                case VECTOR_MEASURE -> vectorMeasure == NodeMath.Measure.LENGTH ? List.of("vector") : op.sockets;
                case CLIP -> (clipMode == null ? ClipMode.AXES : clipMode) == ClipMode.PLANE
                        ? op.sockets : List.of("geometry", "center");
                default -> op.sockets;
            };
        }
        public Type inputType(String key) {
            if (assembly != null) return assembly.find(key).type();
            if (op == Op.SWITCH && !key.equals("index")) return type();
            if (op == Op.CLIP && key.equals("direction")) return Type.VECTOR;
            return op.input(key);
        }
        public String socketLabel(String key) {
            if (assembly != null) return assembly.find(key).name;
            if (op == Op.BLOCK && key.equals("block")) return "Block state";
            if (op == Op.SWITCH) return key.equals("index") ? "Index" : key.substring("input".length());
            if (op == Op.MATH) return math.socketLabel(key);
            if (op == Op.VECTOR_MATH) return vectorMath.socketLabel(key);
            if (op == Op.VECTOR_MEASURE)
                return switch (key) { case "vector" -> "A"; case "other" -> "B"; default -> "Scale"; };
            if (op == Op.CLIP)
                return switch (key) { case "center" -> "Center"; case "direction" -> "Direction"; case "distance" -> "Distance"; default -> key; };
            if (op == Op.SHAPE && shape != null) {
                if (key.equals("block")) return "Outline block";
                if (key.equals("fill")) return "Fill block";
                if (key.equals("param1") && shape.param1Label != null) return shape.param1Label;
                if (key.equals("param2") && shape.param2Label != null) return shape.param2Label;
            }
            return key;
        }
        public Node(Op op, String name) {
            this.op = op;
            this.name = name;
            completeBeds = op == Op.BLOCK;
            if (op == Op.MATH || op == Op.SWITCH) value = 0;
            if (op == Op.CLIP) {
                vector = Vec3d.ZERO;
                otherVector = Vec3d.UP;
                value = 0;
            }
            if (op == Op.SHAPE) {
                shape = ShapeType.BOX;
                vector = new Vec3d(9, 9, 9);
                fill = block;
                thickness = 1;
                param1 = 3;
                param2 = 1;
            }
        }
        private Node() {}
        Node copy() {
            try {
                Node copy = (Node)super.clone();
                copy.inputs = new LinkedHashMap<>(inputs);
                copy.expressions = expressions == null ? new LinkedHashMap<>() : new LinkedHashMap<>(expressions);
                copy.edits = new ArrayList<>(edits);
                copy.assembly = assembly == null ? null : assembly.copy();
                return copy;
            } catch (CloneNotSupportedException impossible) {
                throw new AssertionError(impossible);
            }
        }
        /** A shallow copy for evaluation: expression results are written into it, the document stays untouched. */
        Node resolvedCopy() {
            try {
                return (Node)super.clone();
            } catch (CloneNotSupportedException impossible) {
                throw new AssertionError(impossible);
            }
        }
        public Node wire(String socket, Node from) { return wire(socket,from,0); }
        public Node wire(String socket, Node from, int output) {
            inputs.put(socket,outputWire(from.id,output));
            return this;
        }
    }

    // The first output keeps the old plain node ID. Additional outputs use an index on that same wire.
    static String sourceId(String wire) {
        int separator = wire.indexOf('#');
        return separator < 0 ? wire : wire.substring(0,separator);
    }

    static int sourceIndex(String wire) {
        int separator = wire.indexOf('#');
        return separator < 0 ? 0 : Integer.parseInt(wire.substring(separator+1));
    }

    public static final int MAX_SWITCH_INPUTS = 16;
    public static String switchInput(int index) { return "input" + index; }
    static String outputWire(String id, int index) { return index == 0 ? id : id + "#" + index; }
    static int outputCount(Node n) { return n.op == Op.OUTPUT ? 0 : n.op == Op.SEPARATE_XYZ ? 3 : 1; }
    static String outputLabel(Node n, String wire) {
        return n.op == Op.SEPARATE_XYZ ? n.name + " · " + "XYZ".charAt(sourceIndex(wire)) : n.name;
    }
    public int version = 1;
    /** "vertical" once the nodes are laid out top to bottom; null in older graphs, which flowed left to right (Gson keeps it null). */
    public String layout;
    public List<Node> nodes = new ArrayList<>();
    public List<NetworkBox> boxes = new ArrayList<>();
    public String output;
    public Node add(Op op, String name) {
        Node node = new Node(op, name);
        if (op==Op.ASSEMBLY) {
            node.assembly=new AssemblyGraph();
            Node input=node.assembly.add(Op.GEOMETRY_INPUT,"Geometry");
            node.assembly.output=node.assembly.add(Op.OUTPUT,"Assembly Output").wire("geometry",input).id;
        }
        node.canvasX = (nodes.size() % 4) * GraphEdits.COLUMN;
        node.canvasY = (nodes.size() / 4) * GraphEdits.ROW;
        nodes.add(node);
        return node;
    }
    public Node find(String id) {
        if (id == null) throw new IllegalArgumentException("Missing node ID");
        String source = sourceId(id);
        return nodes.stream().filter(n -> n.id.equals(source)).findFirst().orElseThrow(() -> new IllegalArgumentException("Missing node " + id));
    }
    public static final Gson JSON = new Gson();
    public AssemblyGraph copy() {
        AssemblyGraph copy = new AssemblyGraph();
        copy.version = version;
        copy.layout = layout;
        copy.output = output;
        copy.nodes = new ArrayList<>(nodes.size());
        for (Node node : nodes) copy.nodes.add(node.copy());
        copy.boxes = new ArrayList<>(boxes == null ? 0 : boxes.size());
        if (boxes != null) for (NetworkBox box : boxes) copy.boxes.add(box.copy());
        return copy;
    }
    /** Retarget relative paths when a graph or group is copied to another directory. */
    public void rebaseSources(java.nio.file.Path from, java.nio.file.Path to) {
        if (from.equals(to)) return;
        for (Node node : nodes) {
            if (node.op == Op.SOURCE && !node.path.isBlank())
                node.path = dev.vitruvius.editor.mc.LinkPaths.relativeLink(to, from.resolve(node.path));
            if (node.assembly != null) node.assembly.rebaseSources(from, to);
        }
    }
    public void validate() {
        if (version != 1 || nodes == null || nodes.size() > 1024) throw new IllegalArgumentException("Unsupported graph version or size");
        if (boxes == null) boxes = new ArrayList<>();
        for (NetworkBox b : boxes) {
            if (b == null || b.id == null || b.title == null || !Float.isFinite(b.x) || !Float.isFinite(b.y)
                    || !Float.isFinite(b.width) || !Float.isFinite(b.height)) {
                throw new IllegalArgumentException("Invalid network box");
            }
        }
        Set<String> ids = new HashSet<>();
        for (Node n : nodes) {
            if (n == null || n.op == null || n.id == null || n.id.contains("#") || n.inputs==null || n.edits==null || n.vector==null ||
                n.name==null || n.block==null || n.path==null || !ids.add(n.id)) throw new IllegalArgumentException("Invalid graph node");
            if (n.thirdVector == null) n.thirdVector = Vec3d.ZERO;
            if (n.expressions == null) n.expressions = new LinkedHashMap<>();
            if (n.switchType == null) n.switchType = Type.GEOMETRY;
            if (n.op == Op.SWITCH && (n.switchInputs < 1 || n.switchInputs > MAX_SWITCH_INPUTS))
                throw new IllegalArgumentException("Invalid switch at " + n.name);
            for (var e : n.expressions.entrySet())
                if (e.getKey() == null || e.getValue() == null || e.getValue().length() > 1024)
                    throw new IllegalArgumentException("Invalid expression at " + n.name);
            if (n.clipMode == null) n.clipMode = ClipMode.AXES;
            if (n.clipX == null) n.clipX = ClipSide.OFF;
            if (n.clipY == null) n.clipY = ClipSide.KEEP_NEGATIVE;
            if (n.clipZ == null) n.clipZ = ClipSide.OFF;
            if ((n.op==Op.ASSEMBLY)!=(n.assembly!=null)) throw new IllegalArgumentException("Invalid assembly at "+n.name);
            if (n.op==Op.SHAPE && (n.shape==null || n.shape==ShapeType.CUSTOM || n.fill==null))
                throw new IllegalArgumentException("Invalid procedural shape at "+n.name);
            if ((n.op==Op.MATH && n.math==null) || (n.op==Op.VECTOR_MATH && (n.vectorMath==null || n.otherVector==null))
                    || (n.op==Op.VECTOR_MEASURE && (n.vectorMeasure==null || n.otherVector==null)))
                throw new IllegalArgumentException("Invalid math settings at "+n.name);
            if (n.assembly!=null) n.assembly.validate();
        }
        for (Node n:nodes) for (var input:n.inputs.entrySet()) {
            String wire = input.getValue();
            Node from = find(wire);
            int index = sourceIndex(wire);
            if (!n.sockets().contains(input.getKey()) || index < 0 || index >= Math.max(1,outputCount(from))
                    || from.type()!=n.inputType(input.getKey()))
                throw new IllegalArgumentException(n.name+": invalid wire "+input.getKey());
        }
        if (find(output).op != Op.OUTPUT) throw new IllegalArgumentException("Missing Assembly Output");
    }
    public boolean dependsOn(Node node,String id) {
        Set<String> seen=new HashSet<>();
        Deque<String> pending=new ArrayDeque<>(List.of(node.id));
        while (!pending.isEmpty()) {
            String next=sourceId(pending.pop());
            if (next.equals(id)) return true;
            if (seen.add(next)) pending.addAll(find(next).inputs.values());
        }
        return false;
    }
    public static AssemblyGraph shelf() {
        AssemblyGraph g = new AssemblyGraph();
        Node payload = g.add(Op.BLOCK,"Payload"); payload.block = "minecraft:barrel";
        Node row=g.add(Op.ASSEMBLY,"Shelf Row");
        AssemblyGraph subnet=row.assembly;
        Node asset=subnet.nodes.getFirst(); asset.name="Payload";
        row.wire(asset.id,payload);
        Node plank = subnet.add(Op.BLOCK,"Shelf block");
        Node shelf = subnet.add(Op.ARRAY,"Shelf").wire("geometry",plank);
        shelf.vector = new Vec3d(1,0,0); shelf.count = 5;
        Node align = subnet.add(Op.ALIGN_TOP,"Place on shelf").wire("support",shelf).wire("asset",asset);
        Node merged = subnet.add(Op.MERGE,"Shelf and payload").wire("upper",align).wire("lower",shelf);
        subnet.find(subnet.output).wire("geometry",merged);
        Node bounds = g.add(Op.BOUNDS,"Row dimensions").wire("geometry",row);
        Node height = g.add(Op.COMPONENT,"Row height").wire("vector",bounds);
        Node gap = g.add(Op.NUMBER,"Clear gap");
        Node pitch = g.add(Op.ADD,"Height + gap").wire("a",height).wire("b",gap);
        Node step = g.add(Op.VECTOR,"Vertical step").wire("y",pitch);
        Node rows = g.add(Op.ARRAY,"Rows").wire("geometry",row).wire("step",step);
        Node edit = g.add(Op.EDIT,"Paint").wire("geometry",rows);
        g.output = g.add(Op.OUTPUT,"Assembly Output").wire("geometry",edit).id;
        GraphEdits.arrangeAll(g);
        return g;
    }
}
