package dev.vitruvius.editor.workbench;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.workbench.AssemblyGraph.*;
import dev.vitruvius.editor.workbench.GraphEvaluator.*;
import dev.vitruvius.schematic.BlockPaletteGrid;
import dev.vitruvius.schematic.Schematic;
import dev.vitruvius.schematic.SchematicIo;
import dev.vitruvius.schematic.SchematicRegion;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Pure-Java headless CLI for the Assembly Workbench: validate {@code .lasm} files, dump graphs to compact
 * {@link GraphScript}, run scripts (from a file or stdin), evaluate assemblies headlessly, and inspect node types.
 */
public final class WorkbenchCli {
    private WorkbenchCli() {}

    public static void main(String[] args) {
        int code = run(args, System.in, System.out, System.err);
        if (code != 0) System.exit(code);
    }

    public static int run(String[] args, InputStream in, PrintStream out, PrintStream err) {
        if (args == null || args.length == 0 || args[0].equals("-h") || args[0].equals("--help") || args[0].equals("help")) {
            printUsage(out);
            return 0;
        }
        String cmd = args[0].toLowerCase(Locale.ROOT);
        try {
            return switch (cmd) {
                case "validate" -> cmdValidate(args, out);
                case "dump" -> cmdDump(args, out);
                case "run" -> cmdRun(args, in, out);
                case "eval" -> cmdEval(args, out);
                case "lint" -> cmdLint(args, out);
                case "matrix" -> cmdMatrix(args, out);
                case "types" -> cmdTypes(args, out);
                case "example" -> cmdExample(args, out);
                default -> {
                    err.println("Unknown command: " + args[0]);
                    printUsage(err);
                    yield 2;
                }
            };
        } catch (IllegalArgumentException | IOException e) {
            err.println("ERROR: " + e.getMessage());
            return 1;
        } catch (RuntimeException e) {
            err.println("ERROR: " + Objects.toString(e.getMessage(), e.getClass().getSimpleName()));
            return 1;
        }
    }

    private static void printUsage(PrintStream out) {
        out.println("""
                Vitruvius Assembly Workbench CLI
                Usage:
                  validate <file.lasm|script.vgs> [--strict] [--report out.json|-]
                  dump <file.lasm>
                  run <script.vgs|-> [--in base.lasm] [--out out.lasm] [--eval] [--node name] [--stats] [--slice y] [--manifest out.manifest.json] [--overrides file.json|project.vproj] [--strict] [--report out.json|-]
                  eval <file.lasm> [--node name] [--stats] [--slice y] [--manifest out.manifest.json] [--overrides file.json|project.vproj] [--strict] [--report out.json|-]
                  lint <file.lasm|script.vgs> [--node name] [--overrides file.json|project.vproj] [--structural] [--strict] [--json]
                  matrix <file.lasm|script.vgs> [--config qa-matrix.json] [--out dir] [--size px] [--structural]
                  types [type]
                  example [name] [out.lasm]     list the examples, print one as a script, or write it""");
    }

    private static int cmdExample(String[] args, PrintStream out) throws IOException {
        if (args.length < 2) { for (Examples e : Examples.ALL) out.println(e.id() + ": " + e.about()); return 0; }
        Examples e = Examples.find(args[1]);
        if (args.length < 3) { out.print(e.script()); return 0; }
        var lasm = new AssemblyIo.Lasm(e.title());
        lasm.graph = e.graph();
        AssemblyIo.write(lasm, Path.of(args[2]));
        out.println("Wrote " + args[2]);
        return 0;
    }

