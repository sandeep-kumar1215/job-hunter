package com.jobhunter.web;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Turns ApplicantOnly's refusal into the short JSON answer the dashboard shows: 403 {"error": "The admin runs the
 * platform ..."}. Only for the controllers of the job pipeline and of the saved searches.
 */
@RestControllerAdvice(assignableTypes = {ApiController.class, ApplicationsController.class, SavedSearchesController.class})
public class ApplicantOnlyErrors {

    @ExceptionHandler(AdminDoesNotApplyException.class)
    public ResponseEntity<Map<String, String>> adminDoesNotApply(AdminDoesNotApplyException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", e.getMessage()));
    }
}
