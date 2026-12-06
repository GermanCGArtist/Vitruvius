package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import java.util.*;

/**
 * Pure node-editor edits on one graph level: layout, linking, delete, dissolve, duplicate, group and ungroup.
 * Nodes flow top to bottom: inputs sit on a node's top edge, outputs sit on the bottom edge.
 */
public final class GraphEdits {
    private GraphEdits() {}

    /** Layout grid of {@link #arrange}, in canvas units. */
    public static final float COLUMN = 230, ROW = 120;

    /** Canvas size of a node: wide enough for a labelled slot per input socket. */
    public static float width(Node n) { return Math.max(160, 24 + Math.max(n.sockets().size(),outputCount(n)) * 62); }
    public static float height(Node n) {
        if (n.collapsed) return 30;
        return (n.sockets().isEmpty() ? 0 : SOCKET_ROW) + 48 + (outputCount(n) > 1 ? SOCKET_ROW : 0);
    }
    /** Height of the socket label row along the top edge. */
    public static final float SOCKET_ROW = 18;

    /** Canvas position of an input socket (top edge) and of the output (bottom edge). */
    public static float inputX(Node n, int index) { return n.canvasX + width(n) * (index + .5f) / Math.max(1, n.sockets().size()); }
    public static float outputX(Node n) { return n.canvasX + width(n) / 2; }
    public static float outputX(Node n, String wire) {
        return n.canvasX + width(n) * (sourceIndex(wire) + .5f) / Math.max(1,outputCount(n));
    }
    public static float outputY(Node n) { return n.canvasY + height(n); }

    /** Every level of this graph, its subnets included, laid out top to bottom. */
    public static void arrangeAll(AssemblyGraph g) {
        arrange(g);
        for (Node n : g.nodes) if (n.assembly != null) arrangeAll(n.assembly);
    }

    /** Rows by longest path from the sources (sources on top, the output lowest); each row ordered by its inputs. */
    public static void arrange(AssemblyGraph g) {
        Map<String,Integer> level = new HashMap<>();
        for (Node n : g.nodes) level(g, n, level, new HashSet<>());
        int outputLevel = level.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        if (g.output != null && level.containsKey(g.output)) level.put(g.output, Math.max(outputLevel, level.get(g.output)));
        int rows = level.values().stream().mapToInt(Integer::intValue).max().orElse(0) + 1;
        Map<String,Float> placed = new HashMap<>();
        for (int row = 0; row < rows; row++) {
            int r = row;
            List<Node> line = new ArrayList<>(g.nodes.stream().filter(n -> level.get(n.id) == r).toList());
            line.sort(Comparator.comparingDouble((Node n) -> {
                double sum = 0; int count = 0;
                for (String src : n.inputs.values()) if (placed.containsKey(sourceId(src))) { sum += placed.get(sourceId(src)); count++; }
                return count == 0 ? n.canvasX : sum / count;
            }));
            float span = 0;
            for (Node n : line) span += Math.max(COLUMN, width(n) + 32);
            float left = -span / 2;
            for (Node n : line) {
                float slot = Math.max(COLUMN, width(n) + 32);
                float center = left + slot / 2;
                left += slot;
                n.canvasX = center - width(n) / 2;
                n.canvasY = row * ROW;
                placed.put(n.id, center);
            }
        }
        g.layout = "vertical";
    }

    private static int level(AssemblyGraph g, Node n, Map<String,Integer> memo, Set<String> visiting) {
        Integer known = memo.get(n.id);
        if (known != null) return known;
        if (!visiting.add(n.id)) return 0;                                  // a cycle (never saved): stop here
        int l = 0;
        for (String src : n.inputs.values()) {
            Node s = g.nodes.stream().filter(o -> o.id.equals(sourceId(src))).findFirst().orElse(null);
            if (s != null) l = Math.max(l, level(g, s, memo, visiting) + 1);
        }
        memo.put(n.id, l);
        return l;
    }

    /** Marks every level as laid out vertically (new graphs). */
    public static void markVertical(AssemblyGraph g) {
        g.layout = "vertical";
        for (Node n : g.nodes) if (n.assembly != null) markVertical(n.assembly);
    }

    /** The output type of a node. */
    public static Type type(Node n) { return n.op.type; }

    /** The socket of {@code to} a {@code type} output should go to: the first free compatible one, else the first compatible. */
    public static String socketFor(Node to, Type type) {
        String any = null;
        for (String s : to.sockets()) if (to.inputType(s) == type) {
            if (to.op == Op.MERGE && s.equals("mask")) continue;
            if (!to.inputs.containsKey(s)) return s;
            if (any == null) any = s;
        }
        return any;
    }

