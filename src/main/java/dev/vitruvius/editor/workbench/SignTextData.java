package dev.vitruvius.editor.workbench;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import dev.vitruvius.editor.core.Vec3i;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.world.item.DyeColor;

import java.util.*;

/**
 * Pure helper for Minecraft sign text block-entity data and 3D viewport label placement.
 * Handles both {@code front_text} (MC 1.20+/26.3) plain strings and JSON text components.
 */
public final class SignTextData {
    private SignTextData() {}

    /** A parsed sign face ready to render in the Workbench viewport. */
    public record Label(Vec3i pos, Vec3d center, Vec3d normal, Vec3d right, double plateWidth, double plateHeight,
                        String[] lines, int rgb, boolean glow) {}

    /** Splits raw newline-separated text into exactly 4 sign lines (trimmed/padded, max 4 lines). */
    public static String[] splitLines(String text) {
        String[] out = {"", "", "", ""};
        if (text == null || text.isEmpty()) return out;
        String[] parts = text.replace("\r", "").split("\n", -1);
        for (int i = 0; i < Math.min(4, parts.length); i++) out[i] = parts[i];
        return out;
    }

    /** Returns true when at least one line has visible non-whitespace text. */
    public static boolean hasText(String[] lines) {
        if (lines == null) return false;
        for (String line : lines) if (line != null && !line.isBlank()) return true;
        return false;
    }

    /** Resolves a dye color name (case-insensitive) to a valid Minecraft {@link DyeColor}, defaulting to black. */
    public static DyeColor dyeColor(String name) {
        if (name == null || name.isBlank()) return DyeColor.BLACK;
        String norm = name.trim().toLowerCase(Locale.ROOT);
        for (DyeColor c : DyeColor.values()) {
            if (c.getSerializedName().equals(norm)) return c;
        }
        return DyeColor.BLACK;
    }

    /** Builds a Minecraft 26.3 sign {@link CompoundTag} (waxed so players/bots cannot overwrite it). */
    public static CompoundTag toTag(boolean hanging, String signText, String signColor, boolean signGlow) {
        CompoundTag tag = new CompoundTag();
        tag.putString("id", hanging ? "minecraft:hanging_sign" : "minecraft:sign");
        tag.putBoolean("is_waxed", true);
        tag.put("front_text", faceTag(splitLines(signText), dyeColor(signColor).getSerializedName(), signGlow));
        tag.put("back_text", faceTag(new String[]{"", "", "", ""}, DyeColor.BLACK.getSerializedName(), false));
        return tag;
    }

    private static CompoundTag faceTag(String[] lines, String color, boolean glow) {
        CompoundTag face = new CompoundTag();
        ListTag messages = new ListTag();
        for (int i = 0; i < 4; i++) messages.add(StringTag.valueOf(lines[i] == null ? "" : lines[i]));
        face.put("messages", messages);
        face.putString("color", color);
        face.putBoolean("has_glowing_text", glow);
        return face;
    }

