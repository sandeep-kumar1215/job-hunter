package com.jobhunter.contacts;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import com.jobhunter.research.CompanyListMigration;
import com.jobhunter.research.ResearchList;
import com.jobhunter.research.ResearchMigration;
import com.jobhunter.research.ResearchRow;
import com.jobhunter.research.ResearchRowRepository;
import com.jobhunter.research.ResearchService;
import com.jobhunter.research.ResearchStatus;
import com.jobhunter.research.ResearchStatusRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserService;
import com.jobhunter.security.FirstAdminCreatedEvent;

/**
 * When the first admin is created on a database from before users existed, the old contacts and Company-list
 * statuses become his: captured contacts wait for approval, typed ones stay private, and only statuses set in the app
 * are copied. Running the migration again changes nothing. A fresh database of its own (no account may exist yet).
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:first-admin-migration-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "jobhunter.research.downloads-file=",
        "jobhunter.research.file=target/test-research/none.xlsx",
        "logging.file.name="
})
class FirstAdminMigrationTest {

    @Autowired AppUserService users;
    @Autowired ContactRepository contacts;
    @Autowired ContactsMigration contactsMigration;
    @Autowired ResearchRowRepository researchRows;
    @Autowired ResearchStatusRepository researchStatuses;
    @Autowired ResearchMigration researchMigration;
    @Autowired ResearchService research;
    @Autowired CompanyListMigration listMigration;

    private Contact oldContact(String name, String source) {
        Contact c = new Contact();
        c.setName(name);
        c.setEmail(name.toLowerCase().replace(' ', '.') + "@acme.example");
        c.setSource(source);
        c.setOwnerUserId(null);                                     // saved before users existed
        c.setVisibility(null);
        c.setCreatedAt(Instant.now());
        return contacts.save(c);
    }

    private ResearchRow oldRow(int rank, String company, String status, String sheetStatus, Instant setInApp) {
        ResearchRow r = new ResearchRow();
        r.setList(ResearchList.SALESFORCE);
        r.setRank(rank);
        r.setCompany(company);
        r.setCompanyKey(company.toLowerCase());
        r.setMyStatus(status);
        r.setSheetStatus(sheetStatus);
        r.setStatusChangedAt(setInApp);
        return researchRows.save(r);
    }

    @SuppressWarnings("unchecked")
    private String statusShown(Long userId, String company) {
        List<Map<String, Object>> rows = (List<Map<String, Object>>) research.list(ResearchList.SALESFORCE, userId).get("rows");
        return rows.stream().filter(m -> company.equals(m.get("company"))).findFirst().orElseThrow().get("myStatus").toString();
    }

    @Test
    void theOldDataBecomesTheFirstAdminsAndASecondRunChangesNothing() {
        Contact typed = oldContact("Typed Person", Contact.SOURCE_MANUAL);
        Contact fromPost = oldContact("Post Person", Contact.SOURCE_POST);
        Contact fromMail = oldContact("Mail Person", Contact.SOURCE_EMAIL);
        Instant setInApp = Instant.parse("2026-12-20T10:00:00Z");
        ResearchRow appStatus = oldRow(1, "Atlassian", "Referral asked", "Not checked", setInApp);
        ResearchRow sheetStatus = oldRow(2, "Globex", "Interested", "Interested", null);
        listMigration.migrate();                                   // at start-up: the rows from before get their list

        AppUser admin = users.createFirstAdmin("owner", "The Owner", "owner-password-1");   // runs both migrations

        assertThat(contacts.findById(typed.getId()).orElseThrow().getVisibility()).isEqualTo(ContactVisibility.PRIVATE);
        assertThat(contacts.findById(fromPost.getId()).orElseThrow().getVisibility()).isEqualTo(ContactVisibility.SUGGESTED);
        assertThat(contacts.findById(fromMail.getId()).orElseThrow().getVisibility()).isEqualTo(ContactVisibility.SUGGESTED);
        assertThat(contacts.findAll()).allSatisfy(c -> assertThat(c.getOwnerUserId()).isEqualTo(admin.getId()));

        List<ResearchStatus> moved = researchStatuses.findByUserId(admin.getId());
        assertThat(moved).singleElement().satisfies(s -> {
            assertThat(s.getRowId()).isEqualTo(appStatus.getId());
            assertThat(s.getStatus()).isEqualTo("Referral asked");
            assertThat(s.getChangedAt()).isEqualTo(setInApp);
        });
        assertThat(statusShown(admin.getId(), "Atlassian")).isEqualTo("Referral asked");
        assertThat(statusShown(admin.getId(), "Globex")).isEqualTo("Interested");     // the workbook's value
        AppUser visitor = users.registerVisitor("first-visitor", "First Visitor", null, "visitor-password-1");
        assertThat(statusShown(visitor.getId(), "Atlassian")).isEqualTo("Not checked");
        assertThat(statusShown(visitor.getId(), "Globex")).isEqualTo("Not checked");

        // A second run (e.g. after a crash) copies nothing twice and changes no visibility
        contacts.save(contacts.findById(fromPost.getId()).map(c -> {
            c.setVisibility(ContactVisibility.PUBLIC);
            return c;
        }).orElseThrow());
        FirstAdminCreatedEvent again = new FirstAdminCreatedEvent(admin.getId());
        contactsMigration.onFirstAdminCreated(again);
        researchMigration.onFirstAdminCreated(again);
        assertThat(contacts.findById(fromPost.getId()).orElseThrow().getVisibility()).isEqualTo(ContactVisibility.PUBLIC);
        assertThat(researchStatuses.findByUserId(admin.getId())).hasSize(1);
        assertThat(researchStatuses.existsByUserIdAndRowId(admin.getId(), sheetStatus.getId())).isFalse();
    }
}