    private static int cmdValidate(String[] args, PrintStream out) throws IOException {
        if (args.length < 2) throw new IllegalArgumentException("Usage: validate <file.lasm|script.vgs> [--strict] [--report out.json|-]");
        Path file = Path.of(args[1]);
        boolean strict = false;
        String reportArg = null;
        for (int i = 2; i < args.length; i++) {
            switch (args[i]) {
                case "--strict" -> strict = true;
                case "--report" -> reportArg = needArg(args, ++i, "--report");
                default -> throw new IllegalArgumentException("Unknown option: " + args[i]);
            }
        }
        try {
            if (file.toString().endsWith(".vgs")) {
                var graph = VgsReload.load(file).graph();
                graph.validate();
                if (strict || reportArg != null) {
                    return evaluateAndPrint(graph, file.toAbsolutePath().normalize().getParent(), null, false, null, null, Map.of(), strict, reportArg, out);
                }
                out.println("OK: " + file + " (" + graph.nodes.size() + " nodes)");
                return 0;
            }
            AssemblyIo.Lasm lasm = readLasmWithClassification(file, reportArg, out);
            if (lasm == null) return 1;
            if (lasm.graph == null) {
                if (reportArg != null) writeReport(reportArg, EvaluationReport.fromError("UNREADABLE", file + " has no procedural workbench graph").toJson(), out);
                throw new IllegalArgumentException(file + " has no procedural workbench graph");
            }
            lasm.graph.validate();
            if (strict || reportArg != null) {
                return evaluateAndPrint(lasm.graph, file.toAbsolutePath().normalize().getParent(), null, false, null, null, Map.of(), strict, reportArg, out);
            }
            out.println("OK: " + lasm.name + " (" + lasm.graph.nodes.size() + " nodes)");
            return 0;
        } catch (IllegalArgumentException | IOException e) {
            if (reportArg != null) writeReport(reportArg, EvaluationReport.fromError("PARSE_ERROR", e.getMessage()).toJson(), out);
            throw e;
        }
    }

    private static int cmdDump(String[] args, PrintStream out) throws IOException {
        if (args.length < 2) throw new IllegalArgumentException("Usage: dump <file.lasm>");
        Path file = Path.of(args[1]);
        AssemblyIo.Lasm lasm = AssemblyIo.read(file);
        if (lasm.graph == null) throw new IllegalArgumentException(file + " has no procedural workbench graph");
        lasm.graph.validate();
        out.print(GraphScript.dump(lasm.graph));
        return 0;
    }

    private static int cmdRun(String[] args, InputStream in, PrintStream out) throws IOException {
        if (args.length < 2) throw new IllegalArgumentException("Usage: run <script.vgs|-> [--in base.lasm] [--out out.lasm] [--eval] [--node name] [--stats] [--slice y] [--manifest out.manifest.json] [--overrides file] [--strict] [--report out.json|-]");
        String scriptArg = args[1];
        Path inFile = null, outFile = null, manifestFile = null, overridesFile = null;
        boolean doEval = false, doStats = false, strict = false;
        String nodeKey = null, reportArg = null;
        Integer sliceY = null;
        for (int i = 2; i < args.length; i++) {
            switch (args[i]) {
                case "--in" -> inFile = Path.of(needArg(args, ++i, "--in"));
                case "--out" -> outFile = Path.of(needArg(args, ++i, "--out"));
                case "--eval" -> doEval = true;
                case "--stats" -> { doStats = true; doEval = true; }
                case "--node" -> { nodeKey = needArg(args, ++i, "--node"); doEval = true; }
                case "--slice" -> { sliceY = Integer.parseInt(needArg(args, ++i, "--slice")); doEval = true; }
                case "--manifest" -> { manifestFile = Path.of(needArg(args, ++i, "--manifest")); doEval = true; }
                case "--overrides" -> { overridesFile = Path.of(needArg(args, ++i, "--overrides")); doEval = true; }
                case "--strict" -> { strict = true; doEval = true; }
                case "--report" -> { reportArg = needArg(args, ++i, "--report"); doEval = true; }
                default -> throw new IllegalArgumentException("Unknown option: " + args[i]);
            }
        }
        String scriptText = scriptArg.equals("-")
                ? new String(in.readAllBytes(), StandardCharsets.UTF_8)
                : Files.readString(Path.of(scriptArg), StandardCharsets.UTF_8);

        AssemblyIo.Lasm lasm;
        if (inFile != null) {
            lasm = readLasmWithClassification(inFile, reportArg, out);
            if (lasm == null) return 1;
            if (lasm.graph == null) throw new IllegalArgumentException(inFile + " has no procedural workbench graph");
        } else {
            lasm = new AssemblyIo.Lasm(outFile != null ? stripLasm(outFile.getFileName().toString()) : "Assembly");
            lasm.graph = new AssemblyGraph();
            lasm.graph.output = lasm.graph.add(Op.OUTPUT, "Assembly Output").id;
        }
        GraphScript.Outcome outcome = GraphScript.run(lasm.graph, scriptText);
        GraphEdits.arrangeAll(lasm.graph);
        lasm.graph.validate();
        out.println("OK: " + String.join("; ", outcome.log()));
        if (outFile != null) {
            AssemblyIo.write(lasm, outFile);
            out.println("Wrote " + outFile);
        }
        if (doEval) {
            Path baseDir = outFile != null ? outFile.toAbsolutePath().normalize().getParent()
                    : inFile != null ? inFile.toAbsolutePath().normalize().getParent()
                    : scriptArg.equals("-") ? Path.of(".").toAbsolutePath().normalize()
                    : Path.of(scriptArg).toAbsolutePath().normalize().getParent();
            String target = nodeKey != null ? nodeKey : outcome.display();
            Map<String, JsonElement> overrides = loadOverrides(overridesFile);
            return evaluateAndPrint(lasm.graph, baseDir, target, doStats, sliceY, manifestFile, overrides, strict, reportArg, out);
        }
        return 0;
    }

