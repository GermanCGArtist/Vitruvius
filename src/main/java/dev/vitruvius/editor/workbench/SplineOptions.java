package dev.vitruvius.editor.workbench;

import java.util.EnumSet;
import java.util.Set;

/**
 * How a curve may be edited in the viewport: routing, snapping and which tools an asset allows. A Curve node carries its own
 * settings; a curve handle declared by a node or a script may replace them for the asset it belongs to.
 */
public record SplineOptions(Routing routing, Diagonal diagonal, double snap, int targets, int allowed, int shown,
                            boolean preserveElevation, Set<SplineType> types) {
    public enum SplineType {
        POLYLINE("Polyline"), ORTHOGONAL("Orthogonal polyline"), BEZIER("Bezier"), CATMULL_ROM("Catmull-Rom");
        public final String label;
        SplineType(String label) { this.label = label; }
    }
    public enum Routing {
        FREE("Free"), GRID("Grid"), HORIZONTAL("Horizontal"), ORTHOGONAL("Orthogonal (level)"), ORTHOGONAL_3D("Orthogonal 3D");
        public final String label;
        Routing(String label) { this.label = label; }
        /** Segments must run along one axis. */
        public boolean orthogonal() { return this == ORTHOGONAL || this == ORTHOGONAL_3D; }
        /** Points stay at the height they have. */
        public boolean level() { return this == HORIZONTAL || this == ORTHOGONAL; }
        /** Points must lie on the snapping grid. */
        public boolean grid() { return this != FREE; }
    }
    /** What happens when a move would make a segment diagonal while the routing is orthogonal. */
    public enum Diagonal {
        STRICT("Strict: refuse the move"), PRESERVE("Preserve neighbours: move them along"),
        BEND("Insert a bend"), WARN("Warn only");
        public final String label;
        Diagonal(String label) { this.label = label; }
    }
    /** What a dragged point is drawn to. */
    public enum Snap {
        GRID("Block grid (centres)"), CORNER("Block corners"), HALF("Half blocks"), FACE("Block faces"), POINT("Curve points"),
        MIDPOINT("Segment midpoints"), SEGMENT("Closest point on a segment"), GUIDE("Guide intersections"), CONNECTION("Connections");
        public final String label;
        Snap(String label) { this.label = label; }
        public int bit() { return 1 << ordinal(); }
    }
    public enum Allow {
        EXTRUDE, MOVE, INSERT, DELETE, SEGMENT;
        public int bit() { return 1 << ordinal(); }
    }
    public enum Show {
        POINTS, NUMBERS, COORDINATES, LENGTHS, DIRECTIONS, GIZMO, XRAY;
        public int bit() { return 1 << ordinal(); }
    }

    public static final int ALL_ALLOWED = (1 << Allow.values().length) - 1;
    public static final int DEFAULT_SHOWN = Show.POINTS.bit() | Show.NUMBERS.bit() | Show.LENGTHS.bit() | Show.DIRECTIONS.bit() | Show.GIZMO.bit() | Show.XRAY.bit();
    public static final int DEFAULT_TARGETS = Snap.GRID.bit() | Snap.POINT.bit() | Snap.CONNECTION.bit();
    public static final SplineOptions DEFAULT = new SplineOptions(Routing.GRID, Diagonal.WARN, 1, DEFAULT_TARGETS, ALL_ALLOWED,
            DEFAULT_SHOWN, true, EnumSet.allOf(SplineType.class));

    public SplineOptions {
        routing = routing == null ? Routing.GRID : routing;
        diagonal = diagonal == null ? Diagonal.WARN : diagonal;
        snap = Double.isFinite(snap) ? Math.clamp(snap, 0, 256) : 1;
        types = types == null || types.isEmpty() ? EnumSet.allOf(SplineType.class) : Set.copyOf(types);
    }

    public boolean allows(Allow what) { return (allowed & what.bit()) != 0; }
    public boolean shows(Show what) { return (shown & what.bit()) != 0; }
    public boolean snapsTo(Snap what) { return (targets & what.bit()) != 0; }

    static String refusal(Allow what) {
        return switch (what) {
            case EXTRUDE -> "This asset does not allow extending its curve";
            case MOVE -> "This asset does not allow moving curve points";
            case INSERT -> "This asset does not allow inserting curve points";
            case DELETE -> "This asset does not allow deleting curve points";
            case SEGMENT -> "This asset does not allow editing segments";
        };
    }
}
