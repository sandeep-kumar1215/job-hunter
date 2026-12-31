package com.jobhunter.research;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.jobhunter.search.PageResult;
import com.jobhunter.security.CurrentUser;
import com.jobhunter.util.RefusalLog;

import jakarta.servlet.http.HttpServletRequest;

/**
 * The "Company lists" tab: the company lists the admin made (CompanyList; managed on Admin → Company lists through
 * CompanyListController) joined with the jobs found right now, with the current user's own statuses. Any logged-in
 * user reads the visible lists and sets his own status; the admin sees every list. Importing and uploading the research
 * workbook are for the admin only (SecurityConfig). The admin may read another user's statuses with ?userId= ("view as").
 */
@RestController
@RequestMapping("/api/research")
public class ResearchController {

    private static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    private final ResearchService research;
    private final CurrentUser currentUser;

    public ResearchController(ResearchService research, CurrentUser currentUser) {
        this.research = research;
        this.currentUser = currentUser;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e, HttpServletRequest request) {
        String message = e.getMessage() == null ? "Invalid request" : e.getMessage();
        RefusalLog.write(request, HttpStatus.BAD_REQUEST, message);
        return ResponseEntity.badRequest().body(Map.of("error", message));
    }

    @ExceptionHandler(IOException.class)
    public ResponseEntity<Map<String, String>> ioError(IOException e) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", "Could not read or save the workbook: " + e.getMessage()));
    }

    /**
     * One page of a company list, filtered and sorted on the server.
     *
     * @param list     the list's id (or SALESFORCE / SDE, the workbook's lists); nothing = the first list
     * @param q        part of the company, its category, my status or any detail column
     * @param status   only the companies with this "My status"
     * @param matching true = only the companies with matching jobs now
     * @param sort     rank (default), pay or matching
     */
    @GetMapping
    public ResponseEntity<Map<String, Object>> list(@RequestParam(required = false) String list,
                                                    @RequestParam(required = false) String q,
                                                    @RequestParam(required = false) String category,
                                                    @RequestParam(required = false) String status,
                                                    @RequestParam(defaultValue = "false") boolean matching,
                                                    @RequestParam(defaultValue = "rank") String sort,
                                                    @RequestParam(defaultValue = "0") int page,
                                                    @RequestParam(defaultValue = "" + PageResult.DEFAULT_SIZE) int size,
                                                    @RequestParam(required = false) Long userId) {
        ResearchService.ListQuery query = new ResearchService.ListQuery(q, category, status, matching, sort, page, size);
        boolean seesHidden = currentUser.isAdmin();
        Optional<CompanyList> target = research.resolveList(list, seesHidden);
        if (target.isEmpty()) {
            // no list yet (or none visible): an empty tab; a list that does not exist or is hidden: 404
            if (list == null || list.isBlank()) return ResponseEntity.ok(research.noList(query));
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "No such company list"));
        }
        return ResponseEntity.ok(research.page(target.get(), currentUser.viewUserId(userId), seesHidden, query));
    }

    /** The lists for the tabs, in the admin's order: id, name, description, keywords, companies (visible ones only for job seekers). */
    @GetMapping("/lists")
    public List<Map<String, Object>> lists() {
        return research.tabs(currentUser.isAdmin());
    }

    @GetMapping("/readme")
    public Map<String, Object> readme() {
        return research.readme(currentUser.isAdmin());
    }

    public record StatusUpdate(String myStatus) {}

    /** Sets the current user's own status for one company (row id). */
    @PatchMapping("/{id}")
    public ResponseEntity<Map<String, Object>> setStatus(@PathVariable Long id, @RequestBody StatusUpdate body) {
        Optional<ResearchStatus> saved = research.setStatus(currentUser.id(), id, body == null ? null : body.myStatus());
        if (saved.isEmpty()) return ResponseEntity.notFound().build();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("myStatus", saved.get().getStatus());
        m.put("statusChangedAt", saved.get().getChangedAt());
        return ResponseEntity.ok(m);
    }

    @PostMapping("/import")
    public Map<String, Object> importNow() throws IOException {
        return result(research.importNow());
    }

    /** A form upload (field "file"). */
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> upload(@RequestParam("file") MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) throw new IllegalArgumentException("Choose an .xlsx file first");
        if (file.getSize() > XlsxReader.MAX_FILE) throw new IllegalArgumentException("The Excel file is larger than 25 MB");
        return result(research.upload(file.getBytes()));
    }

    /** The file itself as the request body (what the dashboard sends: no multipart size limit applies). */
    @PostMapping(value = "/upload", consumes = {MediaType.APPLICATION_OCTET_STREAM_VALUE, XLSX})
    public Map<String, Object> uploadRaw(InputStream body) throws IOException {
        byte[] bytes = body.readNBytes((int) XlsxReader.MAX_FILE + 1);
        if (bytes.length > XlsxReader.MAX_FILE) throw new IllegalArgumentException("The Excel file is larger than 25 MB");
        if (bytes.length == 0) throw new IllegalArgumentException("Choose an .xlsx file first");
        return result(research.upload(bytes));
    }

    private static Map<String, Object> result(ResearchService.ImportResult r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("salesforce", r.salesforce());
        m.put("sde", r.sde());
        m.put("readmes", r.readmes());
        m.put("importedAt", r.importedAt());
        m.put("message", r.message());
        return m;
    }
}
