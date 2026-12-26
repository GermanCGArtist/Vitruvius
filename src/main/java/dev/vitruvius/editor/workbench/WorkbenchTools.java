package dev.vitruvius.editor.workbench;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.AssemblyGraph.*;
import dev.vitruvius.mcp.McpServer;
import dev.vitruvius.mcp.McpServer.Result;
import dev.vitruvius.mcp.McpServer.Tool;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Callable;

/**
 * The Assembly Workbench as MCP tools: read the graph, make and wire nodes, run graph scripts, and look at what a node
 * makes (rendered images and block slices). Every change is one undoable step in the open document, so the player
 * sees it in the node editor at once and can undo it with Ctrl Z.
 * <p>
 * Works through {@link Host}, which the workbench window implements on the client thread; tests use a plain graph.
 */
public final class WorkbenchTools {
    /** What the tools need from the open workbench document. */
    public interface Host {
        /** Runs {@code task} on the thread that owns the document and waits for it. */
        <T> T call(Callable<T> task) throws Exception;
        AssemblyGraph root();
        /** The graph level open in the node editor (the root, or a group entered with enter_group). */
        AssemblyGraph level();
        /** Group node IDs from the root down to the open level. */
        List<String> scope();
        /** An undoable change of the document; returns null, or why it failed (nothing changed then). */
        String edit(String what, Runnable change);
        /** The node shown in the viewport (the display flag). */
        String displayed();
        void display(Node n);
        void enter(Node group);
        boolean leave();
        boolean undo();
        boolean redo();
        Path directory();
        String documentName();
        Path file();
        boolean dirty();
        /** The live preview of the window: blocks, error, whether it is updating. */
        JsonObject previewState();
        /** Saves under {@code name} in the document's folder (null: the open file); returns the path. */
        Path save(String name) throws Exception;
        void open(Path file) throws Exception;
        void newDocument(boolean example);
        /** A new document holding {@code graph}. */
        default void newDocument(String name, AssemblyGraph graph) { throw new UnsupportedOperationException("Examples are not available here"); }
        /** Shows the workbench (enters the editor if needed); false when it cannot be shown now. */
        boolean show();
        GraphEvaluator.Sources sources(Path directory);
    }

    private static final String SCRIPT_HELP = """
            Graph script, one statement per line (or ;), # comments:
              name = type key=value ...   make a node (types: list_node_types)
              set <node> key=value ...    change; connect <from>[#out] -> <to>[.socket]; disconnect <node>.<socket>
              delete <node> ...; output <node> (into the Assembly Output); display <node>; arrange
              enter <group> [fresh]; leave (edit subnets inline); code <node> <<< ... >>> (Python)
            Values: 3, 2.5, true, [x,y,z], "text", minecraft:stone, enum names (dome, perlin) or JSON. A script variable or
            @Name / @"Name with spaces" / @id as a value wires that node into the socket. ref.count="../Rows/count" is a reference.
            Keys are socket names/labels (own value while unwired) or parameter names. Example:
              tower = shape shape=cylinder size=[7,12,7] block=minecraft:stone_bricks
              row = array geometry=tower step=[10,0,0] count=4
              output row""";

    public static final String INSTRUCTIONS = """
            Vitruvius Assembly Workbench: a Houdini-style node graph that builds Minecraft block structures, edited live \
            (each change one undoable step). Cheapest way to work: get_graph once, then ONE run_script per change \
            (it can make, set, wire and delete many nodes and returns a text summary). Use preview with views or \
            run_script image=true only when you must see it; inspect_blocks gives exact blocks as text. Blocks, Y up.""";

    private final java.util.function.Supplier<Host> hosts;

    public WorkbenchTools(Host host) { this(() -> host); }

    /** Tools on the workbench {@code hosts} finds at each call (the editor session may start later than the server). */
    public WorkbenchTools(java.util.function.Supplier<Host> hosts) { this.hosts = hosts; }

    private Host host() {
        Host h = hosts.get();
        if (h == null) throw new IllegalStateException("The Assembly Workbench is not available yet: load a world first");
        return h;
    }

