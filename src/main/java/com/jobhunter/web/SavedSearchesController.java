package com.jobhunter.web;

import java.util.Map;
import java.util.Optional;

import org.springframework.http.HttpStatus;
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

import com.jobhunter.savedsearch.SavedSearchExistsException;
import com.jobhunter.savedsearch.SavedSearchService;
import com.jobhunter.savedsearch.SavedSearchService.ChangeRequest;
import com.jobhunter.savedsearch.SavedSearchService.SaveRequest;
import com.jobhunter.savedsearch.SavedSearchService.SavedSearchList;
import com.jobhunter.savedsearch.SavedSearchService.SavedSearchView;
import com.jobhunter.security.CurrentUser;
import com.jobhunter.util.RefusalLog;

import jakarta.servlet.http.HttpServletRequest;

/**
 * A job seeker's saved searches (savedsearch.SavedSearchService): the Jobs page's "Save this search", the Home page's
 * "Your saved searches" card and the menu's badge of new jobs. Each user only ever sees and changes his own: every
 * call works on the signed-in user's id (CurrentUser), so the id of another user's saved search finds nothing (404).
 * The admin runs the platform and does not look for jobs: changes are refused for him (ApplicantOnly, 403 through
 * ApplicantOnlyErrors); reading stays open for his read-only "View as" (?userId=).
 */
@RestController
@RequestMapping("/api/saved-searches")
public class SavedSearchesController {

    private static final String NOT_FOUND = "No such saved search";

    private final SavedSearchService savedSearches;
    private final CurrentUser currentUser;

    public SavedSearchesController(SavedSearchService savedSearches, CurrentUser currentUser) {
        this.savedSearches = savedSearches;
        this.currentUser = currentUser;
    }

    /** { items: [{ id, name, q, where, exp, type, loc, company, summary, jobsLink, newCount, ... }], totalNew, limit }. */
    @GetMapping
    public SavedSearchList list(@RequestParam(required = false) Long userId) {
        return savedSearches.list(currentUser.viewUserId(userId));
    }

    /** Saves the Jobs page's filters: 201 with the saved search; 400 for a bad value or the limit, 409 for a twin. */
    @PostMapping
    public ResponseEntity<SavedSearchView> save(@RequestBody SaveRequest request) {
        Long me = ApplicantOnly.applicantId(currentUser);
        return ResponseEntity.status(HttpStatus.CREATED).body(savedSearches.save(me, request));
    }

    /** Renames it ({ "name": "..." }) and / or sets its notify flag. */
    @PatchMapping("/{id}")
    public ResponseEntity<?> change(@PathVariable Long id, @RequestBody ChangeRequest request) {
        Long me = ApplicantOnly.applicantId(currentUser);
        return okOrNotFound(savedSearches.change(me, id, request));
    }

    /** The user opened its jobs: its "N new" starts again from 0. */
    @PostMapping("/{id}/seen")
    public ResponseEntity<?> seen(@PathVariable Long id) {
        Long me = ApplicantOnly.applicantId(currentUser);
        return okOrNotFound(savedSearches.markSeen(me, id));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<?> delete(@PathVariable Long id) {
        Long me = ApplicantOnly.applicantId(currentUser);
        if (!savedSearches.delete(me, id)) return notFound();
        return ResponseEntity.noContent().build();
    }

    /** A bad filter value (the Jobs page's own message, e.g. "exp must be intern, 0-1, ..."), a bad name or the limit. */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e, HttpServletRequest request) {
        RefusalLog.write(request, HttpStatus.BAD_REQUEST, e.getMessage());
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }

    /** The same filters are saved already: 409, the message names the saved search the user has. */
    @ExceptionHandler(SavedSearchExistsException.class)
    public ResponseEntity<Map<String, String>> alreadySaved(SavedSearchExistsException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", e.getMessage()));
    }

    private static ResponseEntity<?> okOrNotFound(Optional<SavedSearchView> view) {
        if (view.isEmpty()) return notFound();
        return ResponseEntity.ok(view.get());
    }

    private static ResponseEntity<Map<String, String>> notFound() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", NOT_FOUND));
    }
}
