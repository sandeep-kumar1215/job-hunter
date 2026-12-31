package com.jobhunter.companies;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.research.XlsxReader;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.CurrentUser;
import com.jobhunter.service.RefreshService;
import com.jobhunter.source.ats.CompanyFeedSource;
import com.jobhunter.util.Text;

/**
 * Admin → Companies: the import of a companies file (.xlsx or CSV; preview first, then import, with the admin's choice
 * for the rows the file no longer has), its template, the history of imports, the import folder, and the search for
 * the companies' job systems (its numbers, the careers pages per run, "Check the next ... now", "Check all now" and its
 * Stop, and "Read their jobs now"). Under /api/admin/**, so SecurityConfig lets only ADMIN users in.
 * The HR contacts of a file are reviewed through AdminContactsController (/api/admin/contacts/review).
 */
@RestController
@RequestMapping("/api/admin/companies")
public class AdminCompaniesController {

    private static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    private static final String CSV = "text/csv";
    /** What Windows calls a .csv file when a browser sends it. */
    private static final String EXCEL_CSV = "application/vnd.ms-excel";

    /** A column the import knows: its template header, the other headers it is found by, and what it is for. */
    public record ColumnInfo(String header, List<String> alsoAccepted, String table) {}

    /** The body of PUT /discovery/settings. */
    public record DiscoverySettingsChange(Integer perRun) {}

    private final CompanyImportService importer;
    private final CompanyDiscovery discovery;
    private final DiscoverySettings settings;
    private final ImportFolder importFolder;
    private final CompanyFeedSource companyFeeds;
    private final RefreshService refresh;
    private final CurrentUser currentUser;