    private static int cmdEval(String[] args, PrintStream out) throws IOException {
        if (args.length < 2) throw new IllegalArgumentException("Usage: eval <file.lasm> [--node name] [--stats] [--slice y] [--manifest out.manifest.json] [--overrides file] [--strict] [--report out.json|-]");
        Path file = Path.of(args[1]).toAbsolutePath().normalize();
        String nodeKey = null, reportArg = null;
        boolean doStats = false, strict = false;
        Integer sliceY = null;
        Path manifestFile = null, overridesFile = null;
        for (int i = 2; i < args.length; i++) {
            switch (args[i]) {
                case "--node" -> nodeKey = needArg(args, ++i, "--node");
                case "--stats" -> doStats = true;
                case "--slice" -> sliceY = Integer.parseInt(needArg(args, ++i, "--slice"));
                case "--manifest" -> manifestFile = Path.of(needArg(args, ++i, "--manifest"));
                case "--overrides" -> overridesFile = Path.of(needArg(args, ++i, "--overrides"));
                case "--strict" -> strict = true;
                case "--report" -> reportArg = needArg(args, ++i, "--report");
                default -> throw new IllegalArgumentException("Unknown option: " + args[i]);
            }
        }
        AssemblyIo.Lasm lasm = readLasmWithClassification(file, reportArg, out);
        if (lasm == null) return 1;
        if (lasm.graph == null) {
            if (reportArg != null) writeReport(reportArg, EvaluationReport.fromError("UNREADABLE", file + " has no procedural workbench graph").toJson(), out);
            throw new IllegalArgumentException(file + " has no procedural workbench graph");
        }
        lasm.graph.validate();
        Map<String, JsonElement> overrides = loadOverrides(overridesFile);
        return evaluateAndPrint(lasm.graph, file.getParent(), nodeKey, doStats, sliceY, manifestFile, overrides, strict, reportArg, out);
    }

