package dev.vitruvius.editor.workbench;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.workbench.AssemblyGraph.Node;
import dev.vitruvius.editor.workbench.AssemblyGraph.Op;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ParamUiSpecTest {
    private static GraphEvaluator.Sources noSources() {
        return path -> new GraphEvaluator.Geometry();
    }

    @Test void initializesOnlyOnInputNodesAndSurvivesLasmAndGraphScriptRoundTrip() throws Exception {
        AssemblyGraph g = new AssemblyGraph();
        Node hda = g.add(Op.ASSEMBLY, "HDA");
        AssemblyGraph sub = hda.assembly;

        Node num = sub.add(Op.NUMBER_INPUT, "Stories");
        num.integer = true;
        num.value = 3;
        num.paramUi.min = 1.0;
        num.paramUi.max = 8.0;
        num.paramUi.step = 1.0;
        num.paramUi.folder = "Sizing";
        num.paramUi.tooltip = "Story count";
        num.paramUi.unit = "stories";

        Node ro = sub.add(Op.NUMBER_INPUT, "Total_Height");
        ro.integer = true;
        ro.refs.put(NodeRefs.VALUE, "=ch(\"Stories/value\") * 8");
        ro.paramUi.folder = "Sizing";
        ro.paramUi.unit = "blocks";
        ro.paramUi.readOnly = true;

        Node vec = sub.add(Op.VECTOR_INPUT, "Offset");
        vec.vector = new Vec3d(2, 4, 6);
        vec.paramUi.min = 0.0;
        vec.paramUi.max = 16.0;
        vec.paramUi.step = 0.5;
        vec.paramUi.folder = "Placement";

        Node blk = sub.add(Op.BLOCK_STATE_INPUT, "Wall");
        blk.block = "minecraft:stone_bricks";
        blk.paramUi.folder = "Materials";
        blk.paramUi.tooltip = "Primary wall block";

        Node box = sub.add(Op.SHAPE, "Box").wire("block", blk);
        sub.find(sub.output).wire("geometry", box);
        g.output = g.add(Op.OUTPUT, "Assembly Output").wire("geometry", hda).id;

        assertNotNull(num.paramUi);
        assertNotNull(vec.paramUi);
        assertNotNull(blk.paramUi);
        assertNull(box.paramUi);
        assertNull(hda.paramUi);

        // .lasm JSON round-trip
        AssemblyIo.Lasm lasm = new AssemblyIo.Lasm("RoundTrip");
        lasm.graph = g;
        String json = AssemblyIo.toJson(lasm);
        AssemblyIo.Lasm parsed = AssemblyIo.fromJson(json);
        assertTrue(lasm.structurallyEquals(parsed));

        Node parsedStories = GraphOps.require(parsed.graph.find(hda.id).assembly, "Stories");
        assertEquals(1.0, parsedStories.paramUi.min);
        assertEquals(8.0, parsedStories.paramUi.max);
        assertEquals(1.0, parsedStories.paramUi.step);
        assertEquals("Sizing", parsedStories.paramUi.folder);
        assertEquals("Story count", parsedStories.paramUi.tooltip);
        assertEquals("stories", parsedStories.paramUi.unit);
        assertFalse(parsedStories.paramUi.readOnly);

        Node parsedRo = GraphOps.require(parsed.graph.find(hda.id).assembly, "Total_Height");
        assertTrue(parsedRo.paramUi.readOnly);
        assertEquals("blocks", parsedRo.paramUi.unit);

        // GraphScript dump + run round-trip
        String dumped = GraphScript.dump(g, g.output);
        assertTrue(dumped.contains("paramUi.min=1"), dumped);
        assertTrue(dumped.contains("paramUi.max=8"), dumped);
        assertTrue(dumped.contains("paramUi.folder=Sizing"), dumped);
        assertTrue(dumped.contains("paramUi.readOnly=true"), dumped);

        AssemblyGraph rebuilt = new AssemblyGraph();
        rebuilt.output = rebuilt.add(Op.OUTPUT, "Assembly Output").id;
        GraphScript.run(rebuilt, dumped);
        rebuilt.validate();

        Node rHda = GraphOps.require(rebuilt, "HDA");
        Node rStories = GraphOps.require(rHda.assembly, "Stories");
        assertEquals(parsedStories.paramUi, rStories.paramUi);
        Node rRo = GraphOps.require(rHda.assembly, "Total_Height");
        assertEquals(parsedRo.paramUi, rRo.paramUi);
    }

    @Test void defaultsDoNotPolluteGraphScriptDumpAndJsonNullClearsBounds() {
        AssemblyGraph g = new AssemblyGraph();
        Node num = g.add(Op.NUMBER_INPUT, "Count");
        num.integer = true;
        num.value = 4;
        g.output = g.add(Op.OUTPUT, "Assembly Output").id;

        String cleanDump = GraphScript.dump(g);
        assertFalse(cleanDump.contains("paramUi"), cleanDump);

        // Set min=0, max=5, then simultaneously raise to min=10, max=20
        GraphOps.setParams(num, JsonParser.parseString("{\"paramUi\":{\"min\":0,\"max\":5}}").getAsJsonObject());
        assertEquals(0.0, num.paramUi.min);
        assertEquals(5.0, num.paramUi.max);

        GraphOps.setParams(num, JsonParser.parseString("{\"paramUi.min\":10,\"paramUi.max\":20}").getAsJsonObject());
        assertEquals(10.0, num.paramUi.min);
        assertEquals(20.0, num.paramUi.max);

        // Clear via JsonNull & GraphScript null
        GraphOps.setParams(num, JsonParser.parseString("{\"paramUi.min\":null}").getAsJsonObject());
        assertNull(num.paramUi.min);
        assertEquals(20.0, num.paramUi.max);

        GraphScript.run(g, "set Count paramUi.max=null");
        assertNull(num.paramUi.max);
        assertFalse(GraphScript.dump(g).contains("paramUi"));

        // Promote NUMBER -> NUMBER_INPUT initializes paramUi immediately
        Node c = g.add(Op.NUMBER, "Const");
        GraphEdits.promote(c);
        assertEquals(Op.NUMBER_INPUT, c.op);
        assertNotNull(c.paramUi);
    }

    @Test void legacyLasmWithoutParamUiInitializesSafelyOnValidate() throws Exception {
        String legacyJson = """
                {
                  "format": 2,
                  "name": "Legacy",
                  "nodes": [],
                  "graph": {
                    "version": 1,
                    "output": "out",
                    "nodes": [
                      { "id": "in1", "op": "NUMBER_INPUT", "name": "Width", "value": 5 },
                      { "id": "blk", "op": "BLOCK", "name": "B" },
                      { "id": "out", "op": "OUTPUT", "name": "Output", "inputs": { "geometry": "blk" } }
                    ]
                  }
                }
                """;
        AssemblyIo.Lasm lasm = AssemblyIo.fromJson(legacyJson);
        Node in1 = lasm.graph.find("in1");
        assertNotNull(in1.paramUi);
        assertNull(in1.paramUi.min);
        assertNull(in1.paramUi.max);
        assertFalse(in1.paramUi.readOnly);
        assertNull(lasm.graph.find("blk").paramUi);
    }

    @Test void evaluatorEnforcesClampingAndReadOnlyForChildAndOverrides() {
        AssemblyGraph g = new AssemblyGraph();
        Node outerVal = g.add(Op.NUMBER, "OuterVal");
        outerVal.value = 99;
        Node outerReadOnlyAttempt = g.add(Op.NUMBER, "OverrideAttempt");
        outerReadOnlyAttempt.value = 999;

        Node hda = g.add(Op.ASSEMBLY, "HDA");
        AssemblyGraph sub = hda.assembly;
        Node clampedPort = sub.add(Op.NUMBER_INPUT, "Clamped");
        clampedPort.integer = true;
        clampedPort.value = 5;
        clampedPort.paramUi.min = 2.0;
        clampedPort.paramUi.max = 10.0;

        Node roPort = sub.add(Op.NUMBER_INPUT, "ReadOnly");
        roPort.integer = true;
        roPort.value = 1;
        roPort.refs.put(NodeRefs.VALUE, "=ch(\"Clamped/value\") * 3");
        roPort.paramUi.readOnly = true;

        Node vecPort = sub.add(Op.VECTOR_INPUT, "Vec");
        vecPort.vector = new Vec3d(-5, 3, 50);
        vecPort.paramUi.min = 0.0;
        vecPort.paramUi.max = 10.0;

        Node b = sub.add(Op.BLOCK, "B");
        Node arr = sub.add(Op.ARRAY, "Arr").wire("geometry", b).wire("count", roPort);
        arr.vector = new Vec3d(1, 0, 0);
        sub.find(sub.output).wire("geometry", arr);

        hda.wire(clampedPort.id, outerVal);
        hda.wire(roPort.id, outerReadOnlyAttempt);
        g.output = g.add(Op.OUTPUT, "Assembly Output").wire("geometry", hda).id;

        GraphEvaluator eval = new GraphEvaluator(g, noSources());
        GraphEvaluator child = eval.child(hda);
        // 99 clamped to 10; readOnly ignores 999 wire and evaluates Clamped * 3 = 30
        assertEquals(10.0, child.evaluate(clampedPort.id));
        assertEquals(30.0, child.evaluate(roPort.id));
        assertEquals(new Vec3d(0, 3, 10), child.evaluate(vecPort.id));
        assertEquals(30, eval.geometry(g.output).blocks.size());

        // Test low bound clamping
        outerVal.value = -5;
        GraphEvaluator evalLow = new GraphEvaluator(g, noSources());
        assertEquals(2.0, evalLow.child(hda).evaluate(clampedPort.id));
        assertEquals(6.0, evalLow.child(hda).evaluate(roPort.id));
        assertEquals(6, evalLow.geometry(g.output).blocks.size());

        // Root-level GraphEvaluator with paramOverrides
        Map<String, JsonElement> overrides = Map.of(
                clampedPort.id, new JsonPrimitive(500),
                roPort.id, new JsonPrimitive(777),
                vecPort.id, JsonParser.parseString("[-10, 4, 25]")
        );
        GraphEvaluator rootEval = new GraphEvaluator(sub, noSources(), overrides);
        assertEquals(10.0, rootEval.evaluate(clampedPort.id));
        assertEquals(30.0, rootEval.evaluate(roPort.id));
        assertEquals(new Vec3d(0, 4, 10), rootEval.evaluate(vecPort.id));
        assertEquals(30, rootEval.geometry(sub.output).blocks.size());
    }

    @Test void paramBindingPropagatesMinMaxAndBlocksReadOnly() {
        AssemblyGraph g = new AssemblyGraph();
        Node num = g.add(Op.NUMBER_INPUT, "Width");
        num.integer = true;
        num.value = 5;
        num.paramUi.min = 2.0;
        num.paramUi.max = 12.0;

        Node py = g.add(Op.PYTHON, "Py");
        py.code = """
                # @param w int "W" 5 1 20
                geo.set(0, 0, 0, "stone")
                """;
        py.wire("w", num);

        Node block = g.add(Op.BLOCK, "Block");
        Node h = g.add(Op.HANDLE, "Handle").wire("geometry", block);
        h.handle.binds.add(new Handle.Binding("value", num.id + "/value", null));
        g.output = g.add(Op.OUTPUT, "Assembly Output").wire("geometry", h).id;

        ParamBinding binding = ParamBinding.of(g, new Origin(List.of(), h.id), num.id + "/value");
        assertTrue(binding.editable());
        assertEquals(2.0, binding.minimum);
        assertEquals(12.0, binding.maximum);

        binding.set(99);
        assertEquals(12.0, num.value);
        binding.set(-5);
        assertEquals(2.0, num.value);

        // Tighter Python limit wins (4..8 inside 2..12)
        py.code = """
                # @param w int "W" 5 4 8
                geo.set(0, 0, 0, "stone")
                """;
        ParamBinding tighterPy = ParamBinding.of(g, new Origin(List.of(), h.id), num.id + "/value");
        assertEquals(4.0, tighterPy.minimum);
        assertEquals(8.0, tighterPy.maximum);

        // Read-only marks binding non-editable
        num.paramUi.readOnly = true;
        ParamBinding roBinding = ParamBinding.of(g, new Origin(List.of(), h.id), num.id + "/value");
        assertFalse(roBinding.editable());
        assertTrue(roBinding.problem.contains("read-only"));
    }

    @Test void conditionsAndExtendedWidgetsWorkAndSupportCurveInputs() {
        AssemblyGraph g = new AssemblyGraph();
        Node curveIn = g.add(Op.CURVE_INPUT, "Route");
        assertNotNull(curveIn.paramUi);
        assertTrue(ParamUiSpec.supports(Op.CURVE_INPUT));

        Node mode = g.add(Op.NUMBER_INPUT, "Mode");
        mode.paramUi.widget = ParamUiSpec.Widget.CHOICE;
        mode.paramUi.choices = List.of("Plain", "Ornate", "Ruined");
        mode.paramUi.visibleWhen = "hasRoof=1 && !flat";
        mode.paramUi.enabledWhen = "stories>=2 || mode!=0";
        mode.paramUi.repair();
        assertEquals(ParamUiSpec.Widget.CHOICE, mode.paramUi.widget);
        assertEquals(3, mode.paramUi.choices.size());

        Map<String, Object> vals = Map.of("hasRoof", 1.0, "flat", 0.0, "stories", 3.0, "mode", 0.0);
        assertTrue(ParamUiSpec.evaluateCondition("hasRoof", vals));
        assertTrue(ParamUiSpec.evaluateCondition("!flat", vals));
        assertTrue(ParamUiSpec.evaluateCondition("hasRoof=1 && !flat", vals));
        assertFalse(ParamUiSpec.evaluateCondition("hasRoof=0", vals));
        assertTrue(ParamUiSpec.evaluateCondition("stories>=2 || mode=2", vals));
        assertFalse(ParamUiSpec.evaluateCondition("stories>5 && mode=2", vals));
        assertTrue(ParamUiSpec.evaluateCondition("HASROOF=1", vals));
        assertTrue(ParamUiSpec.evaluateCondition("", vals));
        assertTrue(ParamUiSpec.evaluateCondition("unknownKey=1", vals));
    }
}
