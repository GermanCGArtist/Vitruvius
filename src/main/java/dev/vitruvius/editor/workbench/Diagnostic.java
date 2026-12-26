package dev.vitruvius.editor.workbench;

import java.util.List;

/**
 * One finding about a procedural asset: what is wrong, exactly where, and what to do about it. A diagnostic is data, not an
 * exception: the geometry around it stays visible and editable. Runtime failures keep using {@link GraphEvaluator.NodeError}.
 */
public record Diagnostic(String id, Severity severity, String title, String message, Origin source, Origin curve,
                         List<Integer> points, List<Integer> pointIds, List<Integer> segments, List<Vec3d> positions,
                         List<Vec3d> bounds, String suggestion, List<Fix> fixes, boolean blocks, Placement frame) {
    /** INFO and WARNING never block placement by themselves; ERROR does unless its author says otherwise. */
    public enum Severity { INFO, WARNING, ERROR }

    /** A correction the editor knows how to make. A script names one of these; it cannot bring its own code. */
    public enum FixKind {
        REMOVE_POINT, SNAP_TO_GRID, MATCH_ELEVATION, INSERT_CORNER, EXTEND_SEGMENT, REMOVE_COLLINEAR, REMOVE_RETRACE, MOVE_SHAFT, SET_PARAMETER
    }
    /**
     * {@code pointIds} are the control points it works on (a segment is named by both ends); {@code amount} is blocks for
     * EXTEND_SEGMENT, grid size for SNAP_TO_GRID and the value for SET_PARAMETER, whose {@code parameter} is a binding path.
     */
    public record Fix(FixKind kind, String label, List<Integer> pointIds, double amount, String parameter) {
        public Fix { pointIds = List.copyOf(pointIds); }
    }

    public Diagnostic {
        points = List.copyOf(points); pointIds = List.copyOf(pointIds); segments = List.copyOf(segments);
        positions = List.copyOf(positions); bounds = bounds == null ? List.of() : List.copyOf(bounds); fixes = List.copyOf(fixes);
        frame = frame == null ? Placement.IDENTITY : frame;
        suggestion = suggestion == null ? "" : suggestion;
        message = message == null ? "" : message;
    }

    /** The same finding is reported once, however many branches of the graph it arrives through. */
    record Key(Origin source, String id) {}
    Key key() { return new Key(source, id); }

    public Diagnostic moved(Placement outer) {
        return new Diagnostic(id, severity, title, message, source, curve, points, pointIds, segments, positions, bounds, suggestion, fixes, blocks, frame.then(outer));
    }
    public Diagnostic blocking(boolean value) {
        return new Diagnostic(id, severity, title, message, source, curve, points, pointIds, segments, positions, bounds, suggestion, fixes, value, frame);
    }
    /** Title, explanation and suggestion as one line of text. */
    public String text() {
        StringBuilder s = new StringBuilder(title);
        if (!message.isBlank()) s.append(s.toString().endsWith(".") ? " " : ". ").append(message);
        if (!suggestion.isBlank()) s.append(s.toString().endsWith(".") ? " " : ". ").append(suggestion);
        return s.toString();
    }

    /** Every finding as text, one per line: severity, where it was found, what and why; for the command line and MCP. */
    static List<String> lines(GraphEvaluator.Geometry geometry, AssemblyGraph root) {
        return geometry.notes.diagnostics.stream().map(d -> {
            var node = d.source() == null ? null : d.source().find(root);
            return d.severity() + (d.blocks() ? " (blocks placement)" : "") + (node == null ? "" : " at " + node.name)
                    + (d.points().isEmpty() ? "" : ", points " + d.points()) + ": " + d.text();
        }).toList();
    }

    /** Why {@code geometry} may not be placed, baked or exported, or null when it may. */
    public static String blockReason(GraphEvaluator.Geometry geometry) {
        var blocking = geometry.notes.diagnostics.stream().filter(Diagnostic::blocks).toList();
        if (blocking.isEmpty()) return null;
        return (blocking.size() == 1 ? "1 blocking problem: " : blocking.size() + " blocking problems, first: ") + blocking.getFirst().text();
    }
}
