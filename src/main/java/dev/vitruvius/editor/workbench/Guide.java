package dev.vitruvius.editor.workbench;

import java.util.List;

/**
 * Something drawn over the model to explain it: a route line, an arrow, a label. Guides are never blocks: they are not placed,
 * baked or exported. Whole coordinates are block centres, as for curves.
 */
public record Guide(String id, Kind kind, List<Vec3d> points, Vec3d axis, double size, String label, int color, double width,
                    double opacity, boolean dashed, boolean flow, boolean closed, boolean xray, Origin source, Placement frame) {
    public enum Kind {
        LINE("Line"), ARROW("Arrow"), LABEL("Label"), MARKER("Marker"), BOX("Box"), RING("Ring"), DIMENSION("Dimension");
        public final String label;
        Kind(String label) { this.label = label; }
    }
    public Guide {
        points = List.copyOf(points);
        axis = axis == null || axis.length() < 1e-9 ? Vec3d.UP : axis;
        label = label == null ? "" : label;
        width = Double.isFinite(width) ? Math.clamp(width, .5, 16) : 2;
        opacity = Double.isFinite(opacity) ? Math.clamp(opacity, 0, 1) : 1;
        size = Double.isFinite(size) ? Math.max(0, size) : 1;
        frame = frame == null ? Placement.IDENTITY : frame;
    }
    Guide moved(Placement outer) {
        return new Guide(id, kind, points, axis, size, label, color, width, opacity, dashed, flow, closed, xray, source, frame.then(outer));
    }

    /** Settings of a Guide node. {@code spacing} puts an arrow head every so many blocks; 0 puts one at the end. */
    public static final class Spec implements Cloneable {
        public Kind kind = Kind.LINE;
        public String label = "";
        public int color = 0x4DF0A0;
        public double width = 2, opacity = .9, spacing;
        public boolean dashed, flow, xray = true, visible = true;
        public Spec copy() { try { return (Spec) clone(); } catch (CloneNotSupportedException e) { throw new AssertionError(e); } }
        void repair() { if (kind == null) kind = Kind.LINE; if (label == null) label = ""; }
    }
}
