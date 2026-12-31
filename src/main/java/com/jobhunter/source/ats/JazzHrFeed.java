package com.jobhunter.source.ats;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jsoup.nodes.Element;

import com.jobhunter.source.RawJob;
import com.jobhunter.util.Http;
import com.jobhunter.util.Json;

import tools.jackson.databind.JsonNode;

/**
 * JazzHR boards ({company}.applytojob.com): the export feed app.jazz.co/feeds/export/jobs/{company}, every open job
 * in one XML answer (robots.txt only blocks /cb). A closed board answers 410. Mostly US employers.
 * <p>
 * Params: {@code token} (the board name in {token}.applytojob.com; "slug" is read as a fallback).
 */
final class JazzHrFeed {

    static final String SOURCE = "jazzhr";

    /** JazzHR job ids begin with the time the job was created: job_20260610010253_FRP513KWRQN4LUEQ. */
    private static final Pattern CREATED = Pattern.compile("^job_(\\d{14})_");
    private static final DateTimeFormatter ID_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private JazzHrFeed() {}

    static List<RawJob> parse(String xml, String company) {
        List<RawJob> out = new ArrayList<>();
        for (Element job : FeedSupport.xml(xml).select("job")) {
            String title = FeedSupport.childText(job, "title");
            String url = FeedSupport.childText(job, "url");
            String status = FeedSupport.childText(job, "status");
            if (title.isBlank() || !url.startsWith("https://") || (!status.isBlank() && !status.equalsIgnoreCase("open"))) continue;
            String location = FeedSupport.join(", ", FeedSupport.childText(job, "city"), FeedSupport.childText(job, "state"),
                    FeedSupport.childText(job, "country"));
            String exp = FeedSupport.childText(job, "experience");
            out.add(FeedSupport.job(SOURCE, company)
                    .title(title)
                    .location(location)
                    .url(url)
                    .description(FeedSupport.childText(job, "description") + (exp.isBlank() ? "" : " Experience: " + exp + "."))
                    .posted(createdAt(FeedSupport.childText(job, "id")))
                    .remote((location + " " + title).toLowerCase().contains("remote"))
                    .build());
        }
        return out;
    }

    /** The feed has no posted date; the id's creation time is the closest thing (UTC is assumed). */
    static Instant createdAt(String id) {
        Matcher m = CREATED.matcher(id == null ? "" : id);
        if (!m.find()) return null;
        try {
            return LocalDateTime.parse(m.group(1), ID_TIME).toInstant(ZoneOffset.UTC);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    static List<RawJob> read(FeedContext cx, JsonNode p) throws Exception {
        String slug = FeedSupport.token(Json.firstStr(p, "token", "slug"));
        FeedSupport.require(slug);
        return parse(Http.get("https://app.jazz.co/feeds/export/jobs/" + slug, FeedSupport.ACCEPT_XML), cx.company());
    }
}
