package com.jobhunter.service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Example;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.model.ApplicationEvent;
import com.jobhunter.model.ApplicationEvent.Kind;
import com.jobhunter.model.Company;
import com.jobhunter.model.Job;
import com.jobhunter.model.JobStatus;
import com.jobhunter.repo.ApplicationEventRepository;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.userdata.JobMatchService;
import com.jobhunter.userdata.UserJob;
import com.jobhunter.userdata.UserJobRepository;
import com.jobhunter.util.Text;

/**
 * Keeps one user's applications up to date from e-mails (and from what he marks himself). The jobs are the shared
 * catalogue; the stage of each application is the user's own UserJob row.
 * The stage only moves forward, and the user's saved and hidden flags are never touched (an e-mail about a saved or
 * hidden job moves its stage and leaves both flags as they are); e-mails that cannot be matched safely are kept under
 * "Other application e-mails".
 */
@Service
public class ApplicationTracker {

    /** What an e-mail told us about one application. */
    public record StatusMail(Kind kind, String company, String title, String subject, String sender, Instant when,
                             String accountLabel, String jobLink, String snippet) {}

    /** Applications still in progress (a rejection or a missing title never links to a merely saved job). */
    private static final Set<JobStatus> OPEN = EnumSet.of(JobStatus.APPLIED, JobStatus.ASSESSMENT, JobStatus.INTERVIEW, JobStatus.OFFER);
    /** Every application stage: with the saved jobs, the jobs you acted on (see candidates). */
    private static final Set<JobStatus> APPLICATION_STAGES = EnumSet.of(JobStatus.APPLIED, JobStatus.ASSESSMENT,
            JobStatus.INTERVIEW, JobStatus.OFFER, JobStatus.REJECTED);
    /** Title of an application made from a mail that named no job title (see createJob). */
    private static final String PLACEHOLDER = "Application at ";
    /** Source of the jobs made from application e-mails (createJob): such a job holds the e-mail's text. */
    public static final String CREATED_SOURCE = "email:application";
    /** How many jobs one company search returns (JobRepository.findTop100ByCompany...). */
    private static final int COMPANY_SEARCH_LIMIT = 100;
    /** Company names too common to be recognised in a mail's text on their own ("Reply" would claim every no-reply mail). */
    private static final Set<String> COMMON_NAMES = Set.of("reply", "noreply", "team", "jobs", "job", "careers", "career", "apply",
            "hire", "hiring", "talent", "people", "global", "india", "one", "labs", "digital", "tech", "data", "cloud", "systems",
            "solutions", "services", "consulting", "company", "interview", "application", "group", "network", "health", "energy",
            "capital", "partners", "ventures", "media", "studio", "works", "first", "next", "open", "smart", "bright", "true",
            "unknown company");
    /**
     * Words after a company name that make it a skill or part of a job title, not the employer: "Salesforce Developer",
     * "SAP consultant", "Oracle DBA", "AWS certified", "Microsoft Dynamics", "Google Cloud".
     */
    private static final Set<String> SKILL_WORDS = Set.of("developer", "developers", "development", "dev", "engineer",
            "engineers", "engineering", "admin", "admins", "administrator", "administrators", "administration", "consultant",
            "consultants", "consulting", "architect", "architects", "analyst", "analysts", "lead", "leads", "specialist",
            "specialists", "expert", "experts", "tester", "testers", "testing", "qa", "programmer", "programmers", "certified",
            "certification", "certifications", "crm", "cpq", "platform", "cloud", "clouds", "commerce", "marketing", "service",
            "sales", "field", "health", "experience", "apex", "lightning", "lwc", "visualforce", "soql", "flow", "flows",
            "integration", "integrations", "implementation", "skills", "skill", "professional", "professionals", "technical",
            "functional", "support", "business", "dynamics", "erp", "hcm", "hana", "abap", "fico", "basis", "dba", "database",
            "devops", "data", "analytics", "sdk", "api", "apis", "stack", "role", "roles", "position", "positions", "job", "jobs",
            "opening", "openings", "vacancy", "vacancies", "project", "projects", "module", "modules", "ecosystem", "partner",
            "partners", "practice", "industries", "omnistudio", "vlocity", "mulesoft", "tableau", "einstein", "fusion", "ebs",
            "apps", "products", "product", "tools", "tool", "solution");

