package dev.vitruvius.editor.ui;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * The matching behind F3 (search every command), without UI types. A query matches a label when it is a prefix, when
 * its words start words of the label in order ("fr ev" finds "Frame everything"), when it is a substring, or else when
 * its letters appear in order. Earlier kinds of match, fewer gaps and shorter labels rank higher.
 */
public final class CommandSearch {
    private CommandSearch() {}

    /** One searchable command. */
    public record Entry(String label, String where, String shortcut, Runnable run) {}

    /** The score of a label for a query: higher is better, negative = no match. An empty query matches all equally. */
    public static int score(String query, String label) {
        String q = query.trim().toLowerCase(Locale.ROOT), l = label.toLowerCase(Locale.ROOT);
        if (q.isEmpty()) return 0;
        if (l.equals(q)) return 10_000;
        if (l.startsWith(q)) return 5_000 - l.length();
        // every query word is the start of a label word, in order
        String[] qw = q.split("\\s+"), lw = l.split("[\\s/:()\\-]+");
        int at = 0, hits = 0;
        for (String w : qw) {
            while (at < lw.length && !lw[at].startsWith(w)) at++;
            if (at == lw.length) break;
            hits++;
            at++;
        }
        if (hits == qw.length) return 3_000 - l.length();
        if (l.contains(q)) return 2_000 - l.indexOf(q) - l.length();
        // loose: the letters in order
        int i = 0, gaps = 0, last = -1;
        String letters = q.replace(" ", "");
        for (int k = 0; k < l.length() && i < letters.length(); k++) {
            if (l.charAt(k) == letters.charAt(i)) {
                if (last >= 0 && k != last + 1) gaps++;
                last = k;
                i++;
            }
        }
        return i == letters.length() ? 1_000 - gaps * 20 - l.length() : -1;
    }

    /** The matches of a query, best first (stable for equal scores), at most {@code limit}. */
    public static List<Entry> rank(String query, List<Entry> entries, int limit) {
        record Scored(Entry e, int s, int i) {}
        List<Scored> out = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            Entry e = entries.get(i);
            int s = Math.max(score(query, e.label()), score(query, e.where() + " " + e.label()) - 500);
            if (s >= 0) out.add(new Scored(e, s, i));
        }
        out.sort(Comparator.comparingInt((Scored x) -> -x.s()).thenComparingInt(Scored::i));
        List<Entry> r = new ArrayList<>();
        for (int i = 0; i < out.size() && i < limit; i++) r.add(out.get(i).e());
        return r;
    }
}
