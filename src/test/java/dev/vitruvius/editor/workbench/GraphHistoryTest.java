package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import org.junit.jupiter.api.Test;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static org.junit.jupiter.api.Assertions.*;

class GraphHistoryTest {
    private static String json(AssemblyGraph g) { return AssemblyGraph.JSON.toJson(g); }

    @Test void undoAndRedoWalkThroughEditsAndReuseUntouchedNodes() {
        var g = AssemblyGraph.shelf();
        var h = new GraphHistory(); h.reset(g);
        String start = json(g);
        Node gap = g.nodes.stream().filter(n->n.name.equals("Clear gap")).findFirst().orElseThrow();
        gap.value = 4;
        assertTrue(h.commit(g));
        String afterValue = json(g);
        Node extra = g.add(Op.NUMBER,"Extra");
        assertTrue(h.commit(g));
        String afterAdd = json(g);
        assertFalse(h.commit(g),"no change, no step");
        assertEquals(2,h.size());

        var undone = h.undo(g);
        assertEquals(afterValue,json(undone));
        assertSame(g.nodes.getFirst(),undone.nodes.getFirst(),"unchanged nodes are not copied");
        var first = h.undo(undone);
        assertEquals(start,json(first));
        assertNull(h.undo(first));
        var redone = h.redo(h.redo(first));
        assertEquals(afterAdd,json(redone));
        assertTrue(redone.nodes.stream().anyMatch(n->n.id.equals(extra.id)));
        assertNull(h.redo(redone));
    }

    @Test void consecutiveMovesHaveIndependentUndoSteps() {
        var g = AssemblyGraph.shelf();
        var h = new GraphHistory();
        h.reset(g);
        String start = json(g);
        Node a = g.nodes.getFirst(), b = g.nodes.getLast();
        a.canvasX += 50;
        assertTrue(h.commitMove(g, java.util.Set.of(a.id)));
        String first = json(g);
        b.canvasY -= 30;
        assertTrue(h.commitMove(g, java.util.Set.of(b.id)));
        assertFalse(h.commit(g));
        var undone = h.undo(g);
        assertEquals(first, json(undone));
        assertEquals(start, json(h.undo(undone)));
    }

    @Test void driftBecomesOneStepAndNewChangesDropRedo() {
        var g = AssemblyGraph.shelf();
        var h = new GraphHistory(); h.reset(g);
        String start = json(g);
        Node paint = g.nodes.stream().filter(n->n.op==Op.EDIT).findFirst().orElseThrow();
        for (int i = 0; i < 5; i++) paint.edits.add(new Stroke(new Vec3i(i,0,0),"minecraft:stone"));   // a paint drag
        var back = h.undo(g);
        assertEquals(start,json(back));
        assertTrue(h.canRedo());
        back.nodes.getFirst().canvasX += 10;
        assertNull(h.redo(back),"a fresh change replaces the redo branch");
        assertFalse(h.canRedo());
    }

    @Test void removalReorderNestedChangesAndBoxesRoundTrip() {
        var g = AssemblyGraph.shelf();
        g.boxes.add(new NetworkBox("Rows",0,0,100,100));
        var h = new GraphHistory(); h.reset(g);
        String start = json(g);
        Node row = g.nodes.stream().filter(n->n.assembly!=null).findFirst().orElseThrow();
        row.assembly.nodes.stream().filter(n->n.op==Op.ARRAY).findFirst().orElseThrow().count = 9;
        g.nodes.removeIf(n->n.op==Op.BOUNDS);
        java.util.Collections.reverse(g.nodes);
        g.boxes.clear();
        h.commit(g);
        String changed = json(g);
        var back = h.undo(g);
        assertEquals(start,json(back));
        back.validate();
        assertEquals(changed,json(h.redo(back)));
    }

    @Test void revertDropsAFailedEdit() {
        var g = AssemblyGraph.shelf();
        var h = new GraphHistory(); h.reset(g);
        String start = json(g);
        g.nodes.getFirst().name = "half done";
        g.add(Op.NUMBER,"Orphan");
        assertEquals(start,json(h.revert(g)));
        assertEquals(0,h.size());
    }

    @Test void historyKeepsAtMostSixtySteps() {
        var g = new AssemblyGraph();
        g.output = g.add(Op.OUTPUT,"Output").id;
        var n = g.add(Op.NUMBER,"N");
        var h = new GraphHistory(); h.reset(g);
        for (int i = 0; i < 100; i++) { n.value = i; h.commit(g); }
        assertEquals(GraphHistory.DEPTH,h.size());
    }
}
