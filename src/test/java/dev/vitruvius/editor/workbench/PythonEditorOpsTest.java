package dev.vitruvius.editor.workbench;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PythonEditorOpsTest {
    @Test void newlineIndentPreservesAndExtendsColonBlocks() {
        String src = "for x in range(4):";
        var res = PythonEditorOps.newlineIndent(src, src.length());
        assertEquals("for x in range(4):\n    ", res.text());
        assertEquals(res.text().length(), res.cursor());

        String withComment = "    if x > 0: # positive";
        var res2 = PythonEditorOps.newlineIndent(withComment, withComment.length());
        assertEquals("    if x > 0: # positive\n        ", res2.text());
    }

    @Test void tabAndShiftTabIndentBlockLines() {
        String src = "a = 1\nb = 2\nc = 3";
        var ind = PythonEditorOps.indentLines(src, 2, 8, false);
        assertEquals("    a = 1\n    b = 2\nc = 3", ind.text());
        var ded = PythonEditorOps.indentLines(ind.text(), ind.selStart(), ind.selEnd(), true);
        assertEquals(src, ded.text());

        // Single cursor Tab snaps to next 4-space stop
        var single = PythonEditorOps.indentLines("  x", 3, 3, false);
        assertEquals("  x ", single.text());
    }

    @Test void toggleCommentsHandlesMixedIndentsAndUncomments() {
        String src = "    a = 1\n    b = 2";
        var commented = PythonEditorOps.toggleComments(src, 4, src.length());
        assertEquals("    # a = 1\n    # b = 2", commented.text());
        var uncommented = PythonEditorOps.toggleComments(commented.text(), 4, commented.text().length());
        assertEquals(src, uncommented.text());
    }

    @Test void duplicateAndMoveLinesUpAndDown() {
        String src = "one\ntwo\nthree";
        var dup = PythonEditorOps.duplicateSelectionOrLine(src, 5, 5);
        assertEquals("one\ntwo\ntwo\nthree", dup.text());

        var up = PythonEditorOps.moveLines(src, 5, 5, -1);
        assertEquals("two\none\nthree", up.text());
        var down = PythonEditorOps.moveLines(up.text(), up.selStart(), up.selEnd(), 1);
        assertEquals(src, down.text());
    }

    @Test void smartBackspaceAutoCloseFindReplaceAndUtf8Offsets() {
        var pair = PythonEditorOps.smartBackspace("geo.set()", 8);
        assertNotNull(pair);
        assertEquals("geo.set", pair.text());
        assertEquals(7, pair.cursor());

        var tabBack = PythonEditorOps.smartBackspace("        x", 8);
        assertNotNull(tabBack);
        assertEquals("    x", tabBack.text());
        assertEquals(4, tabBack.cursor());

        var close = PythonEditorOps.autoClose("geo.set", 7, '(');
        assertNotNull(close);
        assertEquals("()", close.insert());
        assertEquals(1, close.cursorAdvance());

        assertEquals(2, PythonEditorOps.findMatches("foo FOO foo", "foo", true).size());
        assertEquals(3, PythonEditorOps.findMatches("foo FOO foo", "foo", false).size());
        assertEquals("bar FOO bar", PythonEditorOps.replaceAll("foo FOO foo", "foo", "bar", true));

        assertEquals(14, PythonEditorOps.extractErrorLine("Line 14: name 'x' is not defined"));

        String unicode = "# café\nx = 1";
        int charIdx = unicode.indexOf("x = 1");
        int byteIdx = PythonEditorOps.charToUtf8ByteIndex(unicode, charIdx);
        assertEquals(charIdx + 1, byteIdx); // 'é' is 2 UTF-8 bytes
        assertEquals(charIdx, PythonEditorOps.utf8ByteToCharIndex(unicode, byteIdx));
    }
}
