package dev.vitruvius.editor.workbench;

import java.util.*;
import static dev.vitruvius.editor.workbench.AlignmentData.SegmentMode.*;

public final class AlignmentData {
    /**
     * Construction mode per station.
     * {@code TRENCH} is retained for legacy scenes and behaves like {@code OPEN_CUTTING} unless explicitly migrated
     * to {@code RETAINED_TRENCH}.
     */
    public enum SegmentMode {
        AUTO,
        AT_GRADE,
        EMBANKMENT,
        BRIDGE,
        TRENCH,
        LOW_TUNNEL,
        DEEP_TUNNEL,
        OPEN_CUTTING,
        RETAINED_TRENCH;

        public boolean isTunnel() { return this == LOW_TUNNEL || this == DEEP_TUNNEL; }
        public boolean isOpenCut() { return this == TRENCH || this == OPEN_CUTTING || this == RETAINED_TRENCH; }
        public boolean isElevated() { return this == EMBANKMENT || this == BRIDGE; }

        /** Effective mode when migrating legacy {@code TRENCH} explicitly. */
        public SegmentMode migrated(boolean trenchAsRetained) {
            return this == TRENCH ? (trenchAsRetained ? RETAINED_TRENCH : OPEN_CUTTING) : this;
        }
    }

    public enum GradeMode { FULL_BLOCK_STEP, SLAB_RAMP }
    public enum Transition { NONE, ABUTMENT, PORTAL, RETAINING_END }
    public enum BaseMode { SOLID_TERRAIN_LAKEBED, FIXED_WORLD_Y, RELATIVE_DEPTH }

    /**
     * Engine-level classification thresholds. Note that specific HDAs (such as CloverFlex) define their own
     * defaults (e.g. Tunnel_Depth=17, Deep_Tunnel_Depth=25) independently of these engine defaults.
     */
    public record Thresholds(int trench, int low, int deep, int fill, int bridge, int minRunLength) {
        public Thresholds() { this(1, 8, 16, 1, 10, 8); }

        public boolean validOrdering() {
            return trench >= 0 && trench <= low && low <= deep && fill >= 0 && fill <= bridge && minRunLength >= 1;
        }

        public String validationError() {
            if (trench < 0 || fill < 0) return "Thresholds must be non-negative";
            if (trench > low) return "Trench depth (" + trench + ") must be <= cut-and-cover depth (" + low + ")";
            if (low > deep) return "Cut-and-cover depth (" + low + ") must be <= deep tunnel depth (" + deep + ")";
            if (fill > bridge) return "Embankment fill (" + fill + ") must be <= bridge height (" + bridge + ")";
            if (minRunLength < 1) return "Minimum run length must be >= 1";
            return null;
        }
    }

    /** Embankment / dam base extension controls (hollow shell down to solid bed or explicit datum). */
    public record EmbankmentSettings(
            BaseMode baseMode,
            int fixedWorldY,
            int relativeDepth,
            int extraDownward,
            int embedDepth,
            int maxDepth,
            int toeWidth,
            double sideSlope
    ) {
        public EmbankmentSettings() {
            this(BaseMode.SOLID_TERRAIN_LAKEBED, 0, 10, 0, 1, 64, 1, 1.0);
        }
        public EmbankmentSettings {
            baseMode = baseMode == null ? BaseMode.SOLID_TERRAIN_LAKEBED : baseMode;
            relativeDepth = Math.max(0, relativeDepth);
            extraDownward = Math.max(0, extraDownward);
            embedDepth = Math.max(0, embedDepth);
            maxDepth = Math.max(1, maxDepth);
            toeWidth = Math.max(0, toeWidth);
            sideSlope = Double.isFinite(sideSlope) && sideSlope > 0 ? Math.min(8.0, sideSlope) : 1.0;
        }
    }

    public record SegmentOverride(int start, int end, SegmentMode mode, String styleVariant, int deckYOffset) {}

    public record Settings(int gradeRun, GradeMode gradeMode, Thresholds thresholds,
                           List<SegmentOverride> overrides, int chunkSize) {
        public Settings() { this(8, GradeMode.FULL_BLOCK_STEP, new Thresholds(), List.of(), 96); }
        public Settings {
            overrides = overrides == null ? List.of() : List.copyOf(overrides);
            thresholds = Objects.requireNonNullElseGet(thresholds, Thresholds::new);
            gradeRun = Math.max(1, gradeRun);
            chunkSize = chunkSize <= 0 ? 96 : Math.clamp(Math.round(chunkSize / 8f), 1, 512) * 8;
        }
    }

    public record StationSample(int index, int x, int z, int deckY, int dx, int dz, SegmentMode mode,
                                boolean manual, String style, boolean half) {}
    public record Zone(int start, int end, SegmentMode mode, Transition transition) {}

