package com.jobhunter.security.twostep;

import java.io.IOException;
import java.util.List;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.WebAttributes;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.context.DelegatingSecurityContextRepository;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.stereotype.Component;

import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserDetails;
import com.jobhunter.security.AppUserPrincipal;
import com.jobhunter.security.AppUserService;
import com.jobhunter.security.sessions.ClientInfo;
import com.jobhunter.security.sessions.RevocableRememberMe;
import com.jobhunter.security.sessions.SignInHistory;
import com.jobhunter.security.sessions.SignInResult;
import com.jobhunter.security.sessions.SignedInDevices;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

/**
 * What happens after a right password (or "Continue with Google"). Spring Security calls onAuthenticationSuccess:
 * - no 2-step verification: the sign-in is complete, the dashboard opens;
 * - 2-step verification on (and this browser is not trusted): NOT signed in yet. The login waits in the session
 *   (PendingSignIn) and /login/two-step asks for the code; only the right code finishes the sign-in;
 * - an admin without 2-step verification: NOT signed in either, until he has set it up on that same page
 *   (2-step verification is required for admins).
 * Either way the sign-in history gets a line, and "Keep me signed in" makes its token only when the sign-in is
 * complete. A complete sign-in is listed in Devices at once (SignedInDevices), so "Sign out everywhere" also ends
 * a session that never sends another request. Used by SecurityConfig (password form and Google) and
 * TwoStepSignInController.
 */
@Component
public class SignInSteps implements AuthenticationSuccessHandler {

    public static final String TWO_STEP_PAGE = "/login/two-step";
    static final String HOME = "/";

    /** Where Spring Security keeps the login: the session, and the request for the rest of this request. */
    private final SecurityContextRepository contextRepository = new DelegatingSecurityContextRepository(
            new RequestAttributeSecurityContextRepository(), new HttpSessionSecurityContextRepository());
    private final AppUserService users;
    private final TwoStepService twoStep;
    private final TrustedBrowsers trustedBrowsers;
    private final RevocableRememberMe rememberMe;
    private final SignInHistory history;
    private final SignedInDevices devices;

    public SignInSteps(AppUserService users, TwoStepService twoStep, TrustedBrowsers trustedBrowsers,
                       RevocableRememberMe rememberMe, SignInHistory history, SignedInDevices devices) {
        this.users = users;
        this.twoStep = twoStep;
        this.trustedBrowsers = trustedBrowsers;
        this.rememberMe = rememberMe;
        this.history = history;
        this.devices = devices;
    }

