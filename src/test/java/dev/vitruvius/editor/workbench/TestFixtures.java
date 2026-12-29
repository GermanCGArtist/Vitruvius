package dev.vitruvius.editor.workbench;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import dev.vitruvius.editor.io.AssemblyIo;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Reusable test and benchmark fixtures.
 *
 * <p>Always copies external CloverFlex / Muenchen Flex fixtures into disposable temp directories
 * and never mutates originals or live ModrinthApp files. Provides a small synthetic HDA fallback
 * and a small unrelated parametric arch HDA so tests run deterministically in any checkout.
 */
public final class TestFixtures {
    private TestFixtures() {}

    public static final Path DEFAULT_CLOVER_VGS = Path.of("F:", "workflow", "Vitruvius", "highway", "CloverFlex.vgs");
    public static final Path DEFAULT_CLOVER_LASM = Path.of("F:", "workflow", "Vitruvius", "highway", "CloverFlex.lasm");
    public static final Path DEFAULT_MUENCHEN_DIR = Path.of(
            "C:\\Users\\PC-Julian\\AppData\\Roaming\\ModrinthApp\\profiles\\Bestes_projekt_1.26.3"
                    + "\\liskov\\local\\schematics\\Projects\\Muenchen Flex");

    /** Loaded copy of CloverFlex + Muenchen Flex overrides inside a temp directory. */
    public record CloverFixture(
            Path dir,
            Path lasmFile,
            Path vprojFile,
            AssemblyIo.Lasm assembly,
            Map<String, JsonElement> overrides,
            Map<String, String> nameToId,
            String sourceLabel
    ) {}

    /** Copies CloverFlex + Muenchen Flex (if present) into {@code tempDir} without touching originals. */
    public static Optional<CloverFixture> copyCloverFlex(Path tempDir) throws IOException {
        Path lasmSrc = DEFAULT_MUENCHEN_DIR.resolve("CloverFlex.lasm");
        Path vprojSrc = DEFAULT_MUENCHEN_DIR.resolve("project.vproj");
        if (!Files.isRegularFile(lasmSrc) || !Files.isRegularFile(vprojSrc)) {
            Path fallbackLasm = DEFAULT_CLOVER_LASM;
            if (!Files.isRegularFile(fallbackLasm)) return Optional.empty();
            Path dst = tempDir.resolve("clover_copy");
            Files.createDirectories(dst);
            Path dstLasm = dst.resolve("CloverFlex.lasm");
            Files.copy(fallbackLasm, dstLasm, StandardCopyOption.REPLACE_EXISTING);
            AssemblyIo.Lasm asm = AssemblyIo.read(dstLasm);
            return Optional.of(new CloverFixture(dst, dstLasm, null, asm, Map.of(), mapInputNamesToIds(asm.graph),
                    "highway/CloverFlex.lasm (no Muenchen Flex project.vproj)"));
        }
        Path dst = tempDir.resolve("muenchen_flex_copy");
        Files.createDirectories(dst);
        Path dstLasm = dst.resolve("CloverFlex.lasm");
        Path dstVproj = dst.resolve("project.vproj");
        Files.copy(lasmSrc, dstLasm, StandardCopyOption.REPLACE_EXISTING);
        Files.copy(vprojSrc, dstVproj, StandardCopyOption.REPLACE_EXISTING);
        AssemblyIo.Lasm asm = AssemblyIo.read(dstLasm);
        JsonObject vproj = JsonParser.parseString(Files.readString(dstVproj, StandardCharsets.UTF_8))
                .getAsJsonObject();
        JsonObject instNode = vproj.getAsJsonArray("nodes").get(0).getAsJsonObject();
        JsonObject rawOverrides = instNode.getAsJsonObject("paramOverrides");
        Map<String, JsonElement> overrides = new LinkedHashMap<>();
        if (rawOverrides != null) {
            for (var e : rawOverrides.entrySet()) overrides.put(e.getKey(), e.getValue().deepCopy());
        }
        return Optional.of(new CloverFixture(dst, dstLasm, dstVproj, asm, overrides, mapInputNamesToIds(asm.graph),
                "Muenchen Flex temp copy (CloverFlex.lasm + saved 10-curve overrides)"));
    }

    public static Map<String, String> mapInputNamesToIds(AssemblyGraph graph) {
        Map<String, String> map = new LinkedHashMap<>();
        if (graph == null) return map;
        for (AssemblyGraph.Node n : graph.nodes) {
            if (n.parameter() && n.name != null) map.put(n.name, n.id);
        }
        return map;
    }

    public static Map<String, JsonElement> copyOverrides(Map<String, JsonElement> src) {
        Map<String, JsonElement> out = new LinkedHashMap<>();
        if (src != null) {
            for (var e : src.entrySet()) out.put(e.getKey(), e.getValue().deepCopy());
        }
        return out;
    }