    /** Registers every workbench tool on {@code server}. Few tools with short descriptions: every tool is sent to the model with each request. */
    public void register(McpServer server) {
        server.add(new Tool("get_graph", "Compact text list of the open graph level: header (document, level, displayed node, preview state), "
                + "then one line per node: Name [id] TYPE, wires 'socket<-Source', own values, changed parameters.",
                schema(bool("all_params", "Every parameter, not only those changed from the defaults", false),
                        str("format", "summary (default) or script (runnable GraphScript)", false)),
                a -> Result.ok(host().call(() -> graph(bool(a, "all_params"), str(a, "format"))))));
        server.add(new Tool("list_node_types", "Node types with output and sockets, one line each. With 'type': its sockets, "
                + "parameters with defaults and allowed values.",
                schema(str("type", "A node type, such as ARRAY or 'shape generator'", false)), this::nodeTypes));
        server.add(new Tool("run_script", "Build or change the graph with a graph script, as ONE undoable step. Prefer one script per "
                + "change over many calls. Returns a short text summary (blocks, size, errors), no image unless image=true.\n" + SCRIPT_HELP,
                schema(str("script", "The script", true), bool("evaluate", "Evaluate and summarize the result; default true", false),
                        bool("image", "Also render an isometric PNG (costs many tokens); default false", false)),
                this::runScript));
        server.add(new Tool("preview", "Evaluates a node (default: the displayed one): text summary with block count, bounds, "
                + "most used blocks, errors pinned to the failing node. Images only when 'views' is given (they cost many tokens).",
                schema(str("node", "Node ID or name; default the displayed node", false),
                        arr("views", "Render these as PNG: iso_se, iso_sw, iso_nw, iso_ne, top, front, side", false),
                        num("size", "Longer image side in pixels, 128..1024; default 384", false),
                        bool("detail", "Add time and blocks per node", false)), this::preview));
        server.add(new Tool("inspect_blocks", "Exact blocks a node makes: a text map of one Y layer with a legend, "
                + "or a list of blocks inside a box.",
                schema(str("node", "Node ID or name; default the displayed node", false),
                        num("y", "Layer to map; default the lowest layer", false),
                        arr("box", "List the blocks in [minX,minY,minZ,maxX,maxY,maxZ] instead of a map", false),
                        num("limit", "Most blocks to list; default 400", false)), this::inspectBlocks));
        server.add(new Tool("level", "Moves between graph levels: 'enter' a group node (assembly or repeat) to edit its subnet, or 'up' to leave. "
                + "Scripts and get_graph work on the open level.",
                schema(str("enter", "Group node ID or name", false), bool("up", "Go up one level", false)), this::level));
        server.add(new Tool("history", "Undo or redo the last change of the document (also the player's).",
                schema(str("action", "undo or redo", true)),
                a -> Result.ok(host().call(() -> switch (require(a, "action").toLowerCase(Locale.ROOT)) {
                    case "undo" -> host().undo() ? "Undone." : "Nothing to undo.";
                    case "redo" -> host().redo() ? "Redone." : "Nothing to redo.";
                    default -> throw new IllegalArgumentException("action is undo or redo");
                }))));
        server.add(new Tool("document", "Documents: action show (open the workbench so the player can watch), list (.lasm files), "
                + "new, open, save, get (whole graph JSON, large) or set (replace the graph with JSON).",
                schema(str("action", "show, list, new, open, save, get or set", true),
                        str("path", "open: file as list gives it", false),
                        str("name", "save: file name without .lasm; needed when never saved", false),
                        str("graph", "set: graph JSON", false),
                        str("example", "new: start from an example: ice_pipe, tower, wall, tree (viewport handles and validation) or shelving", false),
                        bool("discard", "new/open: throw away unsaved changes", false)), this::document));
    }

    // ------------------------------------------------------------------ reading

