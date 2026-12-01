package dev.vitruvius.editor.assets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ThumbnailTest {
    private static final double YAW = Math.toRadians(225), PITCH = Math.toRadians(32);
    private static final int ALL = 0x3F, RED = 0xFFFF0000;

    @Test
    void nothingToDrawGivesTheBackground() {
        int[] px = ThumbnailRaster.render(List.of(), 4, 4, 4, 32, 32, YAW, PITCH, 0);
        assertFalse(ThumbnailRaster.anyDrawn(px, 0));
    }

    @Test
    void oneCubeFillsTheMiddleAndTheTopIsBrightest() {
        int[] px = ThumbnailRaster.render(List.of(new ThumbnailRaster.Cube(0, 0, 0, RED, ALL)), 1, 1, 1, 64, 64, YAW, PITCH, 0);
        assertTrue(ThumbnailRaster.anyDrawn(px, 0));
        assertNotEquals(0, px[32 * 64 + 32], "the centre shows the cube");
        assertEquals(0, px[0], "the corners stay empty (the margin)");
        int max = 0;
        for (int v : px) max = Math.max(max, (v >>> 16) & 0xFF);
        assertEquals(255, max, "the top face is drawn at full brightness");
    }

    @Test
    void aBigGridIsFittedIntoTheImage() {
        List<ThumbnailRaster.Cube> row = new ArrayList<>();
        for (int x = 0; x < 50; x++) row.add(new ThumbnailRaster.Cube(x, 0, 0, RED, ALL));
        int[] px = ThumbnailRaster.render(row, 50, 1, 1, 64, 64, YAW, PITCH, 0);
        int left = 64, right = -1;
        for (int y = 0; y < 64; y++) {
            for (int x = 0; x < 64; x++) {
                if (px[y * 64 + x] != 0) {
                    left = Math.min(left, x);
                    right = Math.max(right, x);
                }
            }
        }
        assertTrue(left >= 1 && right <= 62, "inside the margins: " + left + ".." + right);
        assertTrue(right - left > 40, "and it uses the width: " + left + ".." + right);
    }

    @Test
    void hiddenFacesAreNotDrawn() {
        int[] none = ThumbnailRaster.render(List.of(new ThumbnailRaster.Cube(0, 0, 0, RED, 0)), 1, 1, 1, 32, 32, YAW, PITCH, 0);
        assertFalse(ThumbnailRaster.anyDrawn(none, 0), "a cube with no visible face draws nothing");
    }

    @Test
    void theCacheFileRoundTripsAndRejectsJunk(@TempDir Path dir) throws Exception {
        ThumbFile.Info info = new ThumbFile.Info("Tower", "Ann", "a test", 4, 9, 4, 120);
        int[] px = {1, 2, 3, 4};
        Path f = dir.resolve("a.vthumb");
        ThumbFile.write(f, new ThumbFile.Thumb(info, 2, 2, px));
        ThumbFile.Thumb back = ThumbFile.read(f);
        assertEquals(info, back.info());
        assertArrayEquals(px, back.argb());
        assertEquals("4 x 9 x 4", back.info().sizeText());
        Files.writeString(dir.resolve("b.vthumb"), "not a thumbnail");
        assertNull(ThumbFile.read(dir.resolve("b.vthumb")));
        assertNull(ThumbFile.read(dir.resolve("missing.vthumb")));
    }

    @Test
    void theKeyChangesWithTheFile() {
        String k = ThumbFile.key("C:/s/a.litematic", 100, 5);
        assertEquals(k, ThumbFile.key("c:/S/A.litematic", 100, 5), "the path is compared without case (Windows)");
        assertNotEquals(k, ThumbFile.key("C:/s/a.litematic", 101, 5));
        assertNotEquals(k, ThumbFile.key("C:/s/a.litematic", 100, 6));
    }

    @Test
    void abgrSwapsRedAndBlue() {
        assertEquals(0xFF0000FF, ThumbnailCache.abgr(0xFFFF0000));
    }
}
