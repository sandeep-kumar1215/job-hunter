package com.jobhunter.security.twostep;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Time-based one-time codes (TOTP, RFC 6238), the 6-digit codes of Google Authenticator, Microsoft Authenticator
 * and other free authenticator apps. The app and the phone share a secret key; both turn "the current 30-second
 * step" into a code with HMAC-SHA1 (RFC 4226), so the phone needs no network and the app sends no message.
 * Pure functions only: TwoStepService decides which steps it accepts and remembers the last one used.
 */
public final class Totp {

    /** Every 30 seconds a new code (the period all authenticator apps use by default). */
    public static final int STEP_SECONDS = 30;
    public static final int CODE_DIGITS = 6;
    /** 20 random bytes (160 bits), the key size RFC 4226 recommends for HMAC-SHA1. */
    public static final int SECRET_BYTES = 20;

    private static final String HMAC = "HmacSHA1";
    private static final int[] POWERS_OF_TEN = {1, 10, 100, 1_000, 10_000, 100_000, 1_000_000, 10_000_000, 100_000_000};

    private Totp() {}

    /** The 30-second step a moment belongs to: the number of whole steps since 1970 (RFC 6238 "T"). */
    public static long stepAt(Instant moment) {
        return Math.floorDiv(moment.getEpochSecond(), STEP_SECONDS);
    }

    /** The app's 6-digit code for one step, with leading zeros ("004211"). */
    public static String code(byte[] secret, long step) {
        return code(secret, step, CODE_DIGITS);
    }

    /** RFC 4226 section 5.3: HMAC of the step number, "dynamic truncation" to 31 bits, the last digits. */
    static String code(byte[] secret, long step, int digits) {
        byte[] hash = hmacSha1(secret, ByteBuffer.allocate(Long.BYTES).putLong(step).array());
        int offset = hash[hash.length - 1] & 0x0f;
        int binary = ((hash[offset] & 0x7f) << 24)
                | ((hash[offset + 1] & 0xff) << 16)
                | ((hash[offset + 2] & 0xff) << 8)
                | (hash[offset + 3] & 0xff);
        String number = Integer.toString(binary % POWERS_OF_TEN[digits]);
        return "0".repeat(digits - number.length()) + number;
    }

    /** Compares in constant time, so the answer time does not tell an attacker how many digits were right. */
    public static boolean sameCode(String expected, String typed) {
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), typed.getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] hmacSha1(byte[] key, byte[] message) {
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(new SecretKeySpec(key, HMAC));
            return mac.doFinal(message);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA1 is not available in this Java", e);
        }
    }
}
