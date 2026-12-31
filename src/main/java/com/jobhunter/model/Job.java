package com.jobhunter.model;

import java.time.Instant;

import com.jobhunter.util.Text;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

/**
 * One job opening, collected from any source: the shared catalogue that every user sees.
 * What is personal lives elsewhere: each user's status and notes in UserJob, his score in JobMatch.
 * A posting that is no longer open is kept for a while with closedAt set (see service.ClosedJobService): it leaves
 * the job lists at once, but stays in the lists of the users who saved it or applied.
 */
@Entity
@Table(name = "job", indexes = {
        @Index(name = "ix_job_dedupe", columnList = "dedupeKey", unique = true),
        @Index(name = "ix_job_first_seen", columnList = "firstSeen"),
        @Index(name = "ix_job_url", columnList = "url"),          // findFirstByUrl runs for every ingested job and status mail
        @Index(name = "ix_job_company", columnList = "company"),  // tracker and Company lists look jobs up by company
        @Index(name = "ix_job_source", columnList = "source"),    // the Jobs page's source filter, a board's jobs per source
        @Index(name = "ix_job_region", columnList = "region")     // the Jobs page's region lists (?where=europe)
})
public class Job {

    /** The longest closedReason kept. */
    public static final int MAX_CLOSED_REASON = 100;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 400)
    private String dedupeKey;

    /** Source name, e.g. "greenhouse", "telegram-bot", "email:linkedin", "paste". */
    @Column(nullable = false, length = 60)
    private String source;

    /** Extra detail: the company feed, the channel or the email sender. */
    @Column(length = 200)
    private String sourceDetail;

    /** Other sources that listed the same job. */
    @Column(length = 400)
    private String alsoSeenIn;

    @Column(nullable = false, length = 300)
    private String title;

    @Column(length = 200)
    private String company;

    @Column(length = 300)
    private String location;

    @Column(nullable = false, length = 2000)
    private String url;

    @Column(length = 8000)
    private String description;

    /**
     * The description as the search reads it: its words in lower case, one space between them and one at each end
     * (" java developer c++ "), so a whole word is one plain test, "like '% intern %'", which the trigram index
     * answers (repo.JobTextIndexes). Kept up to date whenever the job is saved (refreshSearchText); the jobs stored
     * before it existed get it once at the start (service.SearchTextBackfill). Null without a description.
     */
    @Column(length = SEARCH_TEXT_LENGTH)
    private String searchText;

    @Column(length = 200)
    private String salaryText;

    private Instant postedAt;
    private Instant firstSeen;
    private Instant lastSeen;

    private Integer expMin;
    private Integer expMax;

    private boolean remote;

    /**
     * Where the job is, for the India / Remote / International switch of the Jobs page (MatchService decides it from
     * the place): true when the place is clearly outside India ("Berlin", "London (hybrid)", "Remote (US only)");
     * false in India or for a remote job open to India or to anyone; null when the place is unknown ("", "3 Locations").
     * Jobs stored before jobs abroad were kept have null: they are all in India, remote-anywhere or of unknown place.
     */
    private Boolean overseas;

    /**
     * When a complete read of its company's careers board first left it out; null while the board lists it.
     * When enough complete reads in a row have left it out (missingReads), it is closed (ClosedJobService).
     */
    private Instant missingSince;

    /**
     * How many complete reads of its board in a row left it out; null while the board lists it. Null on a job
     * that was missing before this count was kept: see missedReads.
     */
    private Integer missingReads;

    /** When the posting was found closed; null while it is open. */
    private Instant closedAt;

    /** Why it counts as closed, e.g. "not seen for 30 days"; null while it is open. */
    @Column(length = MAX_CLOSED_REASON)
    private String closedReason;

    /** The search word that found it (Explore / "Find jobs"), if any. */
    @Column(length = 100)
    private String foundBy;

    // ---- What kind of job it is (service.JobKind): for the Jobs page's region lists and its Experience and Type
    // filters. Null on a job stored before they existed, until service.JobKindBackfill fills them at the next start.

    /** The key of the admin's region abroad it is in ("europe", service.Regions); null in India, remote for anyone or unknown. */
    @Column(length = 60)
    private String region;

    /** The fewest years of experience it asks for (0 for an internship); null when it does not say. */
    private Integer expMinYears;

    /** The most years it asks for; null when it gives no upper end ("5+ years") or does not say. */
    private Integer expMaxYears;

    /** Internship, full-time, contract or part-time (service.JobTypeClassifier). Plain varchar, like status. */
    @Enumerated(EnumType.STRING)
    @Column(length = 20, columnDefinition = "varchar(20)")
    private ProfileSetting.JobType jobType;

    // ---- Legacy single-user columns, read only by the one-time migration (userdata.JobsMigration).
    // They stay mapped so old databases keep working: "status" and "score" are NOT NULL there, so new rows
    // still write NEW / 0. Use UserJob (status, notes, dates) and JobMatch (score, relevant, skills) instead.

    // Plain varchar (no generated CHECK list), so adding a status later never breaks an existing database
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20, columnDefinition = "varchar(20)")
    private JobStatus legacyStatus = JobStatus.NEW;

    @Column(name = "status_changed_at")
    private Instant legacyStatusChangedAt;

    @Column(name = "applied_at")
    private Instant legacyAppliedAt;

    @Column(name = "notes", length = 2000)
    private String legacyNotes;

    @Column(name = "score")
    private int legacyScore;

    @Column(name = "relevant", columnDefinition = "boolean default true")
    private boolean legacyRelevant = true;

    @Column(name = "matched_skills", length = 400)
    private String legacyMatchedSkills;

    /**
     * The old "may be closed" flag, replaced by missingSince and closedAt. Never read; still mapped (always false)
     * so that an older database, where the column may be NOT NULL, keeps accepting new rows.
     */
    @Column(name = "stale", columnDefinition = "boolean default false")
    private boolean legacyStale;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getDedupeKey() { return dedupeKey; }
    public void setDedupeKey(String v) { this.dedupeKey = v; }
    public String getSource() { return source; }
    public void setSource(String v) { this.source = v; }
    public String getSourceDetail() { return sourceDetail; }
    public void setSourceDetail(String v) { this.sourceDetail = v; }
    public String getAlsoSeenIn() { return alsoSeenIn; }
    public void setAlsoSeenIn(String v) { this.alsoSeenIn = v; }
    public String getTitle() { return title; }
    public void setTitle(String v) { this.title = v; }
    public String getCompany() { return company; }
    public void setCompany(String v) { this.company = v; }
    public String getLocation() { return location; }
    public void setLocation(String v) { this.location = v; }
    public String getUrl() { return url; }
    public void setUrl(String v) { this.url = v; }
    public String getDescription() { return description; }
    public void setDescription(String v) { this.description = v; }
    public String getSearchText() { return searchText; }

    /** The description's words: room for 8,000 characters and the spaces around them. */
    public static final int SEARCH_TEXT_LENGTH = 8100;

    /** " java developer c++ " for "Java Developer (C++)": see searchText; null for no description. */
    public static String searchTextOf(String description) {
        String words = Text.norm(description);
        return words.isEmpty() ? null : " " + words + " ";
    }

    /** Before every insert and update: the search reads the same words as the description has. */
    @PrePersist
    @PreUpdate
    void refreshSearchText() {
        searchText = searchTextOf(description);
    }
    public String getSalaryText() { return salaryText; }
    public void setSalaryText(String v) { this.salaryText = v; }
    public Instant getPostedAt() { return postedAt; }
    public void setPostedAt(Instant v) { this.postedAt = v; }
    public Instant getFirstSeen() { return firstSeen; }
    public void setFirstSeen(Instant v) { this.firstSeen = v; }
    public Instant getLastSeen() { return lastSeen; }
    public void setLastSeen(Instant v) { this.lastSeen = v; }
    public Integer getExpMin() { return expMin; }
    public void setExpMin(Integer v) { this.expMin = v; }
    public Integer getExpMax() { return expMax; }
    public void setExpMax(Integer v) { this.expMax = v; }
    public boolean isRemote() { return remote; }
    public void setRemote(boolean v) { this.remote = v; }
    public Boolean getOverseas() { return overseas; }
    public void setOverseas(Boolean v) { this.overseas = v; }
    public Instant getMissingSince() { return missingSince; }
    public Instant getClosedAt() { return closedAt; }
    public String getClosedReason() { return closedReason; }
    public String getFoundBy() { return foundBy; }
    public void setFoundBy(String v) { this.foundBy = v; }
    public String getRegion() { return region; }
    public void setRegion(String v) { this.region = v; }
    public Integer getExpMinYears() { return expMinYears; }
    public void setExpMinYears(Integer v) { this.expMinYears = v; }
    public Integer getExpMaxYears() { return expMaxYears; }
    public void setExpMaxYears(Integer v) { this.expMaxYears = v; }
    public ProfileSetting.JobType getJobType() { return jobType; }
    public void setJobType(ProfileSetting.JobType v) { this.jobType = v; }

    // ---- Open or closed (the rules that call these are in service.ClosedJobService and IngestService)

    /** True while its board left it out of the latest complete read: the card says "May be closed". */
    public boolean isStale() {
        return missingSince != null && closedAt == null;
    }

    public boolean isClosed() {
        return closedAt != null;
    }

    /**
     * A complete read of its board did not list it: one more read in a row without it (the first one also sets
     * missingSince). Returns how many reads in a row have left it out now.
     */
    public int markMissing(Instant at) {
        missingReads = missedReads() + 1;            // counted first: missedReads() reads missingSince
        if (missingSince == null) missingSince = at;
        return missingReads;
    }

    /**
     * How many complete reads of its board in a row left it out; 0 while the board lists it. A job that was
     * missing before the count was kept (missingSince without missingReads) counts as left out by one read.
     */
    public int missedReads() {
        if (missingReads != null) return missingReads;
        return missingSince == null ? 0 : 1;
    }

    public void close(Instant at, String reason) {
        closedAt = at;
        closedReason = reason;
    }

    /** Listed again: no longer missing, and open again if it was closed. */
    public void listedAgain() {
        missingSince = null;
        missingReads = null;
        closedAt = null;
        closedReason = null;
    }

    // Legacy single-user values (see the comment on the fields): read by the migration, set only by its tests
    public JobStatus getLegacyStatus() { return legacyStatus; }
    public void setLegacyStatus(JobStatus v) { this.legacyStatus = v; }
    public Instant getLegacyStatusChangedAt() { return legacyStatusChangedAt; }
    public void setLegacyStatusChangedAt(Instant v) { this.legacyStatusChangedAt = v; }
    public Instant getLegacyAppliedAt() { return legacyAppliedAt; }
    public void setLegacyAppliedAt(Instant v) { this.legacyAppliedAt = v; }
    public String getLegacyNotes() { return legacyNotes; }
    public void setLegacyNotes(String v) { this.legacyNotes = v; }
    public int getLegacyScore() { return legacyScore; }
    public boolean isLegacyRelevant() { return legacyRelevant; }
    public String getLegacyMatchedSkills() { return legacyMatchedSkills; }
}
