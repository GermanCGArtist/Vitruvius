package dev.vitruvius.perf;

/**
 * Live numeric counters exposed in the Performance Monitor and MCP snapshots.
 */
public enum PerfCounter {
    // Renderer & GPU
    DRAW_CALLS("Draw calls", "Renderer", ""),
    PIPELINE_SWITCHES("Pipeline switches", "Renderer", ""),
    SECTIONS_CACHED("Cached sections", "Renderer", ""),
    SECTIONS_DRAWN("Drawn sections", "Renderer", ""),
    SECTIONS_CULLED("Culled sections", "Renderer", ""),
    SIGN_LABELS_DRAWN("Sign labels drawn", "Renderer", ""),
    FALLBACK_DRAWS("Fallback draws", "Renderer", ""),
    VRAM_BYTES("Estimated VBO VRAM", "Renderer", "B"),

    // Meshing & Diffs
    MESH_QUEUE_INFLIGHT("Mesh in-flight", "Meshing", ""),
    MESH_QUEUE_UPLOAD("Mesh pending upload", "Meshing", ""),
    MESH_QUEUE_DIRTY_WORLD("World sections dirty", "Meshing", ""),
    DIFF_QUEUE_INFLIGHT("Diff in-flight", "Meshing", ""),
    DIFF_QUEUE_DIRTY("Diff dirty", "Meshing", ""),
    DIFF_QUEUE_UPLOAD("Diff pending upload", "Meshing", ""),
    SECTIONS_MESHED_TOTAL("Sections meshed total", "Meshing", ""),
    DIFFS_BUILT_TOTAL("Diffs built total", "Meshing", ""),
    MESH_UPLOADS_TOTAL("Chunk uploads total", "Meshing", ""),
    MESH_SECTIONS_REUSED("Sections reused", "Meshing", ""),
    INVALIDATE_SCENE("Invalidations (scene)", "Meshing", ""),
    INVALIDATE_LAYER("Invalidations (layer)", "Meshing", ""),
    INVALIDATE_WORLD("Invalidations (world)", "Meshing", ""),
    RENDER_STALLS("Render stalls (>16ms)", "Renderer", ""),

    // Interactive Preview
    PREVIEW_QUEUE_DEPTH("Preview queue depth", "Preview", ""),
    PREVIEW_COALESCED_EDITS("Coalesced edits", "Preview", ""),
    PREVIEW_CANCELLED("Cancelled evals", "Preview", ""),
    PREVIEW_STALE_REJECTED("Stale results rejected", "Preview", ""),
    PREVIEW_CACHE_HITS("Eval cache hits", "Preview", ""),
    PREVIEW_CACHE_MISSES("Eval cache misses", "Preview", ""),
    PREVIEW_CACHE_EVICTIONS("Eval cache evictions", "Preview", ""),
    PREVIEW_REGENERATED_NODES("Regenerated nodes", "Preview", ""),
    PREVIEW_SKIPPED_BRANCHES("Skipped switch branches", "Preview", ""),
    PREVIEW_DISK_WRITES("Preview disk writes", "Preview", ""),
    PREVIEW_DISK_WRITES_SKIPPED("Skipped disk writes", "Preview", ""),
    PREVIEW_DRAFT_BUILDS("Draft preview builds", "Preview", ""),
    PREVIEW_COMMIT_BUILDS("Full-detail builds", "Preview", ""),

    // Scene & Reconciler
    SCENE_NODES("Scene nodes", "Scene", ""),
    RECONCILE_PASSES("Reconcile passes", "Scene", ""),
    RECONCILE_DIRTY_PASSES("Reconcile dirty passes", "Scene", ""),
    LIVE_PLACEMENTS("Live placements", "Scene", ""),
    LIVE_SECTIONS("Live sections", "Scene", "");

    public static final PerfCounter[] VALUES = values();
    public static final int COUNT = VALUES.length;

    public final String label;
    public final String category;
    public final String unit;

    PerfCounter(String label, String category, String unit) {
        this.label = label;
        this.category = category;
        this.unit = unit;
    }
}
