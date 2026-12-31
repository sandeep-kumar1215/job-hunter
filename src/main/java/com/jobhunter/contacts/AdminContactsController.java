package com.jobhunter.contacts;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.search.PageResult;
import com.jobhunter.security.CurrentUser;

/**
 * The admin's approval of HR-directory contacts: one by one, or company by company for many contacts from one source
 * (such as the hundreds of a companies workbook). Under /api/admin/**, so SecurityConfig lets only ADMIN users in.
 * Errors: ContactsErrorHandler.
 */
@RestController
@RequestMapping("/api/admin/contacts")
public class AdminContactsController {

    public record VisibilityRequest(String visibility) {}

    public record VisibilityResult(Long id, String visibility, Instant approvedAt) {}

    /** One decision for a company's waiting contacts, e.g. {"companyKey": "acme", "kind": "INBOXES", "visibility": "PUBLIC"}. */
    public record CompanyDecisionRequest(String source, String companyKey, String kind, String visibility) {}

    private final HrDirectoryService directory;
    private final SuggestionReview review;
    private final CurrentUser currentUser;

    public AdminContactsController(HrDirectoryService directory, SuggestionReview review, CurrentUser currentUser) {
        this.directory = directory;
        this.review = review;
        this.currentUser = currentUser;
    }

    /** Contacts that users suggested for the directory (and the captured ones), waiting for a decision. */
    @GetMapping("/suggested")
    public HrDirectoryService.SuggestionPage suggested(@RequestParam(defaultValue = "0") int page,
                                                       @RequestParam(defaultValue = "" + HrDirectoryService.DEFAULT_PAGE_SIZE) int size) {
        return directory.suggestions(page, size);
    }

    /** {"visibility": "PUBLIC"} approves, {"visibility": "PRIVATE"} rejects (or takes a contact out of the directory). */
    @PatchMapping("/{id}/visibility")
    public ResponseEntity<VisibilityResult> setVisibility(@PathVariable Long id, @RequestBody VisibilityRequest body) {
        Optional<Contact> changed = directory.setVisibility(id, body == null ? null : body.visibility(), currentUser.id());
        return ResponseEntity.of(changed.map(c -> new VisibilityResult(c.getId(), c.getVisibility().name(), c.getApprovedAt())));
    }

    /**
     * The companies whose suggested contacts from one source wait for a decision (default: the companies workbook),
     * with those contacts, in the paged shape {items, total, page, size, pages} plus "waiting" (all such contacts).
     */
    @GetMapping("/review")
    public Map<String, Object> review(@RequestParam(defaultValue = WorkbookContactImport.SOURCE_WORKBOOK) String source,
                                      @RequestParam(required = false) String q,
                                      @RequestParam(defaultValue = "0") int page,
                                      @RequestParam(defaultValue = "" + SuggestionReview.DEFAULT_PAGE_SIZE) int size) {
        PageResult<SuggestionReview.ReviewCompany> found = review.companies(source, q, page, size);
        Map<String, Object> out = found.toMap();
        out.put("waiting", review.countWaiting(source));
        return out;
    }

    /** Approves (PUBLIC) or rejects (PRIVATE) a company's waiting team inboxes, people, or all of its waiting contacts. */
    @PostMapping("/review/decide")
    public SuggestionReview.Decision decide(@RequestBody CompanyDecisionRequest body) {
        if (body == null) throw new IllegalArgumentException("Send the company, the kind and the visibility");
        String source = body.source() == null ? WorkbookContactImport.SOURCE_WORKBOOK : body.source();
        return review.decide(source, body.companyKey(), body.kind(), body.visibility(), currentUser.id());
    }

    /**
     * Approved contacts that a companies file changes ("e-mail: a -> b"), waiting for the admin, in the paged shape
     * {items, total, page, size, pages}.
     */
    @GetMapping("/review/changes")
    public Map<String, Object> sheetChanges(@RequestParam(defaultValue = "0") int page,
                                            @RequestParam(defaultValue = "" + SuggestionReview.DEFAULT_PAGE_SIZE) int size) {
        return review.sheetChanges(page, size).toMap();
    }

    /** Takes the file's value into the approved contact. */
    @PostMapping("/review/changes/{id}/accept")
    public ResponseEntity<Map<String, Object>> acceptSheetChange(@PathVariable Long id) {
        return review.acceptSheetChange(id) ? ResponseEntity.ok(Map.of("accepted", true)) : ResponseEntity.notFound().build();
    }

    /** Keeps the approved contact as it is. */
    @PostMapping("/review/changes/{id}/ignore")
    public ResponseEntity<Map<String, Object>> ignoreSheetChange(@PathVariable Long id) {
        return review.ignoreSheetChange(id) ? ResponseEntity.ok(Map.of("ignored", true)) : ResponseEntity.notFound().build();
    }
}
