package dev.vitruvius.editor.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlanTest {
    @Test
    void amountsSplitIntoShulkerBoxesStacksAndItems() {
        assertEquals(new Amounts.Split(0, 0, 0), Amounts.split(0, 64));
        assertEquals(new Amounts.Split(1, 0, 0), Amounts.split(27 * 64, 64));
        assertEquals(new Amounts.Split(2, 5, 12), Amounts.split(2 * 27 * 64 + 5 * 64 + 12, 64));
        assertEquals(new Amounts.Split(0, 3, 4), Amounts.split(52, 16), "ender pearls stack to 16");
        assertEquals(new Amounts.Split(1, 3, 0), Amounts.split(30, 1), "beds do not stack: one item a slot");
        assertEquals("2 SB + 5 st + 12", Amounts.split(2 * 27 * 64 + 5 * 64 + 12, 64).text());
        assertEquals("3 st", Amounts.split(192, 64).text());
        assertEquals("0", Amounts.split(0, 64).text());
    }

    @Test
    void neededStacksAndBoxesRoundUp() {
        assertEquals(2, Amounts.stacks(65, 64));
        assertEquals(1, Amounts.shulkersNeeded(1, 64));
        assertEquals(2, Amounts.shulkersNeeded(27 * 64 + 1, 64));
        assertEquals(0.5, Amounts.shulkersExact(27 * 32, 64), 1e-9);
        assertEquals(0, Amounts.stacks(-5, 64));
    }

    private static Map<String, String> unzip(Path f) throws Exception {
        Map<String, String> out = new HashMap<>();
        try (ZipFile z = new ZipFile(f.toFile())) {
            var en = z.entries();
            while (en.hasMoreElements()) {
                var e = en.nextElement();
                out.put(e.getName(), new String(z.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return out;
    }

    @Test
    void theWorkbookHasTheRowsTicksAndFormatting(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("out").resolve("Castle requirements.xlsx");
        XlsxWriter.write(f, "Requirements: Castle <east>", "note & more", List.of(
                new XlsxWriter.Row("Stone Bricks", 4000, 3500, 64, 200, false),
                new XlsxWriter.Row("Oak Door", 10, 4, 64, 0, true, 2, 1, 6)));
        Map<String, String> parts = unzip(f);
        assertTrue(parts.keySet().containsAll(List.of("[Content_Types].xml", "_rels/.rels", "xl/workbook.xml", "xl/_rels/workbook.xml.rels",
                "xl/styles.xml", "xl/worksheets/sheet1.xml")), parts.keySet().toString());
        String sheet = parts.get("xl/worksheets/sheet1.xml");
        assertTrue(sheet.contains("Requirements: Castle &lt;east&gt;"), "the title is escaped");
        assertTrue(sheet.contains("note &amp; more"));
        assertTrue(sheet.contains("<c r=\"A4\" t=\"inlineStr\"><is><t>Stone Bricks</t></is></c>"));
        assertTrue(sheet.contains("<c r=\"C4\"><v>3500</v></c>"), "still needed");
        assertTrue(sheet.contains("<c r=\"D4\"><v>55</v></c>"), "3500 / 64 rounded up = 55 stacks");
        assertTrue(sheet.contains("<c r=\"F4\" t=\"inlineStr\"><is><t>2 SB + 44</t></is></c>"));
        assertTrue(sheet.contains("<c r=\"H5\" t=\"inlineStr\"><is><t>✓</t></is></c>"), "a ticked row keeps its tick");
        assertTrue(sheet.contains("<c r=\"I5\"><v>2</v></c>"));
        assertTrue(sheet.contains("<c r=\"J5\"><v>1</v></c>"));
        assertTrue(sheet.contains("<c r=\"K5\"><v>6</v></c>"));
        assertTrue(sheet.contains("state=\"frozen\""), "the header stays visible");
        assertTrue(sheet.contains("<autoFilter ref=\"A3:K5\"/>"));
        assertTrue(sheet.contains("<dataValidation type=\"list\"") && sheet.contains("sqref=\"H4:H5\""), "the Done drop-down");
        assertTrue(sheet.contains("<conditionalFormatting sqref=\"A4:H5\">"), "a ticked row turns green");
        assertTrue(parts.get("xl/workbook.xml").contains("name=\"Requirements  Castle &lt;east&gt;\""), "the sheet name drops ':' and is escaped");
    }

    @Test
    void controlCharactersAreLeftOut() {
        assertEquals("ab", XlsxWriter.esc("a\u0001b"));
    }
}
