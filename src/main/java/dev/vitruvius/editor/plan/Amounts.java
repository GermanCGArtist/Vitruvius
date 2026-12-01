package dev.vitruvius.editor.plan;

/**
 * Item amounts the way builders count them: whole shulker boxes (27 slots), whole stacks, and the rest, for a given
 * stack size (64, 16 or 1). Pure.
 */
public final class Amounts {
    private Amounts() {}

    public static final int SHULKER_SLOTS = 27;

    /** {@code count} split into shulker boxes, stacks and single items. */
    public record Split(int shulkers, int stacks, int items) {
        /** "2 SB + 5 st + 12", leaving out the zero parts ("0" for nothing). */
        public String text() {
            StringBuilder sb = new StringBuilder();
            if (shulkers > 0) sb.append(shulkers).append(" SB");
            if (stacks > 0) sb.append(sb.isEmpty() ? "" : " + ").append(stacks).append(" st");
            if (items > 0 || sb.isEmpty()) sb.append(sb.isEmpty() ? "" : " + ").append(items);
            return sb.toString();
        }
    }

    public static Split split(long count, int stackSize) {
        int s = Math.max(1, stackSize);
        long perBox = (long) SHULKER_SLOTS * s;
        long c = Math.max(0, count);
        int boxes = (int) (c / perBox);
        long rest = c % perBox;
        return new Split(boxes, (int) (rest / s), (int) (rest % s));
    }

    /** Stacks needed, rounded up (a partly full stack takes a slot). */
    public static long stacks(long count, int stackSize) {
        int s = Math.max(1, stackSize);
        return (Math.max(0, count) + s - 1) / s;
    }

    /** Shulker boxes needed, rounded up. */
    public static double shulkersExact(long count, int stackSize) {
        return Math.max(0, count) / (double) (SHULKER_SLOTS * Math.max(1, stackSize));
    }

    public static long shulkersNeeded(long count, int stackSize) {
        long perBox = (long) SHULKER_SLOTS * Math.max(1, stackSize);
        return (Math.max(0, count) + perBox - 1) / perBox;
    }
}
