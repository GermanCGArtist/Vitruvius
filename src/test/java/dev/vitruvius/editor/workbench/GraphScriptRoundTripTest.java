package dev.vitruvius.editor.workbench;

import com.google.gson.JsonParser;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.mcp.McpServer;
import org.junit.jupiter.api.Test;

import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static org.junit.jupiter.api.Assertions.*;

class GraphScriptRoundTripTest {
    private static GraphEvaluator eval(AssemblyGraph g) {
        return new GraphEvaluator(g, path -> { throw new IllegalArgumentException("Missing source " + path); });
    }

    @Test void dumpsAndRoundTripsShelfWithNestedAssembly() {
        AssemblyGraph original = AssemblyGraph.shelf();
        String dumped = GraphScript.dump(original, original.output);

        AssemblyGraph rebuilt = new AssemblyGraph();
        rebuilt.output = rebuilt.add(Op.OUTPUT, "Assembly Output").id;
        GraphScript.run(rebuilt, dumped);
        rebuilt.validate();

        var expected = eval(original).geometry(original.output).blocks;
        var actual = eval(rebuilt).geometry(rebuilt.output).blocks;
        assertEquals(expected, actual, "Dumped script:\n" + dumped);
    }

    @Test void dumpsAndRoundTripsRepeatPythonSeparateXyzAndExpressions() {
        AssemblyGraph g = new AssemblyGraph();
        Node count = g.add(Op.NUMBER, "Pillars"); count.value = 3; count.integer = true;
        Node v = g.add(Op.VECTOR, "Size"); v.vector = new Vec3d(2, 4, 6);
        Node sep = g.add(Op.SEPARATE_XYZ, "Parts").wire("vector", v);
        Node py = g.add(Op.PYTHON, "Tile").wire("a", sep, 1);
        py.code = """
                geo.clear()
                for y in range(int(a)):
                    geo.set(0, y, 0, "minecraft:stone_bricks")
                """;
        Node rep = g.add(Op.REPEAT, "Row");
        rep.wire(rep.sockets().get(1), py);
        rep.refs.put("count", "=ch(\"" + count.id + "/value\")");
        g.output = g.add(Op.OUTPUT, "Assembly Output").wire("geometry", rep).id;

        String dumped = GraphScript.dump(g, py.id);
        assertTrue(dumped.contains("code tile <<<"), dumped);
        assertTrue(dumped.contains("display tile"), dumped);
        assertTrue(dumped.contains("enter row fresh"), dumped);
        assertTrue(dumped.contains("=ch(\\\"Pillars/value\\\")") || dumped.contains("Pillars/value"), dumped);

        AssemblyGraph rebuilt = new AssemblyGraph();
        rebuilt.output = rebuilt.add(Op.OUTPUT, "Assembly Output").id;
        var outcome = GraphScript.run(rebuilt, dumped);
        rebuilt.validate();
        assertNotNull(outcome.display());

        var expected = eval(g).geometry(g.output).blocks;
        var actual = eval(rebuilt).geometry(rebuilt.output).blocks;
        assertEquals(expected, actual, "Dumped script:\n" + dumped);
    }

    @Test void mcpGetGraphSupportsScriptFormat() {
        var host = new WorkbenchToolsTest.FakeHost();
        var server = new McpServer("vitruvius", "test", WorkbenchTools.INSTRUCTIONS);
        new WorkbenchTools(host).register(server);

        var res = server.handle(JsonParser.parseString(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"get_graph\",\"arguments\":{\"format\":\"script\"}}}"))
                .getAsJsonObject().getAsJsonObject("result");
        String txt = res.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString();
        assertTrue(txt.startsWith("# Test"), txt);
        assertTrue(txt.contains("| level: top level"), txt);
        assertTrue(txt.contains("shape_generator = shape"), txt);
        assertTrue(txt.contains("output shape_generator"), txt);
        assertEquals(Vec3i.ZERO, Vec3i.ZERO);
    }
}
