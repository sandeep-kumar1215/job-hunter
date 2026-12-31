package com.jobhunter.security.protection;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.stereotype.Service;

/**
 * The bot puzzle ("proof of work"), with no outside service and nothing for the person to do.
 * The server hands out a signed challenge; the browser tries the numbers 0, 1, 2, ... until the SHA-256 hash of
 * "challenge:number" starts with ZERO_BITS zero bits (about a second, auth.js), and sends
 * that number along with the form. Checking it costs the server one hash. A person never notices; a bot that wants
 * to send thousands of forms must spend a second of computing on each one.
 * A challenge is "v1.<issued at, epoch seconds>.<zero bits>.<random>.<signature>". The signature (HMAC-SHA256 with
 * a secret made at start-up) means nobody can make his own challenges or change the time inside; a challenge
 * expires after VALID_FOR and works only once. The time inside also tells SignUpGuard when the form was opened.
 */
@Service
public class PuzzleService {

    /** 15 zero bits: about 33,000 tries on average, around a second on a slow laptop (much less on most). */
    public static final int ZERO_BITS = 15;
    public static final Duration VALID_FOR = Duration.ofHours(1);
    static final String VERSION = "v1";
    private static final int SECRET_BYTES = 32;
    private static final int RANDOM_BYTES = 12;
    /** Answers remembered at most (one hour of answers in practice), so a flood cannot fill the memory. */
    private static final int MAX_REMEMBERED_ANSWERS = 100_000;
    private static final Pattern ANSWER = Pattern.compile("[0-9]{1,12}");
    private static final Pattern CHALLENGE_PART = Pattern.compile("[A-Za-z0-9_-]+");

    /** What the page gets: the challenge and how many zero bits the hash must start with. */
    public record Puzzle(String challenge, int zeroBits) {}

    private final SecureRandom random = new SecureRandom();
    private final byte[] secret = new byte[SECRET_BYTES];
    /** Challenges already answered, until they expire anyway. The oldest are dropped first. */
    private final Map<String, Instant> answered = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Instant> eldest) {
            return size() > MAX_REMEMBERED_ANSWERS;
        }
    };

    public PuzzleService() {
        random.nextBytes(secret);
    }

    public Puzzle newPuzzle(Instant now) {
        byte[] randomPart = new byte[RANDOM_BYTES];
        random.nextBytes(randomPart);
        String body = VERSION + "." + now.getEpochSecond() + "." + ZERO_BITS + "." + base64(randomPart);
        return new Puzzle(body + "." + signature(body), ZERO_BITS);
    }

    /**
     * When the answer is right, the challenge is genuine and not expired, and was not answered before: the time the
     * puzzle was handed out. Empty in every other case (missing, made up, expired, used twice, wrong number).
     */
    public Optional<Instant> checkAnswer(String challenge, String answer, Instant now) {
        if (challenge == null || answer == null || !ANSWER.matcher(answer).matches()) return Optional.empty();
        String[] parts = challenge.split("\\.");
        if (parts.length != 5 || !VERSION.equals(parts[0]) || !isGenuine(parts)) return Optional.empty();

        Instant issuedAt = Instant.ofEpochSecond(Long.parseLong(parts[1]));
        int zeroBits = Integer.parseInt(parts[2]);
        Instant expiresAt = issuedAt.plus(VALID_FOR);
        if (issuedAt.isAfter(now) || !expiresAt.isAfter(now)) return Optional.empty();
        if (leadingZeroBits(sha256(challenge + ":" + answer)) < zeroBits) return Optional.empty();
        if (!markAnswered(challenge, expiresAt, now)) return Optional.empty();
        return Optional.of(issuedAt);
    }

    /** The signature matches the other four parts, and they have the expected form. */
    private boolean isGenuine(String[] parts) {
        if (!parts[1].matches("[0-9]{1,12}") || !parts[2].matches("[0-9]{1,2}")) return false;
        if (!CHALLENGE_PART.matcher(parts[3]).matches() || !CHALLENGE_PART.matcher(parts[4]).matches()) return false;
        String body = parts[0] + "." + parts[1] + "." + parts[2] + "." + parts[3];
        // MessageDigest.isEqual takes the same time however many characters match, so guessing gives no hints
        return MessageDigest.isEqual(signature(body).getBytes(StandardCharsets.US_ASCII),
                parts[4].getBytes(StandardCharsets.US_ASCII));
    }

    /** False when this challenge was answered before: one solved puzzle cannot be used for many forms. */
    private synchronized boolean markAnswered(String challenge, Instant expiresAt, Instant now) {
        // The oldest answers come first: drop those that have expired anyway
        Iterator<Instant> oldestFirst = answered.values().iterator();
        while (oldestFirst.hasNext() && !oldestFirst.next().isAfter(now)) {
            oldestFirst.remove();
        }
        return answered.putIfAbsent(challenge, expiresAt) == null;
    }

    static int leadingZeroBits(byte[] hash) {
        int bits = 0;
        for (byte value : hash) {
            if (value == 0) {
                bits += 8;
                continue;
            }
            return bits + Integer.numberOfLeadingZeros(value & 0xff) - 24;   // an int has 24 bits more than a byte
        }
        return bits;
    }

    static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 is missing in this Java", e);
        }
    }

    private String signature(String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return base64(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 is missing in this Java", e);
        }
    }

    /** URL-safe Base64 without "=" padding: only letters, digits, "-" and "_", never a "." */
    private static String base64(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
