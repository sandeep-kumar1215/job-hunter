package com.jobhunter.userdata;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

import com.jobhunter.search.SearchText;
import com.jobhunter.util.NameLines;

/**
 * The cities of the Jobs page's "Location" filter and the other names job posts use for them. A post says
 * "Bangalore" as often as "Bengaluru", "Gurgaon" as often as "Gurugram", so a search for one name alone would miss
 * half of a city's jobs. The filter finds a job whose place names the city by any of its names
 * (JobFilter.withLocation, repo.JobPageQueryImpl); a city that is not in the list is searched as it was typed.
 * The admin edits the list in Admin → Settings → Cities, one city per line: "Bengaluru = Bangalore, Bengalooru"
 * (admin/SiteSettingsService saves it and hands it over with use()); until he saves one, DEFAULT_LINES apply.
 * The list is kept in memory, so the filter never waits for the database.
 */
public final class CityNames {

    /**
     * A city as the filter offers it, and every name a job's place may use for it, in lower case: its own name
     * first, then the others. A job's place "contains" a name, so "navi mumbai" also finds "Navi Mumbai, Maharashtra".
     */
    public record City(String name, List<String> names) {}

    /** Longest city name taken from the address; the Jobs page's own boxes allow 60 characters. */
    public static final int MAX_TYPED_LENGTH = 60;

    /** The rules of the admin's box: up to 200 cities, each with up to 20 other names, of letters and a few signs. */
    public static final NameLines.Rules RULES = new NameLines.Rules("city", "cities", 200, MAX_TYPED_LENGTH, 20,
            Pattern.compile("[\\p{L}\\p{M}\\p{N} .'()&/-]+"), "letters, digits, spaces and . ' ( ) & / -");

    /**
     * The list as the admin's box shows it before he changes it, in the order of the Jobs page's Location list.
     * A name in two lines ("Gurgaon" in Gurugram and in Delhi NCR) belongs to the smaller city (find()).
     */
    public static final String DEFAULT_LINES = String.join("\n",
            "Bengaluru = Bangalore",
            "Hyderabad = Secunderabad",
            "Pune = Pimpri, Chinchwad",
            "Chennai = Madras",
            "Mumbai = Bombay, Navi Mumbai, Thane",
            "Delhi NCR = Delhi, New Delhi, Gurugram, Gurgaon, Noida, Greater Noida, Ghaziabad, Faridabad",
            "Kolkata = Calcutta",
            "Ahmedabad = Amdavad",
            "Kochi = Cochin, Ernakulam",
            "Thiruvananthapuram = Trivandrum",
            "Coimbatore",
            "Jaipur",
            "Chandigarh = Mohali, Panchkula",
            "Indore",
            "Bhubaneswar = Bhubaneshwar",
            "Noida = Greater Noida",
            "Gurugram = Gurgaon");

    private static final List<City> DEFAULT_CITIES = parse(DEFAULT_LINES);
    /** The list in use: the admin's (use()) or the default one. Replaced as a whole, never changed in place. */
    private static volatile List<City> current = DEFAULT_CITIES;

    private CityNames() {}

    // ------------------------------------------------------------------ the list

    /** The cities the filter offers, in the order of its list. */
    public static List<City> cities() {
        return current;
    }

    /** The names the Jobs page's Location list shows, in the order of the list. */
    public static List<String> cityNames() {
        List<String> names = new ArrayList<>();
        for (City c : current) names.add(c.name());
        return List.copyOf(names);
    }

    /** From now on the filter uses these cities (the admin's list); null or empty = the default list again. */
    public static void use(List<City> cities) {
        current = cities == null || cities.isEmpty() ? DEFAULT_CITIES : List.copyOf(cities);
    }

    /**
     * The cities of the admin's box, one per line: "Bengaluru = Bangalore, Bengalooru" (the city as the filter
     * shows it, then its other names). IllegalArgumentException, naming the line, when one breaks a rule.
     */
    public static List<City> parse(String lines) {
        List<City> cities = new ArrayList<>();
        for (NameLines.Line line : NameLines.parse(lines, RULES)) {
            List<String> names = new ArrayList<>();
            names.add(lowerCase(line.name()));
            for (String other : line.others()) names.add(lowerCase(other));
            cities.add(new City(line.name(), List.copyOf(names)));
        }
        return List.copyOf(cities);
    }

    // ------------------------------------------------------------------ the filter

    /**
     * Every name to look for in a job's place: all names of the city the text names ("Bangalore" gives bengaluru and
     * bangalore, "Delhi NCR" its towns), or else the text itself, tidied ("  Mysuru " gives mysuru).
     * Nothing for empty text.
     */
    public static List<String> namesFor(String typed) {
        String text = tidy(typed);
        if (text.isEmpty()) return List.of();
        return find(text).map(City::names).orElse(List.of(text));
    }

    /** What the filter shows for the text: the city's own name ("bangalore" gives Bengaluru), or the tidied text. */
    public static String label(String typed) {
        String text = tidy(typed);
        return find(text).map(City::name).orElse(text);
    }

    /**
     * The city the text names: by the filter's own name first ("delhi ncr", "gurugram"), then by another of its
     * names ("gurgaon", "bombay"). A name in two cities belongs to the one with fewer names, the more exact one:
     * "Gurgaon" is Gurugram, not all of Delhi NCR; with as many names, the first in the list wins.
     */
    public static Optional<City> find(String typed) {
        String text = tidy(typed);
        if (text.isEmpty()) return Optional.empty();
        List<City> cities = current;
        for (City c : cities) {
            if (c.name().equalsIgnoreCase(text)) return Optional.of(c);
        }
        City best = null;
        for (City c : cities) {
            if (c.names().contains(text) && (best == null || c.names().size() < best.names().size())) best = c;
        }
        return Optional.ofNullable(best);
    }

    private static String lowerCase(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    /**
     * Lower case, invisible and control characters out, runs of spaces as one (search.SearchText.normalise), cut to
     * MAX_TYPED_LENGTH. "" for null.
     */
    private static String tidy(String typed) {
        String text = SearchText.normalise(typed);
        if (text.length() <= MAX_TYPED_LENGTH) return text;
        int end = MAX_TYPED_LENGTH;
        if (Character.isHighSurrogate(text.charAt(end - 1))) end--;      // never cut an emoji (two chars) in half
        return text.substring(0, end).trim();
    }
}
