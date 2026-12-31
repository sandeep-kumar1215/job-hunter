package com.jobhunter.savedsearch;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.jobhunter.search.SearchText;
import com.jobhunter.service.Regions;
import com.jobhunter.userdata.JobFilter;
import com.jobhunter.util.Text;

/**
 * The filters of one saved search, cleaned up: the same values the Jobs page keeps in its address (q, where, exp,
 * type, loc, company). They are checked by building the Jobs page's own filter (userdata.JobFilter), so a bad value
 * is refused with exactly the message GET /api/jobs gives ("exp must be intern, 0-1, ..."). From them come the filter
 * for counting new jobs, the short summary the Home page shows and the /jobs address that opens the search again.
 *
 * Which jobs count: the ones the Jobs page shows for the address of jobsLink(), newest first, every date and score:
 * a search (words in q) or a company shows every open job that has them; without either, a user with "Match my
 * skills" on sees the jobs that fit his skills, as on the Jobs page.
 *
 * @param q         the search box, or null
 * @param where     remote, international, all or a region's key; null = India (the Jobs page's default)
 * @param exp       intern, 0-1, 1-3, 3-5 or 5-7; null = any
 * @param type      internship, full_time, contract or part_time; null = any
 * @param loc       a city, or null
 * @param companies exact company names; empty for any company
 */
public record SavedSearchFilters(String q, String where, String exp, String type, String loc, List<String> companies) {

    /** The Jobs page's list for finding jobs: everything but the jobs the user hid or was rejected for. */
    private static final String ACTIVE_LIST = "ACTIVE";
    private static final String NEWEST_FIRST = "new";
    private static final String SEPARATOR = " · ";
    private static final Map<String, String> PLACE_LABELS = Map.of("remote", "Remote", "international", "International",
            "all", "All places");
    private static final Map<String, String> EXP_LABELS = Map.of("intern", "Internship", "0-1", "Fresher (0–1 yr)",
            "1-3", "1–3 years", "3-5", "3–5 years", "5-7", "5–7 years");
    private static final Map<String, String> TYPE_LABELS = Map.of("internship", "Internship", "full_time", "Full-time",
            "contract", "Contract", "part_time", "Part-time");

    /**
     * The filters as typed, checked and in the address's form: blank or default values become null (any), where /
     * exp / type their key in lower case. IllegalArgumentException with the Jobs page's message for a bad value, or
     * for a text longer than the search box allows.
     */
    public static SavedSearchFilters of(String q, String where, String exp, String type, String loc, List<String> company) {
        String text = cleanText("q", SearchText.withoutControlCharacters(q));
        String city = cleanText("loc", SearchText.withoutControlCharacters(loc));
        List<String> names = companyNames(company);
        JobFilter checked = jobFilter(text, where, exp, type, city, names, false);
        String place = "india".equals(checked.whereKey()) ? null : checked.whereKey();
        String band = checked.experience() == JobFilter.Experience.ANY ? null : checked.experience().text();
        String kind = checked.jobType() == null ? null : checked.jobTypeKey();
        return new SavedSearchFilters(text, place, band, kind, city, names);
    }

    /** The filters stored in a saved search (checked when it was saved). */
    public static SavedSearchFilters of(SavedSearch saved) {
        return new SavedSearchFilters(saved.getQ(), saved.getPlace(), saved.getExp(), saved.getJobType(),
                saved.getLocation(), namesOf(saved.getCompanies()));
    }

    /** The Jobs page's filter for these values (see the class comment for skillMode). */
    public JobFilter jobFilter(boolean skillMode) {
        return jobFilter(q, where, exp, type, loc, companies, skillMode);
    }

    private static JobFilter jobFilter(String q, String where, String exp, String type, String loc, List<String> companies,
                                       boolean skillMode) {
        boolean skillsOnly = skillMode && !JobFilter.isSearch(q) && companies.isEmpty();
        return JobFilter.of(ACTIVE_LIST, 0, skillsOnly, null, null, null, q, companies, NEWEST_FIRST, where)
                .withLocation(loc).withExperience(exp).withJobType(type);
    }

    /** True when both name the same jobs (the search text in any case). */
    public boolean sameAs(SavedSearchFilters other) {
        return equalIgnoringCase(q, other.q) && equalIgnoringCase(where, other.where) && equalIgnoringCase(exp, other.exp)
                && equalIgnoringCase(type, other.type) && equalIgnoringCase(loc, other.loc)
                && String.join("\n", companies).equalsIgnoreCase(String.join("\n", other.companies));
    }

