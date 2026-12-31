package com.jobhunter.security.sessions;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * SHA-256 for long random tokens (trusted-browser cookies) and for the public ids of devices. Enough for random
 * values of 128+ bits; passwords and short codes use BCrypt instead, which is slow on purpose.
 */
public final class Hashes {

    private Hashes() {}

    public static String sha256Hex(String text) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available in this Java", e);
        }
    }
}
