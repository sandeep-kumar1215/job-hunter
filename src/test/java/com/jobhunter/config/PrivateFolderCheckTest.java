package com.jobhunter.config;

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

import com.jobhunter.util.OwnerOnlyCheck;

/**
 * The start-up work for your secrets, on made-up folders: the old key moves into the private folder, two different
 * keys stop the start, and config/local.yml in the app folder is warned about by its setting names, never its values.
 */
class PrivateFolderCheckTest {

    @TempDir Path temp;
    private Path home;
    private Path oldKeyFile;
    private Path oldConfigFile;

    @BeforeEach
    void folders() throws IOException {
        home = temp.resolve("private home");
        Path app = temp.resolve("job hunter");
        oldKeyFile = Files.createDirectories(app.resolve("data")).resolve("secret.key");
        oldConfigFile = Files.createDirectories(app.resolve("config")).resolve("local.yml");
    }

    @Test
    void atStartUpTheOldKeyMovesIntoThePrivateFolderThatOnlyYouCanOpen() throws IOException {
        String oldKey = writeKey(oldKeyFile, 3);

        PrivateFolderCheck.check(home, oldKeyFile, oldConfigFile, false);

        assertThat(oldKeyFile).doesNotExist();
        assertThat(Files.readString(home.resolve("secret.key"))).isEqualTo(oldKey);
        OwnerOnlyCheck.assertOwnerOnly(home, "rwx------");
        OwnerOnlyCheck.assertOwnerOnly(home.resolve("secret.key"), "rw-------");
    }

    @Test
    void twoDifferentKeysStopTheStart() throws IOException {
        writeKey(oldKeyFile, 3);
        Files.createDirectories(home);
        writeKey(home.resolve("secret.key"), 4);

        assertThatThrownBy(() -> PrivateFolderCheck.check(home, oldKeyFile, oldConfigFile, false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Job Hunter did not start");
        assertThat(oldKeyFile).exists();
    }

    @Test
    void withTheKeyInTheEnvironmentVariableTheOldFileIsLeftAlone() throws IOException {
        writeKey(oldKeyFile, 3);

        PrivateFolderCheck.check(home, oldKeyFile, oldConfigFile, true);

        assertThat(oldKeyFile).exists();
        assertThat(home.resolve("secret.key")).doesNotExist();
    }

    @Test
    void yourLocalYmlInThePrivateFolderIsLimitedToYourAccount() throws IOException {
        Files.createDirectories(home);
        Files.writeString(home.resolve("local.yml"), "jobhunter: {}\n");

        PrivateFolderCheck.check(home, oldKeyFile, oldConfigFile, false);

        OwnerOnlyCheck.assertOwnerOnly(home.resolve("local.yml"), "rw-------");
    }

    @Test
    void theOldLocalYmlIsWarnedAboutByItsSettingNamesNeverByTheirValues() throws IOException {
        Files.writeString(oldConfigFile, """
                spring:
                  datasource:
                    url: jdbc:postgresql://localhost:5432/jobhunter
                    password: "Value-That-Must-Not-Show"
                  # password: "commented out"
                jobhunter:
                  keys:
                    adzuna-app-key: ""
                    jooble-key: abc-def   # the free key
                """);

        String warning = PrivateFolderCheck.oldConfigWarning(oldConfigFile, home.resolve("local.yml"));

        assertThat(warning).contains(oldConfigFile.toString(), home.resolve("local.yml").toString(), "password", "jooble-key")
                .doesNotContain("Value-That-Must-Not-Show", "abc-def", "adzuna-app-key", "commented out");
    }

    @Test
    void anOldLocalYmlWithoutPasswordsOrKeysIsNotWarnedAbout() throws IOException {
        Files.writeString(oldConfigFile, "server:\n  port: 8081\njobhunter:\n  keys:\n    jooble-key: \"\"\n    adzuna-app-key: ${ADZUNA_KEY}\n");

        assertThat(PrivateFolderCheck.oldConfigWarning(oldConfigFile, home.resolve("local.yml"))).isNull();
        assertThat(PrivateFolderCheck.oldConfigWarning(home.resolve("missing.yml"), home.resolve("local.yml"))).isNull();
    }

    @Test
    void secretSettingsAreFoundInYamlAndPropertiesLines() {
        assertThat(PrivateFolderCheck.secretSettingName("    client-secret: \"x\"")).isEqualTo("client-secret");
        assertThat(PrivateFolderCheck.secretSettingName("spring.datasource.password=x")).isEqualTo("spring.datasource.password");
        assertThat(PrivateFolderCheck.secretSettingName("    url: jdbc:postgresql://db/jobhunter?user=a&password=x")).isEqualTo("url");
        assertThat(PrivateFolderCheck.secretSettingName("    token: |")).isEqualTo("token");
        assertThat(PrivateFolderCheck.secretSettingName("  keys:")).isNull();
        assertThat(PrivateFolderCheck.secretSettingName("    username: jobhunter")).isNull();
        assertThat(PrivateFolderCheck.secretSettingName("    password: ''")).isNull();
        assertThat(PrivateFolderCheck.secretSettingName("    password: # set later")).isNull();
    }

    /** A 32-byte key, written as the app writes it (base64); returns that text. */
    private static String writeKey(Path file, int fill) throws IOException {
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) fill);
        String text = Base64.getEncoder().encodeToString(key);
        Files.writeString(file, text);
        return text;
    }
}