    private static int cmdLint(String[] args, PrintStream out) throws IOException {
        if (args.length < 2) throw new IllegalArgumentException("Usage: lint <file.lasm|script.vgs> [--node name] [--overrides file] [--structural] [--strict] [--json]");
        Path file = Path.of(args[1]).toAbsolutePath().normalize();
        String nodeKey = null;
        Path overridesFile = null;
        boolean structural = false, strict = false, json = false;
        for (int i = 2; i < args.length; i++) {
            switch (args[i]) {
                case "--node" -> nodeKey = needArg(args, ++i, "--node");
                case "--overrides" -> overridesFile = Path.of(needArg(args, ++i, "--overrides"));
                case "--structural" -> structural = true;
                case "--strict" -> strict = true;
                case "--json" -> json = true;
                default -> throw new IllegalArgumentException("Unknown option: " + args[i]);
            }
        }
        AssemblyGraph graph;
        if (VgsReload.isVgs(file)) {
            graph = VgsReload.load(file).graph();
        } else {
            AssemblyIo.Lasm lasm = readLasmWithClassification(file, null, out);
            if (lasm == null) return 1;
            if (lasm.graph == null) throw new IllegalArgumentException(file + " has no procedural workbench graph");
            graph = lasm.graph;
        }
        graph.validate();
        Node target = nodeKey == null || nodeKey.isBlank() ? graph.find(graph.output) : GraphOps.require(graph, nodeKey);
        Map<String, JsonElement> overrides = loadOverrides(overridesFile);
        GraphEvaluator evaluator = new GraphEvaluator(graph, new HeadlessSources(file.getParent()), overrides.isEmpty() ? null : overrides);
        Object value = evaluator.evaluate(target.id);
        if (!(value instanceof Geometry geo)) {
            throw new IllegalArgumentException("Node " + target.name + " does not output geometry");
        }
        AssetQaLinter.Report report = AssetQaLinter.lint(geo, new Origin(List.of(), target.id), structural);
        if (json) {
            out.println(new com.google.gson.GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create().toJson(report.toJson()));
        } else {
            out.println("LINT " + file.getFileName() + ": " + report.summaryLine());
            for (Diagnostic d : report.diagnostics()) {
                out.println("  " + d.severity() + " [" + d.id() + "] " + d.text());
            }
        }
        if (strict && (report.errors() > 0 || report.warnings() > 0)) return 3;
        return report.errors() > 0 ? 3 : 0;
    }

    private static int cmdMatrix(String[] args, PrintStream out) throws IOException {
        if (args.length < 2) throw new IllegalArgumentException("Usage: matrix <file.lasm|script.vgs> [--config qa-matrix.json] [--out dir] [--size px] [--structural]");
        Path file = Path.of(args[1]).toAbsolutePath().normalize();
        Path config = file.getParent() != null ? file.getParent().resolve(MatrixRunner.DEFAULT_CONFIG) : Path.of(MatrixRunner.DEFAULT_CONFIG);
        Path outDir = Path.of("tmp/qa-matrix").resolve(VgsReload.stripExtension(file.getFileName().toString()));
        int size = 256;
        boolean structural = false;
        for (int i = 2; i < args.length; i++) {
            switch (args[i]) {
                case "--config" -> config = Path.of(needArg(args, ++i, "--config"));
                case "--out" -> outDir = Path.of(needArg(args, ++i, "--out"));
                case "--size" -> size = Integer.parseInt(needArg(args, ++i, "--size"));
                case "--structural" -> structural = true;
                default -> throw new IllegalArgumentException("Unknown option: " + args[i]);
            }
        }
        List<MatrixRunner.Preset> presets = MatrixRunner.loadPresets(config);
        MatrixRunner.RunResult run = MatrixRunner.run(file, presets, outDir, size, structural);
        out.println("MATRIX " + file.getFileName() + ": presets=" + run.results().size() + ", failed=" + run.failedCount());
        out.println("  html: " + run.htmlReport());
        out.println("  md:   " + run.mdReport());
        for (MatrixRunner.PresetResult r : run.results()) {
            out.println("  [" + r.name() + "] ok=" + r.ok() + " blocks=" + r.blocks() + " vol=" + r.volume()
                    + " overlaps=" + r.overlaps() + " errors=" + r.lintErrors() + " warnings=" + r.lintWarnings()
                    + (r.error() == null ? "" : " err=" + r.error()));
        }
        return run.failedCount() > 0 ? 3 : 0;
    }

