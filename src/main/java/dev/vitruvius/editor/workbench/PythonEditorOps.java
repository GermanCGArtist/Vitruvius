package dev.vitruvius.editor.workbench;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java code editing operations for the Houdini-style Python node editor:
 * smart auto-indent, block Tab/Shift+Tab, comment toggling, line duplication/movement,
 * auto-closing pairs, smart backspace, find/replace, error line parsing, and UTF-8 offset conversion.
 */
public final class PythonEditorOps {
    private PythonEditorOps() {}

    public record EditResult(String text, int cursor, int selStart, int selEnd) {}

    public record Match(int start, int end) {}

    public record AutoCloseResult(String insert, int cursorAdvance, boolean skipNext) {}

    private static final Pattern LINE_ERROR = Pattern.compile("\\bLine\\s+(\\d+)\\b");

    public static int lineOf(String text, int pos) {
        if (text == null || text.isEmpty()) return 1;
        int clamped = Math.clamp(pos, 0, text.length());
        int line = 1;
        for (int i = 0; i < clamped; i++) if (text.charAt(i) == '\n') line++;
        return line;
    }

    public static int colOf(String text, int pos) {
        if (text == null || text.isEmpty()) return 0;
        int clamped = Math.clamp(pos, 0, text.length());
        int nl = text.lastIndexOf('\n', Math.max(0, clamped - 1));
        return clamped - (nl + 1);
    }

