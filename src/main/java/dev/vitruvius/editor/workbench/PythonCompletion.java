package dev.vitruvius.editor.workbench;

import java.util.*;

/**
 * Context-aware autocomplete, inline signature calltips, and Houdini-SOP-style snippets
 * for Vitruvius's Python node editor. Pure Java (no Minecraft or ImGui imports).
 */
public final class PythonCompletion {
    private PythonCompletion() {}

    public enum Kind { METHOD, FUNCTION, GLOBAL, MODULE, KEYWORD, LOCAL, BLOCK }

    public record Item(String label, String insertText, String signature, String doc, Kind kind) {}

    public record Context(int replaceStart, int replaceEnd, String prefix, List<Item> items, boolean autoTrigger) {}

    public record Calltip(String name, String signature, String doc, int activeArg) {}

    public record Snippet(String name, String description, String code) {}

    public static final List<Item> GEO_WRITABLE = List.of(
            method("set", "set(x, y, z, block)", "Place a block at integer coordinates (x, y, z)."),
            method("get", "get(x, y, z) -> str | None", "Return the block state string at (x, y, z), or None if empty."),
            method("has", "has(x, y, z) -> bool", "Return True if a block exists at (x, y, z)."),
            method("remove", "remove(x, y, z)", "Remove any block at (x, y, z)."),
            method("fill", "fill(x1, y1, z1, x2, y2, z2, block)", "Fill the inclusive box between two corners with block (or None to clear)."),
            method("clear", "clear()", "Remove all blocks, groups, and winners from this geometry."),
            method("count", "count() -> int", "Return the number of blocks in this geometry."),
            method("blocks", "blocks() -> list[(x, y, z, block)]", "Return a list of (x, y, z, block) tuples."),
            method("positions", "positions() -> list[(x, y, z)]", "Return a list of (x, y, z) block coordinates."),
            method("bounds", "bounds() -> (minx, miny, minz, maxx, maxy, maxz) | None", "Inclusive min/max bounding box, or None when empty."),
            method("copy", "copy() -> Geometry", "Return a writable deep copy of this geometry."),
            method("merge", "merge(other_geo, dx=0, dy=0, dz=0)", "Merge another geometry into this one with an optional offset."),
            method("group", "group(name) -> list[(x, y, z)]", "Return coordinates of blocks in the named group."),
            method("groups", "groups() -> list[str]", "Return the list of group names on this geometry."),
            method("add_to_group", "add_to_group(name, x, y, z)", "Add coordinate (x, y, z) to a named group.")
    );

    public static final List<Item> GEO_READONLY = List.of(
            method("get", "get(x, y, z) -> str | None", "Return the block state string at (x, y, z), or None if empty."),
            method("has", "has(x, y, z) -> bool", "Return True if a block exists at (x, y, z)."),
            method("count", "count() -> int", "Return the number of blocks in this geometry."),
            method("blocks", "blocks() -> list[(x, y, z, block)]", "Return a list of (x, y, z, block) tuples."),
            method("positions", "positions() -> list[(x, y, z)]", "Return a list of (x, y, z) block coordinates."),
            method("bounds", "bounds() -> (minx, miny, minz, maxx, maxy, maxz) | None", "Inclusive min/max bounding box, or None when empty."),
            method("copy", "copy() -> Geometry", "Return a writable deep copy of this geometry."),
            method("group", "group(name) -> list[(x, y, z)]", "Return coordinates of blocks in the named group."),
            method("groups", "groups() -> list[str]", "Return the list of group names on this geometry.")
    );

