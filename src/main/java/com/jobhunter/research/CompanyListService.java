package com.jobhunter.research;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.jobhunter.service.IngestService;
import com.jobhunter.util.Json;
import com.jobhunter.util.Text;

import tools.jackson.databind.JsonNode;

/**
 * The admin's work on the company lists (Admin → Company lists, CompanyListController): make, rename, describe,
 * reorder, show or hide and delete a list; its keywords; upload a sheet (.xlsx or .csv) into it; add, edit and remove
 * its companies. Job seekers only read the visible lists (ResearchService). Deleting a list or a company also removes
 * everybody's "My status" for it; an upload keeps the statuses of the companies still in the file.
 */
@Service
public class CompanyListService {

    /** At most this many keywords per list, each at most MAX_KEYWORD_LENGTH characters. */
    public static final int MAX_KEYWORDS = 20;
    public static final int MAX_KEYWORD_LENGTH = 60;
    static final int MAX_LISTS = 100;
    static final int MAX_TEXT_CELL = 2000;
    /** The columns every list may have without an upload: what the "Add company" form asks for. */
    static final String LINKEDIN = "linkedin";
    static final String NOTES = "notes";
    private static final Set<String> ROW_FIELDS = Set.of("rank", "company", "careersPage", "payMin", "payMax", "payMid",
            "category", "myStatus");

    /** What the admin types for a list; a null field is left as it is (on a change). */
    public record ListInput(String name, String description, String keywords, Boolean visibleToVisitors) {}

    /** One company typed by hand; details = the list's other text columns by key. */
    public record RowInput(String company, Integer rank, String careersUrl, String linkedinUrl, String notes,
                           String category, Double payMin, Double payMax, Map<String, String> details) {}

    public record UploadResult(int added, int updated, int removed, int total, String message) {}

    /** What deleting a list removes: its companies and everybody's statuses for them. */
    public record DeleteCheck(long companies, long statuses) {}

    private final CompanyListRepository lists;
    private final ResearchRowRepository rows;
    private final ResearchStatusRepository statuses;
    private final ResearchService research;
    private final TransactionTemplate tx;

    public CompanyListService(CompanyListRepository lists, ResearchRowRepository rows, ResearchStatusRepository statuses,
                              ResearchService research, PlatformTransactionManager tm) {
        this.lists = lists;
        this.rows = rows;
        this.statuses = statuses;
        this.research = research;
        this.tx = new TransactionTemplate(tm);
    }

    // ------------------------------------------------------------------ the lists

