package com.jobhunter.source.community;

import java.util.List;
import java.util.Optional;

/**
 * Telegram link helpers for the bot inbox ({@link TelegramBotSource}). Not a job source.
 * <p>
 * This class used to read public channels automatically through Telegram's web preview (t.me/s/channel).
 * That reader was removed on purpose: Telegram's Terms of Service for Content Licensing say "Access to
 * user-generated content for any purpose other than ordinary, legitimate, and intended use of the Telegram
 * platform as its user is prohibited", and its Bot Developer Terms (4.3 Data Scraping) list "scraping public
 * group or channel contents" among the always prohibited uses. Channel posts now reach the app only when you
 * forward them to your own bot.
 */
public final class TelegramSource {

    private TelegramSource() {}

    /** "@name", "t.me/name", "https://t.me/s/name", "telegram.me/name" -> "name" (or null if it is not a public username). */
    static String channelName(String raw) {
        if (raw == null) return null;
        String s = raw.trim().replaceFirst("(?i)^https?://", "").replaceFirst("(?i)^(www\\.)?(t|telegram)\\.me/", "")
                .replaceFirst("^s/", "").replaceFirst("^@", "");
        int cut = s.indexOf('/');
        if (cut >= 0) s = s.substring(0, cut);
        cut = s.indexOf('?');
        if (cut >= 0) s = s.substring(0, cut);
        return s.matches("[A-Za-z0-9_]{3,64}") ? s : null;
    }

    /**
     * Link that opens one channel post in Telegram: https://t.me/name/123 for a public channel, or
     * https://t.me/c/1234567890/123 for a private one (opens only for its members, such as you). Null when unknown.
     */
    static String postLink(String username, String chatId, Long messageId) {
        if (messageId == null || messageId <= 0) return null;
        String name = channelName(username);
        if (name != null) return "https://t.me/" + name + "/" + messageId;
        if (chatId != null && chatId.matches("-100\\d{5,}")) return "https://t.me/c/" + chatId.substring(4) + "/" + messageId;
        return null;
    }

    /**
     * The job's link among a post's links: an application / careers link, else any other web link, else an e-mail
     * address, else the post itself, else a Telegram link (usually the channel's own promo). Only http(s) and
     * mailto links count, so a "tg://" link is never chosen. Null when there is nothing at all.
     */
    static String bestLink(List<String> links, String postLink) {
        List<String> usable = links.stream().map(String::trim).filter(l -> l.matches("(?i)(https?://|mailto:)\\S+")).distinct().toList();
        List<String> web = usable.stream().filter(l -> !isMail(l) && !isTelegram(l)).toList();
        return web.stream().filter(TelegramSource::looksLikeJobLink).findFirst()
                .or(() -> web.stream().findFirst())
                .or(() -> usable.stream().filter(TelegramSource::isMail).findFirst())
                .or(() -> Optional.ofNullable(postLink))
                .or(() -> usable.stream().findFirst())
                .orElse(null);
    }

    private static boolean isMail(String url) {
        return url.regionMatches(true, 0, "mailto:", 0, 7);
    }

    /** t.me, telegram.me and telegram.dog (Telegram's own alias of t.me). */
    static boolean isTelegram(String url) {
        return url.matches("(?i)https?://(www\\.)?((t|telegram)\\.me|telegram\\.dog)/.*");
    }

    /**
     * A feed address that reads a Telegram channel: t.me / telegram.me / telegram.dog pages or an RSSHub-style
     * converter path. Telegram's terms forbid reading channels automatically, so these are never added or read.
     */
    public static boolean isTelegramFeedUrl(String url) {
        return url != null && url.matches("(?i)https?://([^/]+\\.)?((t|telegram)\\.me|telegram\\.dog)(/.*)?|.*/telegram/channel/.*");
    }

    static boolean looksLikeJobLink(String url) {
        return url.matches("(?i).*(career|jobs?[/.?=-]|apply|lever\\.co|greenhouse|myworkdayjobs|ashbyhq|smartrecruiters|"
                + "workable|recruitee|naukri|linkedin\\.com/jobs|forms\\.gle|docs\\.google\\.com/forms|keka\\.com|darwinbox|"
                + "zohorecruit|successfactors|icims|taleo|freshteam).*");
    }
}
