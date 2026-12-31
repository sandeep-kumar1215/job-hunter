package com.jobhunter.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Where the private folder is, and that only its owner can open it and the files the app puts in it. */
class PrivateFolderTest {

    @TempDir Path temp;

    @Test
    void theSystemPropertyChoosesTheFolderFirst() {
        Path home = PrivateFolder.home(temp.resolve("from property").toString(), temp.resolve("from variable").toString(), "C:/Users/x");

        assertThat(home).isEqualTo(temp.resolve("from property"));
    }

    @Test
    void thenTheEnvironmentVariable() {
        Path home = PrivateFolder.home(" ", temp.resolve("from variable").toString(), "C:/Users/x");

        assertThat(home).isEqualTo(temp.resolve("from variable"));
    }

    @Test
    void otherwiseItIsDotJobhunterInTheUserFolder() {
        Path home = PrivateFolder.home(null, null, temp.toString());

        assertThat(home).isEqualTo(temp.resolve(".jobhunter"));
    }

    @Test
    void theKeyAndTheSettingsLiveInThePrivateFolderAndTheOldPlacesInTheAppFolder() {
        assertThat(PrivateFolder.keyFile(temp)).isEqualTo(temp.resolve("secret.key"));
        assertThat(PrivateFolder.configFile(temp)).isEqualTo(temp.resolve("local.yml"));
        assertThat(PrivateFolder.oldKeyFile()).isEqualTo(Path.of("data", "secret.key").toAbsolutePath());
        assertThat(PrivateFolder.oldConfigFile()).isEqualTo(Path.of("config", "local.yml").toAbsolutePath());
    }

    @Test
    void testsUseAPrivateFolderOfTheirOwnNeverYourRealOne() {
        // pom.xml (maven-surefire-plugin) sets -Djobhunter.home for every test
        assertThat(PrivateFolder.home().toString()).endsWith("test-private-folder");
    }

    @Test
    void aNewPrivateFolderCanBeOpenedOnlyByItsOwner() throws IOException {
        Path folder = temp.resolve("private home");

        boolean restricted = PrivateFolder.create(folder);

        assertThat(restricted).isTrue();
        assertThat(folder).isDirectory();
        OwnerOnlyCheck.assertOwnerOnly(folder, "rwx------");
    }

    @Test
    void aFileInItCanBeReadOnlyByItsOwner() throws IOException {
        Path file = Files.writeString(temp.resolve("local.yml"), "jobhunter: {}");

        boolean restricted = PrivateFolder.restrictToOwner(file);

        assertThat(restricted).isTrue();
        OwnerOnlyCheck.assertOwnerOnly(file, "rw-------");
        assertThat(Files.readString(file)).isEqualTo("jobhunter: {}");   // the owner still reads it
    }
}
