package com.jobhunter.contacts;

import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.search.PageResult;
import com.jobhunter.security.CurrentUser;

/**
 * The HR directory for every logged-in user: the approved (PUBLIC) contacts' shared fields, paged, and
 * "Save to my contacts". Errors: ContactsErrorHandler.
 */
@RestController
@RequestMapping("/api/directory")
public class HrDirectoryController {

    private final HrDirectoryService directory;
    private final CurrentUser currentUser;

    public HrDirectoryController(HrDirectoryService directory, CurrentUser currentUser) {
        this.directory = directory;
        this.currentUser = currentUser;
    }

    /**
     * One page of the directory in the paged shape {items, total, page, size, pages}, plus the companies for the
     * filter. page 0 = the first page; size at most HrDirectoryService.MAX_PAGE_SIZE.
     */
    @GetMapping
    public Map<String, Object> list(@RequestParam(required = false) String q,
                                    @RequestParam(required = false) String company,
                                    @RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "" + HrDirectoryService.DEFAULT_PAGE_SIZE) int size) {
        int pageSize = HrDirectoryService.pageRequest(page, size).getPageSize();   // the size after its limits
        // A page number too large for the database query is the last one it can reach (an empty page, not an error)
        HrDirectoryService.DirectoryPage found = directory.directory(q, company, PageResult.safePage(page, pageSize), size);
        PageResult<HrDirectoryService.DirectoryEntry> shown =
                new PageResult<>(found.items(), found.total(), found.page(), pageSize, found.pages());
        Map<String, Object> out = shown.toMap();
        out.put("companies", found.companies());
        return out;
    }

    /** Copies a directory contact into my contacts (no duplicate when I already have that person). */
    @PostMapping("/{id}/save")
    public ResponseEntity<HrDirectoryService.SaveResult> save(@PathVariable Long id) {
        return ResponseEntity.of(directory.saveToMyContacts(currentUser.id(), id));
    }
}