    /** Whether a node made by {@code op} could take a {@code type} input. */
    public static boolean accepts(Op op, Type type) {
        if (op == Op.ASSEMBLY) return type == Type.GEOMETRY;
        return op.sockets.stream().anyMatch(s -> op.input(s) == type);
    }

    /** Wires {@code from}'s output into {@code to}; false when no socket takes it or it would make a cycle. */
    public static boolean link(AssemblyGraph g, Node from, Node to) {
        if (from == to || from.op == Op.OUTPUT || g.dependsOn(from, to.id)) return false;
        String socket = socketFor(to, from.op.type);
        if (socket == null) return false;
        to.wire(socket, from);
        return true;
    }

    /** Blender's F: links the nodes top to bottom, each into the next one below it that takes it. */
    public static int linkChain(AssemblyGraph g, Collection<Node> nodes) {
        List<Node> order = new ArrayList<>(nodes);
        order.sort(Comparator.comparingDouble((Node n) -> n.canvasY).thenComparingDouble(n -> n.canvasX));
        int made = 0;
        for (int i = 0; i + 1 < order.size(); i++) {
            for (int j = i + 1; j < order.size(); j++) if (link(g, order.get(i), order.get(j))) { made++; break; }
        }
        return made;
    }

    /** Removes the nodes (never the output) and every wire that came from them. */
    public static void remove(AssemblyGraph g, Collection<Node> nodes) {
        Set<String> ids = new HashSet<>();
        for (Node n : nodes) if (n.op != Op.OUTPUT) ids.add(n.id);
        g.nodes.removeIf(n -> ids.contains(n.id));
        for (Node n : g.nodes) n.inputs.values().removeIf(wire -> ids.contains(sourceId(wire)));
    }

    /** Blender's Ctrl X: removes the nodes and joins what fed them to what they fed, where the types allow. */
    public static void dissolve(AssemblyGraph g, Collection<Node> nodes) {
        for (Node n : nodes) {
            if (n.op == Op.OUTPUT || !g.nodes.contains(n)) continue;
            for (Node o : g.nodes) for (var wire : o.inputs.entrySet()) {
                if (!sourceId(wire.getValue()).equals(n.id)) continue;
                Type need = o.inputType(wire.getKey());
                String through = null;
                for (String src : n.inputs.values()) if (g.find(src).op.type == need) { through = src; break; }
                wire.setValue(through == null ? "" : through);
            }
            for (Node o : g.nodes) o.inputs.values().removeIf(String::isEmpty);
            remove(g, List.of(n));
        }
    }

    /** Blender's Shift D: copies of the nodes with the wires between them; wires from other nodes are left out. */
    public static List<Node> duplicate(AssemblyGraph g, Collection<Node> nodes) {
        Map<String,String> ids = new HashMap<>();
        List<Node> copies = new ArrayList<>();
        for (Node n : nodes) {
            if (n.op == Op.OUTPUT) continue;
            Node copy = n.copy();
            copy.id = UUID.randomUUID().toString();
            ids.put(n.id, copy.id);
            copies.add(copy);
        }
        for (Node copy : copies) {
            Map<String,String> wires = new LinkedHashMap<>();
            for (var wire : copy.inputs.entrySet()) {
                String original = wire.getValue();
                String replacement = ids.get(sourceId(original));
                if (replacement != null) wires.put(wire.getKey(),outputWire(replacement,sourceIndex(original)));
            }
            copy.inputs = wires;
            g.nodes.add(copy);
        }
        return copies;
    }

    static boolean canPromote(Node node) {
        return node.inputs.isEmpty() && switch (node.op) {
            case NUMBER, VECTOR, BLOCK_STATE -> true;
            default -> false;
        };
    }

    /** Turns a constant into a group input without changing its ID, defaults or outgoing wires. */
    static void promote(Node node) {
        if (!canPromote(node)) throw new IllegalArgumentException("Select an unwired constant");
        node.op = parameterOp(node.op.type);
    }

    static boolean canDrive(Type type) {
        return type == Type.NUMBER || type == Type.VECTOR || type == Type.BLOCK_STATE;
    }

    /** Creates a local driver with the socket's current default and wires it in one edit. */
    static Node drive(AssemblyGraph graph, Node target, String socket) {
        Op op = switch (target.inputType(socket)) {
            case NUMBER -> Op.NUMBER;
            case VECTOR -> Op.VECTOR;
            case BLOCK_STATE -> Op.BLOCK_STATE;
            default -> throw new IllegalArgumentException("Only a value, vector, or block state can be turned into a driver");
        };
        return addInputNode(graph,target,socket,op);
    }

    /** Exposes a socket with the same fallback the operator had before it was wired. */
    static Node expose(AssemblyGraph graph, Node target, String socket) {
        return addInputNode(graph,target,socket,parameterOp(target.inputType(socket)));
    }

