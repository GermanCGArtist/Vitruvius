package dev.vitruvius.editor.plan;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Writes the requirements as an Excel workbook (.xlsx, which is zipped XML), without a library: a bold, coloured,
 * frozen header with filters, one row per item with total, missing, stacks, shulker boxes and what the player has,
 * and a "Done" column with a drop-down (✓) that turns the row green. Opens in Excel, LibreOffice and Google Sheets.
 * Pure: the tests unzip it and read it back.
 */
public final class XlsxWriter {
    private XlsxWriter() {}

    /** One line of the sheet. */
    public record Row(String item, long total, long missing, int stackSize, long available, boolean done,
                      long unknown, long corrections, long gathering) {
        public Row(String item, long total, long missing, int stackSize, long available, boolean done) {
            this(item, total, missing, stackSize, available, done, 0, 0, missing);
        }
    }

    public static final String[] HEADER = {"Item", "Total", "Still needed", "Stacks needed", "Shulker boxes", "Split (SB + st + items)", "Have", "Done", "Unknown", "Corrections", "Gathering total"};

    public static void write(Path file, String title, String note, List<Row> rows) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try (OutputStream raw = Files.newOutputStream(tmp); ZipOutputStream zip = new ZipOutputStream(raw)) {
            put(zip, "[Content_Types].xml", CONTENT_TYPES);
            put(zip, "_rels/.rels", RELS);
            put(zip, "xl/workbook.xml", workbook(title));
            put(zip, "xl/_rels/workbook.xml.rels", WORKBOOK_RELS);
            put(zip, "xl/styles.xml", STYLES);
            put(zip, "xl/worksheets/sheet1.xml", sheet(title, note, rows));
        }
        Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    private static void put(ZipOutputStream zip, String name, String xml) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(xml.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    static String esc(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            switch (c) {
                case '&' -> b.append("&amp;");
                case '<' -> b.append("&lt;");
                case '>' -> b.append("&gt;");
                case '"' -> b.append("&quot;");
                default -> {
                    if (c >= 0x20 || c == '\t' || c == '\n') b.append(c);
                }
            }
        }
        return b.toString();
    }

    private static String sheetName(String title) {
        String n = title.replaceAll("[\\\\/?*\\[\\]:]", " ").strip();
        if (n.isEmpty()) n = "Requirements";
        return n.length() > 31 ? n.substring(0, 31) : n;
    }

    private static String workbook(String title) {
        return """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                <sheets><sheet name="%s" sheetId="1" r:id="rId1"/></sheets>
                </workbook>""".formatted(esc(sheetName(title)));
    }

    static String col(int i) {
        return String.valueOf((char) ('A' + i));
    }

