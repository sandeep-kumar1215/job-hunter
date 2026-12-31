package com.jobhunter.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import com.jobhunter.model.ApplicationEvent;
import com.jobhunter.model.ApplicationEvent.Kind;
import com.jobhunter.model.Job;
import com.jobhunter.model.JobStatus;
import com.jobhunter.repo.ApplicationEventRepository;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.userdata.JobMatchRepository;
import com.jobhunter.userdata.UserJob;
import com.jobhunter.userdata.UserJobRepository;

/**
 * Status e-mails against a real (in-memory) database: mails read newest first, the same mail read twice (two folders,
 * two mailboxes, a re-scan), big employers, similar company names and company names that are also skills.
 * The applications belong to the mailbox owner (USER); jobs are the shared catalogue.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:tracker-flow;DB_CLOSE_DELAY=-1",
        "spring.config.import=",               // never read the real config/local.yml in tests
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "logging.file.name=",
        "jobhunter.research.downloads-file="
})
class TrackerFlowTest {

    private static final Instant DEC1 = Instant.parse("2026-12-01T10:00:00Z");
    /** The owner of the mailbox the mails come from. */
    private static final Long USER = 7L;

    @Autowired ApplicationTracker tracker;
    @Autowired JobRepository jobs;
    @Autowired ApplicationEventRepository events;
    @Autowired UserJobRepository userJobs;
    @Autowired JobMatchRepository matches;

    @BeforeEach
    void clean() {
        events.deleteAll();
        userJobs.deleteAll();
        matches.deleteAll();
        jobs.deleteAll();
    }

    private static Instant day(int n) {
        return DEC1.plus(n - 1, ChronoUnit.DAYS);
    }

    private static ApplicationTracker.StatusMail mail(Kind kind, String company, String title, String subject, Instant when) {
        return new ApplicationTracker.StatusMail(kind, company, title, subject, "Talent Team <talent@example.com>", when, "Gmail",
                null, subject + " - mail body");
    }

    /** A catalogue job, and the user's status of it when that is not NEW. */
    private Job job(String company, String title, JobStatus status, Instant firstSeen) {
        Job j = new Job();
        j.setDedupeKey("test|" + company + "|" + title + "|" + firstSeen.toEpochMilli() + "|" + Math.random());
        j.setSource("email:linkedin");
        j.setCompany(company);
        j.setTitle(title);
        j.setUrl("https://www.linkedin.com/jobs/view/" + Math.abs((company + title + firstSeen).hashCode()) + "/");
        j.setFirstSeen(firstSeen);
        j.setLastSeen(firstSeen);
        Job saved = jobs.save(j);
        if (status != JobStatus.NEW) {
            UserJob state = new UserJob(USER, saved.getId());
            state.setStatus(status);
            state.setStatusChangedAt(firstSeen);
            userJobs.save(state);
        }
        return saved;
    }

    private Job only(String company) {
        List<Job> at = jobs.findAll().stream().filter(j -> company.equals(j.getCompany())).toList();
        assertThat(at).as("applications at " + company).hasSize(1);
        return at.get(0);
    }

    private UserJob stateOf(Job job) {
        return userJobs.findByUserIdAndJobId(USER, job.getId()).orElseThrow();
    }

    private JobStatus statusOf(Job job) {
        return userJobs.findByUserIdAndJobId(USER, job.getId()).map(UserJob::getStatus).orElse(JobStatus.NEW);
    }

    @Test
    void aRejectionReadBeforeItsOlderConfirmationMakesOneApplication() {
        // Mailboxes are read newest first: the title-less rejection comes before the title-less confirmation
        tracker.record(USER, mail(Kind.REJECTED, "Acme", "", "Update on your application", day(10)));
        tracker.record(USER, mail(Kind.APPLIED, "Acme", "", "Thank you for applying to Acme", day(1)));
        Job acme = only("Acme");
        assertThat(statusOf(acme)).isEqualTo(JobStatus.REJECTED);
        assertThat(stateOf(acme).getAppliedAt()).isEqualTo(day(1));
        assertThat(events.findByUserIdAndJobIdOrderByOccurredAtDesc(USER, acme.getId())).extracting(ApplicationEvent::getKind)
                .containsExactly(Kind.REJECTED, Kind.APPLIED);
    }

    @Test
    void theSameMailReadTwiceMakesOneJobAndOneEvent() {
        ApplicationTracker.StatusMail rejection = mail(Kind.REJECTED, "Acme", "", "Update on your application", day(3));
        assertThat(tracker.record(USER, rejection)).isNotNull();
        assertThat(tracker.record(USER, rejection)).isNull();        // INBOX and a label, a second mailbox, a re-scan
        ApplicationTracker.StatusMail confirmation = mail(Kind.APPLIED, "Globex", "Data Analyst",
                "Application received - Data Analyst", day(2));
        assertThat(tracker.record(USER, confirmation)).isNotNull();
        assertThat(tracker.record(USER, confirmation)).isNull();
        assertThat(jobs.count()).isEqualTo(2);
        assertThat(events.count()).isEqualTo(2);
    }

    @Test
    void anOldConfirmationReadAgainAfterTheRejectionStaysOnItsApplication() {
        ApplicationTracker.StatusMail confirmation = mail(Kind.APPLIED, "Acme", "", "Thank you for applying to Acme", day(1));
        tracker.record(USER, confirmation);
        tracker.record(USER, mail(Kind.REJECTED, "Acme", "", "Update on your application", day(5)));
        // You applied again later; then the mailbox is re-scanned
        tracker.record(USER, mail(Kind.APPLIED, "Acme", "", "Thanks for your application to Acme", day(20)));
        assertThat(tracker.record(USER, confirmation)).isNull();
        List<Job> acme = jobs.findAll();
        assertThat(acme).hasSize(2);
        Job again = acme.stream().filter(j -> statusOf(j) == JobStatus.APPLIED).findFirst().orElseThrow();
        assertThat(stateOf(again).getAppliedAt()).isEqualTo(day(20));   // the old mail did not move the new application's date
        assertThat(events.count()).isEqualTo(3);
    }

    @Test
    void anApplicationMadeFromAMailWithoutTitleTakesTheFirstRealTitle() {
        tracker.record(USER, mail(Kind.APPLIED, "Acme", "", "Thank you for applying to Acme", day(1)));
        tracker.record(USER, mail(Kind.INTERVIEW, "Acme", "Java Developer", "Interview invitation - Java Developer", day(8)));
        Job acme = only("Acme");
        assertThat(acme.getTitle()).isEqualTo("Java Developer");
        assertThat(statusOf(acme)).isEqualTo(JobStatus.INTERVIEW);
        // ... and later titled mails find it by that title
        tracker.record(USER, mail(Kind.OFFER, "Acme", "Java Developer", "Offer letter - Java Developer", day(20)));
        assertThat(statusOf(only("Acme"))).isEqualTo(JobStatus.OFFER);
    }

    @Test
    void unlinkedMailsAreListedOnceButDifferentMailsAreKept() {
        ApplicationTracker.StatusMail offer = mail(Kind.OFFER, "Globex", "Analyst", "Offer letter", day(1));
        ApplicationTracker.StatusMail viewed = mail(Kind.VIEWED, "Initech", "", "Your application was viewed", day(1));
        tracker.record(USER, offer);
        tracker.record(USER, offer);
        tracker.record(USER, viewed);
        tracker.record(USER, viewed);
        assertThat(tracker.unlinked(USER)).hasSize(2);
        // Same generic subject, same day, another company: a different mail
        tracker.record(USER, mail(Kind.OFFER, "Umbrella", "Analyst", "Offer letter", day(1)));
        tracker.record(USER, mail(Kind.APPLIED, "Hooli", "", "Thank you for your application", day(1)));
        tracker.record(USER, mail(Kind.APPLIED, "Vandelay", "", "Thank you for your application", day(1)));
        assertThat(tracker.unlinked(USER)).hasSize(3);
        assertThat(jobs.findAll()).extracting(Job::getCompany).containsExactlyInAnyOrder("Hooli", "Vandelay");
    }

    @Test
    void oneMailListingTwoJobsAtTheSameCompanyRecordsBoth() {
        // Naukri "You applied for 2 jobs on 16 Dec": one status per job card, same subject, sender and time
        String subject = "You applied for 2 jobs on 16 Dec";
        ApplicationTracker.StatusMail java = new ApplicationTracker.StatusMail(Kind.APPLIED, "Infosys", "Java Developer", subject,
                "Naukri <info@naukri.com>", day(16), "Gmail", "https://www.naukri.com/job-listings-java-developer-infosys-161226000001",
                "You applied for 2 jobs");
        ApplicationTracker.StatusMail sf = new ApplicationTracker.StatusMail(Kind.APPLIED, "Infosys", "Salesforce Developer",
                subject, "Naukri <info@naukri.com>", day(16), "Gmail",
                "https://www.naukri.com/job-listings-salesforce-developer-infosys-161226000002", "You applied for 2 jobs");
        assertThat(tracker.record(USER, java)).isNotNull();
        assertThat(tracker.record(USER, sf)).isNotNull();
        assertThat(tracker.record(USER, java)).isNull();                         // the same mail read again
        assertThat(tracker.record(USER, sf)).isNull();
        assertThat(jobs.findAll()).extracting(Job::getTitle).containsExactlyInAnyOrder("Java Developer", "Salesforce Developer");
        assertThat(events.count()).isEqualTo(2);
    }

    @Test
    void anApplicationAtABigEmployerIsFoundBehindItsNewestAlertJobs() {
        Job applied = job("Amazon", "Software Development Engineer", JobStatus.APPLIED, day(1).minus(30, ChronoUnit.DAYS));
        for (int i = 0; i < 120; i++) job("Amazon", "Role " + i, JobStatus.NEW, day(1).plus(i, ChronoUnit.MINUTES));
        tracker.record(USER, mail(Kind.INTERVIEW, "Amazon", "Software Development Engineer",
                "Interview - Software Development Engineer", day(5)));
        assertThat(statusOf(applied)).isEqualTo(JobStatus.INTERVIEW);
        assertThat(jobs.count()).isEqualTo(121);
    }

    @Test
    void aJobSavedAtABigEmployerTakesItsConfirmationBehindTheNewestAlertJobs() {
        Job saved = job("Amazon", "Software Development Engineer", JobStatus.NEW, day(1).minus(30, ChronoUnit.DAYS));
        UserJob bookmark = new UserJob(USER, saved.getId());
        bookmark.setSaved(true);
        userJobs.save(bookmark);
        for (int i = 0; i < 120; i++) job("Amazon", "Role " + i, JobStatus.NEW, day(1).plus(i, ChronoUnit.MINUTES));

        tracker.record(USER, mail(Kind.APPLIED, "Amazon", "Software Development Engineer",
                "Application received - Software Development Engineer", day(5)));

        assertThat(statusOf(saved)).isEqualTo(JobStatus.APPLIED);
        assertThat(stateOf(saved).isSaved()).isTrue();
        assertThat(jobs.count()).isEqualTo(121);
    }

    @Test
    void anEmailMovesASavedAndHiddenApplicationForwardAndKeepsBothFlags() {
        Job acme = job("Acme", "Java Developer", JobStatus.APPLIED, day(1));
        UserJob state = stateOf(acme);
        state.setSaved(true);
        state.setHidden(true);
        userJobs.save(state);

        tracker.record(USER, mail(Kind.INTERVIEW, "Acme", "Java Developer", "Interview invitation - Java Developer", day(5)));

        UserJob after = stateOf(acme);
        assertThat(after.getStatus()).isEqualTo(JobStatus.INTERVIEW);
        assertThat(after.isSaved()).isTrue();
        assertThat(after.isHidden()).isTrue();
    }

    @Test
    void aCompanyNamedOnlyAsASkillIsNotTheEmployer() {
        Job salesforce = job("Salesforce", "Member of Technical Staff", JobStatus.APPLIED, day(1));
        // DocuSign and calendar mails name no company: only a tracked company named as a company may claim them
        tracker.record(USER, new ApplicationTracker.StatusMail(Kind.OFFER, "", "", "Please DocuSign: Offer Letter - Salesforce Developer",
                "Priya via DocuSign <dse@docusign.net>", day(4), "Gmail", null,
                "Priya Sharma sent you a document to review and sign. Offer letter for the Salesforce Developer role."));
        tracker.record(USER, new ApplicationTracker.StatusMail(Kind.INTERVIEW, "", "", "Invitation: Salesforce Admin interview",
                "Google Calendar <calendar-notification@google.com>", day(5), "Gmail", null, "Join with Google Meet"));
        assertThat(statusOf(salesforce)).isEqualTo(JobStatus.APPLIED);
        assertThat(tracker.unlinked(USER)).hasSize(2);
        // Named as the employer, it still counts
        tracker.record(USER, new ApplicationTracker.StatusMail(Kind.INTERVIEW, "", "", "Invitation: Interview with Salesforce",
                "Google Calendar <calendar-notification@google.com>", day(6), "Gmail", null, "Join with Google Meet"));
        assertThat(statusOf(salesforce)).isEqualTo(JobStatus.INTERVIEW);
        assertThat(ApplicationTracker.namedAsCompany(" salesforce developer at acme ", "salesforce")).isFalse();
        assertThat(ApplicationTracker.namedAsCompany(" your interview with salesforce ", "salesforce")).isTrue();
    }

    @Test
    void aMailFromAMoreSpecificCompanyDoesNotMoveTheParentsApplication() {
        Job infosys = job("Infosys", "Senior Systems Engineer", JobStatus.APPLIED, day(1));
        tracker.record(USER, mail(Kind.REJECTED, "Infosys BPM", "", "Update on your application", day(4)));
        assertThat(statusOf(infosys)).isEqualTo(JobStatus.APPLIED);
        assertThat(statusOf(only("Infosys BPM"))).isEqualTo(JobStatus.REJECTED);
    }

    @Test
    void theExactCompanyWinsOverASimilarName() {
        Job amazon = job("Amazon", "Software Development Engineer", JobStatus.APPLIED, day(1));
        Job aws = job("Amazon Web Services", "Software Development Engineer", JobStatus.APPLIED, day(2));
        tracker.record(USER, mail(Kind.REJECTED, "Amazon", "Software Development Engineer", "Update - Software Development Engineer", day(5)));
        assertThat(statusOf(amazon)).isEqualTo(JobStatus.REJECTED);
        assertThat(statusOf(aws)).isEqualTo(JobStatus.APPLIED);
    }

    @Test
    void aMailFromTheBrandStillReachesTheJobListedUnderItsFullerName() {
        Job accenture = job("Accenture in India", "Salesforce Developer", JobStatus.APPLIED, day(1));
        tracker.record(USER, mail(Kind.INTERVIEW, "Accenture", "", "Next steps for your application", day(6)));
        assertThat(statusOf(accenture)).isEqualTo(JobStatus.INTERVIEW);
        assertThat(jobs.count()).isEqualTo(1);
    }

    @Test
    void anotherUsersApplicationIsNeverMovedByThisUsersMail() {
        Job acme = job("Acme", "Java Developer", JobStatus.NEW, day(1));
        Long otherUser = USER + 1;
        UserJob theirs = new UserJob(otherUser, acme.getId());
        theirs.setStatus(JobStatus.APPLIED);
        theirs.setStatusChangedAt(day(1));
        userJobs.save(theirs);

        tracker.record(USER, mail(Kind.INTERVIEW, "Acme", "Java Developer", "Interview - Java Developer", day(3)));

        assertThat(userJobs.findByUserIdAndJobId(otherUser, acme.getId()).orElseThrow().getStatus()).isEqualTo(JobStatus.APPLIED);
        assertThat(events.findByUserIdAndJobIdOrderByOccurredAtDesc(otherUser, acme.getId())).isEmpty();
    }
}
