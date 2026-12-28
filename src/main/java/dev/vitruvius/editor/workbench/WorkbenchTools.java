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
        default java.util.concurrent.CompletableFuture<byte[]> render(GraphEvaluator.Geometry g, String view, int size) {
            return java.util.concurrent.CompletableFuture.completedFuture(
                    PreviewImage.render(g, PreviewImage.View.valueOf(view.toUpperCase(Locale.ROOT)),size));
        }
        default String selectedNode() { return displayed(); }
        /** Saves under {@code name} in the document's folder (null: the open file); returns the path. */
        Path save(String name) throws Exception;
        /** Saves under {@code name} in the document's folder, replacing an existing file only when {@code overwrite} is true. */
        default Path save(String name, boolean overwrite) throws Exception { return save(name); }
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
            (it can make, set, wire and delete many nodes and returns a text summary). Read new issues, then inspect by ID only if needed. Use preview with views or \
            run_script image=true only when you must see it; inspect_blocks gives exact blocks as text. Blocks, Y up.""";

    private final Inspection inspection = new Inspection();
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
                + "change. Example: a = block block=minecraft:stone; output a. Use list_node_types type=script for syntax.",
                schema(str("script", "The script", true), bool("detail","Full log and summary",false), bool("evaluate", "Evaluate and summarize the result; default true", false),
                        bool("image", "Also render an isometric PNG (costs many tokens); default false", false),
                        bool("replace", "Clear the open level first, replacing it in one undo step; default false", false)),
                this::runScript));
        server.add(new Tool("inspect","Spatial checks and close-ups. Text by default. See docs/inspection.md.",
                schema(str("target","displayed, selection, node:name, group:name, issue:ID[,ID...], last_edit or player",false),
                        str("mode","diagnostics, groups, query, slice, profile, diff, semantic, render, rules, add_rule, clear_rules",false),
                        obj("rule","{check:continuity|connectivity|interior|clearance|intersection|orientation|symmetry|floating|overlaps,group?,other?,min?,max?,facing?}",false),
                        arr("box","Inclusive [x0,y0,z0,x1,y1,z1]",false),str("axis","Slice normal x/y/z",false),
                        num("at","Slice coordinate",false),num("offset","Skip findings or runs",false),
                        arr("views","1-4 presets or yaw,pitch in degrees",false),num("size","Sheet pixels, default 384",false),
                        str("if_same","Prior image ID to suppress unchanged PNG",false),
                        str("color","material, overlaps, groups, diff",false)),this::inspect));
        server.add(new Tool("preview", "Evaluates a node (default: the displayed one): text summary with block count, bounds, "
                + "most used blocks, errors pinned to the failing node. Images only when 'views' is given (they cost many tokens).",
                schema(str("node", "Node ID or name; default the displayed node", false),
                        arr("views", "Render these as PNG: iso_se, iso_sw, iso_nw, iso_ne, top, bottom, front, side", false),
                        num("size", "Longer image side in pixels, 128..1024; default 384", false),
                        bool("detail", "Add time and blocks per node", false),
                        arr("box","Inclusive XYZ crop",false),
                        num("clip_y", "Cutaway max Y (inclusive)", false),
                        num("min_y", "Cutaway min Y (inclusive)", false),
                        num("max_y", "Cutaway max Y (inclusive)", false)), this::preview));
        server.add(new Tool("inspect_blocks", "Exact blocks a node makes: Y layer map (layer), block list (box), sub-volume summary (bounds), or counts (counts).",
                schema(str("node", "Node ID or name; default the displayed node", false),
                        str("mode", "layer, box, bounds or counts; default layer unless box or min/max given", false),
                        num("y", "Layer to map; default the lowest layer", false),
                        arr("box", "Sub-volume [minX,minY,minZ,maxX,maxY,maxZ]", false),
                        arr("min", "Sub-volume min [x,y,z]", false),
                        arr("max", "Sub-volume max [x,y,z]", false),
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
        server.add(new Tool("document", "Documents: action show (open the workbench so the player can watch), list (.lasm/.vgs files), "
                + "new, open, save, get (whole graph JSON, large) or set (replace the graph with JSON).",
                schema(str("action", "show, list, new, open, save, get or set", true),
                        str("path", "open: file as list gives it", false),
                        str("name", "save: file name without .lasm; needed when never saved", false),
                        str("graph", "set: graph JSON", false),
                        str("example", "new: start from an example: ice_pipe, tower, wall, tree (viewport handles and validation) or shelving", false),
                        bool("discard", "new/open: throw away unsaved changes", false),
                        bool("overwrite", "save: replace existing .lasm; default false", false)), this::document));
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
        if ("script".equalsIgnoreCase(type)) return Result.ok(SCRIPT_HELP);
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

    private synchronized Result runScript(JsonObject a) throws Exception {
        String script = require(a, "script");
        boolean replace = bool(a, "replace");
        GraphScript.Outcome[] outcome = new GraphScript.Outcome[1];
        String error = host().call(() -> {
            String e = host().edit(replace ? "Replace from script" : "Script", () -> {
                if (replace) {
                    outcome[0] = VgsReload.replaceLevel(host().level(), script);
                } else {
                    outcome[0] = GraphScript.run(host().level(), script);
                    if (outcome[0].arrange()) GraphEdits.arrangeAll(host().level());
                    host().root().copy().validate();
                }
            });
            if (e == null) {
                if (outcome[0].display() != null) host().display(host().level().find(outcome[0].display()));
                else if (replace && host().level().output != null) host().display(host().level().find(host().level().output));
            }
            return e;
        });
        if (error != null) return Result.fail(error + "\nNothing was changed.");
        StringBuilder out = new StringBuilder("OK: ").append(String.join("; ", outcome[0].log()));
        if (hasVal(a, "evaluate") && !a.get("evaluate").getAsBoolean()) return Result.ok(out.toString());
        Snapshot snap=snapshot(null);
        Evaluated e = evaluate(snap, false);
        if (e.geometry()!=null && e.summary().has("blocks")) {
            String changes=inspection.update(host().call(()->host().root()),snap,e.geometry(),true);
            if (!bool(a,"detail")) {
                if (out.length()>240) out=new StringBuilder("OK: "+outcome[0].log().size()+" operations");
                for (String key:List.of("most_used","groups","ms","handles","size")) e.summary().remove(key);
            }
            out.append('\n').append(changes);
        }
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
            walk.filter(p -> VgsReload.isAssemblyFile(p) && java.nio.file.Files.isRegularFile(p))
                    .map(p -> dir.relativize(p).toString().replace('\\', '/'))
                    .sorted(String.CASE_INSENSITIVE_ORDER)
                    .limit(500)
                    .forEach(files::add);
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
        boolean overwrite = bool(a, "overwrite");
        return Result.ok(host().call(() -> "Saved " + host().save(name, overwrite)));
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
            GraphEvaluator target=evaluator;
            Object value = ScopedValue.where(GraphEvaluator.INSPECT,true).call(()->target.evaluate(s.nodeId()));
            o.addProperty("ms", (System.nanoTime() - start) / 1_000_000);
            if (value instanceof GraphEvaluator.Geometry geo) {
                geometry = geo;
                o.addProperty("blocks", geo.blocks.size());
                if (!geo.blocks.isEmpty() || !geo.regions.isEmpty() || geo.field != null) {
                    Box b = geo.bounds();
                    o.addProperty("bounds_min", xyz(b.min()));
                    o.addProperty("bounds_max", xyz(new Vec3i(b.maxExclusive().x() - 1, b.maxExclusive().y() - 1, b.maxExclusive().z() - 1)));
                    o.addProperty("size", xyz(new Vec3i(b.maxExclusive().x() - b.min().x(), b.maxExclusive().y() - b.min().y(), b.maxExclusive().z() - b.min().z())));
                }
                if (geo.overlaps > 0) o.addProperty("overlaps", geo.overlaps);
                if ((detail || geo.overlapPositions.size()<=3) && !geo.overlapPositions.isEmpty()) {
                    JsonArray ops = new JsonArray();
                    geo.overlapPositions.stream().limit(32).forEach(p -> ops.add(p.x() + "," + p.y() + "," + p.z()));
                    o.add("overlap_positions", ops);
                }
                if ((detail || geo.overlapNodes.size()<=3) && !geo.overlapNodes.isEmpty()) {
                    JsonObject on = new JsonObject();
                    geo.overlapNodes.entrySet().stream().limit(16)
                            .forEach(e -> on.addProperty(e.getKey().x() + "," + e.getKey().y() + "," + e.getKey().z(), e.getValue()));
                    o.add("overlap_nodes", on);
                }
                if (!geo.regions.isEmpty()) o.addProperty("regions", geo.regions.size());
                if (!geo.notes.guides.isEmpty()) o.addProperty("guides", geo.notes.guides.size());
                if (!geo.notes.handles.isEmpty()) {
                    JsonArray handles = new JsonArray();
                    geo.notes.handles.stream().limit(detail?40:4).forEach(h -> {
                        String why = new HandleDrag(s.root(), h).problem();
                        handles.add(h.id + " " + h.kind.name().toLowerCase(Locale.ROOT) + (why == null ? "" : " (disabled: " + why + ")"));
                    });
                    o.add("handles", handles);
                }
                if (!geo.notes.diagnostics.isEmpty()) {
                    JsonArray problems = new JsonArray();
                    Diagnostic.lines(geo, s.root()).stream().distinct().limit(detail?40:5).forEach(problems::add);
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

    private static Box clip(JsonObject a) {
        if (!hasVal(a,"box")) return null;
        int[] v=intArray(a,"box",6);
        Vec3i lo=new Vec3i(v[0],v[1],v[2]), hi=new Vec3i(v[3],v[4],v[5]);
        for (int i=0;i<3;i++) if (lo.get(i)>hi.get(i) || hi.get(i)==Integer.MAX_VALUE)
            throw new IllegalArgumentException("Invalid inclusive box");
        return new Box(lo,hi.add(GeometryAnalyzer.ONE));
    }

    private static GeometryAnalyzer.Rule rule(JsonObject a) {
        if (!hasVal(a,"rule")) throw new IllegalArgumentException("rule is required");
        JsonObject r=a.getAsJsonObject("rule");
        return new GeometryAnalyzer.Rule(require(r,"check"),str(r,"group"),str(r,"other"),
                hasVal(r,"min")?intVal(r,"min"):3,hasVal(r,"max")?r.get("max").getAsDouble():0.1,str(r,"facing"));
    }

    private static String automaticView(GeometryAnalyzer.Issue finding) {
        return finding.kind().startsWith("floating")?"side":finding.kind().startsWith("overlap")?"iso_se":"top";
    }

    private synchronized Result inspect(JsonObject a) throws Exception {
        String target=Objects.requireNonNullElse(str(a,"target"),"displayed");
        boolean issue=target.startsWith("issue:");
        String mode=Objects.requireNonNullElse(str(a,"mode"),issue || target.equals("player") || hasVal(a,"views")?"render":"diagnostics");
        if (mode.equals("rules")) return host().call(()->Result.ok(AssemblyGraph.JSON.toJson(
                Objects.requireNonNullElse(host().level().inspectionRules,List.of()))));
        if (mode.equals("add_rule") || mode.equals("clear_rules")) {
            GeometryAnalyzer.Rule setting=mode.equals("add_rule")?rule(a):null;
            String error=host().call(()->host().edit("Inspection rules",()->{
                AssemblyGraph g=host().level();
                if (setting==null) g.inspectionRules=null;
                else {
                    if (g.inspectionRules==null) g.inspectionRules=new ArrayList<>();
                    if (g.inspectionRules.size()>=16) throw new IllegalArgumentException("Maximum 16 rules per level");
                    if (!g.inspectionRules.contains(setting)) g.inspectionRules.add(setting);
                }
            }));
            return error==null?Result.ok("OK"):Result.fail(error);
        }
        String node=target.startsWith("node:")?target.substring(5):target.equals("selection")?host().call(()->host().selectedNode()):null;
        if (node==null && !issue && !target.startsWith("group:") && !Set.of("displayed","last_edit","player").contains(target))
            return Result.fail("Unknown target "+target);
        Snapshot s=snapshot(node);
        Evaluated e=evaluate(s,false);
        GraphEvaluator.Geometry g=e.geometry();
        if (g==null || !e.summary().has("blocks")) return Result.fail(flat(e.summary()));
        Inspection state=node==null?inspection:new Inspection();
        state.update(host().call(()->host().root()),s,g,false);
        int offset=Math.clamp(Objects.requireNonNullElse(optInt(a,"offset"),0),0,10000000);
        Box b=clip(a);
        String preset=target.equals("player")?"player":"iso_se";
        Box focus=null;
        if (issue && target.contains(",")) {
            String[] ids=target.substring(6).split(",",-1);
            if (ids.length>4 || !mode.equals("render") || hasVal(a,"views") || b!=null || hasVal(a,"color"))
                return Result.fail("Use 2-4 issue IDs in render mode with automatic views and crops");
            int tile=Math.clamp(Objects.requireNonNullElse(optInt(a,"size"),512),256,1536)/2;
            List<byte[]> images=new ArrayList<>();
            List<String> labels=new ArrayList<>();
            for (String id:ids) {
                var finding=state.issues.get(Integer.parseInt(id.trim()));
                if (finding==null) return Result.fail("Issue no longer active. Run inspect.");
                String view=automaticView(finding);
                var region=Inspection.crop(g,GeometryAnalyzer.expand(finding.box(),3));
                images.add(host().call(()->host().render(region,view,tile)).get(30,java.util.concurrent.TimeUnit.SECONDS));
                labels.add("#"+id+" "+view);
            }
            return imageResult(a,String.join(", ",labels),InspectionImages.sheet(images,labels,tile));
        }
        if (issue) {
            var finding=state.issues.get(Integer.parseInt(target.substring(6)));
            if (finding==null) return Result.fail("Issue no longer active. Run inspect.");
            focus=GeometryAnalyzer.expand(finding.box(),3);
            preset=automaticView(finding);
        } else if (target.startsWith("group:")) {
            Set<Vec3i> group=g.groups.get(target.substring(6));
            if (group==null || group.isEmpty()) return Result.fail("Unknown or empty group");
            focus=GeometryAnalyzer.box(group);
        } else if (target.equals("last_edit")) {
            if (state.delta==null || state.delta.box()==null) return Result.fail("No changed blocks since baseline");
            focus=GeometryAnalyzer.expand(state.delta.box(),1);
        }
        if (focus!=null) b=b==null?focus:focus.intersect(b).orElseThrow(()->new IllegalArgumentException("Crop misses target"));
        switch (mode) {
            case "diagnostics": return Result.ok(state.list(b,offset));
            case "groups": {
                StringJoiner rows=new StringJoiner("\n");
                g.groups.entrySet().stream().skip(offset).limit(20).forEach(entry->rows.add(entry.getKey()+" "+entry.getValue().size()
                        +" "+GeometryAnalyzer.bounds(GeometryAnalyzer.box(entry.getValue()))));
                return Result.ok("groups="+g.groups.size()+"\n"+rows);
            }
            case "query": return Result.ok(rule(a).report(g,b,List.copyOf(state.issues.values())));
            case "diff": return state.previous==null?Result.fail("No prior evaluation"):
                    Result.ok(b==null?state.delta.toString():"outside "+GeometryAnalyzer.diff(state.previous,g,b));
            case "slice","profile": return Result.ok(Inspection.slice(g,b,Objects.requireNonNullElse(str(a,"axis"),
                    mode.equals("profile")?"z":"y"),optInt(a,"at"),offset));
            case "semantic","render": break;
            default: return Result.fail("Unknown mode "+mode);
        }
        int size=Math.clamp(Objects.requireNonNullElse(optInt(a,"size"),384),128,1536);
        List<String> views=hasVal(a,"views")?strings(a,"views"):List.of(preset);
        if (views.isEmpty() || views.size()>4) return Result.fail("Provide 1 to 4 views");
        String color=Objects.requireNonNullElse(str(a,"color"),"material");
        boolean semantic=mode.equals("semantic") || !color.equals("material");
        GraphEvaluator.Geometry crop=Inspection.crop(g,b);
        if (crop.blocks.isEmpty() && !color.equals("diff")) return Result.fail("Empty crop");
        int tile=views.size()==1?size:size/2;
        List<byte[]> images=new ArrayList<>();
        String legend="";
        if (semantic) {
            var painted=InspectionImages.colors(state,crop,b,color);
            legend=painted.legend();
            var shaped=PreviewImage.shapes(crop,painted.colors());
            for (String view:views) images.add(PreviewImage.renderColors(shaped,PreviewImage.View.valueOf(view.toUpperCase(Locale.ROOT)),tile));
        } else {
            for (String view:views) images.add(host().call(()->host().render(crop,view,tile)).get(30,java.util.concurrent.TimeUnit.SECONDS));
        }
        return imageResult(a,String.join(", ",views)+" "+GeometryAnalyzer.bounds(b==null?crop.bounds():b)+legend,
                InspectionImages.sheet(images,views,tile));
    }

    private static Result imageResult(JsonObject args,String label,byte[] image) throws Exception {
        byte[] digest=java.security.MessageDigest.getInstance("SHA-256").digest(image);
        String id=HexFormat.of().formatHex(digest,0,8);
        if (id.equals(str(args,"if_same"))) return Result.ok(label+" unchanged "+id);
        return new Result(label+" image="+id,false,List.of(image));
    }

    private Result preview(JsonObject a) throws Exception {
        Snapshot s = snapshot(str(a, "node"));
        Evaluated e = evaluate(s, bool(a, "detail"));
        if (e.geometry() == null) return e.summary().has("error") ? Result.fail(flat(e.summary())) : Result.ok(flat(e.summary()));
        if (!hasVal(a, "views")) return Result.ok(flat(e.summary()));
        List<String> views = strings(a, "views");
        if (views.isEmpty()) return Result.ok(flat(e.summary()));
        int size = hasVal(a, "size") ? intVal(a, "size") : 384;
        PreviewImage.Options opts = new PreviewImage.Options(optInt(a, "min_y"), optInt(a, "max_y"), optInt(a, "clip_y"), true);
        List<byte[]> images = new ArrayList<>();
        for (String v : views.subList(0, Math.min(views.size(), 4))) {
            PreviewImage.View view;
            try { view = PreviewImage.View.valueOf(v.trim().toUpperCase(Locale.ROOT)); }
            catch (IllegalArgumentException x) { throw new IllegalArgumentException("Unknown view " + v + "; use " + Arrays.toString(PreviewImage.View.values())); }
            images.add(PreviewImage.render(Inspection.crop(e.geometry(),clip(a)), view, Math.clamp(size, 128, 1024), opts));
        }
        return new Result(flat(e.summary()) + "\nimages: " + String.join(", ", views) + " (iso_se looks from south-east: +X right-down, +Z left-down)", false, images);
    }

    private record SubBox(Vec3i min, Vec3i max) {
        boolean contains(Vec3i p) {
            return p.x() >= min.x() && p.x() <= max.x()
                    && p.y() >= min.y() && p.y() <= max.y()
                    && p.z() >= min.z() && p.z() <= max.z();
        }
        static SubBox normalized(Vec3i a, Vec3i b) {
            return new SubBox(
                    new Vec3i(Math.min(a.x(), b.x()), Math.min(a.y(), b.y()), Math.min(a.z(), b.z())),
                    new Vec3i(Math.max(a.x(), b.x()), Math.max(a.y(), b.y()), Math.max(a.z(), b.z())));
        }
    }

    private Result inspectBlocks(JsonObject a) throws Exception {
        String rawMode = str(a, "mode");
        String mode;
        boolean hasBox = hasVal(a, "box"), hasMin = hasVal(a, "min"), hasMax = hasVal(a, "max");
        if (hasBox && (hasMin || hasMax)) throw new IllegalArgumentException("Use box or min/max, not both");
        if (rawMode != null && !rawMode.isBlank()) {
            mode = rawMode.trim().toLowerCase(Locale.ROOT);
            if (!Set.of("layer", "box", "bounds", "counts").contains(mode))
                throw new IllegalArgumentException("Unknown mode '" + rawMode + "'; use layer, box, bounds, or counts");
        } else {
            mode = (hasBox || hasMin || hasMax) ? "box" : "layer";
        }
        int[] rawBox = hasBox ? intArray(a, "box", 6) : null;
        int[] rawMin = hasMin ? intArray(a, "min", 3) : null;
        int[] rawMax = hasMax ? intArray(a, "max", 3) : null;
        int limit = hasVal(a, "limit") ? Math.clamp(intVal(a, "limit"), 1, 5000) : 400;
        Integer requestedY = optInt(a, "y");

        Snapshot s = snapshot(str(a, "node"));
        Evaluated e = evaluate(s, true);
        e.summary().remove("per_node");
        GraphEvaluator.Geometry geo = e.geometry();
        if (geo == null) return Result.ok(flat(e.summary()));

        SubBox scope = resolveScope(geo, rawBox, rawMin, rawMax);
        if (mode.equals("bounds") || mode.equals("counts")) {
            return Result.ok(flat(inspectSummary(s.nodeName(), geo, mode, scope, limit)));
        }
        if (geo.blocks.isEmpty() && scope == null) return Result.ok(flat(e.summary()));

        if (mode.equals("box")) {
            SubBox box;
            if (scope != null) box = scope;
            else {
                Box b = geo.bounds();
                box = new SubBox(b.min(), new Vec3i(b.maxExclusive().x() - 1, b.maxExclusive().y() - 1, b.maxExclusive().z() - 1));
            }
            List<Vec3i> sorted = new ArrayList<>();
            for (Vec3i p : geo.blocks.keySet()) {
                if (!box.contains(p)) continue;
                if (requestedY != null && p.y() != requestedY) continue;
                sorted.add(p);
            }
            sorted.sort(Comparator.comparingInt(Vec3i::y).thenComparingInt(Vec3i::z).thenComparingInt(Vec3i::x));
            StringBuilder out = new StringBuilder();
            if (scope != null) {
                out.append("node=").append(s.nodeName())
                        .append(", scope_min=").append(xyz(box.min()))
                        .append(", scope_max=").append(xyz(box.max()))
                        .append(", blocks=").append(sorted.size()).append('\n');
            } else {
                out.append(flat(e.summary())).append('\n');
            }
            int listed = 0;
            for (Vec3i p : sorted) {
                if (listed++ >= limit) { out.append("... more blocks, raise limit or shrink the box\n"); break; }
                out.append(p.x()).append(' ').append(p.y()).append(' ').append(p.z()).append(' ').append(geo.blocks.get(p).state()).append('\n');
            }
            if (listed == 0) out.append("No blocks in that box.\n");
            return Result.ok(out.toString());
        }

        // mode == "layer"
        Box bounds = geo.blocks.isEmpty() ? null : geo.bounds();
        int y = requestedY != null ? requestedY : (scope != null ? scope.min().y() : bounds.min().y());
        int x0 = scope != null ? scope.min().x() : bounds.min().x();
        int z0 = scope != null ? scope.min().z() : bounds.min().z();
        int w = scope != null ? Math.min(160, scope.max().x() - x0 + 1) : Math.min(160, bounds.maxExclusive().x() - x0);
        int d = scope != null ? Math.min(160, scope.max().z() - z0 + 1) : Math.min(160, bounds.maxExclusive().z() - z0);
        StringBuilder out = new StringBuilder();
        if (scope != null) {
            int scopedBlocks = 0;
            for (Vec3i p : geo.blocks.keySet()) if (scope.contains(p)) scopedBlocks++;
            out.append("node=").append(s.nodeName())
                    .append(", scope_min=").append(xyz(scope.min()))
                    .append(", scope_max=").append(xyz(scope.max()))
                    .append(", blocks=").append(scopedBlocks).append('\n');
        } else {
            out.append(flat(e.summary())).append('\n');
        }
        Map<String,Character> legend = new LinkedHashMap<>();
        String symbols = "#ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789%&*+=$";
        out.append("Layer y=").append(y).append(", x ").append(x0).append("..").append(x0 + w - 1)
                .append(" left to right, z ").append(z0).append("..").append(z0 + d - 1).append(" top to bottom (north up). '.' is empty.\n");
        boolean yInScope = scope == null || (y >= scope.min().y() && y <= scope.max().y());
        if (yInScope) {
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
        }
        out.append("Legend:\n");
        legend.forEach((state, c) -> out.append(c).append(" = ").append(state).append('\n'));
        if (legend.isEmpty()) {
            int loY = scope != null ? scope.min().y() : bounds.min().y();
            int hiY = scope != null ? scope.max().y() : bounds.maxExclusive().y() - 1;
            out.append("(no blocks on this layer; layers ").append(loY).append("..").append(hiY).append(")\n");
        }
        return Result.ok(out.toString());
    }

    private static SubBox resolveScope(GraphEvaluator.Geometry geo, int[] rawBox, int[] rawMin, int[] rawMax) {
        if (rawBox != null) {
            return SubBox.normalized(new Vec3i(rawBox[0], rawBox[1], rawBox[2]), new Vec3i(rawBox[3], rawBox[4], rawBox[5]));
        }
        if (rawMin == null && rawMax == null) return null;
        Box b = (!geo.blocks.isEmpty() || !geo.regions.isEmpty() || geo.field != null) ? geo.bounds() : null;
        Vec3i lo = rawMin != null ? new Vec3i(rawMin[0], rawMin[1], rawMin[2])
                : b != null ? b.min() : new Vec3i(Integer.MIN_VALUE / 2, Integer.MIN_VALUE / 2, Integer.MIN_VALUE / 2);
        Vec3i hi = rawMax != null ? new Vec3i(rawMax[0], rawMax[1], rawMax[2])
                : b != null ? new Vec3i(b.maxExclusive().x() - 1, b.maxExclusive().y() - 1, b.maxExclusive().z() - 1)
                : new Vec3i(Integer.MAX_VALUE / 2, Integer.MAX_VALUE / 2, Integer.MAX_VALUE / 2);
        return SubBox.normalized(lo, hi);
    }

    private static JsonObject inspectSummary(String nodeName, GraphEvaluator.Geometry geo, String mode, SubBox scope, int limit) {
        int count = 0;
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        Map<String, Integer> counts = new HashMap<>();
        Map<Integer, Integer> yCounts = new TreeMap<>();
        for (var entry : geo.blocks.entrySet()) {
            Vec3i p = entry.getKey();
            if (scope != null && !scope.contains(p)) continue;
            count++;
            minX = Math.min(minX, p.x()); minY = Math.min(minY, p.y()); minZ = Math.min(minZ, p.z());
            maxX = Math.max(maxX, p.x()); maxY = Math.max(maxY, p.y()); maxZ = Math.max(maxZ, p.z());
            counts.merge(entry.getValue().state(), 1, Integer::sum);
            yCounts.merge(p.y(), 1, Integer::sum);
        }
        JsonObject o = new JsonObject();
        o.addProperty("node", nodeName);
        o.addProperty("mode", mode);
        if (scope != null) {
            o.addProperty("scope_min", xyz(scope.min()));
            o.addProperty("scope_max", xyz(scope.max()));
        }
        o.addProperty("blocks", count);
        if (count > 0) {
            o.addProperty("bounds_min", xyz(new Vec3i(minX, minY, minZ)));
            o.addProperty("bounds_max", xyz(new Vec3i(maxX, maxY, maxZ)));
            o.addProperty("size", xyz(new Vec3i(maxX - minX + 1, maxY - minY + 1, maxZ - minZ + 1)));
            o.addProperty("y_range", minY + ".." + maxY);
            o.addProperty("occupied_layers", yCounts.size());
        }
        o.addProperty("unique_blocks", counts.size());
        if (!counts.isEmpty()) {
            JsonObject palette = new JsonObject();
            int cap = mode.equals("counts") ? limit : Math.min(limit, 32);
            counts.entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry::getKey))
                    .limit(cap)
                    .forEach(en -> palette.addProperty(en.getKey(), en.getValue()));
            o.add(mode.equals("counts") ? "counts" : "palette", palette);
        }
        if (mode.equals("counts") && !yCounts.isEmpty()) {
            JsonObject perY = new JsonObject();
            yCounts.forEach((yy, cnt) -> perY.addProperty(Integer.toString(yy), cnt));
            o.add("y_counts", perY);
        }
        if (!geo.groups.isEmpty()) {
            JsonObject groups = new JsonObject();
            geo.groups.forEach((k, positions) -> {
                int inGroup = 0;
                for (Vec3i p : positions) {
                    if ((scope == null || scope.contains(p)) && geo.blocks.containsKey(p)) inGroup++;
                }
                if (inGroup > 0) groups.addProperty(k, inGroup);
            });
            if (!groups.isEmpty()) o.add("groups", groups);
        }
        if (!geo.regions.isEmpty()) {
            if (scope == null) o.addProperty("regions", geo.regions.size());
            else {
                Box sb = new Box(scope.min(), new Vec3i(scope.max().x() + 1, scope.max().y() + 1, scope.max().z() + 1));
                long regCount = geo.regions.stream().filter(r -> r.box().intersect(sb).isPresent()).count();
                if (regCount > 0) o.addProperty("regions", regCount);
            }
        }
        if (scope == null) {
            o.addProperty("overlaps", geo.overlaps);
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
        } else if (geo.overlaps == 0) {
            o.addProperty("overlaps", 0);
        } else {
            List<Vec3i> scopedOverlaps = new ArrayList<>();
            boolean indexed=geo.collisions!=null && !geo.collisions.isEmpty();
            int events=0;
            for (Vec3i p : indexed?geo.collisions.keySet():geo.overlapPositions) {
                if (!scope.contains(p)) continue;
                events+=indexed?geo.collisions.get(p):1;
                if (scopedOverlaps.size()<32) scopedOverlaps.add(p);
            }
            o.addProperty("overlaps", events);
            if (!indexed && geo.overlapPositions.size() >= GraphEvaluator.Geometry.MAX_OVERLAP_POSITIONS) {
                o.addProperty("overlap_positions_capped", true);
            }
            if (geo.overlaps != events) {
                o.addProperty("geometry_overlaps", geo.overlaps);
            }
            if (!scopedOverlaps.isEmpty()) {
                JsonArray ops = new JsonArray();
                scopedOverlaps.stream().limit(32).forEach(p -> ops.add(p.x() + "," + p.y() + "," + p.z()));
                o.add("overlap_positions", ops);
                JsonObject on = new JsonObject();
                for (Vec3i p : scopedOverlaps) {
                    String who = indexed?geo.sourcesAtCollision.get(p):geo.overlapNodes.get(p);
                    if (who != null) {
                        on.addProperty(p.x() + "," + p.y() + "," + p.z(), who);
                        if (on.size() >= 16) break;
                    }
                }
                if (!on.isEmpty()) o.add("overlap_nodes", on);
            }
        }
        return o;
    }

    private static int[] intArray(JsonObject a, String key, int expectedLen) {
        if (!hasVal(a, key) || !a.get(key).isJsonArray())
            throw new IllegalArgumentException(key + " must be an array of " + expectedLen + " integers");
        JsonArray arr = a.getAsJsonArray(key);
        if (arr.size() != expectedLen)
            throw new IllegalArgumentException(key + " must have " + expectedLen + " numbers");
        int[] out = new int[expectedLen];
        for (int i = 0; i < expectedLen; i++) {
            try { out[i] = (int) Math.round(arr.get(i).getAsDouble()); }
            catch (RuntimeException e) { throw new IllegalArgumentException(key + "[" + i + "] must be a number"); }
        }
        return out;
    }

    // ------------------------------------------------------------------ helpers

    private static String xyz(Vec3i v) { return v.x() + ", " + v.y() + ", " + v.z(); }
    private static double round(double v) { return Math.round(v * 1000) / 1000.0; }

    private static boolean hasVal(JsonObject a, String key) {
        return a != null && a.has(key) && !a.get(key).isJsonNull();
    }

    private static Integer optInt(JsonObject a, String key) {
        if (!hasVal(a, key)) return null;
        try { return (int) Math.round(a.get(key).getAsDouble()); }
        catch (RuntimeException e) { throw new IllegalArgumentException(key + " must be a number"); }
    }

    private static int intVal(JsonObject a, String key) {
        Integer v = optInt(a, key);
        if (v == null) throw new IllegalArgumentException(key + " must be a number");
        return v;
    }

    private static String str(JsonObject a, String key) {
        return hasVal(a, key) ? a.get(key).getAsString() : null;
    }

    private static String require(JsonObject a, String key) {
        String v = str(a, key);
        if (v == null || v.isBlank()) throw new IllegalArgumentException(key + " is required");
        return v;
    }

    private static boolean bool(JsonObject a, String key) {
        return hasVal(a, key) && a.get(key).getAsBoolean();
    }

    private static List<String> strings(JsonObject a, String key) {
        if (!hasVal(a, key) || !a.get(key).isJsonArray()) throw new IllegalArgumentException(key + " must be a list");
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
        items.addProperty("type", name.equals("box") || name.equals("min") || name.equals("max") ? "number" : "string");
        p.schema().add("items", items);
        return p;
    }
}