    /** One user's state of some jobs, loaded in one query (a job without a UserJob row is NEW, not saved, not hidden). */
    private record UserStates(Map<Long, UserJob> byJobId) {
        /** The application stage. */
        JobStatus status(Job j) {
            UserJob u = byJobId.get(j.getId());
            return u == null ? JobStatus.NEW : u.getStatus();
        }

        boolean saved(Job j) {
            UserJob u = byJobId.get(j.getId());
            return u != null && u.isSaved();
        }

        /** The user did something with the job: applied (any stage), saved or hid it. */
        boolean actedOn(Job j) {
            UserJob u = byJobId.get(j.getId());
            return u != null && (u.getStatus() != JobStatus.NEW || u.isSaved() || u.isHidden());
        }

        /**
         * An application in progress; with savedCounts, also a job he saved but has not applied to yet (for a
         * confirmation or a "viewed" notice that names no job title).
         */
        boolean inProgress(Job j, boolean savedCounts) {
            if (OPEN.contains(status(j))) return true;
            return savedCounts && saved(j) && status(j) == JobStatus.NEW;
        }

        Instant changedAt(Job j) {
            UserJob u = byJobId.get(j.getId());
            return u == null ? null : u.getStatusChangedAt();
        }

        /** Made from another user's application e-mail (this user has no row for it): never his to update. */
        boolean isOtherUsersApplication(Job j) {
            return CREATED_SOURCE.equals(j.getSource()) && !byJobId.containsKey(j.getId());
        }
    }

    private final JobRepository jobs;
    private final ApplicationEventRepository events;
    private final CompanyService companies;
    private final UserJobRepository userJobs;
    /** Scores a job this tracker creates (null when a test builds the tracker by hand). */
    private final JobMatchService jobMatches;

    /** For tests: jobs it creates are not scored. */
    public ApplicationTracker(JobRepository jobs, ApplicationEventRepository events, CompanyService companies,
                              UserJobRepository userJobs) {
        this(jobs, events, companies, userJobs, null);
    }

    @Autowired
    public ApplicationTracker(JobRepository jobs, ApplicationEventRepository events, CompanyService companies,
                              UserJobRepository userJobs, JobMatchService jobMatches) {
        this.jobs = jobs;
        this.events = events;
        this.companies = companies;
        this.userJobs = userJobs;
        this.jobMatches = jobMatches;
    }

    /** A status e-mail of the given user's mailbox. Returns the saved event, or null for a mail already recorded. */
    @Transactional
    public ApplicationEvent record(Long userId, StatusMail m) {
        Job job = findJob(userId, m).orElse(null);
        if (job == null) {
            // The same e-mail seen before (in another folder or mailbox, or before a re-scan) is listed once
            if (alreadyListed(userId, m)) return null;
            if (startsApplication(m)) job = createJob(m);
        } else {
            // The same news twice (two mailboxes, a reminder e-mail) is recorded once
            if (duplicate(userId, job.getId(), m)) return null;
            // An application made from a mail without a job title takes the first real title
            if (placeholder(job) && !Text.blank(m.title())) job.setTitle(Text.cut(m.title(), 300));
        }
        if (job != null) {
            UserJob state = stateOf(userId, job);
            advance(state, m.kind(), m.when());
            userJobs.save(state);
        }
        ApplicationEvent e = new ApplicationEvent();
        e.setUserId(userId);
        e.setJobId(job == null ? null : job.getId());
        e.setKind(m.kind());
        e.setCompany(Text.cut(Text.blank(m.company()) && job != null ? job.getCompany() : m.company(), 200));
        e.setTitle(Text.cut(Text.blank(m.title()) && job != null ? job.getTitle() : m.title(), 300));
        e.setSubject(Text.cut(m.subject(), 500));
        e.setSender(Text.cut(m.sender(), 200));
        e.setOrigin("email");
        e.setAccountLabel(Text.cut(m.accountLabel(), 80));
        e.setSnippet(Text.cut(m.snippet(), 600));
        e.setOccurredAt(m.when() == null ? Instant.now() : m.when());
        e.setCreatedAt(Instant.now());
        return events.save(e);
    }

