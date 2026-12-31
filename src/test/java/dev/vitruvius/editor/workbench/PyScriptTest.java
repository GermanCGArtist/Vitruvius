package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import org.junit.jupiter.api.Test;

import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static org.junit.jupiter.api.Assertions.*;

class PyScriptTest {
    private static PyScript run(String code) {
        PyScript py = new PyScript(1_000_000, 1, null);
        py.run(code);
        return py;
    }

    @Test void cachedProgramKeepsDefaultsAndGlobalsPrivateToEachRun() {
        String code = """
                def append(x, items=[]):
                    items.append(x)
                    return len(items)
                first = append(seed)
                second = append(seed)
                """;
        PyScript.check(code);
        java.util.stream.IntStream.range(0, 32).parallel().forEach(i -> {
            var py = new PyScript(1000, i, null).set("seed", (long) i);
            py.run(code);
            assertEquals(1L, py.get("first"));
            assertEquals(2L, py.get("second"));
        });
    }

    @Test void positionalCallsPreserveShadowingClosureAndEarlyReturn() {
        var py = run("""
                x = 7
                def factory(x):
                    if x == None:
                        return x
                    return lambda y: x + y
                missing = factory(None)
                plus = factory(3)
                total = plus(4) + plus(y=2)
                text = 'abcdef'
                parts = (text[2:2], text[1:-1], text[::-2])
                """);
        assertNull(py.get("missing"));
        assertEquals(12L, py.get("total"));
        assertEquals(java.util.List.of("", "bcde", "fdb"), ((PyScript.Tuple) py.get("parts")).items());
    }

    @Test void finalReturnStillConsumesStatementBudget() {
        String code = "def f(x):\n    return x\nf(1)";
        assertThrows(PyScript.PyError.class, () -> new PyScript(3, 0, null).run(code));
        new PyScript(4, 0, null).run(code);
    }

    @Test void bulkFillCancelsAndSharedCellsPreserveState() {
        assertThrows(java.util.concurrent.CancellationException.class, () ->
                PythonNode.run("geo.fill(0,0,0,99,99,99,'stone')",null,null,0,0,0,0,()->true));
        var result=PythonNode.run("""
                geo.fill(0,0,0,3,3,3,'stone')
                geo.set(0,0,0,'dirt')
                geo.set(1,0,0,'minecraft:glass')
                """,null,null,0,0,0,0,null);
        var blocks=result.geometry().blocks;
        assertEquals(64,blocks.size());
        assertEquals("minecraft:dirt",blocks.get(Vec3i.ZERO).state());
        assertEquals("minecraft:glass",blocks.get(new Vec3i(1,0,0)).state());
        assertEquals("minecraft:stone",blocks.get(new Vec3i(2,0,0)).state());
    }

    @Test void wireCullingKeepsCurvesThatBendIntoView() {
        assertFalse(NodeEditor.wireRowsVisible(-100,-80,1,0,100));
        assertTrue(NodeEditor.wireRowsVisible(-10,-20,1,0,100));
        assertTrue(NodeEditor.wireRowsVisible(-500,500,1,0,100));
    }

    @Test void noneShadowsGlobalAndBuiltinNames() {
        assertEquals("None None", run("""
                value = 7
                def f(value):
                    max = None
                    print(value, max)
                f(None)
                """).printed().strip());
    }

    @Test void pythonBasics() {
        PyScript py = run("""
                import math
                from random import randint
                def fib(n, memo={}):
                    if n < 2:
                        return n
                    return fib(n - 1) + fib(n - 2)
                xs = [fib(i) for i in range(10) if i % 2 == 0]
                d = {"a": 1, "b": 2}
                d["c"] = d.get("a") + 2
                total = 0
                for k, v in d.items():
                    total += v
                s = f"{total} items, pi={math.pi:.2f}"
                t = (1, 2, 3)
                a, b, c = t
                w = 0
                while True:
                    w += 1
                    if w > 4:
                        break
                sl = xs[1:3]
                neg = xs[-1]
                cond = "yes" if 3 > 2 else "no"
                chained = 1 < 2 < 3
                div = 7 // 2, 7 / 2, -7 % 3, 2 ** 10
                names = sorted(["b", "a", "c"], reverse=True)
                lam = list(map(lambda q: q * 2, [1, 2]))
                print("done", total)
                """);
        assertEquals(PyScript.repr(py.get("xs")), "[0, 1, 3, 8, 21]");
        assertEquals(6L, py.get("total"));
        assertEquals("6 items, pi=3.14", py.get("s"));
        assertEquals(5L, py.get("w"));
        assertEquals("[1, 3]", PyScript.repr(py.get("sl")));
        assertEquals(21L, py.get("neg"));
        assertEquals("yes", py.get("cond"));
        assertEquals(true, py.get("chained"));
        assertEquals("(3, 3.5, 2, 1024)", PyScript.repr(py.get("div")));
        assertEquals("['c', 'b', 'a']", PyScript.repr(py.get("names")));
        assertEquals("[2, 4]", PyScript.repr(py.get("lam")));
        assertEquals("done 6\n", py.printed());
    }

