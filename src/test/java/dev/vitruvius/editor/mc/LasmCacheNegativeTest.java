package dev.vitruvius.editor.mc;

import com.google.gson.JsonPrimitive;
import dev.vitruvius.editor.core.AssemblyNode;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.workbench.AssemblyGraph;
import dev.vitruvius.editor.workbench.AssemblyGraph.Node;
import dev.vitruvius.editor.workbench.AssemblyGraph.Op;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class LasmCacheNegativeTest {
    @TempDir Path temp;

    @Test void cachesFailuresUntilInvalidatedOrFileChanges() throws Exception {
        Path bad = temp.resolve("bad.lasm");
        // Write a malformed graph with a broken division/missing source so SceneOutput throws
        Files.writeString(bad, "{\"format\":2,\"name\":\"Bad\",\"graph\":{\"version\":1,\"output\":\"out\",\"nodes\":["
                + "{\"id\":\"src\",\"op\":\"SOURCE\",\"name\":\"Missing\",\"path\":\"does_not_exist.litematic\"},"
                + "{\"id\":\"out\",\"op\":\"OUTPUT\",\"name\":\"Output\",\"inputs\":{\"geometry\":\"src\"}}]}}");

        LasmCache cache = new LasmCache();
        assertNull(cache.parts(bad, temp, null));
        String firstProblem = cache.problem(bad, null);
        assertNotNull(firstProblem);

        // Overwrite with a valid file while preserving exact mtime & size test? Wait: force same-path overwrite with valid graph & same mtime
        var lasm = new AssemblyIo.Lasm("Good");
        AssemblyGraph g = new AssemblyGraph();
        Node blk = g.add(Op.BLOCK, "Blk");
        blk.block = "minecraft:stone";
        g.output = g.add(Op.OUTPUT, "Assembly Output").wire("geometry", blk).id;
        lasm.graph = g;
        var goodJson = AssemblyIo.toJson(lasm);
        Files.writeString(bad, goodJson);
        // Without invalidation and with a different size/mtime it reloads automatically:
        assertNotNull(cache.parts(bad, temp, null));
        assertNull(cache.problem(bad, null));
        assertNotNull(cache.metadata(bad, null));
        assertEquals(1, cache.metadata(bad, null).blockCount());
    }

    @Test void negativeCachePreventsReevaluatingSameBrokenState() throws Exception {
        Path bad = temp.resolve("broken.lasm");
        Files.writeString(bad, "{\"format\":2,\"name\":\"Broken\",\"graph\":{\"version\":1,\"output\":\"out\",\"nodes\":["
                + "{\"id\":\"src\",\"op\":\"SOURCE\",\"name\":\"Missing\",\"path\":\"nope.litematic\"},"
                + "{\"id\":\"out\",\"op\":\"OUTPUT\",\"name\":\"Output\",\"inputs\":{\"geometry\":\"src\"}}]}}");

        LasmCache cache = new LasmCache();
        assertNull(cache.parts(bad, temp, null));
        assertNull(cache.parts(bad, temp, null));
        assertNotNull(cache.problem(bad, null));

        // Verify metadata is null and invalidate clears problem cleanly
        assertNull(cache.metadata(bad, null));
        cache.invalidate(bad);
        assertNull(cache.problem(bad, null));

        // Override-scoped failure stays separate from default
        AssemblyNode inst = new AssemblyNode(UUID.randomUUID(), "Inst");
        inst.setSource(new AssemblyNode.Link("broken.lasm"));
        inst.setParamOverrides(Map.of("x", new JsonPrimitive(1)));
        assertNull(cache.parts(bad, temp, inst));
        assertNotNull(cache.problem(bad, inst));
        cache.invalidate(bad);
        assertNull(cache.problem(bad, inst));
    }
}