    /** The user's timeline of each of the jobs, newest first (one query). */
    @Transactional(readOnly = true)
    public Map<Long, List<ApplicationEvent>> timelines(Long userId, Collection<Long> jobIds) {
        Map<Long, List<ApplicationEvent>> byJob = new LinkedHashMap<>();
        if (jobIds.isEmpty()) return byJob;
        for (ApplicationEvent e : events.findByUserIdAndJobIdInOrderByOccurredAtDesc(userId, jobIds)) {
            byJob.computeIfAbsent(e.getJobId(), id -> new ArrayList<>()).add(e);
        }
        return byJob;
    }

    /** The user's application e-mails that could not be linked to an application, newest first. */
    @Transactional(readOnly = true)
    public List<ApplicationEvent> unlinked(Long userId) {
        return events.findTop50ByUserIdAndJobIdIsNullOrderByOccurredAtDesc(userId);
    }

    /** The user's own row for the job (a new, unsaved one when he never changed it). */
    private UserJob stateOf(Long userId, Job job) {
        return userJobs.findByUserIdAndJobId(userId, job.getId()).orElseGet(() -> new UserJob(userId, job.getId()));
    }

    /**
     * True when the job was made from another user's application e-mail. It holds his e-mail's text, so it is his
     * alone: for everybody else it does not exist ("not found"), like any other user's record.
     */
    public boolean isOtherUsersApplicationJob(Long userId, Job job) {
        return CREATED_SOURCE.equals(job.getSource()) && userJobs.findByUserIdAndJobId(userId, job.getId()).isEmpty();
    }

    /**
     * Which e-mails may start a new application on their own. The others, when no tracked application matches, are
     * listed under "Other application e-mails" for you to review: "viewed" notices, offers for something you never
     * tracked (fake offers are common), and mails that name no company.
     */
    static boolean startsApplication(StatusMail m) {
        // (Not only confirmations: mailboxes are read newest first, so a rejection often arrives before its older
        // confirmation and must be able to start the application that the confirmation then joins.)
        if (m.kind() == Kind.VIEWED || m.kind() == Kind.NOTE || m.kind() == Kind.OFFER) return false;
        return IngestService.companyKey(m.company()).length() >= 2;
    }

    /** A note or status the user adds himself on the Applications tab. Empty when there is no such job. */
    @Transactional
    public Optional<ApplicationEvent> addManual(Long userId, Long jobId, Kind kind, String text) {
        Optional<Job> o = jobs.findById(jobId);
        if (o.isEmpty() || isOtherUsersApplicationJob(userId, o.get())) return Optional.empty();
        Job job = o.get();
        if (kind != Kind.NOTE) {
            UserJob state = stateOf(userId, job);
            advance(state, kind, Instant.now());
            userJobs.save(state);
        }
        ApplicationEvent e = new ApplicationEvent();
        e.setUserId(userId);
        e.setJobId(jobId);
        e.setKind(kind);
        e.setCompany(job.getCompany());
        e.setTitle(job.getTitle());
        e.setSubject(Text.cut(text, 500));
        e.setOrigin("manual");
        e.setOccurredAt(Instant.now());
        e.setCreatedAt(Instant.now());
        return Optional.of(events.save(e));
    }

    /** Called when a user changes a job's status by hand, so his timeline shows it too. */
    @Transactional
    public void statusChangedByHand(Long userId, Job job, UserJob state, JobStatus from, JobStatus to) {
        Kind kind = switch (to) {
            case APPLIED -> Kind.APPLIED;
            case ASSESSMENT -> Kind.ASSESSMENT;
            case INTERVIEW -> Kind.INTERVIEW;
            case OFFER -> Kind.OFFER;
            case REJECTED -> Kind.REJECTED;
            default -> null;
        };
        if (kind == null) return;
        if (to == JobStatus.APPLIED && state.getAppliedAt() == null) state.setAppliedAt(Instant.now());
        ApplicationEvent e = new ApplicationEvent();
        e.setUserId(userId);
        e.setJobId(job.getId());
        e.setKind(kind);
        e.setCompany(job.getCompany());
        e.setTitle(job.getTitle());
        e.setSubject("Marked " + to.name().toLowerCase() + " (was " + from.name().toLowerCase() + ")");
        e.setOrigin("manual");
        e.setOccurredAt(Instant.now());
        e.setCreatedAt(Instant.now());
        events.save(e);
    }