    /** JSON as short text: {@code a=1, b{c=2}, d=[x, y]}; keeps tokens down against pretty JSON. */
    static String flat(JsonElement e) {
        if (e == null || e.isJsonNull()) return "";
        if (e.isJsonPrimitive()) return e.getAsString();
        if (e.isJsonArray()) {
            StringJoiner j = new StringJoiner(", ", "[", "]");
            for (JsonElement x : e.getAsJsonArray()) j.add(flat(x));
            return j.toString();
        }
        StringJoiner j = new StringJoiner(", ");
        for (var en : e.getAsJsonObject().entrySet()) {
            JsonElement v = en.getValue();
            j.add(v.isJsonObject() ? en.getKey() + "{" + flat(v) + "}" : en.getKey() + "=" + flat(v));
        }
        return j.toString();
    }

    private String levelName() {
        if (host().scope().isEmpty()) return "top level";
        List<String> names = new ArrayList<>();
        AssemblyGraph g = host().root();
        for (String id : host().scope()) { Node n = g.find(id); names.add(n.name); g = n.assembly; }
        return String.join(" / ", names);
    }

    private String graph(boolean all, String format) {
        AssemblyGraph g = host().level();
        Node shown = GraphOps.find(g, host().displayed());
        StringBuilder header = new StringBuilder();
        header.append(host().documentName()).append(host().file() == null ? " (not saved)" : host().dirty() ? " (unsaved changes)" : "")
                .append(" | level: ").append(levelName()).append(" | ").append(g.nodes.size()).append(" nodes")
                .append(" | displayed: ").append(shown == null ? host().displayed() : shown.name);
        JsonObject state = host().previewState();
        if (state != null && !state.isEmpty()) header.append(" | preview: ").append(flat(state));
        if ("script".equalsIgnoreCase(format)) {
            return ("# " + header + "\n" + GraphScript.dump(g, host().displayed())).stripTrailing();
        }
        StringBuilder out = new StringBuilder(header).append('\n');
        for (Node n : g.nodes) out.append(GraphOps.line(g, n, all)).append('\n');
        for (NetworkBox b : g.boxes) out.append("box: ").append(b.note != null ? "note: " + b.note : b.title)
                .append(b.members == null ? "" : " (" + b.members.size() + " nodes)").append('\n');
        return out.toString().stripTrailing();
    }

    private Result nodeTypes(JsonObject a) {
        String type = str(a, "type");
        if (type == null) {
            StringBuilder out = new StringBuilder();
            for (Op op : Op.values()) {
                if (op == Op.OUTPUT) continue;
                Node n = new Node(op, GraphEdits.title(op));
                out.append(op.name()).append(" -> ").append(op == Op.SEPARATE_XYZ ? "number x3" : op.type.name().toLowerCase(Locale.ROOT))
                        .append(n.sockets().isEmpty() ? "" : "; " + GraphOps.socketList(n)).append('\n');
            }
            out.append("OUTPUT: the level's Assembly Output, already there; wire the result into its geometry socket");
            return Result.ok(out.toString());
        }
        Op op = GraphOps.op(type);
        AssemblyGraph scratch = new AssemblyGraph();
        Node n = scratch.add(op, GraphEdits.title(op));
        StringBuilder out = new StringBuilder();
        out.append(op.name()).append(" (").append(GraphEdits.title(op)).append(") -> ")
                .append(op == Op.SEPARATE_XYZ ? "number x3 (#0 x, #1 y, #2 z)" : n.type().name().toLowerCase(Locale.ROOT)).append('\n');
        out.append("sockets:");
        for (String s : n.sockets()) {
            Object local;
            try { local = GraphEvaluator.localValue(n, s); } catch (RuntimeException e) { local = null; }
            String label = n.socketLabel(s);
            out.append("\n  ").append(label.equalsIgnoreCase(s) ? s : s + " (" + label + ")").append(": ").append(n.inputType(s).name().toLowerCase(Locale.ROOT));
            if (local instanceof Number || local instanceof String) out.append(" = ").append(local);
            else if (local instanceof Vec3d v) out.append(" = [").append(v.x()).append(", ").append(v.y()).append(", ").append(v.z()).append(']');
        }
        out.append("\nparams (defaults): ").append(flat(GraphOps.params(n)));
        for (String p : GraphOps.paramNames()) {
            try {
                java.lang.reflect.Field f = Node.class.getDeclaredField(p);
                if (f.getType().isEnum()) {
                    StringJoiner values = new StringJoiner("|");
                    for (Object c : f.getType().getEnumConstants()) values.add(((Enum<?>) c).name());
                    out.append("\n  ").append(p).append(": ").append(values);
                }
            } catch (NoSuchFieldException ignored) {}
        }
        if (op == Op.PYTHON) out.append("\n").append(PythonNode.HELP).append("\nSet the script with: code <node> <<< ... >>> in run_script.");
        out.append("\nA socket's own value is used while nothing is wired into it; vectors are [x,y,z].");
        return Result.ok(out.toString());
    }

