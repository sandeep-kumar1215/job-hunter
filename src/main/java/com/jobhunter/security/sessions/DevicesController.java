package com.jobhunter.security.sessions;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.security.CurrentUser;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

/**
 * Account & security for the signed-in user: his devices (sign out one, or every other one), his last 20 sign-ins,
 * and "Last sign-in: ..." for the header. Always his own account (CurrentUser); any signed-in user may call these.
 */
@RestController
@RequestMapping("/api/account")
public class DevicesController {

    public record SignInView(Instant time, String result, boolean success, String device, String address) {
        static SignInView of(SignInEvent event) {
            return new SignInView(event.getOccurredAt(), event.getResult().name(), event.getResult().isSuccess(),
                    event.getDevice(), event.getAddress());
        }
    }

    /** show: true once per session, right after the sign-in; the header then says "Last sign-in: <time> on <device>". */
    public record LastSignIn(boolean show, Instant time, String device, String address) {}

    /** The session remembers that the header has shown "Last sign-in" already. */
    static final String LAST_SIGN_IN_SHOWN = "jobhunter.lastSignInShown";

    private final DeviceService devices;
    private final SignInHistory history;
    private final SecurityEvents securityEvents;
    private final CurrentUser currentUser;

    public DevicesController(DeviceService devices, SignInHistory history, SecurityEvents securityEvents,
                             CurrentUser currentUser) {
        this.devices = devices;
        this.history = history;
        this.securityEvents = securityEvents;
        this.currentUser = currentUser;
    }

    @GetMapping("/devices")
    public List<DeviceService.DeviceView> devices(HttpServletRequest request) {
        return devices.devicesOf(currentUser.id(), currentSessionId(request), currentSeries(request));
    }

    @PostMapping("/devices/{deviceId}/sign-out")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void signOutDevice(@PathVariable String deviceId) {
        Long userId = currentUser.id();
        devices.signOutDevice(userId, deviceId);
        securityEvents.record(SecurityEventType.DEVICE_SIGNED_OUT, userId, "One device was signed out by the user");
    }

    /** Every other device; this browser stays signed in. */
    @PostMapping("/devices/sign-out-everywhere")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void signOutEverywhereElse(HttpServletRequest request) {
        Long userId = currentUser.id();
        devices.signOutEverywhereElse(userId, currentSessionId(request), currentSeries(request));
        securityEvents.record(SecurityEventType.SIGNED_OUT_EVERYWHERE, userId, "The user signed out every other device");
    }

    @GetMapping("/sign-ins")
    public List<SignInView> signIns() {
        List<SignInView> views = new ArrayList<>();
        for (SignInEvent event : history.latest(currentUser.id())) views.add(SignInView.of(event));
        return views;
    }

    @GetMapping("/last-sign-in")
    public LastSignIn lastSignIn(HttpServletRequest request) {
        HttpSession session = request.getSession();
        boolean shownAlready = session.getAttribute(LAST_SIGN_IN_SHOWN) != null;
        Optional<SignInEvent> previous = history.previousSuccess(currentUser.id());
        session.setAttribute(LAST_SIGN_IN_SHOWN, Boolean.TRUE);
        if (previous.isEmpty()) return new LastSignIn(false, null, null, null);
        SignInEvent event = previous.get();
        return new LastSignIn(!shownAlready, event.getOccurredAt(), event.getDevice(), event.getAddress());
    }

    private static String currentSessionId(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        return session == null ? null : session.getId();
    }

    private static String currentSeries(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        return session == null ? null : (String) session.getAttribute(RevocableRememberMe.SERIES_ATTRIBUTE);
    }
}