    public static int lineStart(String text, int line1Based) {
        if (text == null || text.isEmpty() || line1Based <= 1) return 0;
        int line = 1;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                line++;
                if (line == line1Based) return i + 1;
            }
        }
        return text.length();
    }

    public static int lineEnd(String text, int line1Based) {
        int start = lineStart(text, line1Based);
        int nl = text.indexOf('\n', start);
        return nl < 0 ? text.length() : nl;
    }

    /** Extracts 1-based line number from messages like {@code "Line 12: ..."}, or {@code -1}. */
    public static int extractErrorLine(String message) {
        if (message == null || message.isEmpty()) return -1;
        Matcher m = LINE_ERROR.matcher(message);
        if (!m.find()) return -1;
        try { return Integer.parseInt(m.group(1)); }
        catch (NumberFormatException e) { return -1; }
    }

    /** Smart Enter: preserves line indentation and adds 4 spaces when code before {@code #} ends with {@code :}. */
    public static EditResult newlineIndent(String text, int cursor) {
        if (text == null) text = "";
        int pos = Math.clamp(cursor, 0, text.length());
        int ls = text.lastIndexOf('\n', Math.max(0, pos - 1)) + 1;
        int indentEnd = ls;
        while (indentEnd < pos && text.charAt(indentEnd) == ' ') indentEnd++;
        String baseIndent = text.substring(ls, indentEnd);

        String before = stripLineComment(text.substring(ls, pos)).stripTrailing();
        boolean opensBlock = before.endsWith(":");
        String indent = opensBlock ? baseIndent + "    " : baseIndent;

        String inserted = "\n" + indent;
        String next = text.substring(0, pos) + inserted + text.substring(pos);
        int nextPos = pos + inserted.length();
        return new EditResult(next, nextPos, nextPos, nextPos);
    }

    /** Tab / Shift+Tab on a selection or single line (4-space indents). */
    public static EditResult indentLines(String text, int selStart, int selEnd, boolean dedent) {
        if (text == null) text = "";
        int a = Math.clamp(Math.min(selStart, selEnd), 0, text.length());
        int b = Math.clamp(Math.max(selStart, selEnd), 0, text.length());

        if (a == b && !dedent) {
            int col = colOf(text, a);
            int spaces = 4 - (col % 4);
            String pad = " ".repeat(spaces);
            String next = text.substring(0, a) + pad + text.substring(a);
            int p = a + spaces;
            return new EditResult(next, p, p, p);
        }

        int blockStart = text.lastIndexOf('\n', Math.max(0, a - 1)) + 1;
        int endAnchor = (b > a && b > 0 && text.charAt(b - 1) == '\n') ? b - 1 : b;
        int blockEnd = text.indexOf('\n', endAnchor);
        if (blockEnd < 0) blockEnd = text.length();

        String slice = text.substring(blockStart, blockEnd);
        String[] lines = slice.split("\n", -1);
        StringBuilder rebuilt = new StringBuilder();
        int firstDelta = 0, totalDelta = 0;

        for (int i = 0; i < lines.length; i++) {
            String ln = lines[i];
            String updated;
            int delta;
            if (dedent) {
                int remove = 0;
                while (remove < 4 && remove < ln.length() && ln.charAt(remove) == ' ') remove++;
                updated = ln.substring(remove);
                delta = -remove;
            } else {
                if (ln.isEmpty() && lines.length > 1) {
                    updated = ln;
                    delta = 0;
                } else {
                    updated = "    " + ln;
                    delta = 4;
                }
            }
            if (i == 0) firstDelta = delta;
            totalDelta += delta;
            if (i > 0) rebuilt.append('\n');
            rebuilt.append(updated);
        }

        String next = text.substring(0, blockStart) + rebuilt + text.substring(blockEnd);
        if (a == b) {
            int nextCur = Math.max(blockStart, a + firstDelta);
            return new EditResult(next, nextCur, nextCur, nextCur);
        }
        int nextA = Math.max(blockStart, a + firstDelta);
        int nextB = Math.max(nextA, b + totalDelta);
        return new EditResult(next, nextB, nextA, nextB);
    }

    /** Ctrl+/ : toggle {@code # } comments across all lines touched by the selection/cursor. */
    public static EditResult toggleComments(String text, int selStart, int selEnd) {
        if (text == null) text = "";
        int a = Math.clamp(Math.min(selStart, selEnd), 0, text.length());
        int b = Math.clamp(Math.max(selStart, selEnd), 0, text.length());
        int blockStart = text.lastIndexOf('\n', Math.max(0, a - 1)) + 1;
        int endAnchor = (b > a && b > 0 && text.charAt(b - 1) == '\n') ? b - 1 : b;
        int blockEnd = text.indexOf('\n', endAnchor);
        if (blockEnd < 0) blockEnd = text.length();

        String[] lines = text.substring(blockStart, blockEnd).split("\n", -1);
        boolean allCommented = true;
        int minIndent = Integer.MAX_VALUE;
        for (String ln : lines) {
            if (ln.isBlank()) continue;
            int ind = leadingSpaces(ln);
            minIndent = Math.min(minIndent, ind);
            if (!ln.substring(ind).startsWith("#")) allCommented = false;
        }
        if (minIndent == Integer.MAX_VALUE) minIndent = 0;

        StringBuilder rebuilt = new StringBuilder();
        int firstDelta = 0, totalDelta = 0;
        for (int i = 0; i < lines.length; i++) {
            String ln = lines[i];
            String updated = ln;
            int delta = 0;
            if (!ln.isBlank()) {
                if (allCommented) {
                    int ind = leadingSpaces(ln);
                    int cut = ln.startsWith("# ", ind) ? 2 : 1;
                    updated = ln.substring(0, ind) + ln.substring(ind + cut);
                    delta = -cut;
                } else {
                    int at = Math.min(minIndent, ln.length());
                    updated = ln.substring(0, at) + "# " + ln.substring(at);
                    delta = 2;
                }
            }
            if (i == 0) firstDelta = delta;
            totalDelta += delta;
            if (i > 0) rebuilt.append('\n');
            rebuilt.append(updated);
        }
        String next = text.substring(0, blockStart) + rebuilt + text.substring(blockEnd);
        if (a == b) {
            int c = Math.max(blockStart, a + firstDelta);
            return new EditResult(next, c, c, c);
        }
        int nextA = Math.max(blockStart, a + firstDelta);
        int nextB = Math.max(nextA, b + totalDelta);
        return new EditResult(next, nextB, nextA, nextB);
    }

    /** Ctrl+D: duplicates the selected text, or the current line when nothing is selected. */
    public static EditResult duplicateSelectionOrLine(String text, int selStart, int selEnd) {
        if (text == null) text = "";
        int a = Math.clamp(Math.min(selStart, selEnd), 0, text.length());
        int b = Math.clamp(Math.max(selStart, selEnd), 0, text.length());
        if (a != b) {
            String dup = text.substring(a, b);
            String next = text.substring(0, b) + dup + text.substring(b);
            return new EditResult(next, b + dup.length(), b, b + dup.length());
        }
        int ls = text.lastIndexOf('\n', Math.max(0, a - 1)) + 1;
        int le = text.indexOf('\n', a);
        if (le < 0) le = text.length();
        String line = text.substring(ls, le);
        String next = text.substring(0, le) + "\n" + line + text.substring(le);
        int newCur = a + line.length() + 1;
        return new EditResult(next, newCur, newCur, newCur);
    }

    /** Alt+Up (-1) / Alt+Down (+1): moves the selected line(s) up or down by one line. */
    public static EditResult moveLines(String text, int selStart, int selEnd, int delta) {
        if (text == null || (delta != -1 && delta != 1)) return new EditResult(text == null ? "" : text, selStart, selStart, selEnd);
        int a = Math.clamp(Math.min(selStart, selEnd), 0, text.length());
        int b = Math.clamp(Math.max(selStart, selEnd), 0, text.length());
        int blockStart = text.lastIndexOf('\n', Math.max(0, a - 1)) + 1;
        int endAnchor = (b > a && b > 0 && text.charAt(b - 1) == '\n') ? b - 1 : b;
        int blockEnd = text.indexOf('\n', endAnchor);
        if (blockEnd < 0) blockEnd = text.length();

        if (delta < 0) {
            if (blockStart == 0) return new EditResult(text, b, a, b);
            int prevStart = text.lastIndexOf('\n', Math.max(0, blockStart - 2)) + 1;
            String prevLine = text.substring(prevStart, blockStart - 1);
            String block = text.substring(blockStart, blockEnd);
            String next = text.substring(0, prevStart) + block + "\n" + prevLine + text.substring(blockEnd);
            int shift = -(prevLine.length() + 1);
            return new EditResult(next, b + shift, a + shift, b + shift);
        } else {
            if (blockEnd >= text.length()) return new EditResult(text, b, a, b);
            int nextEnd = text.indexOf('\n', blockEnd + 1);
            if (nextEnd < 0) nextEnd = text.length();
            String nextLine = text.substring(blockEnd + 1, nextEnd);
            String block = text.substring(blockStart, blockEnd);
            String next = text.substring(0, blockStart) + nextLine + "\n" + block + text.substring(nextEnd);
            int shift = nextLine.length() + 1;
            return new EditResult(next, b + shift, a + shift, b + shift);
        }
    }

    /**
     * Smart Backspace when there is no selection:
     * 1) deletes empty auto-closed pair {@code () [] {} "" ''} if cursor sits between them;
     * 2) deletes back to the previous 4-space tab stop if only spaces precede cursor on the line;
     * 3) returns {@code null} otherwise so normal single-character Backspace runs.
     */
    public static EditResult smartBackspace(String text, int cursor) {
        if (text == null || cursor <= 0 || cursor > text.length()) return null;
        if (cursor < text.length()) {
            char prev = text.charAt(cursor - 1);
            char next = text.charAt(cursor);
            if ((prev == '(' && next == ')') || (prev == '[' && next == ']') || (prev == '{' && next == '}')
                    || (prev == '"' && next == '"') || (prev == '\'' && next == '\'')) {
                String out = text.substring(0, cursor - 1) + text.substring(cursor + 1);
                int p = cursor - 1;
                return new EditResult(out, p, p, p);
            }
        }
        int ls = text.lastIndexOf('\n', cursor - 1) + 1;
        int col = cursor - ls;
        if (col >= 2) {
            boolean allSpaces = true;
            for (int i = ls; i < cursor; i++) {
                if (text.charAt(i) != ' ') { allSpaces = false; break; }
            }
            if (allSpaces) {
                int remove = col % 4 == 0 ? 4 : col % 4;
                String out = text.substring(0, cursor - remove) + text.substring(cursor);
                int p = cursor - remove;
                return new EditResult(out, p, p, p);
            }
        }
        return null;
    }

    /** Returns auto-closing pair / skip instruction when typing {@code ch} at {@code cursor}, or {@code null}. */
    public static AutoCloseResult autoClose(String text, int cursor, char ch) {
        if (text == null) text = "";
        int pos = Math.clamp(cursor, 0, text.length());
        char next = pos < text.length() ? text.charAt(pos) : 0;

        if ((ch == ')' || ch == ']' || ch == '}' || ch == '"' || ch == '\'') && next == ch) {
            if (ch == '"' || ch == '\'') {
                if (insideQuoteOf(text, pos, ch)) return new AutoCloseResult("", 1, true);
            } else {
                return new AutoCloseResult("", 1, true);
            }
        }
        if (ch == '(' || ch == '[' || ch == '{') {
            if (next == 0 || Character.isWhitespace(next) || next == ')' || next == ']' || next == '}' || next == ',' || next == ':') {
                char close = ch == '(' ? ')' : ch == '[' ? ']' : '}';
                return new AutoCloseResult(ch + "" + close, 1, false);
            }
            return null;
        }
        if (ch == '"' || ch == '\'') {
            char prev = pos > 0 ? text.charAt(pos - 1) : 0;
            if (!insideQuoteOf(text, pos, ch) && !Character.isLetterOrDigit(prev) && prev != ch
                    && (next == 0 || Character.isWhitespace(next) || next == ')' || next == ']' || next == '}' || next == ',' || next == ':')) {
                return new AutoCloseResult(ch + "" + ch, 1, false);
            }
        }
        return null;
    }

    public static List<Match> findMatches(String text, String query, boolean matchCase) {
        if (text == null || query == null || query.isEmpty()) return List.of();
        String hay = matchCase ? text : text.toLowerCase(Locale.ROOT);
        String needle = matchCase ? query : query.toLowerCase(Locale.ROOT);
        List<Match> out = new ArrayList<>();
        int idx = 0;
        while ((idx = hay.indexOf(needle, idx)) >= 0) {
            out.add(new Match(idx, idx + query.length()));
            idx += query.length();
        }
        return out;
    }

    public static String replaceAll(String text, String query, String replacement, boolean matchCase) {
        if (text == null || query == null || query.isEmpty()) return text == null ? "" : text;
        String rep = replacement == null ? "" : replacement;
        List<Match> matches = findMatches(text, query, matchCase);
        if (matches.isEmpty()) return text;
        StringBuilder out = new StringBuilder(text.length());
        int last = 0;
        for (Match m : matches) {
            out.append(text, last, m.start()).append(rep);
            last = m.end();
        }
        out.append(text, last, text.length());
        return out.toString();
    }

    /** Converts a UTF-8 byte offset (as reported by Dear ImGui) to a Java {@code String} char index. */
    public static int utf8ByteToCharIndex(String text, int byteOffset) {
        if (text == null || text.isEmpty() || byteOffset <= 0) return 0;
        int bytes = 0;
        int i = 0;
        while (i < text.length() && bytes < byteOffset) {
            int cp = text.codePointAt(i);
            int cpBytes = cp <= 0x7F ? 1 : cp <= 0x7FF ? 2 : cp <= 0xFFFF ? 3 : 4;
            if (bytes + cpBytes > byteOffset) break;
            bytes += cpBytes;
            i += Character.charCount(cp);
        }
        return i;
    }

    /** Converts a Java {@code String} char index to a UTF-8 byte offset for Dear ImGui. */
    public static int charToUtf8ByteIndex(String text, int charIndex) {
        if (text == null || text.isEmpty() || charIndex <= 0) return 0;
        int end = Math.min(charIndex, text.length());
        return text.substring(0, end).getBytes(StandardCharsets.UTF_8).length;
    }

    private static int leadingSpaces(String ln) {
        int i = 0;
        while (i < ln.length() && ln.charAt(i) == ' ') i++;
        return i;
    }

    private static String stripLineComment(String line) {
        char q = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (q != 0) {
                if (c == '\\') { i++; continue; }
                if (c == q) q = 0;
            } else {
                if (c == '"' || c == '\'') q = c;
                else if (c == '#') return line.substring(0, i);
            }
        }
        return line;
    }

    private static boolean insideQuoteOf(String text, int pos, char target) {
        int ls = text.lastIndexOf('\n', Math.max(0, pos - 1)) + 1;
        char q = 0;
        for (int i = ls; i < pos; i++) {
            char c = text.charAt(i);
            if (q == 0) {
                if (c == '#') return false;
                if (c == '"' || c == '\'') q = c;
            } else {
                if (c == '\\') { i++; continue; }
                if (c == q) q = 0;
            }
        }
        return q == target;
    }
}
