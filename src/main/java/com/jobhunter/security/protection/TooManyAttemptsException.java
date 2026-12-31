package com.jobhunter.security.protection;

/**
 * Too many tries from one network address in a short time (e.g. the 6th sign-up within an hour).
 * SecurityErrorHandler answers it with HTTP 429 "Too Many Requests" and the message, which says when to try again.
 */
public class TooManyAttemptsException extends RuntimeException {

    public TooManyAttemptsException(String message) {
        super(message);
    }
}
