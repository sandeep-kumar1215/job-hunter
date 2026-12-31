package com.jobhunter.companies;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.jobhunter.research.XlsxReader;
import com.jobhunter.util.Text;

/**
 * Reads a companies file into plain rows: companies (name, careers page, LinkedIn page, industry, list source) and HR
 * contacts (a team inbox and an HR person per company). The file is an Excel workbook (.xlsx, such as
 * India-Tech-Hiring.xlsx: one table per sheet) or a CSV file (one table).
 * <p>
 * Tables are recognised by their headers, not by the sheet's name, and each column may have one of several headers
 * ("Hiring page", "Careers page", "Careers URL", ...: see Column). A table needs a company column. A table with an HR
 * column (team inbox, HR person or HR LinkedIn) holds HR contacts; any other table with a column this reader knows holds
 * companies. When the file has no companies table, an HR table with company columns gives the companies too, so one
 * sheet (or one CSV file) can hold everything. The sheets called "Companies" and "HR contacts" keep their role.
 * <p>
 * The header row may sit below a title block, and the columns may come in any order. Many cells are links whose text
 * is only a label ("Careers", "View profile"): the link's address is what is kept. Search shortcuts (a Google search
 * instead of a real page: "Search jobs", "Search profiles") are left out, so a search page is never stored as a careers
 * page. The template's example row is left out too. Nothing here touches the database or the network.
 */
public final class CompanyWorkbook {

    public static final String COMPANIES_SHEET = "Companies";
    public static final String CONTACTS_SHEET = "HR contacts";
    /** The header row is looked for in the first rows only (the research tool's workbook has 5 title rows). */
    static final int HEADER_SEARCH_ROWS = 30;
    /** The longest names kept, as the database columns allow (Company.name, Contact.company, Contact.name). */
    static final int MAX_NAME = 200;
    /** Industry, list source and the label of an e-mail's source. */
    static final int MAX_LABEL = 120;
    /** The longest web address kept (Company.careersUrl). */
    static final int MAX_ADDRESS = 1000;
    /** The longest e-mail address there is. */
    static final int MAX_EMAIL = 320;
    /** How many sheets that were not read an error message names, and how many cells of a header it quotes. */
    private static final int MAX_NAMED = 5;
    private static final int MAX_QUOTED_CELL = 40;

    /** The columns this reader knows, each with the headers it is found by (in any case; the first is the template's). */
    public enum Column {
        COMPANY("Company", "Company name", "Employer", "Organisation", "Organization"),
        CAREERS_PAGE("Hiring page", "Careers", "Careers page", "Careers URL", "Jobs page"),
        COMPANY_LINKEDIN("Company LinkedIn", "LinkedIn", "LinkedIn page", "LinkedIn URL"),
        INDUSTRY("Industry", "Sector", "Domain"),
        LIST_SOURCE("List source"),
        INBOX("Recruiting inbox", "HR email", "Recruiter email", "Careers email", "Email"),
        EMAIL_SOURCE("Email source"),
        HR_PERSON("HR lead", "HR name", "Recruiter", "Contact name"),
        HR_LINKEDIN("HR LinkedIn", "Recruiter LinkedIn", "Profile");

        private final List<String> headers;

        Column(String... headers) {
            this.headers = List.of(headers);
        }

        /** The header the template uses. */
        public String header() {
            return headers.get(0);
        }

        /** Every header this column is found by. */
        public List<String> headers() {
            return headers;
        }
    }

    /** Columns that say a table holds companies, and columns that say it holds HR contacts. */
    static final Set<Column> COMPANY_COLUMNS = EnumSet.of(Column.CAREERS_PAGE, Column.COMPANY_LINKEDIN, Column.INDUSTRY,
            Column.LIST_SOURCE);
    static final Set<Column> HR_COLUMNS = EnumSet.of(Column.INBOX, Column.HR_PERSON, Column.HR_LINKEDIN);

