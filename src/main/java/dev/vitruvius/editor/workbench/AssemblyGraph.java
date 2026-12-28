package dev.vitruvius.editor.workbench;

import com.google.gson.Gson;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.shape.ShapeType;
import java.util.*;

/** Saved wires address a stable source node and output, and a named input socket on the destination. */
public final class AssemblyGraph {
    public enum Type { GEOMETRY, NUMBER, VECTOR, SURFACE, POINTS, BLOCK_STATE, CURVE, FIELD }
    public enum Op {
        ASSEMBLY(Type.GEOMETRY), GEOMETRY_INPUT(Type.GEOMETRY), NUMBER_INPUT(Type.NUMBER),
        VECTOR_INPUT(Type.VECTOR), BLOCK_STATE_INPUT(Type.BLOCK_STATE), SURFACE_INPUT(Type.SURFACE), POINTS_INPUT(Type.POINTS),
        CURVE_INPUT(Type.CURVE),
        BLOCK_STATE(Type.BLOCK_STATE), BLOCK(Type.GEOMETRY, "block"),
        SHAPE(Type.GEOMETRY, "size", "thickness", "param1", "param2", "block", "fill", "axis"),
        SOURCE(Type.GEOMETRY), EDIT(Type.GEOMETRY, "geometry"),
        TRANSFORM(Type.GEOMETRY, "geometry", "offset", "turns", "turnsX", "turnsZ", "pivot"), ARRAY(Type.GEOMETRY, "geometry", "step", "count"),
        ALIGN_TOP(Type.GEOMETRY, "asset", "support"), MERGE(Type.GEOMETRY, "upper", "lower", "mask"),
        CUT(Type.GEOMETRY, "geometry", "cutter"), CLIP(Type.GEOMETRY, "geometry", "center", "direction", "distance"),
        BOUNDS(Type.VECTOR, "geometry"),
        NUMBER(Type.NUMBER), ADD(Type.NUMBER, "a", "b"), SUBTRACT(Type.NUMBER, "a", "b"),
        MULTIPLY(Type.NUMBER, "a", "b"), DIVIDE(Type.NUMBER, "a", "b"),
        MATH(Type.NUMBER, "a", "b", "c"), VECTOR_MATH(Type.VECTOR, "vector", "other", "factor"),
        VECTOR_MEASURE(Type.NUMBER, "vector", "other"),
        VECTOR(Type.VECTOR, "x", "y", "z"), COMPONENT(Type.NUMBER, "vector", "axis"), SEPARATE_XYZ(Type.NUMBER, "vector"),
        SURFACE(Type.SURFACE, "geometry", "axis", "direction"), SCATTER(Type.POINTS, "surface", "count", "seed", "spacing", "density"),
        /** Exposed faces of the blocks that match a block pattern, on the chosen sides, with free cells in front. */
        MASK(Type.SURFACE, "geometry", "clearance"),
        INSTANCE(Type.GEOMETRY, "asset", "points"),
        /** Houdini's Switch / Blender's Switch: passes one of its inputs through; the output type is chosen per node. */
        SWITCH(Type.GEOMETRY, "index"),
        CURVE(Type.CURVE), CURVE_LINE(Type.CURVE, "start", "end"), CURVE_CIRCLE(Type.CURVE, "center", "radius"),
        CURVE_POINTS(Type.POINTS, "curve", "spacing"), CURVE_INSTANCE(Type.GEOMETRY, "asset", "curve", "spacing", "along"),
        CURVE_BLOCKS(Type.GEOMETRY, "curve", "block"),
        OUTPUT(Type.GEOMETRY, "geometry"),
        /** Runs its body subgraph once per iteration; sockets are "count" plus the body's inputs (minus the index). */
        REPEAT(Type.GEOMETRY, "count"),
        /** A deterministic random number between min and max, picked by seed. */
        RANDOM(Type.NUMBER, "min", "max", "seed"),
        /** Houdini's Null: passes its input through unchanged; a fixed, named point to reference or merge from. */
        NULL(Type.GEOMETRY, "input"),
        /** Houdini's Mirror: reflects geometry across a plane on one axis, keeping the original by default. */
        ASSIGN_ROLE(Type.GEOMETRY, "geometry"),
        MIRROR(Type.GEOMETRY, "geometry", "pivot"),
        /** Houdini's Group: names a selection of blocks (by block, box, mask geometry and a random share). */
        GROUP(Type.GEOMETRY, "geometry", "mask", "percent", "seed"),
        /** Houdini's Blast: deletes a group's blocks, or keeps only them. */
        BLAST(Type.GEOMETRY, "geometry"),
        /** Replaces blocks, optionally only some of them at random: weathering, variation. */
        REPLACE(Type.GEOMETRY, "geometry", "block", "percent", "seed"),
        /** Hollows a solid down to a shell, or fills the inside of a closed shell. */
        SHELL(Type.GEOMETRY, "geometry", "block", "thickness"),
        /** Houdini's Object Merge: brings in the output of another node by path, without a wire. */
        OBJECT_MERGE(Type.GEOMETRY),
        /** Houdini's dot: a small reroute point for wires that passes its input through. */
        DOT(Type.GEOMETRY, "input"),
        /** Seeded coherent noise (Perlin, simplex, value, Voronoi, white) as a field of 0..1 per block. */
        NOISE(Type.FIELD, "scale", "offset", "seed", "octaves", "roughness"),
        /** Combines two fields per block; an unwired B is a constant. */
        FIELD_MATH(Type.FIELD, "field", "field2", "factor"),
        /** Maps Low..High of a field onto 0..1: contrast, threshold to a mask, or a band. */
        FIELD_REMAP(Type.FIELD, "field", "low", "high"),
        /** A field's value at one position, as a number. */
        SAMPLE_FIELD(Type.NUMBER, "field", "vector"),
        /** Keeps the points where a field reaches a threshold, or each with the field's value as its chance. */
        FILTER_POINTS(Type.POINTS, "points", "field", "threshold", "seed"),
        /** Automatic texturing: replaces each block by the palette entry its field value falls in. */
        PAINT_BY_FIELD(Type.GEOMETRY, "geometry", "field"),
        FIELD_INPUT(Type.FIELD),
        /** Houdini's Python SOP: a script (Python subset, see {@link PythonNode}) that edits a copy of its first input. */
        PYTHON(Type.GEOMETRY, "geometry", "geometry2", "curve1", "seed", "a", "b", "c"),
        /** Draws a line, arrow, label... over the model ({@link Guide}); the geometry passes through. */
        GUIDE(Type.GEOMETRY, "geometry", "curve", "position", "end", "radius", "show"),
        /** Puts a handle in the viewport that edits a parameter ({@link Handle}); the geometry passes through. */
        HANDLE(Type.GEOMETRY, "geometry", "curve", "position", "heading", "radius", "show"),
        /** The first input's blocks with the handles, guides and findings of all inputs. */
        HANDLE_OUTPUT(Type.GEOMETRY, "geometry", "in1", "in2", "in3", "in4"),
        /** Checks a curve or geometry and reports what is wrong ({@link Diagnostic}); the geometry passes through. */
        VALIDATE(Type.GEOMETRY, "geometry", "curve", "support", "position", "end", "minimum", "condition"),
        /** Decides which findings stop placement, baking and export. The preview stays visible. */
        VALIDATION_GATE(Type.GEOMETRY, "geometry"),
        CURVE_MEASURE(Type.NUMBER, "curve", "index"),
        CURVE_SAMPLE(Type.VECTOR, "curve", "distance"),
        CURVE_TRIM(Type.CURVE, "curve", "along", "distance"),
        SET_PROPERTY(Type.GEOMETRY, "geometry", "block"),
        STAIR_FLIGHT(Type.GEOMETRY, "steps", "width", "block", "fill"),
        /** Places rotated or mirrored copies around a pivot in block-index space. */
        SYMMETRY_ARRAY(Type.GEOMETRY, "geometry", "pivot");
        public final Type type;
        public final List<String> sockets;
        Op(Type type, String... sockets) { this.type = type; this.sockets = List.of(sockets); }
        public Type input(String socket) {
            return switch (socket) {
                case "a", "b", "c", "factor", "x", "y", "z", "seed", "count", "turns", "turnsX", "turnsZ", "min", "max",
                        "thickness", "param1", "param2", "axis", "direction", "distance", "index", "spacing",
                        "radius", "along", "percent", "clearance", "scale", "octaves", "roughness", "low", "high", "threshold", "show", "minimum", "condition",
                        "steps", "width" -> Type.NUMBER;
                case "field", "field2", "density" -> Type.FIELD;
                case "offset", "step", "vector", "other", "third", "size", "center", "start", "end", "position", "heading", "pivot" -> Type.VECTOR;
                case "curve", "curve1" -> Type.CURVE;
                case "surface" -> Type.SURFACE;
                case "points" -> Type.POINTS;
                case "block", "fill" -> Type.BLOCK_STATE;
                default -> Type.GEOMETRY;
            };
        }
    }
    public record Stroke(Vec3i position, String block) {}
    /** One entry of a Paint by field palette: blocks whose value is at least {@code at} get {@code block}; blank keeps the block. */
    public record PaintStop(double at, String block) {}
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