    private static AssemblyIo.Lasm readLasmWithClassification(Path file, String reportArg, PrintStream out) throws IOException {
        try {
            return AssemblyIo.read(file);
        } catch (dev.vitruvius.editor.io.FormatException | com.google.gson.JsonParseException e) {
            if (reportArg != null) writeReport(reportArg, EvaluationReport.fromError("PARSE_ERROR", e.getMessage()).toJson(), out);
            throw new IllegalArgumentException("Parse error: " + e.getMessage(), e);
        } catch (IOException e) {
            if (reportArg != null) writeReport(reportArg, EvaluationReport.fromError("UNREADABLE", e.getMessage()).toJson(), out);
            throw e;
        }
    }

    private static Map<String, JsonElement> loadOverrides(Path overridesFile) throws IOException {
        if (overridesFile == null) return Map.of();
        String text = Files.readString(overridesFile, StandardCharsets.UTF_8);
        JsonObject root = JsonParser.parseString(text).getAsJsonObject();
        if (root.has("nodes") && root.get("nodes").isJsonArray() && !root.getAsJsonArray("nodes").isEmpty()) {
            JsonObject first = root.getAsJsonArray("nodes").get(0).getAsJsonObject();
            if (first.has("paramOverrides") && first.get("paramOverrides").isJsonObject()) {
                root = first.getAsJsonObject("paramOverrides");
            }
        }
        Map<String, JsonElement> map = new LinkedHashMap<>();
        for (var e : root.entrySet()) map.put(e.getKey(), e.getValue().deepCopy());
        return map;
    }

    private static void writeReport(String target, String json, PrintStream out) throws IOException {
        if ("-".equals(target)) {
            out.println(json);
        } else {
            Path p = Path.of(target);
            if (p.getParent() != null) Files.createDirectories(p.getParent());
            Files.writeString(p, json, StandardCharsets.UTF_8);
        }
    }

    private static int cmdTypes(String[] args, PrintStream out) {
        if (args.length < 2) {
            for (Op op : Op.values()) {
                if (op == Op.OUTPUT) continue;
                Node n = new Node(op, GraphEdits.title(op));
                out.println(op.name() + " -> " + (op == Op.SEPARATE_XYZ ? "number x3" : op.type.name().toLowerCase(Locale.ROOT))
                        + (n.sockets().isEmpty() ? "" : "; " + GraphOps.socketList(n)));
            }
            out.println("OUTPUT: the level's Assembly Output, already there; wire the result into its geometry socket");
            return 0;
        }
        Op op = GraphOps.op(args[1]);
        AssemblyGraph scratch = new AssemblyGraph();
        Node n = scratch.add(op, GraphEdits.title(op));
        out.println(op.name() + " (" + GraphEdits.title(op) + ") -> "
                + (op == Op.SEPARATE_XYZ ? "number x3 (#0 x, #1 y, #2 z)" : n.type().name().toLowerCase(Locale.ROOT)));
        out.println("sockets:");
        for (String s : n.sockets()) {
            Object local;
            try { local = GraphEvaluator.localValue(n, s); } catch (RuntimeException e) { local = null; }
            String label = n.socketLabel(s);
            out.print("  " + (label.equalsIgnoreCase(s) ? s : s + " (" + label + ")") + ": " + n.inputType(s).name().toLowerCase(Locale.ROOT));
            if (local instanceof Number || local instanceof String) out.print(" = " + local);
            else if (local instanceof Vec3d v) out.print(" = [" + v.x() + ", " + v.y() + ", " + v.z() + "]");
            out.println();
        }
        out.println("params (defaults): " + WorkbenchTools.flat(GraphOps.params(n)));
        if (op == Op.PYTHON) out.println(PythonNode.HELP);
        return 0;
    }

