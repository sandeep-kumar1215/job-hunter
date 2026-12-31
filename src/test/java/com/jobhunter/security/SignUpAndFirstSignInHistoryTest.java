package com.jobhunter.security;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;

import com.jayway.jsonpath.JsonPath;

/**
 * A sign-up is in the admin's security log (SIGN_UP), and the sign-in that our own code makes right after an
 * invited sign-up (SessionLogin) is in the new user's sign-in history like any other.
 */
class SignUpAndFirstSignInHistoryTest extends SecurityTestSupport {

    private static String email(String name) {
        return name + System.nanoTime() % 1000000 + "@example.com";
    }

    private String newInviteSecret(AppUser admin) throws Exception {
        String answer = mvc.perform(post("/api/admin/invites").with(loggedInAs(admin)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"note\":\"for a friend\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String link = JsonPath.read(answer, "$.link");
        return link.substring(link.indexOf('#') + 1);
    }

    private void expectSignUpInTheLog(AppUser admin, String username) throws Exception {
        mvc.perform(get("/api/admin/security-log").param("type", "SIGN_UP").param("user", username).with(loggedInAs(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].username").value(username));
    }

    @Test
    void anInvitedSignUpIsInTheSecurityLogAndItsFirstSignInInTheHistory() throws Exception {
        AppUser admin = newAccount(UserRole.ADMIN);
        String invite = newInviteSecret(admin);
        MockHttpSession browser = new MockHttpSession();

        String answer = mvc.perform(post("/api/register").session(browser).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(TestPuzzles.signUpJson("Invited Person", email("invited"), PASSWORD,
                                solvedPuzzle(Duration.ofSeconds(10)), invite)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andReturn().getResponse().getContentAsString();

        expectSignUpInTheLog(admin, JsonPath.read(answer, "$.account.username"));
        mvc.perform(get("/api/account/sign-ins").session(browser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].result").value("SUCCESS"));
    }

    @Test
    void aSignUpRequestForTheAdminIsInTheSecurityLog() throws Exception {
        AppUser admin = newAccount(UserRole.ADMIN);
        String address = email("asking");

        mvc.perform(post("/api/register").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(signUpJson("Asking Person", address, PASSWORD)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"));

        AppUser waiting = userRepo.findByEmailIgnoreCase(address).orElseThrow();
        expectSignUpInTheLog(admin, waiting.getUsername());
    }
}