    /**
     * Builds a small generic synthetic HDA containing:
     * <ul>
     *   <li>Two strips (lower X strip, upper Z bridge strip)</li>
     *   <li>A movable fork offset parameter with limits</li>
     *   <li>Saved curve override input</li>
     *   <li>Disjoint hierarchical component groups</li>
     *   <li>A deliberately blocking validation error when {@code Fork_Offset} is outside [-6, 6] or {@code Force_Error == 1}</li>
     *   <li>A draft/layout-only toggle wired into a Switch node</li>
     * </ul>
     */
    public static Path writeSyntheticHda(Path dir, String fileName) throws IOException {
        Files.createDirectories(dir);
        Path lasmFile = dir.resolve(fileName);
        String script = """
                width = number_input name="Strip_Width" integer=true value=3 paramUi.min=2 paramUi.max=6 paramUi.folder="Geometry"
                fork_off = number_input name="Fork_Offset" integer=true value=0 paramUi.min=-10 paramUi.max=10 paramUi.folder="Fork"
                force_err = number_input name="Force_Error" integer=true value=0 paramUi.min=0 paramUi.max=1 paramUi.widget=TOGGLE paramUi.folder="Validation"
                draft = number_input name="Layout_Only" integer=true value=0 paramUi.min=0 paramUi.max=1 paramUi.widget=TOGGLE paramUi.folder="Preview"
                guide = curve_input name="Branch_Curve" paramUi.folder="Alignments"

                strip_a = python name="strip_lower"
                code strip_a <<<
                # @param w int "Width" 3 2 6
                for x in range(0, 24):
                    for z in range(-w, w + 1):
                        geo.set(x, 0, z, "minecraft:basalt[axis=y]")
                        geo.add_to_group("Deck/basalt", x, 0, z)
                >>>
                set strip_a w=width

                strip_b = python name="strip_bridge"
                code strip_b <<<
                # @param w int "Width" 3 2 6
                # @param off int "Fork_Offset" 0 -10 10
                # @param err int "Force_Error" 0 0 1
                if curve1 is not None:
                    pts = curve1.points
                    for x, y, z in curve1.cells:
                        geo.set(x + off, 4, z, "minecraft:smooth_stone")
                        geo.add_to_group("Bridge/smooth_stone", x + off, 4, z)
                for z in range(-12, 13):
                    for x in range(10 + off - w // 2, 10 + off + w // 2 + 1):
                        geo.set(x, 4, z, "minecraft:smooth_stone")
                        geo.add_to_group("Bridge/smooth_stone", x, 4, z)
                # Piers
                for z in [-8, 8]:
                    for y in range(0, 4):
                        geo.set(10 + off, y, z, "minecraft:stone_bricks")
                        geo.add_to_group("Structure/stone_bricks", 10 + off, y, z)
                if err != 0:
                    validation.error("forced_block", "Forced validation error", "Test blocking diagnostic with nonempty geometry.", positions=[(10 + off, 4, 0)], suggestion="Reset Force_Error to 0.")
                elif off < -6 or off > 6:
                    validation.error("fork_out_of_range", "Fork offset out of safe range", "Fork offset exceeds safe bridge landing [-6, 6].", positions=[(10 + off, 4, 0)], suggestion="Reset Fork_Offset or keep within -6..6.")
                >>>
                set strip_b w=width off=fork_off err=force_err curve1=guide

                joined = merge lower=strip_a upper=strip_b

                detail = python name="add_detail"
                code detail <<<
                for x, y, z, m in geo1.blocks():
                    if y == 4 and z in [-12, 12]:
                        geo.set(x, 5, z, "minecraft:iron_bars[east=true,west=true]")
                        geo.add_to_group("Barriers/iron_bars", x, 5, z)
                validation.warning("warn_note", "Advisory clearance note", "Inspect barrier clearance near bridge ends.", positions=[(10, 5, 12)])
                >>>
                set detail geometry=joined

                sw = switch name="View"
                set sw index=draft in0=detail in1=joined
                output sw
                arrange
                """;
        AssemblyIo.Lasm lasm = new AssemblyIo.Lasm("SyntheticForkBridge");
        lasm.graph = new AssemblyGraph();
        lasm.graph.output = lasm.graph.add(AssemblyGraph.Op.OUTPUT, "Assembly Output").id;
        GraphScript.run(lasm.graph, script);
        GraphEdits.arrangeAll(lasm.graph);
        lasm.graph.validate();
        AssemblyIo.write(lasm, lasmFile);
        return lasmFile;
    }

