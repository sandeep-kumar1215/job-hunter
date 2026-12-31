package com.jobhunter.source.ats;

import java.util.ArrayList;
import java.util.List;

import com.jobhunter.source.RawJob;
import com.jobhunter.util.Http;
import com.jobhunter.util.Json;

import tools.jackson.databind.JsonNode;

/**
 * Pinpoint career sites ({company}.pinpointhq.com): the documented postings.json (developers.pinpointhq.com,
 * "jobs JSON endpoint"), every open posting in one answer. robots.txt only blocks /mydata, /admin and /companies.
 * Mostly UK employers; the feed has no posted date and no country.
 * <p>
 * Params: {@code host} ("acme.pinpointhq.com") or {@code token} ("acme").
 */
final class PinpointFeed {

    static final String SOURCE = "pinpoint";

    private PinpointFeed() {}

    static List<RawJob> parse(JsonNode r, String company) {
        List<RawJob> out = new ArrayList<>();
        for (JsonNode j : Json.list(r, "data")) {
            String url = Json.str(j, "url");
            String title = Json.str(j, "title");
            if (!url.startsWith("https://") || title.isBlank()) continue;
            // The location's "name" is the employer's label for it, often the country ("United States") or "Remote":
            // without it a foreign city could pass for an unknown place
            String location = FeedSupport.join(", ", Json.str(j, "location", "city"), Json.str(j, "location", "province"),
                    Json.str(j, "location", "name"));
            String desc = String.join(" ", Json.str(j, "description"), Json.str(j, "key_responsibilities"),
                    Json.str(j, "skills_knowledge_expertise"));
            out.add(FeedSupport.job(SOURCE, company)
                    .title(title)
                    .location(location)
                    .url(url)
                    .description(desc.trim())
                    .remote("remote".equalsIgnoreCase(Json.str(j, "workplace_type")))
                    .build());
        }
        return out;
    }

    static List<RawJob> read(FeedContext cx, JsonNode p) throws Exception {
        String raw = Json.firstStr(p, "host", "token");            // "acme" or "acme.pinpointhq.com"
        String host = FeedSupport.host(raw.contains(".") ? raw : raw + ".pinpointhq.com");
        FeedSupport.require(host);
        return parse(Http.getJson("https://" + host + "/postings.json"), cx.company());
    }
}
