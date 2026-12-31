package com.jobhunter.security.protection;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import org.springframework.stereotype.Component;

/**
 * The sign-up form's protection against bots, with no outside service (used by SignUpService):
 * - at most 5 sign-ups per hour from one network address;
 * - a hidden "website" field, the honeypot: people never see it, form-filling bots fill it in;
 * - the bot puzzle must be solved (PuzzleService);
 * - the form must have been open for at least 3 seconds, which is faster than any person can fill it in.
 * The refusals of a bot say little on purpose ("reload the page and try again"): a bot learns nothing, and a person
 * who somehow meets one just tries again.
 */
@Component
public class SignUpGuard {

    public static final int MAX_SIGN_UPS_PER_HOUR = 5;
    public static final Duration SIGN_UP_WINDOW = Duration.ofHours(1);
    public static final Duration MIN_FILL_TIME = Duration.ofSeconds(3);

    public static final String TOO_MANY_SIGN_UPS = "Too many sign-ups from your network in the last hour. "
            + "Please try again later.";
    public static final String NOT_ACCEPTED = "We could not accept the form. Please reload the page and try again.";
    public static final String PUZZLE_MISSING = "The security check of your browser did not finish. "
            + "Wait a moment and send the form again, or reload the page.";

    private final AttemptCounter signUps = new AttemptCounter(SIGN_UP_WINDOW);
    private final PuzzleService puzzles;

    public SignUpGuard(PuzzleService puzzles) {
        this.puzzles = puzzles;
    }

    /** The checks that need no typing: the limit per network address and the honeypot. */
    public void checkAddressAndHoneypot(String address, String honeypot, Instant now) {
        if (signUps.count(address, now) >= MAX_SIGN_UPS_PER_HOUR) throw new TooManyAttemptsException(TOO_MANY_SIGN_UPS);
        if (honeypot != null && !honeypot.isEmpty()) throw new IllegalArgumentException(NOT_ACCEPTED);
    }

    /**
     * The puzzle and the time the form was open, checked once the fields are right: a typo in the password must not
     * use up the puzzle. The puzzle was handed out when the page opened, so its time is when the form was opened.
     */
    public void checkPuzzleAndSpeed(String challenge, String answer, Instant now) {
        Optional<Instant> formOpenedAt = puzzles.checkAnswer(challenge, answer, now);
        if (formOpenedAt.isEmpty()) throw new IllegalArgumentException(PUZZLE_MISSING);
        if (Duration.between(formOpenedAt.get(), now).compareTo(MIN_FILL_TIME) < 0) {
            throw new IllegalArgumentException(NOT_ACCEPTED);
        }
    }

    /** One more sign-up from this address (counted only when it got through every check). */
    public void countSignUp(String address, Instant now) {
        signUps.record(address, now);
    }

    /** Forgets the counts (used by the tests, so one test's sign-ups never block the next). */
    public void forgetEverything() {
        signUps.forgetAll();
    }
}