    /** What a table holds. */
    public enum Kind { COMPANIES, HR_CONTACTS }

    private static final String MAILTO = "mailto:";
    private static final XlsxReader.Cell NO_CELL = new XlsxReader.Cell("", null, null);

    /** Characters that take no room, such as the right-to-left marks around a name copied from LinkedIn. */
    private static final Pattern INVISIBLE = Pattern.compile("\\p{Cf}");
    private static final Pattern SPACES = Pattern.compile("[\\s\\p{Z}]+");
    /** An http(s) address with a host name that has a dot, and no user name or password in it. */
    private static final Pattern WEB_ADDRESS = Pattern.compile("(?i)https?://[^\\s/?#@]+\\.[^\\s/?#@]+(?:[/?#]\\S*)?");
    private static final Pattern HOST = Pattern.compile("(?i)^https?://([^/?#:@\\s]+)");
    /** Search pages: the research tool's shortcuts ("Search jobs", "Search LinkedIn", "Search profiles"). */
    private static final Pattern SEARCH_HOST = Pattern.compile(
            "(?:www\\.)?(?:google\\.[a-z.]{2,7}|bing\\.com|duckduckgo\\.com|search\\.yahoo\\.com)");
    private static final Pattern LINKEDIN_COMPANY = Pattern.compile(
            "(?i)https?://(?:(?:www|[a-z]{2})\\.)?linkedin\\.com/company/([\\p{L}\\p{N}_%.~-]{2,150})/?(?:[/?#]\\S*)?");
    /** Every header -> its column (after the patterns above: headerKey uses them). */
    private static final Map<String, Column> COLUMN_BY_HEADER = columnsByHeader();

    /** One company row; a value the file does not have (or only as a search shortcut) is null. */
    public record CompanyRow(int rowNumber, String name, String careersUrl, String linkedinUrl, String industry,
                             String listSource) {}

    /**
     * One HR contacts row: the company's team inbox with where it was found, and its HR person with the LinkedIn
     * profile. Either part may be missing (null).
     */
    public record ContactRow(int rowNumber, String company, String inbox, String emailSource, String emailSourceUrl,
                             String personName, String personLinkedinUrl) {}

    /**
     * What the file holds. rowsWithoutName: table rows that have no company name, left out. tables: what was read
     * ("Sheet \"Companies\": 1520 companies"); leftOut: the sheets that were not read, with the reason.
     */
    public record Rows(List<CompanyRow> companies, List<ContactRow> contacts, int rowsWithoutName, List<String> tables,
                       List<String> leftOut) {

        /** The rows alone, as a test or another reader makes them. */
        public Rows(List<CompanyRow> companies, List<ContactRow> contacts, int rowsWithoutName) {
            this(companies, contacts, rowsWithoutName, List.of(), List.of());
        }
    }

    /** One table to read: a worksheet of a workbook, or the rows of a CSV file. */
    interface Grid {
        /** "Sheet \"Companies\"" or "The CSV file", for messages. */
        String label();

        /** The sheet's name; null for a CSV file. */
        String sheetName();

        int rowCount();

        /** The cells of one row by column (empty for an empty row). */
        Map<Integer, XlsxReader.Cell> row(int row);

        default XlsxReader.Cell cell(int row, int col) {
            XlsxReader.Cell cell = row(row).get(col);
            return cell == null ? NO_CELL : cell;
        }
    }

    /** A worksheet of an .xlsx file. */
    private record SheetGrid(XlsxReader.Sheet sheet) implements Grid {
        public String label() { return "Sheet \"" + sheet.name() + "\""; }
        public String sheetName() { return sheet.name(); }
        public int rowCount() { return sheet.rowCount(); }
        public Map<Integer, XlsxReader.Cell> row(int row) { return sheet.row(row); }
    }

