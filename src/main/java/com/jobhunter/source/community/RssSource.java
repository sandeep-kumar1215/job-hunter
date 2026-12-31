package com.jobhunter.source.community;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
import org.springframework.stereotype.Component;

import com.jobhunter.config.AppProperties;
import com.jobhunter.model.FeedSource;
import com.jobhunter.repo.FeedSourceRepository;
import com.jobhunter.source.JobSource;
import com.jobhunter.source.RawJob;
import com.jobhunter.util.Http;
import com.jobhunter.util.SecretMask;
import com.jobhunter.util.Text;

/** RSS / Atom feeds you add: job-board feeds, Google Alerts (RSS delivery), Reddit searches, ... */
@Component
public class RssSource implements JobSource {

    private static final Pattern GOOGLE_URL = Pattern.compile("[?&]url=([^&]+)");

    private final FeedSourceRepository feeds;
    private final AppProperties props;

    public RssSource(FeedSourceRepository feeds, AppProperties props) {
        this.feeds = feeds;
        this.props = props;
    }

    @Override public String name() { return "rss-feeds"; }
    @Override public String description() { return "RSS / Atom feeds you added (job boards, Google Alerts, Reddit searches)"; }
    @Override public boolean configured() { return !feeds.findByKindAndEnabledTrue(FeedSource.RSS).isEmpty(); }
    @Override public String setupHint() { return "Add a feed URL in the Channels tab"; }

    @Override
    public List<RawJob> fetch() {
        List<RawJob> out = new ArrayList<>();
        for (FeedSource f : feeds.findByKindAndEnabledTrue(FeedSource.RSS)) {
            // feeds saved by older versions that read a Telegram channel are skipped (Telegram's terms)
            if (TelegramSource.isTelegramFeedUrl(f.getUrl())) continue;
            try {
                List<RawJob> items = read(f.getUrl(), f.getName());
                out.addAll(items);
                f.setLastCount(items.size());
                f.setLastError(null);
            } catch (Exception e) {
                f.setLastError(Text.cut(SecretMask.mask(e.getClass().getSimpleName() + ": " + e.getMessage()), 500));
            }
            f.setLastFetched(Instant.now());
            feeds.save(f);
            Http.pause(props.getPoliteDelayMs());
        }
        return out;
    }

    /** Reads one feed (also used to test a feed before you save it). */
    public static List<RawJob> read(String url, String label) throws Exception {
        String xml = Http.get(url, java.util.Map.of("Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml;q=0.9, */*;q=0.5"));
        Document doc = Jsoup.parse(xml, url, Parser.xmlParser());
        String feedName = Text.firstNonBlank(label, text(doc.selectFirst("channel > title")), text(doc.selectFirst("feed > title")), url);
        List<RawJob> out = new ArrayList<>();
        for (Element item : doc.select("item")) {                       // RSS 2.0
            out.add(toJob(feedName, text(item.selectFirst("title")), text(item.selectFirst("link")),
                    Text.firstNonBlank(text(item.selectFirst("content|encoded")), text(item.selectFirst("description"))),
                    Text.firstNonBlank(text(item.selectFirst("pubDate")), text(item.selectFirst("dc|date")))));
        }
        for (Element entry : doc.select("entry")) {                     // Atom
            Element link = entry.selectFirst("link[rel=alternate]");
            if (link == null) link = entry.selectFirst("link");
            String href = link == null ? "" : Text.firstNonBlank(link.attr("href"), link.text());
            out.add(toJob(feedName, text(entry.selectFirst("title")), href,
                    Text.firstNonBlank(text(entry.selectFirst("content")), text(entry.selectFirst("summary"))),
                    Text.firstNonBlank(text(entry.selectFirst("published")), text(entry.selectFirst("updated")))));
        }
        return out.stream().filter(j -> j.url() != null && !j.url().isBlank() && !j.title().isBlank()).toList();
    }

    private static RawJob toJob(String feed, String rawTitle, String rawLink, String html, String date) {
        String title = Text.strip(rawTitle);
        String link = unwrap(rawLink == null ? "" : rawLink.trim());
        String body = Text.strip(html);
        PostParser.Post p = PostParser.parse(title + "\n" + body);
        String company = p.company();
        // "Company: Role" (WeWorkRemotely and others)
        int colon = title.indexOf(": ");
        if (company.isBlank() && colon > 0 && colon < 60) {
            company = title.substring(0, colon).trim();
            title = title.substring(colon + 2).trim();
        }
        return RawJob.of("rss").detail(Text.cut(feed, 200))
                .title(Text.cut(title, 300))
                .company(company)
                .location(p.location())
                .url(link)
                .description(body)
                .posted(Text.parseDate(date))
                .remote(body.toLowerCase().contains("remote") || title.toLowerCase().contains("remote"))
                .build();
    }

    /** Google Alerts links go through google.com/url?url=...; keep the real address. */
    static String unwrap(String link) {
        if (link.contains("google.com/url")) {
            Matcher m = GOOGLE_URL.matcher(link);
            if (m.find()) return URLDecoder.decode(m.group(1), StandardCharsets.UTF_8);
        }
        return link;
    }

    private static String text(Element e) {
        return e == null ? "" : e.text().trim();
    }
}
