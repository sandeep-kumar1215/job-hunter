package com.jobhunter.security.sessions;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.search.PageResult;
import com.jobhunter.security.CurrentUser;

/**
 * Admin -> Security: the security log (one page at a time, with filters), and "Sign out everywhere" for an account.
 * Only admins get here: SecurityConfig limits /api/admin/** to the ADMIN role.
 */
@RestController
public class SecurityLogController {

    private final SecurityEvents securityEvents;
    private final DeviceService devices;
    private final CurrentUser currentUser;

    public SecurityLogController(SecurityEvents securityEvents, DeviceService devices, CurrentUser currentUser) {
        this.securityEvents = securityEvents;
        this.devices = devices;
        this.currentUser = currentUser;
    }

    /** type: one of /api/admin/security-log/types; user: part of a username; from / to: days (yyyy-mm-dd). */
    @GetMapping("/api/admin/security-log")
    public PageResult<SecurityEvents.EventView> log(
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String user,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "" + PageResult.DEFAULT_SIZE) int size) {
        SecurityEvents.Filter filter = new SecurityEvents.Filter(parseType(type), user, from, to);
        return securityEvents.search(filter, page, size);
    }

    /** The kinds of events, for the page's filter. */
    @GetMapping("/api/admin/security-log/types")
    public List<SecurityEventType> types() {
        return List.of(SecurityEventType.values());
    }

    /** Ends every session, "Keep me signed in" cookie and trusted browser of the account. */
    @PostMapping("/api/admin/users/{id}/sign-out-everywhere")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void signOutEverywhere(@PathVariable Long id) {
        devices.signOutEverywhere(id);
        securityEvents.record(SecurityEventType.SIGNED_OUT_EVERYWHERE, id, currentUser.id(),
                "The admin signed this account out everywhere", ClientInfo.current());
    }

    private static SecurityEventType parseType(String type) {
        if (type == null || type.isBlank()) return null;
        try {
            return SecurityEventType.valueOf(type.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unknown event type \"" + type + "\": see /api/admin/security-log/types");
        }
    }
}