    /** Extracts a 3D viewport {@link Label} from a geometry cell, or null when it is not a sign with text. */
    public static Label extract(Vec3i pos, String state, Object blockEntity) {
        if (state == null || !(blockEntity instanceof CompoundTag tag)) return null;
        String id = GraphEvaluator.blockId(state);
        if (id == null || !(id.endsWith("_sign"))) return null;
        Optional<CompoundTag> frontOpt = tag.getCompound("front_text");
        if (frontOpt.isEmpty()) return null;
        CompoundTag front = frontOpt.get();
        String[] lines = extractLines(front);
        if (!hasText(lines)) return null;

        DyeColor color = dyeColor(front.getStringOr("color", "black"));
        boolean glow = front.getBooleanOr("has_glowing_text", false);
        int rgb = color.getTextColor() & 0xFFFFFF;
        if (glow && rgb == 0) rgb = 0x101010;

        boolean hanging = id.endsWith("_hanging_sign");
        boolean wall = id.endsWith("_wall_sign") || id.endsWith("_wall_hanging_sign");
        double nx = 0, nz = 1, cx = pos.x() + 0.5, cy, cz = pos.z() + 0.5, pw = 0.88, ph = 0.44;
        if (wall) {
            String facing = property(state, "facing", "north");
            double[] dir = facingVector(facing);
            nx = dir[0];
            nz = dir[1];
            if (hanging) {
                cy = pos.y() + 0.3125;
                cx += nx * 0.065;
                cz += nz * 0.065;
                pw = 0.78;
                ph = 0.48;
            } else {
                // WallSignBlock boxZ(16, 4.5, 12.5, 14, 16) -> plate sits at 14/16 from the open side (0.375 behind center).
                cy = pos.y() + 0.53125;
                cx -= nx * 0.372;
                cz -= nz * 0.372;
            }
        } else {
            int rot = parseInt(property(state, "rotation", "0"), 0) & 15;
            double angle = rot * (Math.PI / 8.0);
            nx = -Math.sin(angle);
            nz = Math.cos(angle);
            if (hanging) {
                cy = pos.y() + 0.3125;
                cx += nx * 0.065;
                cz += nz * 0.065;
                pw = 0.78;
                ph = 0.48;
            } else {
                cy = pos.y() + 0.78125;
                cx += nx * 0.045;
                cz += nz * 0.045;
            }
        }
        Vec3d normal = new Vec3d(nx, 0, nz);
        // Viewer looking opposite normal: screen-right is (nz, 0, -nx) for a right-handed Y-up frame.
        Vec3d right = new Vec3d(nz, 0, -nx);
        return new Label(pos, new Vec3d(cx, cy, cz), normal, right, pw, ph, lines, rgb, glow);
    }

    private static String[] extractLines(CompoundTag front) {
        String[] out = {"", "", "", ""};
        Optional<ListTag> listOpt = front.getList("messages");
        if (listOpt.isEmpty()) return out;
        ListTag list = listOpt.get();
        for (int i = 0; i < Math.min(4, list.size()); i++) {
            out[i] = plainText(list.getStringOr(i, ""));
        }
        return out;
    }

    /** Converts either a plain sign string or a JSON text component ({@code {"text":"..."}}) to plain text. */
    public static String plainText(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String t = raw.strip();
        if (t.startsWith("{") && t.endsWith("}")) {
            try {
                JsonElement el = JsonParser.parseString(t);
                if (el.isJsonObject()) {
                    var obj = el.getAsJsonObject();
                    StringBuilder sb = new StringBuilder();
                    if (obj.has("text") && obj.get("text").isJsonPrimitive()) sb.append(obj.get("text").getAsString());
                    if (obj.has("extra") && obj.get("extra").isJsonArray()) {
                        for (JsonElement e : obj.getAsJsonArray("extra")) {
                            if (e.isJsonPrimitive()) sb.append(e.getAsString());
                            else if (e.isJsonObject() && e.getAsJsonObject().has("text"))
                                sb.append(e.getAsJsonObject().get("text").getAsString());
                        }
                    }
                    return sb.toString();
                }
            } catch (RuntimeException ignored) { /* treat as plain string */ }
        } else if (t.startsWith("\"") && t.endsWith("\"") && t.length() >= 2) {
            try {
                JsonElement el = JsonParser.parseString(t);
                if (el.isJsonPrimitive()) return el.getAsString();
            } catch (RuntimeException ignored) { /* treat as plain string */ }
        }
        return raw;
    }

    static String property(String state, String key, String fallback) {
        int open = state.indexOf('['), close = state.indexOf(']');
        if (open < 0 || close <= open) return fallback;
        String[] parts = state.substring(open + 1, close).split(",");
        String prefix = key + "=";
        for (String p : parts) {
            String s = p.strip();
            if (s.startsWith(prefix)) return s.substring(prefix.length()).strip();
        }
        return fallback;
    }

    private static double[] facingVector(String facing) {
        return switch (facing) {
            case "south" -> new double[]{0, 1};
            case "east" -> new double[]{1, 0};
            case "west" -> new double[]{-1, 0};
            default -> new double[]{0, -1}; // north
        };
    }

    private static int parseInt(String s, int fallback) {
        try { return Integer.parseInt(s); }
        catch (NumberFormatException e) { return fallback; }
    }
}
