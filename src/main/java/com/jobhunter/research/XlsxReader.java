package com.jobhunter.research;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.MathContext;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Attribute;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;
import org.jsoup.select.NodeTraversor;
import org.jsoup.select.NodeVisitor;

/**
 * A small reader for Excel .xlsx workbooks (a zip of XML parts), without extra libraries: sheet names, the text of
 * every cell (shared strings, rich text, inline strings, numbers, booleans, cached formula results) and each cell's
 * hyperlink.
 * <p>
 * Safety: only zip files are accepted; the file, every part and all parts together are capped once unpacked, so a
 * "zip bomb" cannot fill the memory; only .xml / .rels parts are kept (and capped again, as their parsed form is many
 * times larger); the XML is read by jsoup, which never loads DTDs or external entities. The work stays linear in the
 * size of the XML: each sheet part is read once, only the standard structure is followed (rows in sheetData, cells in
 * rows, own text only), hyperlink ranges only touch cells that exist, and cells and hyperlinks have a budget.
 */
public final class XlsxReader {

    /** The largest workbook read (also the upload limit of the endpoints that take one). */
    public static final long MAX_FILE = 25L * 1024 * 1024;
    static final long MAX_PART = 20L * 1024 * 1024;
    static final long MAX_TOTAL = 60L * 1024 * 1024;
    /** The XML kept is parsed into a tree about 50 times its size: one XML part and all of them are capped lower. */
    static final long MAX_XML_PART = 8L * 1024 * 1024;
    static final long MAX_XML_TOTAL = 16L * 1024 * 1024;
    static final int MAX_PARTS = 2000;
    static final int MAX_ROWS = 100_000;
    static final int MAX_COLS = 16_384;
    /** Filled cells in the whole workbook (a 200-company list has about 4,000). */
    static final int MAX_CELLS = 500_000;
    /** Work allowed for hyperlinks in the whole workbook: each link, each row of its range looked at, each cell linked. */
    static final int MAX_LINKED_CELLS = 200_000;
    /** Longest text still read as a number (Excel writes at most about 24 characters). */
    private static final int MAX_NUMBER_TEXT = 100;

    /** One cell: its text as Excel shows it (roughly), the number if it is one, and its hyperlink if it has one. */
    public record Cell(String text, Double number, String link) {
        static final Cell EMPTY = new Cell("", null, null);
    }

    /** One worksheet: cells by 0-based row and column. */
    public static final class Sheet {
        private final String name;
        private final TreeMap<Integer, TreeMap<Integer, Cell>> rows = new TreeMap<>();

        Sheet(String name) {
            this.name = name;
        }

        public String name() { return name; }

        /** Index of the last row with something in it, plus one (0 for an empty sheet). */
        public int rowCount() { return rows.isEmpty() ? 0 : rows.lastKey() + 1; }

        public Cell cell(int row, int col) {
            TreeMap<Integer, Cell> r = rows.get(row);
            Cell c = r == null ? null : r.get(col);
            return c == null ? Cell.EMPTY : c;
        }

        public String text(int row, int col) { return cell(row, col).text(); }

        /** The cells of one row by column (empty map for an empty row). */
        public Map<Integer, Cell> row(int row) {
            TreeMap<Integer, Cell> r = rows.get(row);
            return r == null ? Map.of() : Collections.unmodifiableMap(r);
        }

        /** @return true when the cell was empty before */
        boolean put(int row, int col, Cell c) {
            return rows.computeIfAbsent(row, k -> new TreeMap<>()).put(col, c) == null;
        }
    }

    /** The sheets in workbook order. */
    public record Workbook(List<Sheet> sheets) {
        public Optional<Sheet> sheet(String name) {
            return sheets.stream().filter(s -> s.name().trim().equalsIgnoreCase(name.trim())).findFirst();
        }
    }

    private record Rel(String type, String target, boolean external) {}

    /** What one workbook may still use: filled cells and cells with a hyperlink. */
    private static final class Budget {
        int cells = MAX_CELLS;
        int linkedCells = MAX_LINKED_CELLS;
    }

    private XlsxReader() {}

    public static Workbook read(Path file) throws IOException {
        if (Files.size(file) > MAX_FILE) throw new IllegalArgumentException("The Excel file is larger than 25 MB");
        return read(Files.readAllBytes(file));
    }

    /** @throws IllegalArgumentException when the bytes are not a readable .xlsx workbook */
    public static Workbook read(byte[] bytes) {
        if (bytes == null || bytes.length < 4 || bytes[0] != 'P' || bytes[1] != 'K' || bytes[2] != 3 || bytes[3] != 4) {
            throw new IllegalArgumentException("Not an Excel .xlsx file (in Excel: File > Save As > Excel Workbook)");
        }
        if (bytes.length > MAX_FILE) throw new IllegalArgumentException("The Excel file is larger than 25 MB");
        Map<String, byte[]> parts = unzip(bytes);
        try {
            return parse(parts);
        } catch (RuntimeException e) {
            if (e instanceof IllegalArgumentException) throw e;
            throw new IllegalArgumentException("Could not read the workbook: " + e.getMessage(), e);
        }
    }

