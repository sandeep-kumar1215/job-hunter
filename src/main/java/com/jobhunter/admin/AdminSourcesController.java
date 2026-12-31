package com.jobhunter.admin;

import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.service.RefreshService;
import com.jobhunter.service.SourceSwitches;
import com.jobhunter.source.JobSource;

/**
 * Admin → Sources → All sources: the On/Off switch of every job source (SourceSwitches). What each source did last
 * time (when, how many jobs, its error) still comes from GET /api/status. Under /api/admin/**, so SecurityConfig lets
 * only ADMIN users in, and a change needs the CSRF token like every other change. Errors: AdminErrorHandler.
 */
@RestController
@RequestMapping("/api/admin/sources")
public class AdminSourcesController {

    private static final Logger log = LoggerFactory.getLogger(AdminSourcesController.class);

    /**
     * One source and its switch.
     *
     * @param enabled   false when the admin has switched it off: it is then not read at all
     * @param termsNote what the source's terms ask of the admin (JobSource.termsNote); "" when nothing
     */
    public record SourceSwitchView(String name, String description, boolean enabled, String termsNote) {}

    /** The body of PUT /api/admin/sources/{name}/enabled: {"enabled": true} or {"enabled": false}. */
    public record EnabledChange(Boolean enabled) {}

    private final RefreshService refresh;
    private final SourceSwitches switches;

    public AdminSourcesController(RefreshService refresh, SourceSwitches switches) {
        this.refresh = refresh;
        this.switches = switches;
    }

    /** Every source, in the order the refresh reads them, the switched-off ones included. */
    @GetMapping
    public List<SourceSwitchView> list() {
        return refresh.sources().stream().map(this::view).toList();
    }

    /** Switches one source on or off; the next refresh follows at once. 404 when no source has this name. */
    @PutMapping("/{name}/enabled")
    public ResponseEntity<SourceSwitchView> setEnabled(@PathVariable String name, @RequestBody EnabledChange change) {
        Optional<JobSource> source = refresh.sources().stream().filter(s -> s.name().equals(name)).findFirst();
        if (source.isEmpty()) return ResponseEntity.notFound().build();
        if (change.enabled() == null) throw new IllegalArgumentException("Send {\"enabled\": true} or {\"enabled\": false}");
        switches.set(name, change.enabled());
        log.info("The admin switched the source {} {}", name, change.enabled() ? "on" : "off");
        return ResponseEntity.ok(view(source.get()));
    }

    private SourceSwitchView view(JobSource s) {
        return new SourceSwitchView(s.name(), s.description(), switches.isOn(s.name()), s.termsNote());
    }
}