    public static final List<Item> MATH_MEMBERS = List.of(
            global("pi", "float", "Circle constant pi (~3.14159)."),
            global("e", "float", "Euler's number (~2.71828)."),
            global("tau", "float", "2 * pi (~6.28318)."),
            global("inf", "float", "Positive infinity."),
            method("sin", "sin(x) -> float", "Sine of x (radians)."),
            method("cos", "cos(x) -> float", "Cosine of x (radians)."),
            method("tan", "tan(x) -> float", "Tangent of x (radians)."),
            method("asin", "asin(x) -> float", "Arc sine of x (radians)."),
            method("acos", "acos(x) -> float", "Arc cosine of x (radians)."),
            method("atan", "atan(x) -> float", "Arc tangent of x (radians)."),
            method("atan2", "atan2(y, x) -> float", "Two-argument arc tangent (radians)."),
            method("sqrt", "sqrt(x) -> float", "Square root of x."),
            method("hypot", "hypot(*coords) -> float", "Euclidean distance / norm."),
            method("dist", "dist(p, q) -> float", "Euclidean distance between two sequences."),
            method("pow", "pow(x, y) -> float", "x raised to power y."),
            method("exp", "exp(x) -> float", "e raised to power x."),
            method("log", "log(x, base=e) -> float", "Logarithm of x."),
            method("log2", "log2(x) -> float", "Base-2 logarithm of x."),
            method("log10", "log10(x) -> float", "Base-10 logarithm of x."),
            method("floor", "floor(x) -> int", "Largest integer <= x."),
            method("ceil", "ceil(x) -> int", "Smallest integer >= x."),
            method("trunc", "trunc(x) -> int", "Truncate x toward zero."),
            method("fabs", "fabs(x) -> float", "Absolute value as float."),
            method("degrees", "degrees(rad) -> float", "Convert radians to degrees."),
            method("radians", "radians(deg) -> float", "Convert degrees to radians."),
            method("lerp", "lerp(a, b, t) -> float", "Linear interpolation a + (b - a) * t."),
            method("clamp", "clamp(x, lo, hi) -> float", "Clamp x to [lo, hi]."),
            method("isclose", "isclose(a, b) -> bool", "Return True if a and b are close.")
    );

    public static final List<Item> RANDOM_MEMBERS = List.of(
            method("random", "random() -> float", "Random float in [0.0, 1.0)."),
            method("uniform", "uniform(a, b) -> float", "Random float in [a, b]."),
            method("randint", "randint(a, b) -> int", "Random integer N such that a <= N <= b."),
            method("randrange", "randrange(start, stop=..., step=1) -> int", "Randomly selected element from range(start, stop, step)."),
            method("choice", "choice(seq)", "Choose a random element from a non-empty sequence."),
            method("shuffle", "shuffle(list)", "Shuffle list in place."),
            method("gauss", "gauss(mu, sigma) -> float", "Gaussian distribution sample."),
            method("seed", "seed(n=0)", "Reseed the random number generator.")
    );

    public static final List<Item> GLOBALS_AND_BUILTINS = List.of(
            global("geo", "Geometry", "Output geometry (starts as a writable copy of Input 1)."),
            global("geo1", "Geometry (read-only)", "Input 1 geometry (read-only)."),
            global("geo2", "Geometry (read-only)", "Input 2 geometry (read-only)."),
            global("a", "number", "Number socket A."),
            global("b", "number", "Number socket B."),
            global("c", "number", "Number socket C."),
            global("seed", "int", "Node seed integer."),
            global("task_index", "int", "Zero-based task number, or 0 in a normal script."),
            global("task_count", "int", "Number of tasks in the # @parallel directive, otherwise 1."),
            global("task_seed", "int", "Seed of this task's independent random stream."),
            func("new_geo", "new_geo() -> Geometry", "Create a new empty writable Geometry object."),
            func("noise", "noise(x, y, z, scale=16, seed=0, octaves=1) -> float", "3D Perlin noise in [0..1]."),
            func("hash", "hash(x, y, z=0, w=0) -> float", "Deterministic spatial hash in [0..1]."),
            module("math", "module", "Built-in math module (sin, cos, sqrt, floor, pi, ...)."),
            module("random", "module", "Built-in seeded random module (random, randint, choice, ...)."),
            func("range", "range(stop) | range(start, stop, step=1)", "Generate a sequence of integers."),
            func("len", "len(obj) -> int", "Return the length of a sequence, dict, or geometry."),
            func("int", "int(x) -> int", "Convert number or string to integer."),
            func("float", "float(x) -> float", "Convert number or string to float."),
            func("str", "str(x) -> str", "Convert value to string."),
            func("bool", "bool(x) -> bool", "Convert value to True or False."),
            func("list", "list(iterable=()) -> list", "Build a list."),
            func("tuple", "tuple(iterable=()) -> tuple", "Build an immutable tuple."),
            func("dict", "dict(...) -> dict", "Build a dictionary."),
            func("set", "set(iterable=()) -> set", "Build a set."),
            func("min", "min(arg1, arg2, ...) -> value", "Smallest item or smallest argument."),
            func("max", "max(arg1, arg2, ...) -> value", "Largest item or largest argument."),
            func("abs", "abs(x) -> number", "Absolute value."),
            func("sum", "sum(iterable, start=0) -> number", "Sum of items."),
            func("round", "round(number, ndigits=0)", "Round a number."),
            func("sorted", "sorted(iterable, key=None, reverse=False) -> list", "Return a new sorted list."),
            func("reversed", "reversed(seq) -> list", "Return a reversed sequence."),
            func("enumerate", "enumerate(iterable, start=0) -> list[(i, x)]", "Yield (index, value) pairs."),
            func("zip", "zip(*iterables) -> list[tuple]", "Aggregate elements from each iterable."),
            func("any", "any(iterable) -> bool", "True if any element is truthy."),
            func("all", "all(iterable) -> bool", "True if all elements are truthy."),
            func("print", "print(*values, sep=' ')", "Print output below the Python node editor."),
            func("isinstance", "isinstance(obj, type) -> bool", "Check value type."),
            func("type", "type(obj) -> str", "Return the type name of obj.")
    );

