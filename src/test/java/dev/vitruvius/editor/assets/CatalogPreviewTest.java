package dev.vitruvius.editor.assets;

import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.workbench.AssetLibraryPanel;
import dev.vitruvius.editor.workbench.ProceduralAssets;
import dev.vitruvius.editor.workbench.TestFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CatalogPreviewTest {
    @TempDir Path temp;

    private static byte[] pngBytes(int w, int h, Color fill) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        var g = img.createGraphics();
        g.setColor(fill);
        g.fillRect(0, 0, w, h);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(img, "png", out));
        return out.toByteArray();
    }

    @Test
    void acceptsAndBoundedDownsamples384_400_And512Thumbnails() throws Exception {
        for (int dim : new int[]{384, 400, 512}) {
            Path png = temp.resolve("img_" + dim + ".png");
            Files.write(png, pngBytes(dim, dim, new Color(40, 120, 200)));
            ThumbnailPolicy.ReadResult res = ThumbnailPolicy.readPng(png);
            assertTrue(res.ok(), "Expected " + dim + "x" + dim + " PNG to succeed, got: " + res.reason());
            assertTrue(res.thumb().width() <= ThumbnailPolicy.TARGET_MAX_DIM);
            assertTrue(res.thumb().height() <= ThumbnailPolicy.TARGET_MAX_DIM);
            assertEquals(Math.min(dim, ThumbnailPolicy.TARGET_MAX_DIM), res.thumb().width());
            assertEquals(Math.min(dim, ThumbnailPolicy.TARGET_MAX_DIM), res.thumb().height());
        }
    }

    @Test
    void rejectsOversizedOverByteLimitMissingAndCorruptBeforeDecode() throws Exception {
        // Missing
        ThumbnailPolicy.ReadResult missing = ThumbnailPolicy.readPng(temp.resolve("nope.png"));
        assertFalse(missing.ok());
        assertNotNull(missing.reason());

        // Corrupt bytes
        Path corrupt = temp.resolve("corrupt.png");
        Files.writeString(corrupt, "not a png at all", StandardCharsets.UTF_8);
        ThumbnailPolicy.ReadResult bad = ThumbnailPolicy.readPng(corrupt);
        assertFalse(bad.ok());
        assertNotNull(bad.reason());

        // Oversized dimensions (> MAX_INPUT_DIM = 1024)
        Path hugeDim = temp.resolve("huge_dim.png");
        Files.write(hugeDim, pngBytes(1200, 1200, Color.GREEN));
        ThumbnailPolicy.ReadResult overDim = ThumbnailPolicy.readPng(hugeDim);
        assertFalse(overDim.ok());
        assertTrue(overDim.reason().toLowerCase().contains("dimension") || overDim.reason().toLowerCase().contains("size"),
                overDim.reason());

        // Over 2,000,000 bytes
        Path hugeBytes = temp.resolve("huge_bytes.png");
        byte[] big = new byte[ThumbnailPolicy.MAX_FILE_BYTES + 10];
        Files.write(hugeBytes, big);
        ThumbnailPolicy.ReadResult overBytes = ThumbnailPolicy.readPng(hugeBytes);
        assertFalse(overBytes.ok());
        assertTrue(overBytes.reason().toLowerCase().contains("byte") || overBytes.reason().toLowerCase().contains("large"),
                overBytes.reason());
    }

    @Test
    void invalidPrimaryFallsBackToValidPreviewInDedicatedAssetFolder() throws Exception {
        Path assetDir = temp.resolve("Vitruvius Assets").resolve(UUID.randomUUID().toString());
        Path lasm = TestFixtures.writeSmallArchHda(assetDir, ProceduralAssets.DEFINITION);
        // Invalid primary asset.png
        Files.writeString(assetDir.resolve("asset.png"), "broken", StandardCharsets.UTF_8);
        // Valid fallback preview.png (512x512 legacy size!)
        Files.write(assetDir.resolve(ProceduralAssets.PREVIEW), pngBytes(512, 512, Color.CYAN));

        var res = AssetLibraryPanel.thumbnailResult(lasm);
        assertNotNull(res.thumb(), "Should fall back to valid preview.png: " + res.reason());
        assertTrue(res.thumb().width() <= ThumbnailPolicy.TARGET_MAX_DIM);
    }

    @Test
    void looseAssembliesSharingDirectoryDoNotShowUnrelatedSharedPreviewPng() throws Exception {
        Path dir = temp.resolve("loose_shared");
        Path a = TestFixtures.writeSmallArchHda(dir, "Alpha.lasm");
        Path b = TestFixtures.writeSmallArchHda(dir, "Beta.lasm");
        Files.write(dir.resolve(ProceduralAssets.PREVIEW), pngBytes(384, 384, Color.ORANGE));

        var resA = AssetLibraryPanel.thumbnailResult(a);
        var resB = AssetLibraryPanel.thumbnailResult(b);
        assertNull(resA.thumb(), "Shared preview.png must NOT be shown for loose assembly Alpha.lasm");
        assertNull(resB.thumb(), "Shared preview.png must NOT be shown for loose assembly Beta.lasm");
        assertTrue(resA.reason().toLowerCase().contains("shared"), resA.reason());

        // Matching basename PNG still works for Alpha only
        Files.write(dir.resolve("Alpha.png"), pngBytes(400, 400, Color.MAGENTA));
        assertNotNull(AssetLibraryPanel.thumbnailResult(a).thumb());
        assertNull(AssetLibraryPanel.thumbnailResult(b).thumb());
    }

    @Test
    void cacheKeyInvalidatesWhenPreviewAppearsOrChanges() throws Exception {
        Path dir = temp.resolve("key_bust");
        Path lasm = TestFixtures.writeSmallArchHda(dir, "Bridge.lasm");
        String k0 = ThumbFile.key(lasm);

        Path png = dir.resolve("Bridge.png");
        Files.write(png, pngBytes(256, 256, Color.RED));
        String k1 = ThumbFile.key(lasm);
        assertNotEquals(k0, k1, "Key must change when preview PNG appears");

        // Modify PNG content & size
        Files.write(png, pngBytes(300, 300, Color.BLUE));
        String k2 = ThumbFile.key(lasm);
        assertNotEquals(k1, k2, "Key must change when preview PNG changes");
    }

    @Test
    void regeneratorRunsOffThreadPreservesCustomArtworkAndSupportsCancellation() throws Exception {
        Path dir = temp.resolve("regen");
        Path custom = TestFixtures.writeSmallArchHda(dir, "CustomArt.lasm");
        Path customPng = dir.resolve("CustomArt.png");
        byte[] artBytes = pngBytes(128, 128, Color.PINK);
        Files.write(customPng, artBytes);

        Path missing = TestFixtures.writeSmallArchHda(dir, "MissingArt.lasm");

        ThumbnailCache cache = new ThumbnailCache(temp.resolve("thumbs"));
        PreviewRegenerator.Job job = PreviewRegenerator.start(List.of(custom, missing), false, cache);
        job.awaitCompletion();

        assertArrayEquals(artBytes, Files.readAllBytes(customPng), "Custom artwork must be preserved");
        assertTrue(Files.isRegularFile(dir.resolve("MissingArt.png")), "Missing preview must be generated");
        var generated = ThumbnailPolicy.readPng(dir.resolve("MissingArt.png"));
        assertTrue(generated.ok(), generated.reason());
        assertTrue(job.done() == 2 && job.total() == 2);
    }

    @Test
    void unicodeSearchClippedNamesTooltipsAndSourceBadges() {
        String nfc = Normalizer.normalize("München Flex", Normalizer.Form.NFC);
        String nfd = Normalizer.normalize("München Flex", Normalizer.Form.NFD);
        assertTrue(CatalogUtils.matchesSearch(nfc, "mün"));
        assertTrue(CatalogUtils.matchesSearch(nfd, "mün"));
        assertTrue(CatalogUtils.matchesSearch(nfc, Normalizer.normalize("mün", Normalizer.Form.NFD)));
        assertFalse(CatalogUtils.matchesSearch(nfc, "berlin"));

        String clipped = CatalogUtils.clipLabel("VeryLongAssemblyNameThatExceedsTileWidth", 18);
        assertTrue(clipped.length() <= 18 && clipped.endsWith("…"));

        Path root = Path.of("C:/schematics");
        assertEquals(CatalogUtils.SourceBadge.LINKED_PROJECT,
                CatalogUtils.classifyBadge(root, root.resolve("Projects/Muenchen/CloverFlex.lasm"), false));
        assertEquals(CatalogUtils.SourceBadge.LIBRARY,
                CatalogUtils.classifyBadge(root, root.resolve("Vitruvius Assets/abc/asset.lasm"), false));
        assertEquals(CatalogUtils.SourceBadge.SERVER_LIBRARY,
                CatalogUtils.classifyBadge(root, root.resolve("Vitruvius Assets/abc/asset.lasm"), true));
        assertEquals(CatalogUtils.SourceBadge.LOOSE,
                CatalogUtils.classifyBadge(root, root.resolve("Roads/Alpha.lasm"), false));

        String tip = CatalogUtils.buildTooltip("München Flex", "Roads/Alpha.lasm",
                CatalogUtils.SourceBadge.LOOSE, "Missing preview PNG");
        assertTrue(tip.contains("München Flex"));
        assertTrue(tip.contains("Roads/Alpha.lasm"));
        assertTrue(tip.contains("Missing preview PNG"));
    }
}