    private static String sheet(String title, String note, List<Row> rows) {
        int first = 4, last = Math.max(first, 3 + rows.size());
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n");
        sb.append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">");
        sb.append("<sheetViews><sheetView workbookViewId=\"0\"><pane ySplit=\"3\" topLeftCell=\"A4\" activePane=\"bottomLeft\" state=\"frozen\"/></sheetView></sheetViews>");
        sb.append("<cols><col min=\"1\" max=\"1\" width=\"34\" customWidth=\"1\"/><col min=\"2\" max=\"5\" width=\"14\" customWidth=\"1\"/>")
                .append("<col min=\"6\" max=\"6\" width=\"24\" customWidth=\"1\"/><col min=\"7\" max=\"8\" width=\"10\" customWidth=\"1\"/></cols>");
        sb.append("<sheetData>");
        sb.append("<row r=\"1\"><c r=\"A1\" t=\"inlineStr\" s=\"3\"><is><t>").append(esc(title)).append("</t></is></c></row>");
        sb.append("<row r=\"2\"><c r=\"A2\" t=\"inlineStr\" s=\"4\"><is><t>").append(esc(note)).append("</t></is></c></row>");
        sb.append("<row r=\"3\">");
        for (int i = 0; i < HEADER.length; i++) sb.append("<c r=\"").append(col(i)).append("3\" t=\"inlineStr\" s=\"1\"><is><t>").append(esc(HEADER[i])).append("</t></is></c>");
        sb.append("</row>");
        int r = first;
        for (Row row : rows) {
            String n = String.valueOf(r);
            sb.append("<row r=\"").append(n).append("\">");
            text(sb, "A" + n, row.item());
            num(sb, "B" + n, row.total());
            num(sb, "C" + n, row.missing());
            num(sb, "D" + n, Amounts.stacks(row.gathering(), row.stackSize()));
            sb.append("<c r=\"E").append(n).append("\" s=\"2\"><v>").append(String.format(java.util.Locale.ROOT, "%.2f", Amounts.shulkersExact(row.gathering(), row.stackSize()))).append("</v></c>");
            text(sb, "F" + n, Amounts.split(row.gathering(), row.stackSize()).text());
            num(sb, "G" + n, row.available());
            text(sb, "H" + n, row.done() ? "✓" : "");
            num(sb, "I" + n, row.unknown());
            num(sb, "J" + n, row.corrections());
            num(sb, "K" + n, row.gathering());
            sb.append("</row>");
            r++;
        }
        sb.append("</sheetData>");
        sb.append("<autoFilter ref=\"A3:K").append(last).append("\"/>");
        // a row whose Done cell holds ✓ turns green
        sb.append("<conditionalFormatting sqref=\"A").append(first).append(":H").append(last).append("\"><cfRule type=\"expression\" dxfId=\"0\" priority=\"1\"><formula>$H")
                .append(first).append("=\"✓\"</formula></cfRule></conditionalFormatting>");
        sb.append("<dataValidations count=\"1\"><dataValidation type=\"list\" allowBlank=\"1\" showDropDown=\"0\" sqref=\"H").append(first).append(":H").append(last)
                .append("\"><formula1>\"✓\"</formula1></dataValidation></dataValidations>");
        sb.append("</worksheet>");
        return sb.toString();
    }

    private static void text(StringBuilder sb, String ref, String v) {
        sb.append("<c r=\"").append(ref).append("\" t=\"inlineStr\"><is><t>").append(esc(v)).append("</t></is></c>");
    }

    private static void num(StringBuilder sb, String ref, long v) {
        sb.append("<c r=\"").append(ref).append("\"><v>").append(v).append("</v></c>");
    }

    private static final String CONTENT_TYPES = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
            <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
            <Default Extension="xml" ContentType="application/xml"/>
            <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
            <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
            <Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
            </Types>""";

    private static final String RELS = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
            </Relationships>""";

    private static final String WORKBOOK_RELS = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
            <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
            </Relationships>""";

    /** Styles: 0 normal, 1 header (bold white on dark blue), 2 two decimals, 3 title (bold, larger), 4 grey note; dxf 0 green row. */
    private static final String STYLES = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
            <numFmts count="1"><numFmt numFmtId="164" formatCode="0.00"/></numFmts>
            <fonts count="4"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><color rgb="FFFFFFFF"/><name val="Calibri"/></font>
            <font><b/><sz val="14"/><name val="Calibri"/></font><font><i/><sz val="10"/><color rgb="FF666666"/><name val="Calibri"/></font></fonts>
            <fills count="3"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill>
            <fill><patternFill patternType="solid"><fgColor rgb="FF2F4F7F"/><bgColor indexed="64"/></patternFill></fill></fills>
            <borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>
            <cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
            <cellXfs count="5"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
            <xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1"/>
            <xf numFmtId="164" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>
            <xf numFmtId="0" fontId="2" fillId="0" borderId="0" xfId="0" applyFont="1"/>
            <xf numFmtId="0" fontId="3" fillId="0" borderId="0" xfId="0" applyFont="1"/></cellXfs>
            <cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles>
            <dxfs count="1"><dxf><font><color rgb="FF1E5E20"/></font><fill><patternFill patternType="solid"><bgColor rgb="FFC6EFCE"/></patternFill></fill></dxf></dxfs>
            </styleSheet>""";
}
