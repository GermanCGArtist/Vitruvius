package dev.vitruvius.editor.workbench;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.mcp.McpServer;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Callable;

import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkbenchToolsTest {
    /** A workbench without a window: one graph, undo by copies. */
    static final class FakeHost implements WorkbenchTools.Host {
        AssemblyGraph root = new AssemblyGraph();
        final List<String> scope = new ArrayList<>();
        final Deque<AssemblyGraph> undo = new ArrayDeque<>();
        String flag;
        FakeHost() {
            Node shape = root.add(Op.SHAPE, "Shape Generator");
            root.output = root.add(Op.OUTPUT, "Assembly Output").wire("geometry", shape).id;
            flag = root.output;
        }
        @Override public <T> T call(Callable<T> task) throws Exception { return task.call(); }
        @Override public AssemblyGraph root() { return root; }
        @Override public AssemblyGraph level() {
            AssemblyGraph g = root;
            for (String id : scope) g = g.find(id).assembly;
            return g;
        }
        @Override public List<String> scope() { return scope; }
        @Override public String edit(String what, Runnable change) {
            AssemblyGraph before = root.copy();
            try { change.run(); }
            catch (RuntimeException e) { root = before; return what + ": " + e.getMessage(); }
            undo.push(before);
            return null;
        }
        @Override public String displayed() { return flag; }
        @Override public void display(Node n) { flag = n.id; }
        @Override public void enter(Node group) { scope.add(group.id); }
        @Override public boolean leave() { if (scope.isEmpty()) return false; scope.removeLast(); return true; }
        @Override public boolean undo() { if (undo.isEmpty()) return false; root = undo.pop(); return true; }
        @Override public boolean redo() { return false; }
        @Override public Path directory() { return Path.of("."); }
        @Override public String documentName() { return "Test"; }
        @Override public Path file() { return null; }
        @Override public boolean dirty() { return !undo.isEmpty(); }
        @Override public JsonObject previewState() { return new JsonObject(); }
        @Override public Path save(String name) { throw new UnsupportedOperationException("no disk in tests"); }
        @Override public void open(Path file) { throw new UnsupportedOperationException(); }
        @Override public void newDocument(boolean example) { root = example ? AssemblyGraph.shelf() : new FakeHost().root; }
        @Override public boolean show() { return false; }
        @Override public GraphEvaluator.Sources sources(Path directory) { return path -> { throw new IllegalArgumentException("Missing source " + path); }; }
    }

    private final FakeHost host = new FakeHost();
    private final McpServer server = new McpServer("vitruvius", "test", WorkbenchTools.INSTRUCTIONS);
    { new WorkbenchTools(host).register(server); }

    private JsonObject call(String tool, String args) {
        JsonObject req = JsonParser.parseString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"" + tool
                + "\",\"arguments\":" + args + "}}").getAsJsonObject();
        return server.handle(req).getAsJsonObject().getAsJsonObject("result");
    }

    private static String text(JsonObject result) {
        return result.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString();
    }

    @Test void listsEveryTool() {
        var list = server.handle(JsonParser.parseString("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}"))
                .getAsJsonObject().getAsJsonObject("result").getAsJsonArray("tools");
        Set<String> names = new HashSet<>();
        list.forEach(t -> names.add(t.getAsJsonObject().get("name").getAsString()));
        assertTrue(names.containsAll(Set.of("get_graph", "add_node", "run_script", "preview", "inspect_blocks", "set_node", "connect")), names.toString());
    }

    @Test void scriptBuildsAWiredSetupInOneStep() {
        var r = call("run_script", "{\"script\":\"base = block block=minecraft:stone\\nrow = array geometry=base step=[2,0,0] count=4\\noutput row\"}");
        assertFalse(r.get("isError").getAsBoolean(), text(r));
        assertEquals(1, host.undo.size(), "one undo step");
        Node row = GraphOps.require(host.root, "Row");
        assertEquals(4, row.count);
        assertEquals(new Vec3d(2, 0, 0), row.vector);
        assertEquals(row.id, host.root.find(host.root.output).inputs.get("geometry"));
        // the preview image comes along
        assertEquals("image", r.getAsJsonArray("content").get(1).getAsJsonObject().get("type").getAsString());
        assertTrue(text(r).contains("\"blocks\":4"), text(r));
    }

    @Test void aFailingScriptChangesNothing() {
        int before = host.root.nodes.size();
        var r = call("run_script", "{\"script\":\"a = block\\nb = array geometry=a nonsense=3\"}");
        assertTrue(r.get("isError").getAsBoolean());
        assertTrue(text(r).contains("Line 2"), text(r));
        assertEquals(before, host.root.nodes.size());
    }

    @Test void addSetConnectAndPreview() throws Exception {
        var added = call("add_node", "{\"type\":\"transform\",\"name\":\"Lift\",\"inputs\":{\"geometry\":\"Shape Generator\"},"
                + "\"params\":{\"offset\":[0,5,0]},\"feeds\":[\"Assembly Output.geometry\"]}");
        assertFalse(added.get("isError").getAsBoolean(), text(added));
        Node lift = GraphOps.require(host.root, "Lift");
        assertEquals(new Vec3d(0, 5, 0), lift.vector);
        var set = call("set_node", "{\"node\":\"Shape Generator\",\"params\":{\"size\":[3,3,3],\"shape\":\"box\",\"block\":\"minecraft:oak_planks\"}}");
        assertFalse(set.get("isError").getAsBoolean(), text(set));
        var preview = call("preview", "{\"node\":\"Assembly Output\",\"views\":[\"iso_se\",\"top\"]}");
        assertFalse(preview.get("isError").getAsBoolean(), text(preview));
        assertEquals(3, preview.getAsJsonArray("content").size());
        String data = preview.getAsJsonArray("content").get(1).getAsJsonObject().get("data").getAsString();
        var image = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(data)));
        assertNotNull(image, "a readable PNG");
        assertTrue(text(preview).contains("\"bounds_min\":\"0, 5, 0\""), text(preview));
        var layer = call("inspect_blocks", "{\"node\":\"Assembly Output\",\"y\":5}");
        assertTrue(text(layer).contains("minecraft:oak_planks"), text(layer));
    }

    @Test void wrongTypesAndCyclesAreRefused() {
        var r = call("connect", "{\"from\":\"Shape Generator\",\"to\":\"Shape Generator\",\"socket\":\"size\"}");
        assertTrue(r.get("isError").getAsBoolean());
        call("add_node", "{\"type\":\"value\",\"name\":\"N\"}");
        var wrong = call("connect", "{\"from\":\"N\",\"to\":\"Assembly Output\",\"socket\":\"geometry\"}");
        assertTrue(wrong.get("isError").getAsBoolean());
        assertTrue(text(wrong).contains("takes geometry"), text(wrong));
    }

    @Test void errorsArePinnedToTheNode() {
        call("run_script", "{\"script\":\"src = source path=missing.litematic\\noutput src\",\"preview\":false}");
        var r = call("preview", "{}");
        assertTrue(text(r).contains("missing.litematic"), text(r));
    }

    @Test void graphDescribesWires() {
        var r = call("get_graph", "{}");
        assertTrue(text(r).contains("<- Shape Generator"), text(r));
    }

    @Test void nodeTypesDescribeParams() {
        var r = call("list_node_types", "{\"type\":\"array\"}");
        assertTrue(text(r).contains("step"), text(r));
        assertFalse(call("list_node_types", "{}").get("isError").getAsBoolean());
    }

    @Test void groupsCanBeEntered() {
        call("run_script", "{\"script\":\"rep = repeat count=3\\noutput rep\",\"preview\":false}");
        var r = call("enter_group", "{\"node\":\"Rep\"}");
        assertFalse(r.get("isError").getAsBoolean(), text(r));
        assertTrue(text(call("get_graph", "{}")).contains("Repeat Output"));
        assertFalse(call("leave_group", "{}").get("isError").getAsBoolean());
    }

    @Test void documentRoundTrips() {
        String json = text(call("get_document", "{}"));
        JsonObject args = new JsonObject();
        args.addProperty("graph", json);
        var r = call("set_document", args.toString());
        assertFalse(r.get("isError").getAsBoolean(), text(r));
    }
}