    /**
     * Moves the user's application forward: applied -> assessment -> interview -> offer; a rejection ends it unless
     * there is an offer. "Your application was viewed" proves you applied. Mailboxes are read newest first, so an
     * older rejection never undoes a newer step. Only the stage and its dates change: saved and hidden stay as they are.
     */
    static void advance(UserJob state, Kind kind, Instant when) {
        JobStatus cur = state.getStatus() == null ? JobStatus.NEW : state.getStatus();
        JobStatus target = switch (kind) {
            case APPLIED -> JobStatus.APPLIED;
            case VIEWED -> cur.stage() == 0 ? JobStatus.APPLIED : null;
            case ASSESSMENT -> JobStatus.ASSESSMENT;
            case INTERVIEW -> JobStatus.INTERVIEW;
            case OFFER -> JobStatus.OFFER;
            case REJECTED -> JobStatus.REJECTED;
            default -> null;
        };
        Instant at = when == null ? Instant.now() : when;
        if (kind == Kind.APPLIED || (target != null && state.getAppliedAt() == null)) {
            if (state.getAppliedAt() == null || at.isBefore(state.getAppliedAt())) state.setAppliedAt(at);
        }
        if (target == null) return;
        boolean move;
        if (target == JobStatus.REJECTED) {
            boolean olderNews = cur.stage() > 0 && state.getStatusChangedAt() != null && at.isBefore(state.getStatusChangedAt());
            move = cur != JobStatus.OFFER && cur != JobStatus.REJECTED && !olderNews;
        } else {
            move = target.stage() > cur.stage();
        }
        if (move) {
            state.setStatus(target);
            state.setStatusChangedAt(at);
        }
    }

    private Optional<Job> findJob(Long userId, StatusMail m) {
        if (!Text.blank(m.jobLink())) {
            Optional<Job> byLink = jobs.findFirstByUrl(Text.cut(m.jobLink(), 2000));
            // A link counts only for the same employer: rejection mails often link other open roles
            if (byLink.isPresent() && (Text.blank(m.company()) || sameCompany(byLink.get().getCompany(), m.company()))
                    && !isOtherUsersApplicationJob(userId, byLink.get())) return byLink;
        }
        String company = m.company();
        if (IngestService.companyKey(company).length() < 2) {
            // No company in the mail (Calendly, DocuSign, some rejections): an application in progress that the mail names.
            // Never for a rejection or an offer: a company merely mentioned in the text must not be rejected or offered.
            if (m.kind() == Kind.REJECTED || m.kind() == Kind.OFFER) return Optional.empty();
            company = trackedCompanyIn(userId, m.subject() + " " + m.snippet()).orElse(null);
            if (company == null) return Optional.empty();
        }
        String ck = IngestService.companyKey(company);
        if (ck.length() < 2) return Optional.empty();
        // Jobs at that company: the same name; a fuller name of it ("Accenture in India" for a mail from "Accenture");
        // a shorter one ("Infosys" for a mail from "Infosys BPM", "Amazon" for "Amazon Web Services") only when the job
        // title agrees, because the mail may well come from another company of the group
        List<Job> found = candidates(userId, ck);
        UserStates st = statesOf(userId, found);
        List<Job> same = new ArrayList<>(), fuller = new ArrayList<>(), shorter = new ArrayList<>();
        for (Job j : found) {
            if (st.isOtherUsersApplication(j)) continue;
            String jk = IngestService.companyKey(j.getCompany());
            if (jk.length() < 2) continue;
            if (jk.equals(ck)) same.add(j);
            else if (jk.startsWith(ck + " ")) fuller.add(j);
            else if (ck.startsWith(jk + " ")) shorter.add(j);
        }
        // A confirmation or a "viewed" notice may also be about a job you saved there
        boolean savedCounts = m.kind() == Kind.APPLIED || m.kind() == Kind.VIEWED;
        if (!Text.blank(m.title())) {
            Set<String> want = tokens(m.title());
            for (List<Job> tier : List.of(same, fuller, shorter)) {
                Job best = bestTitle(tier, want);
                if (best != null) return Optional.of(best);
            }
            // An application made earlier from a mail without a job title (the only one there) is this one
            return only(same.stream().filter(j -> placeholder(j) && takes(st, j, m, savedCounts)).toList());
        }
        // No title in the e-mail. This very e-mail recorded before (a copy in another folder or mailbox, a re-scan)?
        Optional<Job> seen = recordedOn(userId, st, Stream.concat(same.stream(), fuller.stream()).toList(), m);
        if (seen.isPresent()) return seen;
        // Only when exactly one application at that company is in progress (for a confirmation or a "viewed" notice,
        // a job you saved there counts too)
        for (List<Job> tier : List.of(same, fuller)) {
            List<Job> inProgress = tier.stream().filter(j -> st.inProgress(j, savedCounts)).toList();
            if (!inProgress.isEmpty()) return only(inProgress);
        }
        // ... or, with none in progress, exactly one closed after this mail was sent: mailboxes are read newest first,
        // so a rejection is often recorded before its older confirmation or interview invitation is read
        for (List<Job> tier : List.of(same, fuller)) {
            List<Job> closedLater = tier.stream().filter(j -> closedAfter(st, j, m)).toList();
            if (!closedLater.isEmpty()) return only(closedLater);
        }
        return Optional.empty();
    }

