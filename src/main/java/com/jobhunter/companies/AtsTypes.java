package com.jobhunter.companies;

import java.util.Locale;
import java.util.Set;

import com.jobhunter.source.ats.AtsFeeds;
import com.jobhunter.util.Text;

/**
 * What the values of Company.atsType mean, in one place:
 * <ul>
 * <li>a job system the app reads (AtsFeeds.SUPPORTED: greenhouse, lever, workday, ...): every refresh reads the
 * company's jobs;</li>
 * <li>a job system the app recognises but cannot read (darwinbox, icims, rippling, ...) or "custom" (the company's own
 * job site): a careers link;</li>
 * <li>nothing, UNKNOWN ("unknown": nobody has found out yet, e.g. data/companies-feeds.json) or NONE ("none": "Add
 * company" found no job system): undecided, so the company discovery looks at the careers page again;</li>
 * <li>a name with a question mark ("successfactors?"): a GUESS nobody has confirmed. The research behind
 * data/companies-feeds.json wrote it for "looks like SuccessFactors", and CompanyFeedSource marks a reader whose feed
 * settings are missing this way. The app cannot read a guess, so normalise() stores it as UNKNOWN (guessedSystem()
 * keeps the name for the company's note) and the discovery finds the real system on the careers page.</li>
 * </ul>
 */
public final class AtsTypes {

    /** Nobody has found out the company's job system yet. */
    public static final String UNKNOWN = "unknown";
    /** "Add company" looked and found no job system. */
    public static final String NONE = "none";
    /** The mark of a guess: "successfactors?". */
    static final String GUESS_MARK = "?";
    private static final Set<String> UNDECIDED = Set.of(UNKNOWN, NONE);
    private static final int MAX_TYPE = 40;

    private AtsTypes() {}

    /**
     * The one spelling the app stores: trimmed and in lower case; a guess ("SuccessFactors ?") becomes UNKNOWN;
     * nothing stays null.
     */
    public static String normalise(String type) {
        if (Text.blank(type)) return null;
        String clean = type.strip().toLowerCase(Locale.ROOT);
        if (clean.endsWith(GUESS_MARK)) return UNKNOWN;
        return Text.cut(clean, MAX_TYPE);
    }

    /** True for "successfactors?" and the like (see the class comment). */
    public static boolean isGuess(String type) {
        return type != null && type.strip().endsWith(GUESS_MARK);
    }

    /** The system a guess names: "successfactors?" -> "successfactors"; null when the type is no guess. */
    public static String guessedSystem(String type) {
        if (!isGuess(type)) return null;
        String name = type.strip();
        while (name.endsWith(GUESS_MARK)) name = name.substring(0, name.length() - 1).strip();
        return name.isEmpty() ? null : name.toLowerCase(Locale.ROOT);
    }

    /**
     * True when nobody knows the company's job system yet: no type, UNKNOWN, NONE or a guess. The discovery looks at
     * such a company's careers page whenever it is due (CompanyDiscovery.isDue), like at every other company without
     * a reader.
     */
    public static boolean isUndecided(String type) {
        if (Text.blank(type) || isGuess(type)) return true;
        return UNDECIDED.contains(type.strip().toLowerCase(Locale.ROOT));
    }

    /**
     * data/companies-feeds.json is applied at every start (service/CompanyService). True when its entry must leave
     * the company's job system alone: the entry has no reader (unknown, none, custom, a guess) and the company has
     * one, found since by the discovery or "Add company". A reader in the file is a verified feed and always wins.
     */
    public static boolean keepsStoredReader(String fileType, String storedType) {
        return !AtsFeeds.supports(normalise(fileType)) && AtsFeeds.supports(storedType);
    }
}
