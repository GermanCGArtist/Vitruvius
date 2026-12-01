package dev.vitruvius.editor.assets.online;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class MinemevApiTest {
    /** The shape of a real answer (field names as minemev.com sends them, checked 2026-12-01), with made-up posts. */
    private static final String ANSWER = """
            {"posts": [
              {"post_name": "Test Farm", "uuid": "11111111-2222-3333-4444-555555555555", "images": ["https://cdn.example.com/a.png"],
               "description": "x", "tags": ["farm", "iron"], "versions": ["1.21.4"], "User": "Alice", "downloads": 42,
               "published_at": "2025-01-02T03:04:05Z", "thumbnail_url": "https://cdn.example.com/a.png", "vendor": "minemev"},
              {"post_name": "Gen Post", "uuid": "gen-slug", "images": [], "User": "Bob", "downloads": 7, "vendor": "LitematicaGen",
               "url_redirect": "https://redenmc.com/litematica/gen-slug"},
              {"post_name": "Choc", "uuid": "abc", "images": ["http://insecure.example.com/b.jpg"], "User": "C", "downloads": "oops",
               "vendor": "choculaterie", "url_redirect": ""},
              {"post_name": "No id"}
            ], "total_pages": 169, "total_items": 1690, "pagesize": 10, "page": 3}""";

    @Test
    void theSearchUrlCarriesOnlyQuerySortAndPage() {
        assertEquals("https://www.minemev.com/api/search?search=iron+farm&sort=popular&page=2",
                MinemevApi.searchUrl("  iron farm ", MinemevApi.Sort.POPULAR, 2));
        assertEquals("https://www.minemev.com/api/search?sort=newest&page=1", MinemevApi.searchUrl("", null, 0));
        assertTrue(MinemevApi.searchUrl("a&b=c", MinemevApi.Sort.NEWEST, 1).contains("search=a%26b%3Dc"), "the query is encoded");
    }

    @Test
    void anAnswerIsParsed() {
        MinemevApi.Page p = MinemevApi.parse(ANSWER, 3);
        assertEquals(3, p.page());
        assertEquals(169, p.totalPages());
        assertEquals(1690, p.totalItems());
        assertEquals(3, p.results().size(), "a post without an id is skipped");
        MinemevApi.Result a = p.results().get(0);
        assertEquals("Test Farm", a.name());
        assertEquals("Alice", a.author());
        assertEquals(42, a.downloads());
        assertEquals(List.of("1.21.4"), a.versions());
        assertEquals("https://cdn.example.com/a.png", a.thumbUrl());
        assertEquals("https://www.minemev.com/p/minemev/11111111-2222-3333-4444-555555555555/", a.pageUrl());
    }

    @Test
    void redirectsInsecureImagesAndBadNumbers() {
        MinemevApi.Page p = MinemevApi.parse(ANSWER, 3);
        assertEquals("https://redenmc.com/litematica/gen-slug", p.results().get(1).pageUrl(), "a post with its own page links there");
        assertEquals("redenmc", MinemevApi.vendorLabel(p.results().get(1).vendor()));
        MinemevApi.Result c = p.results().get(2);
        assertEquals("", c.thumbUrl(), "only https images are fetched");
        assertEquals(0, c.downloads());
        assertEquals("https://www.minemev.com/p/choculaterie/abc/", c.pageUrl());
    }

    @Test
    void somethingElseIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> MinemevApi.parse("<html>Nothing Found</html>", 1));
        assertThrows(IllegalArgumentException.class, () -> MinemevApi.parse("{\"error\": 1}", 1));
        assertEquals(1, MinemevApi.parse("{\"posts\": []}", 1).totalPages());
    }

    @Test
    void imagesAreFittedIntoTheSquare() {
        int[] wide = new int[4 * 2];
        java.util.Arrays.fill(wide, 0xFF00FF00);
        int[] out = ImageFit.fit(wide, 4, 2, 4);
        assertEquals(0, out[0], "letterbox above");
        assertEquals(0xFF00FF00, out[4 + 1], "the picture in the middle rows");
        assertEquals(0, out[3 * 4], "letterbox below");
        int[] big = new int[100 * 100];
        java.util.Arrays.fill(big, 0xFF102030);
        int[] small = ImageFit.fit(big, 100, 100, 8);
        for (int v : small) assertEquals(0xFF102030, v);
    }
}