    /** The user's state of each of the jobs, in one query. */
    private UserStates statesOf(Long userId, Collection<Job> list) {
        List<Long> ids = list.stream().map(Job::getId).filter(Objects::nonNull).toList();
        Map<Long, UserJob> byJob = new HashMap<>();
        if (!ids.isEmpty()) {
            for (UserJob u : userJobs.findByUserIdAndJobIdIn(userId, ids)) byJob.put(u.getJobId(), u);
        }
        return new UserStates(byJob);
    }

    /** The jobs of the user's applications in these stages. */
    private List<Job> jobsInStatus(Long userId, Set<JobStatus> statuses) {
        return jobsOf(userJobs.findByUserIdAndStatusIn(userId, statuses));
    }

    /** The jobs the user acted on: his applications (every stage) and the jobs he saved. */
    private List<Job> jobsActedOn(Long userId) {
        return jobsOf(userJobs.findInStagesOrSaved(userId, APPLICATION_STAGES));
    }

    private List<Job> jobsOf(List<UserJob> states) {
        List<Long> ids = states.stream().map(UserJob::getJobId).toList();
        return ids.isEmpty() ? List.of() : jobs.findAllById(ids);
    }

    /** Jobs whose company contains the company's first word; the user's own applications too when a big employer has many jobs. */
    private List<Job> candidates(Long userId, String companyKey) {
        String probe = companyKey.split(" ")[0];
        List<Job> found = new ArrayList<>(jobs.findTop100ByCompanyContainingIgnoreCaseOrderByFirstSeenDesc(probe));
        if (found.size() >= COMPANY_SEARCH_LIMIT) {
            // The newest 100 jobs (alerts) can hide an application made weeks ago at Amazon, Infosys or Accenture
            for (Job j : jobsActedOn(userId)) {
                if (found.stream().noneMatch(x -> x == j || (x.getId() != null && x.getId().equals(j.getId())))) found.add(j);
            }
        }
        return found;
    }

    private static Job bestTitle(List<Job> tier, Set<String> want) {
        Job best = null;
        double bestScore = 0;
        for (Job j : tier) {
            double s = similarity(want, tokens(j.getTitle()));
            if (s > bestScore) { bestScore = s; best = j; }
        }
        return best != null && bestScore >= 0.5 ? best : null;
    }

    private static Optional<Job> only(List<Job> list) {
        return list.size() == 1 ? Optional.of(list.get(0)) : Optional.empty();
    }

    /** In progress, or closed (rejected) by news that is newer than this mail. */
    private static boolean takes(UserStates st, Job j, StatusMail m, boolean savedCounts) {
        return st.inProgress(j, savedCounts) || closedAfter(st, j, m);
    }

