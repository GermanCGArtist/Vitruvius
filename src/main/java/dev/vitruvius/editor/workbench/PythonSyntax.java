package dev.vitruvius.editor.workbench;

import java.util.*;

/**
 * Pure-Java Python syntax highlighter and bracket matcher for the Assembly Workbench's Python node editor.
 */
public final class PythonSyntax {
    private PythonSyntax() {}

    public enum TokenKind {
        PLAIN,
        KEYWORD,
        BUILTIN,
        FUNCTION,
        METHOD,
        STRING,
        BLOCK_ID,
        FSTRING_EXPR,
        NUMBER,
        COMMENT,
        OPERATOR,
        DECORATOR
    }

    public enum LineState { NORMAL, TRIPLE_SINGLE, TRIPLE_DOUBLE }

    public record Span(int start, int end, TokenKind kind) {}

    public record LineTokens(List<Span> spans, LineState endState) {}

    public static final Set<String> KEYWORDS = Set.of(
            "and", "as", "assert", "async", "await", "break", "class", "continue", "def", "del",
            "elif", "else", "except", "False", "finally", "for", "from", "global", "if", "import",
            "in", "is", "lambda", "None", "nonlocal", "not", "or", "pass", "raise", "return",
            "True", "try", "while", "with", "yield"
    );

    public static final Set<String> BUILTINS = Set.of(
            // Python built-ins supported by PyScript
            "abs", "all", "any", "bin", "bool", "chr", "dict", "enumerate", "filter", "float",
            "hex", "int", "isinstance", "len", "list", "map", "max", "min", "ord", "pow",
            "print", "range", "repr", "reversed", "round", "set", "sorted", "str", "sum", "tuple", "type", "zip",
            // Vitruvius Python SOP globals & modules
            "geo", "geo1", "geo2", "a", "b", "c", "seed", "new_geo", "noise", "hash", "math", "random"
    );

    public static LineTokens tokenizeLine(String line, LineState startState) {
        if (line == null || line.isEmpty()) return new LineTokens(List.of(), startState);
        List<Span> out = new ArrayList<>();
        int n = line.length();
        int i = 0;

        if (startState != LineState.NORMAL) {
            String delim = startState == LineState.TRIPLE_DOUBLE ? "\"\"\"" : "'''";
            int close = findTripleEnd(line, 0, delim);
            if (close < 0) {
                emit(out, 0, n, TokenKind.STRING);
                return new LineTokens(out, startState);
            }
            emit(out, 0, close + 3, TokenKind.STRING);
            i = close + 3;
        }

        boolean expectDefName = false;
        boolean afterDot = false;
        boolean lineHead = true;

        while (i < n) {
            char c = line.charAt(i);
            if (c == ' ' || c == '\t') {
                int j = i + 1;
                while (j < n && (line.charAt(j) == ' ' || line.charAt(j) == '\t')) j++;
                emit(out, i, j, TokenKind.PLAIN);
                i = j;
                continue;
            }
            if (c == '#') {
                emit(out, i, n, TokenKind.COMMENT);
                break;
            }
            if (c == '@' && lineHead) {
                int j = i + 1;
                while (j < n && (Character.isLetterOrDigit(line.charAt(j)) || line.charAt(j) == '_' || line.charAt(j) == '.')) j++;
                emit(out, i, j, TokenKind.DECORATOR);
                i = j;
                lineHead = false;
                continue;
            }
            lineHead = false;

            // String literal (with optional f/r/fr/rf prefix)
            int strPrefixLen = stringPrefixLen(line, i);
            if (strPrefixLen >= 0) {
                int qAt = i + strPrefixLen;
                char q = line.charAt(qAt);
                String prefix = line.substring(i, qAt).toLowerCase(Locale.ROOT);
                boolean isFormat = prefix.contains("f");
                boolean isRaw = prefix.contains("r");
                if (qAt + 2 < n && line.charAt(qAt + 1) == q && line.charAt(qAt + 2) == q) {
                    String delim = q == '"' ? "\"\"\"" : "'''";
                    int close = findTripleEnd(line, qAt + 3, delim);
                    if (close < 0) {
                        emit(out, i, n, TokenKind.STRING);
                        return new LineTokens(out, q == '"' ? LineState.TRIPLE_DOUBLE : LineState.TRIPLE_SINGLE);
                    }
                    emit(out, i, close + 3, TokenKind.STRING);
                    i = close + 3;
                } else {
                    int end = findSingleLineStringEnd(line, qAt, q, isRaw);
                    emitStringSpans(out, line, i, qAt, end, isFormat);
                    i = end;
                }
                expectDefName = false;
                afterDot = false;
                continue;
            }

            // Number literal
            if (Character.isDigit(c) || (c == '.' && i + 1 < n && Character.isDigit(line.charAt(i + 1)))) {
                int j = scanNumber(line, i);
                emit(out, i, j, TokenKind.NUMBER);
                i = j;
                expectDefName = false;
                afterDot = false;
                continue;
            }

            // Identifier / Keyword / Builtin / Function / Method
            if (Character.isLetter(c) || c == '_') {
                int j = i + 1;
                while (j < n && (Character.isLetterOrDigit(line.charAt(j)) || line.charAt(j) == '_')) j++;
                String word = line.substring(i, j);
                int nextNonSpace = skipSpaces(line, j);
                boolean isCall = nextNonSpace < n && line.charAt(nextNonSpace) == '(';
                TokenKind kind;
                if (expectDefName) {
                    kind = TokenKind.FUNCTION;
                    expectDefName = false;
                } else if (KEYWORDS.contains(word)) {
                    kind = TokenKind.KEYWORD;
                    if (word.equals("def") || word.equals("class")) expectDefName = true;
                } else if (afterDot) {
                    kind = isCall ? TokenKind.METHOD : (word.equals("pi") || word.equals("e") || word.equals("tau") || word.equals("inf") ? TokenKind.BUILTIN : TokenKind.PLAIN);
                } else if (BUILTINS.contains(word)) {
                    kind = TokenKind.BUILTIN;
                } else if (isCall) {
                    kind = TokenKind.FUNCTION;
                } else {
                    kind = TokenKind.PLAIN;
                }
                emit(out, i, j, kind);
                i = j;
                afterDot = false;
                continue;
            }

            // Operators / punctuation
            if (c == '.') {
                emit(out, i, i + 1, TokenKind.OPERATOR);
                afterDot = true;
                expectDefName = false;
                i++;
                continue;
            }
            int opEnd = i + 1;
            if (isOpChar(c)) {
                while (opEnd < n && isOpChar(line.charAt(opEnd))) opEnd++;
                emit(out, i, opEnd, TokenKind.OPERATOR);
            } else {
                emit(out, i, opEnd, TokenKind.PLAIN);
            }
            i = opEnd;
            expectDefName = false;
            afterDot = false;
        }
        return new LineTokens(out, LineState.NORMAL);
    }

