package dev.vitruvius.editor.assets.online;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The public search API of minemev.com (documented at {@code https://www.minemev.com/api}), without network code so
 * it is unit-tested: the request URL and the parsing of an answer. Minemev's search also lists the posts of
 * redenmc.com, choculaterie.com and MCodex. Its documented download endpoint ({@code /api/files/<uuid>}) answers
 * 404 for every post (checked 2026-12-01), so a result only offers its web page; nothing is downloaded.
 */
public final class MinemevApi {
    private MinemevApi() {}

    public static final String BASE = "https://www.minemev.com";

    public enum Sort {
        NEWEST("newest", "Newest"), POPULAR("popular", "Popular"), DOWNLOADS("downloads", "Most downloaded"), OLDEST("oldest", "Oldest");

        public final String param, label;

        Sort(String param, String label) {
            this.param = param;
            this.label = label;
        }
    }

    /** One post of a search. */
    public record Result(String id, String vendor, String name, String author, String thumbUrl, int downloads,
                         List<String> versions, List<String> tags, String pageUrl, String published, String description) {}

    /** One page of results; {@code totalPages} is at least 1. */
    public record Page(List<Result> results, int page, int totalPages, int totalItems) {}

    /** The search request URL. An empty query lists everything in the chosen order. */
    public static String searchUrl(String query, Sort sort, int page) {
        StringBuilder sb = new StringBuilder(BASE).append("/api/search?");
        String q = query == null ? "" : query.strip();
        if (!q.isEmpty()) sb.append("search=").append(URLEncoder.encode(q, StandardCharsets.UTF_8)).append('&');
        sb.append("sort=").append((sort == null ? Sort.NEWEST : sort).param);
        sb.append("&page=").append(Math.max(1, page));
        return sb.toString();
    }

    /** The web page of a post: its own redirect when it has one, else Minemev's page for it. */
    static String pageUrl(String vendor, String id, String redirect) {
        if (redirect != null && redirect.startsWith("https://")) return redirect;
        String v = vendor == null || vendor.isBlank() ? "minemev" : vendor;
        return BASE + "/p/" + URLEncoder.encode(v, StandardCharsets.UTF_8) + "/" + URLEncoder.encode(id, StandardCharsets.UTF_8) + "/";
    }

    /** Parses a search answer. Throws IllegalArgumentException when it is not one. */
    public static Page parse(String json, int requestedPage) {
        JsonElement root;
        try {
            root = JsonParser.parseString(json);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("not JSON", e);
        }
        if (!root.isJsonObject() || !root.getAsJsonObject().has("posts")) throw new IllegalArgumentException("no posts in the answer");
        JsonObject o = root.getAsJsonObject();
        List<Result> out = new ArrayList<>();
        JsonElement posts = o.get("posts");
        if (posts.isJsonArray()) {
            for (JsonElement e : posts.getAsJsonArray()) {
                if (!e.isJsonObject()) continue;
                JsonObject p = e.getAsJsonObject();
                String id = str(p, "uuid");
                if (id.isEmpty()) continue;
                String vendor = str(p, "vendor");
                String thumb = str(p, "thumbnail_url");
                if (thumb.isEmpty() && p.has("images") && p.get("images").isJsonArray() && !p.getAsJsonArray("images").isEmpty()) {
                    thumb = p.getAsJsonArray("images").get(0).getAsString();
                }
                if (!thumb.startsWith("https://")) thumb = "";
                out.add(new Result(id, vendor.isEmpty() ? "minemev" : vendor, str(p, "post_name"), str(p, "User"), thumb, integer(p, "downloads"),
                        strings(p, "versions"), strings(p, "tags"), pageUrl(vendor, id, str(p, "url_redirect")), str(p, "published_at"), str(p, "description")));
            }
        }
        int pages = Math.max(1, integer(o, "total_pages"));
        int page = o.has("page") ? Math.max(1, integer(o, "page")) : Math.max(1, requestedPage);
        return new Page(out, page, pages, integer(o, "total_items"));
    }

    private static String str(JsonObject o, String k) {
        JsonElement e = o.get(k);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : "";
    }

    private static int integer(JsonObject o, String k) {
        JsonElement e = o.get(k);
        try {
            return e != null && e.isJsonPrimitive() ? e.getAsInt() : 0;
        } catch (RuntimeException ex) {
            return 0;
        }
    }

    private static List<String> strings(JsonObject o, String k) {
        List<String> out = new ArrayList<>();
        JsonElement e = o.get(k);
        if (e == null || !e.isJsonArray()) return out;
        for (JsonElement x : (JsonArray) e) if (x.isJsonPrimitive()) out.add(x.getAsString());
        return out;
    }

    /** A short source name for the UI ("minemev", "redenmc", "choculaterie", "MCodex"). */
    public static String vendorLabel(String vendor) {
        String v = vendor.toLowerCase(Locale.ROOT);
        if (v.contains("litematicagen") || v.contains("reden")) return "redenmc";
        return vendor;
    }
}
