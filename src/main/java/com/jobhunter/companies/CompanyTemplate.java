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

import com.jobhunter.companies.CompanyWorkbook.Column;

/**
 * The template of a companies file (Admin → Companies → Download template): the headers CompanyWorkbook reads, each
 * table with one example row, as an Excel workbook (the sheets "Companies" and "HR contacts") or as one CSV file per
 * table. Made on the fly; nothing is read from disk. The example row is never imported (CompanyWorkbook leaves it out),
 * so a template filled in below it imports as it is.
 */
public final class CompanyTemplate {

    /** The name of the example rows. */
    public static final String EXAMPLE_COMPANY = "Example Company (sample row)";

    static final List<Column> COMPANY_TABLE = List.of(Column.COMPANY, Column.CAREERS_PAGE, Column.COMPANY_LINKEDIN,
            Column.INDUSTRY, Column.LIST_SOURCE);
    static final List<Column> CONTACT_TABLE = List.of(Column.COMPANY, Column.INBOX, Column.EMAIL_SOURCE, Column.HR_PERSON,
            Column.HR_LINKEDIN);
    private static final List<String> COMPANY_EXAMPLE = List.of(EXAMPLE_COMPANY, "https://careers.example.com/jobs",
            "https://www.linkedin.com/company/example/", "Software Development", "My list");
    private static final List<String> CONTACT_EXAMPLE = List.of(EXAMPLE_COMPANY, "hr@example.com",
            "https://example.com/contact", "Asha Rao", "https://www.linkedin.com/in/asha-rao-example/");

    private static final String HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n";
    private static final String MAIN = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    private static final String REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String PKG = "http://schemas.openxmlformats.org/package/2006/relationships";
    private static final String TYPES = "http://schemas.openxmlformats.org/package/2006/content-types";
    private static final String SHEET_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml";
    private static final String BOM = "\uFEFF";      // Excel opens a UTF-8 CSV file correctly only with this mark

    private CompanyTemplate() {}

    /** True for the template's example row: CompanyWorkbook leaves it out. */
    static boolean isExample(String companyName) {
        return EXAMPLE_COMPANY.equalsIgnoreCase(companyName);
    }

    /** The template as an .xlsx workbook with the sheets "Companies" and "HR contacts". */
    public static byte[] workbook() {
        Map<String, String> parts = new LinkedHashMap<>();
        parts.put("[Content_Types].xml", HEAD + "<Types xmlns=\"" + TYPES + "\">"
                + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
                + "<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>"
                + "<Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"" + SHEET_TYPE + "\"/>"
                + "<Override PartName=\"/xl/worksheets/sheet2.xml\" ContentType=\"" + SHEET_TYPE + "\"/></Types>");
        parts.put("_rels/.rels", HEAD + "<Relationships xmlns=\"" + PKG + "\"><Relationship Id=\"rId1\" Type=\"" + REL
                + "/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>");
        parts.put("xl/workbook.xml", HEAD + "<workbook xmlns=\"" + MAIN + "\" xmlns:r=\"" + REL + "\"><sheets>"
                + "<sheet name=\"" + CompanyWorkbook.COMPANIES_SHEET + "\" sheetId=\"1\" r:id=\"rId1\"/>"
                + "<sheet name=\"" + CompanyWorkbook.CONTACTS_SHEET + "\" sheetId=\"2\" r:id=\"rId2\"/></sheets></workbook>");
        parts.put("xl/_rels/workbook.xml.rels", HEAD + "<Relationships xmlns=\"" + PKG + "\">"
                + "<Relationship Id=\"rId1\" Type=\"" + REL + "/worksheet\" Target=\"worksheets/sheet1.xml\"/>"
                + "<Relationship Id=\"rId2\" Type=\"" + REL + "/worksheet\" Target=\"worksheets/sheet2.xml\"/></Relationships>");
        parts.put("xl/worksheets/sheet1.xml", sheet(headers(COMPANY_TABLE), COMPANY_EXAMPLE));
        parts.put("xl/worksheets/sheet2.xml", sheet(headers(CONTACT_TABLE), CONTACT_EXAMPLE));
        return zip(parts);
    }

    /** The companies table as a CSV file (UTF-8). */
    public static byte[] companiesCsv() {
        return csv(headers(COMPANY_TABLE), COMPANY_EXAMPLE);
    }

    /** The HR contacts table as a CSV file (UTF-8). */
    public static byte[] contactsCsv() {
        return csv(headers(CONTACT_TABLE), CONTACT_EXAMPLE);
    }

    private static List<String> headers(List<Column> columns) {
        List<String> headers = new ArrayList<>();
        for (Column column : columns) headers.add(column.header());
        return headers;
    }

    private static String sheet(List<String> header, List<String> example) {
        return HEAD + "<worksheet xmlns=\"" + MAIN + "\"><sheetData>" + row(1, header) + row(2, example)
                + "</sheetData></worksheet>";
    }

    /** One row of text cells (inline strings, so the workbook needs no shared-strings part). */
    private static String row(int number, List<String> values) {
        StringBuilder out = new StringBuilder("<row r=\"" + number + "\">");
        for (int i = 0; i < values.size(); i++) {
            out.append("<c r=\"").append((char) ('A' + i)).append(number).append("\" t=\"inlineStr\"><is><t>")
                    .append(xml(values.get(i))).append("</t></is></c>");
        }
        return out.append("</row>").toString();
    }

    private static byte[] csv(List<String> header, List<String> example) {
        return (BOM + csvLine(header) + csvLine(example)).getBytes(StandardCharsets.UTF_8);
    }

    private static String csvLine(List<String> values) {
        List<String> fields = new ArrayList<>();
        for (String value : values) {
            boolean quote = value.contains(",") || value.contains("\"") || value.contains("\n");
            fields.add(quote ? "\"" + value.replace("\"", "\"\"") + "\"" : value);
        }
        return String.join(",", fields) + "\r\n";
    }

    private static String xml(String s) {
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
