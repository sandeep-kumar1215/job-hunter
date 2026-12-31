package com.jobhunter.security.sessions;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserPrincipal;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.twostep.TrustedBrowser;
import com.jobhunter.security.twostep.TrustedBrowserRepository;

/**
 * Account & security -> Devices: where an account is signed in, and signing devices out.
 * Three kinds of device: a signed-in session (SignedInDevices), a "Keep me signed in" cookie (persistent_logins)
 * and a browser trusted to skip the 2-step code (trusted_browser). The page gets public ids only, never a
 * session id or a token. A password change already ends the other sessions and tokens (password version), so they
 * are not listed any more.
 */
@Service
public class DeviceService {

    public static final String SESSION = "SESSION";
    public static final String KEEP_SIGNED_IN = "KEEP_SIGNED_IN";
    public static final String TRUSTED_BROWSER = "TRUSTED_BROWSER";
    private static final int PUBLIC_ID_LENGTH = 16;

    /** One row of the Devices list. thisDevice: the browser that asks. */
    public record DeviceView(String id, String kind, String device, String address, Instant since,
                             Instant lastActive, boolean thisDevice) {}

    private final SignedInDevices sessions;
    private final RememberMeTokenRepository tokens;
    private final TrustedBrowserRepository trustedBrowsers;
    private final AppUserRepository users;

    public DeviceService(SignedInDevices sessions, RememberMeTokenRepository tokens,
                         TrustedBrowserRepository trustedBrowsers, AppUserRepository users) {
        this.sessions = sessions;
        this.tokens = tokens;
        this.trustedBrowsers = trustedBrowsers;
        this.users = users;
    }

    /** currentSessionId / currentSeries: this browser's session and "Keep me signed in" series (may be null). */
    public List<DeviceView> devicesOf(Long userId, String currentSessionId, String currentSeries) {
        AppUser user = users.findById(userId).orElseThrow(() -> new NoSuchElementException("No user with id " + userId));
        List<DeviceView> list = new ArrayList<>();
        for (SignedInDevices.SignedInSession signedIn : sessions.sessionsOf(userId)) {
            AppUserPrincipal login = (AppUserPrincipal) signedIn.session().getPrincipal();
            if (login.passwordVersion() != user.getPasswordVersion()) continue;     // ended by a password change
            DeviceInfo device = signedIn.device();
            list.add(new DeviceView(SESSION + "-" + device.deviceId(), SESSION, device.client().device(),
                    device.client().address(), device.signedInAt(), signedIn.session().getLastRequest().toInstant(),
                    signedIn.session().getSessionId().equals(currentSessionId)));
        }
        for (RememberMeToken token : tokens.findByUserIdOrderByLastUsedDesc(userId)) {
            if (token.getPasswordVersion() != user.getPasswordVersion()) continue;
            list.add(new DeviceView(publicIdOf(token), KEEP_SIGNED_IN, token.getDevice(), token.getAddress(),
                    token.getCreatedAt(), token.getLastUsed(), token.getSeries().equals(currentSeries)));
        }
        for (TrustedBrowser browser : trustedBrowsers.findByUserIdOrderByCreatedAtDesc(userId)) {
            if (browser.getExpiresAt().isBefore(Instant.now())) continue;
            list.add(new DeviceView(TRUSTED_BROWSER + "-" + browser.getId(), TRUSTED_BROWSER, browser.getDevice(),
                    null, browser.getCreatedAt(), null, false));
        }
        return list;
    }

    /** "Sign out" on one row. Signing out a session also ends its "Keep me signed in" cookie, or it would come back. */
    @Transactional
    public void signOutDevice(Long userId, String deviceId) {
        if (deviceId != null && deviceId.startsWith(SESSION + "-")) {
            signOutSession(userId, deviceId.substring(SESSION.length() + 1));
        } else if (deviceId != null && deviceId.startsWith(KEEP_SIGNED_IN + "-")) {
            RememberMeToken token = tokenWithPublicId(userId, deviceId);
            tokens.delete(token);
            signOutSessionsOfSeries(userId, token.getSeries());
        } else if (deviceId != null && deviceId.startsWith(TRUSTED_BROWSER + "-")) {
            forgetTrustedBrowser(userId, deviceId.substring(TRUSTED_BROWSER.length() + 1));
        } else {
            throw notFound();
        }
    }

    /**
     * "Sign out everywhere" on Account & security: every other session and "Keep me signed in" cookie ends, and
     * every browser has to type the 2-step code again. This browser stays signed in.
     */
    @Transactional
    public void signOutEverywhereElse(Long userId, String currentSessionId, String currentSeries) {
        sessions.signOutAll(userId, currentSessionId);
        for (RememberMeToken token : tokens.findByUserIdOrderByLastUsedDesc(userId)) {
            if (!token.getSeries().equals(currentSeries)) tokens.delete(token);
        }
        trustedBrowsers.deleteByUserId(userId);
    }

    /** Everything ends, this browser included: the admin's "Sign out everywhere", or a stolen cookie. */
    @Transactional
    public void signOutEverywhere(Long userId) {
        sessions.signOutAll(userId, null);
        tokens.deleteByUserId(userId);
        trustedBrowsers.deleteByUserId(userId);
    }

    private void signOutSession(Long userId, String publicId) {
        for (SignedInDevices.SignedInSession signedIn : sessions.sessionsOf(userId)) {
            DeviceInfo device = signedIn.device();
            if (!device.deviceId().equals(publicId)) continue;
            sessions.signOut(signedIn.session().getSessionId());
            if (device.rememberMeSeries() != null) tokens.deleteById(device.rememberMeSeries());
            return;
        }
        throw notFound();
    }

    private void signOutSessionsOfSeries(Long userId, String series) {
        for (SignedInDevices.SignedInSession signedIn : sessions.sessionsOf(userId)) {
            if (Objects.equals(signedIn.device().rememberMeSeries(), series)) {
                sessions.signOut(signedIn.session().getSessionId());
            }
        }
    }

    private void forgetTrustedBrowser(Long userId, String id) {
        for (TrustedBrowser browser : trustedBrowsers.findByUserIdOrderByCreatedAtDesc(userId)) {
            if (String.valueOf(browser.getId()).equals(id)) {
                trustedBrowsers.delete(browser);
                return;
            }
        }
        throw notFound();
    }

    private RememberMeToken tokenWithPublicId(Long userId, String deviceId) {
        for (RememberMeToken token : tokens.findByUserIdOrderByLastUsedDesc(userId)) {
            if (publicIdOf(token).equals(deviceId)) return token;
        }
        throw notFound();
    }

    /** The series is half of the cookie, so the page gets a hash of it instead. */
    private static String publicIdOf(RememberMeToken token) {
        return KEEP_SIGNED_IN + "-" + Hashes.sha256Hex(token.getSeries()).substring(0, PUBLIC_ID_LENGTH);
    }

    private static NoSuchElementException notFound() {
        return new NoSuchElementException("This device is not signed in any more: reload the page");
    }
}
