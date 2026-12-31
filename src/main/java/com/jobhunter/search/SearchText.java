package com.jobhunter.search;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The text typed in the Jobs page's search box, prepared for its uses: normalised ("  Java   Developer " and
 * "java developer" are the same search), cleaned for the search log and the backlog (forBacklog: no punctuation
 * noise, no half-typed scraps such as "b;" or "jo", no contact details), and made safe for the SQL LIKE pattern of
 * the jobs query (control characters out, wildcards escaped).
 */
public final class SearchText {

    /** Longest search kept in the log and the backlog. */
    public static final int MAX_QUERY_LENGTH = 100;

    /** A search worth keeping has at least this many letters in all ("b;", "jo" and "c" are not searches yet) ... */
    public static final int MIN_LETTERS = 3;
    /** ... and at least one word of this many letters that is not a stop word. */
    public static final int MIN_WORD_LETTERS = 2;

    /**
     * The escape character of the LIKE patterns. The query must name it ("like :q escape '\'"), as the contacts search
     * does: without it Hibernate adds escape '' on H2 and PostgreSQL, and then nothing can be escaped.
     */
    private static final String LIKE_ESCAPE = "\\";

    /** Control characters (tab, line breaks, NUL, ...) and every kind of space (also the non-breaking one). */
    private static final String CONTROLS_AND_SPACES = "[\\p{Cc}\\p{Z}]+";
    /** Control characters only (tab, line breaks, NUL, ...). */
    private static final String CONTROLS = "\\p{Cc}";
    /** Invisible format characters: zero-width space, right-to-left override, byte-order mark, ... */
    private static final String INVISIBLE = "\\p{Cf}";
    /** An Indian mobile number has ten digits; no job search has that many. */
    private static final int PHONE_NUMBER_DIGITS = 10;

    /**
     * What forBacklog keeps: letters (with their accents and vowel signs), digits, spaces, and the + # . - of
     * c++, c#, .net, node.js and front-end. Any other character (; , / ( ) ! ? ...) becomes a space.
     */
    private static final String NOT_KEPT = "[^\\p{L}\\p{M}\\p{N}+#. -]";
    /** Apostrophes are left out, not made a space: "women's" stays one word. */
    private static final String APOSTROPHES = "['\u2019]";
    /** A word starts with a letter or a digit ("#java" is java, "-sales" is sales); ".net" keeps its dot. */
    private static final String LEADING_SYMBOLS = "^[-#+]+";
    /** ... and does not end with a dot or a dash ("developer." is developer, "sr." is sr). */
    private static final String TRAILING_SYMBOLS = "[.-]+$";
    /** Words that say nothing about the job wanted on their own: "jobs in", "the" or "new jobs" is not a search. */
    /**
     * The one-letter words that are a search on their own (the languages C and R); any other single letter at the
     * end of a search is a half-typed scrap ("java i" on the way to "java internship") and is left out of the backlog.
     * Inside a search a letter stays: "sap s/4hana" is "sap s 4hana".
     */
    private static final Set<String> ONE_LETTER_WORDS = Set.of("c", "r");
    private static final Set<String> STOP_WORDS = Set.of(
            "a", "an", "the", "and", "or", "of", "in", "on", "at", "for", "to", "with", "by", "from", "as", "is",
            "are", "be", "i", "me", "my", "we", "you", "it", "this", "that", "any", "all", "now", "today", "near",
            "new", "latest", "job", "jobs", "vacancy", "vacancies", "opening", "openings", "hiring", "position",
            "positions", "role", "roles", "post", "posts", "career", "careers", "work");

    private SearchText() {}

    /**
     * Invisible characters are removed (they only hide or disguise text), control characters and runs of spaces
     * become one space, then trimmed, lower case and cut to MAX_QUERY_LENGTH characters.
     * Returns "" for null or a search of only spaces.
     */
    public static String normalise(String typed) {
        if (typed == null) return "";
        String text = typed.replaceAll(INVISIBLE, "").replaceAll(CONTROLS_AND_SPACES, " ").trim().toLowerCase(Locale.ROOT);
        if (text.length() <= MAX_QUERY_LENGTH) return text;
        int end = MAX_QUERY_LENGTH;
        // Never cut an emoji (two Java chars) in half
        if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return text.substring(0, end).trim();
    }