    /** The rows of a CSV file: text cells only (a CSV file has no links). */
    private record TextGrid(List<Map<Integer, XlsxReader.Cell>> rows) implements Grid {
        public String label() { return "The CSV file"; }
        public String sheetName() { return null; }
        public int rowCount() { return rows.size(); }
        public Map<Integer, XlsxReader.Cell> row(int row) { return row < rows.size() ? rows.get(row) : Map.of(); }
    }

    /** The header row of a table: its index and the column of every header this reader knows. */
    private record Header(int row, Map<Column, Integer> columns) {
        Integer column(Column column) {
            return columns.get(column);
        }

        boolean hasAny(Set<Column> wanted) {
            for (Column column : wanted) if (columns.containsKey(column)) return true;
            return false;
        }
    }

    /** A table that will be read, and what it holds. */
    private record Table(Grid grid, Header header, Kind kind) {}

    /** The rows of one table and how many of them had no company name. */
    private record TableRows<T>(List<T> rows, int withoutName) {}

    private CompanyWorkbook() {}

    /**
     * Reads an .xlsx workbook or a CSV file (told apart by their bytes, not by the file's name).
     *
     * @throws IllegalArgumentException when the file is neither, or no table in it can be read (the message says why)
     */
    public static Rows read(byte[] bytes) {
        if (isZip(bytes)) return readTables(sheets(XlsxReader.read(bytes)));
        if (isOldExcel(bytes)) {
            throw new IllegalArgumentException("This is an old Excel file (.xls). In Excel: File > Save As > Excel Workbook "
                    + "(.xlsx) or CSV, then choose that file");
        }
        return readTables(List.of(csvGrid(CsvFile.parse(bytes))));
    }

    // ------------------------------------------------------------------ the tables of a file

    private static Rows readTables(List<Grid> grids) {
        List<Table> tables = new ArrayList<>();
        List<String> leftOut = new ArrayList<>();
        for (Grid grid : grids) {
            Optional<Header> header = header(grid);
            if (header.isEmpty()) {
                leftOut.add(grid.label() + ": no \"Company\" column" + alsoAccepted(Column.COMPANY) + firstRow(grid));
                continue;
            }
            Kind kind = kind(grid, header.get());
            if (kind == null) {
                leftOut.add(grid.label() + ": a \"Company\" column, but no other column Job Hunter knows");
                continue;
            }
            tables.add(new Table(grid, header.get(), kind));
        }
        if (tables.isEmpty()) throw new IllegalArgumentException(nothingReadable(leftOut));
        return rowsOf(tables, leftOut);
    }

    private static Rows rowsOf(List<Table> tables, List<String> leftOut) {
        boolean hasCompanyTable = false;
        for (Table table : tables) if (table.kind() == Kind.COMPANIES) hasCompanyTable = true;
        List<CompanyRow> companies = new ArrayList<>();
        List<ContactRow> contacts = new ArrayList<>();
        List<String> read = new ArrayList<>();
        int withoutName = 0;
        for (Table table : tables) {
            int companiesBefore = companies.size();
            int contactsBefore = contacts.size();
            boolean companiesToo = table.kind() == Kind.HR_CONTACTS && !hasCompanyTable
                    && table.header().hasAny(COMPANY_COLUMNS);
            if (table.kind() == Kind.COMPANIES || companiesToo) {
                TableRows<CompanyRow> found = companyRows(table.grid(), table.header());
                companies.addAll(found.rows());
                withoutName += found.withoutName();
            }
            if (table.kind() == Kind.HR_CONTACTS) {
                TableRows<ContactRow> found = contactRows(table.grid(), table.header());
                contacts.addAll(found.rows());
                if (!companiesToo) withoutName += found.withoutName();   // a row without a name is counted once
            }
            read.add(describe(table, companies.size() - companiesBefore, contacts.size() - contactsBefore));
        }
        if (companies.isEmpty() && contacts.isEmpty()) {
            throw new IllegalArgumentException("Nothing to import: " + (withoutName > 0
                    ? withoutName + " rows have no company name" : "the file has its headers but no rows below them"));
        }
        return new Rows(List.copyOf(companies), List.copyOf(contacts), withoutName, List.copyOf(read), List.copyOf(leftOut));
    }

