package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * "Continue with Google" with a made-up Google client in the settings (no real credentials, no call to Google):
 * the button is offered, the login starts at Google, and Google's user is mapped to our account the safe way,
 * also when somebody typed an e-mail address in My account.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:google-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "jobhunter.research.downloads-file=",
        "jobhunter.research.file=target/test-research/company-lists.xlsx",
        "logging.file.name=",
        "spring.security.oauth2.client.registration.google.client-id=test-client-id",
        "spring.security.oauth2.client.registration.google.client-secret=test-client-secret"
})
class GoogleSignInTest {

    private static final String SQUATTER_PASSWORD = "squatter-password-1";

    @Autowired WebApplicationContext context;
    @Autowired AppUserRepository userRepo;
    @Autowired AppUserService users;
    @Autowired PasswordEncoder passwordEncoder;
    MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        if (!users.isSetupDone()) users.createFirstAdmin("owner", "Owner", "owner-password-1");
    }

    private AppUser accountWithEmail(String username, String email) {
        AppUser user = new AppUser();
        user.setUsername(username);
        user.setDisplayName(username);
        user.setEmail(email);
        user.setRole(UserRole.VISITOR);
        user.setCreatedAt(Instant.now());
        return userRepo.save(user);
    }

    @Test
    void theLoginPageOffersTheGoogleButton() throws Exception {
        mvc.perform(get("/api/auth/options")).andExpect(status().isOk()).andExpect(jsonPath("$.google").value(true));
    }

    @Test
    void theGoogleButtonStartsTheLoginAtGoogle() throws Exception {
        mvc.perform(get("/oauth2/authorization/google"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", startsWith("https://accounts.google.com/")))
                .andExpect(header().string("Location", containsString("client_id=test-client-id")));
    }

    @Test
    void aVerifiedEmailLinksTheExistingAccount() {
        AppUser existing = accountWithEmail("asha", "asha@example.com");

        AppUser signedIn = users.signInWithGoogle("google-sub-asha", "Asha@Example.com", true, "Asha K");

        assertThat(signedIn.getId()).isEqualTo(existing.getId());
        assertThat(userRepo.findById(existing.getId()).orElseThrow().getGoogleSubject()).isEqualTo("google-sub-asha");
        // Next time Google's id alone finds the account
        assertThat(users.signInWithGoogle("google-sub-asha", null, false, null).getId()).isEqualTo(existing.getId());
    }

    @Test
    void anUnverifiedEmailNeverTakesOverAnAccount() {
        AppUser existing = accountWithEmail("ravi", "ravi@example.com");

        AppUser signedIn = users.signInWithGoogle("google-sub-fake-ravi", "ravi@example.com", false, "Not Ravi");

        assertThat(signedIn.getId()).isNotEqualTo(existing.getId());
        assertThat(signedIn.getRole()).isEqualTo(UserRole.VISITOR);
        assertThat(signedIn.getEmail()).isNull(); // an address Google did not check is not stored
        assertThat(userRepo.findById(existing.getId()).orElseThrow().getGoogleSubject()).isNull();
    }

    @Test
    void aNewGoogleUserBecomesAVisitorNamedAfterHisEmail() {
        AppUser first = users.signInWithGoogle("google-sub-meera-1", "Meera.Iyer+jobs@gmail.com", true, "Meera Iyer");
        AppUser second = users.signInWithGoogle("google-sub-meera-2", "meera.iyer@example.org", true, null);

        assertThat(first.getUsername()).isEqualTo("meera.iyer");
        assertThat(first.getDisplayName()).isEqualTo("Meera Iyer");
        assertThat(first.getEmail()).isEqualTo("meera.iyer+jobs@gmail.com");
        assertThat(first.getPasswordHash()).isNull(); // Google-only: no password login
        assertThat(second.getUsername()).isEqualTo("meera.iyer2"); // made unique
        assertThat(second.getDisplayName()).isEqualTo("meera.iyer2");
    }

    @Test
    void anEmailAlreadyLinkedToAnotherGoogleAccountIsRefused() {
        accountWithEmail("kiran", "kiran@example.com");
        users.signInWithGoogle("google-sub-kiran", "kiran@example.com", true, "Kiran");

        assertThatThrownBy(() -> users.signInWithGoogle("google-sub-other", "kiran@example.com", true, "Someone"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void someoneWhoSignedUpFirstWithYourEmailCannotGetIntoYourGoogleAccount() throws Exception {
        // Arrange: an attacker signs up with Neha's e-mail and his own password (nobody checks e-mails at sign-up)
        AppUser squatter = accountWithEmail("neha-squatter", "neha@example.com");
        squatter.setPasswordHash(passwordEncoder.encode(SQUATTER_PASSWORD));
        userRepo.save(squatter);
        AppUserDetails squattersOpenLogin = new AppUserDetails(squatter);

        // Act: the real Neha clicks "Continue with Google", and Google confirms the address is hers
        AppUser neha = users.signInWithGoogle("google-sub-neha", "neha@example.com", true, "Neha");

        // Assert: Neha gets the account, and everything the attacker knew stops working
        assertThat(neha.getId()).isEqualTo(squatter.getId());
        assertThat(userRepo.findById(neha.getId()).orElseThrow().getPasswordHash()).isNull();
        mvc.perform(formLogin("/login").user("neha-squatter").password(SQUATTER_PASSWORD)).andExpect(unauthenticated());
        mvc.perform(get("/api/me").with(user(squattersOpenLogin))).andExpect(status().isUnauthorized());
    }

    @Test
    void anEmailTypedInMyAccountNeverLetsSomebodyElsesGoogleSignInLandThere() {
        // Arrange: Arjun types Lata's address in My account (a typo, or on purpose)
        AppUser arjun = accountWithEmail("arjun", null);
        arjun.setPasswordHash(passwordEncoder.encode(SQUATTER_PASSWORD));
        userRepo.save(arjun);
        users.updateOwnAccount(arjun.getId(), "Arjun", "lata@example.com");

        // Act: the real Lata clicks "Continue with Google", and Google confirms the address is hers
        AppUser lata = users.signInWithGoogle("google-sub-lata", "lata@example.com", true, "Lata");

        // Assert: Lata gets a new account of her own with her address; Arjun keeps his account and password, not it
        assertThat(lata.getId()).isNotEqualTo(arjun.getId());
        assertThat(lata.getEmail()).isEqualTo("lata@example.com");
        AppUser arjunNow = userRepo.findById(arjun.getId()).orElseThrow();
        assertThat(arjunNow.getEmail()).isNull();
        assertThat(arjunNow.getGoogleSubject()).isNull();
        assertThat(passwordEncoder.matches(SQUATTER_PASSWORD, arjunNow.getPasswordHash())).isTrue();
    }

    @Test
    void anEmailTypedInMyAccountCannotLockItsOwnerOutOfGoogleSignIn() {
        // Arrange: an account that signs in with its own Google types Kavya's address in My account
        AppUser other = users.signInWithGoogle("google-sub-other", "other@example.com", true, "Other");
        users.updateOwnAccount(other.getId(), "Other", "kavya@example.com");

        // Act: Kavya clicks "Continue with Google" (without the rule: "already linked to another Google account")
        AppUser kavya = users.signInWithGoogle("google-sub-kavya", "kavya@example.com", true, "Kavya");

        // Assert: she is in, in her own account, and the other account still signs in with its Google
        assertThat(kavya.getId()).isNotEqualTo(other.getId());
        assertThat(kavya.getEmail()).isEqualTo("kavya@example.com");
        assertThat(users.signInWithGoogle("google-sub-other", null, false, null).getId()).isEqualTo(other.getId());
    }

    @Test
    void anEmailFromSignUpStillLinksGoogleAfterTheNameIsChanged() {
        // Only a changed e-mail loses the link: saving My account with the same address keeps it
        AppUser rohan = accountWithEmail("rohan", "rohan@example.com");
        users.updateOwnAccount(rohan.getId(), "Rohan M", "ROHAN@example.com");

        AppUser signedIn = users.signInWithGoogle("google-sub-rohan", "rohan@example.com", true, "Rohan");

        assertThat(signedIn.getId()).isEqualTo(rohan.getId());
    }

    @Test
    void aCancelledGoogleSignInComesBackWithAClearMessage() throws Exception {
        // Google sends the browser back with an error instead of a code, e.g. after "Cancel" on Google's page
        mvc.perform(get("/login/oauth2/code/google").param("error", "access_denied").param("state", "some-state"))
                .andExpect(redirectedUrl(LoginFailureHandler.GOOGLE_FAILED));
    }
}