    private static int evaluateAndPrint(AssemblyGraph graph, Path baseDir, String nodeKey, boolean doStats, Integer sliceY, Path manifestFile,
                                        Map<String, JsonElement> overrides, boolean strict, String reportArg, PrintStream out) throws IOException {
        Node target = nodeKey == null || nodeKey.isBlank() ? graph.find(graph.output) : GraphOps.require(graph, nodeKey);
        GraphEvaluator evaluator = new GraphEvaluator(graph, new HeadlessSources(baseDir), overrides == null || overrides.isEmpty() ? null : overrides);
        long start = System.nanoTime();
        Object value;
        try {
            value = evaluator.evaluate(target.id);
        } catch (NodeError e) {
            Node failing = e.graph == null ? null : e.graph.nodes.stream().filter(n -> n.id.equals(e.nodeId)).findFirst().orElse(null);
            String who = failing == null ? e.nodeId : failing.name + " [" + e.nodeId + "]";
            String msg = "Node error at " + who + (e.socket != null ? "." + e.socket : "") + ": " + e.reason;
            if (reportArg != null) writeReport(reportArg, EvaluationReport.fromError("EVAL_ERROR", msg).toJson(), out);
            throw new IllegalArgumentException(msg, e);
        }
        long ms = (System.nanoTime() - start) / 1_000_000;
        if (value instanceof Geometry geo) {
            if (reportArg != null) {
                writeReport(reportArg, EvaluationReport.fromGeometry(graph, geo, ms).toJson(), out);
            }
            if (!"-".equals(reportArg)) {
                Box b = geo.bounds();
                out.print("node=" + target.name + ", ms=" + ms);
                out.print(", blocks=" + geo.blocks.size());
                if (!geo.blocks.isEmpty() || !geo.regions.isEmpty()) {
                    out.print(", bounds_min=[" + b.min().x() + "," + b.min().y() + "," + b.min().z() + "]"
                            + ", bounds_max=[" + (b.maxExclusive().x() - 1) + "," + (b.maxExclusive().y() - 1) + "," + (b.maxExclusive().z() - 1) + "]"
                            + ", size=[" + b.size().x() + "," + b.size().y() + "," + b.size().z() + "]");
                }
                if (!geo.regions.isEmpty()) out.print(", regions=" + geo.regions.size());
                if (geo.overlaps > 0) out.print(", overlaps=" + geo.overlaps);
                out.println();
                if (!geo.overlapPositions.isEmpty()) {
                    StringJoiner j = new StringJoiner(", ");
                    geo.overlapPositions.stream().limit(32).forEach(p -> {
                        String who = geo.overlapNodes.get(p);
                        j.add(p.x() + "," + p.y() + "," + p.z() + (who == null ? "" : " (" + who + ")"));
                    });
                    if (geo.overlapPositions.size() > 32) j.add("+" + (geo.overlapPositions.size() - 32) + " more");
                    out.println("overlap_positions: [" + j + "]");
                }
                Map<String,Integer> counts = new HashMap<>();
                for (var cell : geo.blocks.values()) counts.merge(cell.state(), 1, Integer::sum);
                if (!counts.isEmpty()) {
                    StringJoiner j = new StringJoiner(", ");
                    counts.entrySet().stream().sorted(Map.Entry.<String,Integer>comparingByValue().reversed()).limit(8)
                            .forEach(e -> j.add(e.getKey() + "=" + e.getValue()));
                    out.println("most_used: " + j);
                }
                if (!geo.notes.guides.isEmpty() || !geo.notes.handles.isEmpty()) out.println("guides=" + geo.notes.guides.size() + ", handles=" + geo.notes.handles.size());
                Diagnostic.lines(geo, graph).forEach(out::println);
                if (sliceY != null) printSlice(geo, sliceY, out);
            }
            if (manifestFile != null) {
                String manifestName = manifestFile.getFileName().toString()
                        .replaceFirst("\\.manifest\\.json$", "")
                        .replaceFirst("\\.json$", "");
                if (manifestName.isBlank()) manifestName = target.name;
                ManifestExport.writeManifest(manifestFile, geo, manifestName, graph);
                out.println("Wrote " + manifestFile);
            }
            if (doStats && !"-".equals(reportArg)) {
                evaluator.stats().forEach((id, st) -> {
                    Node n = graph.nodes.stream().filter(x -> x.id.equals(id)).findFirst().orElse(null);
                    if (n == null) return;
                    out.println("  " + n.name + ": "
                            + (st.geometry() ? st.blocks() + " blocks, " : st.points() >= 0 ? st.points() + " points, " : "")
                            + (Math.round(st.nanos() / 1e3) / 1000.0) + " ms");
                });
            }
            if (!"-".equals(reportArg)) {
                for (Node n : graph.nodes) {
                    if (n.op == Op.PYTHON && evaluator.stats().containsKey(n.id)) {
                        String printed = PythonNode.printed(n.id);
                        if (!printed.isEmpty()) {
                            out.println("python_output (" + n.name + "):");
                            out.print(printed.endsWith("\n") ? printed : printed + "\n");
                        }
                    }
                }
            }
            if (strict && Diagnostic.blockReason(geo) != null) {
                return 3;
            }
            return 0;
        }
        out.print("node=" + target.name + ", ms=" + ms);
        if (value instanceof Curve curve) {
            if (manifestFile != null) throw new IllegalArgumentException("--manifest requires a geometry node");
            out.println(", curve=" + curve.points().size() + " points, length=" + Math.round(curve.length() * 1000) / 1000.0);
        } else {
            if (manifestFile != null) throw new IllegalArgumentException("--manifest requires a geometry node");
            out.println(", value=" + value);
        }
        if (doStats) {
            evaluator.stats().forEach((id, st) -> {
                Node n = graph.nodes.stream().filter(x -> x.id.equals(id)).findFirst().orElse(null);
                if (n == null) return;
                out.println("  " + n.name + ": "
                        + (st.geometry() ? st.blocks() + " blocks, " : st.points() >= 0 ? st.points() + " points, " : "")
                        + (Math.round(st.nanos() / 1e3) / 1000.0) + " ms");
            });
        }
        return 0;
    }

