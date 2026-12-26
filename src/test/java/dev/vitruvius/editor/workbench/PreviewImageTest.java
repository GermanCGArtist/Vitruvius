package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.GraphEvaluator.Cell;
import dev.vitruvius.editor.workbench.GraphEvaluator.Geometry;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class PreviewImageTest {
    private static BufferedImage decode(byte[] png) throws Exception {
        assertNotNull(png);
        assertTrue(png.length > 0);
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(png));
        assertNotNull(img, "must decode as PNG");
        return img;
    }

    private static int[] pixels(BufferedImage img) {
        return img.getRGB(0, 0, img.getWidth(), img.getHeight(), null, 0, img.getWidth());
    }

    @Test
    void optionsEffectiveMaxYAndFiltering() {
        var opts = new PreviewImage.Options(1, 10, 4, true);
        assertEquals(4, opts.effectiveMaxY());
        assertFalse(opts.includesY(0));
        assertTrue(opts.includesY(1));
        assertTrue(opts.includesY(4));
        assertFalse(opts.includesY(5));

        var onlyMax = new PreviewImage.Options(null, 3, null, true);
        assertEquals(3, onlyMax.effectiveMaxY());
        assertTrue(onlyMax.includesY(-5));
        assertTrue(onlyMax.includesY(3));
        assertFalse(onlyMax.includesY(4));
    }

    @Test
    void cutawayChangesRenderedPixelsAndEmptyRangeReturnsBackgroundPng() throws Exception {
        Geometry geo = new Geometry();
        for (int x = 0; x < 4; x++) {
            for (int z = 0; z < 4; z++) {
                geo.put(new Vec3i(x, 0, z), new Cell("minecraft:stone", null));
                geo.put(new Vec3i(x, 1, z), new Cell("minecraft:oak_planks", null));
                geo.put(new Vec3i(x, 2, z), new Cell("minecraft:red_wool", null));
            }
        }
        byte[] full = PreviewImage.render(geo, PreviewImage.View.ISO_SE, 256);
        byte[] clipped = PreviewImage.render(geo, PreviewImage.View.ISO_SE, 256,
                new PreviewImage.Options(null, null, 0, true));
        assertFalse(Arrays.equals(pixels(decode(full)), pixels(decode(clipped))),
                "clipY=0 must omit upper wool/oak layers");

        byte[] empty = PreviewImage.render(geo, PreviewImage.View.ISO_SE, 256,
                new PreviewImage.Options(10, 20, null, true));
        BufferedImage emptyImg = decode(empty);
        assertEquals(64, emptyImg.getWidth());
        assertEquals(64, emptyImg.getHeight());
    }

    @Test
    void signTextRenderingInIsoAndFrontRespectsFacingOcclusionAndOptions() throws Exception {
        Geometry geo = new Geometry();
        // 3x3 stone wall at z=0, with south-facing sign at (1,1,1)
        for (int x = 0; x < 3; x++) {
            for (int y = 0; y < 3; y++) {
                geo.put(new Vec3i(x, y, 0), new Cell("minecraft:stone_bricks", null));
            }
        }
        var alphaTag = SignTextData.toTag(false, "ALPHA\nLINE 2", "white", false);
        var omegaTag = SignTextData.toTag(false, "OMEGA\nLINE 2", "white", false);
        var glowTag = SignTextData.toTag(false, "ALPHA\nLINE 2", "white", true);

        geo.put(new Vec3i(1, 1, 1), new Cell("minecraft:oak_wall_sign[facing=south]", alphaTag));
        byte[] isoAlpha = PreviewImage.render(geo, PreviewImage.View.ISO_SE, 384);
        byte[] frontAlpha = PreviewImage.render(geo, PreviewImage.View.FRONT, 384);
        byte[] frontNoSigns = PreviewImage.render(geo, PreviewImage.View.FRONT, 384,
                new PreviewImage.Options(null, null, null, false));
        assertFalse(Arrays.equals(pixels(decode(frontAlpha)), pixels(decode(frontNoSigns))),
                "FRONT view must render visible south-facing sign");

        geo.put(new Vec3i(1, 1, 1), new Cell("minecraft:oak_wall_sign[facing=south]", omegaTag));
        byte[] isoOmega = PreviewImage.render(geo, PreviewImage.View.ISO_SE, 384);
        byte[] frontOmega = PreviewImage.render(geo, PreviewImage.View.FRONT, 384);
        assertFalse(Arrays.equals(pixels(decode(isoAlpha)), pixels(decode(isoOmega))),
                "ISO_SE pixels must change when signText changes");
        assertFalse(Arrays.equals(pixels(decode(frontAlpha)), pixels(decode(frontOmega))),
                "FRONT pixels must change when signText changes");

        geo.put(new Vec3i(1, 1, 1), new Cell("minecraft:oak_wall_sign[facing=south]", glowTag));
        byte[] frontGlow = PreviewImage.render(geo, PreviewImage.View.FRONT, 384);
        assertFalse(Arrays.equals(pixels(decode(frontAlpha)), pixels(decode(frontGlow))),
                "Glowing sign outline must change rendered pixels");

        // Back-facing sign (facing north) is culled from FRONT (+Z) view
        geo.put(new Vec3i(1, 1, 1), new Cell("minecraft:oak_wall_sign[facing=north]", alphaTag));
        byte[] backSignFront = PreviewImage.render(geo, PreviewImage.View.FRONT, 384);
        byte[] backSignNoSigns = PreviewImage.render(geo, PreviewImage.View.FRONT, 384,
                new PreviewImage.Options(null, null, null, false));
        assertArrayEquals(pixels(decode(backSignNoSigns)), pixels(decode(backSignFront)),
                "Back-facing sign must not render in FRONT view");

        // Occluded sign (opaque block directly in front at z=2) is culled
        geo.put(new Vec3i(1, 1, 1), new Cell("minecraft:oak_wall_sign[facing=south]", alphaTag));
        geo.put(new Vec3i(1, 1, 2), new Cell("minecraft:stone", null));
        byte[] occWithSigns = PreviewImage.render(geo, PreviewImage.View.FRONT, 384);
        byte[] occWithoutSigns = PreviewImage.render(geo, PreviewImage.View.FRONT, 384,
                new PreviewImage.Options(null, null, null, false));
        assertArrayEquals(pixels(decode(occWithoutSigns)), pixels(decode(occWithSigns)),
                "Occluded sign behind opaque block must not render");
    }

    @Test
    void rotatedIsoAndSideViewsRenderFrontFacingSignsAndTopSkipsVerticalSigns() throws Exception {
        Geometry geo = new Geometry();
        geo.put(new Vec3i(0, 0, 0), new Cell("minecraft:stone", null));
        geo.put(new Vec3i(1, 0, 0), new Cell("minecraft:oak_wall_sign[facing=east]",
                SignTextData.toTag(false, "EAST\nGATE", "yellow", false)));

        byte[] sideOn = PreviewImage.render(geo, PreviewImage.View.SIDE, 256);
        byte[] sideOff = PreviewImage.render(geo, PreviewImage.View.SIDE, 256,
                new PreviewImage.Options(null, null, null, false));
        assertFalse(Arrays.equals(pixels(decode(sideOn)), pixels(decode(sideOff))),
                "SIDE (+X) view must render east-facing sign");

        byte[] topOn = PreviewImage.render(geo, PreviewImage.View.TOP, 256);
        byte[] topOff = PreviewImage.render(geo, PreviewImage.View.TOP, 256,
                new PreviewImage.Options(null, null, null, false));
        assertArrayEquals(pixels(decode(topOff)), pixels(decode(topOn)),
                "TOP view must not render vertical signs edge-on");

        // ISO_NW looks from (-X, -Z) so east (+X) is back-facing; north-facing sign should render
        geo.put(new Vec3i(0, 0, -1), new Cell("minecraft:oak_wall_sign[facing=north]",
                SignTextData.toTag(false, "NORTH", "cyan", false)));
        byte[] nwNorth = PreviewImage.render(geo, PreviewImage.View.ISO_NW, 256);
        byte[] nwOff = PreviewImage.render(geo, PreviewImage.View.ISO_NW, 256,
                new PreviewImage.Options(null, null, null, false));
        assertFalse(Arrays.equals(pixels(decode(nwNorth)), pixels(decode(nwOff))),
                "ISO_NW view must render north-facing sign");
    }

    @Test
    void previewSignRasterDrawsGlyphsAndHandlesOutOfBoundsSafely() {
        int[] px = new int[40 * 30];
        Arrays.fill(px, 0x24272C);
        PreviewSignRaster.drawPlate(px, 40, 30, 0, 0, new String[]{"AB", "", "", ""}, 0x000000, false, 0x4A3020);
        boolean changed = false;
        for (int c : px) if (c != 0x24272C) { changed = true; break; }
        assertTrue(changed, "PreviewSignRaster must draw clamped plate without throwing");
    }
}
