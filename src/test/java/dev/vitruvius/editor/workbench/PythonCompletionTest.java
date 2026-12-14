package dev.vitruvius.editor.workbench;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PythonCompletionTest {
    private static final List<String> BLOCKS = List.of(
            "minecraft:oak_planks", "minecraft:oak_stairs", "minecraft:stone", "minecraft:stone_bricks", "minecraft:moss_block"
    );

    @Test void completesWritableVsReadOnlyGeometryMethods() {
        var rw = PythonCompletion.complete("geo.", 4, false, BLOCKS);
        assertTrue(rw.autoTrigger());
        assertTrue(rw.items().stream().anyMatch(i -> i.label().equals("set")));
        assertTrue(rw.items().stream().anyMatch(i -> i.label().equals("fill")));

        var ro = PythonCompletion.complete("geo1.", 5, false, BLOCKS);
        assertTrue(ro.autoTrigger());
        assertTrue(ro.items().stream().anyMatch(i -> i.label().equals("blocks")));
        assertFalse(ro.items().stream().anyMatch(i -> i.label().equals("set")));
        assertFalse(ro.items().stream().anyMatch(i -> i.label().equals("clear")));
    }

    @Test void completesMathRandomAndLocalSymbols() {
        var m = PythonCompletion.complete("math.s", 6, false, BLOCKS);
        assertEquals("sin", m.items().getFirst().label());

        var r = PythonCompletion.complete("random.rand", 11, false, BLOCKS);
        assertTrue(r.items().stream().anyMatch(i -> i.label().equals("randint")));

        String script = """
                def arch_step(idx, radius=4):
                    return idx * radius
                wall_height = 8
                for x, y, z, blk in geo1.blocks():
                    ar""";
        var local = PythonCompletion.complete(script, script.length(), false, BLOCKS);
        assertTrue(local.items().stream().anyMatch(i -> i.label().equals("arch_step") && i.kind() == PythonCompletion.Kind.FUNCTION));

        String varPrefix = script.substring(0, script.length() - 2) + "wa";
        var varCtx = PythonCompletion.complete(varPrefix, varPrefix.length(), false, BLOCKS);
        assertTrue(varCtx.items().stream().anyMatch(i -> i.label().equals("wall_height") && i.kind() == PythonCompletion.Kind.LOCAL));
    }

    @Test void completesMinecraftBlockIdsInsideQuotes() {
        String code = "geo.set(0, 0, 0, \"minecraft:stone";
        var ctx = PythonCompletion.complete(code, code.length(), false, BLOCKS);
        assertTrue(ctx.autoTrigger());
        assertEquals(List.of("minecraft:stone", "minecraft:stone_bricks"),
                ctx.items().stream().map(PythonCompletion.Item::label).toList());
    }

    @Test void computesCalltipWithActiveArgIndex() {
        String c1 = "geo.fill(0, 1, 2, ";
        var tip1 = PythonCompletion.calltip(c1, c1.length());
        assertNotNull(tip1);
        assertEquals("fill", tip1.name());
        assertEquals(3, tip1.activeArg());

        String c2 = "noise(x, y, z, scale=";
        var tip2 = PythonCompletion.calltip(c2, c2.length());
        assertNotNull(tip2);
        assertEquals("noise", tip2.name());
        assertEquals(3, tip2.activeArg());

        String nested = "geo.set(round(a, 2), ";
        var tip3 = PythonCompletion.calltip(nested, nested.length());
        assertNotNull(tip3);
        assertEquals("set", tip3.name());
        assertEquals(1, tip3.activeArg());
    }
}
