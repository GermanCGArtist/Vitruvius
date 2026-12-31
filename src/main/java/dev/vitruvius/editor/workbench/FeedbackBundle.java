package dev.vitruvius.editor.workbench;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;

/**
 * Pure-Java model and writer for annotated screenshot feedback bundles that can be pasted
 * directly into Antigravity (agy), Codex, or Claude Code, or fetched via the {@code feedback_latest}
 * MCP tool.
 * <p>
 * Each bundle directory under {@code <feedbackRoot>/<timestamp>/} contains:
 * <ul>
 *   <li>{@code raw.png} — unmodified capture for visual regression diffing</li>
 *   <li>{@code annotated.png} — composited arrows, rectangles, freehand marks, and numbered pins</li>
 *   <li>{@code meta.json} — structured camera, asset, parameter override, and pin metadata</li>
 *   <li>{@code prompt.md} — ready-to-paste Markdown prompt with absolute image path and coordinates</li>
 * </ul>
 */
public final class FeedbackBundle {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")
            .withZone(ZoneId.systemDefault());

    private FeedbackBundle() {}

    /** Normalized [0..1] annotation stroke drawn over the screenshot. */
    public record Stroke(String kind, int argb, float thickness, List<float[]> points) {
        public Stroke {
            points = points == null ? List.of() : List.copyOf(points);
        }
    }

    /** Numbered callout pin placed at normalized [0..1] image coordinates. */
    public record Pin(int number, float nx, float ny, String comment, int[] blockPos, String blockState) {
        public Pin {
            comment = comment == null ? "" : comment;
            blockPos = blockPos == null ? null : blockPos.clone();
        }
    }

    /** Scene and asset metadata captured alongside the screenshot. */
    public record Context(
            String assetPath,
            String placementId,
            String dimension,
            double[] cameraPos,
            float yaw,
            float pitch,
            float fov,
            Map<String, String> paramOverrides,
            List<String> nearbyDiagnostics
    ) {
        public Context {
            cameraPos = cameraPos == null ? null : cameraPos.clone();
            Map<String, String> copy = new LinkedHashMap<>();
            if (paramOverrides != null) copy.putAll(paramOverrides);
            paramOverrides = Collections.unmodifiableMap(copy);
            nearbyDiagnostics = nearbyDiagnostics == null ? List.of() : List.copyOf(nearbyDiagnostics);
        }

        public static Context empty() {
            return new Context(null, null, null, null, 0f, 0f, 70f, Map.of(), List.of());
        }
    }

    /** Saved bundle paths and prompt text returned to the UI and MCP tools. */
    public record Saved(Path dir, Path rawPng, Path annotatedPng, Path metaJson, Path promptMd, String promptText) {}

    /** Latest saved bundle loaded from disk for {@code feedback_latest}. */
    public record Loaded(Path dir, String promptText, JsonObject meta, byte[] annotatedPng) {}