    public static final List<Snippet> SNIPPETS = List.of(
            new Snippet("Terrain Wave", "Sin/cos undulating platform using math", PythonNode.DEFAULT_CODE),
            new Snippet("Hollow Box / Room", "Shell using geo.fill() with inner air cut", """
                    # Build a hollow room of size (a, b, c) with defaults
                    w = int(a) if a > 0 else 11
                    h = int(b) if b > 0 else 6
                    d = int(c) if c > 0 else 11
                    geo.clear()
                    geo.fill(0, 0, 0, w - 1, h - 1, d - 1, "minecraft:stone_bricks")
                    geo.fill(1, 1, 1, w - 2, h - 2, d - 2, None)
                    """),
            new Snippet("Spiral Staircase", "Rotating stair steps around a central pillar", """
                    import math
                    geo.clear()
                    steps = int(a) if a > 0 else 16
                    radius = max(2, int(b) if b > 0 else 4)
                    geo.fill(0, 0, 0, 0, steps, 0, "minecraft:stone_bricks")
                    for i in range(steps):
                        ang = i * 0.45
                        x = round(math.cos(ang) * radius)
                        z = round(math.sin(ang) * radius)
                        geo.set(x, i, z, "minecraft:oak_planks")
                    """),
            new Snippet("Noise Hills", "3D Perlin noise heightmap terrain", """
                    size_x = int(a) if a > 0 else 24
                    size_z = int(b) if b > 0 else 24
                    scale = c if c > 0 else 14.0
                    geo.clear()
                    for x in range(size_x):
                        for z in range(size_z):
                            h = int(2 + 10 * noise(x, 0, z, scale=scale, seed=seed, octaves=3))
                            for y in range(h):
                                block = "minecraft:grass_block" if y == h - 1 else ("minecraft:dirt" if y >= h - 3 else "minecraft:stone")
                                geo.set(x, y, z, block)
                    """),
            new Snippet("Weather Input Blocks", "Replace a random share of Input 1 blocks", """
                    import random
                    chance = a if 0 < a <= 1 else 0.25
                    for x, y, z, block in geo1.blocks():
                        if block == "minecraft:stone_bricks" and random.random() < chance:
                            geo.set(x, y, z, "minecraft:mossy_stone_bricks")
                    """),
            new Snippet("Top Surface Detail", "Scatter blocks on exposed upward faces of geo1", """
                    import random
                    chance = a if 0 < a <= 1 else 0.15
                    for x, y, z, block in geo1.blocks():
                        if not geo1.has(x, y + 1, z) and random.random() < chance:
                            geo.set(x, y + 1, z, "minecraft:lantern")
                    """),
            new Snippet("Combine Inputs (A - B)", "Subtract geo2 from geo1 (boolean difference)", """
                    geo.clear()
                    for x, y, z, block in geo1.blocks():
                        if not geo2.has(x, y, z):
                            geo.set(x, y, z, block)
                    """),
            new Snippet("Bounds & Print Inspect", "Print bounds and block breakdown of Input 1", """
                    b = geo1.bounds()
                    print("count:", geo1.count(), "bounds:", b)
                    counts = {}
                    for _, _, _, blk in geo1.blocks():
                        counts[blk] = counts.get(blk, 0) + 1
                    for blk, n in sorted(counts.items()):
                        print(f"  {blk}: {n}")
                    """)
    );

