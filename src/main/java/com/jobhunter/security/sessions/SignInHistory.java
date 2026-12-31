package com.jobhunter.security.sessions;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The sign-in history of every account: each sign-in and each failed attempt, with time, address and browser.
 * The user sees his last 20 on Account & security ("Not you? Change your password now"), and once after each
 * sign-in the header says "Last sign-in: yesterday 22:54 on Chrome, Windows".
 * Recorded by: SignInSteps (password, Google, 2-step), RevocableRememberMe (keep me signed in),
 * FailedSignInListener (wrong password, paused, disabled) and the 2-step check (wrong codes).
 * The protection code may record its own results here too (record(userId, SignInResult.PAUSED, client)).
 */
@Service
public class SignInHistory {

    /** How many sign-ins Account & security shows. */
    public static final int SHOWN_SIGN_INS = 20;
    private static final List<SignInResult> SUCCESSES = successes();

    private final SignInEventRepository events;

    public SignInHistory(SignInEventRepository events) {
        this.events = events;
    }

    @Transactional
    public void record(Long userId, SignInResult result, ClientInfo client) {
        if (userId == null) return;
        events.save(new SignInEvent(userId, result, client == null ? ClientInfo.NONE : client, Instant.now()));
    }

    /** The newest sign-ins and attempts first. */
    public List<SignInEvent> latest(Long userId) {
        return events.findByUserIdOrderByOccurredAtDescIdDesc(userId, PageRequest.of(0, SHOWN_SIGN_INS));
    }

    /**
     * The successful sign-in before the current one: the newest success is the sign-in that opened this session,
     * so the one before it is what "Last sign-in" shows. Empty on the very first sign-in.
     */
    public Optional<SignInEvent> previousSuccess(Long userId) {
        List<SignInEvent> lastTwo = events.findByUserIdAndResultInOrderByOccurredAtDescIdDesc(userId, SUCCESSES,
                PageRequest.of(0, 2));
        return lastTwo.size() < 2 ? Optional.empty() : Optional.of(lastTwo.get(1));
    }

    /** E.g. the wrong 2-step codes of the last 15 minutes (TwoStepSignInController's limit). */
    public long countSince(Long userId, SignInResult result, Instant since) {
        return events.countByUserIdAndResultAndOccurredAtAfter(userId, result, since);
    }

    private static List<SignInResult> successes() {
        List<SignInResult> successes = new ArrayList<>();
        for (SignInResult result : SignInResult.values()) {
            if (result.isSuccess()) successes.add(result);
        }
        return List.copyOf(successes);
    }
}
