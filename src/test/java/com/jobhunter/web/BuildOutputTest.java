package com.jobhunter.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import com.jobhunter.JobHunterApplication;

/**
 * The jar may serve only the pages, scripts and stylesheets that are in the sources. Maven copies src/main/resources
 * into target/classes, but it never deletes what an earlier build put there: a build without "clean" still packs
 * files that were removed from the sources, and whoever is signed in can open them. That is how the old single-page
 * dashboard (/index.html with app.js, research.js, ...) came back after it had been removed. This test stops such a
 * build; the cure is "mvnw clean package".
 */
class BuildOutputTest {

    /** What browsers get: the static files, and the templates of the pages. */
    private static final List<String> SERVED_FOLDERS = List.of("static", "templates");
    private static final Path SOURCES = Path.of("src", "main", "resources");

    @Test
    void theBuildServesNoFileThatIsNotInTheSources() throws IOException, URISyntaxException {
        Path built = Path.of(JobHunterApplication.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        List<String> leftovers = new ArrayList<>();

        for (String folder : SERVED_FOLDERS) leftovers.addAll(filesMissingFromTheSources(built.resolve(folder), SOURCES.resolve(folder)));

        assertThat(leftovers)
                .as("files in %s that are not in %s (left by an earlier build): build with 'mvnw clean package'", built, SOURCES)
                .isEmpty();
    }

    /** The files in builtFolder (as "static/app.js") that sourceFolder does not have. */
    private static List<String> filesMissingFromTheSources(Path builtFolder, Path sourceFolder) throws IOException {
        List<String> missing = new ArrayList<>();
        if (!Files.isDirectory(builtFolder)) return missing;
        try (Stream<Path> files = Files.walk(builtFolder)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Path relative = builtFolder.relativize(file);
                if (!Files.exists(sourceFolder.resolve(relative))) missing.add(builtFolder.getFileName() + "/" + relative);
            }
        }
        return missing;
    }
}
