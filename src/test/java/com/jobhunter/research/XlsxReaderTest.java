package com.jobhunter.research;

import static com.jobhunter.research.TestXlsx.HEAD;
import static com.jobhunter.research.TestXlsx.MAIN;
import static com.jobhunter.research.TestXlsx.PKG;
import static com.jobhunter.research.TestXlsx.REL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class XlsxReaderTest {

    private static Map<String, String> basicParts() {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("[Content_Types].xml", HEAD + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"/>");
        p.put("_rels/.rels", HEAD + "<Relationships xmlns=\"" + PKG + "\"><Relationship Id=\"rId1\" Type=\"" + REL
                + "/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>");
        p.put("xl/workbook.xml", HEAD + "<workbook xmlns=\"" + MAIN + "\" xmlns:r=\"" + REL + "\"><sheets>"
                + "<sheet name=\"First\" sheetId=\"1\" r:id=\"rId1\"/><sheet name=\"Second &amp; more\" sheetId=\"2\" r:id=\"rId2\"/>"
                + "</sheets></workbook>");
        // the second sheet's target is absolute, the shared strings relative
        p.put("xl/_rels/workbook.xml.rels", HEAD + "<Relationships xmlns=\"" + PKG + "\">"
                + "<Relationship Id=\"rId1\" Type=\"" + REL + "/worksheet\" Target=\"worksheets/sheet1.xml\"/>"
                + "<Relationship Id=\"rId2\" Type=\"" + REL + "/worksheet\" Target=\"/xl/worksheets/sheet2.xml\"/>"
                + "<Relationship Id=\"rId3\" Type=\"" + REL + "/sharedStrings\" Target=\"sharedStrings.xml\"/></Relationships>");
        p.put("xl/sharedStrings.xml", HEAD + "<sst xmlns=\"" + MAIN + "\">"
                + "<si><t>Plain</t></si>"
                + "<si><r><rPr><b/></rPr><t>Bold</t></r><r><t xml:space=\"preserve\"> and plain</t></r></si>"
                + "<si><t>Kanji</t><rPh sb=\"0\" eb=\"1\"><t>KANA</t></rPh></si>"
                + "<si><t>Line_x000D_break &amp; more</t></si>"
                + "</sst>");
        p.put("xl/worksheets/sheet1.xml", HEAD + "<worksheet xmlns=\"" + MAIN + "\" xmlns:r=\"" + REL + "\"><sheetData>"
                + "<row r=\"1\"><c r=\"A1\" t=\"s\"><v>0</v></c><c r=\"B1\" t=\"s\"><v>1</v></c><c r=\"C1\" t=\"s\"><v>2</v></c>"
                + "<c r=\"D1\" t=\"s\"><v>3</v></c></row>"
                + "<row r=\"2\"><c r=\"A2\"><v>24</v></c><c r=\"B2\"><v>87.5</v></c><c r=\"C2\" t=\"n\"><v>1.5E+2</v></c>"
                + "<c r=\"D2\" t=\"b\"><v>1</v></c><c r=\"E2\" t=\"str\"><f>A2&amp;\"x\"</f><v>24x</v></c>"
                + "<c r=\"F2\" t=\"inlineStr\"><is><t>Inline</t></is></c><c r=\"G2\"><v>0.30000000000000004</v></c></row>"
                + "<row><c t=\"s\"><v>0</v></c><c><v>7</v></c></row>"                       // row 3, cells without addresses
                + "<row r=\"5\"><c r=\"B5\" t=\"s\"><v>0</v></c><c r=\"C5\" s=\"1\"/></row>"
                + "<row r=\"6\"><c r=\"A6\" t=\"str\"><f>HYPERLINK(\"https://example.com/f\",\"Go\")</f><v>Go</v></c></row>"
                + "</sheetData><hyperlinks><hyperlink ref=\"B5\" r:id=\"rId1\"/><hyperlink ref=\"A1:B1\" r:id=\"rId2\"/>"
                + "<hyperlink ref=\"D1\" location=\"'Second'!A1\"/></hyperlinks></worksheet>");
        p.put("xl/worksheets/_rels/sheet1.xml.rels", HEAD + "<Relationships xmlns=\"" + PKG + "\">"
                + "<Relationship Id=\"rId1\" Type=\"" + REL + "/hyperlink\" Target=\"https://example.com/careers?a=1&amp;b=2\" TargetMode=\"External\"/>"
                + "<Relationship Id=\"rId2\" Type=\"" + REL + "/hyperlink\" Target=\"https://example.com/range\" TargetMode=\"External\"/>"
                + "</Relationships>");
        // a writer that uses a namespace prefix
        p.put("xl/worksheets/sheet2.xml", HEAD + "<x:worksheet xmlns:x=\"" + MAIN + "\"><x:sheetData><x:row r=\"1\">"
                + "<x:c r=\"A1\" t=\"inlineStr\"><x:is><x:r><x:t>Pre</x:t></x:r><x:r><x:t>fixed</x:t></x:r></x:is></x:c>"
                + "</x:row></x:sheetData></x:worksheet>");
        return p;
    }

    @Test
    void readsStringsNumbersFormulasAndLinks() {
        XlsxReader.Workbook wb = XlsxReader.read(TestXlsx.zip(basicParts()));
        assertThat(wb.sheets()).extracting(XlsxReader.Sheet::name).containsExactly("First", "Second & more");
        XlsxReader.Sheet s = wb.sheet("first").orElseThrow();
        assertThat(s.rowCount()).isEqualTo(6);
        // shared strings: plain, rich text runs, phonetic guide left out, _x000D_ escape; a range hyperlink
        assertThat(s.cell(0, 0)).isEqualTo(new XlsxReader.Cell("Plain", null, "https://example.com/range"));
        assertThat(s.cell(0, 1)).isEqualTo(new XlsxReader.Cell("Bold and plain", null, "https://example.com/range"));
        assertThat(s.text(0, 2)).isEqualTo("Kanji");
        assertThat(s.cell(0, 3)).isEqualTo(new XlsxReader.Cell("Line\rbreak & more", null, null)); // in-workbook link ignored
        // numbers, boolean, formula text, inline string
        assertThat(s.cell(1, 0)).isEqualTo(new XlsxReader.Cell("24", 24.0, null));
        assertThat(s.cell(1, 1).number()).isEqualTo(87.5);
        assertThat(s.cell(1, 2)).isEqualTo(new XlsxReader.Cell("150", 150.0, null));
        assertThat(s.text(1, 3)).isEqualTo("TRUE");
        assertThat(s.text(1, 4)).isEqualTo("24x");
        assertThat(s.text(1, 5)).isEqualTo("Inline");
        assertThat(s.text(1, 6)).isEqualTo("0.3");
        // cells without an address follow the previous one; the row without r is row 3
        assertThat(s.text(2, 0)).isEqualTo("Plain");
        assertThat(s.cell(2, 1).number()).isEqualTo(7.0);
        assertThat(s.row(3)).isEmpty();
        assertThat(s.cell(4, 1)).isEqualTo(new XlsxReader.Cell("Plain", null, "https://example.com/careers?a=1&b=2"));
        assertThat(s.cell(4, 2)).isEqualTo(XlsxReader.Cell.EMPTY);             // styled but empty
        assertThat(s.cell(5, 0)).isEqualTo(new XlsxReader.Cell("Go", null, "https://example.com/f"));
        assertThat(wb.sheet("Second & more").orElseThrow().text(0, 0)).isEqualTo("Prefixed");
    }

    @Test
    void readsAWorkbookWrittenByExcelJs() throws Exception {
        byte[] bytes;
        try (InputStream in = getClass().getResourceAsStream("/research/exceljs-sample.xlsx")) {
            bytes = in.readAllBytes();
        }
        XlsxReader.Workbook wb = XlsxReader.read(bytes);
        assertThat(wb.sheets()).extracting(XlsxReader.Sheet::name).containsExactly("Salesforce companies", "Read me (Salesforce)");
        XlsxReader.Sheet s = wb.sheets().get(0);
        assertThat(s.text(0, 3)).isEqualTo("Est. CTC min (₹ LPA)");
        assertThat(s.cell(1, 2)).isEqualTo(new XlsxReader.Cell("Careers page", null, "https://www.atlassian.com/company/careers"));
        assertThat(s.cell(1, 5).number()).isEqualTo(32.0);                     // cached formula result
        assertThat(s.cell(2, 3).number()).isEqualTo(14.5);
        assertThat(s.text(2, 8)).isEqualTo("Apex, LWC, Java");                // rich text
        assertThat(s.cell(1, 12).link()).startsWith("https://www.linkedin.com/jobs/search/?keywords=Salesforce%20developer%20Atlassian");
        assertThat(wb.sheets().get(1).text(3, 0)).isEqualTo("How to read the pay columns");
    }

    @Test
    void refusesFilesThatAreNotWorkbooks() {
        assertThatThrownBy(() -> XlsxReader.read("just text".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Not an Excel .xlsx file");
        assertThatThrownBy(() -> XlsxReader.read(TestXlsx.zip(Map.of("hello.txt", "hi"))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("no workbook part");
        byte[] truncated = java.util.Arrays.copyOf(TestXlsx.zip(basicParts()), 300);
        assertThatThrownBy(() -> XlsxReader.read(truncated)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void stopsAZipBomb() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("xl/worksheets/sheet1.xml"));
            byte[] spaces = new byte[1024 * 1024];
            java.util.Arrays.fill(spaces, (byte) ' ');
            for (int i = 0; i < 21; i++) zip.write(spaces);                       // 21 MB that packs to a few KB
            zip.closeEntry();
        }
        assertThat(bytes.size()).isLessThan(200_000);
        assertThatThrownBy(() -> XlsxReader.read(bytes.toByteArray()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("too large");
    }

    @Test
    void neverLoadsExternalEntities(@TempDir Path dir) throws Exception {
        Path secret = dir.resolve("secret.txt");
        Files.writeString(secret, "TOPSECRET");
        Map<String, String> p = basicParts();
        p.put("xl/sharedStrings.xml", HEAD + "<!DOCTYPE sst [<!ENTITY xxe SYSTEM \"" + secret.toUri() + "\">]>"
                + "<sst xmlns=\"" + MAIN + "\"><si><t>a&xxe;b</t></si></sst>");
        XlsxReader.Sheet s = XlsxReader.read(TestXlsx.zip(p)).sheet("First").orElseThrow();
        assertThat(s.text(0, 0)).doesNotContain("TOPSECRET").startsWith("a");
    }

    // ------------------------------------------------------------------ small files that used to cost a lot

    /** A workbook with one sheet (xl/worksheets/sheet1.xml) listed under the given number of sheet names. */
    private static Map<String, String> oneSheet(String sheetData, String afterData, String sheetRels, String sst, int names) {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("[Content_Types].xml", HEAD + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"/>");
        p.put("_rels/.rels", HEAD + "<Relationships xmlns=\"" + PKG + "\"><Relationship Id=\"rId1\" Type=\"" + REL
                + "/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>");
        StringBuilder sheets = new StringBuilder();
        for (int i = 0; i < names; i++) sheets.append("<sheet name=\"S").append(i).append("\" sheetId=\"").append(i + 1).append("\" r:id=\"rId1\"/>");
        p.put("xl/workbook.xml", HEAD + "<workbook xmlns=\"" + MAIN + "\" xmlns:r=\"" + REL + "\"><sheets>" + sheets + "</sheets></workbook>");
        p.put("xl/_rels/workbook.xml.rels", HEAD + "<Relationships xmlns=\"" + PKG + "\">"
                + "<Relationship Id=\"rId1\" Type=\"" + REL + "/worksheet\" Target=\"worksheets/sheet1.xml\"/>"
                + "<Relationship Id=\"rId2\" Type=\"" + REL + "/sharedStrings\" Target=\"sharedStrings.xml\"/></Relationships>");
        if (sst != null) p.put("xl/sharedStrings.xml", HEAD + "<sst xmlns=\"" + MAIN + "\">" + sst + "</sst>");
        p.put("xl/worksheets/sheet1.xml", HEAD + "<worksheet xmlns=\"" + MAIN + "\" xmlns:r=\"" + REL + "\"><sheetData>"
                + sheetData + "</sheetData>" + afterData + "</worksheet>");
        if (sheetRels != null) p.put("xl/worksheets/_rels/sheet1.xml.rels", HEAD + "<Relationships xmlns=\"" + PKG + "\">" + sheetRels + "</Relationships>");
        return p;
    }

    private static long cells(XlsxReader.Sheet s) {
        long n = 0;
        for (int r = 0; r < s.rowCount(); r++) n += s.row(r).size();
        return n;
    }

    @Test
    void hyperlinkRangesOnlyLinkCellsThatExist() {
        // 2 KB: each range used to become a million linked (empty) cells, 5 of them filled 330 MB
        StringBuilder links = new StringBuilder("<hyperlinks><hyperlink ref=\"B2:A1\" r:id=\"rId1\"/>");
        for (int i = 0; i < 60; i++) {
            links.append("<hyperlink ref=\"A").append(i * 10_001 + 3).append(":CW").append(i * 10_001 + 10_003).append("\" r:id=\"rId1\"/>");
        }
        links.append("<hyperlink ref=\"A1:XFD1048576\" r:id=\"rId2\"/></hyperlinks>");
        String rels = "<Relationship Id=\"rId1\" Type=\"" + REL + "/hyperlink\" Target=\"https://example.com/a\" TargetMode=\"External\"/>"
                + "<Relationship Id=\"rId2\" Type=\"" + REL + "/hyperlink\" Target=\"https://example.com/all\" TargetMode=\"External\"/>";
        byte[] file = TestXlsx.zip(oneSheet("<row r=\"1\"><c r=\"A1\"><v>1</v></c></row><row r=\"2\"><c r=\"B2\"><v>2</v></c></row>",
                links.toString(), rels, null, 1));
        assertThat(file.length).isLessThan(4000);
        XlsxReader.Sheet s = assertTimeoutPreemptively(Duration.ofSeconds(20), () -> XlsxReader.read(file)).sheets().get(0);
        // the two filled cells get the links (the last range covers them), each range adds at most its first cell
        assertThat(s.cell(0, 0)).isEqualTo(new XlsxReader.Cell("1", 1.0, "https://example.com/all"));
        assertThat(s.cell(1, 1)).isEqualTo(new XlsxReader.Cell("2", 2.0, "https://example.com/all"));
        assertThat(cells(s)).isLessThanOrEqualTo(2 + 60);
        assertThat(s.cell(2, 0)).isEqualTo(new XlsxReader.Cell("", null, "https://example.com/all")); // a range's first cell
        assertThat(s.cell(2, 1)).isEqualTo(XlsxReader.Cell.EMPTY);
    }

    @Test
    void manyHyperlinksOverManyRowsStayCheap() {
        // 100,000 rows with a cell in column A, 100,000 links over B1:XFD100000 (no cell in range but B1): each link would
        // look at every row, 10 billion steps; the work for links has a budget
        StringBuilder data = new StringBuilder();
        for (int r = 0; r < 100_000; r++) data.append("<row><c><v>1</v></c></row>");
        String links = "<hyperlinks>" + "<hyperlink ref=\"B1:XFD100000\" r:id=\"rId1\"/>".repeat(100_000) + "</hyperlinks>";
        String rels = "<Relationship Id=\"rId1\" Type=\"" + REL + "/hyperlink\" Target=\"https://example.com/b\" TargetMode=\"External\"/>";
        XlsxReader.Sheet s = assertTimeoutPreemptively(Duration.ofSeconds(30),
                () -> XlsxReader.read(TestXlsx.zip(oneSheet(data.toString(), links, rels, null, 1)))).sheets().get(0);
        assertThat(s.rowCount()).isEqualTo(100_000);
        assertThat(s.cell(0, 1)).isEqualTo(new XlsxReader.Cell("", null, "https://example.com/b"));
        assertThat(s.cell(5, 0).link()).isNull();
    }

    @Test
    void numbersBeyondADoubleStayText() {
        String data = "<row r=\"1\"><c r=\"A1\"><v>1E999999999</v></c><c r=\"B1\"><v>-1E-999999999</v></c><c r=\"C1\"><v>1E400</v></c>"
                + "<c r=\"D1\"><v>12345678901234567890</v></c><c r=\"E1\"><v>" + "9".repeat(200) + "</v></c><c r=\"F1\"><v>2.5E+2</v></c>"
                + "<c r=\"G1\"><v>NaN</v></c></row>";
        // "1E999999999" used to be printed as a billion digits: an OutOfMemoryError from a 1.5 KB file
        XlsxReader.Sheet s = assertTimeoutPreemptively(Duration.ofSeconds(20),
                () -> XlsxReader.read(TestXlsx.zip(oneSheet(data, "", null, null, 1)))).sheets().get(0);
        assertThat(s.cell(0, 0)).isEqualTo(new XlsxReader.Cell("1E999999999", null, null));
        assertThat(s.cell(0, 1)).isEqualTo(new XlsxReader.Cell("-1E-999999999", null, null));
        assertThat(s.cell(0, 2)).isEqualTo(new XlsxReader.Cell("1E400", null, null));
        assertThat(s.cell(0, 3)).isEqualTo(new XlsxReader.Cell("12345678901234570000", 1.234567890123457E19, null));
        assertThat(s.cell(0, 4).number()).isNull();
        assertThat(s.cell(0, 5)).isEqualTo(new XlsxReader.Cell("250", 250.0, null));
        assertThat(s.cell(0, 6)).isEqualTo(new XlsxReader.Cell("NaN", null, null));
    }

    @Test
    void nestedRunsAreReadOnce() {
        // 2 KB of "<t>x" nested 20,000 deep (never closed: the parser stops looking for the end tag after 256 levels, so
        // each case is the last thing in its part): each piece of text used to be copied once per level (72 s and
        // 200 million characters for the shared string, over 2 minutes for the inline one)
        int n = 20_000;
        String sst = "<si><r><t>A</t></r><rPh><t>skip</t></rPh><r><t>B</t></r></si><si>" + "<t>x".repeat(n);
        String data = "<row r=\"1\"><c r=\"A1\" t=\"s\"><v>1</v></c><c r=\"B1\" t=\"s\"><v>0</v></c></row>"
                + "<row r=\"2\"><c r=\"C2\" t=\"inlineStr\"><is>" + "<t>y".repeat(n);
        XlsxReader.Sheet s = assertTimeoutPreemptively(Duration.ofSeconds(20),
                () -> XlsxReader.read(TestXlsx.zip(oneSheet(data, "", null, sst, 1)))).sheets().get(0);
        assertThat(s.text(0, 0)).hasSize(n).matches("x+");
        assertThat(s.text(0, 1)).isEqualTo("AB");
        assertThat(s.text(1, 2)).hasSize(n).matches("y+");
        assertThat(cells(s)).isEqualTo(3);

        // rows inside a cell are not rows (each used to be read again with everything under it)
        String nestedRows = "<row r=\"1\"><c r=\"A1\" t=\"inlineStr\"><is><t>z</t>" + "<row><c><v>9".repeat(3000);
        XlsxReader.Sheet t = assertTimeoutPreemptively(Duration.ofSeconds(20),
                () -> XlsxReader.read(TestXlsx.zip(oneSheet(nestedRows, "", null, null, 1)))).sheets().get(0);
        assertThat(t.text(0, 0)).isEqualTo("z");
        assertThat(t.rowCount()).isEqualTo(1);
        assertThat(cells(t)).isEqualTo(1);
    }

    @Test
    void aSheetPartIsReadOnceEvenWhenManySheetsNameIt() {
        StringBuilder row = new StringBuilder("<row r=\"1\">");
        for (int i = 0; i < 5000; i++) row.append("<c><v>1</v></c>");
        row.append("</row>");
        XlsxReader.Workbook wb = assertTimeoutPreemptively(Duration.ofSeconds(20),
                () -> XlsxReader.read(TestXlsx.zip(oneSheet(row.toString(), "", null, null, 300))));
        assertThat(wb.sheets()).hasSize(1);
        assertThat(cells(wb.sheets().get(0))).isEqualTo(5000);
    }

    @Test
    void refusesMoreFilledCellsThanTheCap() {
        StringBuilder data = new StringBuilder();
        for (int r = 0; r <= XlsxReader.MAX_CELLS / 10_000; r++) {
            data.append("<row>");
            for (int c = 0; c < 10_000; c++) data.append("<c><v>1</v></c>");
            data.append("</row>");
        }
        assertThatThrownBy(() -> XlsxReader.read(TestXlsx.zip(oneSheet(data.toString(), "", null, null, 1))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("filled cells");
    }

    @Test
    void anXmlPartIsCappedLowerThanOtherParts() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("xl/media/image1.png"));             // 10 MB that is not XML: read and dropped
            zip.write(new byte[10 * 1024 * 1024]);
            zip.closeEntry();
            for (Map.Entry<String, String> e : basicParts().entrySet()) {
                zip.putNextEntry(new ZipEntry(e.getKey()));
                zip.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        assertThat(XlsxReader.read(bytes.toByteArray()).sheets()).hasSize(2);
        Map<String, String> p = basicParts();
        p.put("xl/sharedStrings.xml", p.get("xl/sharedStrings.xml").replace("</sst>", " ".repeat(9 * 1024 * 1024) + "</sst>"));
        assertThatThrownBy(() -> XlsxReader.read(TestXlsx.zip(p)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("too large");
    }

    @Test
    void entitiesAreNeverExpanded() {
        StringBuilder dtd = new StringBuilder("<!DOCTYPE sst [<!ENTITY a0 \"lol\">");
        for (int i = 1; i < 10; i++) dtd.append("<!ENTITY a").append(i).append(" \"").append(("&a" + (i - 1) + ";").repeat(10)).append("\">");
        dtd.append("]>");
        Map<String, String> p = basicParts();
        p.put("xl/sharedStrings.xml", HEAD + dtd + "<sst xmlns=\"" + MAIN + "\"><si><t>&a9;</t></si></sst>");
        assertThat(XlsxReader.read(TestXlsx.zip(p)).sheet("First").orElseThrow().text(0, 0)).isEqualTo("&a9;");
    }

    @Test
    void partsOutsideThePackageAreNeverRead(@TempDir Path dir) throws Exception {
        Path outside = dir.resolve("outside.xml");
        Files.writeString(outside, HEAD + "<worksheet xmlns=\"" + MAIN + "\"><sheetData><row r=\"1\"><c r=\"A1\" t=\"inlineStr\"><is><t>LEAK</t></is></c>"
                + "</row></sheetData></worksheet>");
        Map<String, String> p = basicParts();
        p.put("xl/_rels/workbook.xml.rels", HEAD + "<Relationships xmlns=\"" + PKG + "\">"
                + "<Relationship Id=\"rId1\" Type=\"" + REL + "/worksheet\" Target=\"../../../../../../.." + outside.toAbsolutePath().toString().replace('\\', '/').replaceFirst("^[A-Za-z]:", "") + "\"/>"
                + "<Relationship Id=\"rId2\" Type=\"" + REL + "/worksheet\" Target=\"" + outside.toUri() + "\" TargetMode=\"External\"/>"
                + "</Relationships>");
        p.put("../../zip-slip.xml", HEAD + "<x/>");                              // a name that climbs out: only kept in memory
        XlsxReader.Workbook wb = XlsxReader.read(TestXlsx.zip(p));
        assertThat(wb.sheets()).isEmpty();
        assertThat(dir.getParent().getParent().resolve("zip-slip.xml")).doesNotExist();
    }

    @Test
    void cellAddresses() {
        assertThat(XlsxReader.ref("A1")).containsExactly(0, 0);
        assertThat(XlsxReader.ref("C12")).containsExactly(11, 2);
        assertThat(XlsxReader.ref("AA3")).containsExactly(2, 26);
        assertThat(XlsxReader.ref("$B$2")).containsExactly(1, 1);
        assertThat(XlsxReader.ref("12")).isNull();
        assertThat(XlsxReader.resolve("xl/", "../docProps/x.xml")).isEqualTo("docprops/x.xml");
        assertThat(XlsxReader.resolve("xl/", "/xl/worksheets/Sheet1.xml")).isEqualTo("xl/worksheets/sheet1.xml");
        assertThat(TestXlsx.col(0)).isEqualTo("A");
        assertThat(TestXlsx.col(27)).isEqualTo("AB");
    }
}
