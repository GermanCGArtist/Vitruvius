package dev.vitruvius.perf;

/**
 * Fixed hot-path timing slots tracked with zero allocation in {@link PerfMonitor}.
 */
public enum PerfSlot {
    // Frame slots (render thread)
    RENDER_SYNC("Render: Sync & Upload", Group.FRAME, 0x4A9EFF),
    RENDER_PREP("Render: Prepare & Batch", Group.FRAME, 0x7CC4FA),
    RENDER_DRAW("Render: GPU Draw", Group.FRAME, 0x34D399),
    RENDER_SIGNS("Render: Sign Text", Group.FRAME, 0xFBBF24),
    RENDER_GIZMOS("Render: Gizmos & Overlays", Group.FRAME, 0xF472B6),
    RENDER_HEAVYMATICA("Render: Heavymatica", Group.FRAME, 0xFB923C),
    UI_EDITOR("UI: Editor ImGui", Group.FRAME, 0xA78BFA),
    UI_PERF("UI: Perf Monitor", Group.FRAME, 0x94A3B8),

    // Tick slots (client tick thread)
    TICK_RECONCILE("Tick: Reconciler", Group.TICK, 0x60A5FA),
    TICK_SESSION("Tick: Editor Session", Group.TICK, 0xC084FC),
    TICK_DIFF_SCAN("Tick: Diff Scan", Group.TICK, 0xF59E0B),
    TICK_DH_SYNC("Tick: DH Sync", Group.TICK, 0x2DD4BF);

    public enum Group {
        FRAME,
        TICK
    }

    public static final PerfSlot[] VALUES = values();
    public static final int COUNT = VALUES.length;

    public final String label;
    public final Group group;
    public final int rgbColor;

    PerfSlot(String label, Group group, int rgbColor) {
        this.label = label;
        this.group = group;
        this.rgbColor = rgbColor;
    }
}
