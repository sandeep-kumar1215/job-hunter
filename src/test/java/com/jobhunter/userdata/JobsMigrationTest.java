package com.jobhunter.userdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import com.jobhunter.model.ApplicationEvent;
import com.jobhunter.model.Job;
import com.jobhunter.model.JobStatus;
import com.jobhunter.model.MailAccount;
import com.jobhunter.model.ProfileSetting;
import com.jobhunter.model.Skill;
import com.jobhunter.repo.ApplicationEventRepository;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.repo.MailAccountRepository;
import com.jobhunter.repo.ProfileSettingRepository;
import com.jobhunter.repo.SkillRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserService;
import com.jobhunter.security.FirstAdminCreatedEvent;
import com.jobhunter.service.ProfileService;

/**
 * The single-user version's data (job statuses and notes, skills, profile, application events, mailboxes) becomes
 * the first admin's when the setup creates him, and running the migration again changes nothing.
 * Its own empty database: the setup works only while no account exists.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:jobs-migration-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",               // never read the real config/local.yml in tests
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "logging.file.name=",
        "jobhunter.research.downloads-file="
})
class JobsMigrationTest {

    private static final Instant APPLIED_AT = Instant.parse("2026-12-01T10:00:00Z");
    private static final Instant CHANGED_AT = Instant.parse("2026-12-05T10:00:00Z");

    @Autowired AppUserService users;
    @Autowired JobsMigration migration;
    @Autowired JobRepository jobs;
    @Autowired UserJobRepository userJobs;
    @Autowired SkillRepository skills;
    @Autowired ProfileSettingRepository profiles;
    @Autowired ApplicationEventRepository events;
    @Autowired MailAccountRepository mailboxes;
    @Autowired ProfileService profileService;
    @Autowired JdbcTemplate jdbc;

    /** A job as the single-user version stored it: its status and notes on the job row itself. */
    private Job oldJob(String title, JobStatus status, String notes) {
        Job j = TestData.job("Acme", title, "Pune", "Java");
        j.setLegacyStatus(status);
        j.setLegacyNotes(notes);
        if (status != JobStatus.NEW) {
            j.setLegacyAppliedAt(APPLIED_AT);
            j.setLegacyStatusChangedAt(CHANGED_AT);
        }
        return jobs.save(j);
    }

    private Skill ownerlessSkill(String name) {
        Skill s = new Skill();
        s.setName(name);
        s.setKeyName(name.toLowerCase());
        s.setWeight(9);
        s.setCreatedAt(Instant.now());
        return skills.save(s);
    }

    @Test
    void theOldDataBelongsToTheAdminAfterTheSetupAndARerunChangesNothing() {
        // Arrange: what the single-user version left behind
        Job applied = oldJob("Java Developer", JobStatus.APPLIED, "Referral from Priya");
        Job noted = oldJob("Backend Engineer", JobStatus.NEW, "Ask about remote work");
        Job untouched = oldJob("SDE 1", JobStatus.NEW, null);
        Job saved = oldJob("Platform Engineer", JobStatus.SAVED, null);
        Job hidden = oldJob("Support Engineer", JobStatus.HIDDEN, null);
        Skill kotlin = ownerlessSkill("Kotlin");
        ProfileSetting oldProfile = new ProfileSetting(ProfileSetting.LEGACY_ID);
        oldProfile.setMinExperience(2);
        oldProfile.setMaxExperience(5);
        profiles.save(oldProfile);
        ApplicationEvent event = new ApplicationEvent();
        event.setJobId(applied.getId());
        event.setKind(ApplicationEvent.Kind.APPLIED);
        event.setOrigin("email");
        event.setOccurredAt(APPLIED_AT);
        Long eventId = events.save(event).getId();
        MailAccount box = new MailAccount();
        box.setHost("imap.gmail.com");
        box.setUsername("alerts@example.com");
        Long boxId = mailboxes.save(box).getId();

        // Act: the setup creates the admin (the migration runs inside it), then the migration runs once more
        AppUser admin = users.createFirstAdmin("owner", "Owner", "correct-horse-7");
        Long adminId = admin.getId();
        migration.onFirstAdminCreated(new FirstAdminCreatedEvent(adminId));

        // Assert: statuses and notes are his rows; a job he never touched has none
        UserJob appliedState = userJobs.findByUserIdAndJobId(adminId, applied.getId()).orElseThrow();
        assertThat(appliedState.getStatus()).isEqualTo(JobStatus.APPLIED);
        assertThat(appliedState.getNotes()).isEqualTo("Referral from Priya");
        assertThat(appliedState.getAppliedAt()).isEqualTo(APPLIED_AT);
        assertThat(appliedState.getStatusChangedAt()).isEqualTo(CHANGED_AT);
        assertThat(userJobs.findByUserIdAndJobId(adminId, noted.getId()).orElseThrow().getNotes()).isEqualTo("Ask about remote work");
        assertThat(userJobs.findByUserIdAndJobId(adminId, untouched.getId())).isEmpty();
        // the old SAVED / HIDDEN statuses became his flags, with the stage NEW
        UserJob savedState = userJobs.findByUserIdAndJobId(adminId, saved.getId()).orElseThrow();
        assertThat(savedState.isSaved()).isTrue();
        assertThat(savedState.getStatus()).isEqualTo(JobStatus.NEW);
        UserJob hiddenState = userJobs.findByUserIdAndJobId(adminId, hidden.getId()).orElseThrow();
        assertThat(hiddenState.isHidden()).isTrue();
        assertThat(hiddenState.getStatus()).isEqualTo(JobStatus.NEW);
        assertThat(appliedState.isSaved()).isFalse();
        assertThat(userJobs.findAll()).hasSize(4);                     // the rerun copied nothing twice
        // ... and so are his skills (no defaults added on top of his own), profile, events and mailboxes
        assertThat(skills.findByUserIdOrderByWeightDescNameAsc(adminId)).extracting(Skill::getId).containsExactly(kotlin.getId());
        assertThat(profiles.findById(adminId).orElseThrow().getMinExperience()).isEqualTo(2);
        assertThat(events.findById(eventId).orElseThrow().getUserId()).isEqualTo(adminId);
        assertThat(mailboxes.findById(boxId).orElseThrow().getOwnerUserId()).isEqualTo(adminId);
    }

    @Test
    void theOldSkillRuleIsDroppedSoTwoUsersMayHaveTheSameSkill() {
        // The single-user version's rule, as Hibernate created it there: a skill name only once for everybody
        jdbc.execute("alter table skill add constraint ix_skill_key unique (key_name)");
        Long first = skills.saveAndFlush(skillOf(1001L, "Rust")).getId();
        assertThatThrownBy(() -> skills.saveAndFlush(skillOf(1002L, "Rust"))).isNotNull();

        migration.dropOldSkillRule();

        Long second = skills.saveAndFlush(skillOf(1002L, "Rust")).getId();
        assertThat(skills.findAll()).extracting(Skill::getId).contains(first, second);
    }

    private static Skill skillOf(Long userId, String name) {
        Skill s = new Skill();
        s.setUserId(userId);
        s.setName(name);
        s.setKeyName(name.toLowerCase());
        s.setCreatedAt(Instant.now());
        return s;
    }

    @Test
    void anAdminOfANewInstallationGetsTheSkillsOfApplicationYml() {
        Long newAdmin = 5005L;

        int seeded = profileService.seedDefaultSkills(newAdmin);

        List<Skill> defaults = skills.findByUserIdOrderByWeightDescNameAsc(newAdmin);
        assertThat(defaults).hasSize(seeded);
        assertThat(defaults).extracting(Skill::getKeyName).contains("java", "spring boot");
        assertThat(defaults).filteredOn(Skill::isCore).extracting(Skill::getKeyName).contains("java");
    }
}
