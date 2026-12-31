package com.jobhunter.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;

import jakarta.servlet.http.HttpServletRequest;

/**
 * One INFO line in the app's log for every request the app refuses with a message, e.g.
 * "Refused POST /api/contacts (400): That phone number does not look right ...". Without it the request log only
 * shows "POST /api/contacts 400" and nobody can tell why. Every error handler of the app calls it just before it
 * answers. Only the method, the path (without the query string) and the answer's own message are written, with
 * SecretMask hiding any key or token in them: never a request body, a password or a token.
 */
public final class RefusalLog {

    private static final Logger log = LoggerFactory.getLogger(RefusalLog.class);
    /** Longest path and message written; longer ones are cut. */
    private static final int MAX_TEXT = 300;
    /** Control characters (line breaks, tabs, ...): a line break in a path or message could fake a second log line. */
    private static final String CONTROLS = "\\p{Cc}";

    private RefusalLog() {}

    public static void write(HttpServletRequest request, HttpStatus status, String message) {
        write(request, status.value(), message);
    }

    public static void write(HttpServletRequest request, int status, String message) {
        log.info("Refused {} {} ({}): {}", request.getMethod(), oneLine(request.getRequestURI()), status, oneLine(message));
    }

    /** The text on one line, cut to MAX_TEXT; "" for null. For any text from a request that goes into the log. */
    public static String oneLine(String text) {
        if (text == null) return "";
        return Text.cut(SecretMask.mask(text.replaceAll(CONTROLS, " ")), MAX_TEXT);
    }
}
