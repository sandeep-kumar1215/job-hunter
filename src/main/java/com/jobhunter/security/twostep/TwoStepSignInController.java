package com.jobhunter.security.twostep;

import java.util.List;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * The 2-step step of signing in (/login/two-step calls these): the code after the password, or the admin's
 * required setup. Public addresses (SecurityConfig), because nobody is signed in yet; the sign-in waiting in this
 * browser's session (PendingSignIn) is the proof that the password was right. The rules live in SignInSteps.
 */
@RestController
@RequestMapping(TwoStepSignInController.BASE)
public class TwoStepSignInController {

    static final String BASE = "/api/sign-in/two-step";
    /** What SecurityConfig opens to everybody for this step: the page, its script and these calls. */
    public static final String[] PUBLIC_ADDRESSES = {
            SignInSteps.TWO_STEP_PAGE, "/two-step.html", "/two-step.js", "/two-step.css", BASE, BASE + "/**"};

    /** step: CODE (type the code) or SETUP (an admin sets up 2-step verification first). */
    public record StepView(String step, String displayName, int attemptsLeft) {}

    /** trustThisBrowser: optional (null = no). */
    public record CodeRequest(String code, Boolean trustThisBrowser) {}

    public record SetupCode(String code) {}

    public record SignedIn(String next) {}

    /** key: to type into the app by hand; qrCode: the address of the QR picture. */
    public record SetupKey(String key, String qrCode) {}

    public record SetupDone(List<String> recoveryCodes, String next) {}

    public record Refusal(String error, Integer attemptsLeft) {}

    private final SignInSteps steps;
    private final AppUserService users;

    public TwoStepSignInController(SignInSteps steps, AppUserService users) {
        this.steps = steps;
        this.users = users;
    }

    @GetMapping
    public StepView step(HttpServletRequest request) {
        PendingSignIn pending = steps.pending(request);
        String name = users.findById(pending.userId()).map(AppUser::getDisplayName).orElse("");
        return new StepView(pending.isSetupRequired() ? "SETUP" : "CODE", name, pending.attemptsLeft());
    }

    @PostMapping
    public SignedIn checkCode(@RequestBody CodeRequest body, HttpServletRequest request, HttpServletResponse response) {
        steps.checkCode(body.code(), Boolean.TRUE.equals(body.trustThisBrowser()), request, response);
        return new SignedIn(SignInSteps.HOME);
    }

    @PostMapping("/setup")
    public SetupKey startSetup(HttpServletRequest request) {
        return new SetupKey(Base32.grouped(steps.startSetup(request)), BASE + "/qr.png");
    }

    /** The picture holds the secret key: never kept by the browser cache. */
    @GetMapping(value = "/qr.png", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> qrCode(HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(steps.setupQrCode(request));
    }

    @PostMapping("/setup/confirm")
    public SetupDone confirmSetup(@RequestBody SetupCode body, HttpServletRequest request, HttpServletResponse response) {
        return new SetupDone(steps.confirmSetup(body.code(), request, response), SignInSteps.HOME);
    }

    @PostMapping("/cancel")
    public SignedIn cancel(HttpServletRequest request) {
        steps.cancel(request);
        return new SignedIn("/login");
    }

    @ExceptionHandler(SignInStepRefused.class)
    public ResponseEntity<Refusal> refused(SignInStepRefused refusal) {
        return ResponseEntity.status(refusal.status()).body(new Refusal(refusal.getMessage(), refusal.attemptsLeft()));
    }
}
