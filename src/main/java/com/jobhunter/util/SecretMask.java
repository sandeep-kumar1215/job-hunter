package com.jobhunter.util;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The one place that hides secrets in text that is logged, saved as an error or shown in the browser: Telegram bot
 * tokens (https://api.telegram.org/bot&lt;token&gt;/... becomes bot***), the key in Jooble's address, a user name and
 * password inside an address, and the values of query parameters such as key, token, password or code. Everything
 * else stays readable, so a message still says what went wrong.
 */
public final class SecretMask {

    /** What a hidden value is replaced with. */
    public static final String HIDDEN = "***";

    /** Query parameters whose value is a key, token or password (compared without case). */
    static final Set<String> SECRET_PARAMETERS = Set.of("key", "app_key", "api_key", "apikey", "token", "secret",
            "password", "code", "client_secret", "access_token", "refresh_token", "id_token");

    /** A bot token in a Bot API address: /bot123456789:AAH.../getMe. */
    private static final Pattern BOT_TOKEN_IN_ADDRESS = Pattern.compile("(/bot)\\d{5,15}:[A-Za-z0-9_-]+");
    /** A bot token anywhere else in the text: digits, a colon, 30 or more letters, digits, - or _. */
    private static final Pattern BOT_TOKEN = Pattern.compile("\\b\\d{5,15}:[A-Za-z0-9_-]{30,}");
    /** Jooble puts the API key into the path: https://jooble.org/api/&lt;key&gt;. */
    private static final Pattern JOOBLE_KEY = Pattern.compile("(?i)(jooble\\.org/api/)[^/?#\\s\"'<>]+");
    /** https://name:password@host/ */
    private static final Pattern USER_AND_PASSWORD = Pattern.compile("(?i)\\b([a-z][a-z0-9+.-]*://)[^/\\s:@\"'<>]+:[^/\\s@\"'<>]+@");
    /** One name=value part of a query or #fragment: after ?, &amp;, ; or # up to the next &amp;, #, space or quote. */
    private static final Pattern PARAMETER = Pattern.compile("([?&;#])([A-Za-z0-9_.\\-\\[\\]]+)=([^&#\\s\"'<>]*)");

    private SecretMask() {}

    /** The text with every secret replaced by ***; null stays null. */
    public static String mask(String text) {
        if (text == null || text.isEmpty()) return text;
        String s = BOT_TOKEN_IN_ADDRESS.matcher(text).replaceAll("$1" + HIDDEN);
        s = BOT_TOKEN.matcher(s).replaceAll(HIDDEN);
        s = JOOBLE_KEY.matcher(s).replaceAll("$1" + HIDDEN);
        s = USER_AND_PASSWORD.matcher(s).replaceAll("$1" + HIDDEN + "@");
        return maskParameters(s);
    }

    /** An exception for a log line or an error text: its class and message, secrets hidden. */
    public static String mask(Throwable e) {
        return e == null ? null : mask(e.toString());
    }

    private static String maskParameters(String s) {
        Matcher m = PARAMETER.matcher(s);
        StringBuilder out = new StringBuilder(s.length());
        while (m.find()) {
            String name = m.group(2);
            boolean secret = SECRET_PARAMETERS.contains(name.toLowerCase(Locale.ROOT)) && !m.group(3).isEmpty();
            String replacement = secret ? m.group(1) + name + "=" + HIDDEN : m.group();
            m.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(out);
        return out.toString();
    }
}
