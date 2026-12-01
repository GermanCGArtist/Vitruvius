package dev.vitruvius.editor.capture;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Vec3i;

import java.util.ArrayList;
import java.util.List;

/**
 * The saved data of a capture object (the {@code data} JSON of its external node), read and written without Minecraft
 * types. Boxes are local blocks, {@code [x0, y0, z0, x1, y1, z1]} with the second corner exclusive, like
 * {@link Box}; like Litematica's sub-regions a capture may have several. The other fields are the save settings.
 */
public final class CaptureData {
    private CaptureData() {}

    public static final String BOXES = "boxes", NAME = "name", AUTHOR = "author", DESCRIPTION = "description",
            ENTITIES = "entities", SOURCE = "source", LAST_FILE = "lastFile";

    /** Where blocks are read from: the real world, or Litematica's schematic world (what placements show). */
    public static final String SOURCE_WORLD = "world", SOURCE_SCHEMATIC = "schematic";

    /** A new capture: one 8 x 6 x 8 box. */
    public static JsonObject create() {
        JsonObject o = new JsonObject();
        o.add(BOXES, boxesJson(List.of(new Box(Vec3i.ZERO, new Vec3i(8, 6, 8)))));
        o.addProperty(NAME, "Capture");
        o.addProperty(AUTHOR, "");
        o.addProperty(DESCRIPTION, "");
        o.addProperty(ENTITIES, true);
        o.addProperty(SOURCE, SOURCE_WORLD);
        return o;
    }

    public static List<Box> boxes(JsonObject data) {
        List<Box> out = new ArrayList<>();
        JsonElement e = data.get(BOXES);
        if (e == null || !e.isJsonArray()) return out;
        for (JsonElement b : e.getAsJsonArray()) {
            if (!b.isJsonArray() || b.getAsJsonArray().size() != 6) continue;
            JsonArray a = b.getAsJsonArray();
            try {
                Vec3i p = new Vec3i(a.get(0).getAsInt(), a.get(1).getAsInt(), a.get(2).getAsInt());
                Vec3i q = new Vec3i(a.get(3).getAsInt(), a.get(4).getAsInt(), a.get(5).getAsInt());
                Vec3i lo = new Vec3i(Math.min(p.x(), q.x()), Math.min(p.y(), q.y()), Math.min(p.z(), q.z()));
                Vec3i hi = new Vec3i(Math.max(p.x(), q.x()), Math.max(p.y(), q.y()), Math.max(p.z(), q.z()));
                if (hi.x() > lo.x() && hi.y() > lo.y() && hi.z() > lo.z()) out.add(new Box(lo, hi));
            } catch (RuntimeException ignored) {
                // a broken entry is skipped, the others stay
            }
        }
        return out;
    }

    static JsonArray boxesJson(List<Box> boxes) {
        JsonArray arr = new JsonArray();
        for (Box b : boxes) {
            JsonArray a = new JsonArray();
            a.add(b.min().x());
            a.add(b.min().y());
            a.add(b.min().z());
            a.add(b.maxExclusive().x());
            a.add(b.maxExclusive().y());
            a.add(b.maxExclusive().z());
            arr.add(a);
        }
        return arr;
    }

    /** A copy of the data with other boxes. */
    public static JsonObject withBoxes(JsonObject data, List<Box> boxes) {
        JsonObject o = data.deepCopy();
        o.add(BOXES, boxesJson(boxes));
        return o;
    }

    /** The box around all boxes (a 1-block box at the origin when there are none, so bounds always have volume). */
    public static Box union(JsonObject data) {
        Box u = null;
        for (Box b : boxes(data)) u = u == null ? b : u.union(b);
        return u != null ? u : new Box(Vec3i.ZERO, new Vec3i(1, 1, 1));
    }

    public static JsonObject resize(JsonObject data, int index, Box box) {
        List<Box> bs = boxes(data);
        if (index < 0 || index >= bs.size()) return null;
        bs.set(index, box);
        return withBoxes(data, bs);
    }

    public static JsonObject add(JsonObject data, Box box) {
        List<Box> bs = boxes(data);
        bs.add(box);
        return withBoxes(data, bs);
    }

    /** Removes a box; the last one cannot go (null). */
    public static JsonObject remove(JsonObject data, int index) {
        List<Box> bs = boxes(data);
        if (bs.size() <= 1 || index < 0 || index >= bs.size()) return null;
        bs.remove(index);
        return withBoxes(data, bs);
    }

    public static String str(JsonObject data, String key, String def) {
        JsonElement e = data.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : def;
    }

    public static boolean bool(JsonObject data, String key, boolean def) {
        JsonElement e = data.get(key);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean() ? e.getAsBoolean() : def;
    }

    /** Total blocks in all boxes, counting overlaps once per box (what the Properties window shows as volume). */
    public static long volume(JsonObject data) {
        long v = 0;
        for (Box b : boxes(data)) v += (long) b.size().x() * b.size().y() * b.size().z();
        return v;
    }
}