    private static boolean closedAfter(UserStates st, Job j, StatusMail m) {
        return st.status(j) == JobStatus.REJECTED && m.when() != null && st.changedAt(j) != null
                && !m.when().isAfter(st.changedAt(j));
    }

    /** An application this app made from a mail that named no job title ("Application at Acme"). */
    private static boolean placeholder(Job j) {
        return CREATED_SOURCE.equals(j.getSource()) && j.getTitle() != null && j.getTitle().startsWith(PLACEHOLDER);
    }

    /** The one application (of those given) whose timeline already holds this e-mail. */
    private Optional<Job> recordedOn(Long userId, UserStates st, List<Job> atCompany, StatusMail m) {
        if (m.when() == null) return Optional.empty();
        List<Job> acted = atCompany.stream().filter(j -> j.getId() != null && st.actedOn(j)).toList();
        if (acted.isEmpty()) return Optional.empty();
        String subj = subjectKey(m.subject());
        Set<Long> on = new LinkedHashSet<>();
        List<Long> ids = acted.stream().map(Job::getId).toList();
        for (ApplicationEvent e : events.findByUserIdAndJobIdInOrderByOccurredAtDesc(userId, ids)) {
            if (sameMail(e, m, subj)) on.add(e.getJobId());
        }
        if (on.size() != 1) return Optional.empty();
        Long id = on.iterator().next();
        return acted.stream().filter(j -> id.equals(j.getId())).findFirst();
    }

    /**
     * The same e-mail already listed for this user (linked to an application or not): same kind, sender, subject,
     * company and job title, within a day. (One Naukri mail lists several jobs, at the same company too: each is its
     * own application.)
     */
    private boolean alreadyListed(Long userId, StatusMail m) {
        if (m.when() == null) return false;
        ApplicationEvent probe = new ApplicationEvent();
        probe.setUserId(userId);
        probe.setKind(m.kind());
        probe.setSender(Text.cut(m.sender(), 200));
        String subj = subjectKey(m.subject());
        return events.findAll(Example.of(probe)).stream().anyMatch(e -> sameMail(e, m, subj)
                && (Text.blank(m.company()) || Text.blank(e.getCompany()) || sameCompany(m.company(), e.getCompany())
                    || IngestService.companyKey(m.company()).equals(IngestService.companyKey(e.getCompany())))
                && (Text.blank(m.title()) || Text.blank(e.getTitle())
                    || Text.norm(Text.cut(m.title(), 300)).equals(Text.norm(e.getTitle()))));
    }

    /** Same kind, sender and subject within a day: the same e-mail, or a copy of it. */
    private static boolean sameMail(ApplicationEvent e, StatusMail m, String subjectKey) {
        return e.getKind() == m.kind() && "email".equals(e.getOrigin()) && e.getOccurredAt() != null && m.when() != null
                && Math.abs(Duration.between(e.getOccurredAt(), m.when()).toHours()) < 24
                && Objects.equals(e.getSender(), Text.cut(m.sender(), 200))
                && subjectKey.equals(subjectKey(e.getSubject()));
    }

    private static boolean sameCompany(String a, String b) {
        String ka = IngestService.companyKey(a);
        String kb = IngestService.companyKey(b);
        if (ka.length() < 2 || kb.length() < 2) return false;
        return ka.equals(kb) || ka.startsWith(kb + " ") || kb.startsWith(ka + " ");
    }

    /** The one company with an application of the user in progress that the text names as whole words, if exactly one. */
    private Optional<String> trackedCompanyIn(Long userId, String text) {
        String hay = " " + Text.norm(text) + " ";
        if (hay.isBlank()) return Optional.empty();
        Map<String, String> found = new LinkedHashMap<>();
        for (Job j : jobsInStatus(userId, OPEN)) {
            String key = IngestService.companyKey(j.getCompany());
            if (key.length() < 3 || COMMON_NAMES.contains(key)) continue;
            if (namedAsCompany(hay, key)) found.putIfAbsent(key, j.getCompany());
        }
        return found.size() == 1 ? Optional.of(found.values().iterator().next()) : Optional.empty();
    }

