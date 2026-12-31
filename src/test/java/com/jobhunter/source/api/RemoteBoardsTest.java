package com.jobhunter.source.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.jobhunter.TestProps;
import com.jobhunter.config.AppProperties;
import com.jobhunter.service.IngestService;
import com.jobhunter.service.MatchService;
import com.jobhunter.service.ProfileService;
import com.jobhunter.source.RawJob;
import com.jobhunter.source.api.RemoteBoardSources.Arbeitnow;
import com.jobhunter.source.api.RemoteBoardSources.FourDayWeek;
import com.jobhunter.source.api.RemoteBoardSources.Himalayas;
import com.jobhunter.source.api.RemoteBoardSources.Jobicy;
import com.jobhunter.source.api.RemoteBoardSources.RemoteJobsOrg;
import com.jobhunter.source.api.RemoteBoardSources.Remotive;
import com.jobhunter.util.Json;

import tools.jackson.databind.JsonNode;

/**
 * The remote boards with a fake internet (saved answers, every address noted): what each one asks for since jobs
 * abroad are kept (the newest jobs anywhere, next to the ones open to India), how politely, and where their jobs land
 * (MatchService: abroad or not). No test calls a job site.
 */
class RemoteBoardsTest {

    private final MatchService matcher = new MatchService(TestProps.load());

    /** The saved answer of the first address start that fits (else an empty answer), and every address asked. */
    private static final class FakeHttp implements BoardHttp {
        private final Map<String, String> answers = new LinkedHashMap<>();
        final List<String> asked = new ArrayList<>();

        FakeHttp answer(String addressStart, String json) {
            answers.put(addressStart, json);
            return this;
        }

        @Override
        public JsonNode getJson(String url) {
            asked.add(url);
            for (Map.Entry<String, String> a : answers.entrySet()) {
                if (url.startsWith(a.getKey())) return Json.parse(a.getValue());
            }
            return Json.parse("{}");
        }
    }

    /** A clock the test moves on. */
    private static final class TestClock extends Clock {
        private Instant now = Instant.parse("2026-12-24T09:00:00Z");

