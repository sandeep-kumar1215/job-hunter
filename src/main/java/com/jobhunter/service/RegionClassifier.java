package com.jobhunter.service;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.jobhunter.service.Regions.Region;

/**
 * Which of the admin's regions a place is in: "Berlin, Germany" -> Europe, "Remote (US only)" -> USA,
 * "Dubai - United Arab Emirates" -> Middle East, "Toronto, Canada" -> none. A place name counts as whole words, so
 * "US" never fires inside "Austin"; accents do not matter ("Zürich" is "Zurich"). A place naming two regions
 * ("New York / London") is in the one it names first.
 * Built once per region list (Regions keeps the one in use): the place names go into a map, and a location's words,
 * and runs of up to longestPlace of them, are looked up there, as MatchService looks up Indian places.
 * It only reads places: whether a job is abroad at all (India, remote for anyone, unknown) MatchService decides first.
 */
public final class RegionClassifier {

    private final List<Region> regions;
    /** Every place name, as Regions.placeText writes it ("u s", "new york"), and its region. */
    private final Map<String, Region> regionOfPlace = new HashMap<>();
    /** The longest place name, in words ("united states of america" = 4). */
    private int longestPlace = 1;

    public RegionClassifier(List<Region> regions) {
        this.regions = List.copyOf(regions);
        for (Region region : this.regions) {
            for (String place : region.places()) {
                String text = Regions.placeText(place);
                if (text.isEmpty()) continue;
                regionOfPlace.putIfAbsent(text, region);
                longestPlace = Math.max(longestPlace, text.split(" ").length);
            }
        }
    }

    /** The regions, in the order of the Jobs page's switch. */
    public List<Region> regions() {
        return regions;
    }

    /** True when the words are one of the place names, e.g. "dubai" (MatchService: a city there is not Indian). */
    public boolean isPlace(String normText) {
        return regionOfPlace.containsKey(normText);
    }

    /** The key of the region the location names first, or null when it names none. */
    public String regionOf(String location) {
        String text = Regions.placeText(location);
        if (text.isEmpty()) return null;
        String[] words = text.split(" ");
        for (int start = 0; start < words.length; start++) {
            Region found = longestPlaceAt(words, start);
            if (found != null) return found.key();
        }
        return null;
    }

    /** The region of the longest place name that starts at this word ("new york" before "new"), or null. */
    private Region longestPlaceAt(String[] words, int start) {
        int most = Math.min(longestPlace, words.length - start);
        for (int length = most; length >= 1; length--) {
            String phrase = String.join(" ", Arrays.copyOfRange(words, start, start + length));
            Region region = regionOfPlace.get(phrase);
            if (region != null) return region;
        }
        return null;
    }
}
