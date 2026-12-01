package dev.vitruvius.editor.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class CommandSearchTest {
    private static CommandSearch.Entry e(String label) {
        return new CommandSearch.Entry(label, "View", "", () -> {});
    }

    private final List<CommandSearch.Entry> all = List.of(e("Front order: Send to back"), e("Frame selected"), e("Frame everything"),
            e("Front view (looking north)"), e("Mirror X"), e("Move to folder menu"));

    @Test
    void wordPrefixesInOrderFindTheCommand() {
        assertEquals("Frame everything", CommandSearch.rank("fr ev", all, 5).get(0).label());
        assertEquals("Front view (looking north)", CommandSearch.rank("front view", all, 5).get(0).label());
    }

    @Test
    void aPrefixBeatsLettersSpreadOut() {
        assertEquals("Mirror X", CommandSearch.rank("mir", all, 5).get(0).label());
        assertTrue(CommandSearch.score("mir", "Mirror X") > CommandSearch.score("mir", "Move to folder menu (mirror)"));
    }

    @Test
    void noMatchIsLeftOut() {
        assertTrue(CommandSearch.rank("zzz", all, 5).isEmpty());
        assertTrue(CommandSearch.score("qx", "Frame selected") < 0);
    }

    @Test
    void anEmptyQueryKeepsTheOrderAndTheLimit() {
        List<CommandSearch.Entry> r = CommandSearch.rank("", all, 3);
        assertEquals(3, r.size());
        assertEquals(all.get(0), r.get(0));
    }

    @Test
    void caseDoesNotMatter() {
        assertEquals(CommandSearch.score("FRAME", "frame selected"), CommandSearch.score("frame", "Frame Selected"));
    }
}
