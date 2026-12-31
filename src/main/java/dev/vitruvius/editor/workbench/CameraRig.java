package dev.vitruvius.editor.workbench;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;

/**
 * Pure-Java named camera bookmark rig ({@code qa-cameras.json}) and pixel-diff heatmap generator
 * for repeatable before/after visual regression checks across procedural assets.
 */
public final class CameraRig {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    public static final String DEFAULT_FILENAME = "qa-cameras.json";

    /** One named camera bookmark (world or workbench mode). */
    public record Bookmark(
            String name,
            String mode,
            double[] pos,
            float yaw,
            float pitch,
            float fov,
            Long timeOfDay,
            int size,
            String note
    ) {
        public Bookmark {
            mode = (mode == null || mode.isBlank()) ? "world" : mode;
            pos = pos == null ? new double[]{0, 0, 0} : pos.clone();
            fov = fov <= 0f ? 70f : fov;
            size = size <= 0 ? 768 : Math.min(2048, size);
            note = note == null ? "" : note;
        }

        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("name", name);
            o.addProperty("mode", mode);
            JsonArray p = new JsonArray();
            for (double v : pos) p.add(v);
            o.add("pos", p);
            o.addProperty("yaw", yaw);
            o.addProperty("pitch", pitch);
            o.addProperty("fov", fov);
            if (timeOfDay != null) o.addProperty("time_of_day", timeOfDay);
            o.addProperty("size", size);
            if (!note.isBlank()) o.addProperty("note", note);
            return o;
        }

