package com.jobhunter.security.sessions;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.security.core.session.AbstractSessionEvent;
import org.springframework.security.core.session.SessionIdChangedEvent;
import org.springframework.security.core.session.SessionInformation;
import org.springframework.security.core.session.SessionRegistryImpl;
import org.springframework.stereotype.Component;

import com.jobhunter.security.AppUserPrincipal;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

/**
 * The signed-in sessions of all accounts, for Account & security -> Devices and for "Sign out" per device.
 * It is Spring Security's SessionRegistry (who owns which session, when it was last used, "expired" marks);
 * HttpSessionEventPublisher (SessionsConfig) tells it when a session ends or gets a new id. This class adds the
 * browser and address of each session (DeviceInfo).
 * A session is listed the moment its sign-in is complete (SignInSteps, SessionLogin): "Sign out everywhere" walks
 * this list, so a session that signed in and then stayed quiet must be on it too. DeviceSessionFilter adds the
 * logins it sees first (a "Keep me signed in" cookie), keeps "last active" up to date and ends expired sessions.
 * In memory only, like the sessions themselves: a restart signs everybody out anyway.
 */
@Component
public class SignedInDevices extends SessionRegistryImpl {

    /** One signed-in session of an account. */
    public record SignedInSession(SessionInformation session, DeviceInfo device) {}

    private final Map<String, DeviceInfo> devices = new ConcurrentHashMap<>();

    /** A new sign-in in this browser (its session is already signed in): listed with new device details. */
    public void registerSignIn(HttpServletRequest request, AppUserPrincipal principal) {
        HttpSession session = request.getSession(false);
        if (session != null) register(session.getId(), principal, newDevice(request, session));
    }

    /** The same browser's login renewed (a password change): it keeps its device details, the login is new. */
    public void registerRenewedLogin(HttpServletRequest request, AppUserPrincipal principal) {
        HttpSession session = request.getSession(false);
        if (session == null) return;
        DeviceInfo known = devices.get(session.getId());
        register(session.getId(), principal, known != null ? known : newDevice(request, session));
    }

    /** The account's sessions that have not been signed out, the most recently used first. */
    public List<SignedInSession> sessionsOf(Long userId) {
        List<SignedInSession> found = new ArrayList<>();
        for (Object principal : getAllPrincipals()) {
            if (!(principal instanceof AppUserPrincipal owner) || !owner.appUserId().equals(userId)) continue;
            for (SessionInformation session : getAllSessions(principal, false)) {
                DeviceInfo device = devices.get(session.getSessionId());
                if (device != null) found.add(new SignedInSession(session, device));
            }
        }
        found.sort((a, b) -> b.session().getLastRequest().compareTo(a.session().getLastRequest()));
        return found;
    }

    /** Marks the session as signed out; DeviceSessionFilter ends it at its next request. */
    public void signOut(String sessionId) {
        SessionInformation session = getSessionInformation(sessionId);
        if (session != null) session.expireNow();
    }

    /** Every session of the account except keepSessionId (null = all of them). */
    public void signOutAll(Long userId, String keepSessionId) {
        for (SignedInSession signedIn : sessionsOf(userId)) {
            String sessionId = signedIn.session().getSessionId();
            if (!sessionId.equals(keepSessionId)) signOut(sessionId);
        }
    }

    @Override
    public void removeSessionInformation(String sessionId) {
        super.removeSessionInformation(sessionId);
        devices.remove(sessionId);
    }

    /** A new session id (at sign-in or a password change) keeps the device details of the old one. */
    @Override
    public void onApplicationEvent(AbstractSessionEvent event) {
        DeviceInfo moved = event instanceof SessionIdChangedEvent change ? devices.get(change.getOldSessionId()) : null;
        super.onApplicationEvent(event);
        if (moved != null) devices.put(((SessionIdChangedEvent) event).getNewSessionId(), moved);
    }

    private void register(String sessionId, AppUserPrincipal principal, DeviceInfo device) {
        registerNewSession(sessionId, principal);
        devices.put(sessionId, device);
    }

    /** The browser and address of this request, a new public id, and the session's "Keep me signed in" series. */
    private static DeviceInfo newDevice(HttpServletRequest request, HttpSession session) {
        String rememberMeSeries = (String) session.getAttribute(RevocableRememberMe.SERIES_ATTRIBUTE);
        return new DeviceInfo(UUID.randomUUID().toString(), ClientInfo.of(request), Instant.now(), rememberMeSeries);
    }
}