    public static Context complete(String text, int cursorPos, boolean explicit, List<String> blockIds) {
        if (text == null) text = "";
        int pos = Math.clamp(cursorPos, 0, text.length());

        // 1. Inside a string literal -> Minecraft block ID completion
        StringQuote quote = activeStringQuote(text, pos);
        if (quote != null) {
            String raw = quote.content();
            boolean looksLikeBlock = raw.startsWith("minecraft:")
                    || raw.contains(":")
                    || (explicit && !raw.isEmpty())
                    || followsBlockArg(text, quote.quoteStart());
            if (!looksLikeBlock || blockIds == null || blockIds.isEmpty()) {
                return new Context(pos, pos, "", List.of(), false);
            }
            List<Item> matches = matchBlocks(raw, blockIds);
            return new Context(quote.contentStart(), pos, raw, matches, !matches.isEmpty());
        }

        // 2. Check for identifier prefix ending at pos
        int wordStart = pos;
        while (wordStart > 0 && isIdentChar(text.charAt(wordStart - 1))) wordStart--;
        String prefix = text.substring(wordStart, pos);

        // 3. Attribute completion after '.'
        if (wordStart > 0 && text.charAt(wordStart - 1) == '.') {
            int objEnd = wordStart - 1;
            int objStart = objEnd;
            while (objStart > 0 && isIdentChar(text.charAt(objStart - 1))) objStart--;
            String objName = text.substring(objStart, objEnd);
            List<Item> candidates = memberCandidates(objName, text);
            List<Item> filtered = filterAndRank(candidates, prefix);
            return new Context(wordStart, pos, prefix, filtered, !filtered.isEmpty());
        }

        // 4. General identifier / keyword / local symbol completion
        if (!explicit && prefix.isEmpty()) return new Context(pos, pos, "", List.of(), false);
        List<Item> pool = new ArrayList<>(GLOBALS_AND_BUILTINS);
        pool.addAll(extractLocalSymbols(text, pos));
        for (String kw : PythonSyntax.KEYWORDS) {
            pool.add(new Item(kw, kw, "keyword", "", Kind.KEYWORD));
        }
        // Deduplicate by label (first wins: globals/locals override keywords if any)
        Map<String, Item> unique = new LinkedHashMap<>();
        for (Item item : pool) unique.putIfAbsent(item.label(), item);
        List<Item> filtered = filterAndRank(new ArrayList<>(unique.values()), prefix);
        return new Context(wordStart, pos, prefix, filtered, !filtered.isEmpty());
    }

    /** Computes an inline signature calltip for the innermost open '(' enclosing {@code cursorPos}, or null. */
    public static Calltip calltip(String text, int cursorPos) {
        if (text == null || cursorPos <= 0) return null;
        int pos = Math.clamp(cursorPos, 0, text.length());
        int lineStart = text.lastIndexOf('\n', pos - 1) + 1;
        // Scan within a reasonable window backward
        int scanFrom = Math.max(0, lineStart - 512);
        int depth = 0;
        int commas = 0;
        boolean inSingle = false, inDouble = false;
        // Walk forward from scanFrom to pos to know quote state accurately, tracking paren stack
        record Paren(int index, int commas) {}
        Deque<Paren> stack = new ArrayDeque<>();
        int openCommas = 0;
        for (int i = scanFrom; i < pos; i++) {
            char c = text.charAt(i);
            if (inSingle) {
                if (c == '\\') { i++; continue; }
                if (c == '\'') inSingle = false;
                if (c == '\n') inSingle = false;
                continue;
            }
            if (inDouble) {
                if (c == '\\') { i++; continue; }
                if (c == '"') inDouble = false;
                if (c == '\n') inDouble = false;
                continue;
            }
            if (c == '#') {
                int nl = text.indexOf('\n', i);
                if (nl < 0 || nl >= pos) break;
                i = nl;
                continue;
            }
            if (c == '\'') { inSingle = true; continue; }
            if (c == '"') { inDouble = true; continue; }
            if (c == '(') {
                stack.push(new Paren(i, 0));
            } else if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth = Math.max(0, depth - 1);
            } else if (c == ')') {
                if (!stack.isEmpty()) stack.pop();
            } else if (c == ',' && depth == 0 && !stack.isEmpty()) {
                Paren top = stack.pop();
                stack.push(new Paren(top.index(), top.commas() + 1));
            }
        }
        if (stack.isEmpty()) return null;
        Paren active = stack.peek();
        int openPos = active.index();
        commas = active.commas();

