package com.jobhunter.web;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.model.ApplicationEvent;
import com.jobhunter.model.JobStatus;
import com.jobhunter.search.PageResult;
import com.jobhunter.security.CurrentUser;
import com.jobhunter.service.ApplicationTracker;
import com.jobhunter.userdata.JobRow;
import com.jobhunter.userdata.UserJobService;

/**
 * The Applications tab: every job the current user applied to (saved, hidden or not), its stage and its timeline, one
 * page at a time. Visitors only change it: the admin runs the platform and reads it only through "View as".
 */
@RestController
@RequestMapping("/api/applications")
public class ApplicationsController {

    public record EventInput(String kind, String text) {}

    /** Waiting this many days after applying with no reply: a gentle follow-up may help. */
    private static final int FOLLOW_UP_AFTER_DAYS = 10;
    private static final List<JobStatus> COUNTED = List.of(JobStatus.APPLIED, JobStatus.ASSESSMENT, JobStatus.INTERVIEW,
            JobStatus.OFFER, JobStatus.REJECTED);

    private final ApplicationTracker tracker;
    private final UserJobService userJobs;
    private final ApiController api;
    private final CurrentUser currentUser;

    public ApplicationsController(ApplicationTracker tracker, UserJobService userJobs, ApiController api, CurrentUser currentUser) {
        this.tracker = tracker;
        this.userJobs = userJobs;
        this.api = api;
        this.currentUser = currentUser;
    }

    /**
     * One page of the user's applications, the most recently changed first (an admin may add ?userId= to see
     * another user's). The counts and the response rate cover all of them, not only this page.
     */
    @GetMapping
    public Map<String, Object> list(@RequestParam(required = false) Long userId,
                                    @RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "" + PageResult.DEFAULT_SIZE) int size) {
        Long viewer = currentUser.viewUserId(userId);
        List<JobRow> applied = userJobs.applications(viewer);
        PageResult<JobRow> shown = PageResult.ofList(applied, page, size);
        Map<String, Object> out = shown.withItems(cards(viewer, shown.items())).toMap();
        Map<String, Long> counts = new LinkedHashMap<>();
        for (JobStatus s : COUNTED) counts.put(s.name(), applied.stream().filter(r -> r.status() == s).count());
        long total = applied.size();
        long responded = applied.stream().filter(r -> r.status() != JobStatus.APPLIED).count();
        out.put("counts", counts);
        // Still in progress (applied, test, interview, offer): the menu's badge shows the same count (UserJobService)
        out.put("active", userJobs.countActiveApplications(viewer));
        out.put("responseRate", total == 0 ? 0 : Math.round(100.0 * responded / total));
        out.put("unlinked", tracker.unlinked(viewer));
        return out;
    }

    /** The cards of one page: the job, its dates and timeline (one query for all timelines, one for all contact counts). */
    private List<Map<String, Object>> cards(Long viewer, List<JobRow> rows) {
        List<Long> jobIds = new ArrayList<>();
        for (JobRow row : rows) jobIds.add(row.job().getId());
        Map<Long, List<ApplicationEvent>> byJob = tracker.timelines(viewer, jobIds);
        List<ApiController.JobView> views = api.views(viewer, rows);
        List<Map<String, Object>> cards = new ArrayList<>();
        Instant now = Instant.now();
        for (int i = 0; i < rows.size(); i++) {
            JobRow row = rows.get(i);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("job", views.get(i));
            m.put("appliedAt", row.appliedAt());
            m.put("statusChangedAt", row.statusChangedAt());
            Instant since = row.appliedAt() != null ? row.appliedAt() : row.job().getFirstSeen();
            m.put("daysSinceApplied", since == null ? null : Duration.between(since, now).toDays());
            m.put("events", byJob.getOrDefault(row.job().getId(), List.of()));
            boolean waiting = row.status() == JobStatus.APPLIED && since != null
                    && Duration.between(since, now).toDays() >= FOLLOW_UP_AFTER_DAYS;
            m.put("followUp", waiting);
            cards.add(m);
        }
        return cards;
    }

    /** A note or step the current user adds to his timeline of a job. The admin does not apply: 403 (ApplicantOnly). */
    @PostMapping("/{jobId}/events")
    public ResponseEntity<ApplicationEvent> addEvent(@PathVariable Long jobId, @RequestBody EventInput in) {
        Long me = ApplicantOnly.applicantId(currentUser);
        ApplicationEvent.Kind kind;
        try {
            kind = ApplicationEvent.Kind.valueOf((in.kind() == null ? "NOTE" : in.kind()).toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().build();
        }
        Optional<ApplicationEvent> e = tracker.addManual(me, jobId, kind, in.text() == null ? "" : in.text());
        return e.map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.notFound().build());
    }
}
