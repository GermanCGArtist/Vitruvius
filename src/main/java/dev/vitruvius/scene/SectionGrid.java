package dev.vitruvius.scene;

import dev.vitruvius.schematic.BlockPaletteGrid;

import java.util.*;

/**
 * 16x16x16 chunk-section spatial index for {@link LiveScene} with dirty-section tracking.
 * Section keys use Minecraft's standard {@code SectionPos.asLong(sx, sy, sz)} bit layout.
 */
public final class SectionGrid {
    private final Map<Long, String[]> sections = new HashMap<>();
    private final Set<Long> dirty = new HashSet<>();

    public static long sectionKey(int sx, int sy, int sz) {
        long k = 0L;
        k |= ((long) sx & 0x3FFFFFL) << 42;
        k |= ((long) sy & 0xFFFFFL);
        k |= ((long) sz & 0x3FFFFFL) << 20;
        return k;
    }

    public static int sectionX(long key) {
        return (int) (key >> 42);
    }

    public static int sectionY(long key) {
        return (int) ((key << 44) >> 44);
    }

    public static int sectionZ(long key) {
        return (int) ((key << 22) >> 42);
    }

    public synchronized String get(int wx, int wy, int wz) {
        long key = sectionKey(wx >> 4, wy >> 4, wz >> 4);
        String[] blocks = sections.get(key);
        if (blocks == null) return BlockPaletteGrid.AIR;
        String s = blocks[localIndex(wx, wy, wz)];
        return s == null ? BlockPaletteGrid.AIR : s;
    }

    public synchronized void setSection(long key, String[] blocksOrNull) {
        if (blocksOrNull == null) {
            sections.remove(key);
        } else {
            sections.put(key, blocksOrNull);
        }
        dirty.add(key);
    }

    public synchronized void markDirty(long key) {
        dirty.add(key);
    }

    public synchronized void clearDirty(long key) {
        dirty.remove(key);
    }

    public synchronized Set<Long> dirtySections() {
        return Set.copyOf(dirty);
    }

    public synchronized Set<Long> populatedSections() {
        return Set.copyOf(sections.keySet());
    }

    public synchronized void forEachBlock(int sx, int sy, int sz, LiveScene.BlockConsumer consumer) {
        String[] blocks = sections.get(sectionKey(sx, sy, sz));
        if (blocks == null) return;
        int baseX = sx << 4;
        int baseY = sy << 4;
        int baseZ = sz << 4;
        for (int ly = 0; ly < 16; ly++) {
            for (int lz = 0; lz < 16; lz++) {
                int row = (ly << 8) | (lz << 4);
                for (int lx = 0; lx < 16; lx++) {
                    String state = blocks[row | lx];
                    if (state != null) {
                        consumer.accept(baseX + lx, baseY + ly, baseZ + lz, state);
                    }
                }
            }
        }
    }

    public synchronized void clear() {
        dirty.addAll(sections.keySet());
        sections.clear();
    }

    public static int localIndex(int wx, int wy, int wz) {
        return ((wy & 15) << 8) | ((wz & 15) << 4) | (wx & 15);
    }
}
