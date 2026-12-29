package dev.vitruvius.editor.workbench;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vitruvius.editor.io.AssemblyIo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ValidationParityTest {
    private record CliResult(int code, String stdout, String stderr) {}

    private static CliResult runCli(String... args) {
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        int code = WorkbenchCli.run(
                args,
                new ByteArrayInputStream(new byte[0]),
                new PrintStream(outBuf, true, StandardCharsets.UTF_8),
                new PrintStream(errBuf, true, StandardCharsets.UTF_8));
        return new CliResult(code, outBuf.toString(StandardCharsets.UTF_8), errBuf.toString(StandardCharsets.UTF_8));
    }

    @Test
    void cliNonStrictReturnsZeroWhileSceneOutputBlocksWithNonemptyGeometry(@TempDir Path dir) throws Exception {
        Path lasmFile = TestFixtures.writeSyntheticHda(dir, "fork_bridge.lasm");
        AssemblyIo.Lasm asm = AssemblyIo.read(lasmFile);
        Map<String, String> ids = TestFixtures.mapInputNamesToIds(asm.graph);
        Map<String, JsonElement> ov = new LinkedHashMap<>();
        ov.put(ids.get("Branch_Curve"), TestFixtures.syntheticCurveOverride());
        TestFixtures.putInt(ov, ids, "Force_Error", 1);

        Path ovFile = dir.resolve("overrides.json");
        JsonObject ovJson = new JsonObject();
        ov.forEach(ovJson::add);
        Files.writeString(ovFile, ovJson.toString(), StandardCharsets.UTF_8);

        // 1. Default (non-strict) CLI stays backward-compatible: exits 0 and prints nonempty block count
        CliResult nonStrict = runCli("eval", lasmFile.toString(), "--overrides", ovFile.toString());
        assertEquals(0, nonStrict.code(), nonStrict.stderr());
        assertTrue(nonStrict.stdout().contains("blocks="), nonStrict.stdout());
        assertTrue(nonStrict.stdout().contains("blocks placement"), nonStrict.stdout());

        // 2. SceneOutput refuses placement with SceneOutput.Blocked even though geometry is nonempty
        SceneOutput.Blocked blocked = assertThrows(SceneOutput.Blocked.class,
                () -> SceneOutput.evaluate(lasmFile, dir.resolve("cache"), asm, ov));
        assertFalse(blocked.diagnostics().isEmpty());
        assertTrue(blocked.diagnostics().stream().anyMatch(d -> d.id().equals("forced_block")));

        // 3. Opt-in --strict fails with exit code 3 on blocking diagnostics even with nonempty geometry
        Path reportPath = dir.resolve("blocked_report.json");
        CliResult strict = runCli("eval", lasmFile.toString(),
                "--overrides", ovFile.toString(),
                "--strict",
                "--report", reportPath.toString());
        assertEquals(3, strict.code(), "stdout:\n" + strict.stdout() + "\nstderr:\n" + strict.stderr());
        assertTrue(Files.isRegularFile(reportPath));

        JsonObject report = JsonParser.parseString(Files.readString(reportPath, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("BLOCKED", report.get("status").getAsString());
        assertFalse(report.get("placeable").getAsBoolean());
        assertTrue(report.get("blocks").getAsInt() > 0, "blocking report must still report nonempty block count");
        assertTrue(report.getAsJsonObject("componentCounts").size() >= 3);

        JsonArray diags = report.getAsJsonArray("diagnostics");
        assertTrue(diags.size() >= 1);
        JsonObject errDiag = null;
        for (JsonElement e : diags) {
            JsonObject d = e.getAsJsonObject();
            if ("forced_block".equals(d.get("code").getAsString())) errDiag = d;
        }
        assertNotNull(errDiag, "expected forced_block diagnostic in report: " + diags);
        assertEquals("ERROR", errDiag.get("severity").getAsString());
        assertTrue(errDiag.get("blocking").getAsBoolean());
        assertEquals("strip_bridge", errDiag.get("node").getAsString());
        assertFalse(errDiag.get("input").isJsonNull());
        assertTrue(errDiag.has("coordinates") && errDiag.get("coordinates").isJsonArray());
    }

    @Test
    void strictModePassesValidAndWarningOnlyAndFailsUnreadable(@TempDir Path dir) throws Exception {
        // Valid HDA
        Path validFile = TestFixtures.writeSmallArchHda(dir, "arch.lasm");
        Path validReport = dir.resolve("valid.json");
        CliResult valid = runCli("eval", validFile.toString(), "--strict", "--report", validReport.toString());
        assertEquals(0, valid.code(), valid.stderr());
        JsonObject vj = JsonParser.parseString(Files.readString(validReport, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("OK", vj.get("status").getAsString());
        assertTrue(vj.get("placeable").getAsBoolean());
        assertTrue(vj.get("blocks").getAsInt() > 0);

        // Warning-only HDA passes --strict with status WARNING
        Path warnFile = TestFixtures.writeWarningOnlyHda(dir, "warn.lasm");
        Path warnReport = dir.resolve("warn.json");
        CliResult warn = runCli("eval", warnFile.toString(), "--strict", "--report", warnReport.toString());
        assertEquals(0, warn.code(), warn.stderr());
        JsonObject wj = JsonParser.parseString(Files.readString(warnReport, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("WARNING", wj.get("status").getAsString());
        assertTrue(wj.get("placeable").getAsBoolean());
        assertEquals(1, wj.getAsJsonArray("diagnostics").size());

        // Unreadable / corrupt file exits 1 and writes PARSE_ERROR / UNREADABLE report
        Path corrupt = dir.resolve("corrupt.lasm");
        Files.writeString(corrupt, "{not json", StandardCharsets.UTF_8);
        Path corruptReport = dir.resolve("corrupt.json");
        CliResult bad = runCli("eval", corrupt.toString(), "--strict", "--report", corruptReport.toString());
        assertEquals(1, bad.code());
        JsonObject bj = JsonParser.parseString(Files.readString(corruptReport, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("PARSE_ERROR", bj.get("status").getAsString());
        assertFalse(bj.get("placeable").getAsBoolean());

        Path missing = dir.resolve("missing.lasm");
        Path missingReport = dir.resolve("missing.json");
        CliResult miss = runCli("eval", missing.toString(), "--strict", "--report", missingReport.toString());
        assertEquals(1, miss.code());
        JsonObject mj = JsonParser.parseString(Files.readString(missingReport, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("UNREADABLE", mj.get("status").getAsString());
        assertFalse(mj.get("placeable").getAsBoolean());
    }

    @Test
    void deduplicationCollapsesRepeatedDiagnostics() {
        Origin src = new Origin(java.util.List.of(), "n1");
        Diagnostic a = new Diagnostic("dup_err", Diagnostic.Severity.ERROR, "Title", "Msg",
                src, null, java.util.List.of(), java.util.List.of(), java.util.List.of(),
                java.util.List.of(new Vec3d(1, 2, 3)), java.util.List.of(), "Fix it", java.util.List.of(), true, Placement.IDENTITY);
        Diagnostic b = new Diagnostic("dup_err", Diagnostic.Severity.ERROR, "Title", "Msg",
                src, null, java.util.List.of(), java.util.List.of(), java.util.List.of(),
                java.util.List.of(new Vec3d(1, 2, 3)), java.util.List.of(), "Fix it", java.util.List.of(), true, Placement.IDENTITY);
        var dedup = EvaluationReport.deduplicate(java.util.List.of(a, b));
        assertEquals(1, dedup.size());
    }
}