    /** Returns the index of the matching bracket for the bracket at {@code cursorPos} or {@code cursorPos - 1}, or -1. */
    public static int findMatchingBracket(String text, int cursorPos) {
        if (text == null || text.isEmpty()) return -1;
        int at = -1;
        if (cursorPos >= 0 && cursorPos < text.length() && isBracket(text.charAt(cursorPos))) at = cursorPos;
        else if (cursorPos - 1 >= 0 && cursorPos - 1 < text.length() && isBracket(text.charAt(cursorPos - 1))) at = cursorPos - 1;
        if (at < 0) return -1;

        boolean[] codeMask = buildCodeMask(text);
        if (!codeMask[at]) return -1;

        char ch = text.charAt(at);
        char match = switch (ch) {
            case '(' -> ')';
            case '[' -> ']';
            case '{' -> '}';
            case ')' -> '(';
            case ']' -> '[';
            case '}' -> '{';
            default -> 0;
        };
        if (match == 0) return -1;
        boolean forward = ch == '(' || ch == '[' || ch == '{';
        int depth = 0;
        if (forward) {
            for (int i = at; i < text.length(); i++) {
                if (!codeMask[i]) continue;
                char c = text.charAt(i);
                if (c == ch) depth++;
                else if (c == match && --depth == 0) return i;
            }
        } else {
            for (int i = at; i >= 0; i--) {
                if (!codeMask[i]) continue;
                char c = text.charAt(i);
                if (c == ch) depth++;
                else if (c == match && --depth == 0) return i;
            }
        }
        return -1;
    }

    private static boolean[] buildCodeMask(String text) {
        int n = text.length();
        boolean[] mask = new boolean[n];
        Arrays.fill(mask, true);
        int i = 0;
        while (i < n) {
            char c = text.charAt(i);
            if (c == '#') {
                while (i < n && text.charAt(i) != '\n') mask[i++] = false;
                continue;
            }
            if (c == '"' || c == '\'') {
                if (i + 2 < n && text.charAt(i + 1) == c && text.charAt(i + 2) == c) {
                    mask[i++] = false; mask[i++] = false; mask[i++] = false;
                    while (i < n) {
                        if (text.charAt(i) == '\\' && i + 1 < n) {
                            mask[i++] = false; mask[i++] = false;
                            continue;
                        }
                        if (i + 2 < n && text.charAt(i) == c && text.charAt(i + 1) == c && text.charAt(i + 2) == c) {
                            mask[i++] = false; mask[i++] = false; mask[i++] = false;
                            break;
                        }
                        mask[i++] = false;
                    }
                } else {
                    char q = c;
                    mask[i++] = false;
                    while (i < n) {
                        char sc = text.charAt(i);
                        if (sc == '\n') break;
                        mask[i++] = false;
                        if (sc == '\\' && i < n && text.charAt(i) != '\n') { mask[i++] = false; continue; }
                        if (sc == q) break;
                    }
                }
                continue;
            }
            i++;
        }
        return mask;
    }

    private static boolean isBracket(char c) {
        return c == '(' || c == ')' || c == '[' || c == ']' || c == '{' || c == '}';
    }