    private static void printSlice(Geometry geo, int y, PrintStream out) {
        if (geo.blocks.isEmpty()) { out.println("(empty geometry)"); return; }
        Box b = geo.bounds();
        int x0 = b.min().x(), z0 = b.min().z();
        int w = Math.min(160, b.maxExclusive().x() - x0), d = Math.min(160, b.maxExclusive().z() - z0);
        Map<String,Character> legend = new LinkedHashMap<>();
        String symbols = "#ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789%&*+=$";
        out.println("Layer y=" + y + " (x " + x0 + ".." + (x0 + w - 1) + ", z " + z0 + ".." + (z0 + d - 1) + "):");
        for (int z = z0; z < z0 + d; z++) {
            StringBuilder row = new StringBuilder(w);
            for (int x = x0; x < x0 + w; x++) {
                Cell c = geo.blocks.get(new Vec3i(x, y, z));
                if (c == null) { row.append('.'); continue; }
                Character ch = legend.get(c.state());
                if (ch == null) {
                    ch = legend.size() < symbols.length() ? symbols.charAt(legend.size()) : '?';
                    legend.put(c.state(), ch);
                }
                row.append(ch);
            }
            out.println(row);
        }
        legend.forEach((state, ch) -> out.println("  " + ch + " = " + state));
    }

    private static String needArg(String[] args, int i, String opt) {
        if (i >= args.length) throw new IllegalArgumentException(opt + " requires a value");
        return args[i];
    }

