package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasItems;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.jobhunter.security.protection.Invite;
import com.jobhunter.security.protection.InviteRepository;
import com.jobhunter.security.protection.SignUpClosedException;
import com.jobhunter.security.protection.SignUpMode;
import com.jobhunter.security.protection.SignUpService;

/**
 * Who may create an account: the admin's sign-up mode, invite links (one use, 7 days, revocable, stored only as a
 * hash), the admin's approvals and lock / unlock, and "Continue with Google" under each mode.
 */
class SignUpModesTest extends SecurityTestSupport {

    @Autowired InviteRepository inviteRepo;
    private AppUser admin;

    @BeforeEach
    void anAdminExists() {
        admin = newAccount(UserRole.ADMIN);
    }

    private ResultActions register(String body) throws Exception {
        return mvc.perform(post("/api/register").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions registerInvited(String email, String inviteSecret) throws Exception {
        return register(TestPuzzles.signUpJson("Invited Person", email, PASSWORD, solvedPuzzle(Duration.ofSeconds(10)), inviteSecret));
    }

    private static String email(String name) {
        return name + System.nanoTime() % 1000000 + "@example.com";
    }

    private void setMode(SignUpMode mode) throws Exception {
        mvc.perform(put("/api/admin/settings/sign-up-mode").with(loggedInAs(admin)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"signUpMode\":\"" + mode + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.signUpMode").value(mode.name()));
    }

    /** Admin → Users → Invites → "Create": the secret is the part of the link after "#". */
    private String newInviteSecret() throws Exception {
        String answer = mvc.perform(post("/api/admin/invites").with(loggedInAs(admin)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"note\":\"for a friend\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.invite.state").value("OPEN"))
                .andReturn().getResponse().getContentAsString();
        String link = JsonPath.read(answer, "$.link");
        assertThat(link).startsWith("/invite#");
        return link.substring(link.indexOf('#') + 1);
    }

    private Invite inviteWithSecret(String secret) {
        for (Invite invite : inviteRepo.findAll()) {
            if (invite.getTokenHash().equals(sha256Hex(secret))) return invite;
        }
        throw new AssertionError("no invite with this secret");
    }

    private static String sha256Hex(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ the modes

    @Test
    void approvalIsTheDefaultAndThePagesAreTold() throws Exception {
        mvc.perform(get("/api/auth/options")).andExpect(jsonPath("$.signUpMode").value("APPROVAL"));
        mvc.perform(get("/api/admin/settings").with(loggedInAs(admin))).andExpect(jsonPath("$.signUpMode").value("APPROVAL"));
    }

    @Test
    void onlyTheAdminChangesTheModeAndOnlyToAKnownOne() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);

        setMode(SignUpMode.INVITE_ONLY);
        mvc.perform(get("/api/auth/options")).andExpect(jsonPath("$.signUpMode").value("INVITE_ONLY"));
        mvc.perform(put("/api/admin/settings/sign-up-mode").with(loggedInAs(admin)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"signUpMode\":\"EVERYBODY\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/admin/settings/sign-up-mode").with(loggedInAs(visitor)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"signUpMode\":\"CLOSED\"}"))
                .andExpect(status().isForbidden());
        assertThat(signUpSettings.mode()).isEqualTo(SignUpMode.INVITE_ONLY);
    }

    @Test
    void inviteOnlyRefusesASignUpWithoutAnInvite() throws Exception {
        setMode(SignUpMode.INVITE_ONLY);
        String address = email("uninvited");

        register(signUpJson("Uninvited", address, PASSWORD))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value(SignUpService.INVITE_NEEDED));
        assertThat(userRepo.findByEmailIgnoreCase(address)).isEmpty();
    }

    @Test
    void closedRefusesEverySignUpEvenWithAnInvite() throws Exception {
        String secret = newInviteSecret();
        setMode(SignUpMode.CLOSED);

        register(signUpJson("Nobody", email("closed"), PASSWORD))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value(SignUpService.SIGN_UP_CLOSED));
        registerInvited(email("closed-invited"), secret).andExpect(status().isConflict());
        mvc.perform(post("/api/auth/invite-check").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"invite\":\"" + secret + "\"}"))
                .andExpect(jsonPath("$.valid").value(false));
    }