        // Extract callee name before openPos
        int end = openPos;
        while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) end--;
        int nameStart = end;
        while (nameStart > 0 && isIdentChar(text.charAt(nameStart - 1))) nameStart--;
        if (nameStart == end) return null;
        String fnName = text.substring(nameStart, end);

        String objName = null;
        if (nameStart > 0 && text.charAt(nameStart - 1) == '.') {
            int oEnd = nameStart - 1;
            int oStart = oEnd;
            while (oStart > 0 && isIdentChar(text.charAt(oStart - 1))) oStart--;
            if (oStart < oEnd) objName = text.substring(oStart, oEnd);
        }

        Item match = findSignature(objName, fnName, text);
        if (match == null || match.signature() == null || match.signature().isEmpty()) return null;
        return new Calltip(match.label(), match.signature(), match.doc(), commas);
    }

    private static Item findSignature(String objName, String fnName, String text) {
        if (objName != null) {
            for (Item it : memberCandidates(objName, text)) {
                if (it.label().equals(fnName)) return it;
            }
            return null;
        }
        for (Item it : GLOBALS_AND_BUILTINS) {
            if (it.label().equals(fnName) && it.kind() == Kind.FUNCTION) return it;
        }
        for (Item it : extractLocalSymbols(text, text.length())) {
            if (it.label().equals(fnName) && it.kind() == Kind.FUNCTION) return it;
        }
        return null;
    }

    private static List<Item> memberCandidates(String objName, String text) {
        return switch (objName) {
            case "geo" -> GEO_WRITABLE;
            case "geo1", "geo2" -> GEO_READONLY;
            case "math" -> MATH_MEMBERS;
            case "random" -> RANDOM_MEMBERS;
            default -> isNewGeoVar(text, objName) ? GEO_WRITABLE : List.of();
        };
    }

    private static boolean isNewGeoVar(String text, String varName) {
        return text.contains(varName + " = new_geo") || text.contains(varName + "=new_geo")
                || text.contains(varName + " = geo") || text.contains(varName + "=geo");
    }

    static List<Item> extractLocalSymbols(String text, int upTo) {
        Map<String, Item> found = new LinkedHashMap<>();
        String[] lines = text.split("\r?\n", -1);
        for (String line : lines) {
            String trimmed = line.strip();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            if (trimmed.startsWith("def ")) {
                int paren = trimmed.indexOf('(');
                int endParen = paren >= 0 ? trimmed.indexOf(')', paren) : -1;
                if (paren > 4) {
                    String name = trimmed.substring(4, paren).strip();
                    if (isValidIdent(name)) {
                        String sig = endParen > paren ? trimmed.substring(4, endParen + 1) : name + "()";
                        found.put(name, new Item(name, name, sig, "Local function", Kind.FUNCTION));
                        if (endParen > paren + 1) {
                            for (String p : trimmed.substring(paren + 1, endParen).split(",")) {
                                String pn = p.split("=", 2)[0].strip();
                                if (isValidIdent(pn)) found.putIfAbsent(pn, local(pn));
                            }
                        }
                    }
                }
                continue;
            }
            if (trimmed.startsWith("for ")) {
                int inIdx = trimmed.indexOf(" in ");
                if (inIdx > 4) {
                    String targets = trimmed.substring(4, inIdx);
                    for (String t : targets.split(",")) {
                        String id = t.replace("(", "").replace(")", "").replace("[", "").replace("]", "").strip();
                        if (isValidIdent(id) && !id.equals("_")) found.putIfAbsent(id, local(id));
                    }
                }
                continue;
            }
            int eq = findSingleEquals(trimmed);
            if (eq > 0) {
                String lhs = trimmed.substring(0, eq).strip();
                for (String t : lhs.split(",")) {
                    String id = t.strip();
                    if (isValidIdent(id) && !id.equals("_")) found.putIfAbsent(id, local(id));
                }
            }
        }
        return new ArrayList<>(found.values());
    }

    private static int findSingleEquals(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\'') return -1;
            if (c == '=') {
                char prev = i > 0 ? s.charAt(i - 1) : 0;
                char next = i + 1 < s.length() ? s.charAt(i + 1) : 0;
                if (prev == '!' || prev == '<' || prev == '>' || prev == '=' || prev == '+' || prev == '-' || prev == '*' || prev == '/'
                        || next == '=') continue;
                return i;
            }
        }
        return -1;
    }

    private static List<Item> filterAndRank(List<Item> candidates, String prefix) {
        String low = prefix.toLowerCase(Locale.ROOT);
        List<Item> exactPrefix = new ArrayList<>();
        List<Item> ciPrefix = new ArrayList<>();
        List<Item> contains = new ArrayList<>();
        for (Item item : candidates) {
            String lbl = item.label();
            if (prefix.isEmpty() || lbl.startsWith(prefix)) exactPrefix.add(item);
            else if (lbl.toLowerCase(Locale.ROOT).startsWith(low)) ciPrefix.add(item);
            else if (lbl.toLowerCase(Locale.ROOT).contains(low)) contains.add(item);
        }
        List<Item> out = new ArrayList<>(exactPrefix.size() + ciPrefix.size() + contains.size());
        out.addAll(exactPrefix);
        out.addAll(ciPrefix);
        out.addAll(contains);
        return out;
    }

    private static List<Item> matchBlocks(String query, List<String> blockIds) {
        String q = query.toLowerCase(Locale.ROOT);
        String shortQ = q.startsWith("minecraft:") ? q.substring("minecraft:".length()) : q;
        List<Item> prefix = new ArrayList<>();
        List<Item> sub = new ArrayList<>();
        for (String id : blockIds) {
            String low = id.toLowerCase(Locale.ROOT);
            String path = low.startsWith("minecraft:") ? low.substring("minecraft:".length()) : low;
            if (q.isEmpty() || low.startsWith(q) || path.startsWith(shortQ)) {
                prefix.add(new Item(id, id, "block", "Minecraft block ID", Kind.BLOCK));
            } else if (path.contains(shortQ)) {
                sub.add(new Item(id, id, "block", "Minecraft block ID", Kind.BLOCK));
            }
        }
        List<Item> out = new ArrayList<>(40);
        for (Item it : prefix) { if (out.size() >= 40) break; out.add(it); }
        for (Item it : sub) { if (out.size() >= 40) break; out.add(it); }
        return out;
    }

    private record StringQuote(int quoteStart, int contentStart, String content) {}

    private static StringQuote activeStringQuote(String text, int pos) {
        int lineStart = text.lastIndexOf('\n', Math.max(0, pos - 1)) + 1;
        char quote = 0;
        int quoteAt = -1;
        for (int i = lineStart; i < pos; i++) {
            char c = text.charAt(i);
            if (quote == 0) {
                if (c == '#') return null;
                if (c == '"' || c == '\'') { quote = c; quoteAt = i; }
            } else {
                if (c == '\\') { i++; continue; }
                if (c == quote) { quote = 0; quoteAt = -1; }
            }
        }
        if (quote == 0) return null;
        return new StringQuote(quoteAt, quoteAt + 1, text.substring(quoteAt + 1, pos));
    }

    private static boolean followsBlockArg(String text, int quoteStart) {
        int lineStart = text.lastIndexOf('\n', Math.max(0, quoteStart - 1)) + 1;
        String before = text.substring(lineStart, quoteStart);
        return before.contains(".set(") || before.contains(".fill(") || before.contains("block");
    }

    private static boolean isIdentChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static boolean isValidIdent(String s) {
        if (s == null || s.isEmpty()) return false;
        if (!Character.isLetter(s.charAt(0)) && s.charAt(0) != '_') return false;
        for (int i = 1; i < s.length(); i++) if (!isIdentChar(s.charAt(i))) return false;
        return true;
    }

    private static Item method(String name, String sig, String doc) { return new Item(name, name, sig, doc, Kind.METHOD); }
    private static Item func(String name, String sig, String doc) { return new Item(name, name, sig, doc, Kind.FUNCTION); }
    private static Item global(String name, String sig, String doc) { return new Item(name, name, sig, doc, Kind.GLOBAL); }
    private static Item module(String name, String sig, String doc) { return new Item(name, name, sig, doc, Kind.MODULE); }
    private static Item local(String name) { return new Item(name, name, "variable", "Local script variable", Kind.LOCAL); }
}