    private static Node addInputNode(AssemblyGraph graph, Node target, String socket, Op op) {
        if (!target.sockets().contains(socket)) throw new IllegalArgumentException("Unknown input " + socket);
        if (target.inputs.containsKey(socket)) throw new IllegalArgumentException("Disconnect the socket first");
        String label = target.socketLabel(socket);
        if (op == Op.NUMBER || op == Op.VECTOR || op == Op.BLOCK_STATE) {
            label = switch (socket) {
                case "turns" -> target.op == Op.TRANSFORM ? "Y rotation" : label;
                case "turnsX" -> target.op == Op.TRANSFORM ? "X rotation" : label;
                case "turnsZ" -> target.op == Op.TRANSFORM ? "Z rotation" : label;
                default -> label;
            };
            if (target.assembly == null) label = label.substring(0,1).toUpperCase(Locale.ROOT) + label.substring(1);
        }
        Node port = graph.add(op,label);
        Type type = target.inputType(socket);
        if (target.assembly != null) {
            Node original = target.assembly.find(socket);
            port.value = original.value;
            port.vector = original.vector;
            port.block = original.block;
        } else if (type == Type.NUMBER) {
            port.value = switch (socket) {
                case "count" -> target.count;
                case "seed" -> target.seed;
                case "turns" -> target.turns;
                case "turnsX" -> target.turnsX;
                case "turnsZ" -> target.turnsZ;
                case "thickness" -> target.thickness;
                case "param1" -> target.param1;
                case "param2" -> target.param2;
                case "axis" -> target.axis;
                case "direction", "b", "factor" -> target.value;
                case "a" -> target.op == Op.MATH ? target.mathA : 0;
                case "c" -> target.mathC;
                case "x" -> target.vector.x();
                case "y" -> target.vector.y();
                case "z" -> target.vector.z();
                default -> 0;
            };
        } else if (type == Type.VECTOR) {
            port.vector = switch (socket) {
                case "other" -> target.otherVector;
                case "vector" -> target.op == Op.COMPONENT ? Vec3i.ZERO : target.vector;
                default -> target.vector;
            };
        } else if (type == Type.BLOCK_STATE) {
            port.block = socket.equals("fill") ? target.fill : target.block;
        }
        port.canvasX = target.canvasX;
        port.canvasY = target.canvasY - ROW;
        var neighbors = graph.nodes.stream().filter(n -> n != port
                && n.canvasY < port.canvasY + height(port) && n.canvasY + height(n) > port.canvasY)
                .sorted(Comparator.comparingDouble(n -> n.canvasX)).toList();
        for (Node neighbor : neighbors) {
            if (port.canvasX < neighbor.canvasX + width(neighbor) + 24
                    && port.canvasX + width(port) + 24 > neighbor.canvasX)
                port.canvasX = neighbor.canvasX + width(neighbor) + 24;
        }
        target.wire(socket, port);
        return port;
    }

    private static Op parameterOp(Type type) {
        return switch (type) {
            case GEOMETRY -> Op.GEOMETRY_INPUT;
            case NUMBER -> Op.NUMBER_INPUT;
            case VECTOR -> Op.VECTOR_INPUT;
            case SURFACE -> Op.SURFACE_INPUT;
            case POINTS -> Op.POINTS_INPUT;
            case BLOCK_STATE -> Op.BLOCK_STATE_INPUT;
        };
    }

