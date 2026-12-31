package com.jobhunter.health;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.service.SettingsStore;
import com.jobhunter.userdata.SearchWords;
import com.jobhunter.util.NameLines;

/**
 * Admin → Settings → Self-test searches: the searches the self-test runs every day (SelfTestService), one per line,
 * e.g. "java" or "data analyst". Each must find open jobs, as a student typing it on the Jobs page would. Kept in one
 * AppSetting row ("health.searches") through SettingsStore, like the search synonyms (admin.SearchSynonymsService):
 * an empty box, or the default list, saves nothing, so the default applies. Every line is checked before anything is
 * saved, and the message names the line.
 */
@Service
public class HealthSearchesService {

    static final String SETTING = "health.searches";
    public static final String DEFAULT_LINES = String.join("\n",
            "internship", "java", "python", "fresher", "data analyst", "software engineer");
    static final int MAX_SEARCHES = 20;
    static final int MAX_SEARCH_LENGTH = 60;
    private static final String BOX = "Self-test searches";
    private static final NameLines.Rules RULES = new NameLines.Rules("search", "searches", MAX_SEARCHES,
            MAX_SEARCH_LENGTH, 0, Pattern.compile("[^,=]+"), "letters, digits, spaces and signs (no commas or =)");

    /**
     * The admin's card (GET and PUT /api/admin/health/searches): the searches in use, one per line, the default list
     * ("Put back the default list"), how many there are, and the limits of the box.
     */
    public record AdminView(String searches, String defaultSearches, int count, Map<String, Integer> limits) {}

    private final SettingsStore settings;

    public HealthSearchesService(SettingsStore settings) {
        this.settings = settings;
    }

    /** The searches in use: the admin's, or the default ones (also when a value edited by hand breaks a rule). */
    public List<String> searches() {
        String saved = settings.get(SETTING).orElse(DEFAULT_LINES);
        try {
            return namesOf(checkedLines(saved));
        } catch (IllegalArgumentException e) {
            return namesOf(checkedLines(DEFAULT_LINES));
        }
    }

    @Transactional(readOnly = true)
    public AdminView adminView() {
        List<String> searches = searches();
        Map<String, Integer> limits = Map.of("searches", MAX_SEARCHES, "searchLength", MAX_SEARCH_LENGTH);
        return new AdminView(String.join("\n", searches), DEFAULT_LINES, searches.size(), limits);
    }

    /**
     * Saves the searches, one per line; an empty box goes back to the default list. IllegalArgumentException,
     * naming the box and the line, when a line breaks a rule (nothing is saved then).
     */
    @Transactional
    public AdminView change(String typed) {
        String text = NameLines.tidy(typed).isEmpty() ? null : String.join("\n", namesOf(checkedList(typed)));
        settings.set(SETTING, DEFAULT_LINES.equals(text) ? null : text);
        return adminView();
    }

    /** The lines with the box's name in front of a refusal: "Self-test searches · Line 2: ...". */
    private static List<NameLines.Line> checkedList(String typed) {
        try {
            return checkedLines(typed);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(BOX + " · " + e.getMessage(), e);
        }
    }

    /**
     * The lines, each checked: the NameLines rules (length, repeats, at most MAX_SEARCHES), and a search must have a
     * word the Jobs page looks for: "jobs" or "!!" alone would find nothing on any day.
     */
    private static List<NameLines.Line> checkedLines(String typed) {
        List<NameLines.Line> lines = NameLines.parse(typed, RULES);
        for (int i = 0; i < lines.size(); i++) {
            String search = lines.get(i).name();
            if (!SearchWords.hasWords(search)) {
                throw new IllegalArgumentException("Search " + (i + 1) + ": \"" + search + "\" has no word the Jobs "
                        + "page searches for (one-letter words and filler words like in, for and jobs are left out)");
            }
        }
        return lines;
    }

    private static List<String> namesOf(List<NameLines.Line> lines) {
        return lines.stream().map(NameLines.Line::name).toList();
    }
}
