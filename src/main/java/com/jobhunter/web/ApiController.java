package com.jobhunter.web;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.companies.CompanyDirectory;
import com.jobhunter.contacts.ContactService;
import com.jobhunter.model.Company;
import com.jobhunter.model.Job;
import com.jobhunter.model.JobStatus;
import com.jobhunter.model.ProfileSetting;
import com.jobhunter.model.Skill;
import com.jobhunter.model.SourceRun;
import com.jobhunter.repo.CompanyRepository;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.repo.SourceRunRepository;
import com.jobhunter.research.ResearchService;
import com.jobhunter.search.PageResult;
import com.jobhunter.search.SearchLogService;
import com.jobhunter.search.SearchText;
import com.jobhunter.security.AppUserService;
import com.jobhunter.security.CurrentUser;
import com.jobhunter.service.CompanyOnboarding;
import com.jobhunter.service.CompanyService;
import com.jobhunter.service.IngestService;
import com.jobhunter.service.PasteService;
import com.jobhunter.service.PortalSearchService;
import com.jobhunter.service.ProfileService;
import com.jobhunter.service.RefreshService;
import com.jobhunter.service.Regions;
import com.jobhunter.service.RescoreService;
import com.jobhunter.source.JobSource;
import com.jobhunter.source.ats.AtsFeeds;
import com.jobhunter.source.ats.CompanyFeedSource;
import com.jobhunter.userdata.CityNames;
import com.jobhunter.userdata.JobChange;
import com.jobhunter.userdata.JobFilter;
import com.jobhunter.userdata.JobMatchRepository;
import com.jobhunter.userdata.JobRow;
import com.jobhunter.userdata.SearchWords;
import com.jobhunter.userdata.UserJobService;
import com.jobhunter.util.RefusalLog;
import com.jobhunter.util.Text;

import jakarta.servlet.http.HttpServletRequest;

/**
 * JSON API used by the dashboard (static/index.html). Jobs are shared; the score, status and notes shown with them
 * are the current user's own. Read requests take ?userId= for the admin's "view as" (CurrentUser.viewUserId).
 */
@RestController
@RequestMapping("/api")
public class ApiController {

    /**
     * One job as the pages show it. region, expMinYears, expMaxYears and jobType are its kind (service.JobKind): the
     * key of the admin's region abroad it is in (null in India, remote for anyone or unknown), the years it asks for
     * (null = it does not say; expMaxYears null with a minimum = no upper end) and INTERNSHIP, FULL_TIME, CONTRACT or
     * PART_TIME (null until a job stored before kinds existed is classified at the next start). regionLabel is the
     * region's name as the Where switch shows it ("Europe"), for the job's card; null when region is.
     */
    public record JobView(Long id, String title, String company, String location, String url, String source,
                          String sourceDetail, String alsoSeenIn, int score, String skills, Integer expMin, Integer expMax,
                          boolean remote, String salary, Instant postedAt, Instant firstSeen, String status, String notes,
                          String snippet, String companyPay, String javaFit, boolean relevant, String foundBy, boolean stale,
                          String researchRank, int contacts, boolean saved, boolean hidden, boolean closed,
                          Boolean overseas, String region, Integer expMinYears, Integer expMaxYears, String jobType,
                          String regionLabel) {}

    /**
     * PATCH /api/jobs/{id}; null = leave as it is. status is the application stage (NEW, APPLIED ... REJECTED); the old
     * "SAVED" and "HIDDEN" still work and set their flag instead (userdata.JobChange).
     */
    public record JobUpdate(String status, Boolean saved, Boolean hidden, String notes) {}

    public record PasteRequest(String text, String from) {}

    public record ExploreRequest(List<String> terms) {}

    /** A job scoring at least this is a "strong" match (the "strong today" count). */
    private static final int STRONG_SCORE = 60;
    private static final int SNIPPET_LENGTH = 320;

    private final JobRepository jobs;
    private final SourceRunRepository runs;
    private final CompanyRepository companies;
    private final CompanyService companyService;
    private final RefreshService refresh;
    private final PasteService paste;
    private final PortalSearchService portals;
    private final CompanyFeedSource companyFeeds;
    private final ProfileService profile;
    private final RescoreService rescore;
    private final CompanyOnboarding onboarding;
    private final ResearchService research;
    private final ContactService contacts;
    private final UserJobService userJobs;
    private final JobMatchRepository matches;
    private final CurrentUser currentUser;
    private final AppUserService users;
    private final SearchLogService searchLog;
    private final CompanyDirectory directory;

