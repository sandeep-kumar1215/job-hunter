package com.jobhunter.contacts;

import static com.jobhunter.contacts.TestUsers.as;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.AppUserService;
import com.jobhunter.util.Json;

import tools.jackson.databind.JsonNode;

/** The HR directory: suggest, the admin's approval, what everybody sees, and "Save to my contacts". */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:contacts-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "logging.file.name=",
        "jobhunter.research.downloads-file="
})
class HrDirectoryTest {

    /** Exactly the fields the directory may show. */
    static final Set<String> SHARED_FIELDS = Set.of("id", "name", "role", "company", "email", "phone", "linkedinUrl",
            "mailtoUrl", "telUrl", "whatsappUrl");

    @Autowired WebApplicationContext ctx;
    @Autowired ContactService service;
    @Autowired HrDirectoryService directory;
    @Autowired ContactRepository contacts;
    @Autowired AppUserService users;
    @Autowired AppUserRepository userRepo;
    MockMvc mvc;
    AppUser admin;
    AppUser asha;
    AppUser bilal;

    @BeforeEach
    void setUp() {
        contacts.deleteAll();
        mvc = MockMvcBuilders.webAppContextSetup(ctx).apply(springSecurity()).build();
        admin = TestUsers.admin(users);
        asha = TestUsers.visitor(users, userRepo, "asha");
        bilal = TestUsers.visitor(users, userRepo, "bilal");
    }

    private Contact contactOf(AppUser owner, String name, String email, String company) {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("email", email);
        body.put("company", company);
        body.put("role", "HR");
        body.put("phone", "98765 43210");
        body.put("notes", "private notes of " + name);
        body.put("nextFollowUp", "2026-12-31");
        return service.create(owner.getId(), body);
    }

    private Contact publicContact(AppUser owner, String name, String email, String company) {
        Contact c = contactOf(owner, name, email, company);
        directory.suggest(owner.getId(), c.getId());
        return directory.setVisibility(c.getId(), "PUBLIC", admin.getId()).orElseThrow();
    }

    private ResultActions decide(AppUser who, Long contactId, String visibility) throws Exception {
        return mvc.perform(patch("/api/admin/contacts/" + contactId + "/visibility").with(as(who)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"visibility\":\"" + visibility + "\"}"));
    }

    @Test
    void aSuggestedContactJoinsTheDirectoryOnlyAfterTheAdminApprovesIt() throws Exception {
        Contact c = contactOf(asha, "Priya Sharma", "priya@acme.example", "Acme");

        mvc.perform(post("/api/contacts/" + c.getId() + "/suggest").with(as(asha)).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.visibility").value("SUGGESTED"));
        mvc.perform(get("/api/directory").with(as(bilal))).andExpect(jsonPath("$.total").value(0));

        // the admin sees the suggestion with who made it; a visitor may not open the admin list or decide
        mvc.perform(get("/api/admin/contacts/suggested").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].name").value("Priya Sharma"))
                .andExpect(jsonPath("$.items[0].ownerName").value("Visitor asha"));
        mvc.perform(get("/api/admin/contacts/suggested").with(as(asha))).andExpect(status().isForbidden());
        decide(asha, c.getId(), "PUBLIC").andExpect(status().isForbidden());

        decide(admin, c.getId(), "PUBLIC")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.visibility").value("PUBLIC"))
                .andExpect(jsonPath("$.approvedAt").isNotEmpty());
        Contact approved = contacts.findById(c.getId()).orElseThrow();
        assertThat(approved.getApprovedBy()).isEqualTo(admin.getId());
        mvc.perform(get("/api/directory").with(as(bilal)))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].email").value("priya@acme.example"));
        mvc.perform(get("/api/admin/contacts/suggested").with(as(admin))).andExpect(jsonPath("$.total").value(0));

        // taken out again (PRIVATE): only its owner sees it
        decide(admin, c.getId(), "PRIVATE").andExpect(jsonPath("$.visibility").value("PRIVATE"));
        mvc.perform(get("/api/directory").with(as(bilal))).andExpect(jsonPath("$.total").value(0));
        assertThat(contacts.findById(c.getId()).orElseThrow().getApprovedAt()).isNull();
    }

