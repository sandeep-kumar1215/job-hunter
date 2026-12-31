package com.jobhunter.admin;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin → Settings → Search synonyms (SearchSynonymsService). Under /api/admin/**, so SecurityConfig lets only ADMIN
 * users in, and a save needs the CSRF token like every change. A refused list gives 400 {"error": "..."}
 * (AdminErrorHandler) naming the line; the answer of a save is the card again.
 */
@RestController
@RequestMapping("/api/admin/search-synonyms")
public class SearchSynonymsAdminController {

    /** The box of the card, one group per line: "intern = internship, trainee"; empty = the default list. */
    public record SynonymsChange(String synonyms) {}

    private final SearchSynonymsService synonyms;

    public SearchSynonymsAdminController(SearchSynonymsService synonyms) {
        this.synonyms = synonyms;
    }

    @GetMapping
    public SearchSynonymsService.AdminView get() {
        return synonyms.adminView();
    }

    /** The search uses the saved groups at once. */
    @PutMapping
    public SearchSynonymsService.AdminView save(@RequestBody SynonymsChange change) {
        return synonyms.change(change.synonyms());
    }
}
