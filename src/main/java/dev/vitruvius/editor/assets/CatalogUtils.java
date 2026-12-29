package dev.vitruvius.editor.assets;

import java.nio.file.Path;
import java.text.Normalizer;
import java.util.Locale;

/**
 * Pure-Java catalog helpers for Unicode search, source badge classification,
 * clipped display labels, and informative tooltips.
 */
public final class CatalogUtils {
    private CatalogUtils() {}

    public enum SourceBadge {
        LINKED_PROJECT("PROJECT", 0x4DE8F0),
        LIBRARY("LIBRARY", 0x5BD66F),
        SERVER_LIBRARY("SERVER", 0x9F7AEA),
        LOOSE("LOOSE", 0xFFB020);

        public final String label;
        public final int color;

        SourceBadge(String label, int color) {
            this.label = label;
            this.color = color;
        }
    }

    /** NFC-normalized, Unicode case-insensitive substring match (matches e.g. {@code "mün"} vs NFD/NFC {@code "München"}). */
    public static boolean matchesSearch(String text, String query) {
        if (query == null || query.isBlank()) return true;
        if (text == null || text.isEmpty()) return false;
        String nt = Normalizer.normalize(text, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
        String nq = Normalizer.normalize(query.strip(), Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
        return nt.contains(nq);
    }

    /** Classifies an assembly/schematic file's source badge without executing any procedural code. */
    public static SourceBadge classifyBadge(Path schematicsRoot, Path file, boolean serverLibrary) {
        if (serverLibrary) return SourceBadge.SERVER_LIBRARY;
        if (file == null) return SourceBadge.LOOSE;
        String norm = file.toAbsolutePath().normalize().toString().replace('\\', '/');
        if (schematicsRoot != null) {
            try {
                Path root = schematicsRoot.toAbsolutePath().normalize();
                Path abs = file.toAbsolutePath().normalize();
                if (abs.startsWith(root)) norm = root.relativize(abs).toString().replace('\\', '/');
            } catch (IllegalArgumentException ignored) {}
        }
        String lower = norm.toLowerCase(Locale.ROOT);
        if (lower.startsWith("vitruvius assets/") || lower.contains("/vitruvius assets/")) return SourceBadge.LIBRARY;
        if (lower.startsWith("projects/") || lower.contains("/projects/")) return SourceBadge.LINKED_PROJECT;
        return SourceBadge.LOOSE;
    }

    /** Clips long tile labels cleanly with an ellipsis. */
    public static String clipLabel(String name, int maxChars) {
        if (name == null) return "";
        if (maxChars <= 1 || name.length() <= maxChars) return name;
        return name.substring(0, maxChars - 1) + "…";
    }

    /** Builds a hover tooltip containing display name, filename/relative path, badge label, and optional failure reason. */
    public static String buildTooltip(String displayName, String relPath, SourceBadge badge, String failureReason) {
        StringBuilder sb = new StringBuilder();
        if (displayName != null && !displayName.isBlank()) sb.append(displayName);
        if (badge != null) {
            if (!sb.isEmpty()) sb.append("  [").append(badge.label).append(']');
            else sb.append('[').append(badge.label).append(']');
        }
        if (relPath != null && !relPath.isBlank()) {
            if (!sb.isEmpty()) sb.append('\n');
            sb.append(relPath);
        }
        if (failureReason != null && !failureReason.isBlank()) {
            sb.append("\nPreview unavailable: ").append(failureReason);
        }
        return sb.toString();
    }
}
