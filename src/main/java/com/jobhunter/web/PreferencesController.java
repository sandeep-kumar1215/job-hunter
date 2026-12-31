package com.jobhunter.web;

import java.util.Map;
import java.util.NoSuchElementException;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.security.CurrentUser;
import com.jobhunter.service.ProfileService;
import com.jobhunter.service.ProfileService.PreferencesInput;
import com.jobhunter.service.ProfileService.PreferencesView;
import com.jobhunter.util.RefusalLog;

import jakarta.servlet.http.HttpServletRequest;

/**
 * "What jobs do you want?" (the card on the Skills tab, preferences.js): the user's target roles, experience level,
 * job types, education and words to avoid. Saving them re-scores his jobs in the background, like a skill change.
 * Always the logged-in user's own; the admin may add ?userId= to read or set another user's (CurrentUser.viewUserId).
 */
@RestController
@RequestMapping("/api/profile/preferences")
public class PreferencesController {

    private final ProfileService profile;
    private final CurrentUser currentUser;

    public PreferencesController(ProfileService profile, CurrentUser currentUser) {
        this.profile = profile;
        this.currentUser = currentUser;
    }

    @GetMapping
    public PreferencesView get(@RequestParam(required = false) Long userId) {
        return profile.preferences(currentUser.viewUserId(userId));
    }

    @PutMapping
    public PreferencesView put(@RequestParam(required = false) Long userId, @RequestBody PreferencesInput in) {
        return profile.updatePreferences(currentUser.viewUserId(userId), in);
    }

    /** Bad input (an unknown level, too many roles, ...): HTTP 400 with a message that says what to change. */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e, HttpServletRequest request) {
        String message = e.getMessage() == null ? "Invalid request" : e.getMessage();
        RefusalLog.write(request, HttpStatus.BAD_REQUEST, message);
        return ResponseEntity.badRequest().body(Map.of("error", message));
    }

    /** The admin named a user who does not exist. */
    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Map<String, String>> notFound(NoSuchElementException e, HttpServletRequest request) {
        String message = e.getMessage() == null ? "Not found" : e.getMessage();
        RefusalLog.write(request, HttpStatus.NOT_FOUND, message);
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", message));
    }
}
