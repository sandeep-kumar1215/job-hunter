package com.jobhunter.security.protection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.jobhunter.security.AppUserRepository;

/**
 * LoginThrottle keeps the typed name of an unknown account in memory: a very long one counts under one shared
 * key (and is never looked up in the database), and case and spaces do not make a name new.
 */
class LoginThrottleNameTest {

    private static final String ADDRESS = "10.0.0.1";

    private final AppUserRepository accounts = mock(AppUserRepository.class);
    private final LoginThrottle throttle = new LoginThrottle(accounts);

    private void noAccountHasThisName() {
        when(accounts.findByUsername(anyString())).thenReturn(Optional.empty());
        when(accounts.findByEmailIgnoreCase(anyString())).thenReturn(Optional.empty());
    }

    private LoginThrottle.Verdict verdictFor(String typedLogin, Instant now) {
        LoginThrottle.Attempt attempt = throttle.startAttempt(typedLogin, ADDRESS, now);
        throttle.finish(attempt);
        return attempt.verdict();
    }

    @Test
    void veryLongTypedNamesAllCountUnderOneSharedKey() {
        noAccountHasThisName();
        Instant now = Instant.now();

        for (int i = 0; i < LoginThrottle.PUZZLE_AFTER_FAILURES; i++) {
            throttle.recordFailure("x".repeat(100_000) + i, ADDRESS, now);
        }

        String anotherLongName = "y".repeat(LoginThrottle.MAX_KEPT_NAME_LENGTH + 1);
        assertThat(verdictFor(anotherLongName, now)).isEqualTo(LoginThrottle.Verdict.PUZZLE_FIRST);
        assertThat(verdictFor("short-name", now)).isEqualTo(LoginThrottle.Verdict.CHECK_PASSWORD);
        verify(accounts, never()).findByUsername(argThat(name -> name.length() > LoginThrottle.MAX_KEPT_NAME_LENGTH));
    }

    @Test
    void aTypedNameCountsTheSameWhateverItsCaseAndSpaces() {
        noAccountHasThisName();
        Instant now = Instant.now();

        throttle.recordFailure("  Some  Body ", ADDRESS, now);
        throttle.recordFailure("SOME BODY", ADDRESS, now);
        throttle.recordFailure("some\tbody", ADDRESS, now);

        assertThat(verdictFor("some body", now)).isEqualTo(LoginThrottle.Verdict.PUZZLE_FIRST);
    }
}