    // ------------------------------------------------------------------ invites

    @Test
    void anInviteGivesAnActiveAccountThatIsSignedInAtOnce() throws Exception {
        setMode(SignUpMode.INVITE_ONLY);
        String secret = newInviteSecret();
        String address = email("invited");
        mvc.perform(post("/api/auth/invite-check").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"invite\":\"" + secret + "\"}"))
                .andExpect(jsonPath("$.valid").value(true));
        MockHttpSession session = new MockHttpSession();
        String idBefore = session.getId();

        MvcResult result = mvc.perform(post("/api/register").session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(TestPuzzles.signUpJson("Invited", address, PASSWORD, solvedPuzzle(Duration.ofSeconds(10)), secret)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.account.email").value(address))
                .andReturn();

        assertThat(session.getId()).as("a new session id at sign-in").isNotEqualTo(idBefore);
        mvc.perform(get("/api/me").session(session)).andExpect(status().isOk()).andExpect(jsonPath("$.email").value(address));
        AppUser account = userRepo.findByEmailIgnoreCase(address).orElseThrow();
        assertThat(account.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        Invite used = inviteWithSecret(secret);
        assertThat(used.getUsedByUserId()).isEqualTo(account.getId());
        assertThat(result.getResponse().getContentAsString()).doesNotContain("passwordHash");
    }

    @Test
    void anInviteWorksOnlyOnce() throws Exception {
        String secret = newInviteSecret();
        registerInvited(email("first"), secret).andExpect(status().isCreated());

        String second = email("second");
        registerInvited(second, secret)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value(SignUpService.INVITE_NOT_VALID));
        assertThat(userRepo.findByEmailIgnoreCase(second)).isEmpty();
    }

    @Test
    void anExpiredInviteIsRefused() throws Exception {
        String secret = newInviteSecret();
        Invite invite = inviteWithSecret(secret);
        invite.setExpiresAt(Instant.now().minus(Duration.ofMinutes(1)));   // as if it were made 7 days ago
        inviteRepo.save(invite);

        registerInvited(email("late"), secret).andExpect(status().isConflict());
        mvc.perform(get("/api/admin/invites").with(loggedInAs(admin)))
                .andExpect(jsonPath("$[?(@.id == " + invite.getId() + ")].state").value("EXPIRED"));
    }

    @Test
    void aRevokedInviteIsRefused() throws Exception {
        String secret = newInviteSecret();
        Invite invite = inviteWithSecret(secret);

        mvc.perform(post("/api/admin/invites/" + invite.getId() + "/revoke").with(loggedInAs(admin)).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("REVOKED"));

        registerInvited(email("revoked"), secret).andExpect(status().isConflict());
        mvc.perform(post("/api/auth/invite-check").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"invite\":\"" + secret + "\"}"))
                .andExpect(jsonPath("$.valid").value(false));
    }

    @Test
    void onlyAHashOfTheInviteIsStoredAndTheListNeverShowsTheLink() throws Exception {
        String secret = newInviteSecret();

        Invite stored = inviteWithSecret(secret);
        assertThat(stored.getTokenHash()).isNotEqualTo(secret).hasSize(64);
        String list = mvc.perform(get("/api/admin/invites").with(loggedInAs(admin)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(list).doesNotContain(secret).doesNotContain(stored.getTokenHash());
    }

    @Test
    void anInvitedPersonWithAKnownEmailIsToldToSignIn() throws Exception {
        AppUser existing = newAccount(UserRole.VISITOR);
        existing.setEmail(existing.getUsername() + "@example.com");
        userRepo.save(existing);
        String secret = newInviteSecret();

        registerInvited(existing.getEmail(), secret)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value(SignUpService.EMAIL_TAKEN_WITH_INVITE));
        // The invite was not used up by the refused try
        mvc.perform(post("/api/auth/invite-check").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"invite\":\"" + secret + "\"}"))
                .andExpect(jsonPath("$.valid").value(true));
    }

