package com.jobhunter.companies;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.jobhunter.model.Company;
import com.jobhunter.service.IngestService;
import com.jobhunter.source.ats.AtsDetector;
import com.jobhunter.util.Text;

/**
 * Finds the known company a workbook row is about, so that importing a file again updates instead of adding twice,
 * and the workbook merges with the companies the app already reads. Tried in this order:
 * <ol>
 * <li>the same name, upper / lower case aside ("ixigo" = "Ixigo");</li>
 * <li>the same LinkedIn page;</li>
 * <li>the same name once words like "Pvt Ltd" or "Technologies" are left out (IngestService.companyKey:
 * "Linearloop Pvt Ltd" = "Linearloop");</li>
 * <li>the same careers website ("careers.tcs.com" and "www.tcs.com/careers" are both tcs.com), only when it is the
 * company's own: a job platform that hosts many companies (Freshteam, Zoho Recruit, ...) says nothing about who a
 * company is, and neither does a website that two companies use.</li>
 * </ol>
 * Steps 2 to 4 only match a company that is the only candidate and that no earlier row of the same file matched, so
 * two companies of one file never end up as one.
 */
final class CompanyMatcher {

    /** How a row was matched. NAME is the plain case; the others are listed for the admin to check. */
    enum How { NAME, LINKEDIN_PAGE, SIMILAR_NAME, CAREERS_WEBSITE }

    record Match(Company company, How how) {}

    /** Websites of job platforms: the careers pages of many companies live there. */
    static final Set<String> JOB_PLATFORMS = Set.of("greenhouse.io", "lever.co", "ashbyhq.com", "myworkdayjobs.com",
            "myworkdaysite.com", "smartrecruiters.com", "workable.com", "recruitee.com", "breezy.hr", "bamboohr.com",
            "keka.com", "freshteam.com", "zohorecruit.com", "zohorecruit.in", "jobvite.com", "teamtailor.com",
            "applytojob.com", "pinpointhq.com", "avature.net", "darwinbox.in", "darwinbox.com", "icims.com", "rippling.com",
            "taleo.net", "oraclecloud.com", "successfactors.com", "successfactors.eu", "eightfold.ai", "personio.de",
            "personio.com", "jobsoid.com", "sensehq.com", "greythr.com", "careers-page.com", "notion.site", "linkedin.com",
            "naukri.com", "instahyre.com", "wellfound.com", "cutshort.io", "hirist.tech", "google.com");

    /** Country endings with a level in between: acme.co.in, acme.com.au, sbi.bank.in. */
    private static final Set<String> SECOND_LEVEL = Set.of("co", "com", "net", "org", "gov", "edu", "ac", "ltd", "bank",
            "firm", "gen", "ind", "res", "nic");
    private static final int COUNTRY_ENDING_LENGTH = 2;

    private final Map<String, Company> byName = new HashMap<>();
    private final Map<String, List<Company>> byLinkedin = new HashMap<>();
    private final Map<String, List<Company>> byKey = new HashMap<>();
    private final Map<String, List<Company>> byWebsite = new HashMap<>();
    /** How many rows of the file use each careers website: one used by two rows identifies neither. */
    private final Map<String, Integer> websitesInFile = new HashMap<>();
    /** Companies an earlier row of this file matched or added. Company has no equals(): this is the same object. */
    private final Set<Company> taken = new HashSet<>();

    CompanyMatcher(List<Company> known, List<CompanyWorkbook.CompanyRow> rows) {
        for (Company company : known) add(company);
        for (CompanyWorkbook.CompanyRow row : rows) {
            String website = website(row.careersUrl());
            if (website != null) websitesInFile.merge(website, 1, Integer::sum);
        }
    }

    /** A company added by this import: a later row with the very same name is that company again. */
    void add(Company company) {
        byName.putIfAbsent(lower(company.getName()), company);
        addTo(byLinkedin, company.getLinkedinUrl(), company);
        addTo(byKey, IngestService.companyKey(company.getName()), company);
        addTo(byWebsite, website(company.getCareersUrl()), company);
    }

    /** A row of this file is about this company: no other row is matched to it except by its very name. */
    void take(Company company) {
        taken.add(company);
    }

    /** The known company this row is about, and how it was found; empty for a new company. */
    Optional<Match> find(CompanyWorkbook.CompanyRow row) {
        Company sameName = byName.get(lower(row.name()));
        if (sameName != null) return Optional.of(new Match(sameName, How.NAME));
        Company found = onlyCandidate(byLinkedin.get(row.linkedinUrl()));
        if (found != null) return Optional.of(new Match(found, How.LINKEDIN_PAGE));
        found = onlyCandidate(byKey.get(IngestService.companyKey(row.name())));
        if (found != null) return Optional.of(new Match(found, How.SIMILAR_NAME));
        String website = website(row.careersUrl());
        if (website == null || websitesInFile.getOrDefault(website, 0) != 1) return Optional.empty();
        found = onlyCandidate(byWebsite.get(website));
        return found == null ? Optional.empty() : Optional.of(new Match(found, How.CAREERS_WEBSITE));
    }

    /** The one company in the list, when no earlier row took it; null when there is none or more than one. */
    private Company onlyCandidate(List<Company> candidates) {
        if (candidates == null || candidates.size() != 1) return null;
        Company company = candidates.get(0);
        return taken.contains(company) ? null : company;
    }

    /**
     * "https://careers.acme.co.in/jobs" -> "acme.co.in": the website a careers page belongs to. Null when there is
     * none, or when it is a job platform (one that AtsDetector recognises, or one of JOB_PLATFORMS).
     */
    static String website(String careersUrl) {
        String host = CompanyWorkbook.host(careersUrl);
        if (host == null || AtsDetector.detect(careersUrl).isPresent()) return null;
        String[] labels = host.split("\\.");
        if (labels.length < 2) return null;
        int last = labels.length - 1;
        boolean countryWithLevel = labels.length >= 3 && labels[last].length() == COUNTRY_ENDING_LENGTH
                && SECOND_LEVEL.contains(labels[last - 1]);
        int keep = countryWithLevel ? 3 : 2;
        String website = String.join(".", Arrays.copyOfRange(labels, labels.length - keep, labels.length));
        return JOB_PLATFORMS.contains(website) ? null : website;
    }

    private static void addTo(Map<String, List<Company>> index, String key, Company company) {
        if (Text.blank(key)) return;
        index.computeIfAbsent(key, k -> new ArrayList<>()).add(company);
    }

    private static String lower(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }
}