    public enum SymmetryMode {
        ROTATE_4("4-way rotate"),
        ROTATE_2("2-way rotate (180°)"),
        MIRROR_X("Mirror X"),
        MIRROR_Z("Mirror Z"),
        MIRROR_XZ("Mirror X + Z");
        public final String label;
        SymmetryMode(String label) { this.label = label; }
    }

    /** Houdini-style network box for organizing regions of nodes on the canvas. */
    public static final class NetworkBox implements Cloneable {
        public String id = UUID.randomUUID().toString();
        public String title = "Group";
        public float x, y, width = 320, height = 220;
        public int color = 0x3B4A66;
        /** A sticky note (Houdini's Shift P) when not null: its text, drawn in the box; a note owns no nodes. */
        public String note;
        /** IDs of the nodes this box owns and carries when it moves; null in files saved before membership existed. */
        public List<String> members;

        public NetworkBox() {}
        public NetworkBox(String title, float x, float y, float width, float height) {
            this.title = title;
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
            this.members = new ArrayList<>();
        }

        NetworkBox copy() {
            try {
                NetworkBox copy = (NetworkBox) super.clone();
                copy.members = members == null ? null : new ArrayList<>(members);
                return copy;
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
        /** Custom pill color (0xRRGGBB) chosen in the node editor; null keeps the color of the node's category. */
        public Integer color;
        /** Drawn as its title bar only (H in the node editor). */
        public boolean collapsed;
        public boolean connectPanes, completeBeds, completeChests, singleDoorHalf, invertMask;
        /** Set Property: comma-separated {@code k=v} assignments (e.g. {@code half=top,waterlogged=false}). */
        public String properties = "";
        /** Stair Flight: step count, lateral width, bottom/top landing lengths, solid soffit toggle and climb direction. */
        public int stairSteps = 8, stairWidth = 3, stairLandingStart = 0, stairLandingEnd = 0;
        public boolean stairSolid = true;
        public String stairFacing = "east";
        /** Block nodes on signs: front-face text (newline-separated, max 4 lines), dye color name, and glowing flag. */
        public String signText;
        public String signColor = "black";
        public boolean signGlow;
        public Vec3d vector = Vec3d.ZERO;
        public Vec3d otherVector = Vec3d.ZERO;
        public Vec3d thirdVector = Vec3d.ZERO;
        public double mathA, mathC = 1;
        public boolean mathClamp;
        public NodeMath.Scalar math = NodeMath.Scalar.ADD;
        public NodeMath.Vector vectorMath = NodeMath.Vector.ADD;
        public NodeMath.Measure vectorMeasure = NodeMath.Measure.DOT_PRODUCT;
        public Map<String,String> inputs = new LinkedHashMap<>();
        /**
         * Houdini-style relative channel references: parameter key to a path such as {@code ../<node>/count}.
         * A reference stands in for a wire: it is used when the parameter has no wire.
         */
        public Map<String,String> refs = new LinkedHashMap<>();
        /** Value and number-input nodes: Houdini's Integer parameter type (whole values) instead of Float. */
        public boolean integer;
        /** Switch and Null: the type it passes through. Switch: how many inputs it has. */
        public Type switchType = Type.GEOMETRY;
        public int switchInputs = 2;
        /** Merge: 0 uses legacy upper/lower/mask sockets; 2..32 uses variadic in0..in(k-1) plus mask. */
        public int mergeInputs = 0;
        /** Curve: point IDs, tangents, routing and snapping; Curve handle: the rules for the curve it exposes. Null elsewhere. */
        public SplineSpec spline;
        /** Handle, Guide and the validation nodes: their settings. Null elsewhere. */
        public Handle.Spec handle;
        public Guide.Spec guide;
        public Annotations.CheckSpec check;
        /** HDA input UI metadata (min, max, step, folder, tooltip, unit, readOnly). Null outside input nodes. */
        public ParamUiSpec paramUi;
        /** Curve: control points, Catmull-Rom smoothing and closing; Instance on curve: turn copies along the curve. */
        public List<Vec3d> curvePoints = new ArrayList<>();
        public boolean curveSmooth, curveClosed, curveAlign = true;
        public List<Stroke> edits = new ArrayList<>();
        public AssemblyGraph assembly;
        /** Repeat: the body's number input that receives the iteration index (0, 1, 2...). */
        public String loopIndex;
        /** Repeat: feed each iteration's result into the body's first geometry input instead of merging all results. */
        public boolean feedback;
        /** Random: round to whole numbers, min and max included. */
        public boolean randomInteger;
        /** Houdini's bypass flag (Blender's mute): the node passes its first input of its own type through unchanged. */
        public boolean bypassed;
        /** Group, Blast, Replace, Shell: the group a node makes or works on; blank means every block. */
        public dev.vitruvius.heavymatica.core.RegionRole role = dev.vitruvius.heavymatica.core.RegionRole.DIG;
        public String group = "";
        /** Group and Replace: only blocks of this id (properties ignored); blank matches every block. */
        public String match = "";
        /** Group: also select by the box from vector (min corner) to otherVector (max corner), both included. */
        public boolean useBox;
        /** Mirror: keep the original next to the copy. */
        public boolean keep = true;
        /** Blast: keep only the group and delete the rest. */
        public boolean keepOnly;
        /** Replace: carry the old block's properties (facing, half...) over to the new block where it has them. */
        public boolean keepProperties = true;
        /** Mirror: put the plane on the geometry's far face (value is the plane otherwise); share the middle row. */
        public boolean atEdge = true, shareMiddle;
        /** Transform, Mirror and Symmetry Array: block-index pivot; pivotCenter computes bounding-box center automatically. */
        public Vec3d pivot = Vec3d.ZERO;
        public boolean usePivot, pivotCenter;
        public SymmetryMode symmetryMode = SymmetryMode.ROTATE_4;
        /** Houdini's lock: the node keeps its last result and stops recomputing while this is on (for this session). */
        public boolean frozen;
        /** Houdini's template flag: the node's geometry shows as a ghost in the preview next to the displayed node. */
        public boolean template;
        /** Instance: turn each copy a random number of quarter turns about Y (by seed and position). */
        public boolean randomTurns;
        /** Repeat: run the body once for each connected piece of its first geometry input (Houdini's For-Each Connected Piece). */
        public boolean eachPiece;
        /** Assembly: named sets of values for its inputs (Houdini's parameter presets): preset name to port ID to value. */
        public Map<String,Map<String,String>> presets = new LinkedHashMap<>();
        /** Shell: fill the inside of a closed shell instead of hollowing; fill layer by layer (Y) for open tops. */
        public boolean fillInside, perLayer;
        /** Python: the script. */
        public String code;
        /** Python: saved values for script-declared {@code # @param} controls, keyed by param name. */
        public Map<String, String> pyParams = new LinkedHashMap<>();
        /** Whether this node can be bypassed: everything but the output and the assembly's input ports. */
        public boolean bypassable() { return op != Op.OUTPUT && !parameter(); }
        /** Switch, Null and Dot pass a value of a type chosen per node. */
        public boolean passThrough() { return op == Op.SWITCH || op == Op.NULL || op == Op.DOT; }
        /** Mask: which blocks count (see {@link BlockMask}), blank for all; and the faces it looks at, one bit per {@link BlockMask.Face}. */
        public String pattern;
        public int faces;
        /** Noise: kind, feature size in blocks, fractal octaves and how much each octave keeps, flat (2D) and ridged. */
        public Noise.Kind noise = Noise.Kind.PERLIN;
        public double noiseScale = 16, roughness = 0.5;
        public int octaves = 3;
        public boolean noiseFlat, noiseRidged;
        /** Field math and Remap modes; Filter points: keep each point with the field as its chance instead of a threshold. */
        public Field.Combine fieldCombine = Field.Combine.MULTIPLY;
        public Field.Remap fieldRemap = Field.Remap.LINEAR;
        public boolean fieldInvert, fieldChance;
        /** Paint by field: the palette, lowest value first. */
        public List<PaintStop> paint = new ArrayList<>();
        /**
         * Field nodes: the square the thumbnail and the viewport show, in blocks: corner (previewX, previewZ) at height
         * previewY, previewSize blocks a side; previewRelief lifts each block by its value times this many blocks.
         */
        public int previewX, previewY, previewZ, previewSize = 64;
        public double previewRelief;
        public boolean parameter() { return op.name().endsWith("_INPUT"); }
        /** Whether {@code key} names an input port inside this node's body rather than a fixed socket. */
        public boolean bodySocket(String key) {
            return assembly != null && !(op == Op.REPEAT && key.equals("count"));
        }
        /** What this node outputs: its operator's type, or the chosen type of a Switch or Null. */
        public Type type() { return passThrough() && switchType != null ? switchType : op.type; }
        public List<String> sockets() {
            if (op == Op.REPEAT && assembly != null) {
                List<String> sockets = new ArrayList<>(List.of("count"));
                for (Node port : assembly.nodes) if (port.parameter() && !port.id.equals(loopIndex)) sockets.add(port.id);
                return sockets;
            }
            if (assembly != null) return assembly.nodes.stream().filter(Node::parameter).map(n->n.id).toList();
            return switch (op) {
                case SWITCH -> {
                    List<String> keys = new ArrayList<>(List.of("index"));
                    for (int i = 0; i < Math.clamp(switchInputs, 1, MAX_SWITCH_INPUTS); i++) keys.add("in" + i);
                    yield keys;
                }
                case MERGE -> MergeInputs.sockets(this);
                case MATH -> op.sockets.subList(0,math.arity);
                case VECTOR_MATH -> vectorMath.sockets;
                case VECTOR_MEASURE -> vectorMeasure == NodeMath.Measure.LENGTH ? List.of("vector") : op.sockets;
                case FIELD_MATH -> fieldCombine == Field.Combine.MIX ? op.sockets : List.of("field", "field2");
                case CLIP -> (clipMode == null ? ClipMode.AXES : clipMode) == ClipMode.PLANE
                        ? op.sockets : List.of("geometry", "center");
                case PYTHON -> {
                    List<PythonNode.Param> params = PythonNode.parseParams(code);
                    if (params.isEmpty()) yield op.sockets;
                    List<String> keys = new ArrayList<>(List.of("geometry", "geometry2", "curve1", "seed"));
                    if (params.stream().anyMatch(p -> p.name().equals("curve1"))) keys.remove("curve1");   // a script older than the socket
                    for (PythonNode.Param p : params) keys.add(p.name());
                    yield keys;
                }
                default -> op.sockets;
            };
        }
        public Type inputType(String key) {
            if (bodySocket(key)) return assembly.find(key).type();
            if (op == Op.CLIP && key.equals("direction")) return Type.VECTOR;
            if (op == Op.SWITCH && !key.equals("index")) return type();
            if (op == Op.NULL || op == Op.DOT) return type();
            if (op == Op.PYTHON) {
                if (key.equals("geometry") || key.equals("geometry2")) return Type.GEOMETRY;
                if (key.equals("seed") || key.equals("a") || key.equals("b") || key.equals("c")) return Type.NUMBER;
                for (PythonNode.Param p : PythonNode.parseParams(code)) if (p.name().equals(key)) return p.socketType();
                if (key.equals("curve1")) return Type.CURVE;
            }
            return op.input(key);
        }
        public String socketLabel(String key) {
            if (bodySocket(key)) return assembly.find(key).name;
            if (op == Op.REPEAT) return "Count";
            if (op == Op.MASK) return key.equals("clearance") ? "Clearance" : "Geometry";
            if (key.equals("pivot")) return "Pivot";
            if (op == Op.SCATTER) return switch (key) { case "surface" -> "Surface"; case "count" -> "Count"; case "seed" -> "Seed"; default -> "Min spacing"; };
            if (op == Op.RANDOM) return switch (key) { case "min" -> "Min"; case "max" -> "Max"; default -> "Seed"; };
            if (op == Op.BLOCK && key.equals("block")) return "Block state";
            if (op == Op.SWITCH) return key.equals("index") ? "Select input" : "Input " + key.substring(2);
            if (op == Op.MERGE) {
                int idx = MergeInputs.parseIndex(key);
                if (idx >= 0) return "Input " + idx;
            }
            if (op == Op.NULL || op == Op.DOT) return "Input";
            if (key.equals("percent")) return "Percent";
            if (key.equals("seed")) return "Seed";
            if (op == Op.REPLACE && key.equals("block")) return "New block";
            if (op == Op.SET_PROPERTY && key.equals("block")) return "Target block";
            if (op == Op.STAIR_FLIGHT) return switch (key) {
                case "steps" -> "Steps";
                case "width" -> "Width";
                case "block" -> "Tread block";
                case "fill" -> "Soffit / fill block";
                default -> key;
            };
            if (op == Op.SHELL) return switch (key) { case "block" -> "Fill block"; case "thickness" -> "Thickness"; default -> "Geometry"; };
            if (op == Op.GROUP && key.equals("mask")) return "Mask";
            if (op == Op.CURVE_INSTANCE || op == Op.CURVE_POINTS)
                return switch (key) { case "spacing" -> "Spacing"; case "along" -> "Start offset"; case "asset" -> "Asset"; case "curve" -> "Curve"; default -> key; };
            String own = switch (op) {
                case GUIDE -> switch (key) { case "position" -> "Position"; case "end" -> "End / axis"; case "radius" -> "Radius"; case "show" -> "Show"; case "curve" -> "Curve"; default -> "Geometry"; };
                case HANDLE -> switch (key) { case "position" -> "Position"; case "heading" -> "Direction"; case "radius" -> "Radius"; case "show" -> "Show"; case "curve" -> "Curve"; default -> "Geometry"; };
                case HANDLE_OUTPUT -> key.equals("geometry") ? "Geometry" : "Handles " + key.substring(2);
                case VALIDATE -> switch (key) { case "position" -> "Position / min corner"; case "end" -> "Max corner"; case "minimum" -> "Minimum"; case "condition" -> "Condition"; case "curve" -> "Curve"; case "support" -> "Support"; default -> "Geometry"; };
                case CURVE_MEASURE -> key.equals("index") ? "Index" : "Curve";
                case CURVE_SAMPLE -> key.equals("distance") ? "Distance / index" : "Curve";
                case CURVE_TRIM -> switch (key) { case "along" -> "Start"; case "distance" -> "Length"; default -> "Curve"; };
                default -> null;
            };
            if (own != null) return own;
            if (op == Op.CURVE_LINE) return key.equals("start") ? "Start" : "End";
            if (op == Op.CURVE_CIRCLE) return key.equals("center") ? "Center" : "Radius";
            if (op == Op.CURVE_BLOCKS && key.equals("block")) return "Block state";
            if (op == Op.MATH) return math.socketLabel(key);
            if (op == Op.PYTHON) {
                if (key.equals("geometry")) return "Input 1";
                if (key.equals("geometry2")) return "Input 2";
                if (key.equals("seed")) return "Seed";
                for (PythonNode.Param p : PythonNode.parseParams(code)) if (p.name().equals(key)) return p.label();
                if (key.equals("curve1")) return "Curve 1";
                return key.toUpperCase(Locale.ROOT);
            }
            switch (op) {
                case NOISE -> { return switch (key) { case "scale" -> "Scale"; case "offset" -> "Offset"; case "seed" -> "Seed";
                    case "octaves" -> "Octaves"; default -> "Roughness"; }; }
                case FIELD_MATH -> { return switch (key) { case "field" -> "A"; case "field2" -> "B"; default -> "Factor"; }; }
                case FIELD_REMAP -> { return switch (key) { case "field" -> "Field"; case "low" -> "Low"; default -> "High"; }; }
                case SAMPLE_FIELD -> { return key.equals("field") ? "Field" : "Position"; }
                case FILTER_POINTS -> { return switch (key) { case "points" -> "Points"; case "field" -> "Field";
                    case "threshold" -> "Threshold"; default -> "Seed"; }; }
                case PAINT_BY_FIELD -> { return key.equals("field") ? "Field" : "Geometry"; }
                case SCATTER -> { if (key.equals("density")) return "Density"; }
                default -> {}
            }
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
            if (op == Op.RANDOM) { mathA = 0; value = 1; }
            if (op == Op.GROUP || op == Op.REPLACE) value = 100;
            if (op == Op.MIRROR) axis = 0;
            if (op == Op.SYMMETRY_ARRAY) usePivot = true;
            if (op == Op.GROUP) group = "group1";
            if (op == Op.REPLACE) { match = "minecraft:stone_bricks"; block = "minecraft:mossy_stone_bricks"; }
            if (op == Op.SET_PROPERTY) { block = ""; properties = ""; }
            if (op == Op.STAIR_FLIGHT) { block = "minecraft:stone_brick_stairs"; fill = "minecraft:stone_bricks"; }
            if (op == Op.SHELL) { thickness = 1; block = "minecraft:stone"; }
            if (op == Op.PYTHON) { code = PythonNode.DEFAULT_CODE; mathA = 0; value = 0; mathC = 0; }
            switch (op) {
                case CURVE -> curvePoints = new ArrayList<>(List.of(new Vec3d(0,0,0), new Vec3d(8,0,0), new Vec3d(8,0,8), new Vec3d(16,0,8)));
                default -> {}
            }
            if (op == Op.CURVE) spline = new SplineSpec();
            if (ParamUiSpec.supports(op)) paramUi = new ParamUiSpec();
            switch (op) {
                case CURVE_LINE -> otherVector = new Vec3d(16,0,0);
                case GUIDE -> { guide = new Guide.Spec(); otherVector = new Vec3d(8,0,0); value = 4; }
                case HANDLE -> { handle = new Handle.Spec(); spline = new SplineSpec(); otherVector = new Vec3d(1,0,0); value = 4; }
                case VALIDATE -> { check = new Annotations.CheckSpec(); value = 2; otherVector = new Vec3d(16,16,16); }
                case VALIDATION_GATE -> check = new Annotations.CheckSpec();
                case CURVE_MEASURE -> { measure = "length"; value = 0; }
                case CURVE_SAMPLE -> { measure = "position"; value = 0; }
                case CURVE_TRIM -> value = 16;
                case CURVE_CIRCLE -> { value = 8; mathC = 360; }
                case CURVE_POINTS, CURVE_INSTANCE -> value = 2;
                case CURVE_BLOCKS -> block = "minecraft:stone_bricks";
                case MASK -> { pattern = ""; faces = BlockMask.Face.UP.bit(); value = 1; }
                case FIELD_MATH -> { mathC = 1; value = 0.5; mathClamp = true; }
                case FIELD_REMAP -> { mathA = 0.3; mathC = 0.7; }
                case FILTER_POINTS -> value = 0.5;
                case PAINT_BY_FIELD -> paint = new ArrayList<>(List.of(new PaintStop(0, ""),
                        new PaintStop(0.45, "minecraft:cobblestone"), new PaintStop(0.7, "minecraft:mossy_cobblestone")));
                default -> {}
            }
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
                copy.refs = refs == null ? new LinkedHashMap<>() : new LinkedHashMap<>(refs);
                copy.curvePoints = curvePoints == null ? new ArrayList<>() : new ArrayList<>(curvePoints);
                copy.spline = spline == null ? null : spline.copy();
                copy.handle = handle == null ? null : handle.copy();
                copy.guide = guide == null ? null : guide.copy();
                copy.check = check == null ? null : check.copy();
                copy.paramUi = paramUi == null ? null : paramUi.copy();
                copy.pyParams = pyParams == null ? new LinkedHashMap<>() : new LinkedHashMap<>(pyParams);
                copy.edits = new ArrayList<>(edits);
                copy.paint = paint == null ? new ArrayList<>() : new ArrayList<>(paint);
                copy.assembly = assembly == null ? null : assembly.copy();
                copy.presets = new LinkedHashMap<>();
                if (presets != null) presets.forEach((k, v) -> copy.presets.put(k, new LinkedHashMap<>(v)));
                return copy;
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
    public static final int MAX_MERGE_INPUTS = 32;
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
    /** Optional MCP inspection rules for this assembly level, saved with the document. */
    List<GeometryAnalyzer.Rule> inspectionRules;
    public Node add(Op op, String name) {
        Node node = new Node(op, name);
        if (op==Op.ASSEMBLY || op==Op.REPEAT) {
            node.assembly=new AssemblyGraph();
            Node input=node.assembly.add(Op.GEOMETRY_INPUT,"Geometry");
            if (op==Op.REPEAT) {
                Node index=node.assembly.add(Op.NUMBER_INPUT,"Index");
                index.value=0;
                index.integer=true;
                node.loopIndex=index.id;
                Node offset=node.assembly.add(Op.VECTOR,"Step"); offset.vector=new Vec3d(1,0,0);
                Node step=node.assembly.add(Op.VECTOR_MATH,"Offset").wire("vector",offset).wire("factor",index);
                step.vectorMath=NodeMath.Vector.SCALE;
                Node move=node.assembly.add(Op.TRANSFORM,"Move").wire("geometry",input).wire("offset",step);
                node.assembly.output=node.assembly.add(Op.OUTPUT,"Repeat Output").wire("geometry",move).id;
                GraphEdits.arrangeAll(node.assembly);
            } else node.assembly.output=node.assembly.add(Op.OUTPUT,"Assembly Output").wire("geometry",input).id;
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
        copy.inspectionRules = inspectionRules == null ? null : new ArrayList<>(inspectionRules);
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
            if (n.otherVector == null) n.otherVector = Vec3d.ZERO;
            if (n.refs == null) n.refs = new LinkedHashMap<>();
            if (n.curvePoints == null) n.curvePoints = new ArrayList<>();
            n.curvePoints.removeIf(Objects::isNull);
            if (n.op == Op.CURVE && n.spline == null) n.spline = SplineSpec.legacy();
            if (n.op == Op.HANDLE) { if (n.handle == null) n.handle = new Handle.Spec(); if (n.spline == null) n.spline = new SplineSpec(); }
            if (n.op == Op.GUIDE && n.guide == null) n.guide = new Guide.Spec();
            if ((n.op == Op.VALIDATE || n.op == Op.VALIDATION_GATE) && n.check == null) n.check = new Annotations.CheckSpec();
            if (n.spline != null) n.spline.repair();
            if (n.handle != null) n.handle.repair();
            if (n.guide != null) n.guide.repair();
            if (n.check != null) n.check.repair();
            if (ParamUiSpec.supports(n.op)) {
                if (n.paramUi == null) n.paramUi = new ParamUiSpec();
                n.paramUi.repair();
            } else {
                n.paramUi = null;
            }
            if (n.op == Op.MASK && n.pattern == null) n.pattern = "";
            n.faces &= BlockMask.ALL_FACES;
            if (n.switchType == null) n.switchType = Type.GEOMETRY;
            if (n.noise == null) n.noise = Noise.Kind.PERLIN;
            if (n.fieldCombine == null) n.fieldCombine = Field.Combine.MULTIPLY;
            if (n.fieldRemap == null) n.fieldRemap = Field.Remap.LINEAR;
            if (n.paint == null) n.paint = new ArrayList<>();
            n.paint.removeIf(stop -> stop == null || !Double.isFinite(stop.at()));
            n.paint.replaceAll(stop -> stop.block() == null ? new PaintStop(stop.at(), "") : stop);
            n.previewSize = Math.clamp(n.previewSize, Field.Image.MIN_SIZE, Field.Image.MAX_SIZE);
            n.switchInputs = Math.clamp(n.switchInputs, 1, MAX_SWITCH_INPUTS);
            MergeInputs.repair(n);
            n.refs.values().removeIf(Objects::isNull);
            if (n.clipMode == null) n.clipMode = ClipMode.AXES;
            if (n.clipX == null) n.clipX = ClipSide.OFF;
            if (n.clipY == null) n.clipY = ClipSide.KEEP_NEGATIVE;
            if (n.clipZ == null) n.clipZ = ClipSide.OFF;
            if (n.pivot == null) n.pivot = Vec3d.ZERO;
            if (n.symmetryMode == null) n.symmetryMode = SymmetryMode.ROTATE_4;
            if ((n.op==Op.ASSEMBLY || n.op==Op.REPEAT)!=(n.assembly!=null)) throw new IllegalArgumentException("Invalid assembly at "+n.name);
            if (n.op==Op.REPEAT && n.loopIndex!=null && n.assembly.nodes.stream()
                    .noneMatch(p->p.id.equals(n.loopIndex) && p.op==Op.NUMBER_INPUT)) n.loopIndex=null;
            if (n.bypassed && !n.bypassable()) n.bypassed = false;
            if (n.group == null) n.group = "";
            if (n.op == Op.PYTHON && n.code == null) n.code = "";
            if (n.op == Op.PYTHON) n.code = PythonNode.unwrapGraphScript(n.code);
            if (n.pyParams == null) n.pyParams = new LinkedHashMap<>();
            n.pyParams.values().removeIf(Objects::isNull);
            if (n.match == null) n.match = "";
            if (n.properties == null) n.properties = "";
            if (n.stairFacing == null || n.stairFacing.isBlank()) n.stairFacing = "east";
            if (n.op == Op.STAIR_FLIGHT && n.fill == null) n.fill = "minecraft:stone_bricks";
            if (n.presets == null) n.presets = new LinkedHashMap<>();
            n.presets.values().removeIf(Objects::isNull);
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
        for (Node n : nodes) if (n.color != null) n.color &= 0xFFFFFF;
        Set<String> claimed = new HashSet<>();
        for (NetworkBox b : boxes) {
            b.color &= 0xFFFFFF;
            if (b.members != null) b.members.removeIf(id -> id == null || !ids.contains(id) || !claimed.add(id));
        }
        // Older files: each box adopts the unclaimed nodes inside it, innermost box first, as the editor did before membership was stored.
        List<NetworkBox> legacy = new ArrayList<>();
        for (NetworkBox b : boxes) if (b.members == null) legacy.add(b);
        legacy.sort(Comparator.comparingDouble(b -> (double) b.width * b.height));
        for (NetworkBox b : legacy) {
            b.members = new ArrayList<>();
            for (Node n : GraphEdits.nodesInside(this, b)) if (claimed.add(n.id)) b.members.add(n.id);
        }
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
