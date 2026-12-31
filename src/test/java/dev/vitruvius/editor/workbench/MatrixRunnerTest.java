package dev.vitruvius.editor.workbench;

import com.google.gson.JsonPrimitive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MatrixRunnerTest {
    @Test
    void runsMatrixAndWritesHtmlMdAndJsonReports(@TempDir Path tempDir) throws Exception {
        Path vgs = tempDir.resolve("cube.vgs");
        Files.writeString(vgs, """
                sz = number_input name="Size" integer=true value=3
                v = combine_xyz x=sz y=3 z=3
                b = shape shape=box size=v block=minecraft:stone
                output b
                """, StandardCharsets.UTF_8);

        Path outDir = tempDir.resolve("matrix-out");
        List<MatrixRunner.Preset> presets = List.of(
                new MatrixRunner.Preset("default", Map.of()),
                new MatrixRunner.Preset("wide", Map.of("Size", new JsonPrimitive(5)))
        );

        MatrixRunner.RunResult run = MatrixRunner.run(vgs, presets, outDir, 128, true);
        assertEquals(2, run.results().size());
        assertEquals(0, run.failedCount());
        assertTrue(Files.isRegularFile(run.htmlReport()));
        assertTrue(Files.isRegularFile(run.mdReport()));
        assertTrue(Files.isRegularFile(run.jsonReport()));
        assertTrue(Files.readString(run.mdReport()).contains("default"));
        assertTrue(Files.readString(run.htmlReport()).contains("wide"));
    }
}
