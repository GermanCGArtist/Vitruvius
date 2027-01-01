package dev.vitruvius.editor.workbench;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class WorkbenchCliTest {
    private static String runCli(String input, int expectedCode, String... args) {
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        int code = WorkbenchCli.run(
                args,
                new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(outBuf, true, StandardCharsets.UTF_8),
                new PrintStream(errBuf, true, StandardCharsets.UTF_8));
        String out = outBuf.toString(StandardCharsets.UTF_8);
        String err = errBuf.toString(StandardCharsets.UTF_8);
        assertEquals(expectedCode, code, "stdout:\n" + out + "\nstderr:\n" + err);
        return code == 0 ? out : err;
    }

    @Test void runValidateDumpEvalAndSliceEndToEnd(@TempDir Path dir) throws Exception {
        Path lasm = dir.resolve("tower.lasm");
        String script = """
                base = shape shape=box size=[3,2,3] block=minecraft:stone_bricks
                row = array geometry=base step=[4,0,0] count=2
                output row
                """;
        String runOut = runCli(script, 0, "run", "-", "--out", lasm.toString(), "--eval", "--stats", "--slice", "0");
        assertTrue(Files.isRegularFile(lasm));
        assertTrue(runOut.contains("blocks=36"), runOut);
        assertTrue(runOut.contains("Layer y=0"), runOut);
        assertTrue(runOut.contains("minecraft:stone_bricks"), runOut);

        String valOut = runCli("", 0, "validate", lasm.toString());
        assertTrue(valOut.contains("OK:"), valOut);

        String dumpOut = runCli("", 0, "dump", lasm.toString());
        assertTrue(dumpOut.contains("array"), dumpOut);
        assertTrue(dumpOut.contains("output row"), dumpOut);

        String evalOut = runCli("", 0, "eval", lasm.toString(), "--node", "Base");
        assertTrue(evalOut.contains("blocks=18"), evalOut);

        String typesOut = runCli("", 0, "types", "python");
        assertTrue(typesOut.contains("PYTHON"), typesOut);
        assertTrue(typesOut.contains("geo.set"), typesOut);
    }

    @Test void reportsErrorsWithNonZeroExitCode() {
        String err = runCli("x = nope", 1, "run", "-");
        assertTrue(err.contains("ERROR:"), err);
    }

    @Test void examplesEvaluateWithTheirHandles(@TempDir Path dir) {
        Path file = dir.resolve("pipe.lasm");
        runCli("", 0, "example", "ice_pipe", file.toString());
        assertTrue(Files.isRegularFile(file));
        String out = runCli("", 0, "eval", file.toString());
        assertTrue(out.contains("handles"), out);
    }

    @Test void validateVgsStrictEvaluatesAndFailsOnBlockingDiagnostic(@TempDir Path dir) throws Exception {
        Path vgs = dir.resolve("bad.vgs");
        Files.writeString(vgs, """
                p = python name="Fail"
                code p <<<
                geo.set(0, 0, 0, "minecraft:stone")
                validation.error("bad-span", "Bad span", "Forced blocking error")
                >>>
                output p
                """, StandardCharsets.UTF_8);
        // Without --strict, parse/graph validation passes
        runCli("", 0, "validate", vgs.toString());
        // With --strict, evaluation runs and fails with exit code 3
        runCli("", 3, "validate", vgs.toString(), "--strict");
    }
}
