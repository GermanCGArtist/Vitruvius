package dev.vitruvius.editor.core;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Overlaps between owners (an object or a top-level assembly). Each owner brings its world boxes (one per array
 * cell, or per part). Where boxes of two different owners share blocks, the one behind in the front order loses
 * the shared part. ExternalNodes and wire objects never take part ({@code counts} is false for them).
 */
public final class Overlaps {
    private Overlaps() {}

    /** One owner: id, front number, whether it takes part, and its world boxes. */
    public record Item(UUID id, int front, boolean counts, List<Box> boxes) {
        public Item {
            boxes = List.copyOf(boxes);
        }

        /** An item for a node: it counts when it is a schematic object that is not wire, or an assembly. */
        public static Item of(Node owner, List<Box> boxes) {
            int front = owner instanceof HasFront f ? f.front() : 0;
            boolean counts = (owner instanceof ObjectNode o && !o.wire()) || owner instanceof AssemblyNode;
            return new Item(owner.id(), front, counts, boxes);
        }
    }

    /** The shared {@code box}; {@code loser} is trimmed there, {@code winner} keeps it. */
    public record Overlap(Box box, UUID loser, UUID winner) {}

    /** All overlaps, in the order of the items (pairs a then b), and within a pair in the order of the boxes. */
    public static List<Overlap> find(List<Item> items) {
        List<Item> in = new ArrayList<>();
        for (Item it : items) if (it.counts()) in.add(it);
        // sweep along X: only items whose X ranges meet are compared (it was every pair, 720 000 of them for 1200
        // objects ten times a second); the pairs are then put back in the order the full loop made them
        int n = in.size();
        Box[] u = new Box[n];
        Integer[] byX = new Integer[n];
        for (int i = 0; i < n; i++) {
            Box acc = null;
            for (Box b : in.get(i).boxes()) acc = acc == null ? b : acc.union(b);
            u[i] = acc;
            byX[i] = i;
        }
        java.util.Arrays.sort(byX, (p, q) -> Integer.compare(u[p] == null ? Integer.MAX_VALUE : u[p].min().x(), u[q] == null ? Integer.MAX_VALUE : u[q].min().x()));
        List<long[]> pairs = new ArrayList<>();
        for (int k = 0; k < n; k++) {
            int p = byX[k];
            if (u[p] == null) continue;
            for (int m = k + 1; m < n; m++) {
                int q = byX[m];
                if (u[q] == null || u[q].min().x() >= u[p].maxExclusive().x()) break;
                if (u[p].intersect(u[q]).isEmpty()) continue;
                pairs.add(new long[] {Math.min(p, q), Math.max(p, q)});
            }
        }
        pairs.sort((x, y) -> x[0] != y[0] ? Long.compare(x[0], y[0]) : Long.compare(x[1], y[1]));
        List<Overlap> out = new ArrayList<>();
        for (long[] pr : pairs) {
            Item a = in.get((int) pr[0]), b = in.get((int) pr[1]);
            if (a.id().equals(b.id())) continue;
            boolean aWins = FrontOrder.compare(a.front(), a.id(), b.front(), b.id()) < 0;
            Item win = aWins ? a : b, lose = aWins ? b : a;
            for (Box ba : a.boxes()) {
                for (Box bb : b.boxes()) {
                    ba.intersect(bb).ifPresent(x -> out.add(new Overlap(x, lose.id(), win.id())));
                }
            }
        }
        return out;
    }
}
