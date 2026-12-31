package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.jobhunter.security.protection.PasswordPolicy;

/**
 * The password rules (PasswordPolicy, the same for sign-up, setup, My account and the admin's reset): at least 12
 * characters and at most 72 bytes, no composition rules, and nothing on the list of the 10,000 most common
 * passwords, repeated or a simple run.
 */
class PasswordPolicyTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "monsoon tea at five",          // a pass-phrase: the best kind
            "correct-horse-7",
            "alllowercaseletters",          // no "one capital, one digit" rules
            "पासवर्ड बहुत लंबा है",           // other alphabets are fine
    })
    void goodPasswordsAreAccepted(String password) {
        assertThat(PasswordPolicy.problemWith(password)).isNull();
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
            "short-pass        | TOO_SHORT",
            "elevenchars       | TOO_SHORT",
            "password1234      | TOO_COMMON",      // a common password with digits added
            "Password1234!     | TOO_COMMON",
            "!!sunshine2026    | TOO_COMMON",
            "iloveyou12345     | TOO_COMMON",
            "qwertyqwerty      | REPEATED",
            "aaaaaaaaaaa1      | REPEATED",
            "abcabcabcabc      | REPEATED",
            "123456789012      | RUN",
            "abcdefghijklm     | RUN",
            "qwertyuiopasd     | RUN",
            "1qaz2wsx3edc      | RUN",
    })
    void weakPasswordsAreRefusedWithTheirReason(String password, String reason) {
        String expected = switch (reason) {
            case "TOO_SHORT" -> PasswordPolicy.TOO_SHORT;
            case "TOO_COMMON" -> PasswordPolicy.TOO_COMMON;
            case "REPEATED" -> PasswordPolicy.REPEATED;
            default -> PasswordPolicy.RUN;
        };
        assertThat(PasswordPolicy.problemWith(password)).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(ints = {72, 73})
    void atMost72BytesBecauseBCryptReadsNoMore(int bytes) {
        String password = "tea at five " + "x".repeat(bytes - 12);

        String problem = PasswordPolicy.problemWith(password);

        if (bytes <= PasswordPolicy.MAX_BYTES) assertThat(problem).isNull();
        else assertThat(problem).isEqualTo(PasswordPolicy.TOO_LONG);
    }

    @ParameterizedTest
    @ValueSource(strings = {"unbelievable", "contortionist", "scandinavian"})
    void theLongEntriesOfTheCommonListAreRefusedToo(String password) {
        // The SecLists file has a few entries of 12 or more letters: proof that the whole file was read
        assertThat(PasswordPolicy.problemWith(password)).isEqualTo(PasswordPolicy.TOO_COMMON);
    }
}