    public ApiController(JobRepository jobs, SourceRunRepository runs, CompanyRepository companies,
                         CompanyService companyService, RefreshService refresh, PasteService paste,
                         PortalSearchService portals, CompanyFeedSource companyFeeds, ProfileService profile,
                         RescoreService rescore, CompanyOnboarding onboarding, ResearchService research,
                         ContactService contacts, UserJobService userJobs, JobMatchRepository matches,
                         CurrentUser currentUser, AppUserService users, SearchLogService searchLog,
                         CompanyDirectory directory) {
        this.jobs = jobs;
        this.runs = runs;
        this.companies = companies;
        this.companyService = companyService;
        this.refresh = refresh;
        this.paste = paste;
        this.portals = portals;
        this.companyFeeds = companyFeeds;
        this.profile = profile;
        this.rescore = rescore;
        this.onboarding = onboarding;
        this.research = research;
        this.contacts = contacts;
        this.userJobs = userJobs;
        this.matches = matches;
        this.currentUser = currentUser;
        this.users = users;
        this.searchLog = searchLog;
        this.directory = directory;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e, HttpServletRequest request) {
        String message = e.getMessage() == null ? "Invalid request" : e.getMessage();
        RefusalLog.write(request, HttpStatus.BAD_REQUEST, message);
        return ResponseEntity.badRequest().body(Map.of("error", message));
    }

    // ------------------------------------------------------------------ jobs

