package com.jobhunter.research;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.jobhunter.model.Company;
import com.jobhunter.search.PageResult;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserService;
import com.jobhunter.service.CompanyService;
import com.jobhunter.service.IngestService;
import com.jobhunter.service.SettingsStore;
import com.jobhunter.source.ats.AtsFeeds;
import com.jobhunter.util.Json;
import com.jobhunter.util.Text;

import tools.jackson.databind.JsonNode;

/**
 * The admin's research workbook (data/research/company-lists.xlsx: "Salesforce companies", "SDE companies" and their
 * "Read me" sheets) as company lists in the app, joined with the jobs found right now.
 * The lists are shared by everybody; each user keeps his own "My status" per company (ResearchStatus). The workbook's
 * "My status" column is the admin's status until he sets one in the app.
 * Imported at start-up when the file changed, and on demand (admin only). A status set in the app survives a re-import.
 */
@Service
public class ResearchService {

    private static final Logger log = LoggerFactory.getLogger(ResearchService.class);

    public static final String DEFAULT_STATUS = "Not checked";
    public static final List<String> STATUSES = List.of(DEFAULT_STATUS, "Interested", "Applied", "Referral asked",
            "Interviewing", "Not interested");
    /** "Matching jobs" = relevant to your skills and scoring at least this (the Jobs tab's default minimum). */
    static final int MATCH_SCORE = 40;
    private static final String FILE_TIME = "research.fileTime";
    private static final String IMPORTED_AT = "research.importedAt";
    private static final int MAX_DETAIL_COLUMNS = 25;
    /** Companies per list (your workbook has 200), and the JSON of one row's other columns and links (it uses under
     * 1,000 characters; the columns hold 100,000 / 50,000): together they keep an import's memory small. */
    static final int MAX_LIST_ROWS = 2000;
    static final int MAX_DETAILS_JSON = 20_000;
    static final int MAX_LINKS_JSON = 10_000;
    private static final int MAX_README = 190_000;
    private static final Pattern SALESFORCE_WORDS = Pattern.compile("\\b(salesforce|sfdc|apex|lwc|lightning)\\b");
    private static final Pattern NUMBER = Pattern.compile("\\d+(?:[.,]\\d+)?");

    /** A research row as the job cards need it. */
    public record Hit(Long id, ResearchList list, int rank, String company, Double payMin, Double payMax) {}

    /** What a job card shows from your research: the pay estimate and the company's rank in your lists. */
    public record JobFacts(String pay, String rank) {}

    public record ImportResult(int salesforce, int sde, int readmes, Instant importedAt, String message) {}

    /** One list sheet, read and checked before anything is stored. */
    record Parsed(String sheet, List<ResearchRow> rows, List<Map<String, String>> columns) {}

    private record Prepared(Map<ResearchList, Parsed> lists, Map<ResearchList, ResearchText> readmes) {}

    /** What one import or upload did to a list. */
    public record MergeResult(int added, int updated, int removed, int total) {}

    private final ResearchRowRepository rows;
    private final ResearchTextRepository texts;
    private final ResearchStatusRepository statuses;
    private final CompanyListRepository lists;
    private final ListJobCounts jobCounts;
    private final AppUserService users;
    private final SettingsStore settings;
    private final CompanyService companies;
    private final TransactionTemplate tx;
    private final Path file;
    private final Path downloadsFile;
    private volatile Map<ResearchList, Map<String, Hit>> index = Map.of();

    public ResearchService(ResearchRowRepository rows, ResearchTextRepository texts, ResearchStatusRepository statuses,
                           CompanyListRepository lists, ListJobCounts jobCounts,
                           AppUserService users, SettingsStore settings, CompanyService companies,
                           PlatformTransactionManager tm,
                           @Value("${jobhunter.research.file:data/research/company-lists.xlsx}") String file,
                           @Value("${jobhunter.research.downloads-file:${user.home}/Downloads/Salesforce_Developer_Job_Market_200_Companies.xlsx}")
                           String downloadsFile) {
        this.rows = rows;
        this.texts = texts;
        this.statuses = statuses;
        this.lists = lists;
        this.jobCounts = jobCounts;
        this.users = users;
        this.settings = settings;
        this.companies = companies;
        this.tx = new TransactionTemplate(tm);
        this.file = Path.of(file);
        this.downloadsFile = Text.blank(downloadsFile) ? null : Path.of(downloadsFile);
    }

    // ------------------------------------------------------------------ import

    /** Imports the workbook when it changed since the last import; never stops the app from starting. */
    @EventListener(ApplicationReadyEvent.class)
    @Order(5)
    public void onStartup() {
        try {
            copyFromDownloadsIfMissing();
            if (Files.isRegularFile(file)) {
                long time = Files.getLastModifiedTime(file).toMillis();
                String last = settings.get(FILE_TIME).orElse("");
                // Only a changed (or never imported) file: lists the admin deleted on purpose are not filled again
                if (!last.equals(String.valueOf(time))) {
                    log.info("Company lists: {}", importNow().message());
                }
            }
        } catch (Exception | OutOfMemoryError | StackOverflowError e) {
            // Anything thrown from here would make Spring stop the whole app: a bad workbook keeps the last good import
            log.warn("Could not import the company lists from {}: {}", file.toAbsolutePath(), e.toString());
        }
        try {
            reindex();                                          // the job cards use the lists already stored
        } catch (RuntimeException e) {
            log.warn("Could not load the company lists: {}", e.toString());
        }
    }

