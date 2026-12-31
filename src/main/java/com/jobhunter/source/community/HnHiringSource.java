package com.jobhunter.source.community;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

import com.jobhunter.source.JobSource;
import com.jobhunter.source.RawJob;
import com.jobhunter.util.Http;
import com.jobhunter.util.Json;
import com.jobhunter.util.Text;

import tools.jackson.databind.JsonNode;

/** The monthly Hacker News "Ask HN: Who is hiring?" thread, via the official HN Algolia API. */
@Component
public class HnHiringSource implements JobSource {

    @Override public String name() { return "hn-hiring"; }
    @Override public String description() { return "Hacker News monthly \"Who is hiring?\" thread (official API); India / remote posts"; }

    @Override
    public List<RawJob> fetch() throws Exception {
        JsonNode stories = Http.getJson("https://hn.algolia.com/api/v1/search_by_date?tags=story,author_whoishiring&hitsPerPage=10");
        String storyId = null;
        for (JsonNode h : Json.list(stories, "hits")) {
            if (Json.str(h, "title").toLowerCase().startsWith("ask hn: who is hiring")) {
                storyId = Json.str(h, "objectID");
                break;
            }
        }
        if (storyId == null) return List.of();
        JsonNode story = Http.getJson("https://hn.algolia.com/api/v1/items/" + Http.enc(storyId));
        List<RawJob> out = new ArrayList<>();
        for (JsonNode c : Json.list(story, "children")) {
            String html = Json.str(c, "text");
            if (html.isBlank()) continue;
            // Mark paragraph breaks before stripping HTML (stripping collapses newlines)
            String marked = Text.strip(html.replaceAll("(?i)<p>|<br\\s*/?>", " ¶PARA¶ "));
            String firstLine = marked.split("¶PARA¶")[0].trim();
            String text = marked.replace("¶PARA¶", "\n").replaceAll(" *\n *", "\n").trim();
            firstLine = Text.cut(firstLine, 240);
            // Posts follow "Company | Role | Location | Remote/Onsite | ..." by convention
            String[] parts = firstLine.split("\\s*\\|\\s*");
            String company = parts.length > 0 ? parts[0].trim() : "";
            String role = parts.length > 1 ? parts[1].trim() : firstLine;
            String where = parts.length > 2 ? String.join(" | ", java.util.Arrays.copyOfRange(parts, 2, parts.length)) : "";
            boolean remote = firstLine.toLowerCase().contains("remote");
            Long t = Json.num(c, "created_at_i");
            out.add(RawJob.of("hn-hiring").detail("Hacker News")
                    .title(role)
                    .company(Text.cut(company, 120))
                    .location(Text.cut(where, 200))
                    .url("https://news.ycombinator.com/item?id=" + Json.str(c, "id"))
                    .description(text)
                    .posted(Text.epoch(t))
                    .remote(remote)
                    .build());
        }
        return out;
    }
}