    // ------------------------------------------------------------------ editing

    private Result runScript(JsonObject a) throws Exception {
        String script = require(a, "script");
        GraphScript.Outcome[] outcome = new GraphScript.Outcome[1];
        String error = host().call(() -> {
            String e = host().edit("Script", () -> {
                outcome[0] = GraphScript.run(host().level(), script);
                if (outcome[0].arrange()) GraphEdits.arrangeAll(host().level());
                host().root().copy().validate();
            });
            if (e == null && outcome[0].display() != null) host().display(host().level().find(outcome[0].display()));
            return e;
        });
        if (error != null) return Result.fail(error + "\nNothing was changed.");
        StringBuilder out = new StringBuilder("OK: ").append(String.join("; ", outcome[0].log()));
        if (a.has("evaluate") && !a.get("evaluate").getAsBoolean()) return Result.ok(out.toString());
        Evaluated e = evaluate(snapshot(null), false);
        out.append('\n').append(flat(e.summary()));
        if (!bool(a, "image") || e.geometry() == null) return Result.ok(out.toString());
        return new Result(out.toString(), false, List.of(PreviewImage.render(e.geometry(), PreviewImage.View.ISO_SE, 384)));
    }

    private Result level(JsonObject a) throws Exception {
        if (bool(a, "up")) return Result.ok(host().call(() -> host().leave() ? "Now at " + levelName() : "Already at the top level."));
        String key = require(a, "enter");
        return Result.ok(host().call(() -> {
            Node n = GraphOps.require(host().level(), key);
            if (n.assembly == null) throw new IllegalArgumentException(n.name + " is no assembly or repeat node");
            host().enter(n);
            return "Now in " + levelName() + "; get_graph lists its nodes.";
        }));
    }

    private Result document(JsonObject a) throws Exception {
        return switch (require(a, "action").toLowerCase(Locale.ROOT)) {
            case "show" -> Result.ok(host().call(() -> host().show() ? "The workbench is open." : "Cannot open the workbench now (no world loaded?)."));
            case "list" -> listAssemblies();
            case "new" -> newAssembly(a);
            case "open" -> openAssembly(a);
            case "save" -> save(a);
            case "get" -> Result.ok(host().call(() -> AssemblyGraph.JSON.toJsonTree(host().root())));
            case "set" -> setDocument(a);
            default -> throw new IllegalArgumentException("action is show, list, new, open, save, get or set");
        };
    }

    private Result setDocument(JsonObject a) throws Exception {
        AssemblyGraph parsed;
        try { parsed = AssemblyGraph.JSON.fromJson(JsonParser.parseString(require(a, "graph")), AssemblyGraph.class); }
        catch (RuntimeException e) { throw new IllegalArgumentException("Not graph JSON: " + e.getMessage()); }
        if (parsed == null) throw new IllegalArgumentException("Empty graph");
        parsed.validate();
        return Result.ok(host().call(() -> {
            while (host().leave()) { }
            String e = host().edit("Replace graph", () -> {
                AssemblyGraph root = host().root();
                root.nodes = parsed.nodes;
                root.boxes = parsed.boxes;
                root.output = parsed.output;
                root.layout = parsed.layout;
            });
            if (e != null) throw new IllegalArgumentException(e);
            host().display(host().root().find(host().root().output));
            return "Replaced the graph: " + host().root().nodes.size() + " nodes on the top level.";
        }));
    }

