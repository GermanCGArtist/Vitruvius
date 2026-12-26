package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.workbench.AssemblyGraph.Op;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class VgsReloadTest {
    @Test
    void loadsVgsFileAndListsOnlyVgs(@TempDir Path dir) throws Exception {
        Path vgs = dir.resolve("tower.vgs");
        Files.writeString(vgs, """
                base = shape shape=box size=[3,4,3] block=minecraft:stone_bricks
                output base
                display base
                """, StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("ignore.lasm"), "{}", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve(".hidden.vgs"), "b = block\noutput b", StandardCharsets.UTF_8);

        assertTrue(VgsReload.isVgs(vgs));
        assertTrue(VgsReload.isAssemblyFile(vgs));
        assertEquals("tower", VgsReload.stripExtension("tower.vgs"));
        assertEquals("tower", VgsReload.stripExtension("tower.lasm"));
        assertEquals(java.util.List.of(vgs.toAbsolutePath().normalize()), VgsReload.listVgs(dir, 4));

        VgsReload.Loaded loaded = VgsReload.load(vgs);
        assertEquals(2, loaded.graph().nodes.size());
        assertNotNull(loaded.outcome().display());
        assertEquals("vertical", loaded.graph().layout);
    }

    @Test
    void replaceLevelClearsOldNodesPreservesOutputIdAndRollsBackOnError() {
        AssemblyGraph g = new AssemblyGraph();
        var oldBlock = g.add(Op.BLOCK, "OldBlock");
        String originalOutId = g.add(Op.OUTPUT, "Assembly Output").wire("geometry", oldBlock).id;
        g.output = originalOutId;

        var outcome = VgsReload.replaceLevel(g, """
                wall = shape shape=box size=[2,2,2] block=minecraft:oak_planks
                output wall
                """);
        assertEquals(originalOutId, g.output);
        assertEquals(2, g.nodes.size(), "OldBlock must be removed, not kept alongside Wall");
        assertNull(GraphOps.find(g, "OldBlock"));
        assertNotNull(GraphOps.find(g, "Wall"));
        assertNotNull(outcome);

        // Broken script must not mutate the existing graph
        assertThrows(IllegalArgumentException.class, () -> VgsReload.replaceLevel(g, "bad = unknown_node_type"));
        assertNotNull(GraphOps.find(g, "Wall"));
        assertEquals(2, g.nodes.size());
    }
}