    @Test
    void wrongDecisionsAndUnreachableContactsAreRefused() throws Exception {
        Contact nameOnly = service.create(asha.getId(), Map.of("name", "Just a name"));
        mvc.perform(post("/api/contacts/" + nameOnly.getId() + "/suggest").with(as(asha)).with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("e-mail, a phone number or a LinkedIn")));
        Contact c = contactOf(asha, "Priya Sharma", "priya@acme.example", "Acme");
        decide(admin, c.getId(), "SUGGESTED").andExpect(status().isBadRequest());
        decide(admin, -1L, "PUBLIC").andExpect(status().isNotFound());
    }

    @Test
    void theDirectoryShowsOnlyPublicContactsAndOnlyTheirSharedFields() throws Exception {
        contactOf(asha, "Private Person", "private@acme.example", "Acme");
        Contact suggested = contactOf(asha, "Suggested Person", "suggested@acme.example", "Acme");
        directory.suggest(asha.getId(), suggested.getId());
        publicContact(asha, "Priya Sharma", "priya@acme.example", "Acme Technologies Pvt Ltd");

        String body = mvc.perform(get("/api/directory").with(as(bilal)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].name").value("Priya Sharma"))
                .andExpect(jsonPath("$.items[0].telUrl").value("tel:+919876543210"))
                .andExpect(jsonPath("$.companies[0]").value("Acme Technologies Pvt Ltd"))
                .andReturn().getResponse().getContentAsString();
        JsonNode entry = Json.parse(body).path("items").path(0);
        assertThat(new TreeSet<>(entry.propertyNames())).isEqualTo(new TreeSet<>(SHARED_FIELDS));   // no notes, status, follow-up or owner
        assertThat(body).doesNotContain("private notes", "2026-12-31");
        mvc.perform(get("/api/directory")).andExpect(status().isUnauthorized());                    // never without a login
    }

    @Test
    void theDirectoryIsPagedAndFiltered() throws Exception {
        publicContact(asha, "Priya Sharma", "priya@acme.example", "Acme Pvt Ltd");
        publicContact(asha, "Rahul Verma", "rahul@globex.example", "Globex");
        publicContact(bilal, "Meera Iyer", "meera@globex.example", "Globex India");

        mvc.perform(get("/api/directory").param("size", "2").with(as(bilal)))
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.pages").value(2))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].company").value("Acme Pvt Ltd"));
        mvc.perform(get("/api/directory").param("size", "2").param("page", "1").with(as(bilal)))
                .andExpect(jsonPath("$.items.length()").value(1));
        mvc.perform(get("/api/directory").param("company", "globex").with(as(bilal)))
                .andExpect(jsonPath("$.total").value(2));
        mvc.perform(get("/api/directory").param("q", "MEERA").with(as(bilal)))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].name").value("Meera Iyer"));
    }

    @Test
    void savingADirectoryContactCopiesItIntoMyContactsOnce() throws Exception {
        Contact shared = publicContact(asha, "Priya Sharma", "priya@acme.example", "Acme");

        String first = mvc.perform(post("/api/directory/" + shared.getId() + "/save").with(as(bilal)).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.created").value(true))
                .andReturn().getResponse().getContentAsString();
        long copyId = Json.parse(first).path("contactId").asLong();
        Contact copy = contacts.findById(copyId).orElseThrow();
        assertThat(copy.getOwnerUserId()).isEqualTo(bilal.getId());
        assertThat(copy.getVisibility()).isEqualTo(ContactVisibility.PRIVATE);
        assertThat(copy.getSource()).isEqualTo(Contact.SOURCE_DIRECTORY);
        assertThat(copy.getEmail()).isEqualTo("priya@acme.example");
        assertThat(copy.getNotes()).isNull();                                   // Asha's notes stay hers
        assertThat(copy.getNextFollowUp()).isNull();

        // saved again: no duplicate
        mvc.perform(post("/api/directory/" + shared.getId() + "/save").with(as(bilal)).with(csrf()))
                .andExpect(jsonPath("$.created").value(false))
                .andExpect(jsonPath("$.contactId").value(copyId));
        assertThat(service.all(bilal.getId())).hasSize(1);

        // a contact that is not PUBLIC cannot be saved by somebody else
        Contact privateOne = contactOf(asha, "Private Person", "private@acme.example", "Acme");
        mvc.perform(post("/api/directory/" + privateOne.getId() + "/save").with(as(bilal)).with(csrf()))
                .andExpect(status().isNotFound());
    }

    @Test
    void aVisitorCannotPublishAContactThroughHisOwnContactsApi() throws Exception {
        // "PUBLIC" or another owner in the body of a new contact: still his own PRIVATE contact
        String created = mvc.perform(post("/api/contacts").with(as(asha)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Priya\",\"email\":\"priya@acme.example\",\"visibility\":\"PUBLIC\","
                                + "\"ownerUserId\":" + bilal.getId() + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.visibility").value("PRIVATE"))
                .andReturn().getResponse().getContentAsString();
        long id = Json.parse(created).path("id").asLong();
        assertThat(contacts.findById(id).orElseThrow().getOwnerUserId()).isEqualTo(asha.getId());

        // asking for "PUBLIC" in a change, even after suggesting it, is ignored: only the admin's decision publishes
        directory.suggest(asha.getId(), id);
        mvc.perform(patch("/api/contacts/" + id).with(as(asha)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"visibility\":\"PUBLIC\",\"approvedBy\":" + asha.getId() + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.visibility").value("SUGGESTED"));
        mvc.perform(get("/api/directory").with(as(bilal))).andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void savingACopyLeavesTheDirectoryEntryAsItIsAndNobodyElseCanChangeTheEntry() throws Exception {
        Contact shared = publicContact(asha, "Priya Sharma", "priya@acme.example", "Acme");
        long copyId = directory.saveToMyContacts(bilal.getId(), shared.getId()).orElseThrow().contactId();

        // Bilal changes his own copy, then tries the directory entry's id itself
        service.update(bilal.getId(), copyId, Map.of("email", "priya.new@acme.example", "notes", "met her at a meetup"));
        mvc.perform(patch("/api/contacts/" + shared.getId()).with(as(bilal)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"someone@else.example\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/contacts/" + shared.getId()).with(as(bilal)).with(csrf()))
                .andExpect(status().isNotFound());

        Contact entry = contacts.findById(shared.getId()).orElseThrow();
        assertThat(entry.getOwnerUserId()).isEqualTo(asha.getId());
        assertThat(entry.getEmail()).isEqualTo("priya@acme.example");
        assertThat(entry.getNotes()).isEqualTo("private notes of Priya Sharma");
        assertThat(entry.getVisibility()).isEqualTo(ContactVisibility.PUBLIC);
        mvc.perform(get("/api/directory").with(as(bilal)))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].email").value("priya@acme.example"));
    }

    /** A contact found in a post, for the admin (as ContactCapture builds it). */
    private Contact capturedForAdmin(String name, String email, String phone) {
        Contact c = new Contact();
        c.setOwnerUserId(admin.getId());
        c.setVisibility(ContactVisibility.SUGGESTED);
        c.setName(name);
        c.setEmail(email);
        c.setPhone(phone);
        c.setSource(Contact.SOURCE_POST);
        return c;
    }

    @Test
    void aCapturedDetailAddedToAPublicContactWaitsForTheAdminsApprovalAgain() {
        // the admin approved a captured contact that had only an e-mail
        Contact captured = service.upsertCaptured(capturedForAdmin("Priya", "priya@acme.example", null));
        directory.setVisibility(captured.getId(), "PUBLIC", admin.getId());
        // the same details seen again change nothing: she stays in the directory
        assertThat(service.upsertCaptured(capturedForAdmin("Priya", "priya@acme.example", null)).getVisibility())
                .isEqualTo(ContactVisibility.PUBLIC);

        // a new post of the same person also gives her phone number
        Contact merged = service.upsertCaptured(capturedForAdmin("Priya", "priya@acme.example", "98765 43210"));

        assertThat(merged.getId()).isEqualTo(captured.getId());
        assertThat(merged.getPhone()).isEqualTo("+919876543210");
        assertThat(merged.getVisibility()).isEqualTo(ContactVisibility.SUGGESTED);
        assertThat(merged.getApprovedAt()).isNull();
        assertThat(directory.directory(null, null, 0, 50).total()).isZero();     // the unapproved phone is never shown
    }

    @Test
    void aCapturedContactIsNeverPublishedWithoutTheAdminsDecision() {
        Contact candidate = capturedForAdmin("Rahul", "rahul@globex.example", null);
        candidate.setVisibility(ContactVisibility.PUBLIC);

        Contact saved = service.upsertCaptured(candidate);

        assertThat(saved.getVisibility()).isEqualTo(ContactVisibility.SUGGESTED);
        assertThat(directory.directory(null, null, 0, 50).total()).isZero();
    }

    @Test
    void changingWhatTheDirectoryShowsSendsAPublicContactBackForApproval() {
        Contact c = publicContact(asha, "Priya Sharma", "priya@acme.example", "Acme");

        service.update(asha.getId(), c.getId(), Map.of("notes", "called her today"));
        assertThat(contacts.findById(c.getId()).orElseThrow().getVisibility()).isEqualTo(ContactVisibility.PUBLIC);

        service.update(asha.getId(), c.getId(), Map.of("email", "someone.else@acme.example"));
        Contact changed = contacts.findById(c.getId()).orElseThrow();
        assertThat(changed.getVisibility()).isEqualTo(ContactVisibility.SUGGESTED);
        assertThat(changed.getApprovedAt()).isNull();
        assertThat(directory.directory(null, null, 0, 50).total()).isZero();
    }
}
