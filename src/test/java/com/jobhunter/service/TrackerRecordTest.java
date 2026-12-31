package com.jobhunter.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.jobhunter.model.ApplicationEvent;
import com.jobhunter.model.ApplicationEvent.Kind;
import com.jobhunter.model.Job;
import com.jobhunter.model.JobStatus;
import com.jobhunter.repo.ApplicationEventRepository;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.userdata.UserJob;
import com.jobhunter.userdata.UserJobRepository;

/** How status e-mails reach applications: what may start one, what may link to one, and what is a repeat. */
class TrackerRecordTest {

    private static final Long USER = 1L;

    private final JobRepository jobs = mock(JobRepository.class);
    private final ApplicationEventRepository events = mock(ApplicationEventRepository.class);
    private final CompanyService companies = mock(CompanyService.class);
    private final UserJobRepository userJobs = mock(UserJobRepository.class);
    private final ApplicationTracker tracker = new ApplicationTracker(jobs, events, companies, userJobs);
    private final Instant now = Instant.parse("2026-12-22T10:00:00Z");

    /** The catalogue jobs of a test, and the user's own rows for them (no row = NEW). */
    private final Map<Long, Job> known = new HashMap<>();
    private final Map<Long, UserJob> states = new HashMap<>();

    @BeforeEach
    void setUp() {
        when(events.save(any())).thenAnswer(i -> i.getArgument(0));
        when(jobs.save(any())).thenAnswer(i -> {
            Job j = i.getArgument(0);
            if (j.getId() == null) j.setId(99L);
            return j;
        });
        when(jobs.findFirstByUrl(anyString())).thenReturn(Optional.empty());
        when(jobs.findTop100ByCompanyContainingIgnoreCaseOrderByFirstSeenDesc(anyString())).thenReturn(List.of());
        when(jobs.findAllById(any())).thenAnswer(i -> {
            List<Job> found = new ArrayList<>();
            for (Long id : i.<Iterable<Long>>getArgument(0)) if (known.containsKey(id)) found.add(known.get(id));
            return found;
        });
        when(events.findByUserIdAndJobIdOrderByOccurredAtDesc(any(), any())).thenReturn(List.of());
        when(companies.lookup(anyString())).thenReturn(Optional.empty());
        when(userJobs.findByUserIdAndJobId(eq(USER), any())).thenAnswer(i -> Optional.ofNullable(states.get(i.<Long>getArgument(1))));
        when(userJobs.findByUserIdAndJobIdIn(eq(USER), any())).thenAnswer(i -> {
            List<UserJob> found = new ArrayList<>();
            for (Long id : i.<Collection<Long>>getArgument(1)) if (states.containsKey(id)) found.add(states.get(id));
            return found;
        });
        when(userJobs.findByUserIdAndStatusIn(eq(USER), any())).thenAnswer(i -> {
            Collection<JobStatus> wanted = i.getArgument(1);
            return states.values().stream().filter(u -> wanted.contains(u.getStatus())).toList();
        });
        when(userJobs.save(any())).thenAnswer(i -> {
            UserJob u = i.getArgument(0);
            states.put(u.getJobId(), u);
            return u;
        });
    }

    /** A catalogue job and the user's application stage of it. */
    private Job job(long id, String company, String title, JobStatus stage) {
        Job j = new Job();
        j.setId(id);
        j.setCompany(company);
        j.setTitle(title);
        j.setUrl("https://jobs.example.com/" + id);
        known.put(id, j);
        if (stage != JobStatus.NEW) {
            UserJob u = new UserJob(USER, id);
            u.setStatus(stage);
            states.put(id, u);
        }
        return j;
    }

    /** A catalogue job the user saved but has not applied to. */
    private Job savedJob(long id, String company, String title) {
        Job j = job(id, company, title, JobStatus.NEW);
        UserJob u = new UserJob(USER, id);
        u.setSaved(true);
        states.put(id, u);
        return j;
    }

    private JobStatus statusOf(Job j) {
        UserJob u = states.get(j.getId());
        return u == null ? JobStatus.NEW : u.getStatus();
    }

    private ApplicationTracker.StatusMail mail(Kind kind, String company, String title, String subject, String link) {
        return new ApplicationTracker.StatusMail(kind, company, title, subject, "Sender <hr@example.com>", now, "Gmail", link,
                subject + " - body");
    }

    @Test
    void anOfferForSomethingNeverTrackedIsKeptForReview() {
        ApplicationEvent e = tracker.record(USER, mail(Kind.OFFER, "Globex", "Analyst", "Offer Letter - Analyst", null));
        assertThat(e).isNotNull();
        assertThat(e.getJobId()).isNull();
        assertThat(e.getUserId()).isEqualTo(USER);
        verify(jobs, never()).save(any());
    }

    @Test
    void aMailThatNamesNoCompanyStartsNoApplication() {
        ApplicationEvent e = tracker.record(USER, mail(Kind.INTERVIEW, "", "", "Confirmed: Technical Interview with Priya", null));
        assertThat(e.getJobId()).isNull();
        verify(jobs, never()).save(any());
    }

