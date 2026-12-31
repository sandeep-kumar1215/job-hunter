package com.jobhunter.source.ats;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.function.Predicate;

import com.jobhunter.TestProps;
import com.jobhunter.service.MatchService;

/** Trimmed real answers of the job systems, saved under src/test/resources/ats/ (no network in the tests). */
final class AtsFixtures {

    private AtsFixtures() {}

    static String read(String name) {
        try (InputStream in = AtsFixtures.class.getResourceAsStream("/ats/" + name)) {
            if (in == null) throw new IllegalArgumentException("missing fixture " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A read context with the real title / place rules from application.yml and no pauses. */
    static FeedContext context(Predicate<String> known, int maxDetails) {
        return new FeedContext("Acme", known, new MatchService(TestProps.load()), 0, maxDetails);
    }
}
