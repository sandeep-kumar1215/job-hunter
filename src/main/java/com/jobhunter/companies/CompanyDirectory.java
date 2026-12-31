package com.jobhunter.companies;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.model.Company;
import com.jobhunter.repo.CompanyRepository;
import com.jobhunter.search.PageResult;
import com.jobhunter.service.ApplicationTracker;
import com.jobhunter.service.IngestService;
import com.jobhunter.userdata.JobFilter;
import com.jobhunter.util.Text;

/**
 * The company directory of a job seeker (/companies): every company with its industry, its open jobs and its careers
 * and LinkedIn pages, searched by name or industry and sorted by name or by open jobs. It is built from
 * DirectoryCompany only, so the job systems, read errors and pay estimates of the admin's table never reach a visitor.
 *
 * A company's jobs do not always carry its exact name ("Acme Technologies Pvt Ltd" for Acme): a job name counts for a
 * company when both have the same key (IngestService.companyKey), the rule the job cards use too.
 */
@Service
public class CompanyDirectory {

    /** "Most open jobs first"; anything else is A to Z. */
    public static final String SORT_BY_OPEN_JOBS = "jobs";

    private final CompanyRepository companies;
    private final OpenJobCountRepository openJobs;

    public CompanyDirectory(CompanyRepository companies, OpenJobCountRepository openJobs) {
        this.companies = companies;
        this.openJobs = openJobs;
    }

    /**
     * One page of the directory for this job seeker.
     *
     * @param q    part of the company's name or industry ("acme", "fintech"); empty for every company
     * @param sort SORT_BY_OPEN_JOBS for the most open jobs first, otherwise A to Z
     */
    @Transactional(readOnly = true)
    public PageResult<DirectoryCompany> page(Long userId, String q, String sort, int page, int size) {
        Map<String, JobNames> jobsByKey = openJobsByCompanyKey(userId);
        // A few hundred companies: filtered and sorted in memory, and only one page of them is sent
        List<DirectoryCompany> found = new ArrayList<>();
        for (Company c : companies.findAll(Sort.by("name", "id"))) {
            if (matches(c, q)) found.add(entry(c, jobsByKey.get(IngestService.companyKey(c.getName()))));
        }
        // A stable sort: companies with as many open jobs stay A to Z
        if (SORT_BY_OPEN_JOBS.equalsIgnoreCase(sort)) found.sort(Comparator.comparingLong(DirectoryCompany::openJobs).reversed());
        return PageResult.ofList(found, page, size);
    }

    private static boolean matches(Company c, String q) {
        if (Text.blank(q)) return true;
        String text = q.trim().toLowerCase(Locale.ROOT);
        String industry = c.getIndustry() == null ? "" : c.getIndustry().toLowerCase(Locale.ROOT);
        return c.getName().toLowerCase(Locale.ROOT).contains(text) || industry.contains(text);
    }

    private static DirectoryCompany entry(Company c, JobNames jobs) {
        JobNames counted = jobs == null ? new JobNames() : jobs;
        return new DirectoryCompany(c.getId(), c.getName(), c.getIndustry(), c.getCareersUrl(), c.getLinkedinUrl(),
                counted.total(), counted.names());
    }

    /** The open job counts of ONE grouped query, gathered per company key. */
    private Map<String, JobNames> openJobsByCompanyKey(Long userId) {
        Map<String, JobNames> byKey = new HashMap<>();
        for (CompanyJobCount count : openJobs.countOpenJobsByCompany(userId, ApplicationTracker.CREATED_SOURCE)) {
            String key = IngestService.companyKey(count.company());
            if (!key.isEmpty()) byKey.computeIfAbsent(key, k -> new JobNames()).add(count);
        }
        return byKey;
    }

    /**
     * The job company names of one company, the most jobs first. The link to the Jobs page can carry only
     * JobFilter.MAX_COMPANIES names, so only their jobs are counted: the number is what the link shows.
     */
    private static final class JobNames {

        private final List<CompanyJobCount> counts = new ArrayList<>();

        void add(CompanyJobCount count) {
            counts.add(count);
        }

        private List<CompanyJobCount> linked() {
            List<CompanyJobCount> sorted = new ArrayList<>(counts);
            sorted.sort(Comparator.comparingLong(CompanyJobCount::jobs).reversed());
            return sorted.subList(0, Math.min(sorted.size(), JobFilter.MAX_COMPANIES));
        }

        long total() {
            long total = 0;
            for (CompanyJobCount c : linked()) total += c.jobs();
            return total;
        }

        List<String> names() {
            List<String> names = new ArrayList<>();
            for (CompanyJobCount c : linked()) names.add(c.company());
            return names;
        }
    }
}
