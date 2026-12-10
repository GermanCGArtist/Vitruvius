package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import java.util.*;

/**
 * The block filter and face directions of a Mask node. A pattern lists blocks separated by commas or spaces:
 * {@code dirt}, {@code minecraft:grass_block}, {@code *_log} ({@code *} matches any run of characters), and
 * a block with state properties such as {@code oak_log[axis=y]} or {@code *_stairs[facing=north,half=top]}
 * (the properties named must match; the rest are free). A blank pattern matches every block.
 */
public final class BlockMask {
    /** Face directions in bit order, as stored in {@code Node.faces}. */
    public enum Face {
        UP("Up (+Y)", new Vec3i(0,1,0)), DOWN("Down (-Y)", new Vec3i(0,-1,0)),
        NORTH("North (-Z)", new Vec3i(0,0,-1)), SOUTH("South (+Z)", new Vec3i(0,0,1)),
        EAST("East (+X)", new Vec3i(1,0,0)), WEST("West (-X)", new Vec3i(-1,0,0));
        public final String label;
        public final Vec3i normal;
        Face(String label, Vec3i normal) { this.label = label; this.normal = normal; }
        public int bit() { return 1 << ordinal(); }
        public boolean in(int faces) { return (faces & bit()) != 0; }
    }
    public static final int ALL_FACES = (1 << Face.values().length) - 1;

    private record Rule(String id, Map<String,String> properties) {}
    private final List<Rule> rules;

    private BlockMask(List<Rule> rules) { this.rules = rules; }

    public static BlockMask parse(String pattern) {
        List<Rule> rules = new ArrayList<>();
        if (pattern != null) for (String token : split(pattern)) {
            int open = token.indexOf('[');
            String id = (open < 0 ? token : token.substring(0, open)).trim().toLowerCase(Locale.ROOT);
            if (id.isEmpty()) id = "*";
            if (!id.contains(":") && !id.startsWith("*")) id = "minecraft:" + id;
            Map<String,String> properties = open < 0 ? Map.of() : properties(token.substring(open));
            rules.add(new Rule(id, properties));
        }
        return new BlockMask(rules);
    }

    /** Splits on commas and spaces outside brackets, so {@code stairs[facing=north, half=top]} stays whole. */
    private static List<String> split(String pattern) {
        List<String> out = new ArrayList<>();
        StringBuilder token = new StringBuilder();
        int depth = 0;
        for (char c : pattern.toCharArray()) {
            if (c == '[') depth++;
            if (c == ']') depth = Math.max(0, depth - 1);
            if (depth == 0 && (c == ',' || Character.isWhitespace(c))) {
                if (!token.isEmpty()) out.add(token.toString());
                token.setLength(0);
            } else if (depth == 0 || !Character.isWhitespace(c)) token.append(c);
        }
        if (!token.isEmpty()) out.add(token.toString());
        return out;
    }

    private static Map<String,String> properties(String bracket) {
        Map<String,String> out = new HashMap<>();
        String body = bracket.substring(1, bracket.endsWith("]") ? bracket.length() - 1 : bracket.length());
        for (String pair : body.split(",")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            out.put(pair.substring(0, eq).trim().toLowerCase(Locale.ROOT), pair.substring(eq + 1).trim().toLowerCase(Locale.ROOT));
        }
        return out;
    }

    /** Whether the pattern names no block at all, so every block matches. */
    public boolean any() { return rules.isEmpty(); }

    public boolean matches(String state) {
        if (rules.isEmpty()) return true;
        int open = state.indexOf('[');
        String id = (open < 0 ? state : state.substring(0, open)).toLowerCase(Locale.ROOT);
        Map<String,String> properties = null;
        for (Rule rule : rules) {
            if (!glob(rule.id, id)) continue;
            if (rule.properties.isEmpty()) return true;
            if (properties == null) properties = open < 0 ? Map.of() : properties(state.substring(open));
            boolean all = true;
            for (var p : rule.properties.entrySet()) if (!p.getValue().equals(properties.get(p.getKey()))) { all = false; break; }
            if (all) return true;
        }
        return false;
    }

    /** Air counts as empty space: it never matches and never blocks a face. */
    public static boolean air(String state) {
        int open = state.indexOf('[');
        String id = open < 0 ? state : state.substring(0, open);
        return id.equals("minecraft:air") || id.equals("minecraft:cave_air") || id.equals("minecraft:void_air");
    }

    /** {@code *} matches any run of characters; a pattern with no namespace was given {@code minecraft:} already. */
    static boolean glob(String pattern, String text) {
        if (pattern.indexOf('*') < 0) return pattern.equals(text);
        if (pattern.startsWith("*") && !text.isEmpty()) {
            // "*_log" without a namespace matches in any namespace
            String bare = text.substring(text.indexOf(':') + 1);
            if (globFrom(pattern, 0, bare, 0)) return true;
        }
        return globFrom(pattern, 0, text, 0);
    }
    private static boolean globFrom(String p, int pi, String t, int ti) {
        while (pi < p.length()) {
            char c = p.charAt(pi);
            if (c == '*') {
                while (pi < p.length() && p.charAt(pi) == '*') pi++;
                if (pi == p.length()) return true;
                for (int k = ti; k <= t.length(); k++) if (globFrom(p, pi, t, k)) return true;
                return false;
            }
            if (ti >= t.length() || t.charAt(ti) != c) return false;
            pi++; ti++;
        }
        return ti == t.length();
    }

    /** Short text for the node's title line, such as "up" or "up, north". */
    public static String facesLabel(int faces) {
        if ((faces & ALL_FACES) == ALL_FACES) return "all faces";
        if ((faces & ALL_FACES) == 0) return "no faces";
        List<String> names = new ArrayList<>();
        for (Face f : Face.values()) if (f.in(faces)) names.add(f.name().toLowerCase(Locale.ROOT));
        return String.join(", ", names);
    }
}
