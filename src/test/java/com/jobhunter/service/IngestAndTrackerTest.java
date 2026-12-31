package com.jobhunter.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.jobhunter.model.ApplicationEvent.Kind;
import com.jobhunter.model.JobStatus;
import com.jobhunter.source.ats.AtsFeeds;
import com.jobhunter.source.ats.CompanyFeedSource;
import com.jobhunter.userdata.UserJob;

class IngestAndTrackerTest {

    @Test
    void trackingParametersAreRemovedButNeededOnesKept() {
        assertThat(IngestService.cleanUrl("https://www.linkedin.com/jobs/view/1/?trk=x&refId=y"))
                .isEqualTo("https://www.linkedin.com/jobs/view/1/");
        assertThat(IngestService.cleanUrl("https://careers.example.com/job?id=5&utm_source=tg&fbclid=z"))
                .isEqualTo("https://careers.example.com/job?id=5");
        // ADP needs cid; fragments carry the job on single-page careers sites
        assertThat(IngestService.cleanUrl("https://workforcenow.adp.com/recruitment.html?cid=abc&jobId=9"))
                .isEqualTo("https://workforcenow.adp.com/recruitment.html?cid=abc&jobId=9");
        assertThat(IngestService.cleanUrl("https://careers.example.in/?utm_source=x#/jobs/45"))
                .isEqualTo("https://careers.example.in/#/jobs/45");
    }

    @Test
    void differentCitiesNeverShareAKey() {
        String hyd = IngestService.dedupeKey("Salesforce", "Software Engineer", "India - Hyderabad", "u1");
        String blr = IngestService.dedupeKey("Salesforce", "Software Engineer", "India - Bengaluru", "u2");
        String delhi = IngestService.dedupeKey("Acme", "Developer", "New Delhi, India", "u3");
        String york = IngestService.dedupeKey("Acme", "Developer", "New York, USA", "u4");
        assertThat(hyd).isNotEqualTo(blr);
        assertThat(delhi).isNotEqualTo(york);
        // Same company, title and city from two sites = the same job
        assertThat(IngestService.dedupeKey("Visa Inc.", "Java Developer", "Bengaluru, India", "a"))
                .isEqualTo(IngestService.dedupeKey("Visa", "Java Developer", "Bengaluru", "b"));
    }

    @Test
    void genericLinksAreNotJobLinks() {
        assertThat(IngestService.jobSpecificLink("mailto:hr@acme.com")).isFalse();
        assertThat(IngestService.jobSpecificLink("https://forms.gle/abc")).isFalse();
        assertThat(IngestService.jobSpecificLink("https://acme.com/careers")).isFalse();
        assertThat(IngestService.jobSpecificLink("https://acme.com/")).isFalse();
        assertThat(IngestService.jobSpecificLink("https://jobs.lever.co/acme/1234-5678")).isTrue();
    }

    @Test
    void everyCompanyJobSystemIsTrusted() {
        // One list (AtsFeeds.SUPPORTED): a new job system needs no change here
        for (String system : AtsFeeds.SUPPORTED) assertThat(IngestService.trust(system)).as(system).isEqualTo(3);
        // the ones the hand-written lists used to miss
        assertThat(AtsFeeds.SUPPORTED).contains("phenom", "taleo", "avature", "radancy", "personio", "teamtailor", "jazzhr",
                "pinpoint", "zohorecruit", "freshteam", "jobvite", "successfactors", "keka");
    }

    @Test
    void onlyBoardsReadWholeWithoutASearchWordCanProveThatAJobIsGone() {
        // Arrange / Act: the systems whose missing jobs ClosedJobService closes after two complete reads
        Set<String> wholeBoards = CompanyFeedSource.WHOLE_BOARD_SYSTEMS;

        // Assert: each is a supported system, and none is searched by word (a refresh searches only a few words)
        for (String system : wholeBoards) {
            assertThat(AtsFeeds.supports(system)).as(system).isTrue();
            assertThat(AtsFeeds.searchCapable(system)).as(system).isFalse();
        }
        assertThat(wholeBoards).contains("greenhouse", "lever", "ashby", "workable", "personio", "pinpoint");
        // capped or filtered readers: absence proves nothing, so they wait for the 30-day rule
        assertThat(wholeBoards).doesNotContain("workday", "oracle", "phenom", "smartrecruiters", "teamtailor", "radancy");
    }

    @Test
    void apiBoardsAreTrustedLessAndAlertsAndPostsLeast() {
        for (String board : IngestService.API_BOARDS) assertThat(IngestService.trust(board)).as(board).isEqualTo(2);
        assertThat(IngestService.trust("4dayweek")).isEqualTo(2);
        assertThat(IngestService.trust("email:linkedin")).isEqualTo(1);
        assertThat(IngestService.trust("telegram-bot")).isEqualTo(1);
        assertThat(IngestService.trust("paste")).isEqualTo(1);
        assertThat(IngestService.trust(null)).isZero();
    }

    @Test
    void onlyWebAndMailLinksAreStored() {
        assertThat(IngestService.safeUrl("javascript:alert(1)")).isFalse();
        assertThat(IngestService.safeUrl("https://acme.com/job/1")).isTrue();
        assertThat(IngestService.safeUrl("mailto:hr@acme.com")).isTrue();
    }

    @Test
    void applicationsOnlyMoveForward() {
        UserJob j = new UserJob(1L, 1L);   // the user's own status of one job
        ApplicationTracker.advance(j, Kind.APPLIED, Instant.parse("2026-12-01T10:00:00Z"));
        assertThat(j.getStatus()).isEqualTo(JobStatus.APPLIED);
        assertThat(j.getAppliedAt()).isEqualTo(Instant.parse("2026-12-01T10:00:00Z"));
        ApplicationTracker.advance(j, Kind.INTERVIEW, Instant.now());
        assertThat(j.getStatus()).isEqualTo(JobStatus.INTERVIEW);
        ApplicationTracker.advance(j, Kind.APPLIED, Instant.now()); // a late confirmation does not go backwards
        assertThat(j.getStatus()).isEqualTo(JobStatus.INTERVIEW);
        ApplicationTracker.advance(j, Kind.OFFER, Instant.now());
        ApplicationTracker.advance(j, Kind.REJECTED, Instant.now()); // an offer is not undone by a stray rejection
        assertThat(j.getStatus()).isEqualTo(JobStatus.OFFER);
    }
}
