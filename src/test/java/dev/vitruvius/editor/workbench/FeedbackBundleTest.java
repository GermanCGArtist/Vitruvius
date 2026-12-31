package dev.vitruvius.editor.workbench;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;

import static org.junit.jupiter.api.Assertions.*;

class FeedbackBundleTest {
    private static byte[] samplePng() throws Exception {
        BufferedImage img = new BufferedImage(128, 72, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    @Test
    void savesAndReloadsLatestBundle(@TempDir Path tempDir) throws Exception {
        byte[] raw = samplePng();
        FeedbackBundle.Context ctx = new FeedbackBundle.Context(
                "highway/DiamondFlex.vgs", "diamond-1", "minecraft:overworld",
                new double[]{-2860.5, 78.2, -612.0}, 145.0f, -18.5f, 70f,
                Map.of("hwy_lanes", "3", "ramp_style", "1"),
                List.of("bare-wall (2) at (-2860, 62, -640)")
        );
        List<FeedbackBundle.Stroke> strokes = List.of(
                new FeedbackBundle.Stroke("arrow", 0xFFF04E4E, 3f, List.of(new float[]{0.2f, 0.2f}, new float[]{0.6f, 0.5f})),
                new FeedbackBundle.Stroke("rect", 0xFFFFE066, 2.5f, List.of(new float[]{0.4f, 0.4f}, new float[]{0.8f, 0.7f}))
        );
        List<FeedbackBundle.Pin> pins = List.of(
                new FeedbackBundle.Pin(1, 0.6f, 0.5f, "Retaining wall steps awkwardly here", new int[]{-2852, 61, -638}, "minecraft:stone_brick_wall")
        );

        FeedbackBundle.Saved saved = FeedbackBundle.save(tempDir, raw, null, "Fix SW gore retaining wall", ctx, pins, strokes);
        assertTrue(Files.isRegularFile(saved.rawPng()));
        assertTrue(Files.isRegularFile(saved.annotatedPng()));
        assertTrue(Files.isRegularFile(saved.metaJson()));
        assertTrue(Files.isRegularFile(saved.promptMd()));
        assertTrue(saved.promptText().contains("highway/DiamondFlex.vgs"));
        assertTrue(saved.promptText().contains("Retaining wall steps awkwardly here"));
        assertTrue(saved.promptText().contains("reload_asset"));

        FeedbackBundle.Loaded latest = FeedbackBundle.loadLatest(tempDir, true);
        assertNotNull(latest);
        assertEquals(saved.dir().toAbsolutePath().normalize(), latest.dir().toAbsolutePath().normalize());
        assertNotNull(latest.annotatedPng());
        assertTrue(latest.annotatedPng().length > 0);
        assertEquals("highway/DiamondFlex.vgs", latest.meta().get("asset_path").getAsString());
    }
}
