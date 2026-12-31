package com.jobhunter.contacts;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.jobhunter.model.Job;
import com.jobhunter.model.MailAccount;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.repo.MailAccountRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserService;
import com.jobhunter.util.Text;

/**
 * Saves the HR / recruiter contacts named in a job post (pasted, or sent to the bot) or in a recruiter e-mail of the
 * admin's mailboxes, linked to that job. They belong to the admin and wait for his approval for the HR directory
 * (SUGGESTED); a person he already has is merged into his own contact. Only the post's or mail's own text is read
 * (no look-ups anywhere). Never throws into the import: a contact that cannot be saved is skipped, and it is saved in
 * its own transaction after the job's, so it can never undo the job.
 */
@Service
public class ContactCapture {

    private static final Logger log = LoggerFactory.getLogger(ContactCapture.class);

    private final ContactService contacts;
    private final TransactionTemplate tx;
    private final JobRepository jobs;
    private final MailAccountRepository mailboxes;
    private final AppUserService users;

    public ContactCapture(ContactService contacts, PlatformTransactionManager txManager, JobRepository jobs,
                          MailAccountRepository mailboxes, AppUserService users) {
        this.contacts = contacts;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.jobs = jobs;
        this.mailboxes = mailboxes;
        this.users = users;
    }

    /**
     * The sender of an application e-mail (confirmation, assessment, interview, rejection, offer, viewed) as a contact,
     * for that job (or only its company). Only the sender's address, display name and own signature are read
     * (ContactExtractor.fromEmail); your own mailboxes are never captured. Never throws.
     *
     * @param company the classifier's company, used when there is no job (or the job names none)
     */
    public void captureEmail(Job jobOrNull, String company, String fromHeader, String bodyText, String subject) {
        try {
            Optional<ContactExtractor.Found> found = ContactExtractor.fromEmail(fromHeader, bodyText, ownAddresses());
            if (found.isEmpty()) return;
            ContactExtractor.Found f = found.get();
            Contact c = new Contact();
            c.setName(f.name());
            c.setRole(f.role());
            c.setEmail(f.email());
            c.setPhone(f.phone());
            c.setLinkedinUrl(f.linkedinUrl());
            String jobCompany = jobOrNull == null ? null : jobOrNull.getCompany();
            c.setCompany(!Text.blank(jobCompany) && !"Unknown company".equals(jobCompany) ? jobCompany
                    : Text.blank(company) ? null : company.strip());
            c.setSource(Contact.SOURCE_EMAIL);
            c.setSourceDetail(emailDetail(subject));
            c.setJobId(jobOrNull == null ? null : jobOrNull.getId());
            afterCommit(() -> save(List.of(c)));
        } catch (RuntimeException e) {
            log.debug("The sender of an e-mail was not captured: {}", e.toString());
        }
    }

    /** As above, for the job with this id (null: the mail is not linked to a job). Never throws. */
    public void captureStatusMail(Long jobId, String company, String fromHeader, String bodyText, String subject) {
        try {
            Job job = jobId == null ? null : jobs.findById(jobId).orElse(null);
            captureEmail(job, company, fromHeader, bodyText, subject);
        } catch (RuntimeException e) {
            log.debug("The sender of an e-mail was not captured: {}", e.toString());
        }
    }

    /** "E-mail: Interview invitation - Java Developer" (the subject cut to 120 characters). */
    static String emailDetail(String subject) {
        String s = subject == null ? "" : subject.replaceAll("\\s+", " ").strip();
        return s.isEmpty() ? "E-mail" : "E-mail: " + Text.cut(s, 120);
    }

    /** The addresses (and iCloud user names) of your mailboxes. */
    private Set<String> ownAddresses() {
        Set<String> own = new HashSet<>();
        try {
            for (MailAccount a : mailboxes.findAll()) {
                if (!Text.blank(a.getUsername())) own.add(a.getUsername().strip().toLowerCase(Locale.ROOT));
            }
        } catch (RuntimeException e) {
            log.debug("Mailboxes not read: {}", e.toString());
        }
        return own;
    }

    /** The contacts in a post, for a job that is already saved (it has an id). */
    public void capturePost(Job job, String text) {
        capturePost(job, text, job == null ? null : job.getSource(), job == null ? null : job.getSourceDetail());
    }

    /** As above; {@code source} / {@code sourceDetail} say where this copy of the post came from ("paste", "telegram-bot"). */
    public void capturePost(Job job, String text, String source, String sourceDetail) {
        try {
            if (job == null || job.getId() == null || text == null || text.isBlank()) return;
            List<Contact> candidates = new ArrayList<>();
            for (ContactExtractor.Found f : ContactExtractor.fromPost(text)) {
                Contact c = new Contact();
                c.setName(f.name());
                c.setRole(f.role());
                c.setEmail(f.email());
                c.setPhone(f.phone());
                c.setLinkedinUrl(f.linkedinUrl());
                c.setCompany(job.getCompany());
                c.setSource(Contact.SOURCE_POST);
                c.setSourceDetail(postDetail(source, sourceDetail));
                c.setJobId(job.getId());
                candidates.add(c);
            }
            if (!candidates.isEmpty()) afterCommit(() -> save(candidates));
        } catch (RuntimeException e) {
            log.debug("Contacts of job {} not captured: {}", job == null ? null : job.getId(), e.toString());
        }
    }

    /** "WhatsApp paste", "Pasted post", "Telegram @channel". */
    static String postDetail(String source, String detail) {
        String d = detail == null ? "" : detail.trim();
        if ("telegram-bot".equals(source)) return d.isEmpty() ? "Telegram" : "Telegram " + d;
        if (d.isEmpty() || d.equalsIgnoreCase("pasted")) return "Pasted post";
        return d.toLowerCase(java.util.Locale.ROOT).contains("paste") ? d : d + " paste";
    }

    /** Runs after the caller's transaction has committed (so the job exists for everyone), or now without one. */
    private static void afterCommit(Runnable work) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    work.run();
                }
            });
        } else {
            work.run();
        }
    }

    /** Saves the candidates as the admin's contacts, waiting for his approval for the HR directory. */
    private void save(List<Contact> candidates) {
        Long adminId = adminIdOrNull();
        if (adminId == null) {
            log.debug("No admin account yet: {} captured contact(s) not saved", candidates.size());
            return;
        }
        for (Contact c : candidates) {
            try {
                c.setOwnerUserId(adminId);
                c.setVisibility(ContactVisibility.SUGGESTED);
                tx.executeWithoutResult(s -> contacts.upsertCaptured(c));
            } catch (RuntimeException e) {
                log.debug("A captured contact was not saved: {}", e.toString());
            }
        }
    }

    /** The admin owns every captured contact; null before the first start's setup created him. */
    private Long adminIdOrNull() {
        try {
            AppUser admin = users.admin();
            return admin == null ? null : admin.getId();
        } catch (RuntimeException e) {
            log.debug("The admin account was not read: {}", e.toString());
            return null;
        }
    }
}
