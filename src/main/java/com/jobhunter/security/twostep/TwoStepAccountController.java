package com.jobhunter.security.twostep;

import java.util.List;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.security.CurrentUser;
import com.jobhunter.security.sessions.DeviceService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

/**
 * Account & security -> 2-step verification, for the signed-in user's own account: status, setup (QR code + key,
 * then a code to confirm), turning it off and new recovery codes. Sensitive changes ask for the password again.
 * The key of a setup in progress waits in the session until a code confirms it. Rules: TwoStepService.
 */
@RestController
@RequestMapping("/api/account/two-step")
public class TwoStepAccountController {

    static final String SETUP_KEY = "jobhunter.twoStepSetupKey";
    private static final String HIDDEN = "(hidden)";
    /** For DeviceService.signOutEverywhereElse: no "Keep me signed in" cookie is kept, not even this browser's. */
    private static final String KEEP_NO_COOKIE = null;

    /** password: asked again for every change; code: from the app, or a recovery code (when 2-step is on). */
    public record Confirmation(String password, String code) {
        // Spring MVC's debug logging prints request bodies with toString(): the password never ends up in a log
        @Override
        public String toString() {
            return "Confirmation[password=" + HIDDEN + ", code=" + HIDDEN + "]";
        }
    }

    public record SetupKey(String key, String qrCode) {}

    public record RecoveryCodes(List<String> recoveryCodes) {
        @Override
        public String toString() {
            return "RecoveryCodes[" + HIDDEN + "]";
        }
    }

    private final TwoStepService twoStep;
    private final CurrentUser currentUser;
    private final DeviceService devices;

    public TwoStepAccountController(TwoStepService twoStep, CurrentUser currentUser, DeviceService devices) {
        this.twoStep = twoStep;
        this.currentUser = currentUser;
        this.devices = devices;
    }

    @GetMapping
    public TwoStepService.Status status() {
        return twoStep.status(currentUser.id());
    }

    @PostMapping("/setup")
    public SetupKey startSetup(@RequestBody Confirmation body, HttpServletRequest request) {
        String key = twoStep.startSetup(currentUser.id(), body.password(), body.code());
        request.getSession().setAttribute(SETUP_KEY, key);
        return new SetupKey(Base32.grouped(key), "/api/account/two-step/qr.png");
    }

    /** The picture holds the secret key: never kept by the browser cache. */
    @GetMapping(value = "/qr.png", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> qrCode(HttpServletRequest request) {
        String link = TwoStepService.otpauthLink(currentUser.user().getUsername(), setupKey(request));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(QrCodes.png(link));
    }

    /**
     * 2-step verification is on (or moved to a new phone). The account's logins so far were made without this code,
     * so they end: its other sessions and every "Keep me signed in" cookie, this browser's too (DeviceService, as
     * "Sign out everywhere"). This browser has just typed a right code, so its session stays signed in.
     */
    @PostMapping("/confirm")
    public RecoveryCodes confirmSetup(@RequestBody Confirmation body, HttpServletRequest request) {
        Long userId = currentUser.id();
        List<String> codes = twoStep.confirmSetup(userId, setupKey(request), body.code());
        HttpSession session = request.getSession();
        session.removeAttribute(SETUP_KEY);
        devices.signOutEverywhereElse(userId, session.getId(), KEEP_NO_COOKIE);
        return new RecoveryCodes(codes);
    }

    @PostMapping("/off")
    public TwoStepService.Status turnOff(@RequestBody Confirmation body) {
        twoStep.turnOff(currentUser.id(), body.password(), body.code());
        return twoStep.status(currentUser.id());
    }

    @PostMapping("/recovery-codes")
    public RecoveryCodes newRecoveryCodes(@RequestBody Confirmation body) {
        return new RecoveryCodes(twoStep.newRecoveryCodes(currentUser.id(), body.password(), body.code()));
    }

    private static String setupKey(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        Object key = session == null ? null : session.getAttribute(SETUP_KEY);
        if (key == null) throw new IllegalStateException("Start the setup first");
        return (String) key;
    }
}
