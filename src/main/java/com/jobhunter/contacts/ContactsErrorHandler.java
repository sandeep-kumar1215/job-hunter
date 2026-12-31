package com.jobhunter.contacts;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.jobhunter.util.RefusalLog;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Turns the errors of the contacts and HR-directory controllers (this package only) into the short JSON answer the
 * dashboard shows, {"error": "..."}: a wrong field (IllegalArgumentException) or a body that is not JSON gives 400.
 * Each refusal is also written to the log (RefusalLog), so "POST /api/contacts 400" in the request log has its reason.
 */
@RestControllerAdvice(basePackageClasses = ContactsController.class)
public class ContactsErrorHandler {

    private static final String NOT_JSON = "The request is not a JSON object";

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
