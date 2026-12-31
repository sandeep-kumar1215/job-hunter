package com.jobhunter.security.protection;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.core.io.ClassPathResource;

/**
 * The password rules, in one place for sign-up, the first admin's setup, My account and the admin's reset.
 * They follow NIST SP 800-63B (the US government's password guideline):
 * - at least 12 characters, and at most 72 bytes because BCrypt reads only the first 72 bytes (that is 72 plain
 *   letters, fewer in other alphabets). Long phrases such as "monsoon tea at five" are welcome.
 * - no "one capital, one symbol" rules: they make passwords harder to remember, not harder to guess.
 * - refused when it is on the list of the 10,000 most common passwords, also with digits or symbols around it
 *   ("Password1234!"), when it repeats a few characters ("abcabcabcabc") or is a simple run ("123456789012").
 * The list is a local file (resources/security/common-passwords.txt, from SecLists, MIT licence), so the check
 * works offline and no password leaves the app.
 */
public final class PasswordPolicy {

    public static final int MIN_LENGTH = 12;
    public static final int MAX_BYTES = 72;
    /** A password made of fewer different characters than this is mostly one character repeated. */
    static final int MIN_DIFFERENT_CHARACTERS = 5;
    static final String COMMON_PASSWORDS_FILE = "security/common-passwords.txt";

    public static final String TOO_SHORT = "Use at least " + MIN_LENGTH
            + " characters. A few words work well, for example \"monsoon tea at five\".";
    public static final String TOO_LONG = "The password is too long: use at most " + MAX_BYTES + " characters.";
    public static final String REPEATED = "Too easy to guess: it repeats the same few characters. "
            + "Use a few unrelated words instead.";
    public static final String RUN = "Too easy to guess: it is a simple run such as 123456 or qwerty. "
            + "Use a few unrelated words instead.";
    public static final String TOO_COMMON = "Too common: it is on the list of the 10,000 most used passwords. "
            + "Add a few unusual words.";

    /** Keyboard rows and number runs that people type as "random" passwords. */
    private static final String[] RUNS = {
            "012345678901234567890123456789", "987654321098765432109876543210",
            "abcdefghijklmnopqrstuvwxyz", "zyxwvutsrqponmlkjihgfedcba",
            "qwertyuiopasdfghjklzxcvbnm", "1qaz2wsx3edc4rfv5tgb6yhn7ujm8ik9ol0p", "qazwsxedcrfvtgbyhnujmikolp"};
    /** Digits and symbols at the start or the end: "password" is still "password" with "1234!" added. */
    private static final Pattern NON_LETTERS_AT_THE_EDGES = Pattern.compile("^[^\\p{L}]+|[^\\p{L}]+$");
    private static final Set<String> COMMON_PASSWORDS = loadCommonPasswords();

    private PasswordPolicy() {}

    /** Throws IllegalArgumentException with the reason when this password may not be used. */
    public static void check(String password) {
        String problem = problemWith(password);
        if (problem != null) throw new IllegalArgumentException(problem);
    }

    /** Why this password may not be used, in plain words; null when it is fine. */
    public static String problemWith(String password) {
        if (password == null || password.codePointCount(0, password.length()) < MIN_LENGTH) return TOO_SHORT;
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) return TOO_LONG;
        String lowerCase = password.toLowerCase(Locale.ROOT);
        if (isRepeated(lowerCase)) return REPEATED;
        if (isRun(lowerCase)) return RUN;
        if (isCommon(lowerCase)) return TOO_COMMON;
        return null;
    }

    /** "aaaaaaaaaaa1" (few different characters) or "qwertyqwerty" (one piece repeated). */
    static boolean isRepeated(String password) {
        if (password.chars().distinct().count() < MIN_DIFFERENT_CHARACTERS) return true;
        int length = password.length();
        for (int pieceLength = 1; pieceLength <= length / 2; pieceLength++) {
            if (length % pieceLength != 0) continue;
            String piece = password.substring(0, pieceLength);
            if (piece.repeat(length / pieceLength).equals(password)) return true;
        }
        return false;
    }

    /** "123456789012", "abcdefghijkl", "qwertyuiopas": a piece of a run, forwards. */
    static boolean isRun(String password) {
        for (String run : RUNS) {
            if (run.contains(password)) return true;
        }
        return false;
    }

    /** On the list as it is, or once the digits and symbols at its start and end are cut off. */
    static boolean isCommon(String password) {
        if (COMMON_PASSWORDS.contains(password)) return true;
        String core = NON_LETTERS_AT_THE_EDGES.matcher(password).replaceAll("");
        return !core.isEmpty() && COMMON_PASSWORDS.contains(core);
    }

    private static Set<String> loadCommonPasswords() {
        Set<String> passwords = new HashSet<>();
        try (InputStream file = new ClassPathResource(COMMON_PASSWORDS_FILE).getInputStream();
             BufferedReader reader = new BufferedReader(new InputStreamReader(file, StandardCharsets.UTF_8))) {
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                String password = line.trim().toLowerCase(Locale.ROOT);
                if (!password.isEmpty()) passwords.add(password);
            }
        } catch (IOException e) {
            throw new IllegalStateException("The list of common passwords (" + COMMON_PASSWORDS_FILE + ") is missing", e);
        }
        return Set.copyOf(passwords);
    }
}