    @Test
    void anApplicationInProgressNamedInTheMailIsUsed() {
        Job acme = job(5, "Acme Technologies", "Java Developer", JobStatus.APPLIED);
        job(6, "Initech", "Data Analyst", JobStatus.APPLIED);
        when(jobs.findTop100ByCompanyContainingIgnoreCaseOrderByFirstSeenDesc("acme")).thenReturn(List.of(acme));
        ApplicationEvent e = tracker.record(USER, mail(Kind.INTERVIEW, "", "", "Confirmed: Technical Interview with Priya (Acme)", null));
        assertThat(e.getJobId()).isEqualTo(5L);
        assertThat(e.getCompany()).isEqualTo("Acme Technologies");
        assertThat(statusOf(acme)).isEqualTo(JobStatus.INTERVIEW);
    }

    @Test
    void aLinkToAnotherEmployersJobIsNotUsed() {
        Job initech = job(7, "Initech", "Java Developer", JobStatus.APPLIED);
        when(jobs.findFirstByUrl("https://jobs.example.com/7")).thenReturn(Optional.of(initech));
        ApplicationEvent e = tracker.record(USER, mail(Kind.REJECTED, "Acme", "Java Developer", "Update on your application",
                "https://jobs.example.com/7"));
        assertThat(statusOf(initech)).isEqualTo(JobStatus.APPLIED);
        assertThat(e.getJobId()).isEqualTo(99L);                    // a new application at Acme, marked rejected
        verify(jobs).save(any());
    }

    @Test
    void aSavedJobTakesAConfirmationButNotARejectionAndStaysSaved() {
        Job saved = savedJob(3, "Acme", "Backend Engineer");
        when(jobs.findTop100ByCompanyContainingIgnoreCaseOrderByFirstSeenDesc("acme")).thenReturn(List.of(saved));
        tracker.record(USER, mail(Kind.REJECTED, "Acme", "", "Update on your application", null));
        assertThat(statusOf(saved)).isEqualTo(JobStatus.NEW);     // no title: a saved job is not assumed to be the one
        tracker.record(USER, mail(Kind.APPLIED, "Acme", "", "Thank you for applying to Acme", null));
        assertThat(statusOf(saved)).isEqualTo(JobStatus.APPLIED);
        assertThat(states.get(3L).isSaved()).isTrue();            // the e-mail moved the stage, the bookmark stays
    }

    @Test
    void aReminderOfTheSameNewsIsRecordedOnce() {
        Job acme = job(5, "Acme", "Java Developer", JobStatus.INTERVIEW);
        when(jobs.findTop100ByCompanyContainingIgnoreCaseOrderByFirstSeenDesc("acme")).thenReturn(List.of(acme));
        ApplicationEvent earlier = new ApplicationEvent();
        earlier.setKind(Kind.INTERVIEW);
        earlier.setSubject("Interview Reminder - Java Developer");
        earlier.setOccurredAt(now.minus(Duration.ofDays(3)));
        when(events.findByUserIdAndJobIdOrderByOccurredAtDesc(USER, 5L)).thenReturn(List.of(earlier));
        assertThat(tracker.record(USER, mail(Kind.INTERVIEW, "Acme", "Java Developer", "Re: Interview Reminder - Java Developer", null)))
                .isNull();
        assertThat(tracker.record(USER, mail(Kind.INTERVIEW, "Acme", "Java Developer", "Final round interview - Java Developer", null)))
                .isNotNull();
    }

    @Test
    void viewedProvesYouAppliedAndOlderRejectionsDoNotUndoNewerSteps() {
        UserJob j = new UserJob(USER, 1L);
        j.setSaved(true);
        j.setHidden(true);
        ApplicationTracker.advance(j, Kind.VIEWED, Instant.parse("2026-12-01T10:00:00Z"));
        assertThat(j.getStatus()).isEqualTo(JobStatus.APPLIED);
        ApplicationTracker.advance(j, Kind.VIEWED, Instant.parse("2026-12-02T10:00:00Z"));
        assertThat(j.getStatus()).isEqualTo(JobStatus.APPLIED);
        ApplicationTracker.advance(j, Kind.INTERVIEW, Instant.parse("2026-12-10T10:00:00Z"));
        ApplicationTracker.advance(j, Kind.REJECTED, Instant.parse("2026-12-05T10:00:00Z"));   // read later, but older
        assertThat(j.getStatus()).isEqualTo(JobStatus.INTERVIEW);
        ApplicationTracker.advance(j, Kind.REJECTED, Instant.parse("2026-12-12T10:00:00Z"));
        assertThat(j.getStatus()).isEqualTo(JobStatus.REJECTED);
        ApplicationTracker.advance(j, Kind.APPLIED, Instant.parse("2026-12-13T10:00:00Z"));
        assertThat(j.getStatus()).isEqualTo(JobStatus.REJECTED);
        // every step moved the stage only: the job is still saved and hidden
        assertThat(j.isSaved()).isTrue();
        assertThat(j.isHidden()).isTrue();
    }
}
