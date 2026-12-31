package com.jobhunter.service;

import com.jobhunter.model.Job;
import com.jobhunter.model.ProfileSetting.JobType;
import com.jobhunter.source.RawJob;
import com.jobhunter.util.Text;

/**
 * What kind of job a posting is, for the Jobs page's filters and for students: the admin's region it is in (null in
 * India, for remote jobs open to anyone and for an unknown place: see Regions.regionOf), the years of experience it
 * asks for (ExperienceClassifier) and its type (JobTypeClassifier). Worked out when a job is stored or changes
 * (IngestService) and once for the jobs stored before (JobKindBackfill); kept in Job.region, expMinYears,
 * expMaxYears and jobType.
 */
public record JobKind(String region, Integer expMinYears, Integer expMaxYears, JobType jobType) {

    /** A job asking for at most this many years is for beginners (with internships): the students' jobs. */
    public static final int ENTRY_LEVEL_MAX_YEARS = 1;

    /**
     * The kind of a posting.
     *
     * @param plainText its text without HTML (as Job.description keeps it), or null
     * @param overseas  where it is, as MatchService decided (Job.overseas): only a job abroad has a region
     * @param foundMin  the years MatchService read in it (Job.expMin), or null
     * @param foundMax  the upper end it read (Job.expMax), or null
     */
    public static JobKind of(String title, String plainText, String location, Boolean overseas, Integer foundMin,
                             Integer foundMax) {
        JobType type = JobTypeClassifier.typeOf(title, plainText);
        ExperienceClassifier.Years years = ExperienceClassifier.yearsAsked(title, foundMin, foundMax, type);
        return new JobKind(Regions.regionOf(location, overseas), years.min(), years.max(), type);
    }

    /** The kind of an incoming job, with what the matcher found in it (its text may still be HTML). */
    public static JobKind of(RawJob r, MatchService.Match m) {
        return of(r.title(), Text.strip(r.description()), r.location(), m.overseas(), m.expMin(), m.expMax());
    }

    /** The kind of a stored job, from what it keeps. */
    public static JobKind of(Job j) {
        return of(j.getTitle(), j.getDescription(), j.getLocation(), j.getOverseas(), j.getExpMin(), j.getExpMax());
    }

    /** An internship, or a job asking for at most one year: what students and freshers look for. */
    public boolean forBeginners() {
        return jobType == JobType.INTERNSHIP || (expMaxYears != null && expMaxYears <= ENTRY_LEVEL_MAX_YEARS);
    }

    /** Writes this kind into the job's columns. */
    public void applyTo(Job job) {
        job.setRegion(region);
        job.setExpMinYears(expMinYears);
        job.setExpMaxYears(expMaxYears);
        job.setJobType(jobType);
    }
}