    /** Every list in the order job seekers see them, with its number of companies. */
    public List<Map<String, Object>> all() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (CompanyList l : lists.findAllByOrderBySortOrderAscIdAsc()) out.add(view(l));
        return out;
    }

    public Map<String, Object> view(CompanyList l) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", l.getId());
        m.put("name", l.getName());
        m.put("description", l.getDescription() == null ? "" : l.getDescription());
        m.put("keywords", keywords(l.getKeywords()));
        m.put("visibleToVisitors", l.isVisibleToVisitors());
        m.put("sortOrder", l.getSortOrder());
        m.put("workbookSheet", l.getWorkbookSheet() == null ? null : l.getWorkbookSheet().name());
        m.put("companies", rows.countByListId(l.getId()));
        m.put("columns", columnsOf(l));
        m.put("createdAt", l.getCreatedAt());
        m.put("createdBy", l.getCreatedBy());
        m.put("updatedAt", l.getUpdatedAt());
        return m;
    }

    public CompanyList get(Long id) {
        return lists.findById(id).orElseThrow(() -> new NotFound("No company list with number " + id));
    }

    public CompanyList create(ListInput in, String by) {
        if (in == null || Text.blank(in.name())) throw new IllegalArgumentException("Give the list a name, e.g. \"Blockchain developer\"");
        if (lists.count() >= MAX_LISTS) throw new IllegalArgumentException("There are already " + MAX_LISTS + " lists: delete one first");
        CompanyList l = new CompanyList();
        l.setName(name(in.name(), null));
        l.setDescription(description(in.description()));
        l.setKeywords(String.join(", ", keywords(in.keywords())));
        l.setVisibleToVisitors(in.visibleToVisitors() == null || in.visibleToVisitors());
        int next = 0;
        for (CompanyList other : lists.findAll()) next = Math.max(next, other.getSortOrder() + 1);
        l.setSortOrder(next);
        l.setCreatedAt(Instant.now());
        l.setCreatedBy(Text.cut(by, 100));
        l.setUpdatedAt(l.getCreatedAt());
        CompanyList saved = lists.save(l);
        research.reindex();
        return saved;
    }

    public CompanyList update(Long id, ListInput in) {
        CompanyList l = get(id);
        if (in == null) return l;
        if (in.name() != null) l.setName(name(in.name(), l.getId()));
        if (in.description() != null) l.setDescription(description(in.description()));
        if (in.keywords() != null) l.setKeywords(String.join(", ", keywords(in.keywords())));
        if (in.visibleToVisitors() != null) l.setVisibleToVisitors(in.visibleToVisitors());
        l.setUpdatedAt(Instant.now());
        CompanyList saved = lists.save(l);
        research.reindex();                     // a hidden list leaves the job cards too
        return saved;
    }

    /** The new order: every list's id, first one first (lists left out keep their place after them). */
    public List<Map<String, Object>> reorder(List<Long> ids) {
        if (ids == null || ids.isEmpty()) throw new IllegalArgumentException("Send the lists' ids in their new order");
        tx.executeWithoutResult(st -> {
            Map<Long, CompanyList> byId = new HashMap<>();
            for (CompanyList l : lists.findAllByOrderBySortOrderAscIdAsc()) byId.put(l.getId(), l);
            int order = 0;
            Set<Long> seen = new LinkedHashSet<>();
            for (Long id : ids) {
                CompanyList l = byId.get(id);
                if (l == null) throw new NotFound("No company list with number " + id);
                if (seen.add(id)) l.setSortOrder(order++);
            }
            for (CompanyList l : lists.findAllByOrderBySortOrderAscIdAsc()) {
                if (!seen.contains(l.getId())) l.setSortOrder(order++);
            }
            lists.saveAll(byId.values());
        });
        return all();
    }

    public DeleteCheck deleteCheck(Long id) {
        CompanyList l = get(id);
        return new DeleteCheck(rows.countByListId(l.getId()), statuses.countForList(l.getId()));
    }

    /** Deletes the list, its companies and everybody's statuses for them; returns what was removed. */
    public DeleteCheck delete(Long id) {
        DeleteCheck removed = tx.execute(st -> {
            DeleteCheck check = deleteCheck(id);
            List<ResearchRow> companies = rows.findByListIdOrderByRankAscIdAsc(id);
            if (!companies.isEmpty()) statuses.deleteForRows(companies.stream().map(ResearchRow::getId).toList());
            rows.deleteAll(companies);
            lists.deleteById(id);
            return check;
        });
        research.reindex();
        return removed;
    }

    // ------------------------------------------------------------------ the companies of one list

    /** Every company of the list by rank, as the admin edits them (with how many users set a status for it). */
    public List<Map<String, Object>> rows(Long listId) {
        get(listId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (ResearchRow r : rows.findByListIdOrderByRankAscIdAsc(listId)) out.add(rowView(r));
        return out;
    }

    Map<String, Object> rowView(ResearchRow r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("rank", r.getRank());
        m.put("company", r.getCompany());
        m.put("careersUrl", r.getCareersUrl());
        m.put("category", r.getCategory());
        m.put("payMin", r.getPayMin());
        m.put("payMax", r.getPayMax());
        m.put("details", jsonObject(r.getDetails()));
        m.put("links", jsonObject(r.getLinks()));
        m.put("statuses", statuses.countByRowId(r.getId()));
        return m;
    }

    public Map<String, Object> addRow(Long listId, RowInput in) {
        CompanyList l = get(listId);
        ResearchRow r = new ResearchRow();
        r.setListId(l.getId());
        r.setList(sheetOf(l));
        r.setSheetStatus(ResearchService.DEFAULT_STATUS);
        if (in == null || in.rank() == null) {
            int last = 0;
            for (ResearchRow other : rows.findByListIdOrderByRankAscIdAsc(listId)) last = Math.max(last, other.getRank() == null ? 0 : other.getRank());
            r.setRank(last + 1);
        }
        fill(l, r, in);
        ResearchRow saved = rows.save(r);
        research.reindex();
        return rowView(saved);
    }

    public Map<String, Object> updateRow(Long listId, Long rowId, RowInput in) {
        CompanyList l = get(listId);
        ResearchRow r = rowOf(listId, rowId);
        fill(l, r, in);
        ResearchRow saved = rows.save(r);
        research.reindex();
        return rowView(saved);
    }

    /** Removes one company and everybody's status for it; returns how many statuses went with it. */
    public long deleteRow(Long listId, Long rowId) {
        ResearchRow r = rowOf(listId, rowId);
        Long removed = tx.execute(st -> {
            long n = statuses.countByRowId(r.getId());
            statuses.deleteForRows(List.of(r.getId()));
            rows.delete(r);
            return n;
        });
        research.reindex();
        return removed == null ? 0 : removed;
    }

    private ResearchRow rowOf(Long listId, Long rowId) {
        ResearchRow r = rows.findById(rowId).orElseThrow(() -> new NotFound("No company with number " + rowId));
        if (!listId.equals(r.getListId())) throw new NotFound("Company " + rowId + " is not in list " + listId);
        return r;
    }

    /** Copies the typed values onto the row (checked: a name, web addresses only for the links). */
    private void fill(CompanyList l, ResearchRow r, RowInput in) {
        if (in == null || Text.blank(in.company())) throw new IllegalArgumentException("Type the company's name");
        String company = Text.cut(in.company().replaceAll("[\\p{Cntrl}\\s]+", " ").trim(), 200);
        r.setCompany(company);
        r.setCompanyKey(Text.cut(IngestService.companyKey(company), 200));
        if (in.rank() != null) {
            if (in.rank() < 0 || in.rank() > 1_000_000) throw new IllegalArgumentException("The rank is a number from 0 to 1,000,000");
            r.setRank(in.rank());
        }
        r.setCareersUrl(webAddress(in.careersUrl(), "careers page"));
        r.setCategory(Text.blank(in.category()) ? null : Text.cut(in.category().trim(), 120));
        r.setPayMin(pay(in.payMin()));
        r.setPayMax(pay(in.payMax()));
        r.setPayMid(r.getPayMin() != null && r.getPayMax() != null ? (r.getPayMin() + r.getPayMax()) / 2 : null);

        Map<String, String> details = textMap(r.getDetails());
        Map<String, String> links = textMap(r.getLinks());
        List<Map<String, String>> columns = new ArrayList<>(columnsOf(l));
        Set<String> known = new LinkedHashSet<>();
        for (Map<String, String> c : columns) known.add(c.get("key"));
        if (in.details() != null) {
            for (Map.Entry<String, String> e : in.details().entrySet()) {
                if (!known.contains(e.getKey()) || ROW_FIELDS.contains(e.getKey())) continue;   // only the list's own text columns
                setText(details, e.getKey(), e.getValue());
            }
        }
        String linkedin = webAddress(in.linkedinUrl(), "LinkedIn page");
        if (linkedin == null) links.remove(LINKEDIN); else links.put(LINKEDIN, linkedin);
        // a .csv upload keeps the LinkedIn address as the column's text: cleared in the form, it goes too
        if (linkedin == null && String.valueOf(details.get(LINKEDIN)).matches("(?i)https?://.*")) details.remove(LINKEDIN);
        if (in.notes() != null) setText(details, NOTES, in.notes());
        int columnsBefore = columns.size();
        addColumn(columns, known, LINKEDIN, "LinkedIn", linkedin != null);
        addColumn(columns, known, NOTES, "Notes", details.containsKey(NOTES));
        r.setDetails(ResearchService.jsonWithin(details, ResearchService.MAX_DETAILS_JSON));
        r.setLinks(ResearchService.jsonWithin(links, ResearchService.MAX_LINKS_JSON));
        if (columns.size() != columnsBefore || l.getColumns() == null) {     // the list now shows the new column too
            l.setColumns(Json.write(columns));
            lists.save(l);
        }
    }

    private static void addColumn(List<Map<String, String>> columns, Set<String> known, String key, String header, boolean needed) {
        if (needed && known.add(key)) columns.add(Map.of("key", key, "header", header));
    }

    private static void setText(Map<String, String> details, String key, String value) {
        if (Text.blank(value)) details.remove(key);
        else details.put(key, Text.cut(value.replaceAll("[\\p{Cntrl}&&[^\\n]]+", " ").trim(), MAX_TEXT_CELL));
    }

    // ------------------------------------------------------------------ uploading a sheet into a list

    /**
     * Reads an .xlsx (the first sheet with a "Company" column) or .csv file into the list. Columns are found by their
     * header (Company, Rank, Careers page, LinkedIn, Notes, Category, pay, My status, any other column as text).
     * A company already in the list is updated (its statuses stay); with removeMissing the companies not in the file
     * are removed with their statuses, otherwise they stay. Nothing changes when the file cannot be read.
     */
    public UploadResult upload(Long listId, String fileName, byte[] bytes, boolean removeMissing) {
        CompanyList l = get(listId);
        if (bytes == null || bytes.length == 0) throw new IllegalArgumentException("Choose an .xlsx or .csv file first");
        if (bytes.length > XlsxReader.MAX_FILE) throw new IllegalArgumentException("The file is larger than 25 MB");
        XlsxReader.Sheet sheet = isXlsx(fileName, bytes) ? firstListSheet(XlsxReader.read(bytes)) : CsvReader.read(Text.firstNonBlank(fileName, "upload.csv"), bytes);
        ResearchService.Parsed parsed = ResearchService.parse(sheet, sheetOf(l));
        if (parsed.rows().isEmpty()) throw new IllegalArgumentException("The file has a \"Company\" column but no companies under it");
        ResearchService.MergeResult m = research.storeUpload(l, parsed, removeMissing);
        String message = "\"" + l.getName() + "\": " + m.added() + " added, " + m.updated() + " updated"
                + (removeMissing ? ", " + m.removed() + " removed" : "") + " · " + m.total() + " companies in the list";
        return new UploadResult(m.added(), m.updated(), m.removed(), m.total(), message);
    }

    private static boolean isXlsx(String fileName, byte[] bytes) {
        boolean zip = bytes.length > 3 && bytes[0] == 'P' && bytes[1] == 'K';
        String name = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        if (name.endsWith(".xlsx")) return true;
        if (name.endsWith(".csv") || name.endsWith(".txt")) {
            if (zip) throw new IllegalArgumentException("This file is an Excel workbook: save it as .xlsx, or export it as .csv");
            return false;
        }
        return zip;
    }

    /** The first sheet with a "Company" header in its first lines (not a read-me). */
    private static XlsxReader.Sheet firstListSheet(XlsxReader.Workbook wb) {
        for (XlsxReader.Sheet s : wb.sheets()) {
            if (ResearchService.hasCompanyHeader(s)) return s;
        }
        throw new IllegalArgumentException("No sheet of this workbook has a \"Company\" column");
    }

    // ------------------------------------------------------------------ small rules

    /** "Blockchain, Solidity;web3" -> [blockchain, solidity, web3]: lower case, no doubles, at most MAX_KEYWORDS. */
    public static List<String> keywords(String text) {
        Set<String> out = new LinkedHashSet<>();
        if (text == null) return List.of();
        for (String part : text.split("[,;\\n\\r]+")) {
            String k = part.replaceAll("[\\p{Cntrl}\\s]+", " ").trim().toLowerCase(Locale.ROOT);
            if (k.isEmpty()) continue;
            if (k.length() > MAX_KEYWORD_LENGTH) throw new IllegalArgumentException("A keyword has at most " + MAX_KEYWORD_LENGTH + " characters: \"" + Text.cut(k, 40) + "\"");
            out.add(k);
        }
        if (out.size() > MAX_KEYWORDS) throw new IllegalArgumentException("At most " + MAX_KEYWORDS + " keywords per list");
        return new ArrayList<>(out);
    }

    private String name(String typed, Long ownId) {
        String n = typed == null ? "" : typed.replaceAll("[\\p{Cntrl}\\s]+", " ").trim();
        if (n.isEmpty()) throw new IllegalArgumentException("Give the list a name, e.g. \"Blockchain developer\"");
        if (n.length() > CompanyList.MAX_NAME) throw new IllegalArgumentException("A list's name has at most " + CompanyList.MAX_NAME + " characters");
        for (CompanyList other : lists.findAll()) {
            if (!other.getId().equals(ownId) && other.getName().equalsIgnoreCase(n)) {
                throw new IllegalArgumentException("There is already a list called \"" + other.getName() + "\"");
            }
        }
        return n;
    }

    private static String description(String typed) {
        if (typed == null) return null;
        String d = typed.replaceAll("[\\p{Cntrl}&&[^\\n]]+", " ").trim();
        if (d.length() > CompanyList.MAX_DESCRIPTION) throw new IllegalArgumentException("A description has at most " + CompanyList.MAX_DESCRIPTION + " characters");
        return d.isEmpty() ? null : d;
    }

    private static String webAddress(String typed, String what) {
        if (Text.blank(typed)) return null;
        String t = typed.trim();
        if (t.length() > 1000 || !t.matches("(?i)https?://[^\\s<>\"]+")) {
            throw new IllegalArgumentException("The " + what + " must be a web address starting with https://");
        }
        return t;
    }

    private static Double pay(Double d) {
        if (d == null) return null;
        if (!Double.isFinite(d) || d < 0 || d > 100_000) throw new IllegalArgumentException("Pay is a number of ₹ lakh per year");
        return d;
    }

    static ResearchList sheetOf(CompanyList l) {
        return l.getWorkbookSheet() == null ? ResearchList.OTHER : l.getWorkbookSheet();
    }

    /** The list's columns as [{key, header}] (empty before its first upload). */
    static List<Map<String, String>> columnsOf(CompanyList l) {
        List<Map<String, String>> out = new ArrayList<>();
        JsonNode n = Text.blank(l.getColumns()) ? null : Json.parse(l.getColumns());
        if (n == null || !n.isArray()) return out;
        for (JsonNode c : n) {
            String key = c.path("key").asString(""), header = c.path("header").asString("");
            if (!key.isEmpty()) out.add(Map.of("key", key, "header", header.isEmpty() ? key : header));
        }
        return out;
    }

    private static Map<String, String> textMap(String json) {
        Map<String, String> out = new LinkedHashMap<>();
        JsonNode n = jsonObject(json);
        for (Map.Entry<String, JsonNode> e : n.properties()) out.put(e.getKey(), e.getValue().asString(""));
        return out;
    }

    private static JsonNode jsonObject(String json) {
        JsonNode n = Text.blank(json) ? null : Json.parse(json);
        return n != null && n.isObject() ? n : Json.MAPPER.createObjectNode();
    }

    /** A list or company that does not exist (the controller answers 404). */
    public static class NotFound extends RuntimeException {
        public NotFound(String message) {
            super(message);
        }
    }
}
