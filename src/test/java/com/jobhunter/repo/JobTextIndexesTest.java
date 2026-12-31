package com.jobhunter.repo;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;

import com.jobhunter.model.Job;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.UserRole;
import com.jobhunter.userdata.JobFilter;
import com.jobhunter.userdata.JobMatch;
import com.jobhunter.userdata.JobMatchRepository;
import com.jobhunter.userdata.JobRow;
import com.jobhunter.userdata.SqlRecorder;

/**
 * The descriptions' trigram index (JobTextIndexes) is PostgreSQL's: on H2 nothing is made and the search reads the
 * descriptions in its one condition per word. Once the index is ready, each word's description tests go into a
 * subquery the index can answer, and the search still finds exactly the same jobs.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:db-tests;DB_CLOSE_DELAY=-1",
        "spring.config.import=",               // never read the real config/local.yml in tests
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "logging.file.name=",
        "jobhunter.research.downloads-file=",
        "spring.jpa.properties.hibernate.session_factory.statement_inspector=com.jobhunter.userdata.SqlRecorder"
})
class JobTextIndexesTest {

    /** A translate() over a description in the SQL: no index could answer it. */
    private static final String TRANSLATED_DESCRIPTION = "translate\\(lower\\([a-z0-9_]+\\.description";

    @Autowired JobTextIndexes indexes;
    @Autowired JobRepository jobs;
    @Autowired JobMatchRepository matches;
    @Autowired AppUserRepository users;

    @AfterEach
    void noIndexAgain() {
        JobTextIndexes.markReady(false);
    }

    private AppUser reader() {
        AppUser u = new AppUser();
        u.setUsername("trgm" + System.nanoTime());
        u.setDisplayName("Index reader");
        u.setRole(UserRole.VISITOR);
        u.setCreatedAt(Instant.now());
        return users.save(u);
    }

    private Job job(String title, String description) {
        Job j = new Job();
        long n = System.nanoTime();
        j.setDedupeKey("trgm-test|" + n);
        j.setSource("greenhouse");
        j.setCompany("Indexco");
        j.setTitle(title);
        j.setLocation("Pune, India");
        j.setDescription(description);
        j.setUrl("https://boards.example.com/indexco/jobs/" + n);
        j.setFirstSeen(Instant.now());
        j.setLastSeen(Instant.now());
        return jobs.save(j);
    }

    /** The ids the user's search finds (every place, any list), and the row query that found them. */
    private record Found(List<Long> ids, String rowQuery) {}

    private Found search(AppUser user, String q) {
        JobFilter filter = JobFilter.of("ALL", 0, false, null, null, null, q, null, "score", "all");
        SqlRecorder.start();
        List<Long> ids = new ArrayList<>();
        for (JobRow row : jobs.pageForUser(user.getId(), filter, PageRequest.of(0, 50)).getContent()) {
            ids.add(row.job().getId());
        }
        String rowQuery = SqlRecorder.stop().stream().filter(sql -> sql.contains(" order by ")).findFirst().orElseThrow();
        return new Found(ids, rowQuery);
    }

    @Test
    void onH2NoIndexIsMadeAndTheSearchReadsTheDescriptionsDirectly() {
        // Act: as after the start (the background thread does the same)
        indexes.makeWhenPostgres();

        // Assert
        assertThat(JobTextIndexes.ready()).isFalse();
        assertThat(JobTextIndexes.CREATE_INDEX).contains("on job using gin (lower(description) gin_trgm_ops)");
        assertThat(search(reader(), "anything at all").rowQuery()).doesNotContain(" in (select");
    }

    @Test
    void withTheIndexEachWordLooksInTheDescriptionsThroughASubqueryAndFindsTheSameJobs() {
        // Arrange: the word in a title, in a description, in the user's matched skills, and in no text at all
        AppUser asha = reader();
        String word = "trgm" + System.nanoTime();
        Job inTitle = job(word + " Kafka Engineer", "Streaming.");
        Job inDescription = job(word + " Backend Engineer", "Event streaming with Kafka and Java.");
        Job inSkills = job(word + " Platform Engineer", "Terraform.");
        Job nowhere = job(word + " Frontend Engineer", "React.");
        JobMatch match = new JobMatch(asha.getId(), inSkills.getId());
        match.setScore(50);
        match.setRelevant(true);
        match.setMatchedSkills("java, kafka");
        matches.save(match);

        // Act: the same search without and with the index
        Found direct = search(asha, word + " kafka engineer");
        JobTextIndexes.markReady(true);
        Found throughIndex = search(asha, word + " kafka engineer");

        // Assert
        assertThat(direct.ids()).containsExactlyInAnyOrder(inTitle.getId(), inDescription.getId(), inSkills.getId())
                .doesNotContain(nowhere.getId());
        assertThat(throughIndex.ids()).containsExactlyElementsOf(direct.ids());
        assertThat(direct.rowQuery()).doesNotContain(" in (select");
        assertThat(throughIndex.rowQuery()).contains(" in (select");
        assertThat(jobs.countOpenForSearch(word + " kafka")).isEqualTo(2);     // nobody's skills: title + description
    }

    @Test
    void aWholeWordOfTheDescriptionIsTestedWithPatternsTheIndexCanAnswerNeverWithTranslate() {
        // Arrange: intern as a word of the description, and only inside internal / international
        AppUser asha = reader();
        String word = "trgm" + System.nanoTime();
        Job intern = job(word + " Software Engineer", "Summer intern, Pune.");
        Job onALine = job(word + " Graduate", "Role:\nIntern");
        Job internal = job(word + " Tools Engineer", "Our internal and international teams.");

        // Act
        Found direct = search(asha, word + " intern");
        JobTextIndexes.markReady(true);
        Found throughIndex = search(asha, word + " intern");

        // Assert: the same jobs both ways; the description is read by LIKE only (the trigram index's operator)
        assertThat(direct.ids()).containsExactlyInAnyOrder(intern.getId(), onALine.getId()).doesNotContain(internal.getId());
        assertThat(throughIndex.ids()).containsExactlyInAnyOrderElementsOf(direct.ids());
        assertThat(throughIndex.rowQuery()).contains(" in (select")
                .doesNotContainPattern(TRANSLATED_DESCRIPTION);
        assertThat(direct.rowQuery()).doesNotContainPattern(TRANSLATED_DESCRIPTION);
    }
}
