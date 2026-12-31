package com.jobhunter.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encrypts saved passwords and tokens (mail app passwords, the Telegram bot token, 2-step secrets) with AES-256-GCM.
 * The key is secret.key in your private folder outside the app folder (or JOBHUNTER_SECRET_KEY, see SecretKeyFile),
 * so neither the database nor a copy of the app folder reveals the passwords.
 */
public final class SecretBox {

    /** Marks an encrypted value; a value without it was saved before encryption existed and is returned as it is. */
    private static final String PREFIX = "v1:";
    private static final String CIPHER = "AES/GCM/NoPadding";
    /** GCM: a new random 12-byte IV for every value, and a 128-bit tag that detects any change to it. */
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static volatile byte[] key;

    private SecretBox() {}

    private static synchronized byte[] key() {
        if (key != null) return key;
        Path keyFile = PrivateFolder.keyFile();
        try {
            key = SecretKeyFile.readOrCreate(System.getenv(SecretKeyFile.KEY_VARIABLE), keyFile, PrivateFolder.oldKeyFile());
            return key;
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read or create the secret key " + keyFile, e);
        }
    }

    public static String encrypt(String plain) {
        if (plain == null || plain.isEmpty()) return null;
        try {
            byte[] iv = new byte[IV_BYTES];
            RANDOM.nextBytes(iv);
            Cipher c = Cipher.getInstance(CIPHER);
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key(), "AES"), new GCMParameterSpec(TAG_BITS, iv));
            byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(ct, 0, out, iv.length, ct.length);
            return PREFIX + Base64.getEncoder().encodeToString(out);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Encryption failed", e);
        }
    }

    public static String decrypt(String sealed) {
        if (sealed == null || sealed.isEmpty()) return null;
        if (!sealed.startsWith(PREFIX)) return sealed; // not encrypted (older value)
        try {
            byte[] all = Base64.getDecoder().decode(sealed.substring(PREFIX.length()));
            Cipher c = Cipher.getInstance(CIPHER);
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key(), "AES"), new GCMParameterSpec(TAG_BITS, all, 0, IV_BYTES));
            return new String(c.doFinal(all, IV_BYTES, all.length - IV_BYTES), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("Cannot decrypt a saved secret: it was saved with another key than "
                    + PrivateFolder.keyFile() + " (or JOBHUNTER_SECRET_KEY). Was the key replaced?", e);
        }
    }
}