    /**
     * The search as the search log and the backlog keep it, or "" when it is not worth keeping. Normalised (see
     * normalise), then: apostrophes out; any character that is not a letter, a digit, a space or one of + # . -
     * becomes a space; a word loses its leading - # + and its trailing . -; a word with no letter or digit left goes,
     * and so does a single letter other than c and r at the end ("java i" is "java").
     * Not worth keeping (""): contact details or a link (looksPersonal: never logged, never sent to a job site), fewer
     * than MIN_LETTERS letters in all, or no word of MIN_WORD_LETTERS letters that is not a stop word.
     * So "Java/Spring, Boot!" is "java spring boot", "C++ Developer" is "c++ developer", and "b;o", "jo" and
     * "jobs in" are "".
     */
    public static String forBacklog(String typed) {
        String text = normalise(typed);
        if (looksPersonal(text)) return "";
        text = text.replaceAll(APOSTROPHES, "").replaceAll(NOT_KEPT, " ");
        List<String> words = new ArrayList<>();
        for (String word : text.split(" ")) {
            String tidy = word.replaceAll(LEADING_SYMBOLS, "").replaceAll(TRAILING_SYMBOLS, "");
            if (hasLetterOrDigit(tidy)) words.add(tidy);
        }
        if (words.size() > 1 && strayLetter(words.get(words.size() - 1))) words.remove(words.size() - 1);
        return worthKeeping(words) ? String.join(" ", words) : "";
    }

    /** A single letter other than c and r (ONE_LETTER_WORDS): the "i" of "java i". A digit ("java 8") is no letter. */
    private static boolean strayLetter(String word) {
        return word.length() == 1 && Character.isLetter(word.charAt(0)) && !ONE_LETTER_WORDS.contains(word);
    }

    /** At least MIN_LETTERS letters in all, and one word of MIN_WORD_LETTERS letters that is not a stop word. */
    private static boolean worthKeeping(List<String> words) {
        int letters = 0;
        boolean hasRealWord = false;
        for (String word : words) {
            int inWord = letters(word);
            letters += inWord;
            if (inWord >= MIN_WORD_LETTERS && !STOP_WORDS.contains(word)) hasRealWord = true;
        }
        return letters >= MIN_LETTERS && hasRealWord;
    }

    private static int letters(String word) {
        int count = 0;
        for (int i = 0; i < word.length(); i++) {
            if (Character.isLetter(word.charAt(i))) count++;
        }
        return count;
    }

    private static boolean hasLetterOrDigit(String word) {
        for (int i = 0; i < word.length(); i++) {
            if (Character.isLetterOrDigit(word.charAt(i))) return true;
        }
        return false;
    }

    /**
     * True for a search that is contact details or a link rather than job words: an e-mail address, a phone number
     * or a web address. It may be somebody's personal data, so it stays out of the log and the backlog: the admin
     * never sees it and it is never sent to the job sites.
     */
    public static boolean looksPersonal(String query) {
        if (query.contains("@") || query.contains("://") || query.contains("www.")) return true;
        int digits = 0;
        for (char c : query.toCharArray()) {
            if (Character.isDigit(c)) digits++;
        }
        return digits >= PHONE_NUMBER_DIGITS;
    }

    /** The typed text with control characters as spaces: PostgreSQL refuses a NUL character in a query. Null stays null. */
    public static String withoutControlCharacters(String typed) {
        return typed == null ? null : typed.replaceAll(CONTROLS, " ");
    }

    /**
     * The typed text with LIKE's wildcards made literal: in a LIKE pattern "%" matches any text and "_" any one
     * character, so a search for "50%" or "c_sharp" must escape them (and the escape character itself).
     * Null stays null.
     */
    public static String escapeLike(String text) {
        if (text == null) return null;
        return text.replace(LIKE_ESCAPE, LIKE_ESCAPE + LIKE_ESCAPE)
                .replace("%", LIKE_ESCAPE + "%")
                .replace("_", LIKE_ESCAPE + "_");
    }
}
