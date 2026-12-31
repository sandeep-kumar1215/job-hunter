package com.jobhunter.userdata;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.jobhunter.util.NameLines;

/**
 * The search synonyms: groups of words that mean the same to a job seeker, one group per line, e.g.
 * "intern = internship, interns, trainee, apprentice". A word typed in the Jobs page's search box also finds the
 * jobs that use another word of its group (SearchWords), so "java internship" finds "Java Developer Intern".
 * Every name of a line stands for all the others ("trainee" finds the interns too); a name in two lines gets the
 * names of both.
 * The admin edits the groups in Admin → Settings → Search synonyms (admin/SearchSynonymsService saves them and hands
 * them over with use()); until he saves some, DEFAULT_LINES apply. The groups are kept in memory, like the cities
 * (CityNames): a search never waits for the database.
 */
public final class SearchSynonyms {

    /** The most groups, and the longest name, the admin's box may hold. */
    public static final int MAX_GROUPS = 100;
    public static final int MAX_NAME_LENGTH = 40;
    /** The most other names after "=" in one line. */
    public static final int MAX_OTHER_NAMES = 12;

    /**
     * The rules of the admin's box (the characters a name may use). A name the search never looks for, a single
     * letter or a filler word like "jobs" (SearchWords), is refused by admin/SearchSynonymsService.
     */
    public static final NameLines.Rules RULES = new NameLines.Rules("group", "groups", MAX_GROUPS, MAX_NAME_LENGTH,
            MAX_OTHER_NAMES, Pattern.compile("[\\p{L}\\p{M}\\p{N} +#.&'/_-]+"),
            "letters, digits, spaces and + # . & ' / _ -");

    /** The groups before the admin changes them: the words students and young professionals search for most. */
    public static final String DEFAULT_LINES = String.join("\n",
            "intern = internship, interns, trainee, apprentice",
            "fresher = freshers, entry level, entry-level, graduate, new grad, campus",
            "sde = software development engineer, software engineer",
            "ml = machine learning",
            "ai = artificial intelligence",
            "js = javascript",
            "react = reactjs, react.js",
            "nodejs = node.js, node js",
            "dotnet = .net, c#",
            "qa = tester, testing, quality assurance",
            "devops = sre, site reliability",
            "frontend = front end, front-end",
            "backend = back end, back-end",
            "fullstack = full stack, full-stack",
            "hr = human resources",
            "wfh = work from home, remote");

    private static final Map<String, List<String>> DEFAULT_GROUPS = groupsOf(NameLines.parse(DEFAULT_LINES, RULES));
    /** The groups in use: each name (as SearchWords.keyOf writes it) and every name of its groups, in lower case. */
    private static volatile Map<String, List<String>> current = DEFAULT_GROUPS;

    private SearchSynonyms() {}

    /**
     * Every name of the groups this word or phrase is in, itself included, in lower case ("intern" gives intern,
     * internship, interns, trainee, apprentice); empty when it is in no group. The key is written as
     * SearchWords.keyOf writes it: lower case, the words separated by one space.
     */
    public static List<String> namesFor(String key) {
        return current.getOrDefault(key, List.of());
    }

    /** True when this word or phrase is a name of a group. */
    public static boolean isName(String key) {
        return current.containsKey(key);
    }

    /** From now on the search uses these groups (the admin's lines); null or empty = the default groups again. */
    public static void use(List<NameLines.Line> lines) {
        current = lines == null || lines.isEmpty() ? DEFAULT_GROUPS : groupsOf(lines);
    }

    /** The lines as a lookup: each name of a line gives every name of the lines it is in. */
    static Map<String, List<String>> groupsOf(List<NameLines.Line> lines) {
        Map<String, Set<String>> names = new HashMap<>();
        for (NameLines.Line line : lines) {
            List<String> group = new ArrayList<>();
            group.add(line.name().toLowerCase(Locale.ROOT));
            for (String other : line.others()) group.add(other.toLowerCase(Locale.ROOT));
            for (String name : group) {
                String key = SearchWords.keyOf(name);
                if (!key.isEmpty()) names.computeIfAbsent(key, k -> new LinkedHashSet<>()).addAll(group);
            }
        }
        Map<String, List<String>> lookup = new HashMap<>();
        for (Map.Entry<String, Set<String>> entry : names.entrySet()) {
            lookup.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        return Map.copyOf(lookup);
    }
}
