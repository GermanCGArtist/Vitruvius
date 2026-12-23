package dev.vitruvius.schematic;

import net.minecraft.nbt.CompoundTag;

import java.util.*;

/**
 * Immutable, pure-Java 3D grid of block-state strings backed by a palette and Litematica-compatible
 * bit-packed {@code long[]} storage.
 */
public final class BlockPaletteGrid {
    public static final String AIR = "minecraft:air";

    private final int sizeX;
    private final int sizeY;
    private final int sizeZ;
    private final List<String> palette;
    private final int bitsPerEntry;
    private final long[] packedData;
    private volatile int nonAirCount;

    public BlockPaletteGrid(int sizeX, int sizeY, int sizeZ, List<String> palette, int bitsPerEntry, long[] packedData) {
        this(sizeX, sizeY, sizeZ, palette, bitsPerEntry, packedData, -1);
    }

    private BlockPaletteGrid(int sizeX, int sizeY, int sizeZ, List<String> palette, int bitsPerEntry, long[] packedData, int nonAirCount) {
        if (sizeX < 0 || sizeY < 0 || sizeZ < 0) {
            throw new IllegalArgumentException("Negative grid dimensions: " + sizeX + "x" + sizeY + "x" + sizeZ);
        }
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.palette = palette == null || palette.isEmpty() ? List.of(AIR) : List.copyOf(palette);
        this.bitsPerEntry = Math.max(2, bitsPerEntry);
        this.packedData = packedData == null ? new long[0] : packedData.clone();
        this.nonAirCount = nonAirCount >= 0 ? nonAirCount : -1;
    }

    public int sizeX() { return sizeX; }
    public int sizeY() { return sizeY; }
    public int sizeZ() { return sizeZ; }
    public long volume() { return (long) sizeX * sizeY * sizeZ; }
    public int nonAirCount() {
        int c = nonAirCount;
        if (c < 0) {
            c = countNonAir();
            nonAirCount = c;
        }
        return c;
    }
    public List<String> palette() { return palette; }
    public int bitsPerEntry() { return bitsPerEntry; }
    public long[] packedDataCopy() { return packedData.clone(); }

    public boolean inBounds(int x, int y, int z) {
        return x >= 0 && x < sizeX && y >= 0 && y < sizeY && z >= 0 && z < sizeZ;
    }

    public int getPaletteId(int x, int y, int z) {
        if (!inBounds(x, y, z) || packedData.length == 0) return 0;
        long index = ((long) y * sizeZ + z) * sizeX + x;
        long startBit = index * bitsPerEntry;
        int wordIdx = (int) (startBit >>> 6);
        int bitOffset = (int) (startBit & 63L);
        if (wordIdx >= packedData.length) return 0;
        long mask = (1L << bitsPerEntry) - 1L;
        if (bitOffset + bitsPerEntry <= 64) {
            return (int) ((packedData[wordIdx] >>> bitOffset) & mask);
        }
        int endOffset = 64 - bitOffset;
        long lo = packedData[wordIdx] >>> bitOffset;
        long hi = wordIdx + 1 < packedData.length ? (packedData[wordIdx + 1] << endOffset) : 0L;
        return (int) ((lo | hi) & mask);
    }

    public String get(int x, int y, int z) {
        if (!inBounds(x, y, z)) return AIR;
        int id = getPaletteId(x, y, z);
        if (id < 0 || id >= palette.size()) return AIR;
        return palette.get(id);
    }

