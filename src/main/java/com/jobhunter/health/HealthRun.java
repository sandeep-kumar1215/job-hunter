package com.jobhunter.health;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * One stored self-test result (SelfTestService keeps the last 14): the time, the trigger and the overall verdict as
 * columns, so the history can be listed without reading the reports, and the whole HealthReport as JSON. A new table,
 * so the database simply adds it (ddl-auto update).
 */
@Entity
@Table(name = "health_run")
public class HealthRun {

    /** Far more than a report needs (about 3 KB: 7 checks, a few numbers each, names cut short). */
    public static final int MAX_REPORT_LENGTH = 20_000;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private Instant ranAt;

    // "trigger" is an SQL word, so the column has another name
    @Column(name = "run_trigger", length = 20)
    private String trigger;

    // Plain varchar (no generated CHECK list), like Company.discoveryStatus
    @Enumerated(EnumType.STRING)
    @Column(length = 10, columnDefinition = "varchar(10)")
    private HealthStatus overall;

    @Column(length = MAX_REPORT_LENGTH)
    private String report;

    protected HealthRun() {}

    public HealthRun(Instant ranAt, String trigger, HealthStatus overall, String report) {
        this.ranAt = ranAt;
        this.trigger = trigger;
        this.overall = overall;
        this.report = report;
    }

    public Long getId() { return id; }
    public Instant getRanAt() { return ranAt; }
    public String getTrigger() { return trigger; }
    public HealthStatus getOverall() { return overall; }
    public String getReport() { return report; }
}
