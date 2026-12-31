package com.jobhunter.userdata;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * The words typed in the Jobs page's search box, as the page query looks for them (repo.JobPageQueryImpl):
 * <ul>
 *   <li>Every word must be found: "java internship" lists the jobs that have java AND internship, each in the title,
 *       the company, the place, the description or the user's matched skills.</li>
 *   <li>A word also finds the other names of its synonym group (SearchSynonyms: internship finds intern, trainee and
 *       apprentice) and its singular ("developers" finds developer). Words that together are one name of a group
 *       ("machine learning", "entry level") count as one word.</li>
 *   <li>Words that name a city ("bangalore", "navi mumbai") find every name of the city (CityNames), in the job's
 *       place, title or company only: a description often names the company's other offices too.</li>
 *   <li>A short word (2 or 3 characters: ai, hr, qa, ml, c#, sql, aws) must stand alone as a word of the title,
 *       company, place or matched skills. Inside other words it would also find "maintain", "through", "html",
 *       "laws" or "Mumbai", and long descriptions are full of those.</li>
 *   <li>A word of 4 to 6 characters (java, react, intern) must stand alone as a word everywhere, the description
 *       included: inside other words "intern" would also find "internal", "international" and "internet", and
 *       "java" would find "javascript". Its plural is looked for too (intern also finds interns). Longer names
 *       (internship, javascript) are found inside other words, as before.</li>
 *   <li>Signs between words do not count ("java; spring" is java and spring); signs that belong to a word stay
 *       (c++, c#, .net, node.js, 50%). One-letter words and filler words ("in", "for", "jobs") are left out.</li>
 * </ul>
 * The words are plain values: the page query gets them as escaped LIKE parameters, never as query text.
 */
public final class SearchWords {

    /**
     * One word (or phrase) of the search and every name that finds it, in lower case.
     *
     * @param typed      the word as the search understood it ("internship", "machine learning")
     * @param anywhere   names looked for inside the title, company, place, matched skills and description
     * @param wholeWords names of up to 6 characters that must stand alone as a word of the title, company, place or
     *                   matched skills
     * @param descriptionWords the names of 4 to 6 characters among them: they must stand alone as a word of the
     *                   description too (the shorter ones are not looked for in the description at all)
     * @param places     the names of a city, looked for in the place, title and company only
     */
    public record Term(String typed, List<String> anywhere, List<String> wholeWords, List<String> descriptionWords,
                       List<String> places) {

        /**
         * The other names this word also finds, for the page: internship also finds intern, trainee, apprentice.
         * A plural the search added by itself (java -> javas) is not worth showing.
         */
        public List<String> alsoFinds() {
            Set<String> others = new LinkedHashSet<>();
            others.addAll(anywhere);
            others.addAll(wholeWords);
            others.addAll(places);
            others.remove(typed);
            for (String name : wholeWords) pluralOf(name).ifPresent(others::remove);
            return List.copyOf(others);
        }
    }

    /** The most words one search looks for (the box takes 60 characters); more would only make the query long. */
    public static final int MAX_TERMS = 8;
    /** Names of up to this many characters (ai, hr, qa, sql, c#) must stand alone as a word (see the class comment). */
    public static final int SHORT_WORD_LENGTH = 3;
    /**
     * Names of up to this many characters (java, react, intern) must stand alone as a word in the description too;
     * longer ones (internship, javascript) are rarely the inside of another word, so they are found anywhere.
     */
    public static final int MEDIUM_WORD_LENGTH = 6;
    /** The most words of one phrase of the synonyms or of a city name ("software development engineer"). */
    static final int MAX_PHRASE_WORDS = 4;
    /** Only words of at least this length can be plural: "aws", "ios" and "news" are not. */
    private static final int MIN_PLURAL_LENGTH = 5;
    /** The shortest word looked for: a single letter is in nearly every job. */
    private static final int MIN_WORD_LENGTH = 2;
    /**
     * The signs that separate the words of a job's texts for the whole-word test: the page query turns them into
     * spaces, so "AI/ML Engineer" and "Engineer (AI)" both have the word "ai". No quote: the query writes it as text.
     */
    public static final String SEPARATORS = "/,()[]-.|:;";
    /** Signs that may be part of a typed word: c++, c#, .net, node.js, r&d, o'neil, c_sharp, 50%. Others separate words. */
    private static final String WORD_SIGNS = "+#.&'_%\\";
    /** Signs a word does not start with ("'intern'", "+java"); a single dot before a letter does (.net). */
    private static final String NOT_FIRST = "+#.&'_%\\";
    /** Signs a word does not end with ("developer.", "intern'"); + # and % do (c++, c#, 50%). */
    private static final String NOT_LAST = ".&'_\\";
    /** Words that only glue a search together: "jobs for freshers in pune" looks for freshers and pune. */
    private static final Set<String> FILLER_WORDS = Set.of("an", "and", "at", "for", "in", "of", "on", "or", "the",
            "to", "with", "near", "job", "jobs", "vacancy", "vacancies", "opening", "openings", "hiring");
    /** Invisible format characters (zero-width space, ...): taken out, so they never split a word in two. */
    private static final String INVISIBLE = "\\p{Cf}";

    private SearchWords() {}

    // ------------------------------------------------------------------ the search

    /** The words of the search box as the page query looks for them; empty when nothing is left to look for. */
    public static List<Term> termsOf(String typed) {
        List<String> words = wordsOf(typed);
        List<Term> terms = new ArrayList<>();
        int next = 0;
        while (next < words.size() && terms.size() < MAX_TERMS) {
            int length = phraseLength(words, next);
            terms.add(termFor(String.join(" ", words.subList(next, next + length)), length == 1));
            next += length;
        }
        return List.copyOf(terms);
    }

    /** True when the text has at least one word to look for (a search of only signs or filler words has none). */
    public static boolean hasWords(String typed) {
        return !wordsOf(typed).isEmpty();
    }

    /** How many words from here on make one name: the longest phrase of the synonyms or a city, otherwise 1 word. */
    private static int phraseLength(List<String> words, int from) {
        for (int length = Math.min(MAX_PHRASE_WORDS, words.size() - from); length > 1; length--) {
            String phrase = String.join(" ", words.subList(from, from + length));
            if (SearchSynonyms.isName(phrase) || CityNames.find(phrase).isPresent()) return length;
        }
        return 1;
    }

    /** One word or phrase with every name that finds it (see the class comment). */
    private static Term termFor(String phrase, boolean oneWord) {
        Optional<CityNames.City> city = CityNames.find(phrase);
        if (city.isPresent()) {
            return new Term(phrase, List.of(), List.of(), List.of(), withoutLongerNames(city.get().names()));
        }
        Set<String> names = new LinkedHashSet<>();
        names.add(phrase);
        if (oneWord) singularOf(phrase).ifPresent(names::add);
        for (String name : List.copyOf(names)) names.addAll(SearchSynonyms.namesFor(keyOf(name)));
        // A whole word no longer finds its plural inside a longer word ("intern" in "interns"): look for it too
        for (String name : List.copyOf(names)) {
            if (name.length() <= MEDIUM_WORD_LENGTH) pluralOf(name).ifPresent(names::add);
        }
        List<String> anywhere = new ArrayList<>();
        List<String> wholeWords = new ArrayList<>();
        List<String> descriptionWords = new ArrayList<>();
        for (String name : names) {
            if (name.length() > MEDIUM_WORD_LENGTH) {
                anywhere.add(name);
                continue;
            }
            wholeWords.add(name);
            if (name.length() > SHORT_WORD_LENGTH) descriptionWords.add(name);
        }
        // Only the names found inside other words may stand in for a longer one: "intern" as a whole word does not
        // find "internship", so internship keeps its own test
        return new Term(phrase, withoutLongerNames(anywhere), List.copyOf(wholeWords), List.copyOf(descriptionWords),
                List.of());
    }

    /**
     * The plural of a plain word of 4 to 6 letters that the whole-word test would otherwise miss: intern gives
     * interns, agency agencies, batch batches. Empty for shorter or longer names, names with signs or spaces, and
     * words that end in s already.
     */
    static Optional<String> pluralOf(String name) {
        if (name.length() <= SHORT_WORD_LENGTH || name.length() > MEDIUM_WORD_LENGTH) return Optional.empty();
        if (!name.chars().allMatch(c -> c >= 'a' && c <= 'z') || name.endsWith("s")) return Optional.empty();
        if (name.endsWith("y") && "aeiou".indexOf(name.charAt(name.length() - 2)) < 0) {
            return Optional.of(name.substring(0, name.length() - 1) + "ies");
        }
        if (name.endsWith("x") || name.endsWith("ch") || name.endsWith("sh")) return Optional.of(name + "es");
        return Optional.of(name + "s");
    }

    // ------------------------------------------------------------------ words

    /** The words of the text in lower case and in order, without signs around them, one-letter and filler words. */
    public static List<String> wordsOf(String typed) {
        List<String> words = new ArrayList<>();
        if (typed == null) return words;
        String text = typed.replaceAll(INVISIBLE, "").toLowerCase(Locale.ROOT);
        StringBuilder word = new StringBuilder();
        int at = 0;
        while (at < text.length()) {
            int character = text.codePointAt(at);
            if (isWordCharacter(character)) word.appendCodePoint(character);
            else addWord(words, word);
            at += Character.charCount(character);
        }
        addWord(words, word);
        return words;
    }

    /** A name as the synonyms and the search compare it: its words (wordsOf) with one space between them. */
    public static String keyOf(String name) {
        return String.join(" ", wordsOf(name));
    }

    /** A short name as the whole-word test compares it: the separating signs become spaces ("a.i" gives "a i"). */
    public static String wholeWordForm(String name) {
        StringBuilder form = new StringBuilder(name.length());
        for (char c : name.toCharArray()) form.append(SEPARATORS.indexOf(c) >= 0 ? ' ' : c);
        return form.toString();
    }

    private static boolean isWordCharacter(int character) {
        if (Character.isLetterOrDigit(character)) return true;
        int type = Character.getType(character);
        // the vowel signs of Hindi and other Indian scripts belong to their word
        if (type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK) return true;
        return WORD_SIGNS.indexOf(character) >= 0;
    }

    /** Adds the word read so far, without the signs around it, unless it is too short or a filler word. */
    private static void addWord(List<String> words, StringBuilder word) {
        String trimmed = withoutSignsAround(word.toString());
        word.setLength(0);
        if (trimmed.length() >= MIN_WORD_LENGTH && !FILLER_WORDS.contains(trimmed)) words.add(trimmed);
    }

    /** "'intern'" gives intern, "developer." developer; c++, c#, 50% and .net keep their signs. */
    static String withoutSignsAround(String word) {
        int start = 0;
        int end = word.length();
        while (end > start && NOT_LAST.indexOf(word.charAt(end - 1)) >= 0) end--;
        while (start < end && NOT_FIRST.indexOf(word.charAt(start)) >= 0) start++;
        boolean dotName = start == 1 && start < end && word.charAt(0) == '.' && Character.isLetter(word.charAt(start));
        return word.substring(dotName ? 0 : start, end);
    }

    /** The singular of a plural word: "developers" gives developer, "companies" company, "searches" search. */
    static Optional<String> singularOf(String word) {
        if (word.length() < MIN_PLURAL_LENGTH || word.contains(" ")) return Optional.empty();
        if (word.endsWith("ies")) return Optional.of(word.substring(0, word.length() - 3) + "y");
        if (word.endsWith("sses") || word.endsWith("shes") || word.endsWith("ches") || word.endsWith("xes")) {
            return Optional.of(word.substring(0, word.length() - 2));
        }
        boolean plainPlural = word.endsWith("s") && !word.endsWith("ss") && !word.endsWith("us") && !word.endsWith("is");
        return plainPlural ? Optional.of(word.substring(0, word.length() - 1)) : Optional.empty();
    }

    /**
     * The names without those that contain another one: a job text with "internship" also contains "intern", so
     * looking for intern alone finds the same jobs with one test less.
     */
    static List<String> withoutLongerNames(Collection<String> names) {
        List<String> kept = new ArrayList<>();
        for (String name : names) {
            boolean containsAnother = false;
            for (String other : names) {
                if (!other.equals(name) && name.contains(other)) {
                    containsAnother = true;
                    break;
                }
            }
            if (!containsAnother && !kept.contains(name)) kept.add(name);
        }
        return List.copyOf(kept);
    }
}