    /** Creates saved curve override JSON matching the synthetic HDA. */
    public static JsonObject syntheticCurveOverride() {
        JsonObject obj = new JsonObject();
        JsonArray pts = new JsonArray();
        for (int[] p : new int[][]{{10, 4, -10}, {11, 4, -2}, {10, 4, 10}}) {
            JsonArray a = new JsonArray();
            a.add(p[0]);
            a.add(p[1]);
            a.add(p[2]);
            pts.add(a);
        }
        obj.add("points", pts);
        obj.addProperty("closed", false);
        obj.addProperty("smooth", false);
        return obj;
    }

    /** Builds a small unrelated parametric arch HDA. */
    public static Path writeSmallArchHda(Path dir, String fileName) throws IOException {
        Files.createDirectories(dir);
        Path lasmFile = dir.resolve(fileName);
        String script = """
                width = number_input name="Width" integer=true value=12 paramUi.min=4 paramUi.max=32
                height = number_input name="Height" integer=true value=8 paramUi.min=4 paramUi.max=24
                arch = python name="arch_body"
                code arch <<<
                # @param width int "Width" 12 4 32
                # @param height int "Height" 8 4 24
                import math
                for x in range(-width // 2, width // 2 + 1):
                    for y in range(height):
                        r = abs(x) / max(1.0, width * 0.5)
                        arch_h = int(height * 0.65 * math.sqrt(max(0.0, 1.0 - r * r)))
                        if y >= arch_h:
                            for z in range(-1, 2):
                                geo.set(x, y, z, "minecraft:stone_bricks")
                                geo.add_to_group("Structure/stone_bricks", x, y, z)
                >>>
                set arch width=width height=height
                output arch
                arrange
                """;
        AssemblyIo.Lasm lasm = new AssemblyIo.Lasm("SmallArch");
        lasm.graph = new AssemblyGraph();
        lasm.graph.output = lasm.graph.add(AssemblyGraph.Op.OUTPUT, "Assembly Output").id;
        GraphScript.run(lasm.graph, script);
        GraphEdits.arrangeAll(lasm.graph);
        lasm.graph.validate();
        AssemblyIo.write(lasm, lasmFile);
        return lasmFile;
    }

    /** Builds an HDA that exhibits a warning only (no blocking error). */
    public static Path writeWarningOnlyHda(Path dir, String fileName) throws IOException {
        Files.createDirectories(dir);
        Path lasmFile = dir.resolve(fileName);
        String script = """
                body = python name="warn_node"
                code body <<<
                geo.set(0, 0, 0, "minecraft:stone")
                geo.add_to_group("Structure/stone", 0, 0, 0)
                validation.warning("sample_warn", "Sample warning", "Non-blocking warning for parity test.", positions=[(0, 0, 0)])
                >>>
                output body
                arrange
                """;
        AssemblyIo.Lasm lasm = new AssemblyIo.Lasm("WarningOnly");
        lasm.graph = new AssemblyGraph();
        lasm.graph.output = lasm.graph.add(AssemblyGraph.Op.OUTPUT, "Assembly Output").id;
        GraphScript.run(lasm.graph, script);
        GraphEdits.arrangeAll(lasm.graph);
        lasm.graph.validate();
        AssemblyIo.write(lasm, lasmFile);
        return lasmFile;
    }

    /** Builds a synthetic HDA with an intentional double-offset defect when shifting saved curves. */
    public static Path writeDoubleOffsetMutantHda(Path dir, String fileName) throws IOException {
        Files.createDirectories(dir);
        Path lasmFile = dir.resolve(fileName);
        String script = """
                width = number_input name="Width" integer=true value=2 paramUi.min=2 paramUi.max=6
                curve_in = curve_input name="Path_Curve"
                strip = python name="strip_mutant"
                code strip <<<
                # @param w int "Width" 2 2 6
                dx = (w - 2) * 4
                if curve1 is not None:
                    for x, y, z in curve1.cells:
                        # Intentional double-offset defect: adds dx on top of curve already shifted by dx
                        geo.set(x + dx + dx, 0, z, "minecraft:stone")
                else:
                    for x in range(0, 8):
                        geo.set(x + dx, 0, 0, "minecraft:stone")
                >>>
                set strip w=width curve1=curve_in
                output strip
                arrange
                """;
        AssemblyIo.Lasm lasm = new AssemblyIo.Lasm("DoubleOffsetMutant");
        lasm.graph = new AssemblyGraph();
        lasm.graph.output = lasm.graph.add(AssemblyGraph.Op.OUTPUT, "Assembly Output").id;
        GraphScript.run(lasm.graph, script);
        GraphEdits.arrangeAll(lasm.graph);
        lasm.graph.validate();
        AssemblyIo.write(lasm, lasmFile);
        return lasmFile;
    }

    public static void putInt(Map<String, JsonElement> overrides, Map<String, String> nameToId, String name, int val) {
        overrides.put(nameToId.getOrDefault(name, name), new JsonPrimitive(val));
    }
}