    private int countNonAir() {
        long vol = volume();
        if (vol == 0 || packedData.length == 0) return 0;
        boolean[] isAirId = new boolean[palette.size()];
        for (int i = 0; i < palette.size(); i++) {
            isAirId[i] = isAir(palette.get(i));
        }
        long count = 0;
        long mask = (1L << bitsPerEntry) - 1L;
        for (long idx = 0; idx < vol; idx++) {
            long startBit = idx * bitsPerEntry;
            int wordIdx = (int) (startBit >>> 6);
            if (wordIdx >= packedData.length) break;
            int bitOffset = (int) (startBit & 63L);
            int id;
            if (bitOffset + bitsPerEntry <= 64) {
                id = (int) ((packedData[wordIdx] >>> bitOffset) & mask);
            } else {
                long lo = packedData[wordIdx] >>> bitOffset;
                long hi = wordIdx + 1 < packedData.length ? (packedData[wordIdx + 1] << (64 - bitOffset)) : 0L;
                id = (int) ((lo | hi) & mask);
            }
            if (id >= 0 && id < isAirId.length && !isAirId[id]) {
                count++;
            }
        }
        return count > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) count;
    }

    public static boolean isAir(String blockState) {
        return blockState == null
                || blockState.isEmpty()
                || AIR.equals(blockState)
                || "minecraft:cave_air".equals(blockState)
                || "minecraft:void_air".equals(blockState);
    }

    public static int bitsForPaletteSize(int paletteSize) {
        return Math.max(2, 32 - Integer.numberOfLeadingZeros(Math.max(1, paletteSize - 1)));
    }

    public static String toCanonicalString(CompoundTag tag) {
        if (tag == null) return AIR;
        String name = tag.getStringOr("Name", AIR);
        if (name.isEmpty()) name = AIR;
        CompoundTag props = tag.getCompoundOrEmpty("Properties");
        if (props.isEmpty()) return name;
        TreeMap<String, String> sorted = new TreeMap<>();
        for (String key : props.keySet()) {
            sorted.put(key, props.getStringOr(key, ""));
        }
        StringBuilder sb = new StringBuilder(name).append('[');
        boolean first = true;
        for (Map.Entry<String, String> e : sorted.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        sb.append(']');
        return sb.toString();
    }

    public static CompoundTag toNbtTag(String blockState) {
        CompoundTag tag = new CompoundTag();
        if (blockState == null || blockState.isEmpty()) {
            tag.putString("Name", AIR);
            return tag;
        }
        int bracket = blockState.indexOf('[');
        if (bracket < 0) {
            tag.putString("Name", blockState);
            return tag;
        }
        String name = blockState.substring(0, bracket);
        tag.putString("Name", name);
        int end = blockState.lastIndexOf(']');
        if (end > bracket + 1) {
            String inner = blockState.substring(bracket + 1, end);
            CompoundTag props = new CompoundTag();
            for (String pair : inner.split(",")) {
                int eq = pair.indexOf('=');
                if (eq > 0 && eq < pair.length() - 1) {
                    props.putString(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
                }
            }
            if (!props.isEmpty()) {
                tag.put("Properties", props);
            }
        }
        return tag;
    }

    public static Builder builder(int sizeX, int sizeY, int sizeZ) {
        return new Builder(sizeX, sizeY, sizeZ);
    }

    public static final class Builder {
        private final int sizeX;
        private final int sizeY;
        private final int sizeZ;
        private final List<String> palette = new ArrayList<>();
        private final Map<String, Integer> paletteIndex = new HashMap<>();
        private final int[] ids;

        private Builder(int sizeX, int sizeY, int sizeZ) {
            if (sizeX < 0 || sizeY < 0 || sizeZ < 0) {
                throw new IllegalArgumentException("Negative grid dimensions: " + sizeX + "x" + sizeY + "x" + sizeZ);
            }
            this.sizeX = sizeX;
            this.sizeY = sizeY;
            this.sizeZ = sizeZ;
            long vol = (long) sizeX * sizeY * sizeZ;
            if (vol > Integer.MAX_VALUE - 8) {
                throw new IllegalArgumentException("Grid volume too large: " + vol);
            }
            this.ids = new int[(int) vol];
            // Index 0 is always minecraft:air
            palette.add(AIR);
            paletteIndex.put(AIR, 0);
        }

        public void set(int x, int y, int z, String blockState) {
            if (x < 0 || x >= sizeX || y < 0 || y >= sizeY || z < 0 || z >= sizeZ) return;
            String state = (blockState == null || blockState.isEmpty()) ? AIR : blockState;
            Integer id = paletteIndex.get(state);
            if (id == null) {
                id = palette.size();
                palette.add(state);
                paletteIndex.put(state, id);
            }
            int idx = (y * sizeZ + z) * sizeX + x;
            ids[idx] = id;
        }

        public BlockPaletteGrid build() {
            int bits = bitsForPaletteSize(palette.size());
            long totalBits = (long) ids.length * bits;
            int wordCount = (int) ((totalBits + 63L) >>> 6);
            long[] packed = new long[wordCount];
            long mask = (1L << bits) - 1L;
            int nonAir = 0;
            boolean[] isAirId = new boolean[palette.size()];
            for (int i = 0; i < palette.size(); i++) {
                isAirId[i] = isAir(palette.get(i));
            }
            for (int i = 0; i < ids.length; i++) {
                int id = ids[i];
                if (!isAirId[id]) nonAir++;
                if (id == 0) continue;
                long startBit = (long) i * bits;
                int wordIdx = (int) (startBit >>> 6);
                int bitOffset = (int) (startBit & 63L);
                long val = id & mask;
                packed[wordIdx] |= (val << bitOffset);
                if (bitOffset + bits > 64) {
                    packed[wordIdx + 1] |= (val >>> (64 - bitOffset));
                }
            }
            return new BlockPaletteGrid(sizeX, sizeY, sizeZ, palette, bits, packed, nonAir);
        }
    }
}
