package com.jobhunter.admin;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.jobhunter.health.HealthController;
import com.jobhunter.search.SearchBacklogController;
import com.jobhunter.util.RefusalLog;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Turns the errors of the admin's settings, search-backlog and health endpoints into the short JSON answer the dashboard
 * shows, {"error": "..."}: a wrong value (IllegalArgumentException) or a body that is not JSON gives 400.
 * Each refusal is also written to the log (RefusalLog).
 */
@RestControllerAdvice(basePackageClasses = {AdminSettingsController.class, SearchBacklogController.class,
        HealthController.class})
public class AdminErrorHandler {

    private static final String NOT_JSON = "The request is not a valid JSON object";

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e, HttpServletRequest request) {
        String message = e.getMessage() == null ? "Invalid request" : e.getMessage();
        RefusalLog.write(request, HttpStatus.BAD_REQUEST, message);
        return ResponseEntity.badRequest().body(Map.of("error", message));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, String>> unreadable(HttpMessageNotReadableException e, HttpServletRequest request) {
        RefusalLog.write(request, HttpStatus.BAD_REQUEST, NOT_JSON);      // not e's message: it may quote the body
        return ResponseEntity.badRequest().body(Map.of("error", NOT_JSON));
    }
}
