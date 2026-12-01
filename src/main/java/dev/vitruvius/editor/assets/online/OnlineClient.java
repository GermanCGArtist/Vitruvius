package dev.vitruvius.editor.assets.online;

import dev.vitruvius.editor.assets.ThumbFile;
import dev.vitruvius.editor.assets.ThumbnailCache;
import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The network side of the Online tab: Minemev searches and the result thumbnails, on background threads. Plain
 * {@link HttpURLConnection} (java.base): the trimmed Java runtimes some launchers ship have no {@code java.net.http}.
 * Only what the user typed is sent (the query, the order and the page); the User-Agent names the mod and nothing about
 * the player. Thumbnails are PNG or JPEG (decoded with stb_image, which ships with Minecraft); WebP shows a placeholder.
 */
public final class OnlineClient {
    private static final String USER_AGENT = "Vitruvius (Minecraft mod; schematic browser)";
    private static final int MAX_BYTES = 4 << 20;

    private final ExecutorService pool = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "Vitruvius online");
        t.setDaemon(true);
        return t;
    });

    /** GETs a URL (redirects followed, https only); the body, at most 4 MB. */
    static byte[] get(String url, String accept) throws IOException {
        URI uri = URI.create(url);
        if (!"https".equals(uri.getScheme())) throw new IOException("only https");
        HttpURLConnection c = (HttpURLConnection) uri.toURL().openConnection();
        c.setConnectTimeout(10_000);
        c.setReadTimeout(20_000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", USER_AGENT);
        if (accept != null) c.setRequestProperty("Accept", accept);
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IOException(uri.getHost() + " answered " + code);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    if (out.size() > MAX_BYTES) throw new IOException("answer too big");
                }
                return out.toByteArray();
            }
        } finally {
            c.disconnect();
        }
    }

    /** One search, off the render thread. */
    public CompletableFuture<MinemevApi.Page> search(String query, MinemevApi.Sort sort, int page) {
        String url = MinemevApi.searchUrl(query, sort, page);
        return CompletableFuture.supplyAsync(() -> {
            try {
                return MinemevApi.parse(new String(get(url, "application/json"), StandardCharsets.UTF_8), page);
            } catch (IOException e) {
                throw new IllegalStateException("no answer from minemev.com (" + e.getMessage() + ")");
            }
        }, pool);
    }

    /** The thumbnail of a result as a cache entry (fetched and decoded in the background). Null for no image. */
    public ThumbnailCache.Entry thumbnail(ThumbnailCache cache, MinemevApi.Result r) {
        if (r.thumbUrl().isEmpty()) return null;
        return cache.remote(r.thumbUrl(), () -> fetchImage(r));
    }

    private ThumbFile.Thumb fetchImage(MinemevApi.Result r) throws Exception {
        byte[] bytes = get(r.thumbUrl(), "image/png,image/jpeg,image/*");
        if (bytes.length == 0) throw new IOException("empty image");
        int[] argb;
        int w, h;
        ByteBuffer buf = MemoryUtil.memAlloc(bytes.length);
        try (MemoryStack st = MemoryStack.stackPush()) {
            buf.put(bytes).flip();
            IntBuffer pw = st.mallocInt(1), ph = st.mallocInt(1), pc = st.mallocInt(1);
            ByteBuffer px = STBImage.stbi_load_from_memory(buf, pw, ph, pc, 4);
            if (px == null) throw new IOException("not a PNG or JPEG image");
            try {
                w = pw.get(0);
                h = ph.get(0);
                argb = new int[w * h];
                for (int i = 0; i < argb.length; i++) {
                    int rr = px.get(i * 4) & 0xFF, gg = px.get(i * 4 + 1) & 0xFF, bb = px.get(i * 4 + 2) & 0xFF, aa = px.get(i * 4 + 3) & 0xFF;
                    argb[i] = aa << 24 | rr << 16 | gg << 8 | bb;
                }
            } finally {
                STBImage.stbi_image_free(px);
            }
        } finally {
            MemoryUtil.memFree(buf);
        }
        int size = ThumbnailCache.SIZE;
        ThumbFile.Info info = new ThumbFile.Info(r.name(), r.author(), "", 0, 0, 0, 0);
        return new ThumbFile.Thumb(info, size, size, ImageFit.fit(argb, w, h, size));
    }
}
