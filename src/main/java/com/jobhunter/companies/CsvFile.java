package com.jobhunter.companies;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads a CSV file into rows of text fields, for CompanyWorkbook: comma, semicolon or tab separated (the separator is
 * the one the first line uses most), as Excel, Google Sheets and LibreOffice save them. A quoted field may hold the
 * separator, line breaks and doubled quotes (""). The text may be UTF-8 (with or without the mark Excel writes first),
 * UTF-16 with its mark (Excel's "Unicode text"), or Windows' Western encoding (Excel's plain "CSV" on Windows).
 */
final class CsvFile {

    /** As many rows and columns as an .xlsx file may have here (XlsxReader's limits), and no more. */
    static final int MAX_ROWS = 100_000;
    static final int MAX_COLUMNS = 1_000;
    /** A text file has no zero bytes in its first part (UTF-16 aside, which starts with its mark). */
    private static final int SNIFF_BYTES = 8_192;
    private static final Charset WINDOWS_WESTERN = Charset.forName("windows-1252");
    private static final char QUOTE = '"';

    private CsvFile() {}

    /** @throws IllegalArgumentException when the bytes are not text, or the table is too large */
    static List<List<String>> parse(byte[] bytes) {
        String text = decode(bytes);
        char separator = separator(text);
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        boolean wasQuoted = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (quoted) {
                if (ch != QUOTE) {
                    field.append(ch);
                } else if (i + 1 < text.length() && text.charAt(i + 1) == QUOTE) {
                    field.append(QUOTE);                     // "" inside quotes is one quote
                    i++;
                } else {
                    quoted = false;
                }
            } else if (ch == QUOTE && field.isEmpty() && !wasQuoted) {
                quoted = true;                               // a quote opens a field only at its start
                wasQuoted = true;
            } else if (ch == separator) {
                addField(row, field);
                wasQuoted = false;
            } else if (ch == '\n' || ch == '\r') {
                if (ch == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                addField(row, field);
                addRow(rows, row);
                row = new ArrayList<>();
                wasQuoted = false;
            } else {
                field.append(ch);
            }
        }
        if (!field.isEmpty() || !row.isEmpty()) {
            addField(row, field);
            addRow(rows, row);
        }
        return rows;
    }

    private static void addField(List<String> row, StringBuilder field) {
        if (row.size() >= MAX_COLUMNS) throw new IllegalArgumentException("The CSV file has more than " + MAX_COLUMNS + " columns");
        row.add(field.toString());
        field.setLength(0);
    }

    private static void addRow(List<List<String>> rows, List<String> row) {
        if (rows.size() >= MAX_ROWS) throw new IllegalArgumentException("The CSV file has more than " + MAX_ROWS + " rows");
        rows.add(row);
    }

    /** The separator the first line uses most: comma, semicolon or tab (a comma when it uses none). */
    static char separator(String text) {
        int commas = 0;
        int semicolons = 0;
        int tabs = 0;
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == QUOTE) quoted = !quoted;
            if (quoted) continue;
            if (ch == '\n' || ch == '\r') break;
            if (ch == ',') commas++;
            if (ch == ';') semicolons++;
            if (ch == '\t') tabs++;
        }
        if (tabs > commas && tabs >= semicolons) return '\t';
        if (semicolons > commas) return ';';
        return ',';
    }

    /** The file's text: UTF-16 by its mark, UTF-8 when it is valid UTF-8, otherwise Windows' Western encoding. */
    static String decode(byte[] bytes) {
        if (bytes == null || bytes.length == 0) throw new IllegalArgumentException("The file is empty");
        if (startsWith(bytes, 0xFF, 0xFE)) return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
        if (startsWith(bytes, 0xFE, 0xFF)) return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE);
        if (!looksLikeText(bytes)) {
            throw new IllegalArgumentException("Not an Excel workbook (.xlsx) or a CSV file (.csv). In Excel: File > Save As > "
                    + "Excel Workbook, or CSV UTF-8");
        }
        int start = startsWith(bytes, 0xEF, 0xBB, 0xBF) ? 3 : 0;             // the mark Excel writes before UTF-8
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, start, bytes.length - start)).toString();
        } catch (CharacterCodingException notUtf8) {
            return new String(bytes, start, bytes.length - start, WINDOWS_WESTERN);
        }
    }

    private static boolean looksLikeText(byte[] bytes) {
        int end = Math.min(bytes.length, SNIFF_BYTES);
        for (int i = 0; i < end; i++) if (bytes[i] == 0) return false;
        return true;
    }

    private static boolean startsWith(byte[] bytes, int... mark) {
        if (bytes.length < mark.length) return false;
        for (int i = 0; i < mark.length; i++) if ((bytes[i] & 0xFF) != mark[i]) return false;
        return true;
    }
}
