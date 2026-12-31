package com.jobhunter.userdata;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

/**
 * How well one job fits one user: the score from that user's skills and experience range.
 * Written by the matcher (JobMatchService) when a job arrives and again when the user changes his skills.
 */
@Entity
@Table(name = "job_match", indexes = {
        @Index(name = "ux_job_match", columnList = "userId, jobId", unique = true),
        @Index(name = "ix_job_match_score", columnList = "userId, score"),
        @Index(name = "ix_job_match_job", columnList = "jobId")      // housekeeping looks rows up by job
})
public class JobMatch {

    /** Longest list of matched skills kept (same as the old Job column). */
    public static final int MAX_SKILLS_TEXT = 400;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long userId;

    @Column(nullable = false)
    private Long jobId;

    /** 0-100, see MatchService. */
    private int score;

    /** True when the job fits the user's skills and title rules (what "Match my skills" shows). */
    private boolean relevant;

    /** The user's skills found in the job, comma separated. */
    @Column(length = MAX_SKILLS_TEXT)
    private String matchedSkills;

    protected JobMatch() {
        // for JPA
    }

    public JobMatch(Long userId, Long jobId) {
        this.userId = userId;
        this.jobId = jobId;
    }

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public Long getJobId() { return jobId; }
    public int getScore() { return score; }
    public void setScore(int v) { this.score = v; }
    public boolean isRelevant() { return relevant; }
    public void setRelevant(boolean v) { this.relevant = v; }
    public String getMatchedSkills() { return matchedSkills; }
    public void setMatchedSkills(String v) { this.matchedSkills = v; }
}
