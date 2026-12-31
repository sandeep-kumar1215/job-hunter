package com.jobhunter.research;

import java.nio.charset.StandardCharsets;

/**
 * Reads a .csv file (as Excel or Google Sheets save it) into the same Sheet the .xlsx reader gives, so an uploaded
 * company list is read by one set of rules (ResearchService.parse). Quoted cells may hold commas, quotes ("") and line
 * breaks; the separator is a comma, a semicolon or a tab, whichever the first line uses most.
 */
public final class CsvReader {

    /** A company list has at most 2,000 companies; this leaves room for empty lines and notes under the table. */
    static final int MAX_ROWS = 20_000;
    static final int MAX_COLS = 200;
    static final int MAX_CELL = 4000;

    private CsvReader() {}

    public static XlsxReader.Sheet read(String name, byte[] bytes) {
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (text.startsWith("\uFEFF")) text = text.substring(1);            // the byte-order mark Excel writes
        char separator = separator(text);
        XlsxReader.Sheet sheet = new XlsxReader.Sheet(name);
        StringBuilder cell = new StringBuilder();
        int row = 0, col = 0;
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < text.length() && text.charAt(i + 1) == '"') { append(cell, '"'); i++; }
                else if (c == '"') quoted = false;
                else append(cell, c);
            } else if (c == '"' && cell.isEmpty()) {
                quoted = true;
            } else if (c == separator) {
                put(sheet, row, col++, cell);
            } else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                put(sheet, row, col, cell);
                row++;
                col = 0;
                if (row >= MAX_ROWS) throw new IllegalArgumentException("The file has more than " + MAX_ROWS + " lines");
            } else {
                append(cell, c);
            }
        }
        put(sheet, row, col, cell);
        return sheet;
    }

    private static void append(StringBuilder cell, char c) {
        if (cell.length() < MAX_CELL) cell.append(c);
    }

    private static void put(XlsxReader.Sheet sheet, int row, int col, StringBuilder cell) {
        String text = cell.toString().trim();
        cell.setLength(0);
        if (text.isEmpty() || col >= MAX_COLS) return;
        sheet.put(row, col, new XlsxReader.Cell(text, null, null));
    }

    /** The separator the first line uses most: comma (default), semicolon or tab. */
    static char separator(String text) {
        int end = text.indexOf('\n');
        String first = end < 0 ? text : text.substring(0, end);
        int commas = count(first, ','), semicolons = count(first, ';'), tabs = count(first, '\t');
        if (tabs > commas && tabs >= semicolons) return '\t';
        if (semicolons > commas) return ';';
        return ',';
    }

    private static int count(String s, char c) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) == c) n++;
        return n;
    }
}
