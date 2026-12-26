package dev.vitruvius.editor.workbench;

import com.google.gson.*;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.workbench.AssemblyGraph.Node;
import dev.vitruvius.editor.workbench.AssemblyGraph.Op;
import dev.vitruvius.editor.workbench.GraphEvaluator.Cell;
import dev.vitruvius.editor.workbench.GraphEvaluator.Geometry;
import dev.vitruvius.editor.workbench.GraphEvaluator.Region;
import net.minecraft.nbt.CompoundTag;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Pure JSON serializer for companion {@code <name>.manifest.json} metadata exported alongside
 * {@code .litematic} / {@code .heavymatic} artifacts or via CLI {@code --manifest}.
 */
public final class ManifestExport {
    private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().create();
    public static final int SLOTS_PER_CHEST = 27;
    public static final int ITEMS_PER_SLOT = 64;

    private ManifestExport() {}

    /** Derives {@code <stem>.manifest.json} beside a {@code .litematic}, {@code .heavymatic}, or {@code .lasm} path. */
    public static Path companionPath(Path target) {
        if (target == null) throw new IllegalArgumentException("Missing artifact path");
        String fileName = target.getFileName().toString();
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".manifest.json")) return target;
        String stem;
        if (lower.endsWith(".litematic")) stem = fileName.substring(0, fileName.length() - ".litematic".length());
        else if (lower.endsWith(".heavymatic")) stem = fileName.substring(0, fileName.length() - ".heavymatic".length());
        else if (lower.endsWith(".lasm")) stem = fileName.substring(0, fileName.length() - ".lasm".length());
        else if (lower.endsWith(".vgs")) stem = fileName.substring(0, fileName.length() - ".vgs".length());
        else {
            int dot = fileName.lastIndexOf('.');
            stem = dot > 0 ? fileName.substring(0, dot) : fileName;
        }
        return target.resolveSibling(stem + ".manifest.json");
    }

    public static String toJson(Geometry geometry, String name) {
        return toJson(geometry, name, (AssemblyIo.Lasm) null, null);
    }

    public static String toJson(Geometry geometry, String name, AssemblyGraph graph) {
        return toJson(geometry, name, graph, null);
    }

    public static String toJson(Geometry geometry, String name, AssemblyGraph graph, Map<String, JsonElement> paramOverrides) {
        return PRETTY.toJson(toJsonObject(geometry, name, null, graph, paramOverrides));
    }

    public static String toJson(Geometry geometry, String name, AssemblyIo.Lasm lasm, Map<String, JsonElement> paramOverrides) {
        return PRETTY.toJson(toJsonObject(geometry, name, lasm, lasm == null ? null : lasm.graph, paramOverrides));
    }

    public static JsonObject toJsonObject(Geometry geometry, String name, AssemblyIo.Lasm lasm,
                                          AssemblyGraph graph, Map<String, JsonElement> paramOverrides) {
        Geometry g = geometry == null ? new Geometry() : geometry;
        JsonObject root = new JsonObject();
        root.addProperty("version", 1);
        root.addProperty("name", name == null || name.isBlank() ? "Assembly" : name);

        boolean empty = g.blocks.isEmpty() && g.regions.isEmpty() && g.field == null;
        Box bounds = g.bounds();
        JsonObject boundsObj = new JsonObject();
        if (empty) {
            boundsObj.add("min", vecArray(0, 0, 0));
            boundsObj.add("max", vecArray(0, 0, 0));
            boundsObj.add("max_exclusive", vecArray(0, 0, 0));
            boundsObj.add("size", vecArray(0, 0, 0));
        } else {
            Vec3i min = bounds.min();
            Vec3i maxEx = bounds.maxExclusive();
            Vec3i maxInc = maxEx.sub(GraphEvaluator.ONE);
            Vec3i size = bounds.size();
            boundsObj.add("min", vecArray(min.x(), min.y(), min.z()));
            boundsObj.add("max", vecArray(maxInc.x(), maxInc.y(), maxInc.z()));
            boundsObj.add("max_exclusive", vecArray(maxEx.x(), maxEx.y(), maxEx.z()));
            boundsObj.add("size", vecArray(size.x(), size.y(), size.z()));
        }
        root.add("bounds", boundsObj);
        root.addProperty("block_count", g.blocks.size());

        BlockSummary summary = summarizeBlocks(g);
        root.add("counts", summary.countsJson());
        root.add("palette", summary.paletteJson());
        root.add("regions", regionsArray(g));
        root.add("signs", summary.signs());
        root.add("parameters", parametersArray(lasm, graph, paramOverrides));
        return root;
    }

    public static void writeManifest(Path manifestFile, Geometry geometry, String name, AssemblyGraph graph) throws IOException {
        writeManifest(manifestFile, geometry, name, graph, null);
    }

    public static void writeManifest(Path manifestFile, Geometry geometry, String name, AssemblyGraph graph,
                                     Map<String, JsonElement> paramOverrides) throws IOException {
        if (manifestFile.getParent() != null) Files.createDirectories(manifestFile.getParent());
        Files.writeString(manifestFile, toJson(geometry, name, graph, paramOverrides) + "\n", StandardCharsets.UTF_8);
    }

    public static Path writeCompanion(Path artifactFile, Geometry geometry, String name, AssemblyGraph graph) throws IOException {
        Path companion = companionPath(artifactFile);
        writeManifest(companion, geometry, name, graph);
        return companion;
    }

    private record BlockSummary(int beds, int bedBlocks, int doubleChests, int singleChests,
                                JsonArray signs, Map<String, Integer> palette) {
        JsonObject countsJson() {
            int chestBlocks = doubleChests * 2 + singleChests;
            int chestSlots = chestBlocks * SLOTS_PER_CHEST;
            long chestCapacity = (long) chestSlots * ITEMS_PER_SLOT;
            JsonObject counts = new JsonObject();
            counts.addProperty("beds", beds);
            counts.addProperty("bed_blocks", bedBlocks);
            counts.addProperty("double_chests", doubleChests);
            counts.addProperty("single_chests", singleChests);
            counts.addProperty("chest_blocks", chestBlocks);
            counts.addProperty("chest_slots", chestSlots);
            counts.addProperty("chest_capacity", chestCapacity);
            counts.addProperty("signs", signs.size());
            return counts;
        }

        JsonObject paletteJson() {
            JsonObject out = new JsonObject();
            palette.entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry::getKey))
                    .forEach(e -> out.addProperty(e.getKey(), e.getValue()));
            return out;
        }
    }

    private static BlockSummary summarizeBlocks(Geometry g) {
        Map<String, Integer> palette = new HashMap<>();
        List<Vec3i> sorted = new ArrayList<>(g.blocks.keySet());
        sorted.sort(Comparator.comparingInt(Vec3i::y).thenComparingInt(Vec3i::z).thenComparingInt(Vec3i::x));

        Set<Vec3i> pairedChests = new HashSet<>();
        int doubleChests = 0, singleChests = 0, beds = 0, bedBlocks = 0;
        JsonArray signs = new JsonArray();

        for (Vec3i pos : sorted) {
            Cell cell = g.blocks.get(pos);
            String state = cell.state();
            if (state == null) continue;
            palette.merge(state, 1, Integer::sum);

            String id = GraphEvaluator.blockId(state);
            if (id != null && id.endsWith("_bed")) {
                bedBlocks++;
                String part = SignTextData.property(state, "part", "foot");
                if ("foot".equals(part)) {
                    beds++;
                } else if ("head".equals(part)) {
                    String facing = SignTextData.property(state, "facing", "north");
                    Vec3i footPos = pos.sub(facingStep(facing));
                    Cell footCell = g.blocks.get(footPos);
                    boolean hasFoot = footCell != null
                            && id.equals(GraphEvaluator.blockId(footCell.state()))
                            && "foot".equals(SignTextData.property(footCell.state(), "part", "foot"))
                            && facing.equals(SignTextData.property(footCell.state(), "facing", "north"));
                    if (!hasFoot) beds++;
                }
            } else if (isChestId(id) && !pairedChests.contains(pos)) {
                String type = SignTextData.property(state, "type", "single");
                String facing = SignTextData.property(state, "facing", "north");
                if ("left".equals(type) || "right".equals(type)) {
                    Vec3i partnerPos = pos.add(chestConnectedStep(facing, type));
                    Cell partner = g.blocks.get(partnerPos);
                    String expectedPartnerType = "left".equals(type) ? "right" : "left";
                    if (partner != null
                            && !pairedChests.contains(partnerPos)
                            && id.equals(GraphEvaluator.blockId(partner.state()))
                            && facing.equals(SignTextData.property(partner.state(), "facing", "north"))
                            && expectedPartnerType.equals(SignTextData.property(partner.state(), "type", "single"))) {
                        pairedChests.add(pos);
                        pairedChests.add(partnerPos);
                        doubleChests++;
                    } else {
                        singleChests++;
                    }
                } else {
                    singleChests++;
                }
            }

            SignTextData.Label label = SignTextData.extract(pos, state, cell.blockEntity());
            if (label != null) {
                JsonObject signObj = new JsonObject();
                signObj.add("pos", vecArray(pos.x(), pos.y(), pos.z()));
                signObj.addProperty("state", state);
                JsonArray linesArr = new JsonArray();
                for (String line : label.lines()) linesArr.add(line);
                signObj.add("lines", linesArr);
                signObj.addProperty("text", joinSignText(label.lines()));
                String color = "black";
                if (cell.blockEntity() instanceof CompoundTag tag) {
                    color = tag.getCompound("front_text").map(f -> f.getStringOr("color", "black")).orElse("black");
                }
                signObj.addProperty("color", color);
                signObj.addProperty("glow", label.glow());
                signs.add(signObj);
            }
        }
        return new BlockSummary(beds, bedBlocks, doubleChests, singleChests, signs, palette);
    }

    private static JsonArray regionsArray(Geometry g) {
        Map<JsonObject, List<Box>> grouped = new LinkedHashMap<>();
        for (Region r : g.regions) {
            grouped.computeIfAbsent(r.metadata(), ignored -> new ArrayList<>()).add(r.box());
        }
        JsonArray regions = new JsonArray();
        grouped.forEach((meta, boxList) -> {
            JsonObject entry = meta.deepCopy();
            JsonArray boxes = new JsonArray();
            long volume = 0;
            for (Box b : boxList) {
                Vec3i lo = b.min();
                Vec3i hi = b.maxExclusive().sub(GraphEvaluator.ONE);
                boxes.add(AssemblyGraph.JSON.toJsonTree(new int[]{lo.x(), lo.y(), lo.z(), hi.x(), hi.y(), hi.z()}));
                volume += b.volume();
            }
            entry.addProperty("box_count", boxList.size());
            entry.addProperty("volume", volume);
            entry.add("boxes", boxes);
            regions.add(entry);
        });
        return regions;
    }

    private static JsonArray parametersArray(AssemblyIo.Lasm lasm, AssemblyGraph graph, Map<String, JsonElement> overrides) {
        JsonArray out = new JsonArray();
        if (graph == null) return out;
        List<Node> inputs = new ArrayList<>();
        AssemblyGraph evalGraph = graph;
        for (Node n : graph.nodes) {
            if (ProceduralAssets.supported(n) && (lasm == null || ProceduralAssets.exposed(lasm, n.id))) {
                inputs.add(n);
            }
        }
        Node outerAsm = null;
        if (inputs.isEmpty() && graph.output != null) {
            Node outputNode = graph.nodes.stream().filter(n -> n.id.equals(graph.output)).findFirst().orElse(null);
            if (outputNode != null && outputNode.inputs.containsKey("geometry")) {
                Node upstream = graph.nodes.stream()
                        .filter(n -> n.id.equals(AssemblyGraph.sourceId(outputNode.inputs.get("geometry"))))
                        .findFirst().orElse(null);
                if (upstream != null && upstream.op == Op.ASSEMBLY && upstream.assembly != null) {
                    outerAsm = upstream;
                    evalGraph = upstream.assembly;
                    for (Node port : upstream.assembly.nodes) {
                        if (ProceduralAssets.supported(port)) inputs.add(port);
                    }
                }
            }
        }
        if (inputs.isEmpty()) return out;

        GraphEvaluator evaluator = new GraphEvaluator(graph, path -> new Geometry(), overrides);
        GraphEvaluator portEval = outerAsm != null ? evaluator.child(outerAsm) : evaluator;
        for (Node port : inputs) {
            JsonObject p = new JsonObject();
            p.addProperty("id", port.id);
            p.addProperty("name", port.name == null ? port.id : port.name);
            String typeName = switch (port.op) {
                case NUMBER_INPUT -> port.integer ? "integer" : "number";
                case VECTOR_INPUT -> "vector";
                case BLOCK_STATE_INPUT -> "block_state";
                case CURVE_INPUT -> "curve";
                default -> port.type().name().toLowerCase(Locale.ROOT);
            };
            p.addProperty("type", typeName);

            Object effective;
            try {
                effective = portEval.evaluate(port.id);
            } catch (RuntimeException e) {
                effective = defaultValue(port);
            }
            addTypedValue(p, "value", port, effective);
            addTypedValue(p, "default", port, defaultValue(port));

            ParamUiSpec ui = port.paramUi;
            PythonNode.Param pyCtrl = PythonNode.exposedControl(evalGraph, port);
            Double min = ui != null && ui.min != null ? ui.min : (pyCtrl != null ? pyCtrl.min() : null);
            Double max = ui != null && ui.max != null ? ui.max : (pyCtrl != null ? pyCtrl.max() : null);
            if (min != null) p.add("min", numberJson(min, port.integer));
            if (max != null) p.add("max", numberJson(max, port.integer));
            if (ui != null && ui.step > 0) p.add("step", numberJson(ui.step, false));
            if (ui != null && !ui.folder.isBlank()) p.addProperty("folder", ui.folder.strip());
            if (ui != null && !ui.unit.isBlank()) p.addProperty("unit", ui.unit.strip());
            if (ui != null && !ui.tooltip.isBlank()) p.addProperty("tooltip", ui.tooltip);
            p.addProperty("read_only", ui != null && ui.readOnly);
            out.add(p);
        }
        return out;
    }

    private static Object defaultValue(Node port) {
        return switch (port.op) {
            case NUMBER_INPUT -> port.integer ? (double) Math.round(port.value) : port.value;
            case VECTOR_INPUT -> port.vector != null ? port.vector : Vec3d.ZERO;
            case BLOCK_STATE_INPUT -> port.block != null ? port.block : "";
            case CURVE_INPUT -> Curve.EMPTY;
            default -> null;
        };
    }

    private static void addTypedValue(JsonObject obj, String key, Node port, Object val) {
        switch (port.op) {
            case NUMBER_INPUT -> {
                double d = val instanceof Number num ? num.doubleValue() : port.value;
                obj.add(key, numberJson(d, port.integer));
            }
            case VECTOR_INPUT -> {
                Vec3d v = val instanceof Vec3d vec ? vec : Vec3d.ZERO;
                JsonArray arr = new JsonArray();
                arr.add(numberJson(v.x(), false));
                arr.add(numberJson(v.y(), false));
                arr.add(numberJson(v.z(), false));
                obj.add(key, arr);
            }
            case BLOCK_STATE_INPUT -> obj.addProperty(key, val != null ? val.toString() : "");
            case CURVE_INPUT -> {
                Curve c = val instanceof Curve curve ? curve : Curve.EMPTY;
                JsonObject co = new JsonObject();
                JsonArray pts = new JsonArray();
                for (Vec3d pt : c.points()) {
                    JsonArray pa = new JsonArray();
                    pa.add(numberJson(pt.x(), false));
                    pa.add(numberJson(pt.y(), false));
                    pa.add(numberJson(pt.z(), false));
                    pts.add(pa);
                }
                co.add("points", pts);
                co.addProperty("closed", c.closed());
                obj.add(key, co);
            }
            default -> {}
        }
    }

    private static JsonPrimitive numberJson(double d, boolean integer) {
        if (!Double.isFinite(d)) return new JsonPrimitive(0);
        double v = d == 0.0 ? 0.0 : d;
        if (integer || (v == Math.rint(v) && Math.abs(v) < 1e15)) return new JsonPrimitive((long) Math.rint(v));
        return new JsonPrimitive(v);
    }

    private static boolean isChestId(String id) {
        if (id == null) return false;
        return id.equals("minecraft:chest")
                || id.equals("minecraft:trapped_chest")
                || id.equals("minecraft:copper_chest")
                || id.endsWith("_copper_chest");
    }

    private static Vec3i facingStep(String facing) {
        return switch (facing) {
            case "south" -> new Vec3i(0, 0, 1);
            case "east" -> new Vec3i(1, 0, 0);
            case "west" -> new Vec3i(-1, 0, 0);
            default -> new Vec3i(0, 0, -1); // north
        };
    }

    private static Vec3i chestConnectedStep(String facing, String type) {
        boolean left = "left".equals(type);
        // ChestBlock.getConnectedDirection: LEFT -> facing.getClockWise(), RIGHT -> facing.getCounterClockWise()
        return switch (facing) {
            case "south" -> left ? new Vec3i(-1, 0, 0) : new Vec3i(1, 0, 0);
            case "east" -> left ? new Vec3i(0, 0, 1) : new Vec3i(0, 0, -1);
            case "west" -> left ? new Vec3i(0, 0, -1) : new Vec3i(0, 0, 1);
            default -> left ? new Vec3i(1, 0, 0) : new Vec3i(-1, 0, 0); // north
        };
    }

    private static String joinSignText(String[] lines) {
        int end = lines.length;
        while (end > 0 && (lines[end - 1] == null || lines[end - 1].isEmpty())) end--;
        if (end == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < end; i++) {
            if (i > 0) sb.append('\n');
            sb.append(lines[i] == null ? "" : lines[i]);
        }
        return sb.toString();
    }

    private static JsonArray vecArray(int x, int y, int z) {
        JsonArray a = new JsonArray();
        a.add(x);
        a.add(y);
        a.add(z);
        return a;
    }
}
