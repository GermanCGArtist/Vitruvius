package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.AssemblyGraph.Node;
import dev.vitruvius.editor.workbench.AssemblyGraph.Op;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SignTextEvaluatorTest {
    private static GraphEvaluator.Sources signSources() {
        return new GraphEvaluator.Sources() {
            @Override public GraphEvaluator.Geometry load(String path) {
                return new GraphEvaluator.Geometry();
            }

            @Override public Object blockEntity(String state, String signText, String signColor, boolean signGlow) {
                return SignTextData.toTag(false, signText, signColor, signGlow);
            }
        };
    }

    @Test void leavesPlainLiteralTextUntouched() {
        String plain = "SUPPLY A\n16 DC\nbranch(a) / check(1)";
        assertFalse(SignTextEvaluator.isDynamic(plain));
        assertFalse(SignTextEvaluator.isDynamic(""));
        assertFalse(SignTextEvaluator.isDynamic(null));
        assertEquals(plain, SignTextEvaluator.evaluate(plain, p -> {
            throw new AssertionError("Should not resolve channels for plain text");
        }));
        assertNull(SignTextEvaluator.evaluate(null, null));
    }

    @Test void evaluatesExpressionsFormatsBareChAndEscapedBraces() {
        Map<String, Object> env = Map.of(
                "../Stories/value", 6.0,
                "../Ratio/value", 0.3456,
                "../Floor_Block/value", "minecraft:deepslate_bricks",
                "../Pos/value", new Vec3d(10, 64, -5),
                "mod:node/x", 7.0
        );

        assertEquals("{literal}", SignTextEvaluator.evaluate("{{literal}}", null));
        assertEquals("{6}", SignTextEvaluator.evaluate("{{{ch(\"../Stories/value\")}}}", env::get));

        String template = "STORIES: {ch(\"../Stories/value\")}\n"
                + "CHESTS: {ch(\"../Stories/value\") * 280}\n"
                + "RATE: {ch(\"../Ratio/value\"):.1f} ({ch(\"../Ratio/value\"):.0%})\n"
                + "MAT: ch(\"../Floor_Block/value\")";
        String rendered = SignTextEvaluator.evaluate(template, env::get);
        assertEquals("STORIES: 6\nCHESTS: 1680\nRATE: 0.3 (35%)\nMAT: minecraft:deepslate_bricks", rendered);

        // Colon inside ch() path must not be treated as a format separator
        assertEquals("007", SignTextEvaluator.evaluate("{ch(\"mod:node/x\"):03d}", env::get));
        // Vector channel directly vs expression
        assertEquals("10, 64, -5", SignTextEvaluator.evaluate("{ch('../Pos/value')}", env::get));
        // Pure math without channels
        assertEquals("14", SignTextEvaluator.evaluate("{2 + 3 * 4}", null));
    }

    @Test void rejectsMalformedPlaceholdersAndMissingChannels() {
        assertThrows(IllegalArgumentException.class, () -> SignTextEvaluator.evaluate("Hello {1 + 2", null));
        assertThrows(IllegalArgumentException.class, () -> SignTextEvaluator.evaluate("Hello }", null));
        assertThrows(IllegalArgumentException.class, () -> SignTextEvaluator.evaluate("{}", null));
        assertThrows(IllegalArgumentException.class, () -> SignTextEvaluator.evaluate("{1:}", null));
        assertThrows(IllegalArgumentException.class, () -> SignTextEvaluator.evaluate("{1:q}", null));
        assertThrows(IllegalArgumentException.class, () -> SignTextEvaluator.evaluate("{1 +}", null));
        assertThrows(IllegalArgumentException.class, () -> SignTextEvaluator.evaluate("{1 / 0}", null));
        assertThrows(IllegalArgumentException.class, () -> SignTextEvaluator.evaluate("{ch(\"Missing/value\")}", p -> null));
        assertThrows(IllegalArgumentException.class, () -> SignTextEvaluator.evaluate("ch(\"Missing/value\")", p -> null));
        assertThrows(IllegalArgumentException.class, () -> SignTextEvaluator.evaluate("ch(\"unclosed)", p -> 1));
        assertThrows(IllegalArgumentException.class, () -> SignTextEvaluator.evaluate("{ch(\"Vec/value\") + 1}", p -> new Vec3d(1, 2, 3)));
        assertThrows(IllegalArgumentException.class, () -> SignTextEvaluator.evaluate("{ch(\"Blk/value\"):.1f}", p -> "minecraft:stone"));
    }

    @Test void resolvesRelativeAndStringChannelsInsideGraphAndIsEvaluationCacheSafe() {
        AssemblyGraph g = new AssemblyGraph();
        Node stories = g.add(Op.NUMBER, "Stories");
        stories.integer = true;
        stories.value = 3;
        Node mat = g.add(Op.BLOCK_STATE, "Floor_Block");
        mat.block = "minecraft:polished_andesite";
        Node size = g.add(Op.VECTOR_INPUT, "Size");
        size.vector = new Vec3d(31, 48.5, 31);
        Node box = g.add(Op.SHAPE, "Box");
        box.vector = new Vec3d(5, 7, 9);

        Node subAsm = g.add(Op.ASSEMBLY, "Signs");
        AssemblyGraph sub = subAsm.assembly;
        Node dynSign = sub.add(Op.BLOCK, "DynSign");
        dynSign.block = "minecraft:oak_wall_sign[facing=east]";
        dynSign.signText = "DUMP FLOORS: {ch(\"../Stories/value\")}\n"
                + "CHESTS: {ch(\"../Stories/value\") * 280}\n"
                + "HEIGHT: {ch(\"../Size/value.y\"):.1f} / {ch(\"../Box/size.z\")}\n"
                + "ch(\"../Floor_Block/value\")";
        Node staticSign = sub.add(Op.BLOCK, "StaticSign");
        staticSign.block = "minecraft:oak_wall_sign[facing=west]";
        staticSign.signText = "STATIC HEADER\nNO EXPR";
        Node movedStatic = sub.add(Op.TRANSFORM, "MoveStatic").wire("geometry", staticSign);
        movedStatic.vector = new Vec3d(2, 0, 0);
        Node subMerge = sub.add(Op.MERGE, "SubMerge").wire("upper", movedStatic).wire("lower", dynSign);
        sub.find(sub.output).wire("geometry", subMerge);

        g.output = g.add(Op.OUTPUT, "Assembly Output").wire("geometry", subAsm).id;

        EvaluationCache cache = new EvaluationCache();
        GraphEvaluator.Sources sources = signSources();

        GraphEvaluator eval1 = new GraphEvaluator(g.copy(), sources).cached(cache);
        GraphEvaluator.Geometry geo1 = eval1.geometry(g.output);
        cache.retain(g);

        var label1 = SignTextData.extract(Vec3i.ZERO, geo1.blocks.get(Vec3i.ZERO).state(), geo1.blocks.get(Vec3i.ZERO).blockEntity());
        assertNotNull(label1);
        assertEquals("DUMP FLOORS: 3", label1.lines()[0]);
        assertEquals("CHESTS: 840", label1.lines()[1]);
        assertEquals("HEIGHT: 48.5 / 9", label1.lines()[2]);
        assertEquals("minecraft:polished_andesite", label1.lines()[3]);

        var staticLabel1 = SignTextData.extract(new Vec3i(2, 0, 0),
                geo1.blocks.get(new Vec3i(2, 0, 0)).state(), geo1.blocks.get(new Vec3i(2, 0, 0)).blockEntity());
        assertNotNull(staticLabel1);
        assertEquals("STATIC HEADER", staticLabel1.lines()[0]);
        assertEquals("NO EXPR", staticLabel1.lines()[1]);

        // Second evaluation with unchanged inputs: must NOT throw NPE in EvaluationCache.reuse()!
        GraphEvaluator eval2 = new GraphEvaluator(g.copy(), sources).cached(cache);
        GraphEvaluator.Geometry geo2 = eval2.geometry(g.output);
        cache.retain(g);
        // Static sign inside cache is reused (not in child computed), while dynamic sign recomputes cleanly
        var label2 = SignTextData.extract(Vec3i.ZERO, geo2.blocks.get(Vec3i.ZERO).state(), geo2.blocks.get(Vec3i.ZERO).blockEntity());
        assertNotNull(label2);
        assertEquals("DUMP FLOORS: 3", label2.lines()[0]);

        // Update referenced values: dynamic sign updates immediately
        stories.value = 6;
        mat.block = "minecraft:deepslate_tiles";
        GraphEvaluator eval3 = new GraphEvaluator(g.copy(), sources).cached(cache);
        GraphEvaluator.Geometry geo3 = eval3.geometry(g.output);
        var label3 = SignTextData.extract(Vec3i.ZERO, geo3.blocks.get(Vec3i.ZERO).state(), geo3.blocks.get(Vec3i.ZERO).blockEntity());
        assertNotNull(label3);
        assertEquals("DUMP FLOORS: 6", label3.lines()[0]);
        assertEquals("CHESTS: 1680", label3.lines()[1]);
        assertEquals("minecraft:deepslate_tiles", label3.lines()[3]);
    }
}
