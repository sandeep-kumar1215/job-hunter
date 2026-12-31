package com.jobhunter.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The secret key: made once in the private folder, moved there once from data/secret.key in the app folder, never
 * made anew while an old one exists, and two different keys stop the start. Every test uses its own folders.
 */
class SecretKeyFileTest {

    @TempDir Path temp;
    private Path keyFile;
    private Path oldKeyFile;

    @BeforeEach
    void folders() throws IOException {
        keyFile = temp.resolve("private home").resolve("secret.key");
        oldKeyFile = Files.createDirectories(temp.resolve("app").resolve("data")).resolve("secret.key");
    }

    @Test
    void theVeryFirstStartMakesAKeyThatOnlyTheOwnerCanRead() throws IOException {
        byte[] key = SecretKeyFile.readOrCreate(null, keyFile, oldKeyFile);

        assertThat(key).hasSize(32);
        assertThat(keyFile).exists();
        OwnerOnlyCheck.assertOwnerOnly(keyFile, "rw-------");
        OwnerOnlyCheck.assertOwnerOnly(keyFile.getParent(), "rwx------");
    }

    @Test
    void everyLaterStartReadsTheSameKey() throws IOException {
        byte[] first = SecretKeyFile.readOrCreate(null, keyFile, oldKeyFile);

        byte[] again = SecretKeyFile.readOrCreate(null, keyFile, oldKeyFile);

        assertThat(again).isEqualTo(first);
    }

    @Test
    void anOldKeyIsMovedIntoThePrivateFolderAndThenDeleted() throws IOException {
        byte[] old = writeKey(oldKeyFile, 7);

        SecretKeyFile.Move move = SecretKeyFile.moveOldKey(keyFile, oldKeyFile);

        assertThat(move).isEqualTo(SecretKeyFile.Move.MOVED);
        assertThat(oldKeyFile).doesNotExist();
        assertThat(SecretKeyFile.readOrCreate(null, keyFile, oldKeyFile)).isEqualTo(old);
        OwnerOnlyCheck.assertOwnerOnly(keyFile, "rw-------");
    }

    @Test
    void whenTheSameKeyIsInBothPlacesTheOldCopyIsDeleted() throws IOException {
        writeKey(oldKeyFile, 7);
        Files.createDirectories(keyFile.getParent());
        byte[] same = writeKey(keyFile, 7);

        SecretKeyFile.Move move = SecretKeyFile.moveOldKey(keyFile, oldKeyFile);

        assertThat(move).isEqualTo(SecretKeyFile.Move.OLD_COPY_DELETED);
        assertThat(oldKeyFile).doesNotExist();
        assertThat(SecretKeyFile.read(keyFile)).isEqualTo(same);
    }

    @Test
    void twoDifferentKeysStopTheStartAndBothStay() throws IOException {
        writeKey(oldKeyFile, 7);
        Files.createDirectories(keyFile.getParent());
        writeKey(keyFile, 9);
        String oldText = Files.readString(oldKeyFile);

        assertThatThrownBy(() -> SecretKeyFile.moveOldKey(keyFile, oldKeyFile))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("two different secret keys")
                .hasMessageContaining(oldKeyFile.toString())
                .hasMessageContaining(keyFile.toString())
                .hasMessageNotContaining(oldText);
        assertThat(oldKeyFile).exists();
        assertThat(keyFile).exists();
    }

    @Test
    void noNewKeyIsMadeWhileTheOldKeyExists() throws IOException {
        writeKey(oldKeyFile, 7);

        assertThatThrownBy(() -> SecretKeyFile.readOrCreate(null, keyFile, oldKeyFile))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("start-job-hunter.bat");
        assertThat(keyFile).doesNotExist();
        assertThat(oldKeyFile).exists();
    }

    @Test
    void withoutAnOldKeyThereIsNothingToMove() throws IOException {
        assertThat(SecretKeyFile.moveOldKey(keyFile, oldKeyFile)).isEqualTo(SecretKeyFile.Move.NOTHING_TO_MOVE);
        assertThat(keyFile).doesNotExist();
    }

    @Test
    void aPrivateFolderThatIsTheOldFolderItselfKeepsItsKey() throws IOException {
        byte[] old = writeKey(oldKeyFile, 7);

        SecretKeyFile.Move move = SecretKeyFile.moveOldKey(oldKeyFile, oldKeyFile);

        assertThat(move).isEqualTo(SecretKeyFile.Move.NOTHING_TO_MOVE);
        assertThat(SecretKeyFile.read(oldKeyFile)).isEqualTo(old);
    }

    @Test
    void aBrokenOldKeyIsNeitherMovedNorDeleted() throws IOException {
        Files.writeString(oldKeyFile, "not a key");

        assertThatThrownBy(() -> SecretKeyFile.moveOldKey(keyFile, oldKeyFile))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("does not hold a valid key");
        assertThat(oldKeyFile).exists();
        assertThat(keyFile).doesNotExist();
    }

    @Test
    void theEnvironmentVariableWinsAndIsCheckedWithoutShowingIt() throws IOException {
        byte[] fromVariable = new byte[32];
        fromVariable[0] = 42;

        byte[] key = SecretKeyFile.readOrCreate(Base64.getEncoder().encodeToString(fromVariable), keyFile, oldKeyFile);

        assertThat(key).isEqualTo(fromVariable);
        assertThat(keyFile).doesNotExist();
        String tooShort = Base64.getEncoder().encodeToString(new byte[16]);
        assertThatThrownBy(() -> SecretKeyFile.readOrCreate(tooShort, keyFile, oldKeyFile))
                .hasMessageContaining("JOBHUNTER_SECRET_KEY does not hold a valid key (32 bytes expected)")
                .hasMessageNotContaining(tooShort);
        assertThatThrownBy(() -> SecretKeyFile.readOrCreate("not base64 at all!", keyFile, oldKeyFile))
                .hasMessageContaining("base64 text expected")
                .hasMessageNotContaining("not base64 at all!");
    }

    /** A 32-byte key filled with one number, written as the app writes it (base64). */
    private static byte[] writeKey(Path file, int fill) throws IOException {
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) fill);
        Files.writeString(file, Base64.getEncoder().encodeToString(key));
        return key;
    }
}
