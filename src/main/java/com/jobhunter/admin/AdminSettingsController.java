package com.jobhunter.admin;

import java.time.Instant;
import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.service.RefreshService;

/**
 * The admin's Settings: the refresh schedule, the search backlog numbers, the closed-job numbers and the sign-up
 * mode. Under /api/admin/**, so SecurityConfig lets only ADMIN users in. Errors: AdminErrorHandler.
 */
@RestController
@RequestMapping("/api/admin/settings")
public class AdminSettingsController {

    /** How many upcoming refreshes the page lists. */
    private static final int NEXT_RUNS_SHOWN = 3;

    /**
     * @param nextRuns the next start times of the schedule; empty when it is off
     * @param backlogEveryMinutes the light backlog search runs every this many minutes (while the schedule is on)
     * @param backlogPerRun and explores this many searches of the backlog each time
     * @param nextBacklogSearch when the next light backlog search starts; null when none is planned (schedule off)
     * @param signUpMode who may create an account: APPROVAL, OPEN_WITH_EMAIL, INVITE_ONLY or CLOSED (SignUpMode)
     * @param closeAfterMissingReads a company-board job closes after this many complete reads in a row without it
     * @param closeNotSeenDays any other job closes when no source has listed it for this many days
     * @param deleteClosedAfterDays a closed job nobody keeps is deleted this many days after it closed; 0 = never
     */
    public record SettingsView(String refreshCron, String refreshCronText, List<Instant> nextRuns, int backlogPerRefresh,
                               int backlogMinResults, int backlogEveryMinutes, int backlogPerRun,
                               Instant nextBacklogSearch, String signUpMode, int closeAfterMissingReads,
                               int closeNotSeenDays, int deleteClosedAfterDays) {}

    /** The body of PUT /api/admin/settings/sign-up-mode. */
    public record SignUpModeChange(String signUpMode) {}

    private final AdminSettings settings;
    private final RefreshService refresh;

    public AdminSettingsController(AdminSettings settings, RefreshService refresh) {
        this.settings = settings;
        this.refresh = refresh;
    }

    @GetMapping
    public SettingsView get() {
        return view();
    }

    /**
     * Saves the settings (a field left out keeps its value). A new schedule, and a new pace of the backlog search,
     * applies at once: no restart needed.
     */
    @PutMapping
    public SettingsView update(@RequestBody AdminSettings.Change change) {
        settings.change(change);
        refresh.reschedule();
        return view();
    }

    /** Who may create an account; applies to the next sign-up at once. */
    @PutMapping("/sign-up-mode")
    public SettingsView changeSignUpMode(@RequestBody SignUpModeChange change) {
        settings.changeSignUpMode(change.signUpMode());
        return view();
    }

    /** When a job counts as closed and when a closed job is deleted (a field left out keeps its value). */
    @PutMapping("/closed-jobs")
    public SettingsView changeClosedJobs(@RequestBody AdminSettings.ClosedJobsChange change) {
        settings.changeClosedJobs(change);
        return view();
    }

    private SettingsView view() {
        String cron = settings.refreshCron();
        return new SettingsView(cron, CronText.describe(cron), settings.nextRefreshes(NEXT_RUNS_SHOWN),
                settings.backlogPerRefresh(), settings.backlogMinResults(), settings.backlogEveryMinutes(),
                settings.backlogPerRun(), refresh.nextBacklogSearch(), settings.signUpMode().name(),
                settings.closeAfterMissingReads(), settings.closeNotSeenDays(), settings.deleteClosedAfterDays());
    }
}