    // ------------------------------------------------------------------ the admin's decisions

    @Test
    void theAdminSeesTheRequestsAndApprovesOrTurnsThemDown() throws Exception {
        String keep = email("keep");
        String refuse = email("refuse");
        register(signUpJson("Keep Me", keep, PASSWORD)).andExpect(status().isCreated());
        register(signUpJson("Refuse Me", refuse, PASSWORD)).andExpect(status().isCreated());
        Long keepId = userRepo.findByEmailIgnoreCase(keep).orElseThrow().getId();
        Long refuseId = userRepo.findByEmailIgnoreCase(refuse).orElseThrow().getId();

        mvc.perform(get("/api/admin/users/pending").with(loggedInAs(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].email").value(hasItems(keep, refuse)));

        mvc.perform(post("/api/admin/users/" + keepId + "/approve").with(loggedInAs(admin)).with(csrf()))
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        mvc.perform(post("/api/admin/users/" + refuseId + "/reject").with(loggedInAs(admin)).with(csrf()))
                .andExpect(jsonPath("$.status").value("DISABLED"));

        mvc.perform(formLogin("/login").user(keep).password(PASSWORD)).andExpect(authenticated());
        mvc.perform(formLogin("/login").user(refuse).password(PASSWORD))
                .andExpect(unauthenticated()).andExpect(redirectedUrl(LoginFailureHandler.DISABLED));
        // A decision is made once: approving the approved account again is refused
        mvc.perform(post("/api/admin/users/" + keepId + "/approve").with(loggedInAs(admin)).with(csrf()))
                .andExpect(status().isConflict());
    }

    @Test
    void aVisitorCannotApproveOrInvite() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);

        mvc.perform(get("/api/admin/users/pending").with(loggedInAs(visitor))).andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/users/" + visitor.getId() + "/approve").with(loggedInAs(visitor)).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/invites").with(loggedInAs(visitor)).with(csrf())).andExpect(status().isForbidden());
    }

    @Test
    void lockSignsTheAccountOutAndUnlockLetsItBackIn() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);

        mvc.perform(post("/api/admin/users/" + visitor.getId() + "/lock").with(loggedInAs(admin)).with(csrf()))
                .andExpect(jsonPath("$.status").value("DISABLED"));
        mvc.perform(get("/api/me").with(loggedInAs(visitor))).andExpect(status().isUnauthorized());
        mvc.perform(formLogin("/login").user(visitor.getUsername()).password(PASSWORD)).andExpect(unauthenticated());

        mvc.perform(post("/api/admin/users/" + visitor.getId() + "/unlock").with(loggedInAs(admin)).with(csrf()))
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        mvc.perform(formLogin("/login").user(visitor.getUsername()).password(PASSWORD)).andExpect(authenticated());
        // The admin cannot lock himself out
        mvc.perform(post("/api/admin/users/" + admin.getId() + "/lock").with(loggedInAs(admin)).with(csrf()))
                .andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------------ "Continue with Google" and the modes

    @Test
    void aNewGoogleUserWaitsForApprovalUnlessGoogleProvedTheEmailInOpenMode() {
        AppUser waiting = users.signInWithGoogle("google-sub-wait-" + System.nanoTime(), email("g-wait"), true, "Wait");
        assertThat(waiting.getStatus()).isEqualTo(AccountStatus.PENDING);

        signUpSettings.setMode(SignUpMode.OPEN_WITH_EMAIL);
        AppUser proven = users.signInWithGoogle("google-sub-open-" + System.nanoTime(), email("g-open"), true, "Open");
        AppUser unproven = users.signInWithGoogle("google-sub-unproven-" + System.nanoTime(), email("g-unproven"), false, "Unproven");
        assertThat(proven.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(unproven.getStatus()).isEqualTo(AccountStatus.PENDING);

        signUpSettings.setMode(SignUpMode.INVITE_ONLY);
        assertThatThrownBy(() -> users.signInWithGoogle("google-sub-closed-" + System.nanoTime(), email("g-closed"), true, "No"))
                .isInstanceOf(SignUpClosedException.class);
    }
}
