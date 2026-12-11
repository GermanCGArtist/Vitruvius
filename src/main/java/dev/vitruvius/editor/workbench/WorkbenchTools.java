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
        /** Shows the workbench (enters the editor if needed); false when it cannot be shown now. */
        boolean show();
        GraphEvaluator.Sources sources(Path directory);
    }

    private static final String SCRIPT_HELP = """
            Vitruvius graph script, one statement per line (or separated by ;), # starts a comment:
              name = type key=value ...     make a node (type: see list_node_types, e.g. shape, array, transform)
              type key=value ...            make a node without a variable
              set <node> key=value ...      change a node
              connect <from>[#out] -> <to>[.socket]
              disconnect <node>.<socket>
              delete <node> ...
              output <node>                 wire into the level's Assembly Output
              display <node>                show the node in the viewport
              arrange                       lay out the level
            Values: 3, 2.5, true, [x,y,z], "text", minecraft:stone, enum names (dome, add, perlin) or JSON.
            A value naming a script variable, or @Name / @"Name with spaces" / @id for a node already in the graph,
            wires that node's output into the socket. ref.count="../Rows/count" sets a relative reference;
            ref.count="=ch(\\"../Rows/count\\")*2" an expression.
            Keys are socket names or labels (setting the socket's own value when unwired) or parameter names.
            Example:
              tower = shape shape=cylinder size=[7,12,7] block=minecraft:stone_bricks
              hollow = shell geometry=tower
              row = array geometry=hollow step=[10,0,0] count=4
              output row""";

    public static final String INSTRUCTIONS = """
            Vitruvius is a Minecraft mod; its Assembly Workbench is a Houdini-style node graph that builds block \
            structures. These tools edit the document open in the workbench, live, each change one undoable step. \
            Start with workbench_status and get_graph; list_node_types tells what each node takes. Build with \
            run_script (many nodes at once) or add_node / set_node / connect. Check your work with preview, which \
            renders the result to an image, and inspect_blocks for exact blocks. Coordinates are blocks, Y is up. \
            Nothing is written to disk until save.""";

    private final java.util.function.Supplier<Host> hosts;

    public WorkbenchTools(Host host) { this(() -> host); }

    /** Tools on the workbench {@code hosts} finds at each call (the editor session may start later than the server). */
    public WorkbenchTools(java.util.function.Supplier<Host> hosts) { this.hosts = hosts; }

    private Host host() {
        Host h = hosts.get();
        if (h == null) throw new IllegalStateException("The Assembly Workbench is not available yet: load a world first");
        return h;
    }

    /** Registers every workbench tool on {@code server}. */
    public void register(McpServer server) {
        server.add(new Tool("workbench_status", "The open assembly: name, file, the graph level being edited, its node count, "
                + "the displayed node and the live preview's state.", schema(), a -> Result.ok(host().call(this::status))));
        server.add(new Tool("open_workbench", "Shows the Assembly Workbench in the game (enters the editor if needed), so the player can watch.",
                schema(), a -> Result.ok(host().call(() -> host().show() ? "The workbench is open." : "Cannot open the workbench now (no world loaded?)."))));
        server.add(new Tool("list_node_types", "Node types. Without 'type': each type's output and sockets. With 'type': "
                + "its sockets and every parameter with its default value and allowed values.",
                schema(str("type", "A node type, such as ARRAY or 'shape generator'", false)), this::nodeTypes));
        server.add(new Tool("get_graph", "The nodes of the open graph level: ID, type, name, what each socket is wired to "
                + "(or its own value), references and changed parameters.",
                schema(bool("all_params", "Every parameter instead of only those changed from the defaults", false)),
                a -> Result.ok(host().call(() -> graph(bool(a, "all_params"))))));
        server.add(new Tool("add_node", "Adds a node. Wire its inputs with 'inputs' and its output into other nodes with 'feeds'.",
                schema(str("type", "Node type (list_node_types)", true), str("name", "Node name", false),
                        obj("params", "Socket values and parameters, e.g. {\"count\": 4, \"step\": [10,0,0], \"block\": \"minecraft:stone\"}", false),
                        obj("inputs", "Socket to source node (ID or name; 'node#1' for a second output), e.g. {\"geometry\": \"Box\"}", false),
                        arr("feeds", "Sockets this node's output goes into: 'Node' or 'Node.socket', e.g. [\"Assembly Output.geometry\"]", false),
                        bool("display", "Show the new node in the viewport", false)), this::addNode));
        server.add(new Tool("set_node", "Changes a node: socket values (used while the socket is unwired), parameters, "
                + "'name', or 'ref.<socket>' references.",
                schema(str("node", "Node ID or name", true), obj("params", "Key to value, e.g. {\"count\": 6, \"shape\": \"DOME\"}", true)), this::setNode));
        server.add(new Tool("connect", "Wires one node's output into another node's socket (the first socket of the right type when 'socket' is left out).",
                schema(str("from", "Source node ID or name", true), str("to", "Destination node ID or name", true),
                        str("socket", "Destination socket key or label", false), num("output", "Output index of the source (Separate XYZ has 0..2)", false)), this::connect));
        server.add(new Tool("disconnect", "Removes the wire into a socket.",
                schema(str("node", "Node ID or name", true), str("socket", "Socket key or label", true)), this::disconnect));
        server.add(new Tool("delete_nodes", "Deletes nodes (not the Assembly Output) and their wires.",
                schema(arr("nodes", "Node IDs or names", true)), this::deleteNodes));
        server.add(new Tool("run_script", "Builds or changes a node setup from a short graph script, as one undoable step, and "
                + "previews the result. " + SCRIPT_HELP,
                schema(str("script", "The script", true), bool("preview", "Render the displayed (or output) node afterwards; default true", false)),
                this::runScript));
        server.add(new Tool("preview", "Evaluates a node (default: the displayed one) and returns an image of what it makes plus a "
                + "summary: block count, bounds, the most used blocks, and errors pinned to the failing node.",
                schema(str("node", "Node ID or name; default the displayed node", false),
                        arr("views", "Any of iso_se, iso_sw, iso_nw, iso_ne, top, front, side; default [iso_se]", false),
                        num("size", "Longer image side in pixels, 128..1024; default 512", false)), this::preview));
        server.add(new Tool("inspect_blocks", "Exact blocks a node makes: a top-down text map of one Y layer (with a legend), "
                + "or a list of blocks inside a box.",
                schema(str("node", "Node ID or name; default the displayed node", false),
                        num("y", "Layer to map; default the lowest layer", false),
                        arr("box", "List the blocks in [minX,minY,minZ,maxX,maxY,maxZ] instead of a map", false),
                        num("limit", "Most blocks to list; default 400", false)), this::inspectBlocks));
        server.add(new Tool("display_node", "Shows a node in the workbench viewport (its display flag).",
                schema(str("node", "Node ID or name", true)), this::displayNode));
        server.add(new Tool("arrange", "Lays out the nodes of the open level top to bottom.", schema(),
                a -> edit("Arrange", () -> GraphEdits.arrangeAll(host().level()), "Arranged.")));
        server.add(new Tool("enter_group", "Opens the subnet of an assembly or repeat node for editing; the other tools then work inside it.",
                schema(str("node", "Group node ID or name", true)), this::enterGroup));
        server.add(new Tool("leave_group", "Goes back up one level.", schema(),
                a -> Result.ok(host().call(() -> host().leave() ? "Now at " + levelName() : "Already at the top level."))));
        server.add(new Tool("undo", "Undoes the last change of the document (also the player's).", schema(),
                a -> Result.ok(host().call(() -> host().undo() ? "Undone." : "Nothing to undo."))));
        server.add(new Tool("redo", "Redoes the last undone change.", schema(),
                a -> Result.ok(host().call(() -> host().redo() ? "Redone." : "Nothing to redo."))));
        server.add(new Tool("get_document", "The whole assembly graph as .lasm JSON (every level), for backup or bulk edits.",
                schema(), a -> Result.ok(host().call(() -> AssemblyGraph.JSON.toJsonTree(host().root())))));
        server.add(new Tool("set_document", "Replaces the whole assembly graph with .lasm graph JSON (as get_document returns), as one undoable step.",
                schema(str("graph", "Graph JSON", true)), this::setDocument));
        server.add(new Tool("new_assembly", "Starts a new assembly document (a shape and the output), or the shelving example.",
                schema(bool("example", "Start from the shelving example", false), bool("discard", "Throw away unsaved changes", false)), this::newAssembly));
        server.add(new Tool("list_assemblies", "The .lasm files in the document's folder and its subfolders.", schema(), a -> listAssemblies()));
        server.add(new Tool("open_assembly", "Opens a .lasm file (path relative to the document's folder, as list_assemblies gives it).",
                schema(str("path", "File path", true), bool("discard", "Throw away unsaved changes", false)), this::openAssembly));
        server.add(new Tool("save", "Saves the document: to its file, or under a new name in its folder.",
                schema(str("name", "File name without .lasm; needed when the document was never saved", false)), this::save));
    }

    // ------------------------------------------------------------------ reading

    private JsonObject status() {
        JsonObject o = new JsonObject();
        o.addProperty("document", host().documentName());
        o.addProperty("file", host().file() == null ? "not saved yet" : host().file().toString());
        o.addProperty("unsaved_changes", host().dirty());
        o.addProperty("level", levelName());
        o.addProperty("nodes", host().level().nodes.size());
        Node shown = GraphOps.find(host().level(), host().displayed());
        o.addProperty("displayed", shown == null ? host().displayed() : shown.name + " [" + shown.id + "]");
        o.add("preview", host().previewState());
        return o;
    }

    private String levelName() {
        if (host().scope().isEmpty()) return "top level";
        List<String> names = new ArrayList<>();
        AssemblyGraph g = host().root();
        for (String id : host().scope()) { Node n = g.find(id); names.add(n.name); g = n.assembly; }
        return String.join(" / ", names);
    }

    private JsonObject graph(boolean all) {
        AssemblyGraph g = host().level();
        JsonObject o = new JsonObject();
        o.addProperty("level", levelName());
        o.addProperty("output", g.output);
        o.addProperty("displayed", host().displayed());
        JsonArray nodes = new JsonArray();
        for (Node n : g.nodes) nodes.add(GraphOps.describe(g, n, all));
        o.add("nodes", nodes);
        if (!g.boxes.isEmpty()) {
            JsonArray boxes = new JsonArray();
            for (NetworkBox b : g.boxes) boxes.add((b.note != null ? "note: " + b.note : b.title) + (b.members == null ? "" : " " + b.members.size() + " nodes"));
            o.add("boxes", boxes);
        }
        return o;
    }

    private Result nodeTypes(JsonObject a) {
        String type = str(a, "type");
        if (type == null) {
            JsonObject out = new JsonObject();
            for (Op op : Op.values()) {
                if (op == Op.OUTPUT) continue;
                Node n = new Node(op, GraphEdits.title(op));
                out.addProperty(op.name(), GraphEdits.title(op) + " -> " + (op == Op.SEPARATE_XYZ ? "number x3" : op.type.name().toLowerCase(Locale.ROOT))
                        + (n.sockets().isEmpty() ? "" : "; sockets " + GraphOps.socketList(n)));
            }
            out.addProperty("OUTPUT", "Assembly Output: one per level, already there; wire the result into its geometry socket");
            return Result.ok(out);
        }
        Op op = GraphOps.op(type);
        AssemblyGraph scratch = new AssemblyGraph();
        Node n = scratch.add(op, GraphEdits.title(op));
        JsonObject out = new JsonObject();
        out.addProperty("type", op.name());
        out.addProperty("title", GraphEdits.title(op));
        out.addProperty("output", op == Op.SEPARATE_XYZ ? "number x3 (#0 x, #1 y, #2 z)" : n.type().name().toLowerCase(Locale.ROOT));
        JsonObject sockets = new JsonObject();
        for (String s : n.sockets()) {
            Object local;
            try { local = GraphEvaluator.localValue(n, s); } catch (RuntimeException e) { local = null; }
            String t = n.inputType(s).name().toLowerCase(Locale.ROOT);
            String label = n.socketLabel(s);
            sockets.addProperty(label.equalsIgnoreCase(s) ? s : s + " (" + label + ")", t
                    + (local instanceof Number || local instanceof String ? ", own value " + local
                    : local instanceof Vec3d v ? ", own value [" + v.x() + ", " + v.y() + ", " + v.z() + "]" : ""));
        }
        out.add("sockets", sockets);
        out.add("params", GraphOps.params(n));
        JsonObject choices = new JsonObject();
        for (String p : GraphOps.paramNames()) {
            try {
                java.lang.reflect.Field f = Node.class.getDeclaredField(p);
                if (f.getType().isEnum()) {
                    JsonArray values = new JsonArray();
                    for (Object c : f.getType().getEnumConstants()) values.add(((Enum<?>) c).name());
                    choices.add(p, values);
                }
            } catch (NoSuchFieldException ignored) {}
        }
        out.add("choices", choices);
        if (op == Op.PYTHON) out.addProperty("help", PythonNode.HELP + "\nSet the script with set_node params {\"code\": \"...\"}.");
        out.addProperty("note", "Most parameters only matter for some types; a socket's own value is used while nothing is wired into it. "
                + "Set socket values by socket name (e.g. step=[1,0,0]); vectors as [x,y,z].");
        return Result.ok(out);
    }

    // ------------------------------------------------------------------ editing

    private Result edit(String what, Runnable change, String done) throws Exception {
        String error = host().call(() -> host().edit(what, () -> { change.run(); host().root().copy().validate(); }));
        return error == null ? Result.ok(done) : Result.fail(error);
    }

    private Result addNode(JsonObject a) throws Exception {
        Op op = GraphOps.op(require(a, "type"));
        String[] made = new String[2];
        String error = host().call(() -> {
            String e = host().edit("Add node", () -> {
                AssemblyGraph g = host().level();
                Node n = GraphOps.add(g, op, str(a, "name"));
                made[0] = n.id; made[1] = n.name;
                if (a.has("inputs")) for (var in : a.getAsJsonObject("inputs").entrySet()) {
                    String src = in.getValue().getAsString();
                    GraphOps.wire(g, GraphOps.require(g, src), AssemblyGraph.sourceIndex(src.contains("#") ? src : "x"), n, in.getKey());
                }
                if (a.has("params")) for (var p : a.getAsJsonObject("params").entrySet()) GraphOps.set(g, n, p.getKey(), p.getValue());
                if (a.has("feeds")) for (JsonElement f : a.getAsJsonArray("feeds")) {
                    String target = f.getAsString();
                    Node to = GraphOps.find(g, target);
                    String socket = null;
                    if (to == null && target.contains(".")) {
                        to = GraphOps.require(g, target.substring(0, target.lastIndexOf('.')));
                        socket = target.substring(target.lastIndexOf('.') + 1);
                    }
                    if (to == null) to = GraphOps.require(g, target);
                    GraphOps.wire(g, n, 0, to, socket);
                }
                if (a.has("x") && a.has("y")) { n.canvasX = a.get("x").getAsFloat(); n.canvasY = a.get("y").getAsFloat(); }
                else GraphOps.place(g, n);
                host().root().copy().validate();
            });
            if (e == null && bool(a, "display")) host().display(GraphOps.require(host().level(), made[0]));
            return e;
        });
        if (error != null) return Result.fail(error);
        JsonObject out = new JsonObject();
        out.addProperty("id", made[0]);
        out.addProperty("name", made[1]);
        out.add("node", host().call(() -> GraphOps.describe(host().level(), host().level().find(made[0]), false)));
        return Result.ok(out);
    }

    private Result setNode(JsonObject a) throws Exception {
        String key = require(a, "node");
        JsonObject params = a.getAsJsonObject("params");
        if (params == null) throw new IllegalArgumentException("params is required");
        String[] id = new String[1];
        String error = host().call(() -> host().edit("Set parameters", () -> {
            AssemblyGraph g = host().level();
            Node n = GraphOps.require(g, key);
            id[0] = n.id;
            for (var p : params.entrySet()) GraphOps.set(g, n, p.getKey(), p.getValue());
            host().root().copy().validate();
        }));
        if (error != null) return Result.fail(error);
        return Result.ok(host().call(() -> GraphOps.describe(host().level(), host().level().find(id[0]), false)));
    }

    private Result connect(JsonObject a) throws Exception {
        String from = require(a, "from"), to = require(a, "to");
        String[] socket = new String[1];
        Result r = edit("Connect", () -> {
            AssemblyGraph g = host().level();
            int output = a.has("output") ? a.get("output").getAsInt() : from.contains("#") ? AssemblyGraph.sourceIndex(from) : 0;
            Node src = GraphOps.require(g, from), dst = GraphOps.require(g, to);
            socket[0] = dst.name + "." + GraphOps.wire(g, src, output, dst, str(a, "socket"));
        }, "");
        return r.error() ? r : Result.ok("Wired into " + socket[0]);
    }

    private Result disconnect(JsonObject a) throws Exception {
        String node = require(a, "node"), socket = require(a, "socket");
        return edit("Disconnect", () -> {
            Node n = GraphOps.require(host().level(), node);
            String key = GraphOps.socket(n, socket);
            if (key == null) throw new IllegalArgumentException(n.name + " has no socket '" + socket + "'. Its sockets: " + GraphOps.socketList(n));
            if (n.inputs.remove(key) == null) throw new IllegalArgumentException(n.name + "." + key + " has no wire");
        }, "Disconnected.");
    }

    private Result deleteNodes(JsonObject a) throws Exception {
        List<String> keys = strings(a, "nodes");
        return edit("Delete", () -> {
            AssemblyGraph g = host().level();
            List<Node> doomed = new ArrayList<>();
            for (String k : keys) {
                Node n = GraphOps.require(g, k);
                if (n.op == Op.OUTPUT) throw new IllegalArgumentException("The Assembly Output cannot be deleted");
                doomed.add(n);
            }
            GraphEdits.remove(g, doomed);
        }, "Deleted " + keys.size() + " node(s).");
    }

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
        JsonObject out = new JsonObject();
        out.add("variables", AssemblyGraph.JSON.toJsonTree(outcome[0].variables()));
        out.add("log", AssemblyGraph.JSON.toJsonTree(outcome[0].log()));
        if (a.has("preview") && !a.get("preview").getAsBoolean()) return Result.ok(out);
        Snapshot s = snapshot(null);
        Evaluated e = evaluate(s);
        out.add("preview", e.summary());
        if (e.geometry() == null) return Result.ok(out);
        return Result.withImages(out, List.of(PreviewImage.render(e.geometry(), PreviewImage.View.ISO_SE, 512)));
    }

    private Result displayNode(JsonObject a) throws Exception {
        String key = require(a, "node");
        return Result.ok(host().call(() -> {
            Node n = GraphOps.require(host().level(), key);
            if (!GraphEdits.previewable(n.type())) throw new IllegalArgumentException(n.name + " makes " + n.type().name().toLowerCase(Locale.ROOT) + ", which the viewport cannot show");
            host().display(n);
            return "Displaying " + n.name;
        }));
    }

    private Result enterGroup(JsonObject a) throws Exception {
        String key = require(a, "node");
        return Result.ok(host().call(() -> {
            Node n = GraphOps.require(host().level(), key);
            if (n.assembly == null) throw new IllegalArgumentException(n.name + " is no assembly or repeat node");
            host().enter(n);
            return "Now in " + levelName() + "; get_graph lists its nodes.";
        }));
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
            host().newDocument(bool(a, "example"));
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

    Evaluated evaluate(Snapshot s) {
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
                if (!geo.regions.isEmpty()) o.addProperty("regions", geo.regions.size());
                Map<String,Integer> counts = new HashMap<>();
                for (var cell : geo.blocks.values()) counts.merge(cell.state(), 1, Integer::sum);
                JsonObject top = new JsonObject();
                counts.entrySet().stream().sorted(Map.Entry.<String,Integer>comparingByValue().reversed()).limit(15)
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
        if (!stats.isEmpty()) o.add("per_node", stats);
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
        Evaluated e = evaluate(s);
        if (e.geometry() == null) return e.summary().has("error") ? new Result(e.summary().toString(), true, List.of()) : Result.ok(e.summary());
        int size = a.has("size") ? a.get("size").getAsInt() : 512;
        List<String> views = a.has("views") ? strings(a, "views") : List.of("iso_se");
        List<byte[]> images = new ArrayList<>();
        for (String v : views.subList(0, Math.min(views.size(), 4))) {
            PreviewImage.View view;
            try { view = PreviewImage.View.valueOf(v.trim().toUpperCase(Locale.ROOT)); }
            catch (IllegalArgumentException x) { throw new IllegalArgumentException("Unknown view " + v + "; use " + Arrays.toString(PreviewImage.View.values())); }
            images.add(PreviewImage.render(e.geometry(), view, Math.clamp(size, 128, 1024)));
        }
        e.summary().addProperty("views", String.join(", ", views) + " (iso_se looks from south-east: +X right-down, +Z left-down)");
        return Result.withImages(e.summary(), images);
    }

    private Result inspectBlocks(JsonObject a) throws Exception {
        Snapshot s = snapshot(str(a, "node"));
        Evaluated e = evaluate(s);
        GraphEvaluator.Geometry geo = e.geometry();
        if (geo == null || geo.blocks.isEmpty()) return Result.ok(e.summary());
        int limit = a.has("limit") ? Math.clamp(a.get("limit").getAsInt(), 1, 5000) : 400;
        StringBuilder out = new StringBuilder();
        out.append(e.summary()).append('\n');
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