    /**
     * Blender's Ctrl G: moves the nodes into a new assembly node. Each outside node that fed them becomes an input of
     * the assembly; the one node the rest of the graph used becomes its output (it must make geometry).
     */
    public static Node group(AssemblyGraph g, Collection<Node> nodes) {
        if (nodes.isEmpty()) throw new IllegalArgumentException("Select the nodes to group");
        Set<String> ids = new LinkedHashSet<>();
        for (Node n : nodes) {
            if (n.op == Op.OUTPUT || n.parameter()) throw new IllegalArgumentException("The output and assembly inputs stay outside a group");
            ids.add(n.id);
        }
        Set<String> used = new LinkedHashSet<>();
        for (Node o : g.nodes) if (!ids.contains(o.id)) for (String src : o.inputs.values()) if (ids.contains(sourceId(src))) used.add(src);
        if (used.size() > 1) throw new IllegalArgumentException("A group publishes one geometry, but " + used.size() + " of these nodes feed the rest of the graph");
        String published = used.isEmpty() ? lowestUnused(g, nodes, ids) : used.iterator().next();
        if (published == null || g.find(published).op.type != Type.GEOMETRY)
            throw new IllegalArgumentException("A group publishes geometry: the node that leaves it must make geometry");

        Node group = new Node(Op.ASSEMBLY, "Group");
        AssemblyGraph sub = group.assembly = new AssemblyGraph();
        float cx = 0, cy = 0;
        for (Node n : nodes) { cx += n.canvasX + width(n) / 2; cy += n.canvasY; }
        group.canvasX = cx / nodes.size() - width(group) / 2;
        group.canvasY = cy / nodes.size();

        g.nodes.removeIf(n -> ids.contains(n.id));
        Map<String,Node> parameters = new LinkedHashMap<>();
        for (Node n : nodes) {
            sub.nodes.add(n);
            for (var wire : n.inputs.entrySet()) {
                String src = wire.getValue();
                if (ids.contains(sourceId(src))) continue;
                Node outside = g.find(src);
                Node p = parameters.computeIfAbsent(src, k -> {
                    Node param = new Node(parameterOp(outside.op.type), outputLabel(outside,src));
                    sub.nodes.add(param);
                    group.inputs.put(param.id, k);
                    return param;
                });
                wire.setValue(p.id);
            }
        }
        Node output = new Node(Op.OUTPUT, "Assembly Output");
        output.wire("geometry", sub.find(published));
        sub.nodes.add(output);
        sub.output = output.id;
        arrange(sub);
        for (Node o : g.nodes) o.inputs.replaceAll((socket, src) -> src.equals(published) ? group.id : src);
        g.nodes.add(group);
        return group;
    }

    private static String lowestUnused(AssemblyGraph g, Collection<Node> nodes, Set<String> ids) {
        Set<String> consumed = new HashSet<>();
        for (Node n : nodes) for (String src : n.inputs.values()) if (ids.contains(sourceId(src))) consumed.add(sourceId(src));
        return nodes.stream().filter(n -> !consumed.contains(n.id) && n.op.type == Type.GEOMETRY)
                .max(Comparator.comparingDouble(n -> n.canvasY)).map(n -> n.id).orElse(null);
    }

    /** Blender's Ctrl Alt G: puts an assembly node's insides back into this graph, wired as they were. */
    public static List<Node> ungroup(AssemblyGraph g, Node group) {
        if (group.assembly == null) throw new IllegalArgumentException("Only an assembly node can be ungrouped");
        AssemblyGraph sub = group.assembly;
        Map<String,String> ids = new HashMap<>();
        List<Node> moved = new ArrayList<>();
        for (Node n : sub.nodes) if (!n.parameter() && n.op != Op.OUTPUT) {
            ids.put(n.id, UUID.randomUUID().toString());
            moved.add(n);
        }
        Map<String,String> defaults = new HashMap<>();
        java.util.function.Function<String,String> outside = src -> {
            if (src == null) return null;
            String replacement = ids.get(sourceId(src));
            if (replacement != null) return outputWire(replacement,sourceIndex(src));
            Node inner = sub.nodes.stream().filter(n -> n.id.equals(src)).findFirst().orElse(null);
            if (inner == null || !inner.parameter()) return null;
            if (group.inputs.containsKey(src)) return group.inputs.get(src);
            return defaults.computeIfAbsent(src, key -> {
                Op op = switch (inner.op) {
                    case NUMBER_INPUT -> Op.NUMBER;
                    case VECTOR_INPUT -> Op.VECTOR;
                    case BLOCK_STATE_INPUT -> Op.BLOCK_STATE;
                    case GEOMETRY_INPUT -> Op.EDIT;
                    default -> null;
                };
                if (op == null) return null;
                Node node = g.add(op, inner.name);
                node.value = inner.value;
                node.vector = inner.vector;
                node.block = inner.block;
                node.canvasX = group.canvasX;
                node.canvasY = group.canvasY - ROW;
                return node.id;
            });
        };
        String published = outside.apply(sub.find(sub.output).inputs.get("geometry"));
        float cx = 0, cy = 0;
        for (Node n : moved) { cx += n.canvasX; cy += n.canvasY; }
        float dx = moved.isEmpty() ? 0 : group.canvasX - cx / moved.size(), dy = moved.isEmpty() ? 0 : group.canvasY - cy / moved.size();
        for (Node n : moved) {
            Map<String,String> wires = new LinkedHashMap<>();
            for (var wire : n.inputs.entrySet()) {
                String src = outside.apply(wire.getValue());
                if (src != null) wires.put(wire.getKey(), src);
            }
            n.inputs = wires;
            n.id = ids.get(n.id);
            n.canvasX += dx;
            n.canvasY += dy;
        }
        g.nodes.remove(group);
        for (Node o : g.nodes) {
            if (published == null) o.inputs.values().removeIf(group.id::equals);
            else o.inputs.replaceAll((socket, src) -> src.equals(group.id) ? published : src);
        }
        g.nodes.addAll(moved);
        return moved;
    }
}
