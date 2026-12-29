package dev.vitruvius.editor.view;

/**
 * Pure-Java layout calculator for parameter folder headers with an optional inline {@code Reset} button.
 * Guarantees strictly disjoint hit targets so clicking Reset never toggles folder expansion and clicking
 * the header never triggers Reset.
 */
public final class FolderHeaderLayout {
    private FolderHeaderLayout() {}

    public enum Hit { NONE, HEADER, RESET }

    public record Rect(float x, float y, float w, float h) {
        public float right() { return x + w; }
        public float bottom() { return y + h; }
        public boolean contains(float px, float py) {
            return px >= x && px < right() && py >= y && py < bottom();
        }
        public boolean overlaps(Rect other) {
            if (other == null) return false;
            return x < other.right() && right() > other.x && y < other.bottom() && bottom() > other.y;
        }
    }

    public record Layout(Rect headerRect, Rect resetRect) {
        public Hit hitTest(float px, float py) {
            if (resetRect != null && resetRect.contains(px, py)) return Hit.RESET;
            if (headerRect.contains(px, py)) return Hit.HEADER;
            return Hit.NONE;
        }
    }

    public static Layout compute(float x, float y, float availW, float h, float resetW, float gap, boolean hasReset) {
        if (!hasReset) {
            return new Layout(new Rect(x, y, Math.max(0f, availW), h), null);
        }
        float rw = Math.min(Math.max(0f, resetW), Math.max(0f, availW));
        float hw = Math.max(0f, availW - rw - Math.max(0f, gap));
        return new Layout(new Rect(x, y, hw, h), new Rect(x + hw + Math.max(0f, gap), y, rw, h));
    }
}