    /** The role of a table: by its sheet's name for the two classic sheets, otherwise by its headers; null = neither. */
    private static Kind kind(Grid grid, Header header) {
        String name = grid.sheetName() == null ? "" : grid.sheetName().trim();
        if (name.equalsIgnoreCase(COMPANIES_SHEET)) return Kind.COMPANIES;
        if (name.equalsIgnoreCase(CONTACTS_SHEET)) return Kind.HR_CONTACTS;
        if (header.hasAny(HR_COLUMNS)) return Kind.HR_CONTACTS;
        if (header.hasAny(COMPANY_COLUMNS)) return Kind.COMPANIES;
        return null;
    }

    private static String describe(Table table, int companies, int contacts) {
        List<String> parts = new ArrayList<>();
        if (table.kind() == Kind.COMPANIES || companies > 0) parts.add(companies + (companies == 1 ? " company" : " companies"));
        if (table.kind() == Kind.HR_CONTACTS) parts.add(contacts + (contacts == 1 ? " HR contacts row" : " HR contacts rows"));
        return table.grid().label() + ": " + String.join(" and ", parts);
    }

    private static String nothingReadable(List<String> leftOut) {
        List<String> named = leftOut.size() > MAX_NAMED ? leftOut.subList(0, MAX_NAMED) : leftOut;
        return "Job Hunter found no table it can read in this file. " + String.join("; ", named) + ". A table needs a "
                + "\"Company\" column" + alsoAccepted(Column.COMPANY) + " and one more column it knows: "
                + headersOf(COMPANY_COLUMNS) + " for companies, or " + headersOf(HR_COLUMNS) + " for HR contacts. "
                + "Download the template to start from the right headers.";
    }

    private static String alsoAccepted(Column column) {
        return " (also accepted: " + String.join(", ", column.headers().subList(1, column.headers().size())) + ")";
    }

    private static String headersOf(Set<Column> columns) {
        List<String> headers = new ArrayList<>();
        for (Column column : columns) headers.add(column.header());
        return String.join(", ", headers);
    }

    /**
     * ". Its header row seems to be: Name, Website": the fullest of the first rows (a header usually is), so the admin
     * sees what the reader found instead of a "Company" column; "" for an empty sheet.
     */
    private static String firstRow(Grid grid) {
        List<String> fullest = List.of();
        for (int row = 0; row < Math.min(grid.rowCount(), HEADER_SEARCH_ROWS); row++) {
            List<String> cells = new ArrayList<>();
            for (XlsxReader.Cell cell : grid.row(row).values()) {
                String text = clean(cell.text());
                if (!text.isEmpty()) cells.add(Text.cut(text, MAX_QUOTED_CELL));
            }
            if (cells.size() > fullest.size()) fullest = cells;
        }
        if (fullest.isEmpty()) return "";
        List<String> quoted = fullest.size() > MAX_NAMED * 2 ? fullest.subList(0, MAX_NAMED * 2) : fullest;
        return ". Its header row seems to be: " + String.join(", ", quoted);
    }

    // ------------------------------------------------------------------ the two kinds of table