    private Result newAssembly(JsonObject a) throws Exception {
        return Result.ok(host().call(() -> {
            if (host().dirty() && !bool(a, "discard"))
                throw new IllegalStateException("The document has unsaved changes: save first, or pass discard=true");
            String example = str(a, "example");
            if (example == null || example.equalsIgnoreCase("false")) host().newDocument(false);
            else if (example.equalsIgnoreCase("true") || example.equalsIgnoreCase("shelving")) host().newDocument(true);
            else { Examples e = Examples.find(example); host().newDocument(e.title(), e.graph()); }
            return "New assembly: " + host().documentName();
        }));
    }

    private Result listAssemblies() throws Exception {
        Path dir = host().call(() -> host().directory());
        if (dir == null) throw new IllegalStateException("No folder yet");
        JsonArray files = new JsonArray();
        try (var walk = java.nio.file.Files.walk(dir, 6)) {
            walk.filter(p -> p.toString().endsWith(".lasm") && java.nio.file.Files.isRegularFile(p)).limit(500)
                    .forEach(p -> files.add(dir.relativize(p).toString().replace('\\', '/')));
        }
        JsonObject out = new JsonObject();
        out.addProperty("folder", dir.toString());
        out.add("files", files);
        return Result.ok(out);
    }

    private Result openAssembly(JsonObject a) throws Exception {
        String path = require(a, "path");
        return Result.ok(host().call(() -> {
            if (host().dirty() && !bool(a, "discard"))
                throw new IllegalStateException("The document has unsaved changes: save first, or pass discard=true");
            Path dir = host().directory();
            Path target = dir.resolve(path).normalize();
            if (!target.startsWith(dir.normalize())) throw new IllegalArgumentException("Open files inside " + dir);
            host().open(target);
            return "Opened " + host().documentName() + " (" + host().level().nodes.size() + " nodes)";
        }));
    }

    private Result save(JsonObject a) throws Exception {
        String name = str(a, "name");
        return Result.ok(host().call(() -> "Saved " + host().save(name)));
    }

    // ------------------------------------------------------------------ evaluating

    /** A copy of the document to evaluate off the client thread. */
    record Snapshot(AssemblyGraph root, List<String> scope, Path directory, String nodeId, String nodeName) {}

    Snapshot snapshot(String key) throws Exception {
        return host().call(() -> {
            AssemblyGraph g = host().level();
            Node n = key == null ? GraphOps.find(g, host().displayed()) : GraphOps.require(g, key);
            if (n == null) n = g.find(g.output);
            return new Snapshot(host().root().copy(), List.copyOf(host().scope()), host().directory(), n.id, n.name);
        });
    }

    record Evaluated(JsonObject summary, GraphEvaluator.Geometry geometry) {}