    /** Composites vector strokes and numbered pins onto {@code rawPng} and encodes a PNG. */
    public static byte[] renderAnnotatedPng(byte[] rawPng, List<Stroke> strokes, List<Pin> pins) throws IOException {
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(rawPng));
        if (img == null) throw new IOException("Could not decode raw PNG screenshot");
        BufferedImage out = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        try {
            g.drawImage(img, 0, 0, null);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            int w = out.getWidth(), h = out.getHeight();
            if (strokes != null) {
                for (Stroke s : strokes) {
                    if (s.points().isEmpty()) continue;
                    g.setColor(new Color(s.argb(), true));
                    g.setStroke(new BasicStroke(Math.max(1.5f, s.thickness()), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    switch (s.kind()) {
                        case "rect" -> {
                            if (s.points().size() < 2) break;
                            float[] a = s.points().getFirst();
                            float[] b = s.points().getLast();
                            int x0 = Math.round(Math.min(a[0], b[0]) * w);
                            int y0 = Math.round(Math.min(a[1], b[1]) * h);
                            int rw = Math.round(Math.abs(b[0] - a[0]) * w);
                            int rh = Math.round(Math.abs(b[1] - a[1]) * h);
                            g.drawRect(x0, y0, rw, rh);
                        }
                        case "arrow" -> {
                            if (s.points().size() < 2) break;
                            float[] a = s.points().getFirst();
                            float[] b = s.points().getLast();
                            int x1 = Math.round(a[0] * w), y1 = Math.round(a[1] * h);
                            int x2 = Math.round(b[0] * w), y2 = Math.round(b[1] * h);
                            g.drawLine(x1, y1, x2, y2);
                            double angle = Math.atan2(y2 - y1, x2 - x1);
                            int head = Math.max(10, Math.round(s.thickness() * 4f));
                            int ax = (int) Math.round(x2 - head * Math.cos(angle - Math.PI / 6));
                            int ay = (int) Math.round(y2 - head * Math.sin(angle - Math.PI / 6));
                            int bx = (int) Math.round(x2 - head * Math.cos(angle + Math.PI / 6));
                            int by = (int) Math.round(y2 - head * Math.sin(angle + Math.PI / 6));
                            g.drawLine(x2, y2, ax, ay);
                            g.drawLine(x2, y2, bx, by);
                        }
                        default -> { // freehand pen
                            for (int i = 1; i < s.points().size(); i++) {
                                float[] a = s.points().get(i - 1);
                                float[] b = s.points().get(i);
                                g.drawLine(Math.round(a[0] * w), Math.round(a[1] * h),
                                        Math.round(b[0] * w), Math.round(b[1] * h));
                            }
                        }
                    }
                }
            }

            if (pins != null) {
                int r = Math.max(12, Math.min(w, h) / 48);
                g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, Math.max(11, r)));
                for (Pin pin : pins) {
                    int cx = Math.round(pin.nx() * w);
                    int cy = Math.round(pin.ny() * h);
                    g.setColor(new Color(0xF0, 0x4E, 0x4E, 235));
                    g.fillOval(cx - r, cy - r, r * 2, r * 2);
                    g.setColor(Color.WHITE);
                    g.setStroke(new BasicStroke(2f));
                    g.drawOval(cx - r, cy - r, r * 2, r * 2);
                    String label = Integer.toString(pin.number());
                    var fm = g.getFontMetrics();
                    int tx = cx - fm.stringWidth(label) / 2;
                    int ty = cy + (fm.getAscent() - fm.getDescent()) / 2;
                    g.drawString(label, tx, ty);
                }
            }
        } finally {
            g.dispose();
        }
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        ImageIO.write(out, "png", buf);
        return buf.toByteArray();
    }

    /** Formats a deterministic, tool-agnostic Markdown prompt for agy, Codex, or Claude Code. */
    public static String formatPrompt(Path annotatedPath, String summary, Context context, List<Pin> pins) {
        Context ctx = context == null ? Context.empty() : context;
        StringBuilder sb = new StringBuilder();
        sb.append("### Vitruvius Visual Feedback\n\n");
        if (annotatedPath != null) {
            sb.append("**Annotated screenshot:** `").append(annotatedPath.toAbsolutePath().normalize()).append("`\n");
        }
        if (ctx.assetPath() != null && !ctx.assetPath().isBlank()) {
            sb.append("**Asset:** `").append(ctx.assetPath()).append("`");
            if (ctx.placementId() != null && !ctx.placementId().isBlank()) {
                sb.append(" (placement `").append(ctx.placementId()).append("`)");
            }
            sb.append('\n');
        }
        if (ctx.cameraPos() != null && ctx.cameraPos().length == 3) {
            sb.append(String.format(java.util.Locale.ROOT,
                    "**Camera:** pos `(%.1f, %.1f, %.1f)` yaw `%.1f` pitch `%.1f` fov `%.0f`",
                    ctx.cameraPos()[0], ctx.cameraPos()[1], ctx.cameraPos()[2],
                    ctx.yaw(), ctx.pitch(), ctx.fov()));
            if (ctx.dimension() != null && !ctx.dimension().isBlank()) {
                sb.append(" dim `").append(ctx.dimension()).append('`');
            }
            sb.append('\n');
        }
        if (!ctx.paramOverrides().isEmpty()) {
            sb.append("**Parameter overrides:** ");
            List<String> pairs = new ArrayList<>();
            ctx.paramOverrides().forEach((k, v) -> pairs.add("`" + k + "=" + v + "`"));
            sb.append(String.join(", ", pairs)).append('\n');
        }
        if (summary != null && !summary.isBlank()) {
            sb.append("\n**Summary:** ").append(summary.trim()).append('\n');
        }
        if (pins != null && !pins.isEmpty()) {
            sb.append("\n**Pinned callouts:**\n");
            for (Pin pin : pins) {
                sb.append(pin.number()).append(". ");
                if (pin.blockPos() != null && pin.blockPos().length == 3) {
                    sb.append("`(").append(pin.blockPos()[0]).append(", ")
                            .append(pin.blockPos()[1]).append(", ")
                            .append(pin.blockPos()[2]).append(")` ");
                }
                if (pin.blockState() != null && !pin.blockState().isBlank()) {
                    sb.append("`").append(pin.blockState()).append("` — ");
                }
                sb.append(pin.comment().isBlank() ? "(see pin on screenshot)" : pin.comment().trim()).append('\n');
            }
        }
        if (!ctx.nearbyDiagnostics().isEmpty()) {
            sb.append("\n**Nearby diagnostics:**\n");
            for (String d : ctx.nearbyDiagnostics()) {
                sb.append("- ").append(d).append('\n');
            }
        }
        sb.append("\n**Workflow:** After editing the `.vgs`/`.lasm` generator, run `lint --strict` or call MCP `reload_asset` to refresh the live preview without reloading the world.\n");
        return sb.toString();
    }

    /** Saves a complete feedback bundle under {@code feedbackRoot/<timestamp>/} and updates {@code latest.txt}. */
    public static Saved save(Path feedbackRoot, byte[] rawPng, byte[] annotatedPng,
                             String summary, Context context, List<Pin> pins, List<Stroke> strokes) throws IOException {
        Files.createDirectories(feedbackRoot);
        String stamp = TS.format(Instant.now());
        Path dir = feedbackRoot.resolve(stamp);
        int suffix = 1;
        while (Files.exists(dir)) {
            dir = feedbackRoot.resolve(stamp + "-" + suffix++);
        }
        Files.createDirectories(dir);

        Path rawPath = dir.resolve("raw.png");
        Path annPath = dir.resolve("annotated.png");
        Path metaPath = dir.resolve("meta.json");
        Path promptPath = dir.resolve("prompt.md");

        byte[] finalAnn = annotatedPng != null ? annotatedPng : renderAnnotatedPng(rawPng, strokes, pins);
        String prompt = formatPrompt(annPath, summary, context, pins);

        JsonObject meta = toMetaJson(summary, context, pins, strokes);
        meta.addProperty("timestamp", Instant.now().toString());
        meta.addProperty("raw_png", rawPath.toAbsolutePath().normalize().toString());
        meta.addProperty("annotated_png", annPath.toAbsolutePath().normalize().toString());

        Files.write(rawPath, rawPng);
        Files.write(annPath, finalAnn);
        Files.writeString(metaPath, GSON.toJson(meta), StandardCharsets.UTF_8);
        Files.writeString(promptPath, prompt, StandardCharsets.UTF_8);
        Files.writeString(feedbackRoot.resolve("latest.txt"), dir.toAbsolutePath().normalize().toString(), StandardCharsets.UTF_8);

        return new Saved(dir, rawPath, annPath, metaPath, promptPath, prompt);
    }

    /** Loads the newest bundle pointed to by {@code feedbackRoot/latest.txt}, or null if none exists. */
    public static Loaded loadLatest(Path feedbackRoot, boolean includeImage) throws IOException {
        if (feedbackRoot == null) return null;
        Path pointer = feedbackRoot.resolve("latest.txt");
        if (!Files.isRegularFile(pointer)) return null;
        Path dir = Path.of(Files.readString(pointer, StandardCharsets.UTF_8).trim());
        if (!Files.isDirectory(dir)) return null;
        Path promptPath = dir.resolve("prompt.md");
        Path metaPath = dir.resolve("meta.json");
        Path annPath = dir.resolve("annotated.png");
        String prompt = Files.isRegularFile(promptPath) ? Files.readString(promptPath, StandardCharsets.UTF_8) : "";
        JsonObject meta = Files.isRegularFile(metaPath)
                ? JsonParser.parseString(Files.readString(metaPath, StandardCharsets.UTF_8)).getAsJsonObject()
                : new JsonObject();
        byte[] img = includeImage && Files.isRegularFile(annPath) ? Files.readAllBytes(annPath) : null;
        return new Loaded(dir, prompt, meta, img);
    }

    private static JsonObject toMetaJson(String summary, Context context, List<Pin> pins, List<Stroke> strokes) {
        Context ctx = context == null ? Context.empty() : context;
        JsonObject root = new JsonObject();
        root.addProperty("summary", summary == null ? "" : summary);
        if (ctx.assetPath() != null) root.addProperty("asset_path", ctx.assetPath());
        if (ctx.placementId() != null) root.addProperty("placement_id", ctx.placementId());
        if (ctx.dimension() != null) root.addProperty("dimension", ctx.dimension());
        if (ctx.cameraPos() != null && ctx.cameraPos().length == 3) {
            JsonObject cam = new JsonObject();
            JsonArray pos = new JsonArray();
            pos.add(ctx.cameraPos()[0]);
            pos.add(ctx.cameraPos()[1]);
            pos.add(ctx.cameraPos()[2]);
            cam.add("pos", pos);
            cam.addProperty("yaw", ctx.yaw());
            cam.addProperty("pitch", ctx.pitch());
            cam.addProperty("fov", ctx.fov());
            root.add("camera", cam);
        }
        JsonObject overrides = new JsonObject();
        ctx.paramOverrides().forEach(overrides::addProperty);
        root.add("param_overrides", overrides);
        JsonArray diags = new JsonArray();
        ctx.nearbyDiagnostics().forEach(diags::add);
        root.add("nearby_diagnostics", diags);

        JsonArray pinArr = new JsonArray();
        if (pins != null) {
            for (Pin p : pins) {
                JsonObject o = new JsonObject();
                o.addProperty("number", p.number());
                o.addProperty("nx", p.nx());
                o.addProperty("ny", p.ny());
                o.addProperty("comment", p.comment());
                if (p.blockPos() != null && p.blockPos().length == 3) {
                    JsonArray bp = new JsonArray();
                    bp.add(p.blockPos()[0]);
                    bp.add(p.blockPos()[1]);
                    bp.add(p.blockPos()[2]);
                    o.add("block_pos", bp);
                }
                if (p.blockState() != null) o.addProperty("block_state", p.blockState());
                pinArr.add(o);
            }
        }
        root.add("pins", pinArr);
        root.addProperty("stroke_count", strokes == null ? 0 : strokes.size());
        return root;
    }
}
