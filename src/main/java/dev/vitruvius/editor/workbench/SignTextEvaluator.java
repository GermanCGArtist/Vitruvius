package dev.vitruvius.editor.workbench;

import java.util.IllegalFormatException;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Evaluates dynamic Minecraft sign text templates on {@code Op.BLOCK} nodes.
 * Supports {@code {expr}}, {@code {expr:.1f}} formatted placeholders, bare {@code ch("...")} / {@code chf("...")}
 * channel lookups (numeric, vector component, and string channels), and {@code {{}} / {@code }}}} brace escapes.
 */
public final class SignTextEvaluator {
    private SignTextEvaluator() {}

    /** Resolves a parameter path such as {@code ../Stories/value} or {@code Floor/block} to a value. */
    @FunctionalInterface
    public interface ChannelResolver {
        Object resolve(String path);
    }

    private static final Pattern BARE_CH = Pattern.compile("(?<![A-Za-z0-9_])chf?\\s*\\(\\s*[\"']");

    /** True when {@code text} contains placeholders, brace escapes, or bare {@code ch("...")} calls. */
    public static boolean isDynamic(String text) {
        if (text == null || text.isEmpty()) return false;
        if (text.indexOf('{') >= 0 || text.indexOf('}') >= 0) return true;
        return BARE_CH.matcher(text).find();
    }