    Evaluated evaluate(Snapshot s, boolean detail) {
        long deadline = System.nanoTime() + 60_000_000_000L;
        GraphEvaluator evaluator = new GraphEvaluator(s.root(), host().sources(s.directory()));
        evaluator.cancelWhen(() -> System.nanoTime() > deadline);
        AssemblyGraph g = s.root();
        for (String id : s.scope()) { Node n = g.find(id); evaluator = evaluator.child(n); g = n.assembly; }
        JsonObject o = new JsonObject();
        o.addProperty("node", s.nodeName());
        GraphEvaluator.Geometry geometry = null;
        long start = System.nanoTime();
        try {
            Object value = evaluator.evaluate(s.nodeId());
            o.addProperty("ms", (System.nanoTime() - start) / 1_000_000);
            if (value instanceof GraphEvaluator.Geometry geo) {
                geometry = geo;
                o.addProperty("blocks", geo.blocks.size());
                Box b = geo.bounds();
                o.addProperty("bounds_min", xyz(b.min()));
                o.addProperty("bounds_max", xyz(new Vec3i(b.maxExclusive().x() - 1, b.maxExclusive().y() - 1, b.maxExclusive().z() - 1)));
                o.addProperty("size", xyz(new Vec3i(b.maxExclusive().x() - b.min().x(), b.maxExclusive().y() - b.min().y(), b.maxExclusive().z() - b.min().z())));
                if (geo.overlaps > 0) o.addProperty("overlaps", geo.overlaps);
                if (!geo.overlapPositions.isEmpty()) {
                    JsonArray ops = new JsonArray();
                    geo.overlapPositions.stream().limit(32).forEach(p -> ops.add(p.x() + "," + p.y() + "," + p.z()));
                    o.add("overlap_positions", ops);
                }
                if (!geo.overlapNodes.isEmpty()) {
                    JsonObject on = new JsonObject();
                    geo.overlapNodes.entrySet().stream().limit(16)
                            .forEach(e -> on.addProperty(e.getKey().x() + "," + e.getKey().y() + "," + e.getKey().z(), e.getValue()));
                    o.add("overlap_nodes", on);
                }
                if (!geo.regions.isEmpty()) o.addProperty("regions", geo.regions.size());
                if (!geo.notes.guides.isEmpty()) o.addProperty("guides", geo.notes.guides.size());
                if (!geo.notes.handles.isEmpty()) {
                    JsonArray handles = new JsonArray();
                    geo.notes.handles.stream().limit(40).forEach(h -> {
                        String why = new HandleDrag(s.root(), h).problem();
                        handles.add(h.id + " " + h.kind.name().toLowerCase(Locale.ROOT) + (why == null ? "" : " (disabled: " + why + ")"));
                    });
                    o.add("handles", handles);
                }
                if (!geo.notes.diagnostics.isEmpty()) {
                    JsonArray problems = new JsonArray();
                    Diagnostic.lines(geo, s.root()).stream().limit(40).forEach(problems::add);
                    o.add("problems", problems);
                    o.addProperty("placement_blocked", Diagnostic.blockReason(geo) != null);
                }
                Map<String,Integer> counts = new HashMap<>();
                for (var cell : geo.blocks.values()) counts.merge(cell.state(), 1, Integer::sum);
                JsonObject top = new JsonObject();
                counts.entrySet().stream().sorted(Map.Entry.<String,Integer>comparingByValue().reversed()).limit(8)
                        .forEach(e -> top.addProperty(e.getKey(), e.getValue()));
                o.add("most_used", top);
                if (!geo.groups.isEmpty()) {
                    JsonObject groups = new JsonObject();
                    geo.groups.forEach((k, v) -> groups.addProperty(k, v.size()));
                    o.add("groups", groups);
                }
            } else if (value instanceof Field field) {
                Node n = g.find(s.nodeId());
                var image = Field.Image.sample(field, n.previewX, n.previewY, n.previewZ, n.previewSize);
                geometry = new GraphEvaluator.Geometry();
                geometry.field = image;
                double min = 1, max = 0, sum = 0;
                for (float v : image.values()) { min = Math.min(min, v); max = Math.max(max, v); sum += v; }
                o.addProperty("field", "min " + round(min) + ", max " + round(max) + ", mean " + round(sum / image.values().length)
                        + " over " + image.size() + "x" + image.size() + " blocks at y " + image.y());
            } else if (value instanceof Curve curve) {
                geometry = new GraphEvaluator.Geometry();
                geometry.curves.add(curve);
                o.addProperty("curve", curve.points().size() + " points, length " + round(curve.length()) + (curve.closed() ? ", closed" : ""));
            } else {
                String text = String.valueOf(value);
                o.addProperty("value", text.length() > 2000 ? text.substring(0, 2000) + "..." : text);
            }
        } catch (GraphEvaluator.NodeError e) {
            JsonObject err = new JsonObject();
            Node failing = e.graph == null ? null : e.graph.nodes.stream().filter(n -> n.id.equals(e.nodeId)).findFirst().orElse(null);
            err.addProperty("node", failing == null ? e.nodeId : failing.name + " [" + e.nodeId + "]");
            if (e.socket != null) err.addProperty("socket", e.socket);
            err.addProperty("reason", e.reason);
            o.add("error", err);
        } catch (RuntimeException e) {
            o.addProperty("error", System.nanoTime() > deadline ? "Evaluation took over 60 s and was stopped" : String.valueOf(e.getMessage()));
        }
        JsonObject stats = new JsonObject();
        AssemblyGraph level = g;
        evaluator.stats().forEach((id, st) -> {
            Node n = level.nodes.stream().filter(x -> x.id.equals(id)).findFirst().orElse(null);
            if (n == null || stats.size() >= 60) return;
            stats.addProperty(n.name, (st.geometry() ? st.blocks() + " blocks, " : st.points() > 0 ? st.points() + " points, " : "")
                    + round(st.nanos() / 1e6) + " ms");
        });
        if (detail && !stats.isEmpty()) o.add("per_node", stats);
        JsonObject printed = new JsonObject();
        for (Node n : level.nodes) if (n.op == Op.PYTHON && evaluator.stats().containsKey(n.id) && !PythonNode.printed(n.id).isEmpty()) {
            String text = PythonNode.printed(n.id);
            printed.addProperty(n.name, text.length() > 4000 ? text.substring(0, 4000) + "..." : text);
        }
        if (!printed.isEmpty()) o.add("python_output", printed);
        return new Evaluated(o, geometry);
    }

