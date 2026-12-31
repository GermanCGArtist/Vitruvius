package dev.vitruvius.editor.workbench;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import javax.imageio.ImageIO;

import static org.junit.jupiter.api.Assertions.*;

class CameraRigTest {
    private static byte[] makePng(boolean withPatch) throws Exception {
        BufferedImage img = new BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(40, 44, 52));
        g.fillRect(0, 0, 64, 48);
        if (withPatch) {
            g.setColor(Color.WHITE);
            g.fillRect(10, 10, 10, 10);
        }
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    @Test
    void roundTripsCameraBookmarks(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve(CameraRig.DEFAULT_FILENAME);
        CameraRig rig = CameraRig.defaultHighwayRig(-2860, 56, -690);
        rig.save(file);

        CameraRig loaded = CameraRig.load(file);
        assertEquals(6, loaded.list().size());
        assertNotNull(loaded.get("gore_closeup"));
        assertNotNull(loaded.get("night_lighting"));
        assertEquals(18000L, loaded.get("night_lighting").timeOfDay());
    }

    @Test
    void computesPixelDiffHeatmap() throws Exception {
        byte[] a = makePng(false);
        byte[] b = makePng(true);
        CameraRig.DiffResult diff = CameraRig.diffPng(a, b, 8);
        assertEquals(100, diff.changedPixels());
        assertTrue(diff.changedFraction() > 0.03 && diff.changedFraction() < 0.04);
        assertTrue(diff.heatmapPng().length > 0);
    }
}
