package com.jobhunter.security.twostep;

/**
 * A refused 2-step sign-in step. 400: a wrong code (attemptsLeft says how many tries remain). 401: nothing waits for
 * a code any more (expired, too many wrong codes, or no password was typed): the page goes back to the sign-in page.
 */
public class SignInStepRefused extends RuntimeException {

    private final int status;
    private final Integer attemptsLeft;

    SignInStepRefused(int status, String message, Integer attemptsLeft) {
        super(message);
        this.status = status;
        this.attemptsLeft = attemptsLeft;
    }

    public int status() { return status; }
    public Integer attemptsLeft() { return attemptsLeft; }
}
