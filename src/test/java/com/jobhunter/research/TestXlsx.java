package com.jobhunter.research;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Builds small .xlsx files in memory for the tests: strings go to the shared strings, Link cells get a hyperlink. */
final class TestXlsx {

    static final String MAIN = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    static final String REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    static final String PKG = "http://schemas.openxmlformats.org/package/2006/relationships";
    static final String HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n";

    record Link(String text, String url) {}

    private final Map<String, List<List<Object>>> sheets = new LinkedHashMap<>();

    TestXlsx sheet(String name, List<List<Object>> rows) {
        sheets.put(name, rows);
        return this;
    }

    byte[] build() {
        List<String> sst = new ArrayList<>();
        Map<String, Integer> idx = new HashMap<>();
        Map<String, String> parts = new LinkedHashMap<>();
        StringBuilder wbSheets = new StringBuilder();
        StringBuilder wbRels = new StringBuilder();
        int n = 0;
        for (Map.Entry<String, List<List<Object>>> e : sheets.entrySet()) {
            n++;
            StringBuilder data = new StringBuilder();
            StringBuilder links = new StringBuilder();
            StringBuilder rels = new StringBuilder();
            int r = 0;
            int linkNo = 0;
            for (List<Object> row : e.getValue()) {
                r++;
                data.append("<row r=\"").append(r).append("\">");
                int c = 0;
                for (Object v : row) {
                    String ref = col(c++) + r;
                    if (v == null) continue;
                    if (v instanceof Number num) {
                        data.append("<c r=\"").append(ref).append("\"><v>").append(num).append("</v></c>");
                        continue;
                    }
                    String text = v instanceof Link l ? l.text() : v.toString();
                    int i = idx.computeIfAbsent(text, t -> {
                        sst.add(t);
                        return sst.size() - 1;
                    });
                    data.append("<c r=\"").append(ref).append("\" t=\"s\"><v>").append(i).append("</v></c>");
                    if (v instanceof Link l) {
                        linkNo++;
                        links.append("<hyperlink ref=\"").append(ref).append("\" r:id=\"rId").append(linkNo).append("\"/>");
                        rels.append("<Relationship Id=\"rId").append(linkNo).append("\" Type=\"").append(REL)
                                .append("/hyperlink\" Target=\"").append(esc(l.url())).append("\" TargetMode=\"External\"/>");
                    }
                }
                data.append("</row>");
            }
            parts.put("xl/worksheets/sheet" + n + ".xml", HEAD + "<worksheet xmlns=\"" + MAIN + "\" xmlns:r=\"" + REL + "\"><sheetData>"
                    + data + "</sheetData>" + (links.isEmpty() ? "" : "<hyperlinks>" + links + "</hyperlinks>") + "</worksheet>");
            if (!rels.isEmpty()) {
                parts.put("xl/worksheets/_rels/sheet" + n + ".xml.rels", HEAD + "<Relationships xmlns=\"" + PKG + "\">" + rels + "</Relationships>");
            }
            wbSheets.append("<sheet name=\"").append(esc(e.getKey())).append("\" sheetId=\"").append(n).append("\" r:id=\"rId").append(n).append("\"/>");
            wbRels.append("<Relationship Id=\"rId").append(n).append("\" Type=\"").append(REL).append("/worksheet\" Target=\"worksheets/sheet")
                    .append(n).append(".xml\"/>");
        }
        wbRels.append("<Relationship Id=\"rIdS\" Type=\"").append(REL).append("/sharedStrings\" Target=\"sharedStrings.xml\"/>");
        StringBuilder si = new StringBuilder();
        for (String s : sst) si.append("<si><t xml:space=\"preserve\">").append(esc(s)).append("</t></si>");
        parts.put("[Content_Types].xml", HEAD + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"/>");
        parts.put("_rels/.rels", HEAD + "<Relationships xmlns=\"" + PKG + "\"><Relationship Id=\"rId1\" Type=\"" + REL
                + "/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>");
        parts.put("xl/workbook.xml", HEAD + "<workbook xmlns=\"" + MAIN + "\" xmlns:r=\"" + REL + "\"><sheets>" + wbSheets + "</sheets></workbook>");
        parts.put("xl/_rels/workbook.xml.rels", HEAD + "<Relationships xmlns=\"" + PKG + "\">" + wbRels + "</Relationships>");
        parts.put("xl/sharedStrings.xml", HEAD + "<sst xmlns=\"" + MAIN + "\">" + si + "</sst>");
        return zip(parts);
    }

    static byte[] zip(Map<String, String> parts) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (Map.Entry<String, String> p : parts.entrySet()) {
                zip.putNextEntry(new ZipEntry(p.getKey()));
                zip.write(p.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    static String col(int c) {
        String s = "";
        for (int x = c + 1; x > 0; x = (x - 1) / 26) s = (char) ('A' + (x - 1) % 26) + s;
        return s;
    }

    static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
