package com.jobhunter.service;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import com.jobhunter.util.NameLines;
import com.jobhunter.util.Text;

/**
 * The regions abroad that the Jobs page lists on their own (Europe, USA, Middle East, Japan, ...), each with the place
 * names job posts use for it. India is not one of them: it is everybody's main list, found by the India place words of
 * application.yml and the cities of the Location filter (MatchService). Remote is a list of its own too.
 * The admin edits the regions in Admin → Settings → Regions, one per line: "Japan = Tokyo, Osaka, Yokohama"
 * (admin/RegionSettingsService saves them and hands them over with use()); until he saves some, DEFAULT_LINES apply.
 * The list is kept in memory (like userdata.CityNames), so classifying a job never waits for the database.
 * A region's key is its name in lower case with dashes ("Middle East" -> "middle-east"): the Jobs page sends it
 * (?where=middle-east) and Job.region stores it. The order of the lines is the order of the Jobs page's switch.
 */
public final class Regions {

    /**
     * One region: its key, its name as the Jobs page shows it, and the place names that put a job in it, as the admin
     * typed them (the region's own name counts too: "Japan" for Japan).
     */
    public record Region(String key, String label, List<String> places) {}

    /** The key and name of India, the main list: the first choice of the switch and of "Where I want to work". */
    public static final String INDIA_KEY = "india";
    public static final String INDIA_LABEL = "India";
    /** Most regions: each is one more choice on the Jobs page. */
    public static final int MAX_REGIONS = 12;
    /** Longest region name or place name. */
    public static final int MAX_NAME_LENGTH = 40;
    /** Most place names of one region. */
    public static final int MAX_PLACES = 80;
    /** The rules of the admin's box (util/NameLines): letters and a few signs, like the Cities box. */
    public static final NameLines.Rules RULES = new NameLines.Rules("region", "regions", MAX_REGIONS, MAX_NAME_LENGTH,
            MAX_PLACES, Pattern.compile("[\\p{L}\\p{M}\\p{N} .'()&/-]+"), "letters, digits, spaces and . ' ( ) & / -");
    // Declared before the default list: the class reads it with them when it loads
    private static final Pattern NOT_A_KEY_CHARACTER = Pattern.compile("[^a-z0-9]+");
    private static final Pattern ACCENTS = Pattern.compile("\\p{M}+");
    /** The words the switch uses for its own lists: no region may take them as its key. */
    public static final Set<String> RESERVED_KEYS = Set.of(INDIA_KEY, "remote", "international", "all", "any", "region");

    /** The regions before the admin changes them, in the order of the Jobs page's switch (after India and Remote). */
    public static final String DEFAULT_LINES = String.join("\n",
            "Europe = United Kingdom, UK, England, Scotland, London, Manchester, Edinburgh, Germany, Berlin, Munich, "
                    + "Hamburg, Frankfurt, Netherlands, Amsterdam, Rotterdam, Ireland, Dublin, France, Paris, Spain, Madrid, "
                    + "Barcelona, Poland, Warsaw, Krakow, Sweden, Stockholm, Switzerland, Zurich, Geneva, Portugal, Lisbon, "
                    + "Italy, Milan, Belgium, Brussels, Austria, Vienna, Denmark, Copenhagen, Finland, Helsinki, Norway, Oslo, "
                    + "Czech, Czechia, Prague, Romania, Bucharest, Estonia, Tallinn, Luxembourg, Greece, Hungary, Budapest, EU",
            "USA = United States, United States of America, US, U.S., New York, NYC, San Francisco, Bay Area, "
                    + "Silicon Valley, Seattle, Austin, Boston, Chicago, Los Angeles, San Jose, Mountain View, Palo Alto, "
                    + "Sunnyvale, Redmond, Washington, Atlanta, Denver, Dallas, Houston, Miami, California, Texas, "
                    + "New Jersey, Massachusetts, Remote US",
            "Middle East = UAE, United Arab Emirates, Dubai, Abu Dhabi, Sharjah, Saudi Arabia, KSA, Riyadh, Jeddah, "
                    + "Dammam, Qatar, Doha, Bahrain, Manama, Kuwait, Oman, Muscat, GCC",
            "Japan = Tokyo, Osaka, Yokohama, Kyoto, Fukuoka, Nagoya, Sapporo, Kobe");

    private static final RegionClassifier DEFAULT_REGIONS = new RegionClassifier(parse(DEFAULT_LINES));
    /** The regions in use: the admin's (use()) or the default ones. Replaced as a whole, never changed in place. */
    private static volatile RegionClassifier current = DEFAULT_REGIONS;

    private Regions() {}

    // ------------------------------------------------------------------ the list in use

    /** The regions in use, in the order of the switch. */
    public static List<Region> list() {
        return current.regions();
    }

    /** The regions in use with their place names looked up fast (MatchService, the backfill). */
    public static RegionClassifier classifier() {
        return current;
    }

    /** From now on these regions apply (the admin's list); null or empty = the default list again. */
    /**
     * The regions whose every job is kept, whatever its title (Admin → Settings → Regions, "Keep every job in"):
     * few jobs there reach Job Hunter, so none is left out. In the other regions abroad only remote jobs, internships,
     * entry-level jobs and jobs named by the search words are kept (service.IngestService.worthStoring).
     */
    public static final Set<String> DEFAULT_KEEP_EVERY_JOB = Set.of("middle-east", "japan");
    private static volatile Set<String> keepEveryJob = DEFAULT_KEEP_EVERY_JOB;