    /** "“java intern” · Remote · Internship · Pune · Acme": what the search looks for, in a few words. */
    public String summary() {
        List<String> parts = new ArrayList<>();
        if (q != null) parts.add("“" + q + "”");
        parts.add(placeLabel());
        if (exp != null) parts.add(EXP_LABELS.getOrDefault(exp, exp));
        if (type != null) parts.add(TYPE_LABELS.getOrDefault(type, type));
        if (loc != null) parts.add(loc);
        if (companies.size() == 1) parts.add(companies.get(0));
        if (companies.size() > 1) parts.add(companies.size() + " companies");
        return String.join(SEPARATOR, parts);
    }

    /** A name for the search when the user gives none: its words, or else its summary. */
    public String defaultName() {
        return Text.cut(q != null ? q : summary(), SavedSearch.MAX_NAME);
    }

    /**
     * The Jobs page with these filters, newest first: /jobs?q=java&where=remote&sort=new. Without search words also
     * every date and score (days=0, min=0), so the page shows the jobs the "N new" counted.
     */
    public String jobsLink() {
        List<String> parameters = new ArrayList<>();
        addIfSet(parameters, "q", q);
        addIfSet(parameters, "where", where);
        addIfSet(parameters, "loc", loc);
        addIfSet(parameters, "exp", exp);
        addIfSet(parameters, "type", type);
        for (String name : companies) addIfSet(parameters, "company", name);
        if (!companies.isEmpty()) {
            addIfSet(parameters, "label", companies.size() == 1 ? companies.get(0) : companies.size() + " companies");
        }
        if (!JobFilter.isSearch(q)) {
            addIfSet(parameters, "days", "0");
            addIfSet(parameters, "min", "0");
        }
        addIfSet(parameters, "sort", NEWEST_FIRST);
        return "/jobs?" + String.join("&", parameters);
    }

    /** The company names one per line, as SavedSearch stores them. */
    public String companiesText() {
        return companies.isEmpty() ? null : String.join("\n", companies);
    }

    private String placeLabel() {
        if (where == null) return Regions.INDIA_LABEL;
        String named = PLACE_LABELS.get(where);
        if (named != null) return named;
        return Regions.byKey(where).map(Regions.Region::label).orElse(where);
    }

    /**
     * "name=value", form-encoded as the browser's URLSearchParams reads it back on the Jobs page: a space as "+",
     * "+" itself as "%2B" ("c++" stays "c++").
     */
    private static void addIfSet(List<String> parameters, String name, String value) {
        if (value != null) parameters.add(name + "=" + URLEncoder.encode(value, StandardCharsets.UTF_8));
    }

    /** Trimmed, null when blank; IllegalArgumentException when longer than the search box allows. */
    private static String cleanText(String parameter, String typed) {
        if (Text.blank(typed)) return null;
        String text = typed.trim();
        if (text.length() > SavedSearch.MAX_TEXT) {
            throw new IllegalArgumentException(parameter + " must be at most " + SavedSearch.MAX_TEXT + " characters");
        }
        return text;
    }

    /** The company names: trimmed, no blanks, each once; at most JobFilter.MAX_COMPANIES, as the Jobs page sends. */
    private static List<String> companyNames(List<String> typed) {
        List<String> names = new ArrayList<>();
        if (typed == null) return names;
        for (String name : typed) {
            String clean = cleanText("company", SearchText.withoutControlCharacters(name));
            if (clean == null || containsIgnoringCase(names, clean)) continue;
            names.add(clean);
        }
        if (names.size() > JobFilter.MAX_COMPANIES) {
            throw new IllegalArgumentException("company: at most " + JobFilter.MAX_COMPANIES + " names");
        }
        return names;
    }

    private static List<String> namesOf(String lines) {
        List<String> names = new ArrayList<>();
        if (Text.blank(lines)) return names;
        for (String line : lines.split("\n")) if (!line.isBlank()) names.add(line.trim());
        return names;
    }

    private static boolean containsIgnoringCase(List<String> names, String name) {
        for (String n : names) if (n.equalsIgnoreCase(name)) return true;
        return false;
    }

    private static boolean equalIgnoringCase(String a, String b) {
        return a == null ? b == null : b != null && a.toLowerCase(Locale.ROOT).equals(b.toLowerCase(Locale.ROOT));
    }
}
