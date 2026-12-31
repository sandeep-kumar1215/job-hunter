package com.jobhunter.web;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.model.MailAccount;
import com.jobhunter.security.CurrentUser;
import com.jobhunter.service.MailAccountService;
import com.jobhunter.service.RefreshService;
import com.jobhunter.util.RefusalLog;
import com.jobhunter.util.SecretMask;

import jakarta.servlet.http.HttpServletRequest;

/** Mailboxes (Mailboxes tab, admin only). Passwords go in, never come out. */
@RestController
@RequestMapping("/api/mail")
public class MailController {

    private final MailAccountService mail;
    private final RefreshService refresh;
    private final CurrentUser currentUser;

    public MailController(MailAccountService mail, RefreshService refresh, CurrentUser currentUser) {
        this.mail = mail;
        this.refresh = refresh;
        this.currentUser = currentUser;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e, HttpServletRequest request) {
        String message = e.getMessage() == null ? "Invalid request" : e.getMessage();
        RefusalLog.write(request, HttpStatus.BAD_REQUEST, message);
        return ResponseEntity.badRequest().body(Map.of("error", message));
    }

    @GetMapping("/presets")
    public List<MailAccountService.Preset> presets() {
        return new ArrayList<>(MailAccountService.PRESETS.values());
    }

    @GetMapping("/accounts")
    public List<Map<String, Object>> accounts() {
        return mail.list().stream().map(MailController::view).toList();
    }

    static Map<String, Object> view(MailAccount a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", a.getId());
        m.put("label", a.getLabel());
        m.put("provider", a.getProvider());
        m.put("host", a.getHost());
        m.put("port", a.getPort());
        m.put("username", a.getUsername());
        m.put("hasPassword", a.getPasswordEnc() != null);
        m.put("folders", a.getFolders());
        m.put("firstSyncDays", a.getFirstSyncDays());
        m.put("enabled", a.isEnabled());
        m.put("trackApplications", a.isTrackApplications());
        m.put("readAlerts", a.isReadAlerts());
        m.put("ownerUserId", a.getOwnerUserId());
        m.put("lastChecked", a.getLastChecked());
        m.put("lastMessages", a.getLastMessages());
        m.put("lastAlertJobs", a.getLastAlertJobs());
        m.put("lastStatusEvents", a.getLastStatusEvents());
        m.put("lastError", SecretMask.mask(a.getLastError()));   // also errors saved before masking existed
        return m;
    }

    /** A new mailbox: its application e-mails update the applications of the admin who adds it. */
    @PostMapping("/accounts")
    public Map<String, Object> create(@RequestBody MailAccountService.AccountInput in) {
        MailAccount a = mail.create(currentUser.id(), in);
        Map<String, Object> out = new LinkedHashMap<>(view(a));
        out.put("test", mail.test(a.getId()));
        return out;
    }

    @PatchMapping("/accounts/{id}")
    public ResponseEntity<Map<String, Object>> update(@PathVariable Long id, @RequestBody MailAccountService.AccountInput in) {
        Optional<MailAccount> a = mail.update(id, in);
        return a.map(x -> ResponseEntity.ok(view(x))).orElseGet(() -> ResponseEntity.notFound().build());
    }

    @DeleteMapping("/accounts/{id}")
    public ResponseEntity<Map<String, Object>> delete(@PathVariable Long id) {
        return mail.delete(id) ? ResponseEntity.ok(Map.of("deleted", id)) : ResponseEntity.notFound().build();
    }

    @PostMapping("/accounts/{id}/test")
    public MailAccountService.TestResult test(@PathVariable Long id) {
        return mail.test(id);
    }

    @PostMapping("/accounts/{id}/rescan")
    public ResponseEntity<Map<String, Object>> rescan(@PathVariable Long id) {
        return mail.rescan(id) ? ResponseEntity.ok(Map.of("rescan", id, "at", Instant.now())) : ResponseEntity.notFound().build();
    }

    /** Checks all mailboxes now (in the background). */
    @PostMapping("/check")
    public Map<String, Object> check() {
        boolean started = refresh.start(Set.of("email-alerts"));
        return Map.of("started", started, "running", refresh.running());
    }
}
