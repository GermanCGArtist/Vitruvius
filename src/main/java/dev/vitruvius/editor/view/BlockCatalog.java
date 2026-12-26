package dev.vitruvius.editor.view;

import dev.vitruvius.shape.mc.BlockParsing;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Cached Minecraft block catalog, search/tag/wildcard filtering, validation cache, compact
 * block-state formatting, and recent/favorite lists shared across all block selector UIs.
 */
public final class BlockCatalog {
    private BlockCatalog() {}

    public enum Category {
        ALL("All"), BUILDING("Building"), WOOD("Wood"), GLASS("Glass & panes"),
        NATURAL("Natural"), DECORATION("Decoration"), REDSTONE("Redstone"), OTHER("Other");

        public final String label;
        Category(String label) { this.label = label; }
    }

    public record Entry(String id, String name, String searchable, Category category, Set<String> tags) {}

    private static final int MAX_RECENTS = 12;
    private static final int MAX_VALIDATION_CACHE = 512;

    private static List<Entry> catalog = List.of();
    private static int catalogSize = -1;
    private static final Deque<String> recents = new ArrayDeque<>();
    private static final Set<String> favorites = new LinkedHashSet<>();
    private static final Map<String, String> errorCache = new LinkedHashMap<>(128, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > MAX_VALIDATION_CACHE;
        }
    };

    /** Returns the cached sorted catalog of non-air blocks. */
    public static List<Entry> entries() {
        int size = BuiltInRegistries.BLOCK.size();
        if (catalog.isEmpty() || catalogSize != size) {
            catalogSize = size;
            catalog = BuiltInRegistries.BLOCK.stream()
                    .filter(block -> !block.defaultBlockState().isAir())
                    .map(block -> {
                        var key = BuiltInRegistries.BLOCK.getKey(block);
                        String id = key.toString();
                        String name = block.getName().getString();
                        Set<String> tags = block.builtInRegistryHolder().tags()
                                .map(t -> t.location().toString())
                                .collect(Collectors.toUnmodifiableSet());
                        String tagText = tags.isEmpty() ? "" : " " + tags.stream()
                                .map(t -> "#" + t + " #" + stripNamespace(t))
                                .collect(Collectors.joining(" "));
                        return new Entry(
                                id,
                                name,
                                (id + " " + name + tagText).toLowerCase(Locale.ROOT),
                                category(key.getPath()),
                                tags
                        );
                    })
                    .sorted(Comparator.comparing(Entry::name, String.CASE_INSENSITIVE_ORDER).thenComparing(Entry::id))
                    .toList();
        }
        return catalog;
    }

    /** Clears cached catalog (e.g. after a resource reload). */
    public static void invalidate() {
        catalog = List.of();
        catalogSize = -1;
        synchronized (errorCache) { errorCache.clear(); }
    }

    public static List<Entry> filter(String query, Category category) {
        return filter(entries(), query, category);
    }

    /** Pure filter helper supporting space-separated terms, {@code #tags}, and {@code *}/{@code ?} wildcards. */
    public static List<Entry> filter(List<Entry> source, String query, Category category) {
        String trimmed = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty() && (category == null || category == Category.ALL)) return source;
        String[] tokens = trimmed.isEmpty() ? new String[0] : trimmed.split("\\s+");
        List<Entry> out = new ArrayList<>(Math.min(source.size(), 128));
        for (Entry entry : source) {
            if (category != null && category != Category.ALL && entry.category() != category) continue;
            if (matchesTokens(entry, tokens)) out.add(entry);
        }
        return out;
    }

    /** Autocomplete suggestions ranked by prefix match on short ID or name, then substring. */
    public static List<Entry> suggest(String token, int limit) {
        if (limit <= 0) return List.of();
        String raw = token == null ? "" : token.strip().toLowerCase(Locale.ROOT);
        int bracket = raw.indexOf('[');
        if (bracket >= 0) raw = raw.substring(0, bracket);
        if (raw.isEmpty()) return List.of();
        String needle = stripNamespace(raw);
        List<Entry> prefix = new ArrayList<>();
        List<Entry> contains = new ArrayList<>();
        for (Entry entry : entries()) {
            String shortId = stripNamespace(entry.id()).toLowerCase(Locale.ROOT);
            String name = entry.name().toLowerCase(Locale.ROOT);
            if (raw.startsWith("#")) {
                if (matchesTag(entry, raw.substring(1))) contains.add(entry);
            } else if (hasWildcard(raw)) {
                if (matchesWildcard(shortId, needle) || matchesWildcard(entry.id().toLowerCase(Locale.ROOT), raw)) {
                    prefix.add(entry);
                }
            } else if (shortId.startsWith(needle) || name.startsWith(needle) || entry.id().toLowerCase(Locale.ROOT).startsWith(raw)) {
                prefix.add(entry);
            } else if (entry.searchable().contains(needle)) {
                contains.add(entry);
            }
            if (prefix.size() >= limit) break;
        }
        if (prefix.size() >= limit) return prefix.subList(0, limit);
        List<Entry> out = new ArrayList<>(prefix);
        int remaining = limit - out.size();
        for (int i = 0; i < contains.size() && i < remaining; i++) out.add(contains.get(i));
        return out;
    }

    private static boolean matchesTokens(Entry entry, String[] tokens) {
        if (tokens.length == 0) return true;
        String idLower = entry.id().toLowerCase(Locale.ROOT);
        String shortId = stripNamespace(idLower);
        String nameLower = entry.name().toLowerCase(Locale.ROOT);
        for (String token : tokens) {
            if (token.isEmpty()) continue;
            if (token.startsWith("#")) {
                if (!matchesTag(entry, token.substring(1))) return false;
            } else if (hasWildcard(token)) {
                String pattern = token.contains(":") ? token : stripNamespace(token);
                String target = token.contains(":") ? idLower : shortId;
                if (!matchesWildcard(target, pattern) && !matchesWildcard(nameLower, pattern)) return false;
            } else if (!entry.searchable().contains(token)) {
                return false;
            }
        }
        return true;
    }

    private static boolean matchesTag(Entry entry, String needle) {
        if (needle.isEmpty()) return !entry.tags().isEmpty();
        boolean wild = hasWildcard(needle);
        for (String tag : entry.tags()) {
            String full = tag.toLowerCase(Locale.ROOT);
            String shortTag = stripNamespace(full);
            if (wild) {
                if (matchesWildcard(full, needle) || matchesWildcard(shortTag, needle)) return true;
            } else {
                if (full.contains(needle) || shortTag.contains(needle)) return true;
            }
        }
        return false;
    }

    public static boolean hasWildcard(String text) {
        return text != null && (text.indexOf('*') >= 0 || text.indexOf('?') >= 0);
    }

    /** Glob wildcard matcher supporting {@code *} (any sequence) and {@code ?} (single char). */
    public static boolean matchesWildcard(String text, String pattern) {
        int ti = 0, pi = 0, starIdx = -1, matchIdx = 0;
        while (ti < text.length()) {
            if (pi < pattern.length() && (pattern.charAt(pi) == '?' || pattern.charAt(pi) == text.charAt(ti))) {
                ti++;
                pi++;
            } else if (pi < pattern.length() && pattern.charAt(pi) == '*') {
                starIdx = pi++;
                matchIdx = ti;
            } else if (starIdx != -1) {
                pi = starIdx + 1;
                ti = ++matchIdx;
            } else {
                return false;
            }
        }
        while (pi < pattern.length() && pattern.charAt(pi) == '*') pi++;
        return pi == pattern.length();
    }

    public static String stripNamespace(String id) {
        if (id == null) return "";
        int colon = id.indexOf(':');
        return colon >= 0 ? id.substring(colon + 1) : id;
    }

    public static String baseBlockId(String stateStr) {
        if (stateStr == null) return "";
        String base = stateStr.split("\\[", 2)[0].strip();
        if (base.isEmpty()) return "";
        return base.contains(":") ? base : "minecraft:" + base;
    }

    public static Category category(String path) {
        if (path.contains("glass") || path.equals("iron_bars")) return Category.GLASS;
        if (path.matches(".*(redstone|piston|repeater|comparator|observer|dispenser|dropper|hopper|lever|button|pressure_plate|copper_bulb).*"))
            return Category.REDSTONE;
        if (path.matches(".*(planks|wood|log|stem|hyphae|bamboo|fence|door|sign).*")) return Category.WOOD;
        if (path.matches(".*(bed|wool|carpet|banner|terracotta|candle|lantern|torch|head|skull|bookshelf|pot|chest).*"))
            return Category.DECORATION;
        if (path.matches(".*(leaves|sapling|flower|grass|moss|dirt|sand|gravel|ore|coral|mushroom|vine|ice|snow).*"))
            return Category.NATURAL;
        if (path.matches(".*(stone|brick|concrete|slab|stairs|wall|quartz|prismarine|copper|deepslate|basalt|tuff).*"))
            return Category.BUILDING;
        return Category.OTHER;
    }

    /** Cached validation for a single block state string; returns null when valid, or an error message. */
    public static String validateSingle(String text, boolean allowEmpty) {
        String s = text == null ? "" : text.strip();
        if (s.isEmpty()) return allowEmpty ? null : "Block is empty";
        String key = (allowEmpty ? "1:" : "0:") + s;
        synchronized (errorCache) {
            if (errorCache.containsKey(key)) return errorCache.get(key);
        }
        String err = BlockParsing.error(s);
        synchronized (errorCache) { errorCache.put(key, err); }
        return err;
    }

    /** Cached validation for weighted or wildcard pattern lists. */
    public static String validatePattern(String text, boolean allowEmpty, boolean allowWildcard, boolean allowWeighted) {
        String s = text == null ? "" : text.strip();
        if (s.isEmpty()) return allowEmpty ? null : "Block pattern is empty";
        if (!allowWildcard && !allowWeighted) return validateSingle(s, allowEmpty);
        var entries = BlockParsing.parseEntries(s);
        if (entries.isEmpty()) return allowEmpty ? null : "Block pattern is empty";
        for (var entry : entries) {
            String part = entry.blockState().strip();
            if (part.isEmpty()) return "Empty entry in block list";
            if (!allowWeighted && entry.weight() != 1) return "Weights are not allowed here: " + part;
            if (allowWildcard) {
                String base = part.split("\\[", 2)[0].strip();
                if (hasWildcard(base) || base.startsWith("#")) continue;
            }
            String err = validateSingle(part, false);
            if (err != null) return part + ": " + err;
        }
        return null;
    }

    /** Formats a BlockState either canonically or compactly (omitting properties equal to default values). */
    public static String formatState(BlockState state, boolean compact) {
        if (state == null) return "minecraft:air";
        if (!compact) return BlockStateParser.serialize(state);
        Block block = state.getBlock();
        BlockState defaults = block.defaultBlockState();
        String id = BuiltInRegistries.BLOCK.getKey(block).toString();
        StringBuilder props = new StringBuilder();
        for (Property<?> p : state.getProperties()) {
            if (state.getValue(p).equals(defaults.getValue(p))) continue;
            if (!props.isEmpty()) props.append(',');
            props.append(p.getName()).append('=').append(propertyValueName(p, state.getValue(p)));
        }
        return props.isEmpty() ? id : id + "[" + props + "]";
    }

    @SuppressWarnings("unchecked")
    public static <T extends Comparable<T>> String propertyValueName(Property<T> prop, Object value) {
        return prop.getName((T) value);
    }

    @SuppressWarnings("unchecked")
    public static <T extends Comparable<T>> BlockState withPropertyValue(BlockState state, Property<T> prop, Object value) {
        return state.setValue(prop, (T) value);
    }

    // ------------------------------------------------------------------ recents & favorites

    public static List<String> recents() { return List.copyOf(recents); }
    public static List<String> favorites() { return List.copyOf(favorites); }
    public static boolean isFavorite(String id) { return favorites.contains(baseBlockId(id)); }

    public static void recordRecent(String state) {
        String id = baseBlockId(state);
        if (id.isEmpty() || id.equals("minecraft:air")) return;
        recents.remove(id);
        recents.addFirst(id);
        while (recents.size() > MAX_RECENTS) recents.removeLast();
    }

    public static void toggleFavorite(String state) {
        String id = baseBlockId(state);
        if (id.isEmpty() || id.equals("minecraft:air")) return;
        if (!favorites.add(id)) favorites.remove(id);
    }

    public static String serializePrefs() {
        return String.join(",", favorites) + "|" + String.join(",", recents);
    }

    public static void loadPrefs(String raw) {
        if (raw == null || raw.isBlank()) return;
        String[] parts = raw.split("\\|", -1);
        favorites.clear();
        if (parts.length > 0 && !parts[0].isBlank()) {
            Arrays.stream(parts[0].split(",")).map(BlockCatalog::baseBlockId).filter(s -> !s.isEmpty()).forEach(favorites::add);
        }
        recents.clear();
        if (parts.length > 1 && !parts[1].isBlank()) {
            Arrays.stream(parts[1].split(",")).map(BlockCatalog::baseBlockId).filter(s -> !s.isEmpty()).limit(MAX_RECENTS).forEach(recents::addLast);
        }
    }
}
