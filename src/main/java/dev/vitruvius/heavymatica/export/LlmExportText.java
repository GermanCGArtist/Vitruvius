package dev.vitruvius.heavymatica.export;

import dev.vitruvius.heavymatica.core.Box3i;
import dev.vitruvius.heavymatica.core.HeavymaticRegion;
import dev.vitruvius.heavymatica.core.ManhattanScript;
import dev.vitruvius.heavymatica.place.HeavymaticPlacement;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Builds the export text. Pure (no Minecraft imports). Every line a Manhattan script would not understand starts
 * with "// ", so the whole text can be pasted into a script as-is.
 */
public final class LlmExportText {
    public static final int TOP_BLOCKS = 5;

    private LlmExportText() {}

    /** @param scans one per region, matched by region name (a region without a scan gets "not scanned"). */
    public static String build(HeavymaticPlacement p, List<RegionScan> scans) {
        StringBuilder sb = new StringBuilder();
        try {
            writeTo(p, scans, sb);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return sb.toString();
    }

    /** Streams the export text for one placement directly to {@code out} without buffering the whole result. */
    public static void writeTo(HeavymaticPlacement p, List<RegionScan> scans, Appendable out) throws java.io.IOException {
        List<HeavymaticRegion> regions = p.spec().regions();
        Box3i wb = p.worldBounds();
        long volume = 0;
        int boxes = 0;
        for (HeavymaticRegion r : regions) {
            for (Box3i b : p.worldBoxes(r.name())) {
                volume += b.volume();
                boxes++;
            }
        }
        out.append("// Heavymatic ").append(p.presetName()).append(": ")
                .append(Integer.toString(regions.size())).append(regions.size() == 1 ? " region, " : " regions, ")
                .append(Integer.toString(boxes)).append(boxes == 1 ? " box, " : " boxes, ")
                .append("world bounds (").append(Integer.toString(wb.minX())).append(", ").append(Integer.toString(wb.minY())).append(", ").append(Integer.toString(wb.minZ()))
                .append(")-(").append(Integer.toString(wb.maxX())).append(", ").append(Integer.toString(wb.maxY())).append(", ").append(Integer.toString(wb.maxZ()))
                .append("), volume ").append(Long.toString(volume)).append('\n');
        out.append("// Terrain was scanned in loaded chunks only; unscanned cells are not in the counts.\n");
        out.append("// The area_box and call lines below are a Manhattan script; everything starting with // is a comment.\n");

        List<HeavymaticRegion> ordered = new ArrayList<>(regions);
        ordered.sort(Comparator.comparingInt(r -> r.role() == dev.vitruvius.heavymatica.core.RegionRole.STAIRS ? 0 : 1));   // the shaft before the dig
        for (HeavymaticRegion r : ordered) {
            String area = p.manhattanAreaName(r);
            List<Box3i> wbx = p.worldBoxes(r.name());
            out.append("// ---\n");
            out.append("// Region ").append(r.name()).append(" (role ").append(r.role().name())
                    .append(", ").append(Integer.toString(wbx.size())).append(wbx.size() == 1 ? " box" : " boxes")
                    .append(", Manhattan area \"").append(area).append("\")\n");
            RegionScan s = find(scans, r.name());
            if (s == null) {
                out.append("// terrain: not scanned\n");
            } else {
                appendScan(out, s);
            }
            out.append(ManhattanScript.areaLines(r.role(), area, wbx));
            out.append(ManhattanScript.roleCall(r.role(), area));
        }
    }

    private static void appendScan(Appendable out, RegionScan s) throws java.io.IOException {
        out.append("// water: ").append(Long.toString(s.water())).append(", lava: ").append(Long.toString(s.lava())).append(", air: ").append(Long.toString(s.air()))
                .append(", top blocks: ").append(topBlocks(s.blockCounts()))
                .append("; ").append(Integer.toString(s.percentUnscanned())).append("% unscanned (")
                .append(Long.toString(s.scannedCells())).append(" of ").append(Long.toString(s.totalCells())).append(" cells)\n");
        if (s.fallingEdge() > 0) {
            out.append("// ").append(Long.toString(s.fallingEdge())).append(s.fallingEdge() == 1 ? " falling block" : " falling blocks")
                    .append(" at the edges (sand, gravel... may collapse into the area)\n");
        }
        if (s.lavaAdjacent() > 0) {
            out.append("// lava next to the region: ").append(Long.toString(s.lavaAdjacent())).append(" cells (may flow in)\n");
        }
        for (String name : s.overlapsProtected()) {
            out.append("// overlaps protected area '").append(name).append("'\n");
        }
    }

    private static String topBlocks(Map<String, Long> counts) {
        if (counts.isEmpty()) return "none";
        List<Map.Entry<String, Long>> list = new ArrayList<>(counts.entrySet());
        list.sort(Comparator.<Map.Entry<String, Long>>comparingLong(Map.Entry::getValue).reversed()
                .thenComparing(Map.Entry::getKey));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(TOP_BLOCKS, list.size()); i++) {
            if (i > 0) sb.append(", ");
            sb.append(list.get(i).getKey()).append(' ').append(list.get(i).getValue());
        }
        return sb.toString();
    }

    private static RegionScan find(List<RegionScan> scans, String region) {
        for (RegionScan s : scans) if (s.regionName().equals(region)) return s;
        return null;
    }

    /** A file-name-safe version of a name. */
    public static String sanitize(String name) {
        String s = name == null ? "" : name.strip().replaceAll("[^A-Za-z0-9._-]", "_");
        return s.isBlank() ? "heavymatic" : s;
    }

    public static int lineCount(String text) {
        if (text.isEmpty()) return 0;
        int lines = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') lines++;
        }
        return text.endsWith("\n") ? lines : lines + 1;
    }
}
