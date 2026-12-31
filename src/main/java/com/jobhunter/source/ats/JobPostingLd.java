package com.jobhunter.source.ats;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.jsoup.nodes.Element;

import com.jobhunter.util.Json;

import tools.jackson.databind.JsonNode;

/**
 * The schema.org JobPosting that many careers pages embed for search engines (Phenom, Radancy, Freshteam job pages):
 * the most stable place to read a description, a posting date and the places from.
 */
final class JobPostingLd {

    record Posting(String title, String description, Instant posted, String location, boolean remote) {}

    private JobPostingLd() {}

    static Optional<Posting> read(String html) {
        for (Element s : FeedSupport.html(html, "").select("script[type=application/ld+json]")) {
            JsonNode root;
            try {
                root = Json.parse(s.data());
            } catch (RuntimeException e) {
                continue;   // one broken block (they are hand-made on some sites) must not hide the others
            }
            JsonNode posting = find(root, 0);
            if (posting != null) return Optional.of(toPosting(posting));
        }
        return Optional.empty();
    }

    /** The JobPosting object at the top, in an array or in an "@graph" list. */
    private static JsonNode find(JsonNode n, int depth) {
        if (n == null || depth > 3) return null;
        if (n.isArray()) {
            for (JsonNode e : Json.list(n)) {
                JsonNode f = find(e, depth + 1);
                if (f != null) return f;
            }
            return null;
        }
        if (!n.isObject()) return null;
        if (isJobPosting(n.path("@type"))) return n;
        return find(n.path("@graph"), depth + 1);
    }

    private static boolean isJobPosting(JsonNode type) {
        if (type.isArray()) return Json.list(type).stream().anyMatch(t -> "JobPosting".equalsIgnoreCase(t.asString("")));
        return "JobPosting".equalsIgnoreCase(Json.str(type));
    }

    private static Posting toPosting(JsonNode j) {
        List<String> places = new ArrayList<>();
        JsonNode loc = j.path("jobLocation");
        for (JsonNode place : loc.isArray() ? Json.list(loc) : List.of(loc)) {
            JsonNode a = place.path("address");
            String country = a.path("addressCountry").isObject() ? Json.str(a, "addressCountry", "name") : Json.str(a, "addressCountry");
            String one = FeedSupport.join(", ", Json.str(a, "addressLocality"), Json.str(a, "addressRegion"), country);
            if (one.isBlank()) one = Json.str(place, "name");
            if (!one.isBlank()) places.add(one);
        }
        boolean remote = Json.str(j, "jobLocationType").toUpperCase().contains("TELECOMMUTE");
        return new Posting(Json.str(j, "title"), Json.str(j, "description"), FeedSupport.date(Json.str(j, "datePosted")),
                FeedSupport.join(" / ", places), remote);
    }
}