    /**
     * @param status ACTIVE (default), ALL, or one list: NEW, SAVED, HIDDEN or an application stage. The user's own
     *               lists (all but NEW) show every job he put there: no skill, score or date filter (userdata.JobFilter)
     * @param mode   skills = only jobs matching the user's skills; all = general (everything collected);
     *               empty = follow his "Match my skills" switch (the admin's own list: everything, see matchSkills)
     * @param where  india (default: India, remote open to India, unknown place), remote, the key of one of the admin's
     *               regions (europe, usa, middle-east, japan: GET /api/site/regions), international (every job abroad)
     *               or all; his own lists show every place (userdata.JobFilter.Where)
     * @param location the Location filter: a city ("Bengaluru", "Delhi NCR") found by any of its names, or another
     *               place searched as typed (userdata.CityNames); every list applies it, his own lists too
     * @param committed record=1: the page says the user committed this search (Enter, the Search button or a pause
     *               in typing), so it goes into the search log for the backlog; without it nothing is logged
     * @param exp    the Experience filter: intern, 0-1, 1-3, 3-5, 5-7 or any (userdata.JobFilter.Experience)
     * @param type   the Type filter: internship, full_time, contract, part_time or any
     * @param q      the search box: every word must be found, with its synonyms (userdata.SearchWords). A search shows
     *               every open job that has the words: no minimum score, no date filter, and "Match my skills" only
     *               with mode=skills (userdata.JobFilter); his score only sorts them, title matches first
     * @param descriptions desc=1: look for the words in the job descriptions too, always. Without it they are, unless
     *               the search names a company ("Acme Tech": its jobs, not every posting that mentions it,
     *               "companyNamed": true); when nothing else has the words the descriptions are searched anyway
     *               ("descriptionFallback": true)
     */
    @GetMapping("/jobs")
    public Map<String, Object> jobs(@RequestParam(defaultValue = "ACTIVE") String status,
                                    @RequestParam(defaultValue = "0") int minScore,
                                    @RequestParam(required = false) String mode,
                                    @RequestParam(required = false) String source,
                                    @RequestParam(required = false) String foundBy,
                                    @RequestParam(required = false) Integer days,
                                    @RequestParam(required = false) String q,
                                    @RequestParam(required = false) List<String> company,
                                    @RequestParam(defaultValue = "score") String sort,
                                    @RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "50") int size,
                                    @RequestParam(required = false) Long userId,
                                    @RequestParam(required = false) String where,
                                    @RequestParam(required = false) String location,
                                    @RequestParam(name = "record", defaultValue = "false") boolean committed,
                                    @RequestParam(required = false) String exp,
                                    @RequestParam(required = false) String type,
                                    @RequestParam(name = "desc", defaultValue = "false") boolean descriptions) {
        Long viewer = currentUser.viewUserId(userId);
        // No control characters (PostgreSQL refuses a NUL); SearchWords makes each word's LIKE pattern safe itself
        String typed = SearchText.withoutControlCharacters(q);
        boolean relevantOnly = matchSkills(viewer, mode, JobFilter.isSearch(typed));
        JobFilter filter = JobFilter.of(status, minScore, relevantOnly, source, foundBy, days, typed, company, sort, where)
                .withLocation(location).withExperience(exp).withJobType(type).withCompanyPhrase(typed);
        boolean companyNamed = filter.isSearch() && jobs.anyOpenJobAtCompany(filter.companyPhrase());
        filter = filter.withDescriptions(descriptions || !companyNamed);
        // A page number too large for the database query is the last one it can reach (an empty page, not an error)
        int pageNumber = PageResult.safePage(page, UserJobService.MAX_PAGE_SIZE);
        Page<JobRow> p = userJobs.page(viewer, filter, pageNumber, size);
        // No title, company, place or skill has the words: the descriptions may (a rare tool, a client's name)
        boolean descriptionFallback = filter.isSearch() && !filter.searchDescriptions() && p.getTotalElements() == 0;
        if (descriptionFallback) {
            filter = filter.withDescriptions(true);
            p = userJobs.page(viewer, filter, pageNumber, size);
        }
        Optional<SearchLogService.SearchStatus> searchStatus = logSearch(viewer, q, filter, committed);
        Map<String, Object> out = PageResult.of(p).withItems(views(viewer, p.getContent())).toMap();
        out.put("skillMode", filter.relevantOnly());
        out.put("where", filter.whereKey());                // the place switch as applied ("india", "europe", ...)
        out.put("exp", filter.experience().text());          // the Experience and Type filters as applied
        out.put("type", filter.jobTypeKey());
        // The Location filter as applied: the city it understood ("bangalore" -> Bengaluru) and the names it looked for
        out.put("location", CityNames.label(location));
        out.put("locationNames", CityNames.namesFor(location));
        // The search is in the backlog: the page says "We are searching more job sites for ..." (SearchStatus)
        searchStatus.ifPresent(found -> out.put("searchStatus", found));
        // The search as applied: each word and the other names it also finds ("internship": intern, trainee, ...)
        out.put("searchTerms", searchTermViews(filter.search()));
        out.put("descriptions", filter.searchDescriptions());   // the words were looked for in the descriptions too
        out.put("descriptionFallback", descriptionFallback);    // ... because nothing else had them
        out.put("companyNamed", companyNamed);                  // the search is a company's name: its jobs first
        return out;
    }

    /** [{ "word": "internship", "alsoFinds": ["intern", "trainee", "apprentice"] }, ...]; empty without a search. */
    private static List<Map<String, Object>> searchTermViews(List<SearchWords.Term> terms) {
        List<Map<String, Object>> views = new ArrayList<>();
        for (SearchWords.Term term : terms) views.add(Map.of("word", term.typed(), "alsoFinds", term.alsoFinds()));
        return views;
    }

    /**
     * Whether the Jobs list keeps only the jobs that fit the viewer's skills: the page's "mode" when it sends one,
     * otherwise his "Match my skills" switch, but never for a search: a search shows every job that has its words,
     * his skills only sort them (userdata.JobFilter). The admin's own list shows every job: he runs the platform and
     * does not apply, so nothing is picked out for him ("View as" shows a visitor's list the way that visitor sees it).
     */
    private boolean matchSkills(Long viewer, String mode, boolean search) {
        if (!Text.blank(mode)) return "skills".equalsIgnoreCase(mode);
        if (search) return false;
        boolean adminsOwnList = currentUser.isAdmin() && viewer.equals(currentUser.id());
        if (adminsOwnList) return false;
        return profile.skillMode(viewer);
    }

    /**
     * A search the user committed on the Jobs page (committed: the page sent record=1, on Enter, the Search button
     * or a pause in typing, never for each keystroke) goes into the search log, which feeds the admin's search
     * backlog. Only a search of the whole job list counts: inside the user's own lists (Saved, Applied, Hidden, ...)
     * or with one source, company or "Find jobs" result chosen, few jobs found says nothing about the jobs collected
     * (and the backlog would send such searches to the job sites for nothing).
     * Not either when the admin looks at another user's page ("view as"): that is not a search of his own.
     * The log counts the catalogue's open jobs for the text itself, not this page's total: the user's own filters
     * (skills, minimum score, days) only narrow his view (SearchLogService).
     *
     * @return for such a search of the whole list (committed or not): its place in the backlog, when it has one
     */
    private Optional<SearchLogService.SearchStatus> logSearch(Long viewer, String q, JobFilter filter, boolean committed) {
        if (Text.blank(q) || !viewer.equals(currentUser.id())) return Optional.empty();
        boolean wholeList = (filter.status() == null || filter.status() == JobStatus.NEW)
                && filter.source() == null && filter.foundBy() == null && filter.anyCompany();
        if (!wholeList) return Optional.empty();
        if (committed) searchLog.record(viewer, q);
        return searchLog.statusOf(q);
    }

    /** The rows as the dashboard shows them; the contact counts come from ONE grouped query. */
    List<JobView> views(Long userId, List<JobRow> rows) {
        Map<Long, Integer> counts = contactCounts(userId, rows);
        boolean javaSkills = !rows.isEmpty() && hasJavaSkill(profile.list(userId));
        List<JobView> out = new ArrayList<>();
        for (JobRow row : rows) out.add(view(row, counts, javaSkills));
        return out;
    }

    /**
     * The words of a skill that make it Java-related: the company research's "Java fit" says how much a company
     * hires for Java, which only means something to somebody who looks for Java work. Whole words, so
     * "JavaScript" is not Java.
     */
    static final Set<String> JAVA_SKILL_WORDS = Set.of("java", "j2ee", "spring", "springboot", "kotlin");

    /** True when one of the skills (its name, key or other names) has a word of JAVA_SKILL_WORDS. */
    static boolean hasJavaSkill(List<Skill> skills) {
        for (Skill s : skills) {
            String names = String.join(" ", Text.firstNonBlank(s.getName(), ""), Text.firstNonBlank(s.getKeyName(), ""),
                    Text.firstNonBlank(s.getAliases(), ""));
            for (String word : Text.norm(names).split(" ")) {
                if (JAVA_SKILL_WORDS.contains(word)) return true;
            }
        }
        return false;
    }

    /** Number of the user's HR contacts per job of the list: ONE grouped query. */
    Map<Long, Integer> contactCounts(Long userId, List<JobRow> rows) {
        List<Long> ids = new ArrayList<>();
        for (JobRow row : rows) if (row.job().getId() != null) ids.add(row.job().getId());
        return contacts.countByJobIds(userId, ids);
    }

    /**
     * One job as the lists show it. The company research's "Java fit" goes only to a viewer with a Java-related
     * skill (hasJavaSkill); its pay estimate (an SDE or Salesforce salary of 2-3 years) never to an internship,
     * whose stipend it is not.
     */
    JobView view(JobRow row, Map<Long, Integer> contactCounts, boolean javaSkills) {
        Job j = row.job();
        Optional<Company> co = companyService.lookup(j.getCompany());
        String sdePay = co.filter(c -> c.getSdeMinLpa() != null && c.getSdeMaxLpa() != null)
                .map(c -> "₹" + fmt(c.getSdeMinLpa()) + "–" + fmt(c.getSdeMaxLpa()) + " L (SDE, 2–3 yrs, est.)").orElse(null);
        String fit = javaSkills ? co.map(Company::getJavaFit).filter(f -> !Text.blank(f)).orElse(null) : null;
        // Salesforce jobs show the Salesforce pay estimate of the research (when the company is in that list)
        ResearchService.JobFacts rf = research.forJob(j.getCompany(), j.getTitle(), row.matchedSkills(), sdePay);
        String pay = j.getJobType() == ProfileSetting.JobType.INTERNSHIP ? null : rf.pay();
        return new JobView(j.getId(), j.getTitle(), j.getCompany(), j.getLocation(), j.getUrl(), j.getSource(),
                j.getSourceDetail(), j.getAlsoSeenIn(), row.score(), row.matchedSkills(), j.getExpMin(), j.getExpMax(),
                j.isRemote(), j.getSalaryText(), j.getPostedAt(), j.getFirstSeen(), row.status().name(), row.notes(),
                Text.cut(j.getDescription(), SNIPPET_LENGTH), pay, fit, row.relevant(), j.getFoundBy(), j.isStale(),
                rf.rank(), contactCounts.getOrDefault(j.getId(), 0), row.saved(), row.hidden(), j.isClosed(),
                j.getOverseas(), j.getRegion(), j.getExpMinYears(), j.getExpMaxYears(),
                j.getJobType() == null ? null : j.getJobType().name(),
                Regions.byKey(j.getRegion()).map(Regions.Region::label).orElse(null));
    }

    private static String fmt(Double d) {
        return d == Math.rint(d) ? String.valueOf(d.longValue()) : String.valueOf(d);
    }

    /**
     * The current user's stage, saved and hidden flags and/or notes of one job (his own UserJob row).
     * The admin does not apply for jobs: 403 for him (ApplicantOnly).
     */
    @PatchMapping("/jobs/{id}")
    public ResponseEntity<JobView> update(@PathVariable Long id, @RequestBody JobUpdate u) {
        Long me = ApplicantOnly.applicantId(currentUser);
        JobStatus status = Text.blank(u.status()) ? null : JobStatus.valueOf(u.status().trim().toUpperCase(Locale.ROOT));
        JobChange change = JobChange.of(status, u.saved(), u.hidden(), u.notes());
        Optional<JobRow> row = userJobs.update(me, id, change);
        return row.map(r -> ResponseEntity.ok(views(me, List.of(r)).get(0)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    // ------------------------------------------------------------------ refresh / explore / paste (admin)

    @PostMapping("/refresh")
    public Map<String, Object> refresh(@RequestParam(required = false) String source) {
        boolean started = refresh.start(Text.blank(source) ? null : Set.of(source));
        return Map.of("started", started, "running", refresh.running());
    }

    /** "Find jobs" (any keyword) and Explore (one of your skills): searches keyword sources right now. */
    @PostMapping("/explore")
    public Map<String, Object> explore(@RequestBody ExploreRequest req) {
        List<String> terms = req.terms() == null ? List.of() : req.terms();
        if (terms.stream().allMatch(Text::blank)) throw new IllegalArgumentException("Type something to search for");
        boolean started = refresh.explore(terms);
        return Map.of("started", started, "running", refresh.running());
    }

    @PostMapping("/paste")
    public Map<String, Object> paste(@RequestBody PasteRequest req) {
        IngestService.Result r = paste.paste(req.text(), req.from());
        Long me = currentUser.id();
        List<JobRow> rows = userJobs.rows(me, r.addedJobs());
        return Map.of("found", r.fetched(), "added", r.added(), "jobs", views(me, rows));
    }

    // ------------------------------------------------------------------ skills & profile (the current user's)

    @GetMapping("/skills")
    public List<Skill> skills(@RequestParam(required = false) Long userId) {
        return profile.list(currentUser.viewUserId(userId));
    }

    /** The dashboard's toast shows "rescored": how many jobs are now being re-scored in the background. */
    @PostMapping("/skills")
    public Map<String, Object> addSkill(@RequestBody ProfileService.SkillInput in) {
        Skill s = profile.add(currentUser.id(), in);
        return Map.of("skill", s, "rescored", jobs.count(), "rescoring", true);
    }

    @PatchMapping("/skills/{id}")
    public ResponseEntity<Map<String, Object>> updateSkill(@PathVariable Long id, @RequestBody ProfileService.SkillInput in) {
        Optional<Skill> s = profile.update(currentUser.id(), id, in);
        if (s.isEmpty()) return ResponseEntity.notFound().build();
        return ResponseEntity.ok(Map.of("skill", s.get(), "rescored", jobs.count(), "rescoring", true));
    }

    @DeleteMapping("/skills/{id}")
    public ResponseEntity<Map<String, Object>> deleteSkill(@PathVariable Long id) {
        if (!profile.delete(currentUser.id(), id)) return ResponseEntity.notFound().build();
        return ResponseEntity.ok(Map.of("deleted", id, "rescored", jobs.count(), "rescoring", true));
    }

    @GetMapping("/profile")
    public Map<String, Object> profileGet(@RequestParam(required = false) Long userId) {
        return profileView(currentUser.viewUserId(userId));
    }

    private Map<String, Object> profileView(Long userId) {
        ProfileSetting ps = profile.setting(userId);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("skillMode", ps.isSkillMode());
        m.put("minExperience", ps.getMinExperience());
        m.put("maxExperience", ps.getMaxExperience());
        m.put("extraSearchTerms", ps.getExtraSearchTerms());
        m.put("generalSearchTerms", ps.getGeneralSearchTerms());
        m.put("maxSearchTerms", ps.getMaxSearchTerms());
        m.put("effectiveSearchTerms", profile.searchTerms(userId));
        m.put("hasSkills", profile.hasSkills(userId));
        return m;
    }

    @PutMapping("/profile")
    public Map<String, Object> profilePut(@RequestBody ProfileService.ProfileInput in) {
        Long me = currentUser.id();
        profile.updateProfile(me, in);
        // Only the experience range changes the scores (the re-score runs in the background)
        boolean rescoring = in.minExperience() != null || in.maxExperience() != null;
        Map<String, Object> m = profileView(me);
        m.put("rescored", rescoring ? jobs.count() : 0);
        m.put("rescoring", rescoring);
        return m;
    }

    @PostMapping("/rescore")
    public Map<String, Object> rescoreAll() {
        rescore.rescoreInBackground(currentUser.id());
        return Map.of("rescored", jobs.count(), "rescoring", true);
    }

    // ------------------------------------------------------------------ status / portals / companies

    /**
     * The sidebar: everybody gets his own counts; only the admin gets the sources and what the refresh is doing,
     * plus the number of users.
     */
    @GetMapping("/status")
    @Transactional(readOnly = true)
    public Map<String, Object> status(@RequestParam(required = false) Long userId) {
        Long viewer = currentUser.viewUserId(userId);
        boolean admin = currentUser.isAdmin();
        Instant dayAgo = Instant.now().minus(1, ChronoUnit.DAYS);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("running", refresh.running());
        out.put("lastFinished", refresh.lastFinished());
        out.put("skillMode", profile.skillMode(viewer));
        out.put("sources", admin ? sourceDetails() : sourceNames());
        out.put("newToday", matches.countRelevantSince(viewer, dayAgo));
        out.put("goodToday", matches.countScoringSince(viewer, STRONG_SCORE, dayAgo));
        out.put("total", jobs.count());
        out.put("byStatus", userJobs.countByStatus(viewer));
        // The number next to Applications in the menu: the same count as the Applications page's "active"
        out.put("activeApplications", userJobs.countActiveApplications(viewer));
        out.put("contactsDue", contacts.countDue(viewer));
        out.put("hasSkills", profile.hasSkills(viewer));
        if (admin) {
            out.put("current", refresh.current());
            out.put("progress", companyFeeds.progress());
            runs.findFirstBySourceOrderByStartedAtDesc("explore").ifPresent(r -> out.put("lastExplore", Map.of(
                    "at", r.getStartedAt(), "added", r.getAdded(), "message", r.getMessage() == null ? "" : r.getMessage())));
            out.put("users", users.listUsers().size());
        }
        return out;
    }

    /** Source names only (the Jobs page's "source" filter): what a visitor may see. */
    private List<Map<String, Object>> sourceNames() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (JobSource s : refresh.sources()) list.add(Map.of("name", s.name()));
        return list;
    }

    /** Every source with its last run (admin). */
    private List<Map<String, Object>> sourceDetails() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (JobSource s : refresh.sources()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", s.name());
            m.put("description", s.description());
            m.put("configured", s.configured());
            m.put("searchable", s.searchable());
            m.put("setupHint", s.setupHint());
            Optional<SourceRun> last = runs.findFirstBySourceOrderByStartedAtDesc(s.name());
            last.ifPresent(r -> {
                m.put("lastRun", r.getStartedAt());
                m.put("outcome", r.getOutcome());
                m.put("fetched", r.getFetched());
                m.put("matched", r.getMatched());
                m.put("added", r.getAdded());
                m.put("message", r.getMessage());
                if (r.getFinishedAt() != null) m.put("seconds", Duration.between(r.getStartedAt(), r.getFinishedAt()).toSeconds());
            });
            list.add(m);
        }
        return list;
    }

    @GetMapping("/portals")
    public List<PortalSearchService.Link> portals() {
        return portals.links();
    }

    /**
     * One page of the Companies page. A job seeker (and the admin's "View as") gets the company directory: name,
     * industry, open jobs and the careers and LinkedIn pages only (companies.CompanyDirectory). The admin's own
     * Companies page gets the technical table, A to Z: job system, Read switch, last read and its error, notes.
     *
     * @param q    part of the company's name or industry ("acme", "fintech"); for the admin also of its job system ("workday")
     * @param ats  the admin's table only: the companies with this job system
     * @param sort the directory only: "jobs" for the most open jobs first, otherwise A to Z
     */
    @GetMapping("/companies")
    @Transactional(readOnly = true)
    public PageResult<?> companies(@RequestParam(required = false) String q,
                                   @RequestParam(required = false) String ats,
                                   @RequestParam(required = false) String sort,
                                   @RequestParam(defaultValue = "0") int page,
                                   @RequestParam(defaultValue = "" + PageResult.DEFAULT_SIZE) int size,
                                   @RequestParam(required = false) Long userId) {
        boolean adminsOwnTable = currentUser.isAdmin() && userId == null;
        if (!adminsOwnTable) return directory.page(currentUser.viewUserId(userId), q, sort, page, size);
        // A few hundred companies: filtered in memory, and only one page of them is sent
        List<Company> found = new ArrayList<>();
        for (Company c : companies.findAll(Sort.by("name", "id"))) {
            if (companyMatches(c, q, ats)) found.add(c);
        }
        return PageResult.ofList(found, page, size).map(ApiController::companyView);
    }

    private static boolean companyMatches(Company c, String q, String ats) {
        String system = c.getAtsType() == null ? "" : c.getAtsType();
        if (!Text.blank(ats) && !system.equalsIgnoreCase(ats.trim())) return false;
        if (Text.blank(q)) return true;
        String text = q.trim().toLowerCase(Locale.ROOT);
        String industry = c.getIndustry() == null ? "" : c.getIndustry().toLowerCase(Locale.ROOT);
        return c.getName().toLowerCase(Locale.ROOT).contains(text) || system.contains(text) || industry.contains(text);
    }

    private static Map<String, Object> companyView(Company c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.getId());
        m.put("name", c.getName());
        m.put("ats", c.getAtsType());
        m.put("supported", AtsFeeds.supports(c.getAtsType()));
        m.put("enabled", c.isEnabled());
        m.put("careersUrl", c.getCareersUrl());
        m.put("pay", c.getSdeMinLpa() == null ? null : "₹" + fmt(c.getSdeMinLpa()) + "–" + fmt(c.getSdeMaxLpa()) + " L");
        m.put("javaFit", c.getJavaFit());
        m.put("lists", c.getLists());
        m.put("lastFetched", c.getLastFetched());
        m.put("lastCount", c.getLastCount());
        m.put("lastError", c.getLastError());
        // From a companies workbook, and what the search for its job system found (companies/CompanyDiscovery)
        m.put("linkedinUrl", c.getLinkedinUrl());
        m.put("industry", c.getIndustry());
        m.put("listSource", c.getListSource());
        m.put("discoveryNote", c.getDiscoveryNote());
        return m;
    }

    public record CompanyInput(String name, String careersUrl) {}

    /** Add a company by its careers page: the job system is detected and the feed tested. */
    @PostMapping("/companies")
    public Map<String, Object> addCompany(@RequestBody CompanyInput in) {
        CompanyOnboarding.Result r = onboarding.add(in.name(), in.careersUrl());
        return Map.of("id", r.company().getId(), "name", r.company().getName(), "ats", r.atsType(),
                "feedWorks", r.feedWorks(), "jobsNow", r.jobsNow(), "message", r.message());
    }

    @PatchMapping("/companies/{id}")
    @Transactional
    public ResponseEntity<Map<String, Object>> toggleCompany(@PathVariable Long id, @RequestBody Map<String, Boolean> body) {
        Optional<Company> o = companies.findById(id);
        if (o.isEmpty()) return ResponseEntity.notFound().build();
        Company c = o.get();
        if (body.containsKey("enabled")) c.setEnabled(Boolean.TRUE.equals(body.get("enabled")));
        companies.save(c);
        return ResponseEntity.ok(Map.of("id", c.getId(), "enabled", c.isEnabled()));
    }
}
