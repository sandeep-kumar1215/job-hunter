package com.jobhunter.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.jobhunter.admin.AdminSettings;
import com.jobhunter.admin.AdminTestSupport;
import com.jobhunter.model.ApplicationEvent;
import com.jobhunter.model.Job;
import com.jobhunter.repo.ApplicationEventRepository;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.userdata.JobMatch;
import com.jobhunter.userdata.JobMatchRepository;
import com.jobhunter.userdata.UserJob;
import com.jobhunter.userdata.UserJobRepository;

/**
 * The nightly clean-up (MaintenanceService) and the jobs that fit nobody: an open job always stays, even an old one
 * that fits nobody's skills (an internship nobody has the skills for yet is still a real opening, and a search shows
 * it); such a job goes once it is no longer open: closed, or not seen for the admin's closeNotSeenDays (30 by
 * default). Jobs somebody keeps (saved, applied, notes, an event in his timeline) always stay.
 */
class NightlyCleanUpTest extends AdminTestSupport {

    /** Older than the 30 days after which a job that fits nobody may go. */
    private static final Duration FIRST_SEEN_LONG_AGO = Duration.ofDays(40);
    /** Longer than the default closeNotSeenDays (30): no source has listed it since. */
    private static final Duration NOT_SEEN_FOR_LONG = Duration.ofDays(31);

    @Autowired MaintenanceService maintenance;
    @Autowired AdminSettings adminSettings;
    @Autowired JobRepository jobs;
    @Autowired JobMatchRepository matches;
    @Autowired UserJobRepository userJobs;
    @Autowired ApplicationEventRepository events;
    @Autowired PlatformTransactionManager txManager;
    /** The jobs this test made: whatever the clean-up kept is removed afterwards, for the tests that count jobs. */
    private final List<Long> made = new ArrayList<>();

    @AfterEach
    void removeTheJobsOfThisTest() {
        if (made.isEmpty()) return;
        new TransactionTemplate(txManager).executeWithoutResult(status -> {
            matches.deleteForJobs(made);
            userJobs.deleteForJobs(made);
            for (ApplicationEvent e : events.findAll()) {
                if (made.contains(e.getJobId())) events.delete(e);
            }
            jobs.deleteAllByIdInBatch(made);
        });
        made.clear();
    }

    /** A job first seen 40 days ago, last seen at the given time, scored for the user as fitting him not. */
    private Job oldJobThatFitsNobody(AppUser scoredFor, String title, Instant lastSeen) {
        Job j = new Job();
        long n = System.nanoTime();
        j.setDedupeKey("clean-up-test|" + title + "|" + n);
        j.setSource("greenhouse");
        j.setCompany("Cleanco");
        j.setTitle(title);
        j.setLocation("Pune, India");
        j.setUrl("https://boards.example.com/cleanco/jobs/" + n);
        j.setFirstSeen(Instant.now().minus(FIRST_SEEN_LONG_AGO));
        j.setLastSeen(lastSeen);
        Job saved = jobs.save(j);
        made.add(saved.getId());
        JobMatch notRelevant = new JobMatch(scoredFor.getId(), saved.getId());
        notRelevant.setScore(5);
        notRelevant.setRelevant(false);
        matches.save(notRelevant);
        return saved;
    }

    private boolean stillThere(Job job) {
        return jobs.findById(job.getId()).isPresent();
    }

    @Test
    void anOpenInternshipThatFitsNobodySurvivesTheNightlyCleanUp() {
        // Arrange: an internship first seen 40 days ago that its board still lists; it fits nobody's skills
        AppUser asha = visitor("clean-up-asha");
        Job internship = oldJobThatFitsNobody(asha, "Software Engineering Intern", Instant.now());

        // Act
        maintenance.run();

        // Assert
        assertThat(stillThere(internship)).isTrue();
    }