        void passes(Duration d) {
            now = now.plus(d);
        }

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private static String fixture(String name) {
        try (InputStream in = RemoteBoardsTest.class.getResourceAsStream("/boards/" + name)) {
            if (in == null) throw new IllegalArgumentException("missing fixture " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Boolean abroad(RawJob job) {
        return matcher.evaluate(job).overseas();
    }

    private static AppProperties noPause() {
        AppProperties props = TestProps.load();
        props.setPoliteDelayMs(0);
        return props;
    }

    private static String himalayasJob(String id, String countries) {
        return "{\"title\":\"Java Developer\",\"companyName\":\"Acme " + id + "\",\"guid\":\"https://himalayas.app/companies/acme/jobs/"
                + id + "\",\"locationRestrictions\":" + countries + ",\"pubDate\":1766400000}";
    }

    @Test
    void himalayasAsksForJobsOpenToIndiaAndForTheNewestAnywhereForTheFirstWords() throws Exception {
        // Arrange
        FakeHttp http = new FakeHttp()
                .answer(Himalayas.SEARCH + "&country=IN", "{\"jobs\":[" + himalayasJob("1", "[\"India\",\"Nepal\"]") + "]}")
                .answer(Himalayas.SEARCH + "&q=", "{\"jobs\":[" + himalayasJob("2", "[\"United States\",\"Canada\"]") + ","
                        + himalayasJob("3", "[]") + "]}");
        Himalayas board = new Himalayas(null, http, 0);
        List<String> words = List.of("java developer", "spring boot", "salesforce developer", "software engineer",
                "data analyst", "qa engineer", "devops engineer");

        // Act
        List<RawJob> jobs = board.search(words);

        // Assert: per word one India page (a short page is the last); the worldwide page for the first 5 words only
        assertThat(http.asked).hasSize(words.size() + RemoteBoardSources.WORLDWIDE_WORDS);
        assertThat(http.asked.get(0)).contains("&country=IN").contains("q=java+developer").endsWith("&page=1");
        assertThat(http.asked.get(1)).doesNotContain("country=").contains("q=java+developer");
        assertThat(http.asked.subList(10, 12)).allMatch(url -> url.contains("&country=IN"));
        // where the jobs land: open to India; the US and Canada only (abroad); worldwide
        assertThat(jobs.subList(0, 3)).extracting(RawJob::location)
                .containsExactly("Remote (India + 1 more countries)", "Remote (United States, Canada)", "Remote (worldwide)");
        assertThat(jobs.subList(0, 3)).extracting(this::abroad).containsExactly(false, true, false);
        assertThat(jobs).allMatch(RawJob::remote);
    }

    @Test
    void jobicyAsksForEngineeringJobsOpenToApacAndAnywhere() throws Exception {
        // Arrange
        ProfileService profile = mock(ProfileService.class);
        when(profile.tags()).thenReturn(List.of("java"));
        FakeHttp http = new FakeHttp()
                .answer(Jobicy.ENGINEERING_ANYWHERE, "{\"jobs\":[{\"jobTitle\":\"Java Developer\",\"companyName\":\"Acme\","
                        + "\"url\":\"https://jobicy.com/jobs/1-java-developer\",\"jobGeo\":\"USA\",\"pubDate\":\"2026-12-22 10:00:00\"}]}");
        Jobicy board = new Jobicy(noPause(), profile, http);

        // Act
        List<RawJob> jobs = board.fetch();

        // Assert: the skill tag, then APAC, then anywhere; three requests in all
        assertThat(http.asked).containsExactly("https://jobicy.com/api/v2/remote-jobs?count=50&tag=java",
                Jobicy.ENGINEERING_APAC, Jobicy.ENGINEERING_ANYWHERE);
        assertThat(jobs).singleElement().satisfies(job -> {
            assertThat(job.location()).isEqualTo("USA");
            assertThat(abroad(job)).isTrue();
        });
    }

    @Test
    void fourDayWeekAsksForJobsInIndiaAndRemoteJobsAnywhere() throws Exception {
        // Arrange
        FakeHttp http = new FakeHttp().answer(FourDayWeek.JOBS + "&work_arrangement=remote",
                "{\"data\":[{\"title\":\"Java Developer\",\"url\":\"https://4dayweek.io/remote-job/java-developer-1\","
                        + "\"company\":{\"name\":\"Acme\"},\"work_arrangement\":\"remote\",\"locations\":[{\"country\":\"United Kingdom\"}],"
                        + "\"posted_at\":\"2026-12-22T10:00:00Z\"}]}");
        FourDayWeek board = new FourDayWeek(null, http, 0);

        // Act
        List<RawJob> jobs = board.search(List.of("java developer"));

        // Assert
        assertThat(http.asked).containsExactly(FourDayWeek.JOBS + "&country=India&q=java+developer",
                FourDayWeek.JOBS + "&work_arrangement=remote&q=java+developer");
        assertThat(jobs).singleElement().satisfies(job -> {
            assertThat(job.location()).isEqualTo("Remote (United Kingdom)");
            assertThat(job.remote()).isTrue();
            assertThat(abroad(job)).isTrue();
        });
    }

    @Test
    void remotiveIsReadAtMostEverySixHoursAndSearchedWithoutAskingAgain() throws Exception {
        // Arrange: two software jobs, one for the US only and one for anybody
        FakeHttp http = new FakeHttp().answer(Remotive.SOFTWARE_JOBS, "{\"jobs\":["
                + "{\"title\":\"Senior Java Developer\",\"company_name\":\"Acme\",\"url\":\"https://remotive.com/remote-jobs/software-dev/1\","
                + "\"candidate_required_location\":\"USA Only\",\"description\":\"Spring Boot\",\"publication_date\":\"2026-12-22T10:00:00\"},"
                + "{\"title\":\"Data Engineer\",\"company_name\":\"Beta\",\"url\":\"https://remotive.com/remote-jobs/software-dev/2\","
                + "\"candidate_required_location\":\"Worldwide\",\"description\":\"Python\"}]}");
        TestClock clock = new TestClock();
        Remotive board = new Remotive(http, clock);

        // Act
        List<RawJob> first = board.fetch();
        clock.passes(Duration.ofHours(5));
        List<RawJob> again = board.fetch();
        List<RawJob> found = board.search(List.of("java developer", "golang"));
        clock.passes(Duration.ofHours(1));
        board.fetch();

        // Assert: two requests in six hours (Remotive asks for at most 4 reads a day)
        assertThat(http.asked).containsExactly(Remotive.SOFTWARE_JOBS, Remotive.SOFTWARE_JOBS);
        assertThat(again).isEqualTo(first);
        assertThat(found).singleElement().satisfies(job -> {
            assertThat(job.title()).isEqualTo("Senior Java Developer");
            assertThat(job.searchTerm()).isEqualTo("java developer");
        });
        assertThat(first).extracting(this::abroad).containsExactly(true, false);
    }

    @Test
    void arbeitnowReadsTheJobsWithVisaSponsorshipFirstAndSaysSo() throws Exception {
        // Arrange
        FakeHttp http = new FakeHttp()
                .answer(Arbeitnow.WITH_VISA, "{\"data\":[{\"title\":\"Java Developer\",\"company_name\":\"Acme GmbH\","
                        + "\"url\":\"https://www.arbeitnow.com/jobs/companies/acme/java-developer-1\",\"location\":\"Berlin\","
                        + "\"remote\":false,\"description\":\"Java\",\"created_at\":1766400000}]}")
                .answer(Arbeitnow.JOBS, "{\"data\":[{\"title\":\"Kotlin Developer\",\"company_name\":\"Beta GmbH\","
                        + "\"url\":\"https://www.arbeitnow.com/jobs/companies/beta/kotlin-developer-2\",\"location\":\"Munich\","
                        + "\"remote\":true,\"description\":\"Kotlin\",\"created_at\":1766400000}]}");
        Arbeitnow board = new Arbeitnow(noPause(), http);

        // Act
        List<RawJob> jobs = board.fetch();

        // Assert
        assertThat(http.asked).containsExactly(Arbeitnow.WITH_VISA, Arbeitnow.JOBS);
        assertThat(jobs).extracting(RawJob::location).containsExactly("Berlin", "Remote (Munich)");
        assertThat(jobs.get(0).description()).endsWith(Arbeitnow.VISA_NOTE);
        assertThat(jobs.get(1).description()).doesNotContain("Visa");
        assertThat(jobs).extracting(this::abroad).containsExactly(true, true);
    }

    @Test
    void remoteJobsOrgJobsAreReadFromItsAnswerWithTheCountriesTheyAreOpenTo() throws Exception {
        // Arrange: a saved answer of its search API
        FakeHttp http = new FakeHttp().answer(RemoteJobsOrg.SEARCH, fixture("remotejobs-search.json"));
        RemoteJobsOrg board = new RemoteJobsOrg(null, http, 0);

        // Act
        List<RawJob> jobs = board.search(List.of("java developer"));

        // Assert
        assertThat(http.asked).containsExactly(RemoteJobsOrg.SEARCH + "java+developer");
        assertThat(jobs).extracting(RawJob::location)
                .containsExactly("Remote (US, CA)", "Remote (India + 1 more countries)", "Remote (Worldwide)", "Berlin, Germany");
        assertThat(jobs).extracting(RawJob::remote).containsExactly(true, true, true, false);
        assertThat(jobs).extracting(this::abroad).containsExactly(true, false, false, true);
        RawJob first = jobs.get(0);
        assertThat(first.source()).isEqualTo("remotejobs");
        assertThat(first.title()).isEqualTo("Senior Java Developer");
        assertThat(first.company()).isEqualTo("Northwind Labs");
        assertThat(first.url()).isEqualTo("https://remotejobs.org/jobs/rj-101-senior-java-developer");   // its own page: the link back
        assertThat(first.salaryText()).isEqualTo("$120k - $150k");
        assertThat(first.postedAt()).isEqualTo(Instant.parse("2026-12-22T10:15:00Z"));
        assertThat(first.searchTerm()).isEqualTo("java developer");
        assertThat(jobs.get(1).salaryText()).isNull();
        // a board's copy of a company's job: trusted like the other job boards
        assertThat(IngestService.API_BOARDS).contains("remotejobs");
    }

    @Test
    void remoteJobsOrgStaysFarBelowItsHourlyLimit() throws Exception {
        // Arrange: more words than one refresh may send
        FakeHttp http = new FakeHttp();
        RemoteJobsOrg board = new RemoteJobsOrg(null, http, 0);
        List<String> words = new ArrayList<>();
        for (int i = 0; i < RemoteJobsOrg.MAX_WORDS + 5; i++) words.add("word " + i);

        // Act
        board.search(words);

        // Assert
        assertThat(http.asked).hasSize(RemoteJobsOrg.MAX_WORDS);
    }
}
