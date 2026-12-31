package com.jobhunter.health;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The admin's Health card (Admin → Overview) and the self-test searches (Admin → Settings). Under /api/admin/**, so
 * SecurityConfig lets only ADMIN users in, and a POST or PUT needs the CSRF token like every change. A refused list
 * of searches gives 400 {"error": "..."} naming the line (admin.AdminErrorHandler).
 */
@RestController
@RequestMapping("/api/admin/health")
public class HealthController {

    /** The box of the settings card, one search per line; empty = the default list. */
    public record SearchesChange(String searches) {}

    private final SelfTestService selfTest;
    private final HealthSearchesService searches;

    public HealthController(SelfTestService selfTest, HealthSearchesService searches) {
        this.selfTest = selfTest;
        this.searches = searches;
    }

    @GetMapping
    public SelfTestService.HealthView get() {
        return selfTest.view();
    }

    /** "Run self-test now": runs every check (a few seconds at most: database reads only) and answers the result. */
    @PostMapping("/run")
    public HealthReport run() {
        return selfTest.runNow();
    }

    @GetMapping("/searches")
    public HealthSearchesService.AdminView searches() {
        return searches.adminView();
    }

    @PutMapping("/searches")
    public HealthSearchesService.AdminView saveSearches(@RequestBody SearchesChange change) {
        return searches.change(change.searches());
    }
}
