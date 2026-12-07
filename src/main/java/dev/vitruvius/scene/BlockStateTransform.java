package dev.vitruvius.scene;

import dev.vitruvius.editor.core.Mirror;
import dev.vitruvius.editor.core.Rot;
import dev.vitruvius.schematic.BlockPaletteGrid;

import java.util.Map;
import java.util.TreeMap;

/**
 * Pure-Java block-state property transformer for {@link Rot} and {@link Mirror} (mirror first,
 * then clockwise rotation, matching {@link dev.vitruvius.editor.core.Transform}).
 */
public final class BlockStateTransform {
    private BlockStateTransform() {}

    public static String transform(String blockState, Rot rot, Mirror mirror) {
        if (blockState == null || BlockPaletteGrid.isAir(blockState)) return blockState;
        if (rot == Rot.NONE && mirror == Mirror.NONE) return blockState;
        int bracket = blockState.indexOf('[');
        if (bracket < 0) return blockState;
        int end = blockState.lastIndexOf(']');
        if (end <= bracket + 1) return blockState;

        String name = blockState.substring(0, bracket);
        String inner = blockState.substring(bracket + 1, end);
        TreeMap<String, String> props = new TreeMap<>();
        for (String pair : inner.split(",")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && eq < pair.length() - 1) {
                props.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
            }
        }
        if (props.isEmpty()) return blockState;

        if (mirror != Mirror.NONE) applyMirror(props, mirror);
        if (rot != Rot.NONE) applyRot(props, rot.steps());

        StringBuilder sb = new StringBuilder(name).append('[');
        boolean first = true;
        for (Map.Entry<String, String> e : props.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        sb.append(']');
        return sb.toString();
    }

    private static void applyMirror(TreeMap<String, String> props, Mirror mirror) {
        String facing = props.get("facing");
        if (facing != null) {
            props.put("facing", mirrorDir(facing, mirror));
        }
        if (props.containsKey("north") && props.containsKey("south") && mirror == Mirror.LEFT_RIGHT) {
            String n = props.get("north");
            props.put("north", props.get("south"));
            props.put("south", n);
        }
        if (props.containsKey("east") && props.containsKey("west") && mirror == Mirror.FRONT_BACK) {
            String e = props.get("east");
            props.put("east", props.get("west"));
            props.put("west", e);
        }
        String hinge = props.get("hinge");
        if ("left".equals(hinge)) props.put("hinge", "right");
        else if ("right".equals(hinge)) props.put("hinge", "left");

        String rotVal = props.get("rotation");
        if (rotVal != null) {
            try {
                int r = Integer.parseInt(rotVal) & 15;
                int mirrored = (mirror == Mirror.LEFT_RIGHT) ? ((8 - r) & 15) : ((16 - r) & 15);
                props.put("rotation", Integer.toString(mirrored));
            } catch (NumberFormatException ignored) {}
        }
    }

    private static void applyRot(TreeMap<String, String> props, int steps) {
        int s = ((steps % 4) + 4) % 4;
        if (s == 0) return;

        String facing = props.get("facing");
        if (facing != null) {
            props.put("facing", rotateDir(facing, s));
        }
        String axis = props.get("axis");
        if (axis != null && (s == 1 || s == 3)) {
            if ("x".equals(axis)) props.put("axis", "z");
            else if ("z".equals(axis)) props.put("axis", "x");
        }
        if (props.containsKey("north") && props.containsKey("east") && props.containsKey("south") && props.containsKey("west")) {
            String n = props.get("north"), e = props.get("east"), so = props.get("south"), w = props.get("west");
            switch (s) {
                case 1 -> { props.put("north", w); props.put("east", n); props.put("south", e); props.put("west", so); }
                case 2 -> { props.put("north", so); props.put("east", w); props.put("south", n); props.put("west", e); }
                case 3 -> { props.put("north", e); props.put("east", so); props.put("south", w); props.put("west", n); }
            }
        }
        String rotVal = props.get("rotation");
        if (rotVal != null) {
            try {
                int r = Integer.parseInt(rotVal) & 15;
                props.put("rotation", Integer.toString((r + s * 4) & 15));
            } catch (NumberFormatException ignored) {}
        }
    }

    private static String mirrorDir(String dir, Mirror mirror) {
        if (mirror == Mirror.LEFT_RIGHT) {
            return switch (dir) {
                case "north" -> "south";
                case "south" -> "north";
                default -> dir;
            };
        }
        if (mirror == Mirror.FRONT_BACK) {
            return switch (dir) {
                case "east" -> "west";
                case "west" -> "east";
                default -> dir;
            };
        }
        return dir;
    }

    private static String rotateDir(String dir, int steps) {
        int idx = switch (dir) {
            case "north" -> 0;
            case "east" -> 1;
            case "south" -> 2;
            case "west" -> 3;
            default -> -1;
        };
        if (idx < 0) return dir;
        return switch ((idx + steps) & 3) {
            case 0 -> "north";
            case 1 -> "east";
            case 2 -> "south";
            default -> "west";
        };
    }
}
