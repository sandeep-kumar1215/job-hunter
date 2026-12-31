package com.jobhunter.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

import com.jobhunter.security.protection.PuzzleService;

/**
 * The browser's part of the bot puzzle, in Java for the tests: try 0, 1, 2, ... until SHA-256("challenge:number")
 * starts with enough zero bits (the same as auth.js). Written here on its own, not copied from PuzzleService,
 * so the tests also check that the server and a separate solver agree. Plus the JSON of a sign-up form.
 */
final class TestPuzzles {

    /** A solved puzzle: what the page puts into the form. */
    record Solved(String challenge, String answer) {}

    private TestPuzzles() {}

    static Solved solve(PuzzleService.Puzzle puzzle) {
        for (long number = 0; ; number++) {
            if (zeroBitsAtStart(sha256(puzzle.challenge() + ":" + number)) >= puzzle.zeroBits()) {
                return new Solved(puzzle.challenge(), String.valueOf(number));
            }
        }
    }

    /** A number that does NOT solve the puzzle (what a bot that skips the work would send). */
    static String wrongAnswer(PuzzleService.Puzzle puzzle) {
        for (long number = 0; ; number++) {
            if (zeroBitsAtStart(sha256(puzzle.challenge() + ":" + number)) < puzzle.zeroBits()) return String.valueOf(number);
        }
    }

    /** The sign-up page's JSON (auth.js); puzzle and invite may be null. */
    static String signUpJson(String displayName, String email, String password, Solved puzzle, String invite) {
        return "{\"displayName\":" + quoted(displayName) + ",\"email\":" + quoted(email)
                + ",\"password\":" + quoted(password) + ",\"acceptedTerms\":true,\"website\":\"\""
                + ",\"puzzle\":" + quoted(puzzle == null ? null : puzzle.challenge())
                + ",\"puzzleAnswer\":" + quoted(puzzle == null ? null : puzzle.answer())
                + ",\"invite\":" + quoted(invite) + "}";
    }

    private static String quoted(String text) {
        return text == null ? "null" : "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static int zeroBitsAtStart(byte[] hash) {
        int bits = 0;
        for (byte value : hash) {
            for (int bit = 7; bit >= 0; bit--) {
                if ((value >> bit & 1) != 0) return bits;
                bits++;
            }
        }
        return bits;
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