    private static TableRows<CompanyRow> companyRows(Grid grid, Header header) {
        List<CompanyRow> rows = new ArrayList<>();
        int withoutName = 0;
        for (int row = header.row() + 1; row < grid.rowCount(); row++) {
            if (grid.row(row).isEmpty()) continue;
            String name = text(cell(grid, row, header.column(Column.COMPANY)), MAX_NAME);
            if (name == null) {
                withoutName++;
                continue;
            }
            if (CompanyTemplate.isExample(name)) continue;
            rows.add(new CompanyRow(row + 1, name,
                    webPage(cell(grid, row, header.column(Column.CAREERS_PAGE))),
                    linkedinCompanyPage(cell(grid, row, header.column(Column.COMPANY_LINKEDIN))),
                    text(cell(grid, row, header.column(Column.INDUSTRY)), MAX_LABEL),
                    text(cell(grid, row, header.column(Column.LIST_SOURCE)), MAX_LABEL)));
        }
        return new TableRows<>(rows, withoutName);
    }

    private static TableRows<ContactRow> contactRows(Grid grid, Header header) {
        List<ContactRow> rows = new ArrayList<>();
        int withoutName = 0;
        for (int row = header.row() + 1; row < grid.rowCount(); row++) {
            if (grid.row(row).isEmpty()) continue;
            String company = text(cell(grid, row, header.column(Column.COMPANY)), MAX_NAME);
            if (company == null) {
                withoutName++;
                continue;
            }
            if (CompanyTemplate.isExample(company)) continue;
            XlsxReader.Cell source = cell(grid, row, header.column(Column.EMAIL_SOURCE));
            ContactRow contact = new ContactRow(row + 1, company,
                    emailAddress(cell(grid, row, header.column(Column.INBOX))),
                    text(source, MAX_LABEL), webPage(source),
                    text(cell(grid, row, header.column(Column.HR_PERSON)), MAX_NAME),
                    webPage(cell(grid, row, header.column(Column.HR_LINKEDIN))));
            if (contact.inbox() != null || contact.personName() != null || contact.personLinkedinUrl() != null) rows.add(contact);
        }
        return new TableRows<>(rows, withoutName);
    }

    /** The first row with a company column ("Company", "Employer", ...): the table's header. */
    private static Optional<Header> header(Grid grid) {
        int last = Math.min(grid.rowCount(), HEADER_SEARCH_ROWS);
        for (int row = 0; row < last; row++) {
            Map<Column, Integer> columns = new EnumMap<>(Column.class);
            for (Map.Entry<Integer, XlsxReader.Cell> cell : new TreeMap<>(grid.row(row)).entrySet()) {
                Column column = COLUMN_BY_HEADER.get(headerKey(cell.getValue().text()));
                if (column != null) columns.putIfAbsent(column, cell.getKey());    // the leftmost one counts
            }
            if (columns.containsKey(Column.COMPANY)) return Optional.of(new Header(row, columns));
        }
        return Optional.empty();
    }

    /** "  HR E-mail: " -> "hr email": how a header is compared. */
    static String headerKey(String text) {
        String key = clean(text).toLowerCase(Locale.ROOT).replace("e-mail", "email");
        while (key.endsWith(":") || key.endsWith("*")) key = key.substring(0, key.length() - 1).trim();
        return key;
    }

    private static Map<String, Column> columnsByHeader() {
        Map<String, Column> byHeader = new HashMap<>();
        for (Column column : Column.values()) {
            for (String header : column.headers()) byHeader.put(headerKey(header), column);
        }
        return Collections.unmodifiableMap(byHeader);
    }

    // ------------------------------------------------------------------ the two file types

    private static List<Grid> sheets(XlsxReader.Workbook workbook) {
        List<Grid> grids = new ArrayList<>();
        for (XlsxReader.Sheet sheet : workbook.sheets()) grids.add(new SheetGrid(sheet));
        return grids;
    }

    /** A CSV file's rows as a grid of text cells (empty cells left out, as in a worksheet). */
    private static Grid csvGrid(List<List<String>> lines) {
        List<Map<Integer, XlsxReader.Cell>> rows = new ArrayList<>();
        for (List<String> line : lines) {
            Map<Integer, XlsxReader.Cell> row = new TreeMap<>();
            for (int col = 0; col < line.size(); col++) {
                String text = line.get(col);
                if (!clean(text).isEmpty()) row.put(col, new XlsxReader.Cell(text, null, null));
            }
            rows.add(row);
        }
        return new TextGrid(rows);
    }