    /** True when every job of this region (its key, "japan") is kept. */
    public static boolean keepsEveryJob(String key) {
        return key != null && keepEveryJob.contains(key);
    }

    /** The keys of the regions whose every job is kept. */
    public static Set<String> keepEveryJobKeys() {
        return keepEveryJob;
    }

    /** The admin's choice (keys of regions); null for the default (Middle East and Japan). */
    public static void useKeepEveryJob(Set<String> keys) {
        keepEveryJob = keys == null ? DEFAULT_KEEP_EVERY_JOB : Set.copyOf(keys);
    }

    public static void use(List<Region> regions) {
        current = regions == null || regions.isEmpty() ? DEFAULT_REGIONS : new RegionClassifier(regions);
    }

    /** The default regions, as the box shows them before the admin changes anything. */
    public static List<Region> defaults() {
        return DEFAULT_REGIONS.regions();
    }

    /** The region with this key ("europe"), in any case; empty for any other text. */
    public static Optional<Region> byKey(String key) {
        if (key == null) return Optional.empty();
        String wanted = key.trim().toLowerCase(Locale.ROOT);
        for (Region region : list()) {
            if (region.key().equals(wanted)) return Optional.of(region);
        }
        return Optional.empty();
    }

    /** The keys of the regions in use, in order: "europe, usa, middle-east, japan". */
    public static List<String> keys() {
        List<String> keys = new ArrayList<>();
        for (Region region : list()) keys.add(region.key());
        return keys;
    }

    /**
     * The key of the region a job abroad is in ("Berlin, Germany" -> "europe"), or null: for a job that is not abroad
     * (overseas false or unknown: India, remote for anyone, no place) and for a place in none of the regions.
     */
    public static String regionOf(String location, Boolean overseas) {
        if (!Boolean.TRUE.equals(overseas)) return null;
        return current.regionOf(location);
    }

    /** A short text that changes whenever the regions in use change (the backfill notes which list it used). */
    public static String fingerprint() {
        return Integer.toHexString(textOf(list()).hashCode());
    }

    // ------------------------------------------------------------------ the admin's box

    /**
     * The regions of the admin's box, one per line: "Japan = Tokyo, Osaka" (the region as the Jobs page shows it, then
     * its place names). IllegalArgumentException, naming the line, when one breaks a rule: NameLines' rules, a name
     * the switch uses itself ("India", "Remote", "All"), a name without a letter or digit for its key, or a place
     * that is in two regions (a job must belong to one).
     */
    public static List<Region> parse(String lines) {
        List<NameLines.Line> parsed = NameLines.parse(lines, RULES);
        List<Region> regions = new ArrayList<>();
        Map<String, String> regionOfPlace = new HashMap<>();
        for (int i = 0; i < parsed.size(); i++) {
            NameLines.Line line = parsed.get(i);
            String where = "Line " + (i + 1) + ": ";
            String key = keyOf(line.name());
            if (key.isEmpty()) {
                throw new IllegalArgumentException(where + "give \"" + line.name() + "\" a name with letters a-z or digits");
            }
            if (RESERVED_KEYS.contains(key)) {
                throw new IllegalArgumentException(where + "\"" + line.name() + "\" is a list of the Jobs page already "
                        + "(India, Remote, International, All): give the region another name");
            }
            for (Region before : regions) {
                if (before.key().equals(key)) {
                    throw new IllegalArgumentException(where + "\"" + line.name() + "\" and \"" + before.label()
                            + "\" are the same name for the Jobs page: give them different names");
                }
            }
            List<String> places = new ArrayList<>();
            places.add(line.name());
            places.addAll(line.others());
            for (String place : places) {
                String earlier = regionOfPlace.putIfAbsent(placeText(place), line.name());
                if (earlier != null && !earlier.equals(line.name())) {
                    throw new IllegalArgumentException(where + "\"" + place + "\" is in " + earlier + " already: a place "
                            + "belongs to one region");
                }
            }
            regions.add(new Region(key, line.name(), List.copyOf(places)));
        }
        return List.copyOf(regions);
    }

    /** The regions as the box shows them again: one per line, "Japan = Tokyo, Osaka". */
    public static String textOf(List<Region> regions) {
        List<NameLines.Line> lines = new ArrayList<>();
        for (Region region : regions) {
            lines.add(new NameLines.Line(region.label(), region.places().subList(1, region.places().size())));
        }
        return NameLines.textOf(lines);
    }

    /** "Middle East" -> "middle-east", "Zürich Area" -> "zurich-area": lower case, accents dropped, dashes between words. */
    public static String keyOf(String name) {
        String folded = withoutAccents(name == null ? "" : name).toLowerCase(Locale.ROOT);
        return NOT_A_KEY_CHARACTER.matcher(folded).replaceAll("-").replaceAll("^-+|-+$", "");
    }

    /** A place as the regions compare places: accents dropped, then Text.norm ("Zürich" -> "zurich", "U.S." -> "u s"). */
    static String placeText(String text) {
        return Text.norm(withoutAccents(text == null ? "" : text));
    }

    private static String withoutAccents(String text) {
        return ACCENTS.matcher(Normalizer.normalize(text, Normalizer.Form.NFD)).replaceAll("");
    }
}
