package dev.vitruvius.editor.workbench;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.vitruvius.editor.core.Vec3i;
import java.io.*;
import java.util.*;
import java.util.zip.*;

/**
 * Sparse assembly-local terrain swath. An unknown column never implies a cut, fill, or Y=0 ground.
 * Tracks optional {@code worldOrigin} so moving an instance marks the snapshot stale, and optional
 * {@code fallbackWorldY} (separate from legacy local fallback parameters).
 */
public record TerrainProfile(
        long sampledAtMs,
        String dimension,
        int swathHalfWidth,
        int stride,
        Map<Long, Column> columns,
        Vec3i worldOrigin,
        Integer fallbackWorldY
) {
    public static final int NONE = Integer.MIN_VALUE;
    public record Column(int surfaceY, int solidY, int waterY, boolean loaded) {}
    public static final Column UNKNOWN = new Column(NONE, NONE, NONE, false);
    public record Stats(int minSolid, int maxSolid, int maxWater, int loaded, int total) {}

    /** Backward-compatible 5-arg constructor for legacy callers and tests. */
    public TerrainProfile(long sampledAtMs, String dimension, int swathHalfWidth, int stride, Map<Long, Column> columns) {
        this(sampledAtMs, dimension, swathHalfWidth, stride, columns, null, null);
    }

    public TerrainProfile {
        // Map.copyOf uses open addressing. Packed X/Z keys have highly correlated hashes.
        columns = Collections.unmodifiableMap(new HashMap<>(columns));
        if (stride < 1 || swathHalfWidth < 0 || columns.size() > 2_000_000) throw new IllegalArgumentException("Invalid swath");
    }

    public boolean isStale(Vec3i currentWorldOrigin) {
        if (worldOrigin == null || currentWorldOrigin == null) return false;
        return !worldOrigin.equals(currentWorldOrigin);
    }

    public TerrainProfile withFallbackWorldY(Integer worldY) {
        return new TerrainProfile(sampledAtMs, dimension, swathHalfWidth, stride, columns, worldOrigin, worldY);
    }

    public TerrainProfile withWorldOrigin(Vec3i origin) {
        return new TerrainProfile(sampledAtMs, dimension, swathHalfWidth, stride, columns, origin, fallbackWorldY);
    }

    /**
     * Converts a world-space fallback surface Y datum into assembly-local Y for an instance at
     * {@code instanceWorldY}. Example: world surface Y56 with instance at Y14 -> local 42;
     * moved to Y39 -> local 17.
     */
    public static int worldToLocalY(int worldSurfaceY, int instanceWorldY) {
        return worldSurfaceY - instanceWorldY;
    }

    /** Resolves local fallback Y: prefers explicit {@code fallbackWorldY} when set, else {@code legacyLocalDefault}. */
    public int resolveLocalFallbackY(int legacyLocalDefault, int instanceWorldY) {
        return fallbackWorldY != null ? worldToLocalY(fallbackWorldY, instanceWorldY) : legacyLocalDefault;
    }

    public int countLoaded() {
        int n = 0;
        for (var c : columns.values()) if (c.loaded) n++;
        return n;
    }

    public int countUnknown() {
        return columns.size() - countLoaded();
    }

    public static long key(int x, int z) { return ((long) x << 32) | (z & 0xffffffffL); }

    public Column at(int x, int z) { return columns.getOrDefault(key(x, z), UNKNOWN); }

    public Stats stats(int x0, int z0, int x1, int z1) {
        int lo = Integer.MAX_VALUE, hi = NONE, water = NONE, n = 0, total = 0;
        for (long x = Math.min(x0, x1); x <= Math.max(x0, x1); x++) {
            for (long z = Math.min(z0, z1); z <= Math.max(z0, z1); z++) {
                if (++total > 2_000_000) throw new IllegalArgumentException("Swath too large");
                var c = at((int) x, (int) z);
                if (!c.loaded) continue;
                n++;
                if (c.solidY != NONE) {
                    lo = Math.min(lo, c.solidY);
                    hi = Math.max(hi, c.solidY);
                }
                water = Math.max(water, c.waterY);
            }
        }
        return new Stats(lo == Integer.MAX_VALUE ? NONE : lo, hi, water, n, total);
    }

    public JsonObject toJson() {
        var o = new JsonObject();
        o.addProperty("sampledAtMs", sampledAtMs);
        o.addProperty("dimension", dimension);
        o.addProperty("swathHalfWidth", swathHalfWidth);
        o.addProperty("stride", stride);
        if (worldOrigin != null) {
            var orig = new JsonArray();
            orig.add(worldOrigin.x());
            orig.add(worldOrigin.y());
            orig.add(worldOrigin.z());
            o.add("worldOrigin", orig);
        }
        if (fallbackWorldY != null) {
            o.addProperty("fallbackWorldY", fallbackWorldY);
        }
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(new DeflaterOutputStream(bytes))) {
            out.writeInt(columns.size());
            for (var e : new TreeMap<>(columns).entrySet()) {
                var c = e.getValue();
                out.writeLong(e.getKey());
                out.writeInt(c.surfaceY);
                out.writeInt(c.solidY);
                out.writeInt(c.waterY);
                out.writeBoolean(c.loaded);
            }
        } catch (IOException ex) { throw new UncheckedIOException(ex); }
        o.addProperty("columns", Base64.getEncoder().encodeToString(bytes.toByteArray()));
        return o;
    }

    // The properties panel and all chunk evaluators share the decoded immutable snapshot.
    private static final Map<String, java.lang.ref.WeakReference<TerrainProfile>> recent = new LinkedHashMap<>();

    public static synchronized TerrainProfile fromJson(JsonObject o) {
        if (o == null) return null;
        Vec3i origin = null;
        if (o.has("worldOrigin") && o.get("worldOrigin").isJsonArray() && o.getAsJsonArray("worldOrigin").size() >= 3) {
            var a = o.getAsJsonArray("worldOrigin");
            origin = new Vec3i(a.get(0).getAsInt(), a.get(1).getAsInt(), a.get(2).getAsInt());
        }
        Integer fbWorldY = o.has("fallbackWorldY") && !o.get("fallbackWorldY").isJsonNull()
                ? o.get("fallbackWorldY").getAsInt() : null;
        String encoded = o.get("columns").getAsString();
        long sampledAt = o.get("sampledAtMs").getAsLong();
        String dim = o.get("dimension").getAsString();
        int swath = o.get("swathHalfWidth").getAsInt();
        int stride = o.get("stride").getAsInt();
        var ref = recent.get(encoded);
        var hit = ref == null ? null : ref.get();
        if (hit != null && hit.sampledAtMs == sampledAt && hit.dimension.equals(dim)
                && hit.swathHalfWidth == swath && hit.stride == stride
                && Objects.equals(hit.worldOrigin, origin)
                && Objects.equals(hit.fallbackWorldY, fbWorldY)) return hit;
        var map = new HashMap<Long, Column>();
        var bytes = Base64.getDecoder().decode(encoded);
        try (var in = new DataInputStream(new InflaterInputStream(new ByteArrayInputStream(bytes)))) {
            int n = in.readInt();
            if (n < 0 || n > 2_000_000) throw new IOException("Invalid terrain size");
            for (int i = 0; i < n; i++) {
                map.put(in.readLong(), new Column(in.readInt(), in.readInt(), in.readInt(), in.readBoolean()));
            }
            if (in.read() != -1 || map.size() != n) throw new IOException("Invalid terrain data");
            var result = new TerrainProfile(sampledAt, dim, swath, stride, map, origin, fbWorldY);
            if (recent.size() >= 4) recent.remove(recent.keySet().iterator().next());
            recent.put(encoded, new java.lang.ref.WeakReference<>(result));
            return result;
        } catch (IOException ex) { throw new IllegalArgumentException("Invalid terrain", ex); }
    }
}