    @Test void errorsCarryTheLine() {
        var e = assertThrows(PyScript.PyError.class, () -> run("x = 1\ny = x + undefined_name\n"));
        assertEquals(2, e.line);
        var syntax = assertThrows(PyScript.PyError.class, () -> PyScript.check("for i in range(3)\n    pass"));
        assertTrue(syntax.getMessage().contains("':'"), syntax.getMessage());
        var loop = assertThrows(PyScript.PyError.class, () -> run("while True:\n    pass"));
        assertTrue(loop.getMessage().contains("ran too long"), loop.getMessage());
    }

    @Test void globalsAndScopes() {
        PyScript py = run("""
                count = 0
                def bump():
                    global count
                    count += 1
                bump(); bump()
                def local():
                    count = 99
                    return count
                r = local()
                """);
        assertEquals(2L, py.get("count"));
        assertEquals(99L, py.get("r"));
    }

    @Test void pythonNodeBuildsBlocks() {
        var g = new AssemblyGraph();
        var base = g.add(Op.BLOCK, "Base");
        var py = g.add(Op.PYTHON, "Python").wire("geometry", base);
        py.code = """
                for x in range(int(a)):
                    geo.set(x, 1, 0, "stone")
                print(geo.count(), geo1.count())
                n = noise(1, 2, 3)
                assert 0 <= n <= 1
                geo.add_to_group("top", 0, 1, 0)
                """;
        py.mathA = 4;
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", py).id;
        var geo = new GraphEvaluator(g, p -> { throw new IllegalArgumentException(); }).geometry(g.output);
        assertEquals(5, geo.blocks.size());
        assertEquals("minecraft:stone", geo.blocks.get(new Vec3i(3, 1, 0)).state());
        assertEquals("5 1\n", PythonNode.printed(py.id));
        assertTrue(geo.groups.get("top").contains(new Vec3i(0, 1, 0)));
        g.validate();
    }

    @Test void pythonSetAndFillKeepGroupsButMergeAndRemoveDoNot() {
        var g = new AssemblyGraph();
        var tag = g.add(Op.PYTHON, "Tag");
        tag.code = """
                for x in range(4):
                    geo.set(x, 0, 0, "stone")
                    geo.add_to_group("wall", x, 0, 0)
                """;
        var paint = g.add(Op.PYTHON, "Paint").wire("geometry", tag);
        paint.code = """
                for x, y, z in geo.group("wall"):
                    geo.set(x, y, z, "glass")
                geo.fill(1, 0, 0, 1, 0, 0, "dirt")
                geo.fill(2, 0, 0, 2, 0, 0, None)
                other = new_geo()
                other.set(3, 0, 0, "gold_block")
                geo.merge(other)
                print(len(geo.group("wall")))
                """;
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", paint).id;
        var geo = new GraphEvaluator(g, p -> { throw new IllegalArgumentException(); }).geometry(g.output);
        assertEquals("minecraft:glass", geo.blocks.get(new Vec3i(0, 0, 0)).state());
        assertEquals("minecraft:dirt", geo.blocks.get(new Vec3i(1, 0, 0)).state());
        assertEquals(java.util.Set.of(new Vec3i(0, 0, 0), new Vec3i(1, 0, 0)), geo.groups.get("wall"));
        assertEquals("2\n", PythonNode.printed(paint.id));
    }

    @Test void pythonNodeErrorsPinToTheNode() {
        var g = new AssemblyGraph();
        var py = g.add(Op.PYTHON, "Python");
        py.code = "geo1.set(0, 0, 0, 'stone')";
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", py).id;
        var e = assertThrows(GraphEvaluator.NodeError.class, () -> new GraphEvaluator(g, p -> null).geometry(g.output));
        assertEquals(py.id, e.nodeId);
        assertTrue(e.getMessage().contains("read only"), e.getMessage());
    }

    @Test void defaultScriptRuns() {
        var r = PythonNode.run(PythonNode.DEFAULT_CODE, null, null, 0, 0, 0, 0, null);
        assertTrue(r.geometry().blocks.size() > 256);
    }