    /**
     * True when the normalised text names the company at least once as a company, not only as a skill or inside a job
     * title: for a Salesforce developer, "Offer letter - Salesforce Developer" names no employer.
     */
    static boolean namedAsCompany(String hay, String key) {
        String needle = " " + key + " ";
        for (int i = hay.indexOf(needle); i >= 0; i = hay.indexOf(needle, i + 1)) {
            int from = i + needle.length();
            int to = hay.indexOf(' ', from);
            String next = to < 0 ? hay.substring(from) : hay.substring(from, to);
            if (!SKILL_WORDS.contains(next)) return true;
        }
        return false;
    }

    /** The same kind of news within a day, or a repeat of the same subject within two weeks (reminders, updates). */
    private boolean duplicate(Long userId, Long jobId, StatusMail m) {
        if (m.when() == null) return false;
        String subj = subjectKey(m.subject());
        return events.findByUserIdAndJobIdOrderByOccurredAtDesc(userId, jobId).stream().anyMatch(e -> e.getKind() == m.kind()
                && e.getOccurredAt() != null
                && (Math.abs(Duration.between(e.getOccurredAt(), m.when()).toHours()) < 24
                    || (!subj.isEmpty() && subj.equals(subjectKey(e.getSubject()))
                        && Math.abs(Duration.between(e.getOccurredAt(), m.when()).toDays()) < 14)));
    }

    /** "Re: Reminder: Interview Confirmation - X" and "Interview Confirmation - X" carry the same news. */
    static String subjectKey(String subject) {
        if (subject == null) return "";
        return Text.norm(subject.replaceAll("(?i)^(?:\\s*(?:re|fwd?|fw|aw|wg|reminder|updated invitation|invitation|updated|"
                + "rescheduled|confirmed|new event)\\s*:\\s*)+", ""));
    }

    /** A catalogue job for an application that matches no stored job (its status is kept on the user's UserJob). */
    private Job createJob(StatusMail m) {
        Job j = new Job();
        String company = Text.blank(m.company()) ? "Unknown company" : m.company();
        String title = Text.blank(m.title()) ? PLACEHOLDER + company : m.title();
        String url = m.jobLink();
        if (Text.blank(url)) url = companies.lookup(company).map(Company::getCareersUrl).filter(u -> !Text.blank(u)).orElse(null);
        if (Text.blank(url) && m.sender() != null && m.sender().contains("@")) {
            String addr = m.sender().contains("<") ? m.sender().substring(m.sender().indexOf('<') + 1).replace(">", "") : m.sender();
            url = "mailto:" + addr.trim();
        }
        if (Text.blank(url)) url = "https://www.google.com/search?q=" + java.net.URLEncoder.encode(company + " careers", java.nio.charset.StandardCharsets.UTF_8);
        Instant now = Instant.now();
        j.setDedupeKey(Text.cut("app|" + IngestService.companyKey(company) + "|" + Text.norm(title) + "|" + now.toEpochMilli(), 400));
        j.setSource(CREATED_SOURCE);
        j.setSourceDetail(Text.cut(m.accountLabel(), 200));
        j.setTitle(Text.cut(title, 300));
        j.setCompany(Text.cut(company, 200));
        j.setUrl(Text.cut(url, 2000));
        j.setDescription(Text.cut(m.snippet(), 8000));
        j.setFirstSeen(now);
        j.setLastSeen(now);
        Job saved = jobs.save(j);
        if (jobMatches != null) jobMatches.scoreNewJobs(List.of(saved));
        return saved;
    }

    private static Set<String> tokens(String s) {
        return Arrays.stream(Text.norm(s).split(" ")).filter(t -> t.length() > 1)
                .filter(t -> !Set.of("the", "and", "for", "with", "of", "in", "at", "to", "a", "an").contains(t))
                .collect(Collectors.toCollection(HashSet::new));
    }

    private static double similarity(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) return 0;
        Set<String> inter = new HashSet<>(a);
        inter.retainAll(b);
        Set<String> union = new HashSet<>(a);
        union.addAll(b);
        double jaccard = (double) inter.size() / union.size();
        double containment = (double) inter.size() / Math.min(a.size(), b.size());
        return Math.max(jaccard, containment * 0.9);
    }
}