    /**
     * Evaluates {@code template}, leaving plain literal strings untouched when {@link #isDynamic(String)} is false.
     * Throws {@link IllegalArgumentException} on malformed placeholders, bad expressions, or missing channels.
     */
    public static String evaluate(String template, ChannelResolver resolver) {
        if (!isDynamic(template)) return template;
        ChannelResolver safeResolver = resolver != null ? resolver : path -> {
            throw new IllegalArgumentException("Missing channel '" + path + "'");
        };
        StringBuilder out = new StringBuilder(template.length());
        int n = template.length();
        int i = 0;
        while (i < n) {
            char c = template.charAt(i);
            if (c == '{') {
                if (i + 1 < n && template.charAt(i + 1) == '{') {
                    out.append('{');
                    i += 2;
                    continue;
                }
                int close = findClosingBrace(template, i + 1);
                String inside = template.substring(i + 1, close);
                i = close + 1;
                int colon = findFormatColon(inside);
                String exprText = colon < 0 ? inside.strip() : inside.substring(0, colon).strip();
                String fmt = colon < 0 ? null : inside.substring(colon + 1).strip();
                if (exprText.isEmpty()) {
                    throw new IllegalArgumentException("Empty expression '{}' in sign text");
                }
                if (colon >= 0 && fmt.isEmpty()) {
                    throw new IllegalArgumentException("Empty format specifier in sign placeholder '{" + inside + "}'");
                }
                out.append(evalPlaceholder(exprText, fmt, safeResolver));
            } else if (c == '}') {
                if (i + 1 < n && template.charAt(i + 1) == '}') {
                    out.append('}');
                    i += 2;
                    continue;
                }
                throw new IllegalArgumentException("Unmatched '}' in sign text at position " + (i + 1));
            } else if ((i == 0 || !isIdentChar(template.charAt(i - 1))) && startsWithChCall(template, i)) {
                ParsedCall call = parseChCallAt(template, i);
                if (call != null) {
                    Object val = safeResolver.resolve(call.path());
                    out.append(formatObject(val, null, call.path()));
                    i = call.endIndex();
                    continue;
                }
                out.append(c);
                i++;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static String evalPlaceholder(String exprText, String fmt, ChannelResolver resolver) {
        String singlePath = parseExactChCall(exprText);
        if (singlePath != null) {
            Object val = resolver.resolve(singlePath);
            return formatObject(val, fmt, singlePath);
        }
        double val = Expression.parse(exprText).evaluate(p -> resolveNumber(p, resolver));
        return formatNumber(val, fmt);
    }

    private static double resolveNumber(String path, ChannelResolver resolver) {
        Object val = resolver.resolve(path);
        if (val == null) throw new IllegalArgumentException("Missing channel '" + path + "'");
        if (val instanceof Number num) {
            double d = num.doubleValue();
            if (!Double.isFinite(d)) throw new IllegalArgumentException("ch(\"" + path + "\") is not a finite number");
            return d;
        }
        if (val instanceof Boolean b) return b ? 1.0 : 0.0;
        if (val instanceof Vec3d) throw new IllegalArgumentException("ch(\"" + path + "\") is a vector: add .x, .y or .z");
        throw new IllegalArgumentException("ch(\"" + path + "\") is not a number: " + val);
    }

    private static String formatObject(Object val, String fmt, String path) {
        if (val == null) throw new IllegalArgumentException("Missing channel '" + path + "'");
        if (val instanceof Number num) return formatNumber(num.doubleValue(), fmt);
        if (val instanceof Boolean b) return fmt == null ? Boolean.toString(b) : formatNumber(b ? 1.0 : 0.0, fmt);
        if (val instanceof Vec3d vec) {
            if (fmt != null) {
                throw new IllegalArgumentException("Format specifier '" + fmt + "' requires a scalar; add .x, .y or .z to '" + path + "'");
            }
            return formatNumber(vec.x(), null) + ", " + formatNumber(vec.y(), null) + ", " + formatNumber(vec.z(), null);
        }
        String text = val.toString();
        if (fmt == null || fmt.equals("s") || fmt.equals("%s")) return text;
        throw new IllegalArgumentException("Format specifier '" + fmt + "' cannot format text '" + text + "'");
    }

    static String formatNumber(double val, String fmt) {
        if (!Double.isFinite(val)) throw new IllegalArgumentException("Sign value is not finite");
        double v = val == 0.0 ? 0.0 : val;
        if (fmt == null) {
            if (v == Math.rint(v) && Math.abs(v) < 1e15) return Long.toString((long) v);
            return Double.toString(v);
        }
        if (!fmt.startsWith("%") && fmt.endsWith("%")) {
            String pctSpec = "%" + fmt.substring(0, fmt.length() - 1) + "f%%";
            try {
                return String.format(Locale.ROOT, pctSpec, v * 100.0);
            } catch (IllegalFormatException e) {
                throw new IllegalArgumentException("Bad format '" + fmt + "' in sign text", e);
            }
        }
        String spec = fmt.startsWith("%") ? fmt : "%" + fmt;
        char conv = spec.charAt(spec.length() - 1);
        try {
            if (conv == 'd' || conv == 'x' || conv == 'X' || conv == 'o') {
                return String.format(Locale.ROOT, spec, Math.round(v));
            }
            return String.format(Locale.ROOT, spec, v);
        } catch (IllegalFormatException e) {
            throw new IllegalArgumentException("Bad format '" + fmt + "' in sign text", e);
        }
    }

    private static int findClosingBrace(String s, int from) {
        char quote = 0;
        boolean esc = false;
        for (int i = from; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (esc) esc = false;
                else if (c == '\\') esc = true;
                else if (c == quote) quote = 0;
                continue;
            }
            if (c == '"' || c == '\'') quote = c;
            else if (c == '}') return i;
        }
        if (quote != 0) throw new IllegalArgumentException("Unclosed quote in sign expression");
        throw new IllegalArgumentException("Unclosed '{' in sign text at position " + from);
    }

    private static int findFormatColon(String inside) {
        char quote = 0;
        boolean esc = false;
        int parenDepth = 0;
        for (int i = 0; i < inside.length(); i++) {
            char c = inside.charAt(i);
            if (quote != 0) {
                if (esc) esc = false;
                else if (c == '\\') esc = true;
                else if (c == quote) quote = 0;
                continue;
            }
            if (c == '"' || c == '\'') quote = c;
            else if (c == '(') parenDepth++;
            else if (c == ')' && parenDepth > 0) parenDepth--;
            else if (c == ':' && parenDepth == 0) return i;
        }
        return -1;
    }

    private static boolean isIdentChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static boolean startsWithChCall(String s, int idx) {
        int n = s.length();
        if (idx + 3 > n) return false;
        char c0 = Character.toLowerCase(s.charAt(idx));
        char c1 = Character.toLowerCase(s.charAt(idx + 1));
        if (c0 != 'c' || c1 != 'h') return false;
        int pos = idx + 2;
        if (pos < n && Character.toLowerCase(s.charAt(pos)) == 'f') pos++;
        while (pos < n && Character.isWhitespace(s.charAt(pos))) pos++;
        if (pos >= n || s.charAt(pos) != '(') return false;
        pos++;
        while (pos < n && Character.isWhitespace(s.charAt(pos))) pos++;
        return pos < n && (s.charAt(pos) == '"' || s.charAt(pos) == '\'');
    }

    private record ParsedCall(String path, int endIndex) {}

    private static ParsedCall parseChCallAt(String s, int idx) {
        int n = s.length();
        int pos = idx + 2;
        if (pos < n && Character.toLowerCase(s.charAt(pos)) == 'f') pos++;
        while (pos < n && Character.isWhitespace(s.charAt(pos))) pos++;
        if (pos >= n || s.charAt(pos) != '(') return null;
        pos++;
        while (pos < n && Character.isWhitespace(s.charAt(pos))) pos++;
        if (pos >= n || (s.charAt(pos) != '"' && s.charAt(pos) != '\'')) return null;
        char quote = s.charAt(pos++);
        StringBuilder path = new StringBuilder();
        while (pos < n && s.charAt(pos) != quote) {
            char ch = s.charAt(pos++);
            if (ch == '\\' && pos < n) ch = s.charAt(pos++);
            path.append(ch);
        }
        if (pos >= n) throw new IllegalArgumentException("Missing closing quote in ch() sign text");
        pos++;
        while (pos < n && Character.isWhitespace(s.charAt(pos))) pos++;
        if (pos >= n || s.charAt(pos) != ')') throw new IllegalArgumentException("Expected ')' after ch() path in sign text");
        return new ParsedCall(path.toString(), pos + 1);
    }

    private static String parseExactChCall(String trimmed) {
        if (!startsWithChCall(trimmed, 0)) return null;
        ParsedCall call = parseChCallAt(trimmed, 0);
        return call != null && call.endIndex() == trimmed.length() ? call.path() : null;
    }
}