    private static void emit(List<Span> out, int start, int end, TokenKind kind) {
        if (start >= end) return;
        if (!out.isEmpty() && out.getLast().kind() == kind && out.getLast().end() == start) {
            Span prev = out.removeLast();
            out.add(new Span(prev.start(), end, kind));
        } else {
            out.add(new Span(start, end, kind));
        }
    }

    private static int stringPrefixLen(String line, int i) {
        char c = line.charAt(i);
        if (c == '"' || c == '\'') return 0;
        if (i + 1 < line.length() && isStrPrefixChar(c) && (line.charAt(i + 1) == '"' || line.charAt(i + 1) == '\'')) return 1;
        if (i + 2 < line.length() && isStrPrefixChar(c) && isStrPrefixChar(line.charAt(i + 1))
                && (line.charAt(i + 2) == '"' || line.charAt(i + 2) == '\'')) return 2;
        return -1;
    }

    private static boolean isStrPrefixChar(char c) {
        return c == 'f' || c == 'F' || c == 'r' || c == 'R' || c == 'u' || c == 'U' || c == 'b' || c == 'B';
    }

    private static int findTripleEnd(String line, int from, String delim) {
        int i = from;
        while (i <= line.length() - 3) {
            if (line.charAt(i) == '\\') { i += 2; continue; }
            if (line.startsWith(delim, i)) return i;
            i++;
        }
        return -1;
    }

    private static int findSingleLineStringEnd(String line, int quoteStart, char q, boolean raw) {
        int i = quoteStart + 1;
        while (i < line.length()) {
            char c = line.charAt(i);
            if (c == '\\' && !raw && i + 1 < line.length()) { i += 2; continue; }
            if (c == q) return i + 1;
            i++;
        }
        return line.length();
    }

    private static void emitStringSpans(List<Span> out, String line, int start, int quoteAt, int end, boolean isFormat) {
        int innerStart = quoteAt + 1;
        int innerEnd = end > innerStart && line.charAt(end - 1) == line.charAt(quoteAt) ? end - 1 : end;
        if (!isFormat && innerEnd > innerStart) {
            String inner = line.substring(innerStart, innerEnd);
            if (looksLikeBlockId(inner)) {
                emit(out, start, end, TokenKind.BLOCK_ID);
                return;
            }
        }
        if (!isFormat) {
            emit(out, start, end, TokenKind.STRING);
            return;
        }
        int segStart = start;
        int i = innerStart;
        while (i < innerEnd) {
            char c = line.charAt(i);
            if (c == '{') {
                if (i + 1 < innerEnd && line.charAt(i + 1) == '{') { i += 2; continue; }
                int depth = 1;
                int j = i + 1;
                while (j < innerEnd && depth > 0) {
                    char jc = line.charAt(j);
                    if (jc == '{') depth++;
                    else if (jc == '}') depth--;
                    j++;
                }
                if (i > segStart) emit(out, segStart, i, TokenKind.STRING);
                emit(out, i, j, TokenKind.FSTRING_EXPR);
                segStart = j;
                i = j;
                continue;
            }
            if (c == '}' && i + 1 < innerEnd && line.charAt(i + 1) == '}') { i += 2; continue; }
            i++;
        }
        if (end > segStart) emit(out, segStart, end, TokenKind.STRING);
    }

    static boolean looksLikeBlockId(String s) {
        if (!s.startsWith("minecraft:")) return false;
        String rest = s.substring("minecraft:".length());
        if (rest.isEmpty()) return false;
        int bracket = rest.indexOf('[');
        String id = bracket < 0 ? rest : rest.substring(0, bracket);
        if (id.isEmpty()) return false;
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '/')) return false;
        }
        return bracket < 0 || rest.endsWith("]");
    }

    private static int scanNumber(String line, int start) {
        int n = line.length();
        int i = start;
        if (line.charAt(i) == '0' && i + 1 < n) {
            char radix = Character.toLowerCase(line.charAt(i + 1));
            if (radix == 'x' || radix == 'b' || radix == 'o') {
                i += 2;
                while (i < n && (Character.isLetterOrDigit(line.charAt(i)) || line.charAt(i) == '_')) i++;
                return i;
            }
        }
        while (i < n && (Character.isDigit(line.charAt(i)) || line.charAt(i) == '_')) i++;
        if (i < n && line.charAt(i) == '.') {
            i++;
            while (i < n && (Character.isDigit(line.charAt(i)) || line.charAt(i) == '_')) i++;
        }
        if (i < n && (line.charAt(i) == 'e' || line.charAt(i) == 'E')) {
            int k = i + 1;
            if (k < n && (line.charAt(k) == '+' || line.charAt(k) == '-')) k++;
            if (k < n && Character.isDigit(line.charAt(k))) {
                i = k;
                while (i < n && (Character.isDigit(line.charAt(i)) || line.charAt(i) == '_')) i++;
            }
        }
        return i;
    }

    private static int skipSpaces(String line, int i) {
        while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) i++;
        return i;
    }

    private static boolean isOpChar(char c) {
        return "+-*/%=<>!&|^~()[]{},:;".indexOf(c) >= 0;
    }
}
