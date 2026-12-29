package dev.vitruvius.editor.mc;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import dev.vitruvius.editor.core.AssemblyNode;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.workbench.TestFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class EditorValidationStateTest {
    @TempDir Path temp;

    @Test
    void distinguishesValidationBlockedFromParseErrorAndRetainsLastValidPreview() throws Exception {
        Path lasmFile = TestFixtures.writeSyntheticHda(temp, "fork.lasm");
        AssemblyIo.Lasm asm = AssemblyIo.read(lasmFile);
        Map<String, String> ids = TestFixtures.mapInputNamesToIds(asm.graph);

        LasmCache cache = new LasmCache();
        AssemblyNode inst = new AssemblyNode(UUID.randomUUID(), "ForkInst");
        inst.setSource(new AssemblyNode.Link("fork.lasm"));

        Map<String, JsonElement> validOv = new LinkedHashMap<>();
        validOv.put(ids.get("Branch_Curve"), TestFixtures.syntheticCurveOverride());
        TestFixtures.putInt(validOv, ids, "Fork_Offset", 0);
        inst.setParamOverrides(validOv);

        // 1. Valid evaluation succeeds and is exportable
        var validParts = cache.parts(lasmFile, temp, inst);
        assertNotNull(validParts);
        assertFalse(validParts.isEmpty());
        assertNull(cache.problemInfo(lasmFile, inst));
        assertNull(cache.exportBlockReason(lasmFile, inst));

        // 2. Invalid parameter triggers VALIDATION_BLOCKED (NOT UNREADABLE/PARSE_ERROR)
        Map<String, JsonElement> invalidOv = TestFixtures.copyOverrides(validOv);
        TestFixtures.putInt(invalidOv, ids, "Fork_Offset", 9);
        inst.setParamOverrides(invalidOv);

        var staleParts = cache.parts(lasmFile, temp, inst);
        assertNotNull(staleParts, "last valid preview must remain visible when parameters become invalid");
        assertEquals(validParts.size(), staleParts.size());

        LasmCache.ProblemInfo info = cache.problemInfo(lasmFile, inst);
        assertNotNull(info);
        assertEquals(LasmCache.FailureKind.VALIDATION_BLOCKED, info.kind());
        assertTrue(info.stalePreviewRetained());
        assertFalse(info.summary().toLowerCase().contains("file unreadable"), info.summary());
        assertFalse(info.affectedControls().isEmpty(), "affected control must be identified");
        assertNotNull(cache.exportBlockReason(lasmFile, inst), "stale/invalid output must block export");

        // 3. Subsequent valid edit clears warning and stale state without reopening
        inst.setParamOverrides(validOv);
        var recoveredParts = cache.parts(lasmFile, temp, inst);
        assertNotNull(recoveredParts);
        assertNull(cache.problemInfo(lasmFile, inst));
        assertNull(cache.exportBlockReason(lasmFile, inst));
    }

    @Test
    void parseErrorAndUnreadableAreClassifiedSeparatelyWithoutStalePreview() throws Exception {
        LasmCache cache = new LasmCache();
        Path parseErr = temp.resolve("corrupt.lasm");
        Files.writeString(parseErr, "{broken json", StandardCharsets.UTF_8);
        assertNull(cache.parts(parseErr, temp, null));
        LasmCache.ProblemInfo pInfo = cache.problemInfo(parseErr, null);
        assertNotNull(pInfo);
        assertEquals(LasmCache.FailureKind.PARSE_ERROR, pInfo.kind());
        assertFalse(pInfo.stalePreviewRetained());

        Path missing = temp.resolve("does_not_exist.lasm");
        assertNull(cache.parts(missing, temp, null));
        LasmCache.ProblemInfo uInfo = cache.problemInfo(missing, null);
        assertNotNull(uInfo);
        assertEquals(LasmCache.FailureKind.UNREADABLE, uInfo.kind());
        assertFalse(uInfo.stalePreviewRetained());
    }

    @Test
    void forceErrorReportsExactControlAndClearsOnReset() throws Exception {
        Path lasmFile = TestFixtures.writeSyntheticHda(temp, "fork2.lasm");
        AssemblyIo.Lasm asm = AssemblyIo.read(lasmFile);
        Map<String, String> ids = TestFixtures.mapInputNamesToIds(asm.graph);

        LasmCache cache = new LasmCache();
        AssemblyNode inst = new AssemblyNode(UUID.randomUUID(), "Inst2");
        inst.setSource(new AssemblyNode.Link("fork2.lasm"));
        inst.setParamOverride(ids.get("Force_Error"), new JsonPrimitive(1));

        assertNull(cache.parts(lasmFile, temp, inst));
        LasmCache.ProblemInfo info = cache.problemInfo(lasmFile, inst);
        assertNotNull(info);
        assertEquals(LasmCache.FailureKind.VALIDATION_BLOCKED, info.kind());
        assertFalse(info.diagnostics().isEmpty());
        assertTrue(info.diagnostics().stream().anyMatch(d -> d.id().equals("forced_block")));
        assertNotNull(cache.exportBlockReason(lasmFile, inst));

        // Reset Force_Error clears warning
        inst.clearParamOverride(ids.get("Force_Error"));
        assertNotNull(cache.parts(lasmFile, temp, inst));
        assertNull(cache.problemInfo(lasmFile, inst));
        assertNull(cache.exportBlockReason(lasmFile, inst));
    }
}