    private static String stripLasm(String name) {
        return name.toLowerCase(Locale.ROOT).endsWith(".lasm") ? name.substring(0, name.length() - 5) : name;
    }

    /** Pure-Java source loader for headless evaluation (.lasm, .heavymatic, .litematic/.schem/.nbt). */
    public static final class HeadlessSources implements Sources {
        private final Path directory;
        private final Set<Path> ancestors;

        public HeadlessSources(Path directory) { this(directory, new HashSet<>()); }
        private HeadlessSources(Path directory, Set<Path> ancestors) {
            this.directory = directory == null ? Path.of(".") : directory;
            this.ancestors = ancestors;
        }

        @Override public Object blockEntity(String state, String signText, String signColor, boolean signGlow) {
            if (signText == null || signText.isBlank()) return null;
            String id = GraphEvaluator.blockId(state);
            if (id == null || !id.endsWith("_sign")) return null;
            return SignTextData.toTag(id.endsWith("_hanging_sign"), signText, signColor, signGlow);
        }

        @Override public Geometry load(String path) {
            try {
                Path file = directory.resolve(path).toRealPath();
                if (!ancestors.add(file)) throw new IOException("Linked assembly cycle at " + file);
                try {
                    String lower = path.toLowerCase(Locale.ROOT);
                    if (lower.endsWith(".heavymatic")) return readRegions(Files.readString(file));
                    if (lower.endsWith(".lasm")) {
                        var lasm = AssemblyIo.read(file);
                        if (lasm.graph == null) throw new IOException("Assembly has no procedural graph: " + file);
                        return new GraphEvaluator(lasm.graph, new HeadlessSources(file.getParent(), ancestors)).geometry(lasm.graph.output);
                    }
                    if (SchematicIo.isSupportedExtension(lower)) {
                        Schematic s = SchematicIo.read(file);
                        Geometry g = new Geometry();
                        List<SchematicRegion> regions = new ArrayList<>(s.regions().values());
                        regions.sort(Comparator.comparing(SchematicRegion::name));
                        long scanned = 0;
                        for (SchematicRegion r : regions) {
                            BlockPaletteGrid grid = r.blocks();
                            scanned += grid.volume();
                            if (scanned > GraphEvaluator.LIMIT) throw new IOException("Schematic exceeds evaluation budget");
                            for (int y = 0; y < grid.sizeY(); y++)
                                for (int z = 0; z < grid.sizeZ(); z++)
                                    for (int x = 0; x < grid.sizeX(); x++) {
                                        String st = grid.get(x, y, z);
                                        if (!BlockPaletteGrid.isAir(st))
                                            g.put(new Vec3i(r.posX() + x, r.posY() + y, r.posZ() + z), new Cell(st, null));
                                    }
                        }
                        return g;
                    }
                    throw new IOException("Unsupported source type: " + path);
                } finally { ancestors.remove(file); }
            } catch (IOException e) { throw new IllegalArgumentException(e.getMessage(), e); }
        }

        private static Geometry readRegions(String json) {
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            if (root.get("version").getAsInt() != 1) throw new IllegalArgumentException("Unsupported heavymatic version");
            Geometry g = new Geometry();
            for (JsonElement item : root.getAsJsonArray("regions")) {
                JsonObject meta = item.getAsJsonObject().deepCopy();
                var boxes = meta.remove("boxes").getAsJsonArray();
                for (JsonElement element : boxes) {
                    var a = element.getAsJsonArray();
                    int[] lo = new int[3], hi = new int[3];
                    for (int i = 0; i < 3; i++) {
                        int p = a.get(i).getAsInt(), q = a.get(i + 3).getAsInt();
                        lo[i] = Math.min(p, q);
                        hi[i] = Math.addExact(Math.max(p, q), 1);
                    }
                    g.regions.add(new Region(meta, new Box(new Vec3i(lo[0], lo[1], lo[2]), new Vec3i(hi[0], hi[1], hi[2]))));
                }
            }
            return g;
        }
    }
}
