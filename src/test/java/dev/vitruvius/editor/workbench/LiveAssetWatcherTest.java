package dev.vitruvius.editor.workbench;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class LiveAssetWatcherTest {
    @Test
    void reloadsSimpleVgsSynchronouslyAndReturnsLintReport(@TempDir Path tempDir) throws Exception {
        Path vgs = tempDir.resolve("box.vgs");
        Files.writeString(vgs, """
                b = shape shape=box size=[3,2,3] block=minecraft:stone
                output b
                """, StandardCharsets.UTF_8);

        AtomicReference<LiveAssetWatcher.ReloadResult> seen = new AtomicReference<>();
        try (LiveAssetWatcher watcher = new LiveAssetWatcher(seen::set)) {
            LiveAssetWatcher.ReloadResult res = watcher.reloadFile("test-box", vgs, Map.of());
            assertTrue(res.ok(), () -> "Expected ok, got error: " + res.error());
            assertEquals("test-box", res.placementId());
            assertEquals(18, res.geometry().blocks.size());
            assertNotNull(res.lint());
            assertEquals(0, res.lint().errors());
            assertSame(res, seen.get());
        }
    }

    @Test
    void reportsErrorCleanlyOnInvalidVgs(@TempDir Path tempDir) throws Exception {
        Path bad = tempDir.resolve("bad.vgs");
        Files.writeString(bad, "not_a_real_node = nonexistent_op foo=1\noutput not_a_real_node\n", StandardCharsets.UTF_8);

        try (LiveAssetWatcher watcher = new LiveAssetWatcher(r -> {})) {
            LiveAssetWatcher.ReloadResult res = watcher.reloadFile("bad", bad, Map.of());
            assertFalse(res.ok());
            assertNotNull(res.error());
        }
    }
}
