package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.AssemblyGraph.Op;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SignTextDataTest {
    @Test
    void splitsAndPadsFourLines() {
        assertArrayEquals(new String[]{"A", "B", "", ""}, SignTextData.splitLines("A\nB"));
        assertArrayEquals(new String[]{"1", "2", "3", "4"}, SignTextData.splitLines("1\r\n2\r\n3\r\n4\r\n5"));
        assertFalse(SignTextData.hasText(SignTextData.splitLines("   \n")));
        assertTrue(SignTextData.hasText(SignTextData.splitLines("\nOK")));
    }

    @Test
    void buildsWaxedSignTagAndExtractsWallSignLabel() {
        CompoundTag tag = SignTextData.toTag(false, "SUPPLY A\n16 DC", "white", true);
        assertEquals("minecraft:sign", tag.getStringOr("id", ""));
        assertTrue(tag.getBooleanOr("is_waxed", false));
        CompoundTag front = tag.getCompound("front_text").orElseThrow();
        assertEquals("white", front.getStringOr("color", ""));
        assertTrue(front.getBooleanOr("has_glowing_text", false));
        ListTag msgs = front.getList("messages").orElseThrow();
        assertEquals(4, msgs.size());
        assertEquals("SUPPLY A", msgs.getStringOr(0, ""));
        assertEquals("16 DC", msgs.getStringOr(1, ""));

        SignTextData.Label south = SignTextData.extract(
                new Vec3i(10, 5, 20), "minecraft:oak_wall_sign[facing=south]", tag);
        assertNotNull(south);
        assertEquals(0, south.normal().x(), 1e-6);
        assertEquals(1, south.normal().z(), 1e-6);
        assertEquals(20.128, south.center().z(), 1e-3);
        assertEquals("SUPPLY A", south.lines()[0]);
        assertTrue(south.glow());
        assertEquals(0xFFFFFF, south.rgb());
    }

    @Test
    void extractsStandingRotationAndJsonComponents() {
        CompoundTag tag = new CompoundTag();
        CompoundTag front = new CompoundTag();
        ListTag msgs = new ListTag();
        msgs.add(StringTag.valueOf("{\"text\":\"CRAFT\",\"extra\":[\"ING\"]}"));
        msgs.add(StringTag.valueOf("\"LINE 2\""));
        msgs.add(StringTag.valueOf("PLAIN"));
        msgs.add(StringTag.valueOf(""));
        front.put("messages", msgs);
        front.putString("color", "yellow");
        tag.put("front_text", front);

        SignTextData.Label label = SignTextData.extract(
                new Vec3i(0, 0, 0), "minecraft:oak_sign[rotation=8]", tag);
        assertNotNull(label);
        assertEquals(0, label.normal().x(), 1e-6);
        assertEquals(-1, label.normal().z(), 1e-6);
        assertEquals("CRAFTING", label.lines()[0]);
        assertEquals("LINE 2", label.lines()[1]);
        assertEquals("PLAIN", label.lines()[2]);
    }

    @Test
    void graphScriptRoundTripsSignTextAndEvaluatesBlockEntity() {
        AssemblyGraph g = new AssemblyGraph();
        g.output = g.add(Op.OUTPUT, "Assembly Output").id;
        String script = """
                s = block name="S1" block="minecraft:oak_wall_sign[facing=east]" signText="STAIRS\\nUP / DOWN" signColor="white" signGlow=true
                output s
                """;
        GraphScript.run(g, script);
        var node = g.nodes.stream().filter(n -> n.op == Op.BLOCK).findFirst().orElseThrow();
        assertEquals("STAIRS\nUP / DOWN", node.signText);
        assertEquals("white", node.signColor);
        assertTrue(node.signGlow);

        String dumped = GraphScript.dump(g, g.output);
        AssemblyGraph g2 = new AssemblyGraph();
        g2.output = g2.add(Op.OUTPUT, "Assembly Output").id;
        GraphScript.run(g2, dumped);
        var n2 = g2.nodes.stream().filter(n -> n.op == Op.BLOCK).findFirst().orElseThrow();
        assertEquals(node.signText, n2.signText);
        assertEquals(node.signColor, n2.signColor);
        assertTrue(n2.signGlow);

        var sources = new GraphEvaluator.Sources() {
            @Override public GraphEvaluator.Geometry load(String path) { return new GraphEvaluator.Geometry(); }
            @Override public Object blockEntity(String state, String text, String color, boolean glow) {
                return SignTextData.toTag(false, text, color, glow);
            }
        };
        var out = new GraphEvaluator(g2, sources).geometry(g2.output);
        var cell = out.blocks.get(Vec3i.ZERO);
        assertNotNull(cell);
        var label = SignTextData.extract(Vec3i.ZERO, cell.state(), cell.blockEntity());
        assertNotNull(label);
        assertEquals("STAIRS", label.lines()[0]);
        assertEquals("UP / DOWN", label.lines()[1]);
    }
}