    private Result preview(JsonObject a) throws Exception {
        Snapshot s = snapshot(str(a, "node"));
        Evaluated e = evaluate(s, bool(a, "detail"));
        if (e.geometry() == null) return e.summary().has("error") ? Result.fail(flat(e.summary())) : Result.ok(flat(e.summary()));
        if (!a.has("views")) return Result.ok(flat(e.summary()));
        int size = a.has("size") ? a.get("size").getAsInt() : 384;
        List<String> views = strings(a, "views");
        List<byte[]> images = new ArrayList<>();
        for (String v : views.subList(0, Math.min(views.size(), 4))) {
            PreviewImage.View view;
            try { view = PreviewImage.View.valueOf(v.trim().toUpperCase(Locale.ROOT)); }
            catch (IllegalArgumentException x) { throw new IllegalArgumentException("Unknown view " + v + "; use " + Arrays.toString(PreviewImage.View.values())); }
            images.add(PreviewImage.render(e.geometry(), view, Math.clamp(size, 128, 1024)));
        }
        return new Result(flat(e.summary()) + "\nimages: " + String.join(", ", views) + " (iso_se looks from south-east: +X right-down, +Z left-down)", false, images);
    }

    private Result inspectBlocks(JsonObject a) throws Exception {
        Snapshot s = snapshot(str(a, "node"));
        Evaluated e = evaluate(s, false);
        GraphEvaluator.Geometry geo = e.geometry();
        if (geo == null || geo.blocks.isEmpty()) return Result.ok(flat(e.summary()));
        int limit = a.has("limit") ? Math.clamp(a.get("limit").getAsInt(), 1, 5000) : 400;
        StringBuilder out = new StringBuilder();
        out.append(flat(e.summary())).append('\n');
        if (a.has("box")) {
            JsonArray box = a.getAsJsonArray("box");
            if (box.size() != 6) throw new IllegalArgumentException("box is [minX,minY,minZ,maxX,maxY,maxZ]");
            int[] b = new int[6];
            for (int i = 0; i < 6; i++) b[i] = box.get(i).getAsInt();
            int listed = 0;
            List<Vec3i> sorted = new ArrayList<>(geo.blocks.keySet());
            sorted.sort(Comparator.comparingInt(Vec3i::y).thenComparingInt(Vec3i::z).thenComparingInt(Vec3i::x));
            for (Vec3i p : sorted) {
                if (p.x() < b[0] || p.y() < b[1] || p.z() < b[2] || p.x() > b[3] || p.y() > b[4] || p.z() > b[5]) continue;
                if (listed++ >= limit) { out.append("... more blocks, raise limit or shrink the box\n"); break; }
                out.append(p.x()).append(' ').append(p.y()).append(' ').append(p.z()).append(' ').append(geo.blocks.get(p).state()).append('\n');
            }
            if (listed == 0) out.append("No blocks in that box.\n");
            return Result.ok(out.toString());
        }
        Box bounds = geo.bounds();
        int y = a.has("y") ? a.get("y").getAsInt() : bounds.min().y();
        int x0 = bounds.min().x(), z0 = bounds.min().z();
        int w = Math.min(160, bounds.maxExclusive().x() - x0), d = Math.min(160, bounds.maxExclusive().z() - z0);
        Map<String,Character> legend = new LinkedHashMap<>();
        String symbols = "#ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789%&*+=$";
        out.append("Layer y=").append(y).append(", x ").append(x0).append("..").append(x0 + w - 1)
                .append(" left to right, z ").append(z0).append("..").append(z0 + d - 1).append(" top to bottom (north up). '.' is empty.\n");
        for (int z = z0; z < z0 + d; z++) {
            for (int x = x0; x < x0 + w; x++) {
                var cell = geo.blocks.get(new Vec3i(x, y, z));
                if (cell == null) { out.append('.'); continue; }
                Character c = legend.get(cell.state());
                if (c == null) {
                    c = legend.size() < symbols.length() ? symbols.charAt(legend.size()) : '?';
                    legend.put(cell.state(), c);
                }
                out.append(c);
            }
            out.append('\n');
        }
        out.append("Legend:\n");
        legend.forEach((state, c) -> out.append(c).append(" = ").append(state).append('\n'));
        if (legend.isEmpty()) out.append("(no blocks on this layer; layers ").append(bounds.min().y()).append("..").append(bounds.maxExclusive().y() - 1).append(")\n");
        return Result.ok(out.toString());
    }

