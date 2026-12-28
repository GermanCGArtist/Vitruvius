package dev.vitruvius.editor.workbench;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.mcp.McpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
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
        Path dir = Path.of(".");
        Path openFile;
        String docName = "Test";
        @Override public Path directory() { return dir; }
        @Override public String documentName() { return docName; }
        @Override public Path file() { return openFile; }
        @Override public boolean dirty() { return !undo.isEmpty(); }
        @Override public JsonObject previewState() { return new JsonObject(); }
        @Override public Path save(String name) throws Exception { return save(name, false); }
        @Override public Path save(String name, boolean overwrite) throws Exception {
            if (dir.equals(Path.of("."))) throw new UnsupportedOperationException("no disk in tests");
            Path target;
            if (name == null || name.isBlank()) {
                if (openFile == null) throw new IllegalArgumentException("Never saved: give a name");
                if (VgsReload.isVgs(openFile)) throw new IllegalArgumentException("Open file is a .vgs script: pass name to save as .lasm");
                target = openFile;
            } else {
                String stem = name.toLowerCase(Locale.ROOT).endsWith(".lasm") ? name.substring(0, name.length() - 5) : name;
                target = dir.resolve(stem + ".lasm").normalize();
                if (!overwrite && Files.exists(target))
                    throw new IllegalArgumentException("File already exists: " + target.getFileName() + "; pass overwrite=true to replace");
            }
            var lasm = new AssemblyIo.Lasm(docName);
            lasm.graph = root.copy();
            lasm.graph.validate();
            AssemblyIo.write(lasm, target);
            openFile = target;
            undo.clear();
            return target;
        }
        @Override public void open(Path file) throws Exception {
            if (dir.equals(Path.of("."))) throw new UnsupportedOperationException();
            if (VgsReload.isVgs(file)) {
                var loaded = VgsReload.load(file);
                root = loaded.graph();
                docName = VgsReload.stripExtension(file.getFileName().toString());
                flag = loaded.outcome().display() != null ? loaded.outcome().display() : root.output;
            } else {
                var lasm = AssemblyIo.read(file);
                root = lasm.graph;
                docName = lasm.name;
                flag = root.output;
            }
            openFile = file.toAbsolutePath().normalize();
            scope.clear();
            undo.clear();
        }
        @Override public void newDocument(boolean example) { root = example ? AssemblyGraph.shelf() : new FakeHost().root; }
        @Override public void newDocument(String name, AssemblyGraph graph) { root = graph; scope.clear(); flag = root.output; }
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

    @Test void examplesOpenAndBlockingProblemsAreReported() {
        String good = text(call("document", "{\"action\":\"new\",\"example\":\"ice_pipe\"}")) + text(call("get_graph", "{}")) + text(call("preview", "{}"));
        assertTrue(host.root.nodes.stream().anyMatch(n -> n.name.equals("Ice pipe")), good);
        assertFalse(good.contains("placement_blocked"), good);
        Node route = host.root.nodes.stream().filter(n -> n.op == Op.CURVE).findFirst().orElseThrow();
        SplineData.of(List.of(new Vec3d(0,0,0), new Vec3d(28,0,0), new Vec3d(28,0,11), new Vec3d(28,10,11), new Vec3d(28,0,11), new Vec3d(28,0,-5))).applyTo(route);
        String bad = text(call("preview", "{}"));
        assertTrue(bad.contains("placement_blocked"), bad);
    }

    @Test void fewToolsWithShortDescriptions() {
        var list = server.handle(JsonParser.parseString("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}"))
                .getAsJsonObject().getAsJsonObject("result").getAsJsonArray("tools");
        Set<String> names = new HashSet<>();
        list.forEach(t -> names.add(t.getAsJsonObject().get("name").getAsString()));
        assertEquals(Set.of("get_graph", "list_node_types", "run_script", "inspect", "preview", "inspect_blocks", "level", "history", "document"), names);
        assertTrue(list.toString().length() < 7000, "tool list costs tokens on every request: " + list.toString().length());
    }

    @Test void scriptBuildsAWiredSetupInOneStepAndAnswersInShortText() {
        var r = call("run_script", "{\"script\":\"base = block block=minecraft:stone\\nrow = array geometry=base step=[2,0,0] count=4\\noutput row\"}");
        assertFalse(r.get("isError").getAsBoolean(), text(r));
        assertEquals(1, host.undo.size(), "one undo step");
        Node row = GraphOps.require(host.root, "Row");
        assertEquals(4, row.count);
        assertEquals(new Vec3d(2, 0, 0), row.vector);
        assertEquals(row.id, host.root.find(host.root.output).inputs.get("geometry"));
        assertEquals(1, r.getAsJsonArray("content").size(), "no image unless asked");
        assertTrue(text(r).contains("blocks=4"), text(r));
        assertFalse(text(r).contains("{\""), "text, not JSON: " + text(r));
    }

    @Test void scriptImageIsOptIn() {
        var r = call("run_script", "{\"script\":\"b = block\\noutput b\",\"image\":true}");
        assertEquals("image", r.getAsJsonArray("content").get(1).getAsJsonObject().get("type").getAsString());
    }

    @Test void aFailingScriptChangesNothing() {
        int before = host.root.nodes.size();
        var r = call("run_script", "{\"script\":\"a = block\\nb = array geometry=a nonsense=3\"}");
        assertTrue(r.get("isError").getAsBoolean());
        assertTrue(text(r).contains("Line 2"), text(r));
        assertEquals(before, host.root.nodes.size());
    }

    @Test void scriptEditsWiresAndDeletes() {
        call("run_script", "{\"script\":\"lift = transform geometry=@\\\"Shape Generator\\\" offset=[0,5,0]\\noutput lift\"}");
        Node lift = GraphOps.require(host.root, "Lift");
        assertEquals(new Vec3d(0, 5, 0), lift.vector);
        var set = call("run_script", "{\"script\":\"set @\\\"Shape Generator\\\" size=[3,3,3] shape=box block=minecraft:oak_planks\"}");
        assertFalse(set.get("isError").getAsBoolean(), text(set));
        assertTrue(text(set).contains("bounds_min=0, 5, 0"), text(set));
        var layer = call("inspect_blocks", "{\"node\":\"Assembly Output\",\"y\":5}");
        assertTrue(text(layer).contains("minecraft:oak_planks"), text(layer));
        var del = call("run_script", "{\"script\":\"delete Lift\",\"evaluate\":false}");
        assertFalse(del.get("isError").getAsBoolean(), text(del));
    }

    @Test void previewIsTextUnlessViewsAreAsked() throws Exception {
        var plain = call("preview", "{\"node\":\"Assembly Output\"}");
        assertEquals(1, plain.getAsJsonArray("content").size());
        var preview = call("preview", "{\"node\":\"Assembly Output\",\"views\":[\"iso_se\",\"top\"]}");
        assertFalse(preview.get("isError").getAsBoolean(), text(preview));
        assertEquals(3, preview.getAsJsonArray("content").size());
        String data = preview.getAsJsonArray("content").get(1).getAsJsonObject().get("data").getAsString();
        assertNotNull(ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(data))), "a readable PNG");
    }

    @Test void wrongTypesAndCyclesAreRefused() {
        var r = call("run_script", "{\"script\":\"connect @\\\"Shape Generator\\\" -> @\\\"Shape Generator\\\".size\"}");
        assertTrue(r.get("isError").getAsBoolean());
        var wrong = call("run_script", "{\"script\":\"n = value\\nconnect n -> @\\\"Assembly Output\\\".geometry\"}");
        assertTrue(wrong.get("isError").getAsBoolean());
        assertTrue(text(wrong).contains("takes geometry"), text(wrong));
    }

    @Test void errorsArePinnedToTheNode() {
        call("run_script", "{\"script\":\"src = source path=missing.litematic\\noutput src\",\"evaluate\":false}");
        var r = call("preview", "{}");
        assertTrue(text(r).contains("missing.litematic"), text(r));
    }

    @Test void graphIsOneLinePerNode() {
        String t = text(call("get_graph", "{}"));
        assertTrue(t.contains("<-Shape Generator"), t);
        assertEquals(3, t.split("\n").length, t);
    }

    @Test void nodeTypesDescribeParams() {
        var r = call("list_node_types", "{\"type\":\"array\"}");
        assertTrue(text(r).contains("step"), text(r));
        assertFalse(call("list_node_types", "{}").get("isError").getAsBoolean());
    }

    @Test void pythonCodeBlockInScript() {
        var r = call("run_script", "{\"script\":\"p = python\\ncode p <<<\\nx = 1\\ny = 2\\n>>>\",\"evaluate\":false}");
        assertFalse(r.get("isError").getAsBoolean(), text(r));
        assertEquals("x = 1\ny = 2\n", GraphOps.require(host.root, "P").code);
    }

    @Test void groupsCanBeEntered() {
        call("run_script", "{\"script\":\"rep = repeat count=3\\noutput rep\",\"evaluate\":false}");
        var r = call("level", "{\"enter\":\"Rep\"}");
        assertFalse(r.get("isError").getAsBoolean(), text(r));
        assertTrue(text(call("get_graph", "{}")).contains("Repeat Output"));
        assertFalse(call("level", "{\"up\":true}").get("isError").getAsBoolean());
    }

    @Test void undoThroughHistory() {
        call("run_script", "{\"script\":\"b = block\",\"evaluate\":false}");
        assertEquals("Undone.", text(call("history", "{\"action\":\"undo\"}")));
    }

    @Test void documentRoundTrips() {
        String json = text(call("document", "{\"action\":\"get\"}"));
        JsonObject args = new JsonObject();
        args.addProperty("action", "set");
        args.addProperty("graph", json);
        var r = call("document", args.toString());
        assertFalse(r.get("isError").getAsBoolean(), text(r));
    }

    @Test void documentSaveOverwriteAndVgsListOpen(@TempDir Path dir) throws Exception {
        host.dir = dir;
        Path existing = dir.resolve("existing.lasm");
        var initial = new AssemblyIo.Lasm("Existing");
        initial.graph = host.root.copy();
        AssemblyIo.write(initial, existing);

        Path vgs = dir.resolve("sub/tower.vgs");
        Files.createDirectories(vgs.getParent());
        Files.writeString(vgs, "t = shape shape=box size=[2,3,2] block=minecraft:stone\noutput t\n", StandardCharsets.UTF_8);

        var listed = call("document", "{\"action\":\"list\"}");
        assertFalse(listed.get("isError").getAsBoolean(), text(listed));
        assertTrue(text(listed).contains("existing.lasm"), text(listed));
        assertTrue(text(listed).contains("sub/tower.vgs"), text(listed));

        var refusedDefault = call("document", "{\"action\":\"save\",\"name\":\"existing\"}");
        assertTrue(refusedDefault.get("isError").getAsBoolean(), text(refusedDefault));
        assertTrue(text(refusedDefault).contains("overwrite=true"), text(refusedDefault));

        var refusedExplicit = call("document", "{\"action\":\"save\",\"name\":\"existing\",\"overwrite\":false}");
        assertTrue(refusedExplicit.get("isError").getAsBoolean(), text(refusedExplicit));

        call("run_script", "{\"script\":\"b = block block=minecraft:gold_block\\noutput b\",\"evaluate\":false}");
        var overwritten = call("document", "{\"action\":\"save\",\"name\":\"existing\",\"overwrite\":true}");
        assertFalse(overwritten.get("isError").getAsBoolean(), text(overwritten));
        var reloaded = AssemblyIo.read(existing);
        assertNotNull(GraphOps.find(reloaded.graph, "B"));

        var openedVgs = call("document", "{\"action\":\"open\",\"path\":\"sub/tower.vgs\",\"discard\":true}");
        assertFalse(openedVgs.get("isError").getAsBoolean(), text(openedVgs));
        assertNotNull(GraphOps.find(host.root, "T"));

        // Saving without a name while a .vgs is open must never overwrite the .vgs
        var saveOverVgs = call("document", "{\"action\":\"save\"}");
        assertTrue(saveOverVgs.get("isError").getAsBoolean(), text(saveOverVgs));
        assertTrue(Files.readString(vgs).contains("shape=box"));
    }

    @Test void runScriptReplaceClearsOldNodesInOneUndoStep() {
        int beforeNodes = host.root.nodes.size();
        assertNotNull(GraphOps.find(host.root, "Shape Generator"));

        var replaced = call("run_script", "{\"script\":\"wall = shape shape=box size=[2,2,2] block=minecraft:oak_planks\\noutput wall\",\"replace\":true}");
        assertFalse(replaced.get("isError").getAsBoolean(), text(replaced));
        assertEquals(1, host.undo.size(), "replace=true must be a single undo step");
        assertEquals(2, host.root.nodes.size(), "no duplicate/leftover nodes after replace");
        assertNull(GraphOps.find(host.root, "Shape Generator"));
        assertNotNull(GraphOps.find(host.root, "Wall"));

        var undone = call("history", "{\"action\":\"undo\"}");
        assertEquals("Undone.", text(undone));
        assertEquals(beforeNodes, host.root.nodes.size());
        assertNotNull(GraphOps.find(host.root, "Shape Generator"));
    }

    @Test void inspectBlocksModesAndStrictSubVolumeScoping() {
        String setup = """
                py = python
                code py <<<
                geo.clear()
                # Inside sub-volume [1..3, 1..2, 1..3]: 4 stone at y=1, 2 oak at y=2
                geo.set(1, 1, 1, "minecraft:stone")
                geo.set(2, 1, 1, "minecraft:stone")
                geo.set(1, 1, 2, "minecraft:stone")
                geo.set(3, 1, 3, "minecraft:stone")
                geo.set(2, 2, 2, "minecraft:oak_planks")
                geo.set(3, 2, 3, "minecraft:oak_planks")
                # Outside sub-volume: 10 glass blocks at x=8..9, y=0..4
                for y in range(5):
                    geo.set(8, y, 8, "minecraft:glass")
                    geo.set(9, y, 9, "minecraft:glass")
                >>>
                output py
                """;
        JsonObject buildArgs = new JsonObject();
        buildArgs.addProperty("script", setup);
        buildArgs.addProperty("replace", true);
        var build = call("run_script", buildArgs.toString());
        assertFalse(build.get("isError").getAsBoolean(), text(build));

        // Add a group spanning both inside and outside the sub-volume to verify group counts are strictly scoped
        var grpRes = call("run_script", "{\"script\":\"grp = group geometry=@Py group=zone\\noutput grp\",\"evaluate\":false}");
        assertFalse(grpRes.get("isError").getAsBoolean(), text(grpRes));

        // 1. mode="bounds" without scope -> summary only, NO ASCII map
        String boundsAll = text(call("inspect_blocks", "{\"mode\":\"bounds\"}"));
        assertTrue(boundsAll.contains("blocks=16"), boundsAll);
        assertTrue(boundsAll.contains("y_range=0..4"), boundsAll);
        assertTrue(boundsAll.contains("occupied_layers=5"), boundsAll);
        assertFalse(boundsAll.contains("Legend:"), boundsAll);
        assertFalse(boundsAll.contains("Layer y="), boundsAll);

        // 2. mode="bounds" with min/max -> strictly scoped (only 6 blocks, zero glass!)
        String boundsScoped = text(call("inspect_blocks", "{\"mode\":\"bounds\",\"min\":[1,1,1],\"max\":[3,2,3]}"));
        assertTrue(boundsScoped.contains("blocks=6"), boundsScoped);
        assertTrue(boundsScoped.contains("bounds_min=1, 1, 1"), boundsScoped);
        assertTrue(boundsScoped.contains("bounds_max=3, 2, 3"), boundsScoped);
        assertTrue(boundsScoped.contains("y_range=1..2"), boundsScoped);
        assertTrue(boundsScoped.contains("occupied_layers=2"), boundsScoped);
        assertTrue(boundsScoped.contains("minecraft:stone=4"), boundsScoped);
        assertTrue(boundsScoped.contains("minecraft:oak_planks=2"), boundsScoped);
        assertTrue(boundsScoped.contains("groups{zone=6}"), boundsScoped);
        assertFalse(boundsScoped.contains("minecraft:glass"), boundsScoped);
        assertFalse(boundsScoped.contains("Legend:"), boundsScoped);

        // 3. mode="counts" with reversed box -> normalized and strictly scoped
        String countsScoped = text(call("inspect_blocks", "{\"mode\":\"counts\",\"box\":[3,2,3,1,1,1]}"));
        assertTrue(countsScoped.contains("blocks=6"), countsScoped);
        assertTrue(countsScoped.contains("minecraft:stone=4"), countsScoped);
        assertTrue(countsScoped.contains("y_counts{1=4, 2=2}"), countsScoped);
        assertFalse(countsScoped.contains("minecraft:glass"), countsScoped);

        // 4. mode="layer" with min/max -> strictly scoped cross-section
        String layerScoped = text(call("inspect_blocks", "{\"mode\":\"layer\",\"min\":[1,1,1],\"max\":[3,2,3],\"y\":1}"));
        assertTrue(layerScoped.contains("blocks=6"), layerScoped);
        assertTrue(layerScoped.contains("Layer y=1, x 1..3"), layerScoped);
        assertFalse(layerScoped.contains("minecraft:glass"), layerScoped);

        // 5. mode="box" with reversed coordinates
        String boxScoped = text(call("inspect_blocks", "{\"mode\":\"box\",\"box\":[3,2,3,1,2,1]}"));
        assertTrue(boxScoped.contains("blocks=2"), boxScoped);
        assertTrue(boxScoped.contains("2 2 2 minecraft:oak_planks"), boxScoped);
        assertFalse(boxScoped.contains("minecraft:stone"), boxScoped);

        // 6. Unknown mode rejected cleanly
        var badMode = call("inspect_blocks", "{\"mode\":\"bogus\"}");
        assertTrue(badMode.get("isError").getAsBoolean(), text(badMode));

        // 7. JsonNull safety + empty bounds guard
        var nullSafe = call("inspect_blocks", "{\"mode\":\"bounds\",\"box\":null,\"y\":null,\"limit\":null}");
        assertFalse(nullSafe.get("isError").getAsBoolean(), text(nullSafe));
        call("run_script", "{\"script\":\"py = python\\ncode py <<<\\ngeo.clear()\\n>>>\\noutput py\",\"replace\":true}");
        String emptyEval = text(call("preview", "{\"views\":null,\"size\":null,\"clip_y\":null}"));
        assertFalse(emptyEval.contains("-1, -1, -1"), emptyEval);
    }

    @Test void previewCutawayArgumentsChangeRenderedImage() throws Exception {
        call("run_script", "{\"script\":\"b = shape shape=box size=[3,4,3] block=minecraft:stone\\noutput b\",\"replace\":true}");
        var full = call("preview", "{\"views\":[\"iso_se\"]}");
        var clipped = call("preview", "{\"views\":[\"iso_se\"],\"clip_y\":0}");
        var emptyClip = call("preview", "{\"views\":[\"iso_se\"],\"min_y\":100}");
        assertFalse(full.get("isError").getAsBoolean(), text(full));
        assertFalse(clipped.get("isError").getAsBoolean(), text(clipped));
        assertFalse(emptyClip.get("isError").getAsBoolean(), text(emptyClip));

        byte[] fullBytes = Base64.getDecoder().decode(full.getAsJsonArray("content").get(1).getAsJsonObject().get("data").getAsString());
        byte[] clipBytes = Base64.getDecoder().decode(clipped.getAsJsonArray("content").get(1).getAsJsonObject().get("data").getAsString());
        byte[] emptyBytes = Base64.getDecoder().decode(emptyClip.getAsJsonArray("content").get(1).getAsJsonObject().get("data").getAsString());
        BufferedImage fullImg = ImageIO.read(new ByteArrayInputStream(fullBytes));
        BufferedImage clipImg = ImageIO.read(new ByteArrayInputStream(clipBytes));
        BufferedImage emptyImg = ImageIO.read(new ByteArrayInputStream(emptyBytes));
        assertNotNull(fullImg);
        assertNotNull(clipImg);
        assertNotNull(emptyImg);
        assertFalse(Arrays.equals(fullBytes, clipBytes), "clip_y=0 must change preview PNG");
        assertEquals(64, emptyImg.getWidth());
    }

    @Test void inspectionDiffAndRulesSurviveRepeatedReads() {
        var baseline=call("run_script","{\"script\":\"a = block\\noutput a\",\"replace\":true}");
        assertTrue(text(baseline).contains("baseline"),text(baseline));
        var configured=call("inspect","{\"mode\":\"add_rule\",\"rule\":{\"check\":\"connectivity\"}}");
        assertFalse(configured.get("isError").getAsBoolean(),text(configured));
        assertEquals(host.root.inspectionRules,host.root.copy().inspectionRules);
        assertEquals(host.root.inspectionRules,AssemblyGraph.JSON.fromJson(
                AssemblyGraph.JSON.toJson(host.root),AssemblyGraph.class).inspectionRules);
        var edit=call("run_script","{\"script\":\"b = array geometry=@A step=[3,0,0] count=3\\noutput b\"}");
        assertTrue(text(edit).contains("+2 -0 ~0"),text(edit));
        assertTrue(text(edit).contains("FAIL connectivity"),text(edit));
        assertTrue(text(call("inspect","{\"mode\":\"diff\",\"box\":[0,0,0,3,0,0]}")).contains("outside +1"));
        assertTrue(text(call("inspect","{\"mode\":\"slice\",\"axis\":\"y\",\"at\":0}")).contains("0 6 oak_planks"));
        var image=call("inspect","{\"mode\":\"semantic\",\"views\":[\"bottom\",\"front\"],\"color\":\"diff\"}");
        assertEquals(2,image.getAsJsonArray("content").size(),text(image));
        assertTrue(text(call("inspect","{\"mode\":\"diff\"}")).contains("+2 -0"));
        call("inspect","{\"mode\":\"clear_rules\"}");
        assertNull(host.root.inspectionRules);
    }

    @Test void inspectKeepsStableIssuesAndDoesNotMutateGraph() {
        var edit=call("run_script","{\"script\":\"a = block block=minecraft:stone_brick_wall\\noutput a\",\"replace\":true}");
        assertTrue(text(edit).contains("#1 isolated_post"),text(edit));
        int undo=host.undo.size();
        var sheet=call("inspect","{\"target\":\"issue:1,2\"}");
        assertEquals(2,sheet.getAsJsonArray("content").size(),text(sheet));
        var result=call("inspect","{\"target\":\"issue:1\"}");
        assertEquals(2,result.getAsJsonArray("content").size(),text(result));
        String key=text(result).split("image=")[1];
        var repeated=call("inspect","{\"target\":\"issue:1\",\"if_same\":\""+key+"\"}");
        assertEquals(1,repeated.getAsJsonArray("content").size());
        assertTrue(text(repeated).contains("unchanged"));
        assertTrue(text(call("inspect","{}")).contains("#1 isolated_post"));
        assertEquals(undo,host.undo.size());
        var fixed=call("run_script","{\"script\":\"set @A block=minecraft:stone\"}");
        assertTrue(text(fixed).contains("resolved=2"),text(fixed));
        assertTrue(call("inspect","{\"target\":\"issue:1\"}").get("isError").getAsBoolean());
    }
}
