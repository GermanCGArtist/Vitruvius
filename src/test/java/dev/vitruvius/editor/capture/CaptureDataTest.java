package dev.vitruvius.editor.capture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Vec3i;

import java.util.List;
import org.junit.jupiter.api.Test;

class CaptureDataTest {
    private static Box box(int x0, int y0, int z0, int x1, int y1, int z1) {
        return new Box(new Vec3i(x0, y0, z0), new Vec3i(x1, y1, z1));
    }

    @Test
    void aNewCaptureHasOneBoxAndDefaults() {
        JsonObject d = CaptureData.create();
        assertEquals(List.of(box(0, 0, 0, 8, 6, 8)), CaptureData.boxes(d));
        assertTrue(CaptureData.bool(d, CaptureData.ENTITIES, false));
        assertEquals(CaptureData.SOURCE_WORLD, CaptureData.str(d, CaptureData.SOURCE, ""));
    }

    @Test
    void boxesRoundTripAndTheUnionCoversThemAll() {
        JsonObject d = CaptureData.withBoxes(CaptureData.create(), List.of(box(0, 0, 0, 2, 2, 2), box(-3, 1, 5, 1, 4, 9)));
        assertEquals(2, CaptureData.boxes(d).size());
        assertEquals(box(-3, 0, 0, 2, 4, 9), CaptureData.union(d));
        assertEquals(8 + 4 * 3 * 4, CaptureData.volume(d));
    }

    @Test
    void cornersInAnyOrderAndBrokenEntriesAreTolerated() {
        JsonObject d = new JsonObject();
        JsonArray arr = JsonParser.parseString("[[4,4,4,0,0,0],[1,2],\"x\",[0,0,0,0,5,5]]").getAsJsonArray();
        d.add(CaptureData.BOXES, arr);
        assertEquals(List.of(box(0, 0, 0, 4, 4, 4)), CaptureData.boxes(d), "flat boxes and junk are skipped");
    }

    @Test
    void withoutBoxesTheBoundsStillHaveVolume() {
        assertEquals(box(0, 0, 0, 1, 1, 1), CaptureData.union(new JsonObject()));
    }

    @Test
    void editsReturnCopiesAndTheLastBoxStays() {
        JsonObject d = CaptureData.create();
        JsonObject two = CaptureData.add(d, box(8, 0, 0, 10, 2, 2));
        assertEquals(1, CaptureData.boxes(d).size(), "the original is unchanged");
        assertEquals(2, CaptureData.boxes(two).size());
        JsonObject resized = CaptureData.resize(two, 1, box(8, 0, 0, 12, 2, 2));
        assertEquals(box(8, 0, 0, 12, 2, 2), CaptureData.boxes(resized).get(1));
        assertEquals(1, CaptureData.boxes(CaptureData.remove(two, 0)).size());
        assertNull(CaptureData.remove(d, 0), "the last box cannot be deleted");
        assertNull(CaptureData.resize(d, 5, box(0, 0, 0, 1, 1, 1)));
    }

    @Test
    void theTypeUsesTheUnionAsBoundsAndOffersEveryBoxInEditMode() {
        CaptureType t = new CaptureType();
        JsonObject d = CaptureData.add(CaptureData.create(), box(-2, 0, 0, 0, 1, 1));
        assertEquals(box(-2, 0, 0, 8, 6, 8), t.bounds(d));
        assertEquals(2, t.editBoxes(d).size());
        assertEquals(Vec3i.ZERO, t.addBox(d, 0, box(0, 6, 0, 1, 7, 1)).shift());
        assertNull(t.removeBox(CaptureData.create(), 0));
    }
}