    // ------------------------------------------------------------------ helpers

    private static String xyz(Vec3i v) { return v.x() + ", " + v.y() + ", " + v.z(); }
    private static double round(double v) { return Math.round(v * 1000) / 1000.0; }

    private static String str(JsonObject a, String key) {
        return a.has(key) && !a.get(key).isJsonNull() ? a.get(key).getAsString() : null;
    }

    private static String require(JsonObject a, String key) {
        String v = str(a, key);
        if (v == null || v.isBlank()) throw new IllegalArgumentException(key + " is required");
        return v;
    }

    private static boolean bool(JsonObject a, String key) {
        return a.has(key) && !a.get(key).isJsonNull() && a.get(key).getAsBoolean();
    }

    private static List<String> strings(JsonObject a, String key) {
        if (!a.has(key) || !a.get(key).isJsonArray()) throw new IllegalArgumentException(key + " must be a list");
        List<String> out = new ArrayList<>();
        for (JsonElement e : a.getAsJsonArray(key)) out.add(e.getAsString());
        return out;
    }

    private record Prop(String name, JsonObject schema, boolean required) {}

    private static JsonObject schema(Prop... props) {
        JsonObject s = new JsonObject(), p = new JsonObject();
        JsonArray required = new JsonArray();
        s.addProperty("type", "object");
        for (Prop prop : props) {
            p.add(prop.name(), prop.schema());
            if (prop.required()) required.add(prop.name());
        }
        s.add("properties", p);
        if (!required.isEmpty()) s.add("required", required);
        return s;
    }

    private static Prop prop(String name, String type, String description, boolean required) {
        JsonObject o = new JsonObject();
        o.addProperty("type", type);
        o.addProperty("description", description);
        return new Prop(name, o, required);
    }

    private static Prop str(String name, String description, boolean required) { return prop(name, "string", description, required); }
    private static Prop num(String name, String description, boolean required) { return prop(name, "number", description, required); }
    private static Prop bool(String name, String description, boolean required) { return prop(name, "boolean", description, required); }
    private static Prop obj(String name, String description, boolean required) { return prop(name, "object", description, required); }
    private static Prop arr(String name, String description, boolean required) {
        Prop p = prop(name, "array", description, required);
        JsonObject items = new JsonObject();
        items.addProperty("type", name.equals("box") ? "number" : "string");
        p.schema().add("items", items);
        return p;
    }
}
