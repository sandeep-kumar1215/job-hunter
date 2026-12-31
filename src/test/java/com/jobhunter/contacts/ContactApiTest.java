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

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jobhunter.model.Job;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.AppUserService;
import com.jobhunter.web.ExportControllerAccess;

/** The contacts API of one logged-in user, the merge of captured contacts and the job counts, on an in-memory database. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:contacts-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "logging.file.name=",
        "jobhunter.research.downloads-file="
})
class ContactApiTest {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 22);

    @Autowired WebApplicationContext ctx;
    @Autowired ContactService service;
    @Autowired ContactRepository contacts;
    @Autowired JobRepository jobs;
    @Autowired AppUserService users;
    @Autowired AppUserRepository userRepo;
    MockMvc mvc;
    AppUser me;

    @BeforeEach
    void setUp() {
        contacts.deleteAll();
        jobs.deleteAll();
        service.setClock(Clock.fixed(Instant.parse("2026-12-22T06:00:00Z"), ZoneId.of("Asia/Kolkata")));
        mvc = MockMvcBuilders.webAppContextSetup(ctx).apply(springSecurity()).build();
        me = TestUsers.visitor(users, userRepo, "api-visitor");
    }

    /** A change request as "me", with the CSRF token the dashboard sends. */
    private MockHttpServletRequestBuilder write(MockHttpServletRequestBuilder b, String json) {
        return b.with(as(me)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json);
    }

    private Job job(String title, String company) {
        Job j = new Job();
        j.setDedupeKey(title + "|" + company);
        j.setSource("paste");
        j.setTitle(title);
        j.setCompany(company);
        j.setUrl("https://jobs.example.com/" + title.replace(' ', '-'));
        j.setFirstSeen(Instant.now());
        return jobs.save(j);
    }

    private Contact mine(String name) {
        Contact c = new Contact();
        c.setName(name);
        c.setOwnerUserId(me.getId());
        c.setSource(Contact.SOURCE_MANUAL);
        c.setCreatedAt(Instant.now());
        return c;
    }

    @Test
    void aUserCreatesListsChangesAndDeletesHisContacts() throws Exception {
        Job j = job("Java Developer", "Acme Technologies Pvt Ltd");
        String body = mvc.perform(write(post("/api/contacts"), """
                {"name":"Priya S","role":"HR","email":"Priya@Acme.COM","phone":"98765 43210",
                 "linkedinUrl":"in.linkedin.com/in/priya-s?trk=x","jobId":%d}""".formatted(j.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("priya@acme.com"))
                .andExpect(jsonPath("$.phone").value("+919876543210"))
                .andExpect(jsonPath("$.linkedinUrl").value("https://www.linkedin.com/in/priya-s/"))
                .andExpect(jsonPath("$.company").value("Acme Technologies Pvt Ltd"))
                .andExpect(jsonPath("$.status").value("To contact"))
                .andExpect(jsonPath("$.source").value("manual"))
                .andExpect(jsonPath("$.visibility").value("PRIVATE"))
                .andExpect(jsonPath("$.jobTitle").value("Java Developer"))
                .andExpect(jsonPath("$.jobStatus").value("NEW"))
                .andExpect(jsonPath("$.mailtoUrl").value("mailto:priya@acme.com"))
                .andExpect(jsonPath("$.telUrl").value("tel:+919876543210"))
                .andExpect(jsonPath("$.whatsappUrl").value("https://wa.me/919876543210"))
                .andReturn().getResponse().getContentAsString();
        long id = Long.parseLong(body.replaceAll("^\\{\"id\":(\\d+).*$", "$1"));
        assertThat(contacts.findById(id).orElseThrow().getOwnerUserId()).isEqualTo(me.getId());

        // contacted now: status, last contacted, follow-up a week ahead -> not due
        mvc.perform(write(patch("/api/contacts/" + id), "{\"contactedNow\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("Contacted"))
                .andExpect(jsonPath("$.nextFollowUp").value("2026-12-29"));
        mvc.perform(write(patch("/api/contacts/" + id), "{\"nextFollowUp\":\"2026-12-20\",\"notes\":\"Asked for referral\"}"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/contacts").param("q", "43210").with(as(me)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.due").value(1))
                .andExpect(jsonPath("$.items[0].notes").value("Asked for referral"));
        mvc.perform(get("/api/contacts").param("company", "acme").param("due", "true").with(as(me)))
                .andExpect(jsonPath("$.total").value(1));
        mvc.perform(get("/api/contacts").param("q", "nobody").with(as(me)))
                .andExpect(jsonPath("$.total").value(0));

        // the job cards count my contacts; the status bar counts my due follow-ups
        assertThat(service.countByJobIds(me.getId(), List.of(j.getId()))).containsEntry(j.getId(), 1);
        assertThat(service.countDue(me.getId())).isEqualTo(1);

        // Referred = never due
        mvc.perform(write(patch("/api/contacts/" + id), "{\"status\":\"referred\"}")).andExpect(jsonPath("$.status").value("Referred"));
        assertThat(service.countDue(me.getId())).isZero();

        // without the CSRF token a change is refused; nobody logged in gets 401
        mvc.perform(delete("/api/contacts/" + id).with(as(me))).andExpect(status().isForbidden());
        mvc.perform(get("/api/contacts")).andExpect(status().isUnauthorized());
        mvc.perform(write(delete("/api/contacts/" + id), "")).andExpect(status().isOk()).andExpect(jsonPath("$.deleted").value(true));
        mvc.perform(write(delete("/api/contacts/" + id), "")).andExpect(status().isNotFound());
    }

    @Test
    void wrongFieldsGetAPlainMessage() throws Exception {
        Map<String, String> bad = Map.of(
                "{\"role\":\"HR\"}", "at least a name",
                "{\"name\":\"A\",\"email\":\"not-mail\"}", "e-mail",
                "{\"name\":\"A\",\"phone\":\"2025-2026\"}", "phone",
                "{\"name\":\"A\",\"linkedinUrl\":\"https://www.linkedin.com/company/acme\"}", "LinkedIn",
                "{\"name\":\"A\",\"status\":\"Hired\"}", "Status must be one of",
                "{\"name\":\"A\",\"jobId\":999999}", "not found",
                "{\"name\":\"" + "x".repeat(201) + "\"}", "too long",
                "{\"name\":\"A\",\"nextFollowUp\":\"tomorrow\"}", "date",
                "[1,2]", "JSON");
        for (Map.Entry<String, String> e : bad.entrySet()) {
            mvc.perform(write(post("/api/contacts"), e.getKey()))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString(e.getValue())));
        }
        assertThat(contacts.count()).isZero();
    }

    @Test
    void capturedContactsMergeWithoutOverwriting() {
        Job j = job("Salesforce Developer", "Globex");
        Contact typed = mine("Ravi (typed)");
        typed.setEmail("ravi@globex.com");
        typed.setStatus(Contact.REPLIED);
        typed.setNotes("mine");
        contacts.save(typed);

        Contact cand = new Contact();
        cand.setOwnerUserId(me.getId());
        cand.setName("Ravi Kumar");
        cand.setEmail("RAVI@globex.com");
        cand.setPhone("+91 99887 76655");
        cand.setRole("Talent Acquisition");
        cand.setNotes("from post");
        cand.setSource(Contact.SOURCE_POST);
        cand.setJobId(j.getId());
        Contact merged = service.upsertCaptured(cand);
        assertThat(merged.getId()).isEqualTo(typed.getId());
        assertThat(merged.getName()).isEqualTo("Ravi (typed)");
        assertThat(merged.getPhone()).isEqualTo("+919988776655");
        assertThat(merged.getRole()).isEqualTo("Talent Acquisition");
        assertThat(merged.getStatus()).isEqualTo(Contact.REPLIED);
        assertThat(merged.getNotes()).isEqualTo("mine");
        assertThat(merged.getJobId()).isEqualTo(j.getId());
        assertThat(merged.getCompany()).isEqualTo("Globex");

        // same phone, other form -> same contact; a new LinkedIn-only person -> new contact
        Contact byPhone = new Contact();
        byPhone.setOwnerUserId(me.getId());
        byPhone.setPhone("09988776655");
        assertThat(service.upsertCaptured(byPhone).getId()).isEqualTo(typed.getId());
        Contact other = new Contact();
        other.setOwnerUserId(me.getId());
        other.setLinkedinUrl("https://www.linkedin.com/in/meera-k");
        other.setSource(Contact.SOURCE_EMAIL);
        Contact saved = service.upsertCaptured(other);
        assertThat(saved.getId()).isNotEqualTo(typed.getId());
        assertThat(saved.getStatus()).isEqualTo(Contact.TO_CONTACT);
        assertThat(saved.getSource()).isEqualTo("email");
        assertThat(saved.getOwnerUserId()).isEqualTo(me.getId());
        assertThat(service.upsertCaptured(new Contact())).isNull();               // no owner, no details: nothing saved
        assertThat(contacts.count()).isEqualTo(2);
    }

    @Test
    void csvIsEscapedLikeTheJobExport() throws Exception {
        Contact c = mine("=HYPERLINK(\"http://x\")");
        c.setNotes("line1\nline2, \"quoted\"");
        c.setPhone("+919876543210");
        contacts.save(c);
        byte[] csv = mvc.perform(get("/api/contacts/export.csv").with(as(me)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        assertThat(csv[0]).isEqualTo((byte) 0xEF);
        String text = new String(csv, 3, csv.length - 3, StandardCharsets.UTF_8);
        assertThat(text).startsWith("Name,Role,Company,");
        assertThat(text).contains("\"'=HYPERLINK(\"\"http://x\"\")\"", "\"'+919876543210\"", "\"line1 line2, \"\"quoted\"\"\"");
        for (String v : new String[] {"=1+1", "+1", "-1", "@x", "\tx", "a\"b", "a\r\nb", null, ""}) {
            assertThat(ContactsController.cell(v)).isEqualTo(ExportControllerAccess.cell(v));
        }
    }
}