    @Test
    void aJobThatFitsNobodyGoesOnceItIsNoLongerOpen() {
        // Arrange
        AppUser asha = visitor("clean-up-asha");
        Job notSeenForLong = oldJobThatFitsNobody(asha, "Not seen for a month", Instant.now().minus(NOT_SEEN_FOR_LONG));
        Job closed = oldJobThatFitsNobody(asha, "Closed two days ago", Instant.now().minus(Duration.ofDays(2)));
        closed.close(Instant.now().minus(Duration.ofDays(2)), ClosedJobService.OFF_THE_BOARD);
        jobs.save(closed);
        Job seenLastWeek = oldJobThatFitsNobody(asha, "Seen last week", Instant.now().minus(Duration.ofDays(7)));

        // Act
        maintenance.run();

        // Assert: gone with its scores; the one seen a week ago is still open, so it stays
        assertThat(stillThere(notSeenForLong)).isFalse();
        assertThat(matches.findByUserIdAndJobId(asha.getId(), notSeenForLong.getId())).isEmpty();
        assertThat(stillThere(closed)).isFalse();
        assertThat(stillThere(seenLastWeek)).isTrue();
    }

    @Test
    void neverDeleteKeepsAJobThatFitsNobodyEvenWhenItIsNoLongerOpen() {
        // Arrange: the admin chose to keep closed jobs for good
        AppUser ravi = visitor("clean-up-ravi");
        Job notSeenForLong = oldJobThatFitsNobody(ravi, "Never delete: not seen for a month", Instant.now().minus(NOT_SEEN_FOR_LONG));
        adminSettings.changeClosedJobs(new AdminSettings.ClosedJobsChange(null, null, AdminSettings.NEVER_DELETE));
        try {
            // Act
            maintenance.run();

            // Assert
            assertThat(stillThere(notSeenForLong)).isTrue();
        } finally {
            adminSettings.changeClosedJobs(new AdminSettings.ClosedJobsChange(null, null, 30));
        }
    }

    @Test
    void anOpenJobEverybodyHidLongAgoStaysAndGoesOnceItIsNoLongerOpen() {
        // Arrange: two old jobs that the only user who touched them hid 70 days ago
        AppUser asha = visitor("clean-up-asha");
        Job open = oldJobThatFitsNobody(asha, "Hidden but open", Instant.now());
        Job unseen = oldJobThatFitsNobody(asha, "Hidden and unseen", Instant.now().minus(NOT_SEEN_FOR_LONG));
        for (Job job : List.of(open, unseen)) {
            UserJob hidden = new UserJob(asha.getId(), job.getId());
            hidden.setHidden(true);
            hidden.setStatusChangedAt(Instant.now().minus(Duration.ofDays(70)));
            userJobs.save(hidden);
        }

        // Act
        maintenance.run();

        // Assert
        assertThat(stillThere(open)).isTrue();
        assertThat(stillThere(unseen)).isFalse();
    }

    @Test
    void aJobSomebodyKeepsStaysEvenWhenItFitsNobodyAndIsNoLongerOpen() {
        // Arrange: no longer open and fitting nobody, but saved by one user, in another user's timeline
        AppUser asha = visitor("clean-up-asha");
        Job saved = oldJobThatFitsNobody(asha, "Saved, unseen", Instant.now().minus(NOT_SEEN_FOR_LONG));
        UserJob savedState = new UserJob(asha.getId(), saved.getId());
        savedState.setSaved(true);
        userJobs.save(savedState);
        Job inTimeline = oldJobThatFitsNobody(asha, "In a timeline, unseen", Instant.now().minus(NOT_SEEN_FOR_LONG));
        ApplicationEvent applied = new ApplicationEvent();
        applied.setUserId(visitor("clean-up-bilal").getId());
        applied.setJobId(inTimeline.getId());
        applied.setKind(ApplicationEvent.Kind.APPLIED);
        applied.setOrigin("manual");
        events.save(applied);

        // Act
        maintenance.run();

        // Assert
        assertThat(stillThere(saved)).isTrue();
        assertThat(stillThere(inTimeline)).isTrue();
    }
}
