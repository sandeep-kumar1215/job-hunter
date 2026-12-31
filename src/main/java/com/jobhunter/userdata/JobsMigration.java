package com.jobhunter.userdata;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.model.Job;
import com.jobhunter.model.JobStatus;
import com.jobhunter.model.ProfileSetting;
import com.jobhunter.model.Skill;
import com.jobhunter.repo.ApplicationEventRepository;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.repo.MailAccountRepository;
import com.jobhunter.repo.ProfileSettingRepository;
import com.jobhunter.repo.SkillRepository;
import com.jobhunter.security.FirstAdminCreatedEvent;
import com.jobhunter.service.ProfileService;
import com.jobhunter.service.SettingsStore;
import com.jobhunter.util.Text;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * One-time move of the single-user data to the first admin, when the setup creates him:
 * job statuses, notes and dates become his UserJob rows; skills, profile, application events and mailboxes become
 * his; a new installation gives him the skills of application.yml. His scores (JobMatch) are then computed in the
 * background. Safe to run twice: rows that already have an owner are never touched, and a flag records the run.
 */
@Component
public class JobsMigration {

    private static final Logger log = LoggerFactory.getLogger(JobsMigration.class);

    /** AppSetting that marks the jobs part of the multi-user migration as done. */
    static final String DONE_FLAG = "migration.multiuser.jobs.done";

    private final JobRepository jobs;
    private final UserJobRepository userJobs;
    private final SkillRepository skills;
    private final ProfileSettingRepository profiles;
    private final ApplicationEventRepository events;
    private final MailAccountRepository mailboxes;
    private final ProfileService profileService;
    private final SettingsStore settings;
    private final ApplicationEventPublisher publisher;

    @PersistenceContext
    private EntityManager em;

    public JobsMigration(JobRepository jobs, UserJobRepository userJobs, SkillRepository skills,
                         ProfileSettingRepository profiles, ApplicationEventRepository events, MailAccountRepository mailboxes,
                         ProfileService profileService, SettingsStore settings, ApplicationEventPublisher publisher) {
        this.jobs = jobs;
        this.userJobs = userJobs;
        this.skills = skills;
        this.profiles = profiles;
        this.events = events;
        this.mailboxes = mailboxes;
        this.profileService = profileService;
        this.settings = settings;
        this.publisher = publisher;
    }

    /**
     * The single-user version made skill names unique for everybody (Hibernate created that rule as the unique
     * constraint "ix_skill_key"); now each user has his own list, so the old rule must go. Plain SQL that H2 and
     * PostgreSQL both understand; it does nothing when the rule is not there (a new database).
     */
    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void dropOldSkillRule() {
        em.createNativeQuery("alter table skill drop constraint if exists ix_skill_key").executeUpdate();
        em.createNativeQuery("drop index if exists ix_skill_key").executeUpdate();
    }

    /** Runs inside the setup's transaction: when it fails, the admin is not created either and setup can be retried. */
    @EventListener
    @Transactional
    public void onFirstAdminCreated(FirstAdminCreatedEvent event) {
        Long adminId = event.adminId();
        if (settings.get(DONE_FLAG).isPresent()) return;
        int states = moveJobStates(adminId);
        int skillCount = moveSkills(adminId);
        boolean profileCopied = moveProfile(adminId);
        int eventCount = events.assignOwnerless(adminId);
        int mailboxCount = mailboxes.assignOwnerless(adminId);
        if (!skills.existsByUserId(adminId)) skillCount = profileService.seedDefaultSkills(adminId);
        settings.set(DONE_FLAG, Instant.now().toString());
        // His scores are computed after the setup is saved (RescoreService listens after the commit)
        publisher.publishEvent(new ProfileChangedEvent(adminId));
        log.info("Jobs: {} job status(es)/notes, {} skill(s), {} application event(s), {} mailbox(es){} now belong to the admin",
                states, skillCount, eventCount, mailboxCount, profileCopied ? " and the profile" : "");
    }

    /** Old Job status / notes / dates become the admin's UserJob rows (only jobs he had acted on or written notes for). */
    private int moveJobStates(Long adminId) {
        int moved = 0;
        for (Job j : jobs.findWithLegacyState()) {
            if (copyState(adminId, j)) moved++;
        }
        return moved;
    }

    private boolean copyState(Long adminId, Job j) {
        boolean hasNotes = !Text.blank(j.getLegacyNotes());
        if (j.getLegacyStatus() == JobStatus.NEW && !hasNotes) return false;
        if (userJobs.findByUserIdAndJobId(adminId, j.getId()).isPresent()) return false;   // moved before
        UserJob state = new UserJob(adminId, j.getId());
        // Saving and hiding are flags now (SavedHiddenMigration): the old SAVED / HIDDEN set them, the stage stays NEW
        if (j.getLegacyStatus() == JobStatus.SAVED) state.setSaved(true);
        else if (j.getLegacyStatus() == JobStatus.HIDDEN) state.setHidden(true);
        else state.setStatus(j.getLegacyStatus());
        state.setNotes(hasNotes ? Text.cut(j.getLegacyNotes(), UserJob.MAX_NOTES) : null);
        state.setAppliedAt(j.getLegacyAppliedAt());
        if (j.getLegacyStatus() != JobStatus.NEW) {
            // Applications are listed by this date, so every status gets one
            state.setStatusChangedAt(j.getLegacyStatusChangedAt() != null ? j.getLegacyStatusChangedAt() : j.getFirstSeen());
        }
        userJobs.save(state);
        return true;
    }

    /** Skills without an owner (the single-user list) become the admin's. */
    private int moveSkills(Long adminId) {
        List<Skill> ownerless = skills.findByUserIdIsNull();
        for (Skill s : ownerless) s.setUserId(adminId);
        skills.saveAll(ownerless);
        return ownerless.size();
    }

    /**
     * The single-user profile row has id 1, so it already belongs to an admin whose id is 1. An admin with another
     * id (a setup that was retried uses up an id) gets a copy, and the old row goes.
     */
    private boolean moveProfile(Long adminId) {
        if (adminId == ProfileSetting.LEGACY_ID) return false;
        Optional<ProfileSetting> legacy = profiles.findById(ProfileSetting.LEGACY_ID);
        if (legacy.isEmpty() || profiles.existsById(adminId)) return false;
        ProfileSetting old = legacy.get();
        ProfileSetting copy = new ProfileSetting(adminId);
        copy.setMinExperience(old.getMinExperience());
        copy.setMaxExperience(old.getMaxExperience());
        copy.setExtraSearchTerms(old.getExtraSearchTerms());
        copy.setMaxSearchTerms(old.getMaxSearchTerms());
        copy.setSkillMode(old.isSkillMode());
        copy.setGeneralSearchTerms(old.getGeneralSearchTerms());
        profiles.save(copy);
        profiles.delete(old);
        return true;
    }
}