    public static SegmentMode classify(int y, TerrainProfile.Stats s, Thresholds t) {
        if (s.maxWater() != TerrainProfile.NONE) return BRIDGE;
        if (s.maxSolid() == TerrainProfile.NONE) return AT_GRADE;
        int cut = s.maxSolid() - y;
        return cut >= t.deep ? DEEP_TUNNEL
                : cut >= t.low ? LOW_TUNNEL
                : cut >= t.trench ? TRENCH
                : -cut >= t.bridge ? BRIDGE
                : -cut >= t.fill ? EMBANKMENT
                : AT_GRADE;
    }

    /** Inclusive cover classification against explicit fallback datum when terrain is unknown. */
    public static SegmentMode classifyWithFallback(int localDeckY, TerrainProfile.Stats s, Integer fallbackLocalY, Thresholds t) {
        if (s != null && s.loaded() > 0 && s.maxSolid() != TerrainProfile.NONE) {
            return classify(localDeckY, s, t);
        }
        if (s != null && s.maxWater() != TerrainProfile.NONE) return BRIDGE;
        if (fallbackLocalY == null) return AT_GRADE;
        int cut = fallbackLocalY - localDeckY;
        return cut >= t.deep ? DEEP_TUNNEL
                : cut >= t.low ? LOW_TUNNEL
                : cut >= t.trench ? TRENCH
                : -cut >= t.bridge ? BRIDGE
                : -cut >= t.fill ? EMBANKMENT
                : AT_GRADE;
    }

    public static Transition transitionBetween(SegmentMode prev, SegmentMode next) {
        if (prev == next) return Transition.NONE;
        if (prev == null) prev = AT_GRADE;
        if (next == null) next = AT_GRADE;
        if (prev.isTunnel() != next.isTunnel()) return Transition.PORTAL;
        if ((prev == BRIDGE) != (next == BRIDGE)) return Transition.ABUTMENT;
        if ((prev == RETAINED_TRENCH) != (next == RETAINED_TRENCH)) return Transition.RETAINING_END;
        return Transition.NONE;
    }

    public static List<StationSample> stations(Curve curve, TerrainProfile terrain, Settings cfg) {
        if (!curve.isOrthogonal()) throw new IllegalArgumentException("Route must follow X or Z");
        var out = new ArrayList<StationSample>();
        for (int i = 0; i < curve.segments(); i++) {
            var a = curve.points().get(i).toVec3i();
            var b = curve.end(i).toVec3i();
            int dx = Integer.compare(b.x(), a.x()), dz = Integer.compare(b.z(), a.z());
            long length = Math.abs((long) b.x() - a.x()) + Math.abs((long) b.z() - a.z());
            if (length + out.size() > 1_000_000) throw new IllegalArgumentException("Route too long");
            if (length == 0) continue;
            for (int d = 0; d < length || d == length && !curve.closed() && i == curve.segments() - 1; d++) {
                int n = out.size(), x = a.x() + dx * d, z = a.z() + dz * d;
                int rise = b.y() - a.y();
                double step = Math.min(Math.abs(rise), d * Math.max(1d / cfg.gradeRun, Math.abs(rise) / (double) length));
                double height = a.y() + Integer.signum(rise) * step;
                int y = a.y() + Integer.signum(rise) * (int) Math.floor(step + 1e-8);
                boolean half = cfg.gradeMode == GradeMode.SLAB_RAMP && Math.abs(height - y) >= 0.5;
                SegmentOverride manual = null;
                for (var o : cfg.overrides) if (n >= o.start && n <= o.end) manual = o;
                if (manual != null) y += manual.deckYOffset;
                SegmentMode mode = manual == null ? AUTO : manual.mode;
                if (mode == AUTO && terrain != null) {
                    int r = terrain.swathHalfWidth();
                    mode = classify(y, terrain.stats(x - r * dz, z - r * dx, x + r * dz, z + r * dx), cfg.thresholds);
                }
                out.add(new StationSample(n, x, z, y, dx, dz, mode == AUTO ? AT_GRADE : mode, manual != null,
                        manual == null ? "" : manual.styleVariant, half));
            }
        }
        for (int i = 0; i < out.size(); ) {
            var a = out.get(i);
            int k = i + 1;
            while (k < out.size() && out.get(k).mode == a.mode && !out.get(k).manual) k++;
            if (!a.manual && a.mode != BRIDGE && k - i < cfg.thresholds.minRunLength && (i > 0 || k < out.size())) {
                var mode = out.get(i > 0 ? i - 1 : k).mode;
                for (int p = i; p < k; p++) {
                    var s = out.get(p);
                    out.set(p, new StationSample(p, s.x, s.z, s.deckY, s.dx, s.dz, mode, false, s.style, s.half));
                }
            }
            i = k;
        }
        return List.copyOf(out);
    }

    public static List<Zone> zones(List<StationSample> stations) {
        var zones = new ArrayList<Zone>();
        SegmentMode prev = AT_GRADE;
        for (int i = 0; i < stations.size(); ) {
            var s = stations.get(i);
            int k = i + 1;
            while (k < stations.size() && stations.get(k).mode == s.mode) k++;
            var tr = transitionBetween(prev, s.mode);
            zones.add(new Zone(s.index, stations.get(k - 1).index, s.mode, tr));
            prev = s.mode;
            i = k;
        }
        return zones;
    }
}
