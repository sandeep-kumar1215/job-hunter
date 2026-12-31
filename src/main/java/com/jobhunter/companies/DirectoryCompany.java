package com.jobhunter.companies;

import java.util.List;

/**
 * One company as a job seeker sees it in the directory (/companies): what helps him look for work there, nothing
 * about how Job Hunter reads it. The admin's table (Admin -> Companies) has the job system, the last read and its
 * errors; those never go to a visitor (CompanyDirectory).
 *
 * @param openJobs     the open jobs his Jobs page lists for the company (not hidden or rejected by him)
 * @param jobCompanies the company names on those jobs, for the link to them: /jobs?company=...
 */
public record DirectoryCompany(Long id, String name, String industry, String careersUrl, String linkedinUrl,
                               long openJobs, List<String> jobCompanies) {}