    /** Reads data/research/company-lists.xlsx again (copied from Downloads the first time). */
    public ImportResult importNow() throws IOException {
        copyFromDownloadsIfMissing();
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("No workbook yet: use \"Upload new Excel\" or put it at " + file.toAbsolutePath());
        }
        Prepared p = prepare(XlsxReader.read(file));
        return store(p, Files.getLastModifiedTime(file).toMillis());
    }

    /** Checks an uploaded workbook, saves it as data/research/company-lists.xlsx (the old one is kept as *.previous.xlsx) and imports it. */
    public ImportResult upload(byte[] bytes) throws IOException {
        Prepared p = prepare(XlsxReader.read(bytes));       // nothing is saved when the file is not right
        Path target = file.toAbsolutePath();
        Files.createDirectories(target.getParent());
        Path tmp = Files.createTempFile(target.getParent(), "upload-", ".tmp");
        try {
            Files.write(tmp, bytes);
            if (Files.exists(target)) {
                String name = target.getFileName().toString().replaceFirst("(?i)\\.xlsx$", "");
                Files.copy(target, target.resolveSibling(name + ".previous.xlsx"), StandardCopyOption.REPLACE_EXISTING);
            }
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
        return store(p, Files.getLastModifiedTime(target).toMillis());
    }

    private void copyFromDownloadsIfMissing() throws IOException {
        if (Files.exists(file) || downloadsFile == null || !Files.isRegularFile(downloadsFile)) return;
        Files.createDirectories(file.toAbsolutePath().getParent());
        Files.copy(downloadsFile, file, StandardCopyOption.COPY_ATTRIBUTES);
        log.info("Copied your research workbook {} to {}", downloadsFile, file.toAbsolutePath());
    }

    private static Prepared prepare(XlsxReader.Workbook wb) {
        Map<ResearchList, Parsed> sheets = new EnumMap<>(ResearchList.class);
        Map<ResearchList, ResearchText> readmes = new EnumMap<>(ResearchList.class);
        for (ResearchList l : ResearchList.WORKBOOK_SHEETS) {
            listSheet(wb, l).ifPresent(s -> sheets.put(l, parse(s, l)));
            wb.sheets().stream().filter(s -> isReadme(s.name()) && mentions(s.name(), l)).findFirst()
                    .ifPresent(s -> readmes.put(l, new ResearchText("readme:" + l, Text.cut(s.name(), 200), readmeText(s))));
        }
        if (sheets.isEmpty()) {
            throw new IllegalArgumentException("This workbook has neither a \"Salesforce companies\" nor an \"SDE companies\" sheet");
        }
        return new Prepared(sheets, readmes);
    }

    private synchronized ImportResult store(Prepared p, long fileTime) {
        Instant now = Instant.now();
        Map<ResearchList, Integer> counts = new EnumMap<>(ResearchList.class);
        Long workbookOwner = workbookOwnerId();
        tx.executeWithoutResult(st -> {
            for (Map.Entry<ResearchList, Parsed> e : p.lists().entrySet()) {
                CompanyList target = workbookList(e.getKey());          // created again when the admin deleted it
                counts.put(e.getKey(), merge(target, e.getValue().rows(), workbookOwner, true).total());
                target.setColumns(Json.write(e.getValue().columns()));
                target.setUpdatedAt(now);
                lists.save(target);
            }
            texts.saveAll(p.readmes().values());
            settings.set(FILE_TIME, String.valueOf(fileTime));
            settings.set(IMPORTED_AT, now.toString());
        });
        reindex();
        int sf = counts.getOrDefault(ResearchList.SALESFORCE, 0), sde = counts.getOrDefault(ResearchList.SDE, 0);
        String msg = "Imported " + (p.lists().containsKey(ResearchList.SALESFORCE) ? sf + " Salesforce" : "")
                + (p.lists().size() == 2 ? " and " : "") + (p.lists().containsKey(ResearchList.SDE) ? sde + " SDE" : "")
                + " companies" + (p.readmes().isEmpty() ? "" : " and " + p.readmes().size() + " read-me sheet(s)");
        return new ImportResult(sf, sde, p.readmes().size(), now, msg);
    }

    /** The list a workbook sheet fills; created (visible, at the end) when there is none, e.g. the admin deleted it. */
    private CompanyList workbookList(ResearchList sheet) {
        return lists.findFirstByWorkbookSheetOrderByIdAsc(sheet).orElseGet(() -> {
            int next = 0;
            for (CompanyList l : lists.findAll()) next = Math.max(next, l.getSortOrder() + 1);
            return lists.save(CompanyList.forWorkbookSheet(sheet, next, "workbook import"));
        });
    }

    /**
     * A sheet the admin uploaded into one list (CompanyListService.upload): merged like the workbook, and the list's
     * columns become the file's (with removeMissing) or the file's added to the ones it had.
     */
    synchronized MergeResult storeUpload(CompanyList target, Parsed parsed, boolean removeMissing) {
        Long workbookOwner = workbookOwnerId();
        MergeResult result = tx.execute(st -> {
            MergeResult m = merge(target, parsed.rows(), workbookOwner, removeMissing);
            List<Map<String, String>> columns = new ArrayList<>(parsed.columns());
            if (!removeMissing) {
                Set<String> keys = new LinkedHashSet<>();
                for (Map<String, String> c : columns) keys.add(c.get("key"));
                for (Map<String, String> c : CompanyListService.columnsOf(target)) if (keys.add(c.get("key"))) columns.add(c);
            }
            target.setColumns(Json.write(columns));
            target.setUpdatedAt(Instant.now());
            lists.save(target);
            return m;
        });
        reindex();
        return result;
    }

    /**
     * Puts the rows just read into one list, matched by company. With removeMissing the list becomes the sheet: rows
     * gone from it are removed with everybody's statuses for them; without, they stay as they are.
     * A status set in the app survives ("Not checked" in the workbook never overwrites it), unless the workbook's own
     * value was changed in Excel since the last import: then the newer Excel value wins over the owner's in-app status.
     *
     * @param workbookOwner the admin's user id (null before the first admin exists)
     */
    private MergeResult merge(CompanyList target, List<ResearchRow> fresh, Long workbookOwner, boolean removeMissing) {
        // Matched by company; two rows with the same company key (e.g. "IBM" and "IBM India") pair up in rank order,
        // so an import never adds a row that is already there and every row left over is removed
        ResearchList sheet = CompanyListService.sheetOf(target);
        Map<String, ArrayDeque<ResearchRow>> old = new HashMap<>();
        List<ResearchRow> before = new ArrayList<>(rows.findByListIdOrderByRankAscIdAsc(target.getId()));
        before.sort(Comparator.comparing(ResearchRow::getRank, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(ResearchRow::getId, Comparator.nullsLast(Comparator.naturalOrder())));
        for (ResearchRow r : before) old.computeIfAbsent(matchKey(r), k -> new ArrayDeque<>()).add(r);
        List<ResearchRow> keep = new ArrayList<>();
        List<Long> changedInExcel = new ArrayList<>();
        int added = 0;
        for (ResearchRow f : fresh) {
            ArrayDeque<ResearchRow> same = old.get(matchKey(f));
            ResearchRow r = same == null ? null : same.poll();
            if (r == null) {
                r = f;                                    // a new company: its status is the workbook's (sheetStatus)
                r.setListId(target.getId());
                r.setList(sheet);
                added++;
            } else {
                r.setList(sheet);
                r.setRank(f.getRank());
                r.setCompany(f.getCompany());
                r.setCompanyKey(f.getCompanyKey());
                r.setCareersUrl(f.getCareersUrl());
                r.setPayMin(f.getPayMin());
                r.setPayMax(f.getPayMax());
                r.setPayMid(f.getPayMid());
                r.setCategory(f.getCategory());
                r.setDetails(f.getDetails());
                r.setLinks(f.getLinks());
                if (editedInExcel(r.getSheetStatus(), f.getSheetStatus())) {
                    changedInExcel.add(r.getId());
                    r.setStatusChangedAt(null);           // also wins over a status from before users existed
                }
                r.setSheetStatus(f.getSheetStatus());
            }
            keep.add(r);
        }
        List<ResearchRow> gone = new ArrayList<>();
        old.values().forEach(gone::addAll);
        if (workbookOwner != null && !changedInExcel.isEmpty()) statuses.deleteForUserAndRows(workbookOwner, changedInExcel);
        rows.saveAll(keep);
        if (!removeMissing) return new MergeResult(added, keep.size() - added, 0, keep.size() + gone.size());
        if (!gone.isEmpty()) statuses.deleteForRows(gone.stream().map(ResearchRow::getId).toList());
        rows.deleteAll(gone);
        return new MergeResult(added, keep.size() - added, gone.size(), keep.size());
    }

    /** True when the workbook's own status was changed in Excel since the last import (blank / "Not checked" never counts). */
    static boolean editedInExcel(String atLastImport, String fromSheet) {
        return !isDefault(fromSheet) && !fromSheet.equalsIgnoreCase(Text.firstNonBlank(atLastImport, DEFAULT_STATUS));
    }

    /** The workbook is the admin's own research file (the first admin's); null before he exists. */
    private Long workbookOwnerId() {
        AppUser admin = users.admin();
        return admin == null ? null : admin.getId();
    }

    private static boolean isDefault(String status) {
        return Text.blank(status) || status.trim().equalsIgnoreCase(DEFAULT_STATUS);
    }

    private static String matchKey(ResearchRow r) {
        return Text.blank(r.getCompanyKey()) ? "#" + Text.norm(r.getCompany()) : r.getCompanyKey();
    }

    // ------------------------------------------------------------------ reading the sheets

    /** "Salesforce companies" / "SDE companies", or another sheet whose name mentions the list (not a read-me). */
    static Optional<XlsxReader.Sheet> listSheet(XlsxReader.Workbook wb, ResearchList l) {
        return wb.sheet(l == ResearchList.SALESFORCE ? "Salesforce companies" : "SDE companies")
                .or(() -> wb.sheets().stream().filter(s -> !isReadme(s.name()) && mentions(s.name(), l)).findFirst());
    }

    private static boolean isReadme(String name) {
        String n = Text.norm(name);
        return n.startsWith("read me") || n.startsWith("readme");
    }

    private static boolean mentions(String name, ResearchList l) {
        String n = " " + Text.norm(name) + " ";
        return l == ResearchList.SALESFORCE ? n.contains("salesforce") || n.contains("sfdc")
                : n.contains(" sde ") || n.contains(" sdes ") || n.contains("software engineer");
    }

    /** Stable keys for the workbook's columns (so a renamed or re-dated header still lands in the same place). */
    static String columnKey(String header) {
        String h = Text.norm(header);
        if (h.equals("rank") || h.equals("#") || h.equals("no") || h.equals("s no") || h.equals("sl no")
                || h.equals("sr no") || h.equals("serial no") || h.equals("position")) return "rank";
        if (h.equals("company") || h.equals("company name") || h.equals("companies") || h.equals("organisation")
                || h.equals("organization") || h.equals("employer") || h.equals("firm")) return "company";
        if (h.startsWith("careers page") || h.equals("careers") || h.equals("career page") || h.equals("careers url")
                || h.equals("careers link") || h.equals("career site") || h.equals("careers site") || h.equals("jobs page")
                || h.equals("career url")) return "careersPage";
        if (h.contains("ctc min") || h.startsWith("min")) return "payMin";
        if (h.contains("ctc max") || h.startsWith("max")) return "payMax";
        if (h.startsWith("mid")) return "payMid";
        if (h.equals("category")) return "category";
        if (h.startsWith("my status") || h.equals("status")) return "myStatus";
        if (h.startsWith("basis")) return "basis";
        if (h.startsWith("key skills") || h.startsWith("tech stack") || h.equals("skills")) return "skills";
        if (h.startsWith("typical title")) return "title";
        if (h.contains("hubs")) return "hubs";
        if (h.startsWith("level")) return "level";
        if (h.startsWith("java")) return "javaFit";
        if (h.startsWith("interview")) return "interview";
        if (h.startsWith("hiring")) return "hiring";
        if (h.startsWith("linkedin")) return "linkedin";
        if (h.startsWith("careers link check")) return "linkCheck";
        if (h.startsWith("salary note")) return "salaryNote";
        if (h.startsWith("salary source")) return "salarySource";
        if (h.startsWith("notes") || h.equals("note") || h.equals("remarks") || h.equals("comments")) return "notes";
        return Text.cut(header.trim(), 80);              // any other column keeps its own header
    }

    /** The row of the column headers: the first of the first ten rows with a "Company" column; -1 for none. */
    private static int headerRow(XlsxReader.Sheet s) {
        for (int r = 0; r < Math.min(10, s.rowCount()); r++) {
            for (XlsxReader.Cell c : s.row(r).values()) {
                if (columnKey(head(c.text(), 200)).equals("company")) return r;
            }
        }
        return -1;
    }

    /** True for a sheet that holds a company list (a "Company" column near the top; not a read-me). */
    static boolean hasCompanyHeader(XlsxReader.Sheet s) {
        return !isReadme(s.name()) && headerRow(s) >= 0;
    }

    static Parsed parse(XlsxReader.Sheet s, ResearchList list) {
        int header = headerRow(s);
        if (header < 0) throw new IllegalArgumentException("Sheet \"" + Text.cut(s.name(), 100) + "\" has no \"Company\" column");
        Map<Integer, String> keys = new TreeMap<>();
        List<Map<String, String>> columns = new ArrayList<>();
        int extra = 0;
        for (Map.Entry<Integer, XlsxReader.Cell> e : s.row(header).entrySet()) {
            String h = head(e.getValue().text(), 200).trim();
            if (h.isEmpty()) continue;
            String k = columnKey(h);
            if (keys.containsValue(k)) k = Text.cut(h, 80);          // two columns that look alike stay apart
            if (keys.containsValue(k) || (!FIXED.contains(k) && ++extra > MAX_DETAIL_COLUMNS)) continue;
            keys.put(e.getKey(), k);
            columns.add(Map.of("key", k, "header", Text.cut(h, 120)));
        }
        List<ResearchRow> out = new ArrayList<>();
        for (int r = header + 1; r < s.rowCount(); r++) {
            if (s.row(r).isEmpty()) continue;
            ResearchRow row = new ResearchRow();
            row.setList(list);
            Map<String, String> details = new LinkedHashMap<>();
            Map<String, String> links = new LinkedHashMap<>();
            String status = null;
            for (Map.Entry<Integer, String> e : keys.entrySet()) {
                XlsxReader.Cell c = s.cell(r, e.getKey());
                // At most a few thousand characters of a cell (one long shared text can fill thousands of cells)
                String text = head(c.text(), 4000).replace('\u00a0', ' ').trim();
                String link = webLink(c.link());
                switch (e.getValue()) {
                    case "rank" -> row.setRank(c.number() != null ? rank(c.number()) : firstInt(text));
                    case "company" -> row.setCompany(Text.cut(text.replaceAll("\\s+", " "), 200));
                    case "careersPage" -> row.setCareersUrl(Text.cut(link != null ? link : webLink(text), 1000));
                    case "payMin" -> row.setPayMin(number(c, text));
                    case "payMax" -> row.setPayMax(number(c, text));
                    case "payMid" -> row.setPayMid(number(c, text));
                    case "category" -> row.setCategory(Text.cut(text, 120));
                    case "myStatus" -> status = text;
                    default -> {
                        if (!text.isEmpty()) details.put(e.getValue(), Text.cut(text, 2000));
                        if (link != null) links.put(e.getValue(), Text.cut(link, 1000));
                    }
                }
            }
            if (Text.blank(row.getCompany())) continue;                       // notes or totals under the table
            if (out.size() >= MAX_LIST_ROWS) {
                throw new IllegalArgumentException("Sheet \"" + Text.cut(s.name(), 100) + "\" has more than " + MAX_LIST_ROWS + " companies");
            }
            if (row.getRank() == null) row.setRank(out.size() + 1);
            if (row.getPayMid() == null && row.getPayMin() != null && row.getPayMax() != null) {
                row.setPayMid((row.getPayMin() + row.getPayMax()) / 2);
            }
            row.setCompanyKey(Text.cut(IngestService.companyKey(row.getCompany()), 200));
            row.setDetails(jsonWithin(details, MAX_DETAILS_JSON));
            row.setLinks(jsonWithin(links, MAX_LINKS_JSON));
            row.setSheetStatus(Text.blank(status) ? DEFAULT_STATUS : Text.cut(status.replaceAll("\\s+", " "), 60));
            out.add(row);
        }
        return new Parsed(s.name(), out, columns);
    }

    private static final java.util.Set<String> FIXED = java.util.Set.of("rank", "company", "careersPage", "payMin",
            "payMax", "payMid", "category", "myStatus", "basis", "skills", "title", "hubs", "level", "javaFit", "interview",
            "hiring", "linkedin", "linkCheck", "salaryNote", "salarySource", "notes");

    /** The read-me sheet as text: one line per row (cells of a row joined), blank rows kept as paragraph breaks. */
    static String readmeText(XlsxReader.Sheet s) {
        StringBuilder sb = new StringBuilder();
        // Stops as soon as the text is long enough: a sheet can repeat one long text in thousands of cells
        for (int r = 0; r < Math.min(s.rowCount(), 2000) && sb.length() <= MAX_README; r++) {
            if (r > 0) sb.append('\n');
            boolean first = true;
            for (XlsxReader.Cell c : s.row(r).values()) {
                if (sb.length() > MAX_README) break;
                String t = head(c.text(), MAX_README + 1).trim();
                if (t.isEmpty()) continue;
                if (!first) sb.append("  ");
                sb.append(t);
                first = false;
            }
        }
        int end = sb.length();
        while (end > 0 && sb.charAt(end - 1) == '\n') end--;
        return Text.cut(sb.substring(0, end), MAX_README);
    }

    private static String webLink(String s) {
        if (s == null || s.length() > 4000) return null;
        String t = s.trim();
        return t.matches("(?i)https?://[^\\s<>\"]+") ? t : null;
    }

    /** The cell's number, or the first number in its text ("₹24", "24.5 L"); null for none or nonsense. */
    private static Double number(XlsxReader.Cell c, String text) {
        Double d = c.number();
        if (d == null) {
            Matcher m = NUMBER.matcher(text);
            d = m.find() ? Double.valueOf(m.group().replace(',', '.')) : null;
        }
        return d != null && Double.isFinite(d) ? d : null;
    }

    private static Integer rank(double d) {
        return Math.abs(d) < 1e9 ? Integer.valueOf((int) Math.round(d)) : null;
    }

    /** The first max characters (without copying a long text just to cut it later). */
    static String head(String s, int max) {
        return s == null ? "" : s.length() <= max ? s : s.substring(0, max);
    }

    /**
     * The values as a JSON object of at most max characters (the column's size): a column that would not fit any more
     * is left out, so a row full of very long or heavily escaped texts cannot make the whole import fail.
     */
    static String jsonWithin(Map<String, String> values, int max) {
        if (values.isEmpty()) return null;
        String json = Json.write(values);
        if (json.length() <= max) return json;
        Map<String, String> fit = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : values.entrySet()) {
            fit.put(e.getKey(), e.getValue());
            String j = Json.write(fit);
            if (j.length() > max) fit.remove(e.getKey());
            else json = j;
        }
        return fit.isEmpty() ? null : json;
    }

    private static Integer firstInt(String s) {
        Matcher m = Pattern.compile("\\d{1,6}").matcher(s);
        return m.find() ? Integer.valueOf(m.group()) : null;
    }

    // ------------------------------------------------------------------ the lists with live job counts

    /** The filters, the sort and the page the Company lists tab asks for; null or blank = no filter. */
    public record ListQuery(String q, String category, String status, boolean matchingOnly, String sort, int page,
                            int size) {}

    /** Sorts a row without a rank after every ranked row. */
    private static final double NO_RANK = 1e9;

    /** The lists this user may open, in the admin's order: job seekers see the visible ones, the admin every list. */
    public List<CompanyList> listsFor(boolean seesHidden) {
        return seesHidden ? lists.findAllByOrderBySortOrderAscIdAsc() : lists.findByVisibleToVisitorsTrueOrderBySortOrderAscIdAsc();
    }

    /**
     * The list a request names: its number, or SALESFORCE / SDE (the workbook's lists, as before lists were managed);
     * nothing = the first list. Empty when there is none, or it is hidden and the user may not see hidden lists.
     */
    public Optional<CompanyList> resolveList(String name, boolean seesHidden) {
        List<CompanyList> open = listsFor(seesHidden);
        if (Text.blank(name)) return open.stream().findFirst();
        String n = name.trim();
        for (CompanyList l : open) {
            if (String.valueOf(l.getId()).equals(n)) return Optional.of(l);
            if (l.getWorkbookSheet() != null && ResearchList.isSheetName(n) && l.getWorkbookSheet() == ResearchList.parse(n)) return Optional.of(l);
        }
        return Optional.empty();
    }

    /** The lists for the Companies page's tabs: id, name, description, keywords, number of companies. */
    public List<Map<String, Object>> tabs(boolean seesHidden) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (CompanyList l : listsFor(seesHidden)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", l.getId());
            m.put("name", l.getName());
            m.put("description", l.getDescription() == null ? "" : l.getDescription());
            m.put("keywords", CompanyListService.keywords(l.getKeywords()));
            m.put("visible", l.isVisibleToVisitors());
            m.put("companies", rows.countByListId(l.getId()));
            out.add(m);
        }
        return out;
    }

    /** The whole workbook list, every row by rank (no filter, no pages). */
    public Map<String, Object> list(ResearchList sheet, Long userId) {
        CompanyList l = lists.findFirstByWorkbookSheetOrderByIdAsc(sheet)
                .orElseThrow(() -> new IllegalArgumentException("There is no " + sheet.label() + " list"));
        return list(l, userId);
    }

    /** The whole list, every row by rank (no filter, no pages). */
    public Map<String, Object> list(CompanyList list, Long userId) {
        List<Map<String, Object>> all = rowViews(list, userId);
        Map<String, Object> res = summary(list, all, true);
        res.put("total", all.size());
        res.put("rows", all);
        return res;
    }

    /**
     * One page of the list for the Company lists tab, in the paged shape {items, total, page, size, pages}.
     * The filters and the sort are the ones the tab had in the browser before (search, category, my status,
     * "has matching jobs now"; sort by rank, pay or matching jobs); "total" counts the rows the filters find.
     */
    public Map<String, Object> page(CompanyList list, Long userId, boolean seesHidden, ListQuery query) {
        List<Map<String, Object>> all = rowViews(list, userId);
        List<Map<String, Object>> found = new ArrayList<>();
        for (Map<String, Object> row : all) {
            if (matches(row, query)) found.add(row);
        }
        found.sort(order(query.sort()));
        Map<String, Object> res = summary(list, all, seesHidden);
        res.putAll(PageResult.ofList(found, query.page(), query.size()).toMap());
        return res;
    }

    /** What the Company lists tab gets when there is no list to show (none made yet, or every list is hidden). */
    public Map<String, Object> noList(ListQuery query) {
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("list", null);
        res.put("name", "");
        res.put("description", "");
        res.put("keywords", List.of());
        res.put("withMatchingJobs", 0);
        res.put("counts", Map.of());
        res.put("columns", List.of());
        res.put("statuses", STATUSES);
        res.put("categories", List.of());
        res.putAll(PageResult.ofList(List.<Map<String, Object>>of(), query.page(), query.size()).toMap());
        return res;
    }

    private static boolean matches(Map<String, Object> row, ListQuery query) {
        if (!Text.blank(query.category()) && !query.category().equals(row.get("category"))) return false;
        if (!Text.blank(query.status()) && !query.status().equals(row.get("myStatus"))) return false;
        if (query.matchingOnly() && number(row.get("matchingJobs"), 0) == 0) return false;
        return Text.blank(query.q()) || searchText(row).contains(query.q().trim().toLowerCase(Locale.ROOT));
    }

    /** What the search box looks in: the company, its category, my status and every detail column. */
    private static String searchText(Map<String, Object> row) {
        StringBuilder text = new StringBuilder();
        text.append(row.get("company")).append(' ').append(row.get("category")).append(' ').append(row.get("myStatus"));
        if (row.get("details") instanceof JsonNode details) {
            for (JsonNode value : details.values()) text.append(' ').append(value.asString());
        }
        return text.toString().toLowerCase(Locale.ROOT);
    }

    /** sort = "pay" (highest first), "matching" (most matching jobs first) or anything else (rank); then by rank. */
    static Comparator<Map<String, Object>> order(String sort) {
        Comparator<Map<String, Object>> byRank = Comparator.comparingDouble(r -> number(r.get("rank"), NO_RANK));
        byRank = byRank.thenComparingDouble(r -> number(r.get("id"), 0));     // same rank: always the same order
        if ("pay".equalsIgnoreCase(sort)) {
            // The middle of the pay range, else its top; a company without pay goes last
            Comparator<Map<String, Object>> byPay = Comparator.comparingDouble(
                    r -> number(r.get("payMid"), number(r.get("payMax"), -1)));
            return byPay.reversed().thenComparing(byRank);
        }
        if ("matching".equalsIgnoreCase(sort)) {
            Comparator<Map<String, Object>> byMatching = Comparator.comparingDouble(r -> number(r.get("matchingJobs"), 0));
            Comparator<Map<String, Object>> byOpen = Comparator.comparingDouble(r -> number(r.get("openJobs"), 0));
            return byMatching.reversed().thenComparing(byOpen.reversed()).thenComparing(byRank);
        }
        return byRank;
    }

    private static double number(Object value, double ifMissing) {
        return value instanceof Number n ? n.doubleValue() : ifMissing;
    }

    /** The fields of the list as a whole (not of one page): counts, categories, statuses, import time, columns. */
    private Map<String, Object> summary(CompanyList list, List<Map<String, Object>> all, boolean seesHidden) {
        Set<String> categories = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        Set<String> statusesInUse = new LinkedHashSet<>(STATUSES);
        int withMatches = 0;
        for (Map<String, Object> row : all) {
            if (row.get("category") instanceof String c && !c.isBlank()) categories.add(c);
            if (row.get("myStatus") instanceof String s) statusesInUse.add(s);
            if (number(row.get("matchingJobs"), 0) > 0) withMatches++;
        }
        List<String> keywords = CompanyListService.keywords(list.getKeywords());
        boolean fromWorkbook = list.getWorkbookSheet() != null;
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("list", list.getId());
        res.put("name", list.getName());
        res.put("label", list.getName());
        res.put("description", list.getDescription() == null ? "" : list.getDescription());
        res.put("keywords", keywords);
        res.put("matchingBy", keywords.isEmpty() ? "skills" : "keywords");
        res.put("visible", list.isVisibleToVisitors());
        res.put("withMatchingJobs", withMatches);
        Map<String, Long> counts = new LinkedHashMap<>();
        for (CompanyList l : listsFor(seesHidden)) counts.put(String.valueOf(l.getId()), rows.countByListId(l.getId()));
        res.put("counts", counts);
        res.put("fromWorkbook", fromWorkbook);
        res.put("importedAt", fromWorkbook ? settings.get(IMPORTED_AT).orElse(null) : list.getUpdatedAt());
        res.put("file", fromWorkbook ? file.toString() : null);
        res.put("fileExists", Files.isRegularFile(file));
        res.put("columns", CompanyListService.columnsOf(list));
        res.put("statuses", new ArrayList<>(statusesInUse));   // the usual ones, then values typed in the workbook
        res.put("categories", new ArrayList<>(categories));
        return res;
    }

    /**
     * The rows of one list by rank, each with this user's own status and the jobs collected from that company right
     * now: open = not hidden or rejected by him; matching = open jobs whose title has one of the list's keywords
     * (a list without keywords: the jobs relevant to his skills, as before lists had keywords).
     */
    private List<Map<String, Object>> rowViews(CompanyList list, Long userId) {
        List<ResearchRow> all = rows.findByListIdOrderByRankAscIdAsc(list.getId());
        Map<String, ResearchRow> byKey = new HashMap<>();
        for (ResearchRow r : all) if (!Text.blank(r.getCompanyKey())) byKey.putIfAbsent(r.getCompanyKey(), r);
        Map<Long, ResearchStatus> own = new HashMap<>();
        for (ResearchStatus s : statuses.findByUserId(userId)) own.put(s.getRowId(), s);
        boolean ownsWorkbook = userId.equals(workbookOwnerId());
        // One grouped query for all companies, matched to the rows in memory (same name rules as the job cards)
        Map<Long, Stats> stats = new HashMap<>();
        for (Object[] o : rows.openJobsByCompany(userId, MATCH_SCORE)) {
            ResearchRow r = match(byKey, IngestService.companyKey((String) o[0]));
            if (r != null) stats.computeIfAbsent(r.getId(), k -> new Stats()).add((String) o[0], o[1], o[2], o[3]);
        }
        List<String> keywords = CompanyListService.keywords(list.getKeywords());
        Map<Long, KeywordStats> byKeyword = keywordMatches(byKey, userId, keywords);
        List<Map<String, Object>> out = new ArrayList<>();
        for (ResearchRow r : all) {
            Stats s = stats.getOrDefault(r.getId(), new Stats());
            KeywordStats k = byKeyword.getOrDefault(r.getId(), new KeywordStats());
            Optional<Company> co = companies.lookup(r.getCompany());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.getId());
            m.put("rank", r.getRank());
            m.put("company", r.getCompany());
            m.put("careersUrl", r.getCareersUrl());
            m.put("payMin", r.getPayMin());
            m.put("payMax", r.getPayMax());
            m.put("payMid", r.getPayMid());
            m.put("category", r.getCategory());
            ResearchStatus mine = own.get(r.getId());
            m.put("myStatus", statusFor(r, mine, ownsWorkbook));
            m.put("statusChangedAt", mine == null ? null : mine.getChangedAt());
            m.put("details", jsonObject(r.getDetails()));
            m.put("links", jsonObject(r.getLinks()));
            m.put("openJobs", s.open);
            m.put("matchingJobs", keywords.isEmpty() ? s.matching : k.count);
            m.put("skillJobs", s.matching);                                 // relevant to his skills, whatever the title
            m.put("matchingQuery", k.topKeyword());                         // the keyword most of them have
            m.put("newestJobAt", s.newest);
            m.put("jobsQuery", s.name != null ? s.name : r.getCompany());   // what to type in the Jobs filter
            m.put("jobCompanies", s.names);                                 // exact company names behind the counts
            m.put("feedRead", co.map(c -> c.isEnabled() && AtsFeeds.supports(c.getAtsType())).orElse(false));
            m.put("ats", co.map(Company::getAtsType).filter(AtsFeeds::supports).orElse(null));
            out.add(m);
        }
        return out;
    }

    /** The open jobs of each row's company whose title has one of the keywords (whole words), by row id. */
    private Map<Long, KeywordStats> keywordMatches(Map<String, ResearchRow> byKey, Long userId, List<String> keywords) {
        Map<Long, KeywordStats> out = new HashMap<>();
        if (keywords.isEmpty() || byKey.isEmpty()) return out;
        List<Pattern> patterns = new ArrayList<>();
        for (String k : keywords) patterns.add(wholeWord(k));
        Map<String, ResearchRow> byCompany = new HashMap<>();             // many jobs share a company name
        for (ListJobCounts.TitleHit hit : jobCounts.openJobsWithTitleWords(userId, keywords)) {
            String title = hit.title() == null ? "" : hit.title().toLowerCase(Locale.ROOT);
            String found = null;
            for (int i = 0; i < patterns.size() && found == null; i++) {
                if (patterns.get(i).matcher(title).find()) found = keywords.get(i);
            }
            if (found == null) continue;
            ResearchRow r = byCompany.computeIfAbsent(hit.company(), c -> match(byKey, IngestService.companyKey(c)));
            if (r != null) out.computeIfAbsent(r.getId(), id -> new KeywordStats()).add(found);
        }
        return out;
    }

    /** The keyword as a whole word or phrase: "java" finds "Java Developer" and "SDE-2 (Java)", not "JavaScript". */
    static Pattern wholeWord(String keyword) {
        return Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(keyword.toLowerCase(Locale.ROOT)) + "(?![\\p{L}\\p{N}])");
    }

    /** The matching jobs of one row: how many, and how many per keyword (the link opens the jobs of the top one). */
    private static final class KeywordStats {
        long count;
        final Map<String, Integer> perKeyword = new LinkedHashMap<>();

        void add(String keyword) {
            count++;
            perKeyword.merge(keyword, 1, Integer::sum);
        }

        String topKeyword() {
            String best = null;
            int bestCount = 0;
            for (Map.Entry<String, Integer> e : perKeyword.entrySet()) {
                if (e.getValue() > bestCount) {
                    best = e.getKey();
                    bestCount = e.getValue();
                }
            }
            return best;
        }
    }

    private static final class Stats {
        long open;
        long matching;
        Instant newest;
        String name;
        long nameCount = -1;
        /** Every job company name counted here, so the Jobs tab can show exactly these jobs. */
        final List<String> names = new ArrayList<>();

        void add(String company, Object open, Object matching, Object newest) {
            if (names.size() < 20) names.add(company);
            long n = open instanceof Number x ? x.longValue() : 0;
            this.open += n;
            this.matching += matching instanceof Number x ? x.longValue() : 0;
            if (newest instanceof Instant t && (this.newest == null || t.isAfter(this.newest))) this.newest = t;
            if (n > nameCount) {
                name = company;
                nameCount = n;
            }
        }
    }

    private static JsonNode jsonObject(String json) {
        JsonNode n = Text.blank(json) ? null : Json.parse(json);
        return n != null && n.isObject() ? n : Json.MAPPER.createObjectNode();
    }

    /**
     * The read-me sheets of the workbook, by the id of the list they explain: {"12": {"title", "text"}, ...}.
     * Only the lists this user may open; the admin's own lists have their description instead.
     */
    public Map<String, Object> readme(boolean seesHidden) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (CompanyList l : listsFor(seesHidden)) {
            if (l.getWorkbookSheet() == null) continue;
            texts.findById("readme:" + l.getWorkbookSheet()).ifPresent(t -> out.put(String.valueOf(l.getId()),
                    Map.of("title", t.getTitle() == null ? "" : t.getTitle(), "text", t.getBody() == null ? "" : t.getBody())));
        }
        return out;
    }

    /**
     * The status a user sees for one company: the one he set in the app; else, for the admin, his workbook's value;
     * else "Not checked".
     */
    static String statusFor(ResearchRow row, ResearchStatus own, boolean ownsWorkbook) {
        if (own != null) return own.getStatus();
        if (ownsWorkbook) return Text.firstNonBlank(row.getSheetStatus(), DEFAULT_STATUS);
        return DEFAULT_STATUS;
    }

    /**
     * The user's own status for one company (other users' statuses are not touched); kept when the workbook is
     * imported again.
     *
     * @return empty when there is no company list row with this id
     */
    public Optional<ResearchStatus> setStatus(Long userId, Long rowId, String status) {
        if (!rows.existsById(rowId)) return Optional.empty();
        String s = Text.blank(status) ? DEFAULT_STATUS : Text.cut(status.replaceAll("[\\p{Cntrl}\\s]+", " ").trim(), 60);
        ResearchStatus saved = tx.execute(st -> {
            ResearchStatus own = statuses.findByUserIdAndRowId(userId, rowId)
                    .orElseGet(() -> new ResearchStatus(userId, rowId, s, null));
            own.setStatus(s);
            own.setChangedAt(Instant.now());
            return statuses.save(own);
        });
        return Optional.of(saved);
    }

    // ------------------------------------------------------------------ job cards

    /**
     * Rebuilds the in-memory lookup used by the job cards: the companies of the workbook's two lists (their pay
     * estimates), while the admin shows those lists to job seekers.
     */
    public void reindex() {
        Set<Long> visible = new HashSet<>();
        for (CompanyList l : lists.findByVisibleToVisitorsTrueOrderBySortOrderAscIdAsc()) visible.add(l.getId());
        Map<ResearchList, Map<String, Hit>> next = new EnumMap<>(ResearchList.class);
        for (ResearchList l : ResearchList.WORKBOOK_SHEETS) {
            Map<String, Hit> m = new HashMap<>();
            for (ResearchRow r : rows.findByListOrderByRankAsc(l)) {
                if (Text.blank(r.getCompanyKey()) || !visible.contains(r.getListId())) continue;
                m.putIfAbsent(r.getCompanyKey(), new Hit(r.getId(), l, r.getRank() == null ? 0 : r.getRank(), r.getCompany(),
                        r.getPayMin(), r.getPayMax()));
            }
            next.put(l, Map.copyOf(m));
        }
        index = next;
    }

    public Optional<Hit> find(ResearchList list, String companyName) {
        return Optional.ofNullable(match(index.getOrDefault(list, Map.of()), IngestService.companyKey(companyName)));
    }

    /** Pay and rank for a job card: the Salesforce estimate for Salesforce jobs, otherwise the SDE one. */
    public JobFacts forJob(String company, String title, String skills, String sdePay) {
        if (Text.blank(company)) return new JobFacts(sdePay, null);
        // Every posting of Salesforce (the company) has "salesforce" among its skills, only because its text names the
        // company: there only the title and the other skills tell a Salesforce developer job from a Java one
        String sk = (" " + IngestService.companyKey(company) + " ").contains(" salesforce ")
                ? Text.norm(skills).replaceAll("\\bsalesforce\\b", " ") : skills;
        return choose(looksSalesforce(title, sk), find(ResearchList.SALESFORCE, company).orElse(null),
                find(ResearchList.SDE, company).orElse(null), sdePay);
    }

    /** A Salesforce job: its title or matched skills mention Salesforce, SFDC, Apex, LWC or Lightning. */
    public static boolean looksSalesforce(String title, String skills) {
        return SALESFORCE_WORDS.matcher(Text.norm(title) + " " + Text.norm(skills)).find();
    }

    static JobFacts choose(boolean salesforceJob, Hit sf, Hit sde, String sdePay) {
        String pay = sdePay;
        if (salesforceJob && sf != null && sf.payMin() != null && sf.payMax() != null) {
            pay = "₹" + fmt(sf.payMin()) + "–" + fmt(sf.payMax()) + " L (Salesforce, est.)";
        } else if (pay == null && sde != null && sde.payMin() != null && sde.payMax() != null) {
            pay = "₹" + fmt(sde.payMin()) + "–" + fmt(sde.payMax()) + " L (SDE, 2–3 yrs, est.)";
        }
        List<String> ranks = new ArrayList<>();
        Hit first = salesforceJob ? sf : sde, second = salesforceJob ? sde : sf;
        if (first != null) ranks.add(first.list().label() + " #" + first.rank());
        if (second != null) ranks.add(second.list().label() + " #" + second.rank());
        return new JobFacts(pay, ranks.isEmpty() ? null : String.join(" · ", ranks));
    }

    static String fmt(Double d) {
        return d == Math.rint(d) ? String.valueOf(d.longValue()) : String.valueOf(d);
    }

    /**
     * Same name rules as CompanyService.lookup: the same key, or one name is the other plus more words (both 4+ letters,
     * e.g. "salesforce com" and "salesforce"); the longest such key wins.
     */
    static <T> T match(Map<String, T> byKey, String k) {
        if (k == null || k.isBlank()) return null;
        T exact = byKey.get(k);
        if (exact != null || k.length() < 4) return exact;
        T best = null;
        int bestLen = 0;
        for (Map.Entry<String, T> e : byKey.entrySet()) {
            String ck = e.getKey();
            if (ck.length() >= 4 && ck.length() > bestLen && (startsWithWords(k, ck) || startsWithWords(ck, k))) {
                best = e.getValue();
                bestLen = ck.length();
            }
        }
        return best;
    }

    /** "salesforce com" extends "salesforce" (whole words only). */
    private static boolean startsWithWords(String longer, String shorter) {
        return longer.length() > shorter.length() && longer.startsWith(shorter) && longer.charAt(shorter.length()) == ' ';
    }
}