        public static Bookmark fromJson(JsonObject o) {
            String name = o.has("name") ? o.get("name").getAsString() : "shot";
            String mode = o.has("mode") ? o.get("mode").getAsString() : "world";
            double[] pos = {0, 0, 0};
            if (o.has("pos") && o.get("pos").isJsonArray()) {
                JsonArray arr = o.getAsJsonArray("pos");
                for (int i = 0; i < Math.min(3, arr.size()); i++) pos[i] = arr.get(i).getAsDouble();
            }
            float yaw = o.has("yaw") ? o.get("yaw").getAsFloat() : 0f;
            float pitch = o.has("pitch") ? o.get("pitch").getAsFloat() : 0f;
            float fov = o.has("fov") ? o.get("fov").getAsFloat() : 70f;
            Long tod = o.has("time_of_day") && !o.get("time_of_day").isJsonNull() ? o.get("time_of_day").getAsLong() : null;
            int size = o.has("size") ? o.get("size").getAsInt() : 768;
            String note = o.has("note") ? o.get("note").getAsString() : "";
            return new Bookmark(name, mode, pos, yaw, pitch, fov, tod, size, note);
        }
    }

    /** Pixel-level regression diff metrics and rendered heatmap PNG. */
    public record DiffResult(int width, int height, int changedPixels, double changedFraction, double meanChannelDelta, byte[] heatmapPng) {
        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("width", width);
            o.addProperty("height", height);
            o.addProperty("changed_pixels", changedPixels);
            o.addProperty("changed_percent", Math.round(changedFraction * 10000.0) / 100.0);
            o.addProperty("mean_channel_delta", Math.round(meanChannelDelta * 100.0) / 100.0);
            return o;
        }
    }

    private final Map<String, Bookmark> bookmarks = new LinkedHashMap<>();

    public void put(Bookmark b) {
        if (b == null || b.name() == null || b.name().isBlank()) {
            throw new IllegalArgumentException("Bookmark name is required");
        }
        bookmarks.put(b.name(), b);
    }

    public Bookmark get(String name) {
        return bookmarks.get(name);
    }

    public boolean remove(String name) {
        return bookmarks.remove(name) != null;
    }

    public List<Bookmark> list() {
        return Collections.unmodifiableList(new ArrayList<>(bookmarks.values()));
    }

    public JsonObject toJson() {
        JsonObject root = new JsonObject();
        JsonArray arr = new JsonArray();
        for (Bookmark b : bookmarks.values()) arr.add(b.toJson());
        root.add("cameras", arr);
        return root;
    }

    public void save(Path file) throws IOException {
        if (file.getParent() != null) Files.createDirectories(file.getParent());
        Files.writeString(file, GSON.toJson(toJson()), StandardCharsets.UTF_8);
    }

    public static CameraRig load(Path file) throws IOException {
        CameraRig rig = new CameraRig();
        if (file == null || !Files.isRegularFile(file)) return rig;
        JsonElement el = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
        if (el.isJsonObject() && el.getAsJsonObject().has("cameras")) {
            for (JsonElement item : el.getAsJsonObject().getAsJsonArray("cameras")) {
                if (item.isJsonObject()) rig.put(Bookmark.fromJson(item.getAsJsonObject()));
            }
        }
        return rig;
    }

    /** Default starter highway bookmarks relative to an asset origin. */
    public static CameraRig defaultHighwayRig(double ox, double oy, double oz) {
        CameraRig rig = new CameraRig();
        rig.put(new Bookmark("top_plan", "workbench", new double[]{ox, oy + 180, oz}, 0f, 90f, 70f, 6000L, 768, "Top-down plan view"));
        rig.put(new Bookmark("under_bridge", "world", new double[]{ox - 28, oy + 3, oz + 12}, -65f, -5f, 70f, 6000L, 768, "Under-bridge clearance & bearings"));
        rig.put(new Bookmark("gore_closeup", "world", new double[]{ox - 140, oy + 16, oz + 38}, -140f, 22f, 65f, 6000L, 768, "SW gore taper & retaining wall"));
        rig.put(new Bookmark("retaining_wall", "world", new double[]{ox - 75, oy + 14, oz + 50}, -165f, 15f, 65f, 6000L, 768, "Retaining wall profile & connections"));
        rig.put(new Bookmark("pier_detail", "world", new double[]{ox + 18, oy + 6, oz + 16}, 45f, -8f, 65f, 6000L, 768, "Pier cap footing & abutment bearing"));
        rig.put(new Bookmark("night_lighting", "world", new double[]{ox - 90, oy + 34, oz + 70}, -130f, 26f, 70f, 18000L, 768, "Night lighting coverage check"));
        return rig;
    }

    /**
     * Computes a pixel-level diff between two PNG screenshots and renders a heatmap PNG where
     * unchanged pixels are dimmed grayscale and changed pixels glow red-to-yellow by delta.
     */
    public static DiffResult diffPng(byte[] beforePng, byte[] afterPng, int channelThreshold) throws IOException {
        BufferedImage a = ImageIO.read(new ByteArrayInputStream(beforePng));
        BufferedImage b = ImageIO.read(new ByteArrayInputStream(afterPng));
        if (a == null || b == null) throw new IOException("Could not decode before/after PNG image");
        int w = Math.min(a.getWidth(), b.getWidth());
        int h = Math.min(a.getHeight(), b.getHeight());
        int threshold = Math.max(0, channelThreshold);
        BufferedImage heat = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);

        int changed = 0;
        double sumDelta = 0.0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int rgbA = a.getRGB(x, y);
                int rgbB = b.getRGB(x, y);
                int dr = Math.abs(((rgbA >> 16) & 0xFF) - ((rgbB >> 16) & 0xFF));
                int dg = Math.abs(((rgbA >> 8) & 0xFF) - ((rgbB >> 8) & 0xFF));
                int db = Math.abs((rgbA & 0xFF) - (rgbB & 0xFF));
                int maxD = Math.max(dr, Math.max(dg, db));
                sumDelta += (dr + dg + db) / 3.0;
                if (maxD > threshold) {
                    changed++;
                    int gVal = Math.min(255, maxD * 2);
                    int outRgb = (255 << 16) | (gVal << 8) | 32;
                    heat.setRGB(x, y, outRgb);
                } else {
                    int lum = (((rgbB >> 16) & 0xFF) + ((rgbB >> 8) & 0xFF) + (rgbB & 0xFF)) / 6;
                    heat.setRGB(x, y, (lum << 16) | (lum << 8) | lum);
                }
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(heat, "png", out);
        double total = Math.max(1.0, (double) w * h);
        return new DiffResult(w, h, changed, changed / total, sumDelta / total, out.toByteArray());
    }
}
