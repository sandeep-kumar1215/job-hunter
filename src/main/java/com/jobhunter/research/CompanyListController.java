package com.jobhunter.research;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.security.CurrentUser;
import com.jobhunter.util.RefusalLog;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Admin → Company lists (/admin/company-lists, js/pages/admin-company-lists.js): the admin makes and manages the
 * company lists job seekers see on their Companies page. ADMIN only, like every /api/admin/** address (SecurityConfig);
 * every change needs the CSRF token. The rules live in CompanyListService.
 */
@RestController
@RequestMapping("/api/admin/company-lists")
public class CompanyListController {

    private static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    private final CompanyListService lists;
    private final CurrentUser currentUser;

    public CompanyListController(CompanyListService lists, CurrentUser currentUser) {
        this.lists = lists;
        this.currentUser = currentUser;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e, HttpServletRequest request) {
        String message = e.getMessage() == null ? "Invalid request" : e.getMessage();
        RefusalLog.write(request, HttpStatus.BAD_REQUEST, message);
        return ResponseEntity.badRequest().body(Map.of("error", message));
    }

    @ExceptionHandler(CompanyListService.NotFound.class)
    public ResponseEntity<Map<String, String>> notFound(CompanyListService.NotFound e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", e.getMessage()));
    }

    /** Every list in its order, with its number of companies. */
    @GetMapping
    public List<Map<String, Object>> all() {
        return lists.all();
    }

    @PostMapping
    public Map<String, Object> create(@RequestBody CompanyListService.ListInput body) {
        return lists.view(lists.create(body, currentUser.user().getUsername()));
    }

    /** Rename, describe, change the keywords, show or hide: only the fields sent change. */
    @PatchMapping("/{id}")
    public Map<String, Object> update(@PathVariable Long id, @RequestBody CompanyListService.ListInput body) {
        return lists.view(lists.update(id, body));
    }

    public record Order(List<Long> ids) {}

    /** The new order of the lists (the tabs of the Companies page): every id, first one first. */
    @PostMapping("/order")
    public List<Map<String, Object>> reorder(@RequestBody Order body) {
        return lists.reorder(body == null ? null : body.ids());
    }

    /** What deleting the list would remove (asked before the admin confirms). */
    @GetMapping("/{id}/delete-check")
    public CompanyListService.DeleteCheck deleteCheck(@PathVariable Long id) {
        return lists.deleteCheck(id);
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable Long id) {
        CompanyListService.DeleteCheck removed = lists.delete(id);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("deletedCompanies", removed.companies());
        m.put("deletedStatuses", removed.statuses());
        return m;
    }

    // ------------------------------------------------------------------ the companies of one list

    @GetMapping("/{id}/rows")
    public List<Map<String, Object>> rows(@PathVariable Long id) {
        return lists.rows(id);
    }

    @PostMapping("/{id}/rows")
    public Map<String, Object> addRow(@PathVariable Long id, @RequestBody CompanyListService.RowInput body) {
        return lists.addRow(id, body);
    }

    @PatchMapping("/{id}/rows/{rowId}")
    public Map<String, Object> updateRow(@PathVariable Long id, @PathVariable Long rowId,
                                         @RequestBody CompanyListService.RowInput body) {
        return lists.updateRow(id, rowId, body);
    }

    @DeleteMapping("/{id}/rows/{rowId}")
    public Map<String, Object> deleteRow(@PathVariable Long id, @PathVariable Long rowId) {
        return Map.of("deletedStatuses", lists.deleteRow(id, rowId));
    }

    /**
     * A sheet into the list: the file itself as the request body (.xlsx or .csv; its name in ?fileName= tells which).
     * removeMissing=true also removes the companies that are not in the file.
     */
    @PostMapping(value = "/{id}/upload", consumes = {MediaType.APPLICATION_OCTET_STREAM_VALUE, XLSX, "text/csv"})
    public CompanyListService.UploadResult upload(@PathVariable Long id,
                                                  @RequestParam(required = false) String fileName,
                                                  @RequestParam(defaultValue = "false") boolean removeMissing,
                                                  InputStream body) throws IOException {
        byte[] bytes = body.readNBytes((int) XlsxReader.MAX_FILE + 1);
        return lists.upload(id, fileName, bytes, removeMissing);
    }
}
