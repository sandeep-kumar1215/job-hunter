package com.jobhunter.source.ats;

import java.util.ArrayList;
import java.util.List;

import org.jsoup.nodes.Element;

import com.jobhunter.source.RawJob;
import com.jobhunter.util.Http;
import com.jobhunter.util.Json;

import tools.jackson.databind.JsonNode;

/**
 * Personio career sites ({company}.jobs.personio.de or .com): the documented XML feed /xml?language=en with every
 * open position in one answer (robots.txt: Allow /). Mostly European employers, so few India jobs.
 * <p>
 * Params: {@code host} ("acme.jobs.personio.de" or .com) or {@code token} ("acme", read as acme.jobs.personio.de).
 */
final class PersonioFeed {

    static final String SOURCE = "personio";

    private PersonioFeed() {}

    static List<RawJob> parse(String xml, String host, String company) {
        List<RawJob> out = new ArrayList<>();
        for (Element pos : FeedSupport.xml(xml).select("position")) {
            String id = FeedSupport.childText(pos, "id");
            String title = FeedSupport.childText(pos, "name");
            if (id.isBlank() || title.isBlank()) continue;
            List<String> offices = new ArrayList<>();
            offices.add(FeedSupport.childText(pos, "office"));
            Element more = FeedSupport.child(pos, "additionalOffices");
            if (more != null) for (Element o : more.children()) offices.add(FeedSupport.text(o));
            String location = FeedSupport.join(" / ", offices);
            String url = FeedSupport.childText(pos, "applyUrl");
            if (!url.startsWith("https://")) url = "https://" + host + "/job/" + id;
            out.add(FeedSupport.job(SOURCE, company)
                    .title(title)
                    .location(location)
                    .url(url)
                    .description(description(pos))
                    .posted(FeedSupport.date(FeedSupport.childText(pos, "createdAt")))
                    .remote(location.toLowerCase().contains("remote"))
                    .build());
        }
        return out;
    }

    /** The combined description, or the sections one by one; plus the experience band when the employer gives one. */
    private static String description(Element pos) {
        String d = FeedSupport.childText(pos, "jobDescriptionCombined");
        if (d.isBlank()) {
            StringBuilder b = new StringBuilder();
            Element sections = FeedSupport.child(pos, "jobDescriptions");
            if (sections != null) {
                for (Element s : sections.children()) {
                    b.append("<h3>").append(FeedSupport.childText(s, "name")).append("</h3>").append(FeedSupport.childText(s, "value"));
                }
            }
            d = b.toString();
        }
        String years = FeedSupport.childText(pos, "yearsOfExperience");
        return years.matches("\\d{1,2}(-\\d{1,2})?\\+?") ? d + " Experience: " + years + " years." : d;
    }

    static List<RawJob> read(FeedContext cx, JsonNode p) throws Exception {
        String raw = Json.firstStr(p, "host", "token");            // "personio" or "personio.jobs.personio.de"
        String host = FeedSupport.host(raw.contains(".") ? raw : raw + ".jobs.personio.de");
        FeedSupport.require(host);
        return parse(Http.get("https://" + host + "/xml?language=en", FeedSupport.ACCEPT_XML), host, cx.company());
    }
}
