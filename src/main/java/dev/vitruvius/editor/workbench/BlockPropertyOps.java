package dev.vitruvius.editor.workbench;

import dev.vitruvius.shape.mc.BlockParsing;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import java.util.*;

/**
 * Pure block-state property parsing and headless merging, plus Minecraft {@link BlockState} property mutation
 * and {@code Op.REPLACE} diagnostics.
 */
public final class BlockPropertyOps {
    private BlockPropertyOps() {}

    /** Parses comma-separated {@code k=v} assignments (optionally wrapped in {@code [...]}). */
    public static Map<String, String> parseProperties(String properties) {
        if (properties == null || properties.isBlank()) return Map.of();
        String s = properties.trim();
        if (s.startsWith("[") && s.endsWith("]")) s = s.substring(1, s.length() - 1).trim();
        else if (s.startsWith("[") || s.endsWith("]"))
            throw new IllegalArgumentException("Unbalanced brackets in properties '" + properties + "'");
        if (s.isEmpty()) return Map.of();
        Map<String, String> out = new LinkedHashMap<>();
        for (String raw : s.split(",", -1)) {
            String part = raw.trim();
            if (part.isEmpty()) continue;
            int eq = part.indexOf('=');
            if (eq <= 0 || eq >= part.length() - 1)
                throw new IllegalArgumentException("Invalid property '" + part + "'; expected key=value");
            String key = part.substring(0, eq).trim().toLowerCase(Locale.ROOT);
            String val = part.substring(eq + 1).trim().toLowerCase(Locale.ROOT);
            if (key.isEmpty() || val.isEmpty() || hasDisallowedChars(key) || hasDisallowedChars(val))
                throw new IllegalArgumentException("Invalid property '" + part + "'");
            out.put(key, val);
        }
        return out;
    }

    private static boolean hasDisallowedChars(String token) {
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (Character.isWhitespace(c) || c == '[' || c == ']' || c == '=') return true;
        }
        return false;
    }

    /** Extracts the normalized {@code namespace:id} (default {@code minecraft:}) from a block state string; null if blank. */
    public static String blockId(String state) {
        if (state == null || state.isBlank()) return null;
        String id = state.trim();
        int props = id.indexOf('[');
        if (props >= 0) id = id.substring(0, props).trim();
        if (id.isEmpty()) return null;
        return id.contains(":") ? id : "minecraft:" + id;
    }

    /** Extracts the {@code [...]} properties from a block state string, or an empty map when none are present. */
    public static Map<String, String> stateProperties(String state) {
        if (state == null) return Map.of();
        String s = state.trim();
        int open = s.indexOf('[');
        if (open < 0) return Map.of();
        if (!s.endsWith("]"))
            throw new IllegalArgumentException("Invalid block state properties in '" + state + "'");
        return parseProperties(s.substring(open + 1, s.length() - 1));
    }

    /** Formats {@code id} and canonical sorted properties back into a block state string. */
    public static String formatState(String id, Map<String, String> properties) {
        if (properties == null || properties.isEmpty()) return id;
        Map<String, String> sorted = new TreeMap<>(properties);
        StringJoiner joiner = new StringJoiner(",", "[", "]");
        sorted.forEach((k, v) -> joiner.add(k + "=" + v));
        return id + joiner;
    }

    /**
     * Pure string-level fallback for {@link GraphEvaluator.Sources#setProperties}: swaps block ID when
     * {@code targetBlock} is non-blank, keeps existing properties when {@code keepProperties} is true, and
     * applies {@code properties}.
     */
    public static String applyHeadless(String state, String targetBlock, String properties, boolean keepProperties) {
        Map<String, String> overrides = parseProperties(properties);
        String baseId = blockId(targetBlock);
        boolean hasTarget = baseId != null;
        if (!hasTarget) {
            baseId = blockId(state);
            if (baseId == null) return state;
        }
        Map<String, String> merged = new TreeMap<>();
        if (keepProperties) merged.putAll(stateProperties(state));
        if (hasTarget) merged.putAll(stateProperties(targetBlock));
        merged.putAll(overrides);
        return formatState(baseId, merged);
    }

    /**
     * Minecraft-aware property and material mutation: validates {@code targetBlock}, preserves only properties
     * supported by the target block when {@code keepProperties} is true, and applies {@code properties}.
     */
    public static String applyMc(String state, String targetBlock, String properties, boolean keepProperties) {
        Map<String, String> overrides = parseProperties(properties);
        BlockState oldState = BlockParsing.parse(state);
        if (oldState == null) return applyHeadless(state, targetBlock, properties, keepProperties);

        boolean hasTarget = targetBlock != null && !targetBlock.isBlank();
        BlockState out;
        if (hasTarget) {
            BlockState parsedTarget = BlockParsing.parse(targetBlock);
            if (parsedTarget == null || parsedTarget.isAir())
                throw new IllegalArgumentException("Unknown target block: " + targetBlock);
            out = parsedTarget;
            if (keepProperties) {
                Map<String, String> explicitOnTarget = stateProperties(targetBlock);
                for (Property<?> prop : oldState.getProperties()) {
                    if (!explicitOnTarget.containsKey(prop.getName()) && out.hasProperty(prop))
                        out = copyProperty(out, oldState, prop);
                }
            }
        } else {
            out = keepProperties ? oldState : oldState.getBlock().defaultBlockState();
        }

        if (!overrides.isEmpty()) {
            var def = out.getBlock().getStateDefinition();
            for (var entry : overrides.entrySet()) {
                Property<?> prop = def.getProperty(entry.getKey());
                if (prop == null) continue;
                out = setProperty(out, prop, entry.getValue());
            }
        }
        return BlockStateParser.serialize(out);
    }

    private static <T extends Comparable<T>> BlockState copyProperty(BlockState into, BlockState from, Property<T> prop) {
        return into.setValue(prop, from.getValue(prop));
    }

    private static <T extends Comparable<T>> BlockState setProperty(BlockState state, Property<T> prop, String value) {
        Optional<T> parsed = prop.getValue(value);
        if (parsed.isEmpty())
            throw new IllegalArgumentException("Invalid value '" + value + "' for property '" + prop.getName()
                    + "' on " + BlockStateParser.serialize(state));
        return state.setValue(prop, parsed.get());
    }

    /**
     * Non-blocking warning when {@code Op.REPLACE} has {@code keepProperties=true} while the replacement block
     * contains explicit {@code [...]} properties that bypass {@code keepProperties}.
     */
    public static Diagnostic replaceKeepPropsWarning(AssemblyGraph.Node node, Origin source, String targetBlock) {
        if (node == null || !node.keepProperties || targetBlock == null || !targetBlock.contains("[")) return null;
        return new Diagnostic(
                "replace-keep-props",
                Diagnostic.Severity.WARNING,
                "Explicit block properties bypass Keep block properties",
                "Target block '" + targetBlock + "' includes '[...]', so existing block properties are not preserved.",
                source, null, List.of(), List.of(), List.of(), List.of(), List.of(),
                "Remove '[...]' from the target block, turn off Keep block properties, or use Set Property.",
                List.of(), false, Placement.IDENTITY);
    }
}
