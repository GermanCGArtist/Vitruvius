package dev.vitruvius.editor.workbench;

import com.google.gson.JsonObject;

/**
 * Shared live state for viewport/world visual QA overlays:
 * block-light heatmap, clearance envelope, state & connection lint markers,
 * and interactive X/Y/Z slice (cross-section) clipping plane.
 */
public final class QaOverlayState {
    private static final QaOverlayState SHARED = new QaOverlayState();
    public static QaOverlayState shared() { return SHARED; }

    private volatile boolean blockLightHeatmap;
    private volatile boolean clearanceEnvelope;
    private volatile boolean lintMarkers;
    private volatile int minClearance = 4;
    private volatile boolean sliceEnabled;
    private volatile String sliceAxis = "y";
    private volatile int sliceAt = 64;

    public boolean blockLightHeatmap() { return blockLightHeatmap; }
    public boolean clearanceEnvelope() { return clearanceEnvelope; }
    public boolean lintMarkers() { return lintMarkers; }
    public int minClearance() { return minClearance; }
    public boolean sliceEnabled() { return sliceEnabled; }
    public String sliceAxis() { return sliceAxis; }
    public int sliceAt() { return sliceAt; }

    public synchronized void setBlockLightHeatmap(boolean v) { blockLightHeatmap = v; }
    public synchronized void setClearanceEnvelope(boolean v) { clearanceEnvelope = v; }
    public synchronized void setLintMarkers(boolean v) { lintMarkers = v; }
    public synchronized void setMinClearance(int v) { minClearance = Math.max(1, Math.min(32, v)); }

    public synchronized void setSlice(boolean enabled, String axis, int at) {
        sliceEnabled = enabled;
        if (axis != null && axis.length() == 1 && "xyz".indexOf(Character.toLowerCase(axis.charAt(0))) >= 0) {
            sliceAxis = axis.toLowerCase(java.util.Locale.ROOT);
        }
        sliceAt = at;
    }

    /** Returns true when a block at (x,y,z) passes the active slice plane filter (or slicing is off). */
    public boolean passesSlice(int x, int y, int z) {
        if (!sliceEnabled) return true;
        return switch (sliceAxis) {
            case "x" -> x <= sliceAt;
            case "z" -> z <= sliceAt;
            default -> y <= sliceAt;
        };
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("light_heatmap", blockLightHeatmap);
        o.addProperty("clearance_envelope", clearanceEnvelope);
        o.addProperty("lint_markers", lintMarkers);
        o.addProperty("min_clearance", minClearance);
        JsonObject slice = new JsonObject();
        slice.addProperty("enabled", sliceEnabled);
        slice.addProperty("axis", sliceAxis);
        slice.addProperty("at", sliceAt);
        o.add("slice", slice);
        return o;
    }
}
