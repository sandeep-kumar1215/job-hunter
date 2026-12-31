package com.jobhunter.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/**
 * The key SecretBox encrypts saved passwords with. A server can hand it over in the environment variable
 * JOBHUNTER_SECRET_KEY (base64); otherwise it is secret.key in your private folder (see PrivateFolder), made on the
 * very first start.
 * <p>
 * Older versions kept the key in data/secret.key inside the app folder, so every copy of the folder carried the key
 * along. {@link #moveOldKey} moves it once at start-up: copy, read back, compare, and only then delete the old file.
 * A new key is never made while an old one exists: a new key cannot unlock the passwords saved with the old one.
 */
public final class SecretKeyFile {

    public static final String KEY_VARIABLE = "JOBHUNTER_SECRET_KEY";
    /** AES-256 takes a 32-byte key. */
    static final int KEY_BYTES = 32;

    /** What {@link #moveOldKey} did, for the start-up log. */
    public enum Move { NOTHING_TO_MOVE, MOVED, OLD_COPY_DELETED }

    private static final SecureRandom RANDOM = new SecureRandom();

    private SecretKeyFile() {}

    /** The key: from the variable when it is set, else from the key file, which is made on the very first start. */
    public static byte[] readOrCreate(String variable, Path keyFile, Path oldKeyFile) throws IOException {
        if (variable != null && !variable.isBlank()) return decode(variable, KEY_VARIABLE);
        if (Files.exists(keyFile)) return read(keyFile);
        if (Files.exists(oldKeyFile)) throw new IllegalStateException(notMovedYet(oldKeyFile, keyFile));
        return create(keyFile);
    }

    /**
     * Moves the old key into the private folder, once. When both files exist they must hold the same key (a move
     * that stopped half-way): the old copy is then deleted. Two different keys stop the start.
     */
    public static Move moveOldKey(Path keyFile, Path oldKeyFile) throws IOException {
        if (!Files.exists(oldKeyFile)) return Move.NOTHING_TO_MOVE;
        // JOBHUNTER_HOME pointed at the old folder itself: there is nothing to move, and nothing may be deleted
        if (Files.exists(keyFile) && Files.isSameFile(keyFile, oldKeyFile)) return Move.NOTHING_TO_MOVE;
        byte[] old = read(oldKeyFile);
        if (Files.exists(keyFile)) {
            if (!Arrays.equals(read(keyFile), old)) throw new IllegalStateException(twoKeys(oldKeyFile, keyFile));
            Files.delete(oldKeyFile);
            return Move.OLD_COPY_DELETED;
        }
        write(keyFile, old);
        if (!Arrays.equals(read(keyFile), old)) {
            Files.delete(keyFile);
            throw new IOException("The copy " + keyFile + " does not match " + oldKeyFile + ", so nothing was deleted");
        }
        Files.delete(oldKeyFile);
        return Move.MOVED;
    }

    static byte[] read(Path file) throws IOException {
        return decode(Files.readString(file, StandardCharsets.US_ASCII), file.toString());
    }

    /** Base64 text to a key. Anything else is refused, and the message never shows the value itself. */
    static byte[] decode(String base64, String where) {
        byte[] key;
        try {
            key = Base64.getDecoder().decode(base64.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(where + " does not hold a valid key (base64 text expected)");
        }
        if (key.length != KEY_BYTES) throw new IllegalStateException(where + " does not hold a valid key (" + KEY_BYTES + " bytes expected)");
        return key;
    }

    private static byte[] create(Path keyFile) throws IOException {
        byte[] key = new byte[KEY_BYTES];
        RANDOM.nextBytes(key);
        write(keyFile, key);
        return key;
    }

    /** Into the private folder, which only you can open; never over an existing file. */
    private static void write(Path keyFile, byte[] key) throws IOException {
        PrivateFolder.create(keyFile.getParent());
        Files.writeString(keyFile, Base64.getEncoder().encodeToString(key), StandardCharsets.US_ASCII, StandardOpenOption.CREATE_NEW);
        PrivateFolder.restrictToOwner(keyFile);
    }

    private static String notMovedYet(Path oldKeyFile, Path keyFile) {
        return "The secret key is still in " + oldKeyFile + ". Start Job Hunter with start-job-hunter.bat once: it moves the "
                + "key to " + keyFile + ". (No new key is made while the old one exists: it could not unlock your saved passwords.)";
    }

    private static String twoKeys(Path oldKeyFile, Path keyFile) {
        return "Job Hunter did not start: there are two different secret keys, " + oldKeyFile + " and " + keyFile
                + ". Starting with the wrong one would lock your saved passwords away. Keep the key your passwords were saved "
                + "with and move the other one out of the way (README: \"Your passwords and keys\"), then start again.";
    }
}