    // ------------------------------------------------------------------ zip

    private static Map<String, byte[]> unzip(byte[] bytes) {
        Map<String, byte[]> parts = new HashMap<>();
        long total = 0;
        long xmlTotal = 0;
        int count = 0;
        byte[] buf = new byte[16 * 1024];
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                if (++count > MAX_PARTS) throw new IllegalArgumentException("The file has too many parts to be a workbook");
                String name = e.getName().replace('\\', '/').replaceFirst("^/+", "").toLowerCase(Locale.ROOT);
                // Every part is read (and counted) through the caps, even the ones that are not kept
                boolean keep = !e.isDirectory() && (name.endsWith(".xml") || name.endsWith(".rels"));
                ByteArrayOutputStream out = keep ? new ByteArrayOutputStream() : null;
                long size = 0;
                int n;
                while ((n = zip.read(buf)) > 0) {
                    size += n;
                    total += n;
                    if (keep) xmlTotal += n;
                    if (size > MAX_PART || total > MAX_TOTAL || (keep && (size > MAX_XML_PART || xmlTotal > MAX_XML_TOTAL))) {
                        throw new IllegalArgumentException("The file is too large once unpacked");
                    }
                    if (out != null) out.write(buf, 0, n);
                }
                if (out != null) parts.put(name, out.toByteArray());
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("Not a readable .xlsx file (" + e.getMessage() + ")", e);
        }
        return parts;
    }

    // ------------------------------------------------------------------ workbook

    private static Workbook parse(Map<String, byte[]> parts) {
        String wbPart = "xl/workbook.xml";
        for (Rel r : rels(parts, "").values()) {
            if (r.type().endsWith("/officeDocument") && !r.external()) wbPart = resolve("", r.target());
        }
        Document wb = xml(parts, wbPart);
        if (wb == null) throw new IllegalArgumentException("Not an Excel workbook (no workbook part inside)");
        String wbDir = dir(wbPart);
        Map<String, Rel> wbRels = rels(parts, wbPart);

        String sstPart = wbDir + "sharedStrings.xml";
        for (Rel r : wbRels.values()) if (r.type().endsWith("/sharedStrings")) sstPart = resolve(wbDir, r.target());
        List<String> shared = new ArrayList<>();
        Element sst = root(xml(parts, sstPart), "sst");
        if (sst != null) for (Element si : kids(sst, "si")) shared.add(richText(si));

        Budget budget = new Budget();
        Set<String> read = new HashSet<>();
        List<Sheet> sheets = new ArrayList<>();
        for (Element s : all(wb, "sheet")) {
            Rel r = wbRels.get(attr(s, "id"));
            if (r == null || r.external() || !r.type().endsWith("/worksheet")) continue; // chart sheets, dialogs, ...
            String part = resolve(wbDir, r.target());
            if (!read.add(part)) continue;                  // sheets never share a part: each part is read once
            Document doc = xml(parts, part);
            if (doc == null) continue;
            sheets.add(sheet(attr(s, "name"), doc, shared, rels(parts, part), budget));
        }
        return new Workbook(List.copyOf(sheets));
    }

    private static Sheet sheet(String name, Document doc, List<String> shared, Map<String, Rel> rels, Budget budget) {
        Sheet sheet = new Sheet(name);
        Element ws = root(doc, "worksheet");
        Element data = ws == null ? null : first(ws, "sheetData");
        int rowIdx = -1;
        // Only <worksheet><sheetData><row><c>: anything nested deeper is never read twice
        for (Element row : data == null ? List.<Element>of() : kids(data, "row")) {
            String rr = attr(row, "r");
            rowIdx = rr.matches("\\d{1,7}") ? Integer.parseInt(rr) - 1 : rowIdx + 1;
            if (rowIdx < 0 || rowIdx >= MAX_ROWS) break;
            int colIdx = -1;
            for (Element c : kids(row, "c")) {
                int[] ref = ref(attr(c, "r"));
                colIdx = ref == null ? colIdx + 1 : ref[1];
                if (colIdx >= MAX_COLS) break;
                Cell cell = cell(c, shared);
                if (cell != null && sheet.put(rowIdx, colIdx, cell) && --budget.cells < 0) {
                    throw new IllegalArgumentException("The workbook has more than " + MAX_CELLS + " filled cells");
                }
            }
        }
        // <hyperlinks><hyperlink ref="C2" r:id="rId1"/>: the address is in the sheet's relationships. A range links its
        // first cell and the cells in it that have something in them (an empty range adds nothing).
        for (Element h : all(doc, "hyperlink")) {
            if (budget.linkedCells <= 0) break;
            Rel r = rels.get(attr(h, "id"));
            if (r == null || r.target().isEmpty()) continue;                  // links inside the workbook
            String[] range = attr(h, "ref").split(":", 3);
            int[] a = ref(range[0]);
            int[] b = range.length > 1 ? ref(range[1]) : a;
            if (a == null || b == null) continue;
            int r0 = Math.min(a[0], b[0]), r1 = Math.max(a[0], b[0]), c0 = Math.min(a[1], b[1]), c1 = Math.max(a[1], b[1]);
            if (r0 < 0 || r0 >= MAX_ROWS || c0 >= MAX_COLS) continue;     // "A0" is no cell
            Cell first = sheet.cell(r0, c0);
            if (sheet.put(r0, c0, new Cell(first.text(), first.number(), r.target())) && --budget.cells < 0) {
                throw new IllegalArgumentException("The workbook has more than " + MAX_CELLS + " filled cells");
            }
            budget.linkedCells--;
            for (TreeMap<Integer, Cell> cells : sheet.rows.subMap(r0, true, r1, true).values()) {
                if (budget.linkedCells-- <= 0) return sheet;                  // every row looked at counts too
                for (Map.Entry<Integer, Cell> e : cells.subMap(c0, true, c1, true).entrySet()) {
                    if (budget.linkedCells-- <= 0) return sheet;
                    e.setValue(new Cell(e.getValue().text(), e.getValue().number(), r.target()));
                }
            }
        }
        return sheet;
    }

    private static final Pattern HYPERLINK_FORMULA = Pattern.compile("(?i)^\\s*HYPERLINK\\(\\s*\"([^\"]+)\"");

    private static Cell cell(Element c, List<String> shared) {
        String type = attr(c, "t");
        Element v = first(c, "v");
        String raw = v == null ? null : v.wholeOwnText();
        String text;
        Double number = null;
        switch (type) {
            case "s" -> {
                int i = raw != null && raw.trim().matches("\\d{1,9}") ? Integer.parseInt(raw.trim()) : -1;
                text = i >= 0 && i < shared.size() ? shared.get(i) : "";
            }
            case "inlineStr" -> {
                Element is = first(c, "is");
                text = is != null ? richText(is) : raw == null ? "" : unescape(raw);
            }
            case "str", "e", "d" -> text = raw == null ? "" : unescape(raw);
            case "b" -> text = raw == null ? "" : "1".equals(raw.trim()) ? "TRUE" : "FALSE";
            default -> {
                text = raw == null ? "" : raw.trim();
                BigDecimal d = decimal(text);
                if (d != null) {
                    number = d.doubleValue();
                    text = d.stripTrailingZeros().toPlainString();
                }
            }
        }
        String link = null;
        Element f = first(c, "f");
        if (f != null) {
            Matcher m = HYPERLINK_FORMULA.matcher(f.wholeOwnText());
            if (m.find()) link = m.group(1);
        }
        if (text.isEmpty() && number == null && link == null) return null;
        return new Cell(text, number, link);
    }

    /**
     * The number in a numeric cell, rounded like Excel shows it; null when it is not one. Only what a double can hold:
     * "1E999999999" would otherwise be printed as a billion digits.
     */
    static BigDecimal decimal(String text) {
        if (text.isEmpty() || text.length() > MAX_NUMBER_TEXT) return null;
        try {
            BigDecimal d = new BigDecimal(text).round(MathContext.DECIMAL64);
            long digitsBeforePoint = (long) d.precision() - d.scale();
            if (digitsBeforePoint > 309 || digitsBeforePoint < -330 || !Double.isFinite(d.doubleValue())) return null;
            return d;
        } catch (NumberFormatException | ArithmeticException e) {
            return null;                                       // not a number after all: the text stays
        }
    }

    /**
     * Text of a shared or inline string: the text of all its runs, without the phonetic (rPh) guides. One pass over
     * the element's content, each piece of text taken once (even when a malformed file nests the runs).
     */
    private static String richText(Element container) {
        StringBuilder sb = new StringBuilder();
        int[] phonetic = {0};
        NodeTraversor.traverse(new NodeVisitor() {
            @Override
            public void head(Node node, int depth) {
                if (node instanceof Element e) {
                    if (local(e).equals("rPh")) phonetic[0]++;
                } else if (node instanceof TextNode t && phonetic[0] == 0 && t.parent() instanceof Element p && local(p).equals("t")) {
                    sb.append(t.getWholeText());
                }
            }

            @Override
            public void tail(Node node, int depth) {
                if (node instanceof Element e && local(e).equals("rPh")) phonetic[0]--;
            }
        }, container);
        return unescape(sb.toString());
    }

    private static final Pattern ESCAPE = Pattern.compile("_x([0-9A-Fa-f]{4})_");

    /** Excel writes some characters as _xHHHH_ (e.g. _x000D_ for a carriage return). */
    static String unescape(String s) {
        if (s.indexOf("_x") < 0) return s;
        Matcher m = ESCAPE.matcher(s);
        StringBuilder sb = new StringBuilder();
        while (m.find()) m.appendReplacement(sb, Matcher.quoteReplacement(String.valueOf((char) Integer.parseInt(m.group(1), 16))));
        m.appendTail(sb);
        return sb.toString();
    }

    /** "C12" -> {11, 2} (0-based row, column); null when it is not a cell address. */
    static int[] ref(String ref) {
        if (ref == null) return null;
        Matcher m = CELL_REF.matcher(ref.trim());
        if (!m.matches()) return null;
        int col = 0;
        for (char ch : m.group(1).toUpperCase(Locale.ROOT).toCharArray()) col = col * 26 + (ch - 'A' + 1);
        return new int[] {Integer.parseInt(m.group(2)) - 1, col - 1};
    }

    private static final Pattern CELL_REF = Pattern.compile("\\$?([A-Za-z]{1,3})\\$?(\\d{1,7})");

    // ------------------------------------------------------------------ XML helpers

    private static Document xml(Map<String, byte[]> parts, String name) {
        byte[] b = parts.get(name.toLowerCase(Locale.ROOT));
        if (b == null) return null;
        try (InputStream in = new ByteArrayInputStream(b)) {
            // jsoup reads the encoding from the BOM / XML declaration and never fetches DTDs or entities
            return Jsoup.parse(in, null, "", Parser.xmlParser());
        } catch (IOException e) {
            throw new IllegalArgumentException("Could not read " + name, e);
        }
    }

    /** Relationships of a part: xl/workbook.xml -> xl/_rels/workbook.xml.rels ("" = the package's _rels/.rels). */
    private static Map<String, Rel> rels(Map<String, byte[]> parts, String part) {
        int slash = part.lastIndexOf('/');
        Document d = xml(parts, part.substring(0, slash + 1) + "_rels/" + part.substring(slash + 1) + ".rels");
        Map<String, Rel> out = new HashMap<>();
        if (d == null) return out;
        for (Element r : all(d, "Relationship")) {
            String target = attr(r, "Target").trim();
            if (target.length() > MAX_TARGET) continue;          // no real address or part name is that long
            out.put(attr(r, "Id"), new Rel(attr(r, "Type"), target, "External".equalsIgnoreCase(attr(r, "TargetMode"))));
        }
        return out;
    }

    private static final int MAX_TARGET = 4000;

    /** The root element of a part when it has the expected name ("worksheet", "sst"), else null. */
    private static Element root(Document d, String localName) {
        if (d == null) return null;
        for (Element e : d.children()) if (local(e).equals(localName)) return e;
        return null;
    }

    private static String dir(String part) {
        return part.substring(0, part.lastIndexOf('/') + 1);
    }

    /** A target relative to a part's folder ("worksheets/sheet1.xml", "../x.xml") or absolute ("/xl/x.xml"). */
    static String resolve(String baseDir, String target) {
        String path = target.startsWith("/") ? target.substring(1) : baseDir + target;
        Deque<String> out = new ArrayDeque<>();
        for (String seg : path.split("/")) {
            if (seg.isEmpty() || seg.equals(".")) continue;
            if (seg.equals("..")) {
                if (!out.isEmpty()) out.removeLast();
            } else {
                out.addLast(seg);
            }
        }
        return String.join("/", out).toLowerCase(Locale.ROOT);
    }

    /** Tag name without its namespace prefix ("x:c" -> "c"). */
    private static String local(Element e) {
        String n = e.tagName();
        return n.substring(n.indexOf(':') + 1);
    }

    private static List<Element> all(Element root, String localName) {
        List<Element> out = new ArrayList<>();
        for (Element e : root.getAllElements()) if (local(e).equals(localName)) out.add(e);
        return out;
    }

    private static List<Element> kids(Element parent, String localName) {
        List<Element> out = new ArrayList<>();
        for (Element e : parent.children()) if (local(e).equals(localName)) out.add(e);
        return out;
    }

    private static Element first(Element parent, String localName) {
        for (Element e : parent.children()) if (local(e).equals(localName)) return e;
        return null;
    }

    /** Attribute by local name, with or without a prefix ("r:id" is found as "id"). */
    private static String attr(Element e, String localName) {
        if (e.hasAttr(localName)) return e.attr(localName);
        for (Attribute a : e.attributes()) {
            String k = a.getKey();
            if (k.endsWith(":" + localName)) return a.getValue();
        }
        return "";
    }
}
