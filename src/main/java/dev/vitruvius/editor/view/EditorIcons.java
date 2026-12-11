package dev.vitruvius.editor.view;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.liskov.ui.host.LiskovUiHost;
import imgui.ImDrawList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.Map;

/**
 * Open-source Lucide icons (ISC license) rendered from {@code assets/vitruvius/icons/lucide-atlas.png}
 * as a tinted white-alpha sprite atlas. Unknown names draw nothing. Colours are packed ImGui colours.
 */
public final class EditorIcons {
    private static final Logger LOG = LoggerFactory.getLogger("vitruvius-icons");
    private static final String ATLAS_PATH = "/assets/vitruvius/icons/lucide-atlas.png";
    private static final int COLS = 8;
    private static final int ROWS = 9;

    private static final Map<String, Integer> INDEX = Map.ofEntries(
            Map.entry("cursor", 0),
            Map.entry("move", 1),
            Map.entry("rotate", 2),
            Map.entry("mirror", 3),
            Map.entry("magnet", 4),
            Map.entry("undo", 5),
            Map.entry("redo", 6),
            Map.entry("eye", 7),
            Map.entry("eyeoff", 8),
            Map.entry("lock", 9),
            Map.entry("folder", 10),
            Map.entry("shape", 11),
            Map.entry("input", 12),
            Map.entry("number", 13),
            Map.entry("minus", 14),
            Map.entry("divide", 15),
            Map.entry("align", 16),
            Map.entry("brush", 17),
            Map.entry("object", 18),
            Map.entry("assembly", 19),
            Map.entry("cutter", 20),
            Map.entry("boolean", 21),
            Map.entry("array", 22),
            Map.entry("link", 23),
            Map.entry("project", 24),
            Map.entry("loose", 25),
            Map.entry("sync", 26),
            Map.entry("chev", 27),
            Map.entry("chevdown", 28),
            Map.entry("plus", 29),
            Map.entry("close", 30),
            Map.entry("trash", 31),
            Map.entry("dup", 32),
            Map.entry("export", 33),
            Map.entry("front", 34),
            Map.entry("back", 35),
            Map.entry("explode", 36),
            Map.entry("realise", 37),
            Map.entry("group", 38),
            Map.entry("local", 39),
            Map.entry("frame", 40),
            Map.entry("active", 41),
            Map.entry("grip", 42),
            Map.entry("kebab", 43),
            Map.entry("layout", 44),
            Map.entry("search", 45),
            Map.entry("box", 46),
            Map.entry("help", 47),
            Map.entry("areas", 48),
            Map.entry("instance", 49),
            Map.entry("empty", 50),
            Map.entry("map", 51),
            Map.entry("capture", 52),
            Map.entry("clip", 53),
            Map.entry("math", 54),
            Map.entry("vector", 55),
            Map.entry("separate", 56),
            Map.entry("combine", 57),
            Map.entry("netbox", 58),
            Map.entry("arrange", 59),
            Map.entry("trackpad", 60),
            Map.entry("mouse", 61),
            Map.entry("loader", 62),
            Map.entry("flag", 63),
            Map.entry("python", 64)   // Simple Icons (CC0), not Lucide
    );

    private static GpuTexture atlasTex;
    private static GpuTextureView atlasView;
    private static long atlasId;
    private static boolean loadFailed;

    private EditorIcons() {}

    /** Draws one Lucide icon centered at ({@code cx}, {@code cy}) with half-size {@code r}. */
    public static void draw(ImDrawList dl, String name, float cx, float cy, float r, int col) {
        if (dl == null || name == null || r <= 0f) return;
        Integer idx = INDEX.get(name);
        if (idx == null) return;
        long tex = atlas();
        if (tex == 0L) return;

        int colIdx = idx % COLS;
        int rowIdx = idx / COLS;
        float pad = 0.5f / 512f;
        float u0 = (float) colIdx / COLS + pad;
        float v0 = (float) rowIdx / ROWS + pad;
        float u1 = (float) (colIdx + 1) / COLS - pad;
        float v1 = (float) (rowIdx + 1) / ROWS - pad;
        dl.addImage(tex, cx - r, cy - r, cx + r, cy + r, u0, v0, u1, v1, col);
    }

    /** A spinner: a 270 degree arc turning 0.7 s per turn. */
    public static void spinner(ImDrawList dl, float cx, float cy, float r, int col, double timeSeconds) {
        if (dl == null || r <= 0f) return;
        float a0 = (float) ((timeSeconds / 0.7) % 1.0) * 360f;
        float thick = Math.max(1.6f, r * 0.28f);
        int seg = 18;
        float px = 0, py = 0;
        for (int i = 0; i <= seg; i++) {
            double a = Math.toRadians(a0 + 270.0 * i / seg);
            float qx = cx + (float) Math.cos(a) * r;
            float qy = cy + (float) Math.sin(a) * r;
            if (i > 0) dl.addLine(px, py, qx, qy, col, thick);
            px = qx;
            py = qy;
        }
    }

    private static long atlas() {
        if (atlasId != 0L && atlasTex != null && !atlasTex.isClosed()) return atlasId;
        if (loadFailed) return 0L;
        try (InputStream in = EditorIcons.class.getResourceAsStream(ATLAS_PATH)) {
            if (in == null) {
                loadFailed = true;
                LOG.warn("[vitruvius] missing icon atlas resource {}", ATLAS_PATH);
                return 0L;
            }
            BufferedImage bi = ImageIO.read(in);
            if (bi == null) {
                loadFailed = true;
                return 0L;
            }
            int w = bi.getWidth(), h = bi.getHeight();
            GpuDevice dev = RenderSystem.getDevice();
            atlasTex = dev.createTexture("Vitruvius Lucide atlas",
                    GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                    GpuFormat.RGBA8_UNORM, w, h, 1, 1);
            atlasView = dev.createTextureView(atlasTex);
            try (NativeImage img = new NativeImage(NativeImage.Format.RGBA, w, h, false)) {
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) {
                        int argb = bi.getRGB(x, y);
                        int a = (argb >>> 24) & 0xFF;
                        int red = (argb >>> 16) & 0xFF;
                        int green = (argb >>> 8) & 0xFF;
                        int blue = argb & 0xFF;
                        img.setPixelABGR(x, y, (a << 24) | (blue << 16) | (green << 8) | red);
                    }
                }
                CommandEncoder enc = dev.createCommandEncoder();
                enc.writeToTexture(atlasTex, img);
                enc.submit();
            }
            atlasId = LiskovUiHost.registerTexture(atlasView);
            return atlasId;
        } catch (Throwable t) {
            loadFailed = true;
            LOG.warn("[vitruvius] failed to upload Lucide atlas: {}", t.toString());
            return 0L;
        }
    }
}
