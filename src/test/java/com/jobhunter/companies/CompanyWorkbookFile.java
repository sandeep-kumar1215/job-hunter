package com.jobhunter.companies;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Builds small companies workbooks for the tests, written the way the research tool writes India-Tech-Hiring.xlsx:
 * a title block above the table, the header in row 6, the table from column B, every element with an "x:" prefix,
 * text cells as t="str", and each hyperlink with its own namespace prefix (ns1:id="ext0") pointing into the sheet's
 * relationships. A Link cell shows its label and links to its address.
 */
final class CompanyWorkbookFile {

    static final String MAIN = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    static final String REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    static final String PKG = "http://schemas.openxmlformats.org/package/2006/relationships";
    static final String HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n";
    /** The research tool's table starts in row 6, column B. */
    private static final int HEADER_ROW = 6;
    private static final int FIRST_COLUMN = 1;

    /** A cell that shows a label and links to an address. */
    record Link(String text, String url) {}

    private record Table(List<String> header, List<List<Object>> rows) {}

    private final Map<String, Table> sheets = new LinkedHashMap<>();

    /** A sheet with this header; each row holds Strings, Numbers, Links or null (an empty cell). */
    CompanyWorkbookFile sheet(String name, List<String> header, List<List<Object>> rows) {
        sheets.put(name, new Table(header, rows));
        return this;
    }

    /** The standard "Companies" sheet: Company, Company LinkedIn, Hiring page, Industry, ..., List source, ID. */
    static List<String> companiesHeader() {
        return List.of("Company", "Company LinkedIn", "Hiring page", "Industry", "Java and backend", "Salesforce",
                "Entry level", "List source", "ID");
    }

    /** The standard "HR contacts" sheet: Company, Recruiting inbox, Email source, HR lead, HR LinkedIn, ... */
    static List<String> contactsHeader() {
        return List.of("Company", "Recruiting inbox", "Email source", "HR lead", "HR LinkedIn", "Company LinkedIn",
                "Hiring page", "Find HR email", "Outreach", "Follow-up", "Notes", "ID");
    }

    byte[] build() {
        Map<String, String> parts = new LinkedHashMap<>();
        StringBuilder workbookSheets = new StringBuilder();
        StringBuilder workbookRels = new StringBuilder();
        int number = 0;
        for (Map.Entry<String, Table> sheet : sheets.entrySet()) {
            number++;
            addSheet(parts, number, sheet.getValue());
            workbookSheets.append("<x:sheet xmlns:r=\"").append(REL).append("\" name=\"").append(esc(sheet.getKey()))
                    .append("\" sheetId=\"").append(number).append("\" r:id=\"Rsheet").append(number).append("\"/>");
            workbookRels.append("<Relationship Type=\"").append(REL).append("/worksheet\" Target=\"/xl/worksheets/sheet")
                    .append(number).append(".xml\" Id=\"Rsheet").append(number).append("\" />");
        }
        workbookRels.append("<Relationship Type=\"").append(REL).append("/sharedStrings\" Target=\"/xl/sharedStrings.xml\" Id=\"Rsst\" />");
        parts.put("[Content_Types].xml", HEAD + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"/>");
        parts.put("_rels/.rels", HEAD + "<Relationships xmlns=\"" + PKG + "\"><Relationship Type=\"" + REL
                + "/officeDocument\" Target=\"/xl/workbook.xml\" Id=\"R1\" /></Relationships>");
        parts.put("xl/workbook.xml", HEAD + "<x:workbook xmlns:x=\"" + MAIN + "\"><x:sheets>" + workbookSheets + "</x:sheets></x:workbook>");
        parts.put("xl/_rels/workbook.xml.rels", HEAD + "<Relationships xmlns=\"" + PKG + "\">" + workbookRels + "</Relationships>");
        parts.put("xl/sharedStrings.xml", HEAD + "<x:sst xmlns:x=\"" + MAIN + "\" />");
        return zip(parts);
    }

    private static void addSheet(Map<String, String> parts, int number, Table table) {
        StringBuilder data = new StringBuilder();
        List<String> links = new ArrayList<>();
        List<String> rels = new ArrayList<>();
        data.append("<x:row r=\"2\"><x:c r=\"B2\" t=\"str\"><x:v>India tech companies</x:v></x:c></x:row>");
        data.append("<x:row r=\"5\"><x:c r=\"B5\" t=\"str\"><x:v>Blank fields mean no match.</x:v></x:c></x:row>");
        data.append(row(HEADER_ROW, new ArrayList<>(table.header()), links, rels));
        int rowNumber = HEADER_ROW;
        for (List<Object> values : table.rows()) data.append(row(++rowNumber, values, links, rels));
        parts.put("xl/worksheets/sheet" + number + ".xml", HEAD + "<x:worksheet xmlns:x=\"" + MAIN + "\"><x:sheetData>" + data
                + "</x:sheetData>" + (links.isEmpty() ? "" : "<x:hyperlinks>" + String.join("", links) + "</x:hyperlinks>")
                + "</x:worksheet>");
        parts.put("xl/worksheets/_rels/sheet" + number + ".xml.rels", HEAD + "<Relationships xmlns=\"" + PKG + "\">"
                + String.join("", rels) + "</Relationships>");
    }

    /** One row; a styled empty cell (s="1", no value) for null, as the research tool writes them. */
    private static String row(int rowNumber, List<?> values, List<String> links, List<String> rels) {
        StringBuilder out = new StringBuilder("<x:row r=\"" + rowNumber + "\">");
        for (int i = 0; i < values.size(); i++) {
            String ref = column(FIRST_COLUMN + i) + rowNumber;
            Object value = values.get(i);
            if (value == null) {
                out.append("<x:c r=\"").append(ref).append("\" s=\"1\"/>");
            } else if (value instanceof Number n) {
                out.append("<x:c r=\"").append(ref).append("\" t=\"n\"><x:v>").append(n).append("</x:v></x:c>");
            } else {
                String text = value instanceof Link link ? link.text() : value.toString();
                out.append("<x:c r=\"").append(ref).append("\" t=\"str\"><x:v>").append(esc(text)).append("</x:v></x:c>");
            }
            if (value instanceof Link link) {
                int k = rels.size();
                String prefix = "ns" + (k + 1);
                links.add("<x:hyperlink xmlns:" + prefix + "=\"" + REL + "\" ref=\"" + ref + "\" " + prefix + ":id=\"ext" + k + "\"/>");
                rels.add("<Relationship Id=\"ext" + k + "\" Type=\"" + REL + "/hyperlink\" Target=\"" + esc(link.url())
                        + "\" TargetMode=\"External\"/>");
            }
        }
        return out.append("</x:row>").toString();
    }

    private static String column(int index) {
        String name = "";
        for (int x = index + 1; x > 0; x = (x - 1) / 26) name = (char) ('A' + (x - 1) % 26) + name;
        return name;
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static byte[] zip(Map<String, String> parts) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (Map.Entry<String, String> part : parts.entrySet()) {
                zip.putNextEntry(new ZipEntry(part.getKey()));
                zip.write(part.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }
}
