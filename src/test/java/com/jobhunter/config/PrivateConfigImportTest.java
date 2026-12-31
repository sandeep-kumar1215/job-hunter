package com.jobhunter.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;

/**
 * Spring reads local.yml from your private folder (spring.config.import in application.yml), resolves the folder from
 * -Djobhunter.home, JOBHUNTER_HOME or the user folder, and lets it win over config/local.yml in the app folder. Each
 * test reads the settings the way the app does at start-up (ConfigDataEnvironmentPostProcessor), with made-up system
 * properties and environment variables and folders with a space in their names; no application is started.
 */
class PrivateConfigImportTest {

    private static final String PRIVATE_IMPORT = "optional:file:${jobhunter.home:${user.home}/.jobhunter}/local.yml";

    @TempDir Path temp;

    @Test
    void applicationYmlReadsTheOldFileFirstAndThePrivateFileLastSoThePrivateOneWins() throws IOException {
        List<PropertySource<?>> yml = new YamlPropertySourceLoader().load("app", new ClassPathResource("application.yml"));

        assertThat(yml.get(0).getProperty("spring.config.import[0]")).isEqualTo("optional:file:./config/local.yml");
        assertThat(yml.get(0).getProperty("spring.config.import[1]")).isEqualTo(PRIVATE_IMPORT);
    }

    @Test
    void localYmlInTheFolderOfJobhunterHomeIsReadAndOverridesApplicationYml() throws IOException {
        Path home = privateLocalYml(temp.resolve("private home"), "jobhunter:\n  polite-delay-ms: 1234\n");

        ConfigurableEnvironment env = readSettings(Map.of("jobhunter.home", home.toString()), Map.of(), Map.of());

        assertThat(env.getProperty("jobhunter.polite-delay-ms")).isEqualTo("1234");   // application.yml says 800
    }

    @Test
    void theEnvironmentVariableJobhunterHomeWorksToo() throws IOException {
        Path home = privateLocalYml(temp.resolve("from variable"), "jobhunter:\n  polite-delay-ms: 4321\n");

        ConfigurableEnvironment env = readSettings(Map.of(), Map.of("JOBHUNTER_HOME", home.toString()), Map.of());

        assertThat(env.getProperty("jobhunter.polite-delay-ms")).isEqualTo("4321");
    }

    @Test
    void withoutEitherItIsDotJobhunterInTheUserFolder() throws IOException {
        Path userHome = temp.resolve("Some User");
        privateLocalYml(userHome.resolve(".jobhunter"), "jobhunter:\n  polite-delay-ms: 999\n");

        ConfigurableEnvironment env = readSettings(Map.of("user.home", userHome.toString()), Map.of(), Map.of());

        assertThat(env.getProperty("jobhunter.polite-delay-ms")).isEqualTo("999");
    }

    @Test
    void thePrivateLocalYmlWinsOverTheOldOneWhichIsStillRead() throws IOException {
        Path oldFolder = privateLocalYml(temp.resolve("app config"), "jobhunter:\n  test-value: old\n  only-old: kept\n");
        Path home = privateLocalYml(temp.resolve("private home"), "jobhunter:\n  test-value: private\n");

        ConfigurableEnvironment env = readSettings(Map.of("jobhunter.home", home.toString()), Map.of(),
                Map.of("spring.config.name", "private-import-order", "jobhunter.test.old-folder", oldFolder.toString()));

        assertThat(env.getProperty("jobhunter.test-value")).isEqualTo("private");
        assertThat(env.getProperty("jobhunter.only-old")).isEqualTo("kept");
    }

    @Test
    void anEmptiedSpringConfigImportDoesNotStopTheImportsOfApplicationYml() throws IOException {
        // What "spring.config.import=" in a test's properties does: application.yml's own imports still run. So tests
        // stay away from your real local.yml through their own private folder (pom.xml sets -Djobhunter.home).
        Path home = privateLocalYml(temp.resolve("private home"), "jobhunter:\n  polite-delay-ms: 1234\n");

        ConfigurableEnvironment env = readSettings(Map.of("jobhunter.home", home.toString()), Map.of(),
                Map.of("spring.config.import", ""));

        assertThat(env.getProperty("jobhunter.polite-delay-ms")).isEqualTo("1234");
    }

    private static Path privateLocalYml(Path folder, String content) throws IOException {
        Files.createDirectories(folder);
        Files.writeString(folder.resolve("local.yml"), content);
        return folder;
    }

    /**
     * The settings as the app reads them at start-up, with these system properties and environment variables instead
     * of the real ones, and these test properties on top (like @SpringBootTest(properties = ...)).
     */
    private static ConfigurableEnvironment readSettings(Map<String, Object> systemProperties, Map<String, Object> variables,
                                                        Map<String, Object> testProperties) {
        StandardEnvironment env = new StandardEnvironment();
        MutablePropertySources sources = env.getPropertySources();
        sources.replace(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME,
                new MapPropertySource(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME, new HashMap<>(systemProperties)));
        sources.replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, new HashMap<>(variables)));
        sources.addFirst(new MapPropertySource("test properties", new HashMap<>(testProperties)));
        ConfigDataEnvironmentPostProcessor.applyTo(env);
        return env;
    }
}
