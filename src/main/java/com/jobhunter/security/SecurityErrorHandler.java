package com.jobhunter.security;

import java.util.Map;
import java.util.NoSuchElementException;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.jobhunter.security.protection.TooManyAttemptsException;
import com.jobhunter.util.RefusalLog;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Turns the account rules' exceptions into clear JSON errors ({"error": "..."}, like the rest of the API)
 * for the controllers of this package and of its sub-package security/protection (Spring compares the start of
 * the package name). Each refusal is also written to the log (RefusalLog).
 */
@RestControllerAdvice(basePackageClasses = AuthController.class)
public class SecurityErrorHandler {

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badInput(IllegalArgumentException e, HttpServletRequest request) {
        return error(request, HttpStatus.BAD_REQUEST, e.getMessage());
    }

    /** Too many tries from one network address, e.g. the 6th sign-up within an hour: HTTP 429 says "wait". */
    @ExceptionHandler(TooManyAttemptsException.class)
    public ResponseEntity<Map<String, String>> tooMany(TooManyAttemptsException e, HttpServletRequest request) {
        return error(request, HttpStatus.TOO_MANY_REQUESTS, e.getMessage());
    }

    /** "Not allowed right now", e.g. a second setup after the admin exists. */
    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, String>> notNow(IllegalStateException e, HttpServletRequest request) {
        return error(request, HttpStatus.CONFLICT, e.getMessage());
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Map<String, String>> notFound(NoSuchElementException e, HttpServletRequest request) {
        return error(request, HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, String>> unreadable(HttpMessageNotReadableException e, HttpServletRequest request) {
        // not e's message: it may quote the body, and the body of these requests can hold a password
        return error(request, HttpStatus.BAD_REQUEST, "The request is not a valid JSON object");
    }

    private static ResponseEntity<Map<String, String>> error(HttpServletRequest request, HttpStatus status, String message) {
        String text = message == null ? status.getReasonPhrase() : message;
        RefusalLog.write(request, status, text);
        return ResponseEntity.status(status).body(Map.of("error", text));
    }
}