    /** An .xlsx file is a zip archive: it starts with "PK", 3, 4. */
    private static boolean isZip(byte[] bytes) {
        return bytes != null && bytes.length >= 4 && bytes[0] == 'P' && bytes[1] == 'K' && bytes[2] == 3 && bytes[3] == 4;
    }

    /** The old binary .xls format (an OLE2 file: D0 CF 11 E0). */
    private static boolean isOldExcel(byte[] bytes) {
        return bytes != null && bytes.length >= 4 && (bytes[0] & 0xFF) == 0xD0 && (bytes[1] & 0xFF) == 0xCF
                && (bytes[2] & 0xFF) == 0x11 && (bytes[3] & 0xFF) == 0xE0;
    }

    // ------------------------------------------------------------------ cells

    /** The cell in this column; an empty cell when the table has no such column. */
    private static XlsxReader.Cell cell(Grid grid, int row, Integer column) {
        return column == null ? NO_CELL : grid.cell(row, column);
    }

    /** The cell's text, cleaned and cut to max characters; null when it is empty. */
    private static String text(XlsxReader.Cell cell, int max) {
        String text = clean(cell.text());
        return text.isEmpty() ? null : Text.cut(text, max);
    }

    /** Invisible characters removed, every run of spaces (also non-breaking ones) made one space, trimmed. */
    static String clean(String text) {
        if (text == null) return "";
        String visible = INVISIBLE.matcher(text).replaceAll("");
        return SPACES.matcher(visible).replaceAll(" ").trim();
    }

    /** Where a cell points: its link, or its text when the text is an address itself. */
    private static String address(XlsxReader.Cell cell) {
        if (cell.link() != null && !cell.link().isBlank()) return cell.link().trim();
        String text = clean(cell.text());
        return text.isEmpty() ? null : text;
    }

    /** A real web page (http or https) that is not a search shortcut; null for anything else. */
    static String webPage(XlsxReader.Cell cell) {
        String url = address(cell);
        if (url == null || url.length() > MAX_ADDRESS || !WEB_ADDRESS.matcher(url).matches()) return null;
        return isSearchShortcut(url) ? null : url;
    }

    /** The cell's e-mail address as written, or the address of its mailto: link; null when there is none. */
    private static String emailAddress(XlsxReader.Cell cell) {
        String text = text(cell, MAX_EMAIL);
        if (text != null) return text;
        String link = cell.link() == null ? "" : cell.link().trim();
        if (!link.regionMatches(true, 0, MAILTO, 0, MAILTO.length())) return null;
        String email = link.substring(MAILTO.length()).trim();
        return email.isEmpty() ? null : Text.cut(email, MAX_EMAIL);
    }

    /** "https://in.linkedin.com/company/Acme?trk=x" -> "https://www.linkedin.com/company/acme/"; null for anything else. */
    static String linkedinCompanyPage(XlsxReader.Cell cell) {
        String url = address(cell);
        if (url == null) return null;
        Matcher m = LINKEDIN_COMPANY.matcher(url);
        if (!m.matches()) return null;
        return "https://www.linkedin.com/company/" + m.group(1).toLowerCase(Locale.ROOT) + "/";
    }

    /** True for a search page (Google, Bing, DuckDuckGo, Yahoo) instead of a real page. */
    static boolean isSearchShortcut(String url) {
        String host = host(url);
        return host != null && SEARCH_HOST.matcher(host).matches();
    }

    /** "https://Careers.Acme.com/jobs" -> "careers.acme.com"; null when it is not an http(s) address. */
    static String host(String url) {
        if (url == null) return null;
        Matcher m = HOST.matcher(url.trim());
        return m.find() ? m.group(1).toLowerCase(Locale.ROOT) : null;
    }
}
