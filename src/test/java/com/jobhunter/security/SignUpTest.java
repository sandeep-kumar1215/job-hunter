package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import com.jobhunter.security.protection.PasswordPolicy;
import com.jobhunter.security.protection.SignUpService;

/**
 * The sign-up form in the default mode (admin approval): POST /api/register checks every field, saves a PENDING
 * VISITOR named after the e-mail, and never says whether an e-mail is already registered.
 */
class SignUpTest extends SecurityTestSupport {

    private AppUser admin;

    @BeforeEach
    void anAdminExists() {
        admin = newAccount(UserRole.ADMIN); // sign-up is only open after the first start's setup
    }

    private ResultActions register(String json) throws Exception {
        return mvc.perform(post("/api/register").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private static String uniqueEmail(String name) {
        return name + System.nanoTime() % 1000000 + "@example.com";
    }

    @Test
    void aSignUpRequestWaitsForTheAdminAndCannotSignInYet() throws Exception {
        String email = uniqueEmail("priya.sharma");

        MvcResult result = register(signUpJson(" Priya Sharma ", email.toUpperCase(), PASSWORD))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.message").value(AuthController.REQUEST_SENT))
                .andExpect(jsonPath("$.account").doesNotExist())
                .andReturn();

        AppUser saved = userRepo.findByEmailIgnoreCase(email).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(AccountStatus.PENDING);
        assertThat(saved.isEnabled()).isFalse();
        assertThat(saved.getUsername()).isEqualTo(email.substring(0, email.indexOf('@')));   // made from the e-mail
        assertThat(saved.getDisplayName()).isEqualTo("Priya Sharma");
        assertThat(saved.getRole()).isEqualTo(UserRole.VISITOR);
        assertThat(saved.getPasswordHash()).startsWith("$2").doesNotContain(PASSWORD);
        // Not signed in by the sign-up, and the right password opens the "waiting for approval" page
        MockHttpSession session = (MockHttpSession) result.getRequest().getSession(false);
        if (session != null) mvc.perform(get("/api/me").session(session)).andExpect(status().isUnauthorized());
        mvc.perform(formLogin("/login").user(email).password(PASSWORD))
                .andExpect(unauthenticated())
                .andExpect(redirectedUrl(LoginFailureHandler.PENDING));
        // A wrong password says nothing about the request
        mvc.perform(formLogin("/login").user(email).password("not-the-password-1"))
                .andExpect(unauthenticated())
                .andExpect(redirectedUrl(LoginFailureHandler.WRONG_LOGIN));
    }

    @Test
    void afterTheAdminApprovesThePersonCanSignIn() throws Exception {
        String email = uniqueEmail("arjun");
        register(signUpJson("Arjun", email, PASSWORD)).andExpect(status().isCreated());
        AppUser pending = userRepo.findByEmailIgnoreCase(email).orElseThrow();

        mvc.perform(post("/api/admin/users/" + pending.getId() + "/approve").with(loggedInAs(admin)).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        mvc.perform(formLogin("/login").user(email).password(PASSWORD)).andExpect(authenticated());
    }

    @Test
    void aKnownEmailGetsTheSameAnswerAndChangesNothing() throws Exception {
        AppUser existing = newAccount(UserRole.VISITOR);
        existing.setEmail(existing.getUsername() + "@example.com");
        userRepo.save(existing);
        long accountsBefore = userRepo.count();

        String newEmail = register(signUpJson("Someone", uniqueEmail("someone"), PASSWORD))
                .andReturn().getResponse().getContentAsString();
        String knownEmail = register(signUpJson("Someone Else", existing.getEmail().toUpperCase(), "another-password-9"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        assertThat(knownEmail).as("the same answer for a known and a new e-mail").isEqualTo(newEmail);
        assertThat(userRepo.count()).isEqualTo(accountsBefore + 1);   // only the new e-mail made an account
        AppUser unchanged = userRepo.findById(existing.getId()).orElseThrow();
        assertThat(unchanged.getPasswordHash()).isEqualTo(PASSWORD_HASH);
        assertThat(unchanged.getDisplayName()).isEqualTo(existing.getDisplayName());
    }

    @Test
    void theUserNameIsMadeFromTheEmailAndKeptUnique() throws Exception {
        String name = "meera.iyer" + System.nanoTime() % 1000000;

        register(signUpJson("Meera", name + "+jobs@gmail.com", PASSWORD)).andExpect(status().isCreated());
        register(signUpJson("Meera I", name + "@example.org", PASSWORD)).andExpect(status().isCreated());

        assertThat(userRepo.findByEmailIgnoreCase(name + "+jobs@gmail.com").orElseThrow().getUsername()).isEqualTo(name);
        assertThat(userRepo.findByEmailIgnoreCase(name + "@example.org").orElseThrow().getUsername()).isEqualTo(name + "2");
    }

    @ParameterizedTest(name = "{3}")
    @CsvSource(delimiter = '|', value = {
            "        | priya@example.com | long-enough-phrase-1 | Type your full name",
            "Priya   |                   | long-enough-phrase-1 | Type your e-mail address",
            "Priya   | not-an-email      | long-enough-phrase-1 | Enter a valid e-mail address",
            "Priya   | a@b               | long-enough-phrase-1 | Enter a valid e-mail address",
            "Priya   | priya@example.com | short-pass           | Use at least 12 characters",
            "Priya   | priya@example.com |                      | Use at least 12 characters",
            "Priya   | priya@example.com | Password1234!        | Too common",
            "Priya   | priya@example.com | qwertyqwerty         | Too easy to guess",
            "Priya   | priya@example.com | 123456789012         | Too easy to guess",
    })
    void badInputGetsAClearMessage(String displayName, String email, String password, String message) throws Exception {
        register(signUpJson(displayName, email, password))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(startsWith(message)));
    }

    @Test
    void aTooLongPasswordOrNameIsRefused() throws Exception {
        String longPassword = "x".repeat(PasswordPolicy.MAX_BYTES - 4) + " tea at";   // 75 bytes
        String longName = "n".repeat(AppUserService.MAX_DISPLAY_NAME_LENGTH + 1);

        register(signUpJson("Priya", uniqueEmail("long"), longPassword))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(PasswordPolicy.TOO_LONG));
        register(signUpJson(longName, uniqueEmail("long"), PASSWORD))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Display name must be at most 80 characters"));
    }

    @Test
    void theTermsMustBeAccepted() throws Exception {
        String json = signUpJson("Priya", uniqueEmail("terms"), PASSWORD).replace("\"acceptedTerms\":true", "\"acceptedTerms\":false");

        register(json)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(SignUpService.TERMS_NOT_ACCEPTED));
    }

    @Test
    void aBodyThatIsNotJsonGetsAClearMessage() throws Exception {
        register("this is not json")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("The request is not a valid JSON object"));
    }

    @Test
    void setupIsRefusedOnceAccountsExist() throws Exception {
        mvc.perform(post("/api/setup").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"intruder\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("The admin account already exists: log in instead"));
        assertThat(userRepo.findByUsername("intruder")).isEmpty();
    }
}
