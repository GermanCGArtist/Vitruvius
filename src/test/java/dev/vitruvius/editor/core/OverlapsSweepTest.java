package dev.vitruvius.editor.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The sweep in {@link Overlaps#find} gives exactly what comparing every pair gave, in the same order. */
class OverlapsSweepTest {
    /** The old search: every pair. */
    private static List<Overlaps.Overlap> everyPair(List<Overlaps.Item> items) {
        List<Overlaps.Item> in = new ArrayList<>();
        for (Overlaps.Item it : items) if (it.counts()) in.add(it);
        List<Overlaps.Overlap> out = new ArrayList<>();
        for (int i = 0; i < in.size(); i++) {
            for (int j = i + 1; j < in.size(); j++) {
                Overlaps.Item a = in.get(i), b = in.get(j);
                if (a.id().equals(b.id())) continue;
                boolean aWins = FrontOrder.compare(a.front(), a.id(), b.front(), b.id()) < 0;
                Overlaps.Item win = aWins ? a : b, lose = aWins ? b : a;
                for (Box ba : a.boxes()) {
                    for (Box bb : b.boxes()) {
                        Optional<Box> x = ba.intersect(bb);
                        x.ifPresent(v -> out.add(new Overlaps.Overlap(v, lose.id(), win.id())));
                    }
                }
            }
        }
        return out;
    }

    private static Box box(Random r, int span) {
        int x = r.nextInt(span), y = r.nextInt(20), z = r.nextInt(span);
        return new Box(new Vec3i(x, y, z), new Vec3i(x + 1 + r.nextInt(12), y + 1 + r.nextInt(6), z + 1 + r.nextInt(12)));
    }

    @Test
    void randomScenesGiveTheSameOverlapsInTheSameOrder() {
        Random r = new Random(20261201);
        for (int round = 0; round < 40; round++) {
            List<Overlaps.Item> items = new ArrayList<>();
            int n = 5 + r.nextInt(120), span = 20 + r.nextInt(200);
            for (int i = 0; i < n; i++) {
                List<Box> boxes = new ArrayList<>();
                int cells = 1 + r.nextInt(3);
                for (int c = 0; c < cells; c++) boxes.add(box(r, span));
                items.add(new Overlaps.Item(new UUID(round, i), r.nextInt(4), r.nextInt(10) != 0, boxes));
            }
            assertEquals(everyPair(items), Overlaps.find(items), "round " + round);
        }
    }

    @Test
    void nothingAndOne() {
        assertEquals(List.of(), Overlaps.find(List.of()));
        assertEquals(List.of(), Overlaps.find(List.of(new Overlaps.Item(new UUID(0, 1), 0, true, List.of(new Box(Vec3i.ZERO, new Vec3i(2, 2, 2)))))));
    }
}