    // ------------------------------------------------------------------ right after the password or Google

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response,
                                        Authentication authentication) throws IOException {
        clearLoginError(request);
        AppUser user = accountOf(authentication);
        boolean google = !(authentication.getPrincipal() instanceof AppUserDetails);
        boolean keepSignedIn = !google && rememberMe.isRequestedIn(request);
        boolean needsCode = user != null && TwoStepService.isOn(user) && !trustedBrowsers.isTrusted(user.getId(), request);
        boolean needsSetup = user != null && TwoStepService.mustSetUp(user);
        if (needsCode || needsSetup) {
            waitForSecondStep(new PendingSignIn(user.getId(), authentication, keepSignedIn, google, needsSetup), request, response);
            response.sendRedirect(request.getContextPath() + TWO_STEP_PAGE);
            return;
        }
        finish(authentication, keepSignedIn, google ? SignInResult.GOOGLE : SignInResult.SUCCESS, request, response);
        response.sendRedirect(request.getContextPath() + HOME);
    }

    /** Spring has already put the login into the session: it is taken out again until the second step is done. */
    private void waitForSecondStep(PendingSignIn pending, HttpServletRequest request, HttpServletResponse response) {
        SecurityContextHolder.clearContext();
        contextRepository.saveContext(SecurityContextHolder.createEmptyContext(), request, response);
        pending.saveIn(request);
    }

    // ------------------------------------------------------------------ the 2-step page

    /** The sign-in waiting for its second step, or a 401 refusal that sends the page back to the password. */
    PendingSignIn pending(HttpServletRequest request) {
        PendingSignIn pending = PendingSignIn.of(request);
        if (pending == null) throw refused(401, "Your sign-in has expired or was not started: sign in with your password again");
        return pending;
    }

    /**
     * Checks the code; the right one finishes the sign-in. Wrong codes count for the whole account, here and on
     * Account & security together (TwoStepService): after too many, even the right code is refused for a while.
     */
    void checkCode(String code, boolean trustThisBrowser, HttpServletRequest request, HttpServletResponse response) {
        PendingSignIn pending = pending(request);
        if (pending.isSetupRequired()) throw refused(400, "Set up 2-step verification first", null);
        TwoStepService.CodeCheck check = twoStep.checkCode(pending.userId(), code);
        if (check == TwoStepService.CodeCheck.TOO_MANY_WRONG_CODES) {
            PendingSignIn.forget(request);
            throw refused(401, "Too many wrong codes for this account: wait " + TwoStepService.WRONG_CODE_WINDOW.toMinutes()
                    + " minutes, then sign in again");
        }
        if (!check.isRight()) {
            countWrongCode(pending, request);
            return;
        }
        SignInResult result = check == TwoStepService.CodeCheck.RECOVERY_CODE ? SignInResult.RECOVERY_CODE
                : pending.isGoogle() ? SignInResult.GOOGLE : SignInResult.SUCCESS;
        completeSignIn(pending, result, trustThisBrowser, request, response);
    }

    /** The admin's setup during sign-in: a new key, kept in the waiting sign-in until it is confirmed. */
    String startSetup(HttpServletRequest request) {
        PendingSignIn pending = pending(request);
        if (!pending.isSetupRequired()) throw refused(400, "2-step verification is already set up", null);
        pending.setSetupKey(twoStep.newSecretKey());
        pending.saveIn(request);
        return pending.setupKey();
    }

    /** The QR code of the setup key: the otpauth:// link with the account name. */
    byte[] setupQrCode(HttpServletRequest request) {
        PendingSignIn pending = pending(request);
        if (pending.setupKey() == null) throw refused(400, "Start the setup first", null);
        String username = users.findById(pending.userId()).map(AppUser::getUsername).orElse("");
        return QrCodes.png(TwoStepService.otpauthLink(username, pending.setupKey()));
    }

    /** The first code from the app turns 2-step on and finishes the sign-in; the recovery codes are shown once. */
    List<String> confirmSetup(String code, HttpServletRequest request, HttpServletResponse response) {
        PendingSignIn pending = pending(request);
        if (pending.setupKey() == null) throw refused(400, "Start the setup first", null);
        List<String> recoveryCodes = twoStep.confirmSetup(pending.userId(), pending.setupKey(), code);
        completeSignIn(pending, pending.isGoogle() ? SignInResult.GOOGLE : SignInResult.SUCCESS, false, request, response);
        return recoveryCodes;
    }

    /** "Use another account": the waiting sign-in is dropped. */
    void cancel(HttpServletRequest request) {
        PendingSignIn.forget(request);
    }

    // ------------------------------------------------------------------ helpers

    /** This sign-in's own limit (the history and the security log already have the wrong code: TwoStepService). */
    private void countWrongCode(PendingSignIn pending, HttpServletRequest request) {
        boolean lastTry = pending.countWrongCode();
        if (lastTry) {
            PendingSignIn.forget(request);
            throw refused(401, PendingSignIn.MAX_WRONG_CODES + " wrong codes: sign in with your password again");
        }
        pending.saveIn(request);
        throw refused(400, TwoStepService.WRONG_CODE, pending.attemptsLeft());
    }

    /** The waiting login becomes the session's login, with a new session id (as Spring does at every sign-in). */
    private void completeSignIn(PendingSignIn pending, SignInResult result, boolean trustThisBrowser,
                                HttpServletRequest request, HttpServletResponse response) {
        PendingSignIn.forget(request);
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(pending.authentication());
        SecurityContextHolder.setContext(context);
        request.changeSessionId();
        contextRepository.saveContext(context, request, response);
        if (trustThisBrowser) trustedBrowsers.trust(pending.userId(), request, response);
        finish(pending.authentication(), pending.keepSignedIn(), result, request, response);
    }

    private void finish(Authentication authentication, boolean keepSignedIn, SignInResult result,
                        HttpServletRequest request, HttpServletResponse response) {
        if (keepSignedIn) rememberMe.rememberThisBrowser(request, response, authentication);
        // In Devices from now on (with its "Keep me signed in" series), even if this browser never sends another request
        if (authentication.getPrincipal() instanceof AppUserPrincipal principal) devices.registerSignIn(request, principal);
        AppUser user = accountOf(authentication);
        if (user != null) history.record(user.getId(), result, ClientInfo.of(request));
    }

    private AppUser accountOf(Authentication authentication) {
        if (!(authentication.getPrincipal() instanceof AppUserPrincipal principal)) return null;
        return users.findById(principal.appUserId()).orElse(null);
    }

    /** Like Spring's own success handler: an error message from an earlier failed try is no longer needed. */
    private static void clearLoginError(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null) session.removeAttribute(WebAttributes.AUTHENTICATION_EXCEPTION);
    }

    private static SignInStepRefused refused(int status, String message) {
        return new SignInStepRefused(status, message, null);
    }

    private static SignInStepRefused refused(int status, String message, Integer attemptsLeft) {
        return new SignInStepRefused(status, message, attemptsLeft);
    }
}
