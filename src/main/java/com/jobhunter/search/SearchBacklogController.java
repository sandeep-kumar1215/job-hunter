package com.jobhunter.search;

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

import com.jobhunter.service.RefreshService;

/**
 * The admin's search backlog: list it, "Fetch now", ignore or restore a search, retry a FAILED one. Under
 * /api/admin/**, so SecurityConfig lets only ADMIN users in. Errors: admin/AdminErrorHandler.
 */
@RestController
@RequestMapping("/api/admin/search-backlog")
public class SearchBacklogController {

    /** {"status": "IGNORED"} or {"status": "WAITING"} (restore, or retry a FAILED search). */
    public record StatusChange(String status) {}

    private final SearchBacklogService backlog;
    private final RefreshService refresh;

    public SearchBacklogController(SearchBacklogService backlog, RefreshService refresh) {
        this.backlog = backlog;
        this.refresh = refresh;
    }

    /** @param status WAITING, FETCHED, FAILED, IGNORED, or none for every search */
    @GetMapping
    public PageResult<SearchBacklogService.BacklogView> list(@RequestParam(required = false) String status,
                                                             @RequestParam(defaultValue = "0") int page,
                                                             @RequestParam(defaultValue = "" + PageResult.DEFAULT_SIZE) int size) {
        return backlog.page(status, page, size);
    }

    /** Explores this search at once, like "Find jobs". started = false when another refresh is running. */
    @PostMapping("/{id}/fetch")
    public ResponseEntity<Map<String, Object>> fetchNow(@PathVariable Long id) {
        Optional<SearchBacklog> search = backlog.find(id);
        if (search.isEmpty()) return ResponseEntity.notFound().build();
        boolean started = refresh.exploreBacklogNow(search.get());
        return ResponseEntity.ok(Map.of("started", started, "running", refresh.running()));
    }

    @PatchMapping("/{id}")
    public ResponseEntity<SearchBacklogService.BacklogView> setStatus(@PathVariable Long id,
                                                                      @RequestBody StatusChange change) {
        return ResponseEntity.of(backlog.setStatus(id, change == null ? null : change.status()));
    }
}
