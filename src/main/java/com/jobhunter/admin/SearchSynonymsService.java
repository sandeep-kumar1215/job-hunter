package com.jobhunter.admin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.service.SettingsStore;
import com.jobhunter.userdata.SearchSynonyms;
import com.jobhunter.userdata.SearchWords;
import com.jobhunter.util.NameLines;

/**
 * Admin → Settings → Search synonyms: groups of words a search finds for each other, one group per line, e.g.
 * "intern = internship, interns, trainee, apprentice" (userdata.SearchSynonyms; the Jobs page's search uses them
 * through userdata.SearchWords). Kept in one AppSetting row ("search.synonyms") through SettingsStore. An empty box,
 * or one that holds just the default list, saves nothing: the default applies, so a later default change reaches
 * it too. Every line is checked before anything is saved, and the message names the line.
 * The search reads the groups from memory: they are handed over at start-up and after every save.
 */
@Service
public class SearchSynonymsService {

    static final String SETTING = "search.synonyms";
    /** The longest list the setting holds: model/AppSetting keeps at most 2000 characters (about 50 groups). */
    static final int MAX_LIST_LENGTH = 2000;
    private static final String BOX = "Search synonyms";

    /**
     * The admin's card (GET and PUT /api/admin/search-synonyms): the groups in use, one per line, the default list
     * ("Put back the default list"), how many groups are in use, and the limits of the box.
     */
    public record AdminView(String synonyms, String defaultSynonyms, int groups, Map<String, Integer> limits) {}

    private final SettingsStore settings;

    public SearchSynonymsService(SettingsStore settings) {
        this.settings = settings;
    }

    /**
     * At start-up the search gets the admin's saved groups (until then it has the default ones). A database that
     * cannot be read now never stops the start: the default groups stay until the admin's card is opened again.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void useSavedSynonyms() {
        try {
            SearchSynonyms.use(savedLines().orElse(null));
        } catch (RuntimeException e) {
            SearchSynonyms.use(null);
        }
    }

    /** The card: the groups in use (the admin's, or the default ones), the default list and the limits. */
    @Transactional(readOnly = true)
    public AdminView adminView() {
        List<NameLines.Line> lines = savedLines().orElseGet(SearchSynonymsService::defaultLines);
        Map<String, Integer> limits = Map.of("groups", SearchSynonyms.MAX_GROUPS, "nameLength",
                SearchSynonyms.MAX_NAME_LENGTH, "otherNames", SearchSynonyms.MAX_OTHER_NAMES, "listLength", MAX_LIST_LENGTH);
        return new AdminView(NameLines.textOf(lines), SearchSynonyms.DEFAULT_LINES, lines.size(), limits);
    }

    /**
     * Saves the groups, one per line; the search uses them at once. An empty box goes back to the default list.
     * IllegalArgumentException, naming the box and the line, when a line breaks a rule (nothing is saved then).
     */
    @Transactional
    public AdminView change(String typed) {
        String text = checkedList(typed);
        settings.set(SETTING, text);
        SearchSynonyms.use(text == null ? null : NameLines.parse(text, SearchSynonyms.RULES));
        return adminView();
    }

    /**
     * The list as it is saved (one group per line, tidied), or null for an empty box or the default list;
     * IllegalArgumentException naming the box and the line when one breaks a rule or the list is too long.
     */
    static String checkedList(String typed) {
        if (NameLines.tidy(typed).isEmpty()) return null;
        String text;
        try {
            List<NameLines.Line> lines = NameLines.parse(typed, SearchSynonyms.RULES);
            refuseNamesNeverSearched(typed, lines);
            text = NameLines.textOf(lines);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(BOX + " · " + e.getMessage(), e);
        }
        if (text.length() > MAX_LIST_LENGTH) {
            throw new IllegalArgumentException(BOX + " · the list is too long: at most " + MAX_LIST_LENGTH
                    + " characters in all, now " + text.length() + ". Remove some lines or other names.");
        }
        return text.equals(SearchSynonyms.DEFAULT_LINES) ? null : text;
    }

    /**
     * A name the search never looks for (one letter, only signs, or filler words like "jobs": SearchWords leaves
     * them out) could never be found: refused with its line, counted as NameLines counts (empty lines too).
     */
    private static void refuseNamesNeverSearched(String typed, List<NameLines.Line> lines) {
        String[] rows = typed.split("\\R", -1);
        int next = 0;
        for (int row = 0; row < rows.length && next < lines.size(); row++) {
            if (NameLines.tidy(rows[row]).isEmpty()) continue;
            NameLines.Line line = lines.get(next++);
            List<String> names = new ArrayList<>(line.others());
            names.add(0, line.name());
            for (String name : names) {
                if (SearchWords.keyOf(name).isEmpty()) {
                    throw new IllegalArgumentException("Line " + (row + 1) + ": \"" + name + "\" is never searched for:"
                            + " a search leaves out one-letter words and filler words like in, for and jobs");
                }
            }
        }
    }

    /** The admin's saved groups; empty when he saved none, or when a value edited by hand breaks a rule. */
    private Optional<List<NameLines.Line>> savedLines() {
        Optional<String> saved = settings.get(SETTING);
        if (saved.isEmpty()) return Optional.empty();
        try {
            return Optional.of(NameLines.parse(saved.get(), SearchSynonyms.RULES));
        } catch (IllegalArgumentException e) {
            return Optional.empty();       // edited by hand and wrong: the default list applies until a right one is saved
        }
    }

    private static List<NameLines.Line> defaultLines() {
        return NameLines.parse(SearchSynonyms.DEFAULT_LINES, SearchSynonyms.RULES);
    }
}