    @Test void parsesAndEvaluatesScriptParamsAndDynamicSockets() {
        var g = new AssemblyGraph();
        var py = g.add(Op.PYTHON, "ParamPy");
        py.code = """
                # @param form choice "Form" Tree Shrub default=Shrub
                # @param height int "Height" 10 2 30
                # @param scale float "Scale" 1.5 0.5 3.0
                # @param cap bool "Add Cap" true
                # @param mat block "Material" "minecraft:tuff"
                for y in range(height):
                    geo.set(0, y, 0, mat)
                if cap:
                    geo.set(0, height, 0, "minecraft:moss_carpet")
                print(form, height, scale, cap, mat, seed)
                """;
        assertEquals(java.util.List.of("geometry", "geometry2", "curve1", "seed", "form", "height", "scale", "cap", "mat"), py.sockets());
        assertEquals(Type.NUMBER, py.inputType("form"));
        assertEquals(Type.NUMBER, py.inputType("seed"));
        assertEquals(Type.BLOCK_STATE, py.inputType("mat"));
        assertEquals("Form", py.socketLabel("form"));
        assertEquals("Material", py.socketLabel("mat"));

        var hNode = g.add(Op.NUMBER, "H");
        hNode.value = 5;
        var matNode = g.add(Op.BLOCK_STATE, "Mat");
        matNode.block = "minecraft:andesite";
        var seedNode = g.add(Op.NUMBER, "Seed");
        seedNode.value = 77;
        py.wire("height", hNode).wire("mat", matNode).wire("seed", seedNode);
        g.output = g.add(Op.OUTPUT, "Out").wire("geometry", py).id;
        g.validate();

        var geo = new GraphEvaluator(g, p -> { throw new IllegalArgumentException(); }).geometry(g.output);
        assertEquals(6, geo.blocks.size());
        assertEquals("minecraft:andesite", geo.blocks.get(new Vec3i(0, 0, 0)).state());
        assertEquals("minecraft:moss_carpet", geo.blocks.get(new Vec3i(0, 5, 0)).state());
        assertEquals("1 5 1.5 True minecraft:andesite 77\n", PythonNode.printed(py.id));
    }

    @Test void treeAndShrubSnippetRunsAllFormsAndSpecies() {
        var snippet = PythonCompletion.SNIPPETS.stream()
                .filter(s -> s.name().equals("Tree & Shrub Generator"))
                .findFirst().orElseThrow();
        var params = PythonNode.parseParams(snippet.code());
        assertEquals(7, params.size());
        assertEquals(java.util.List.of("Tree", "Shrub"), params.get(0).choices());
        assertEquals(java.util.List.of("Oak", "Pine", "Willow", "Ancient", "Pale Oak", "Birch"), params.get(1).choices());

        // Pale Oak tree uses non-wood stone blocks (tuff/andesite/cobblestone/basalt) and pale_hanging_moss
        var paleTree = PythonNode.run(snippet.code(), null, null, 0, 0, 0, 42,
                java.util.Map.of("form", 0, "species", 4, "height", 16, "spread", 1.0, "details", true, "bark_override", "", "leaf_override", ""),
                null, null);
        assertTrue(paleTree.geometry().blocks.size() > 300);
        boolean hasStoneBark = paleTree.geometry().blocks.values().stream()
                .map(GraphEvaluator.Cell::state)
                .anyMatch(s -> s.contains("tuff") || s.contains("andesite") || s.contains("cobblestone") || s.contains("basalt"));
        assertTrue(hasStoneBark, "Pale Oak should blend non-wood stone blocks");

        // Shrub mode for Pale Oak with bark override
        var shrub = PythonNode.run(snippet.code(), null, null, 0, 0, 0, 12,
                java.util.Map.of("form", 1, "species", 4, "height", 5, "spread", 1.0, "details", true, "bark_override", "minecraft:calcite", "leaf_override", ""),
                null, null);
        assertTrue(shrub.geometry().blocks.size() > 30);
        assertTrue(shrub.geometry().bounds().size().y() <= 9, "Shrub should stay low: " + shrub.geometry().bounds());
        assertTrue(shrub.geometry().blocks.values().stream().anyMatch(c -> c.state().equals("minecraft:calcite")));
    }

    @Test void aPastedGraphScriptKeepsOnlyItsPython() throws Exception {
        String vgs = java.nio.file.Files.readString(java.nio.file.Path.of("examples/skyscraper_generator.vgs"));
        String py = java.nio.file.Files.readString(java.nio.file.Path.of("examples/skyscraper_generator.py")).replace("\r", "");
        assertEquals(py.stripTrailing() + "\n", PythonNode.unwrapGraphScript(vgs.replace("\r", "")));
        assertEquals(py.stripTrailing() + "\n", PythonNode.unwrapGraphScript(vgs.replace("\r", "").replace("\n", "\r\n")).replace("\r", ""));
        String small = PythonNode.unwrapGraphScript("x = 1\ncode a <<<\n# @param n int \"N\" 3 1 9\ngeo.set(0, 0, 0, 'stone')\n>>>\noutput a\n");
        assertEquals("# @param n int \"N\" 3 1 9\ngeo.set(0, 0, 0, 'stone')\n", small);
        String plain = "s = '<<<'\ngeo.set(0, 0, 0, 'stone')\n";
        assertSame(plain, PythonNode.unwrapGraphScript(plain));
    }
}
