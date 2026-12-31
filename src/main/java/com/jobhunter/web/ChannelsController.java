package com.jobhunter.web;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.model.FeedSource;
import com.jobhunter.repo.FeedSourceRepository;
import com.jobhunter.source.RawJob;
import com.jobhunter.source.community.RssSource;
import com.jobhunter.source.community.TelegramBotSource;
import com.jobhunter.util.RefusalLog;
import com.jobhunter.util.SecretMask;
import com.jobhunter.util.Text;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Channels tab: RSS/Atom feeds and your Telegram bot inbox (posts you forward from Telegram channels or paste from
 * WhatsApp). Public Telegram channels are no longer read automatically, because Telegram's terms forbid it;
 * old channel rows stay in the database and are simply ignored.
 */
@RestController
@RequestMapping("/api/channels")
public class ChannelsController {

    public record FeedInput(String kind, String name, String url, Boolean enabled) {}

    public record Suggestion(String kind, String name, String url, String why) {}

    /** Ready-made feeds you can add with one click (all public, all free). */
    static final List<Suggestion> SUGGESTIONS = List.of(
            new Suggestion("RSS", "WeWorkRemotely – back-end", "https://weworkremotely.com/categories/remote-back-end-programming-jobs.rss",
                    "Remote back-end roles; many are open worldwide"),
            new Suggestion("RSS", "WeWorkRemotely – full-stack", "https://weworkremotely.com/categories/remote-full-stack-programming-jobs.rss",
                    "Remote full-stack roles"),
            new Suggestion("RSS", "WeWorkRemotely – all programming", "https://weworkremotely.com/categories/remote-programming-jobs.rss",
                    "Every remote programming role on WeWorkRemotely"),
            new Suggestion("RSS", "Hasjob – Indian tech jobs", "https://hasjob.co/feed", "HasGeek's Indian startup and tech job board"),
            new Suggestion("RSS", "Himalayas – latest remote jobs", "https://himalayas.app/jobs/rss", "Remote jobs with location limits shown"),
            new Suggestion("RSS", "WeWorkRemotely – every remote job", "https://weworkremotely.com/remote-jobs.rss",
                    "All categories (100 newest); the matcher keeps only your kind of role"),
            new Suggestion("RSS", "NoDesk – remote jobs", "https://nodesk.co/remote-jobs/index.xml", "Curated remote jobs, many open worldwide"),
            new Suggestion("RSS", "Jobspresso – remote jobs", "https://jobspresso.co/feed/job_feed/", "Hand-picked remote tech jobs"),
            new Suggestion("RSS", "Google Alerts (your own)", "",
                    "Create an alert at google.com/alerts (e.g. \"java developer\" hiring Bengaluru), choose Deliver to: RSS feed, paste its URL here"));

    static final String TELEGRAM_REFUSED = "Telegram channels cannot be read automatically: Telegram's terms forbid it. "
            + "Forward the posts you want to your Telegram bot instead (see the bot inbox on this tab).";
    /**
     * Telegram's web preview (t.me, telegram.me and its alias telegram.dog) and "Telegram channel to RSS" converters
     * (e.g. RSSHub's /telegram/channel/ route) read channels for you.
     */

    private final FeedSourceRepository feeds;
    private final TelegramBotSource bot;

    public ChannelsController(FeedSourceRepository feeds, TelegramBotSource bot) {
        this.feeds = feeds;
        this.bot = bot;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e, HttpServletRequest request) {
        String message = e.getMessage() == null ? "Invalid request" : e.getMessage();
        RefusalLog.write(request, HttpStatus.BAD_REQUEST, message);
        return ResponseEntity.badRequest().body(Map.of("error", message));
    }

    @GetMapping
    public Map<String, Object> list() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rss", feeds.findByKindOrderByNameAsc(FeedSource.RSS));
        out.put("bot", bot.status());
        out.put("suggestions", SUGGESTIONS);
        return out;
    }

    /** Adds an RSS / Atom feed after checking that it can be read. */
    @PostMapping
    public Map<String, Object> add(@RequestBody FeedInput in) {
        String kind = in.kind() == null ? FeedSource.RSS : in.kind().toUpperCase(Locale.ROOT);
        if (kind.equals(FeedSource.TELEGRAM)) throw new IllegalArgumentException(TELEGRAM_REFUSED);
        if (!kind.equals(FeedSource.RSS)) throw new IllegalArgumentException("Kind must be RSS");
        String url = in.url() == null ? "" : in.url().trim();
        if (!url.matches("(?i)https?://.+")) throw new IllegalArgumentException("Give the full feed address starting with https://");
        if (com.jobhunter.source.community.TelegramSource.isTelegramFeedUrl(url)) throw new IllegalArgumentException(TELEGRAM_REFUSED);
        int preview;
        try {
            List<RawJob> items = RssSource.read(url, in.name());
            preview = items.size();
        } catch (Exception e) {
            throw new IllegalArgumentException("Could not read that feed: " + Text.cut(SecretMask.mask(e.getMessage()), 160));
        }
        if (feeds.existsByKindAndUrlIgnoreCase(kind, url)) throw new IllegalArgumentException("Already added");
        FeedSource f = new FeedSource();
        f.setKind(kind);
        f.setUrl(Text.cut(url, 1000));
        f.setName(Text.cut(Text.blank(in.name()) ? url : in.name().trim(), 120));
        f.setCreatedAt(Instant.now());
        FeedSource saved = feeds.save(f);
        return Map.of("feed", saved, "itemsNow", preview);
    }

    @PatchMapping("/{id}")
    public ResponseEntity<FeedSource> update(@PathVariable Long id, @RequestBody FeedInput in) {
        Optional<FeedSource> o = feeds.findById(id);
        if (o.isEmpty()) return ResponseEntity.notFound().build();
        FeedSource f = o.get();
        if (in.enabled() != null) f.setEnabled(in.enabled());
        if (!Text.blank(in.name())) f.setName(Text.cut(in.name().trim(), 120));
        return ResponseEntity.ok(feeds.save(f));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Map<String, Object>> delete(@PathVariable Long id) {
        if (!feeds.existsById(id)) return ResponseEntity.notFound().build();
        feeds.deleteById(id);
        return ResponseEntity.ok(Map.of("deleted", id));
    }

    // ------------------------------------------------------------------ Telegram bot inbox

    @PostMapping("/bot")
    public Map<String, Object> connectBot(@RequestBody Map<String, String> body) throws Exception {
        String name = bot.connect(body.get("token"));
        return Map.of("connected", true, "botUsername", name,
                "next", "Open Telegram, search for @" + name + ", press Start. From then on, forward job posts to it.");
    }

    @DeleteMapping("/bot")
    public Map<String, Object> disconnectBot() {
        bot.disconnect();
        return Map.of("connected", false);
    }

    @PostMapping("/bot/poll")
    public Map<String, Object> pollBot() {
        bot.poll();
        return bot.status();
    }
}