    public AdminCompaniesController(CompanyImportService importer, CompanyDiscovery discovery, DiscoverySettings settings,
                                    ImportFolder importFolder, CompanyFeedSource companyFeeds, RefreshService refresh,
                                    CurrentUser currentUser) {
        this.importer = importer;
        this.discovery = discovery;
        this.settings = settings;
        this.importFolder = importFolder;
        this.companyFeeds = companyFeeds;
        this.refresh = refresh;
        this.currentUser = currentUser;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage() == null ? "Invalid request" : e.getMessage()));
    }

    @ExceptionHandler(IOException.class)
    public ResponseEntity<Map<String, String>> unreadable(IOException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", "Could not read the file: " + e.getMessage()));
    }

    /**
     * The file itself (.xlsx or CSV) as the request body, as the dashboard sends it. preview=true counts what the import
     * would do and saves nothing. fileName: for the history. missingCompanies (KEEP, STOP_READING) and missingContacts
     * (KEEP, WITHDRAW_SUGGESTED, WITHDRAW_ALL): what to do with the rows an earlier file brought and this one has not.
     */
    @PostMapping(value = "/import", consumes = {MediaType.APPLICATION_OCTET_STREAM_VALUE, XLSX, CSV, EXCEL_CSV,
            MediaType.TEXT_PLAIN_VALUE})
    public CompanyImportService.ImportResult importWorkbook(InputStream body,
                                                            @RequestParam(defaultValue = "false") boolean preview,
                                                            @RequestParam(required = false) String fileName,
                                                            @RequestParam(required = false) String missingCompanies,
                                                            @RequestParam(required = false) String missingContacts) throws IOException {
        CompanyImportService.Choices choices = CompanyImportService.Choices.of(missingCompanies, missingContacts);
        byte[] bytes = body.readNBytes((int) XlsxReader.MAX_FILE + 1);
        if (bytes.length == 0) throw new IllegalArgumentException("Choose an .xlsx or .csv file first");
        if (bytes.length > XlsxReader.MAX_FILE) throw new IllegalArgumentException("The file is larger than 25 MB");
        AppUser admin = currentUser.user();
        String adminName = admin == null ? null : Text.firstNonBlank(admin.getDisplayName(), admin.getUsername());
        return importer.importFile(bytes, new CompanyImportService.Upload(fileName, currentUser.id(), adminName), preview, choices);
    }

    /** The last imports (date, file name, admin, what they did), the newest first. */
    @GetMapping("/imports")
    public List<CompanyImportService.HistoryEntry> imports() {
        return importer.history();
    }

    /** The template: the sheets "Companies" and "HR contacts" with their headers and an example row. */
    @GetMapping("/template.xlsx")
    public ResponseEntity<byte[]> templateWorkbook() {
        return download(CompanyTemplate.workbook(), "job-hunter-companies-template.xlsx", XLSX);
    }

    @GetMapping("/template/companies.csv")
    public ResponseEntity<byte[]> templateCompaniesCsv() {
        return download(CompanyTemplate.companiesCsv(), "job-hunter-companies.csv", CSV + ";charset=UTF-8");
    }

    @GetMapping("/template/hr-contacts.csv")
    public ResponseEntity<byte[]> templateContactsCsv() {
        return download(CompanyTemplate.contactsCsv(), "job-hunter-hr-contacts.csv", CSV + ";charset=UTF-8");
    }

    /** The columns the import knows, with every header each one is found by (the page lists them). */
    @GetMapping("/columns")
    public List<ColumnInfo> columns() {
        List<ColumnInfo> columns = new ArrayList<>();
        for (CompanyWorkbook.Column column : CompanyWorkbook.Column.values()) {
            String table = column == CompanyWorkbook.Column.COMPANY ? "both"
                    : CompanyWorkbook.HR_COLUMNS.contains(column) || column == CompanyWorkbook.Column.EMAIL_SOURCE
                    ? "HR contacts" : "companies";
            columns.add(new ColumnInfo(column.header(), column.headers().subList(1, column.headers().size()), table));
        }
        return columns;
    }

    /** Where the search for the companies' job systems stands. */
    @GetMapping("/discovery")
    public CompanyDiscovery.Progress discovery() {
        return discovery.progress();
    }

    /** The admin's "careers pages to check per run" (DiscoverySettings): the next refresh uses it. */
    @PutMapping("/discovery/settings")
    public CompanyDiscovery.Progress changeDiscoverySettings(@RequestBody DiscoverySettingsChange change) {
        settings.changePerRun(change == null ? null : change.perRun());
        return discovery.progress();
    }

    /**
     * Checks the next companies now, in the background on the refresh thread; started = false while a refresh runs,
     * or with switchedOff = true and the message while the source is switched off in Admin -> Sources.
     */
    @PostMapping("/discovery/check")
    public Map<String, Object> checkNow() {
        if (!discovery.isSwitchedOn()) return switchedOff();
        boolean started = !discovery.isChecking() && refresh.start(Set.of(CompanyDiscoveryStep.NAME));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("started", started);
        out.put("batchSize", discovery.perRun());
        return out;
    }

    /** "Check all now": every waiting company, in the background; started = false while a check runs already. */
    @PostMapping("/discovery/check-all")
    public Map<String, Object> checkAll() {
        if (!discovery.isSwitchedOn()) return switchedOff();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("started", discovery.startCheckAll());
        out.put("checkAll", discovery.checkAllProgress());
        return out;
    }

    /** The answer to a check asked for while the source is switched off: nothing started, and why. */
    private static Map<String, Object> switchedOff() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("started", false);
        out.put("switchedOff", true);
        out.put("message", CompanyDiscovery.SWITCHED_OFF);
        return out;
    }

    /** Stops "Check all now" after the company it is checking; stopping = false when none runs. */
    @PostMapping("/discovery/check-all/stop")
    public Map<String, Object> stopCheckAll() {
        return Map.of("stopping", discovery.stopCheckAll());
    }

    /**
     * "Read their jobs now" after a check: runs the company feeds (every company with a job reader, the new ones
     * among them) in the background, like their Run button in All sources; started = false while a refresh runs.
     */
    @PostMapping("/discovery/read-new")
    public Map<String, Object> readNewCompanies() {
        return Map.of("started", refresh.start(Set.of(companyFeeds.name())));
    }

    /** The import folder (ImportFolder): where it is and which files wait for the next start. */
    @GetMapping("/import-folder")
    public ImportFolder.FolderView importFolder() {
        return importFolder.view();
    }

    private static ResponseEntity<byte[]> download(byte[] bytes, String fileName, String contentType) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(fileName).build().toString())
                .contentType(MediaType.parseMediaType(contentType))
                .body(bytes);
    }
}
