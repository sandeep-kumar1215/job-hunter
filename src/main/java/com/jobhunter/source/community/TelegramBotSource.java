package com.jobhunter.source.community;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.jobhunter.service.IngestService;
import com.jobhunter.service.SettingsStore;
import com.jobhunter.service.SourceSwitches;
import com.jobhunter.source.JobSource;
import com.jobhunter.source.RawJob;
import com.jobhunter.util.Http;
import com.jobhunter.util.Json;
import com.jobhunter.util.SecretMask;
import com.jobhunter.util.Text;

import tools.jackson.databind.JsonNode;

/**
 * Your own Telegram bot as an inbox, through Telegram's official Bot API with your bot's token:
 * <ul>
 * <li>forward a post from any Telegram channel to the bot: it becomes a job, linked to the original post
 *     (https://t.me/channel/123) when the post has no link of its own;</li>
 * <li>or make the bot an administrator of your own channel and forward or post jobs there;</li>
 * <li>WhatsApp: copy a message and paste it into the bot chat.</li>
 * </ul>
 * Only you are listened to: the first private chat that writes to the bot after it is connected becomes its owner,
 * and channel posts count only from channels the owner made the bot an administrator of, or created. Everyone else
 * is ignored. The bot never reads channels by itself: Telegram's terms forbid that (see {@link TelegramSource}).
 */
@Component
public class TelegramBotSource implements JobSource {

    private static final Logger log = LoggerFactory.getLogger(TelegramBotSource.class);
    static final String TOKEN = "telegram.bot.token";
    static final String OWNER = "telegram.bot.owner";
    static final String OWNER_NAME = "telegram.bot.owner.name";
    static final String CHANNELS = "telegram.bot.channels";
    static final String OFFSET = "telegram.bot.offset";
    static final String BOT_NAME = "telegram.bot.username";
    /** Asked for on every poll, in case another program changed the bot's update types. */
    static final String ALLOWED_UPDATES = "[\"message\",\"channel_post\",\"my_chat_member\"]";
    static final String LINKED = "Linked to your Job Hunter. Forward job posts here from Telegram channels, or paste WhatsApp "
            + "messages: each post with a link or e-mail address is saved as a job in Job Hunter on your PC, nowhere else. "
            + "To stop, press Disconnect in Job Hunter's Channels tab.";
    static final String NO_LINK = "No link or e-mail address found in that post, so it was not saved.";
    static final String TOKEN_REFUSED = "Telegram did not accept this token. Copy it again from @BotFather (/mybots → your bot → API Token).";

    /** The few Bot API calls the inbox makes; tests use a fake, so no network is needed. */
    interface BotApi {
        /** Sends a short text to a chat; a failure is only logged. */
        void send(String chatId, String text);

        /** A user's status in a chat ("creator", "administrator", "member", "left", ...), or "" when unknown. */
        String memberStatus(String chatId, String userId);
    }

    /** What the inbox remembers between polls (kept in the settings table). */
    static final class State {
        /** Your private chat with the bot; its id is your Telegram user id. */
        String owner;
        String ownerName = "";
        /** Your own channels where the bot is an administrator. */
        final Set<String> channels = new LinkedHashSet<>();
        /** The next update_id to ask for. */
        long offset;
    }

    /** Where a post came from: the job's source detail, a link to the original channel post, its original time. */
    record Origin(String detail, String postLink, Long date) {}

    private final SettingsStore settings;
    private final IngestService ingest;
    /** The admin's On/Off switch of this source (Admin → Sources): switched off, the bot is not polled. */
    private final SourceSwitches switches;
    private volatile Instant lastPoll;
    private volatile String lastError;
    private volatile int lastAdded;

    public TelegramBotSource(SettingsStore settings, IngestService ingest, SourceSwitches switches) {
        this.settings = settings;
        this.ingest = ingest;
        this.switches = switches;
    }

    @Override public String name() { return "telegram-bot"; }
    @Override public String description() { return "Your Telegram bot inbox: job posts you forward to it from Telegram channels or paste from WhatsApp"; }
    @Override public boolean configured() { return settings.getSecret(TOKEN).isPresent(); }
    @Override public String setupHint() { return "Create a bot with @BotFather and paste its token in the Channels tab"; }

    public Map<String, Object> status() {
        return Map.of("configured", configured(),
                "botUsername", settings.get(BOT_NAME).orElse(""),
                "ownerLinked", settings.get(OWNER).isPresent(),
                "ownerName", settings.get(OWNER_NAME).orElse(""),
                "channels", split(settings.get(CHANNELS).orElse("")).size(),
                "lastPoll", lastPoll == null ? "" : lastPoll.toString(),
                "lastAdded", lastAdded,
                "lastError", lastError == null ? "" : lastError,
                "switchedOn", switches.isOn(name()));
    }

    /**
     * Checks the token with getMe, saves it (encrypted) and skips every message the bot got before now, so only a
     * chat that writes to the bot after you connect it can become its owner.
     */
    public synchronized String connect(String token) throws Exception {
        String t = token == null ? "" : token.trim();
        if (!t.matches("\\d{5,15}:[A-Za-z0-9_-]{30,60}")) throw new IllegalArgumentException("That does not look like a bot token (123456789:ABC...)");
        HttpBotApi api = new HttpBotApi(t);
        String username;
        long start;
        try {
            JsonNode me = api.me();
            if (!Json.bool(me, "ok")) throw new IllegalArgumentException(TOKEN_REFUSED);
            username = Json.str(me, "result", "username");
            // Telegram keeps unread messages for 24 hours: without this, a stranger's old message could claim the bot
            start = nextOffset(api.newest());
        } catch (Http.HttpStatusException e) {
            throw new IllegalArgumentException(e.status() == 401 || e.status() == 404 ? TOKEN_REFUSED : explain(e));
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException(explain(e));
        }
        settings.setSecret(TOKEN, t);
        settings.set(BOT_NAME, username);
        forget();
        if (start > 0) settings.set(OFFSET, String.valueOf(start));
        return username;
    }

    /** The offset just after every update in a getUpdates answer, or 0 when it has none. */
    static long nextOffset(JsonNode answer) {
        long next = 0;
        for (JsonNode u : Json.list(answer, "result")) {
            Long id = Json.num(u, "update_id");
            if (id != null) next = Math.max(next, id + 1);
        }
        return next;
    }

    public synchronized void disconnect() {
        settings.set(TOKEN, null);
        settings.set(BOT_NAME, null);
        forget();
    }

    private void forget() {
        settings.set(OWNER, null);
        settings.set(OWNER_NAME, null);
        settings.set(CHANNELS, null);
        settings.set(OFFSET, null);
    }

    /**
     * Light polling every 2 minutes (one small request) so shared posts show up quickly; also "Check now". Nothing
     * while the admin has switched this source off: Telegram keeps the posts sent meanwhile for 24 hours.
     */
    @Scheduled(fixedDelay = 120_000, initialDelay = 30_000)
    public void poll() {
        if (!configured() || !switches.isOn(name())) return;
        try {
            IngestService.Result r = ingest.ingest(fetch());
            lastAdded = r.added();
            lastError = null;
        } catch (Exception e) {
            lastError = explain(e);
            log.debug("Telegram bot poll failed: {}", SecretMask.mask(e));
        }
    }

    @Override
    public synchronized List<RawJob> fetch() throws Exception {
        String token = settings.getSecret(TOKEN).orElse(null);
        if (token == null) return List.of();
        HttpBotApi api = new HttpBotApi(token);
        State state = new State();
        state.owner = settings.get(OWNER).orElse(null);
        state.ownerName = settings.get(OWNER_NAME).orElse("");
        state.channels.addAll(split(settings.get(CHANNELS).orElse("")));
        state.offset = settings.get(OFFSET).map(Long::parseLong).orElse(0L);
        String owner0 = state.owner;
        String channels0 = String.join(",", state.channels);
        long offset0 = state.offset;

        JsonNode r = api.updates(state.offset);
        lastPoll = Instant.now();
        if (!Json.bool(r, "ok")) throw new IllegalStateException("Telegram: " + Json.str(r, "description"));
        List<RawJob> out = read(Json.list(r, "result"), state, api);

        if (!Objects.equals(owner0, state.owner)) {
            settings.set(OWNER, state.owner);
            settings.set(OWNER_NAME, Text.cut(state.ownerName, 120));
        }
        if (!channels0.equals(String.join(",", state.channels))) settings.set(CHANNELS, String.join(",", state.channels));
        if (offset0 != state.offset) settings.set(OFFSET, String.valueOf(state.offset));
        return out;
    }

    /**
     * Turns one getUpdates batch into jobs. Private messages go first, so pressing Start and adding the bot to your
     * channel in the same two minutes works in either order. Replies and look-ups go through {@code api}.
     */
    static List<RawJob> read(List<JsonNode> updates, State state, BotApi api) {
        List<RawJob> out = new ArrayList<>();
        for (JsonNode u : updates) {
            Long id = Json.num(u, "update_id");
            if (id != null) state.offset = Math.max(state.offset, id + 1);
            JsonNode msg = u.path("message");
            if (!msg.isMissingNode()) privateMessage(msg, state, api, out);
        }
        Map<String, Boolean> checked = new HashMap<>();
        for (JsonNode u : updates) {
            JsonNode change = u.path("my_chat_member");
            if (!change.isMissingNode()) membership(change, state);
            JsonNode post = u.path("channel_post");
            if (!post.isMissingNode() && ownChannel(post, state, api, checked)) {
                RawJob job = toJob(post, true);
                if (job != null) out.add(job);   // never answered: a reply would appear in your channel
            }
        }
        return out;
    }

    private static void privateMessage(JsonNode msg, State state, BotApi api, List<RawJob> out) {
        if (!"private".equals(Json.str(msg, "chat", "type"))) return;   // a group the bot was added to: not read
        String chat = Json.str(msg, "chat", "id");
        if (chat.isBlank()) return;
        boolean linking = state.owner == null;
        if (linking) {                      // the first person to write to the bot becomes its owner (you)
            state.owner = chat;
            state.ownerName = userLabel(msg.path("from"));
            api.send(chat, LINKED);
        }
        if (!state.owner.equals(chat)) return;   // anyone else: ignored, no reply
        String text = text(msg);
        if (text.isBlank() || text.startsWith("/start")) return;
        RawJob job = toJob(msg, false);
        if (job == null) {
            if (!linking) api.send(chat, NO_LINK);   // a "hi" that links the bot gets only the "Linked" note
            return;
        }
        out.add(job);
        api.send(chat, "Saved: " + Text.cut(job.title() + (job.sourceDetail().startsWith("@") ? " (" + job.sourceDetail() + ")" : ""), 160));
    }

    /** Remembers your own channels: the owner made the bot an administrator there, or removed it again. */
    private static void membership(JsonNode change, State state) {
        if (!"channel".equals(Json.str(change, "chat", "type"))) return;
        String channel = Json.str(change, "chat", "id");
        if ("administrator".equals(Json.str(change, "new_chat_member", "status"))) {
            if (state.owner != null && state.owner.equals(Json.str(change, "from", "id"))) state.channels.add(channel);
        } else {
            state.channels.remove(channel);   // the bot was removed or lost its admin rights
        }
    }

    /** True for posts in your own channel: one the owner made the bot an administrator of, or created. */
    private static boolean ownChannel(JsonNode post, State state, BotApi api, Map<String, Boolean> checked) {
        String channel = Json.str(post, "chat", "id");
        if (channel.isBlank() || state.owner == null) return false;
        if (state.channels.contains(channel)) return true;
        // e.g. the bot was made an administrator before you pressed Start: ask Telegram whether you created the channel
        boolean yours = checked.computeIfAbsent(channel, c -> "creator".equals(api.memberStatus(c, state.owner)));
        if (yours) state.channels.add(channel);
        return yours;
    }

    /** A job from a message or channel post, or null when it has no text or no link at all. */
    static RawJob toJob(JsonNode msg, boolean channelPost) {
        String text = text(msg);
        if (text.isBlank()) return null;
        Origin o = origin(msg, channelPost);
        List<String> links = new ArrayList<>();
        for (String[] field : new String[][] {{"entities", "text"}, {"caption_entities", "caption"}}) {
            String body = Json.str(msg, field[1]);
            for (JsonNode e : Json.list(msg, field[0])) {
                String link = Json.str(e, "url");          // "text_link" entities: a link hidden behind words
                if (link.isBlank() && "url".equals(Json.str(e, "type"))) link = linkText(body, Json.num(e, "offset"), Json.num(e, "length"));
                if (!link.isBlank()) links.add(link);
            }
        }
        for (JsonNode row : Json.list(msg, "reply_markup", "inline_keyboard")) {   // "Apply" buttons under the post
            for (JsonNode button : Json.list(row)) {
                String link = Json.str(button, "url");
                if (!link.isBlank()) links.add(link);
            }
        }
        PostParser.Post p = PostParser.parse(text);
        links.addAll(p.links());
        String url = TelegramSource.bestLink(links, o.postLink());
        if (url == null) return null;
        Long when = o.date() != null ? o.date() : Json.num(msg, "date");
        return RawJob.of("telegram-bot").detail(o.detail())
                .title(p.title().isBlank() ? "Shared job" : p.title())
                .company(p.company())
                .location(p.location())
                .url(url)
                .description(o.postLink() == null || o.postLink().equals(url) ? text : text + "\n\nPost: " + o.postLink())
                .posted(Text.epoch(when))
                .manual(true)
                .build();
    }

    /**
     * A link Telegram found in the text without https:// in front ("url" entity), e.g. www.acme.com or
     * acme.com/careers/1 in a pasted WhatsApp message. Bare words such as ASP.NET or ASP.NET/MVC are no links.
     */
    static String linkText(String body, Long offset, Long length) {
        if (offset == null || length == null || offset < 0 || length <= 0 || offset + length > body.length()) return "";
        String s = body.substring(offset.intValue(), (int) (offset + length)).trim();   // offsets count UTF-16 units, like Java
        if (s.matches("(?i)https?://\\S+")) return s;
        return s.matches("(?i:www\\.\\S+)|[^\\s/:@]+\\.[a-z]{2,}/\\S*") ? "https://" + s : "";
    }

    /** Reads message.forward_origin (Bot API 7.0+); a post that is not a forward is your own. */
    static Origin origin(JsonNode msg, boolean channelPost) {
        JsonNode o = msg.path("forward_origin");
        Long date = Json.num(o, "date");
        Origin forwarded = switch (Json.str(o, "type")) {
            case "channel" -> new Origin(chatLabel(o.path("chat"), "private channel"),
                    TelegramSource.postLink(Json.str(o, "chat", "username"), Json.str(o, "chat", "id"), Json.num(o, "message_id")), date);
            case "chat" -> new Origin(chatLabel(o.path("sender_chat"), "Telegram group"), null, date);
            case "user" -> new Origin(userLabel(o.path("sender_user")), null, date);
            case "hidden_user" -> new Origin(Text.firstNonBlank(Json.str(o, "sender_user_name"), "Telegram user"), null, date);
            default -> null;
        };
        if (forwarded != null) return forwarded;
        if (channelPost) {
            JsonNode chat = msg.path("chat");
            return new Origin(chatLabel(chat, "your channel"),
                    TelegramSource.postLink(Json.str(chat, "username"), Json.str(chat, "id"), Json.num(msg, "message_id")), null);
        }
        return new Origin("bot inbox", null, null);
    }

    /** "@username" for a public chat, else its title. */
    private static String chatLabel(JsonNode chat, String fallback) {
        String username = Json.str(chat, "username");
        return username.isBlank() ? Text.firstNonBlank(Json.str(chat, "title"), fallback) : "@" + username;
    }

    private static String userLabel(JsonNode user) {
        String username = Json.str(user, "username");
        if (!username.isBlank()) return "@" + username;
        return Text.firstNonBlank(Json.str(user, "first_name") + " " + Json.str(user, "last_name"), "Telegram user");
    }

    private static String text(JsonNode msg) {
        return Text.firstNonBlank(Json.str(msg, "text"), Json.str(msg, "caption"));
    }

    private static List<String> split(String csv) {
        return Arrays.stream(csv.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    /** Plain words for the errors you can fix yourself. */
    static String explain(Exception e) {
        if (e instanceof Http.HttpStatusException h && h.status() == 401) {
            return "Telegram no longer accepts this bot token (changed or revoked in @BotFather). Disconnect and connect the bot with its new token.";
        }
        if (e instanceof Http.HttpStatusException h && h.status() == 409) {
            return "Another program is reading this bot's messages (a webhook or a second copy of Job Hunter). Give Job Hunter a bot of its own.";
        }
        String m = e.getMessage();
        // e.g. java.net.ConnectException has no message: the failure must still show
        if (m == null || m.isBlank()) return "Could not reach Telegram (" + e.getClass().getSimpleName() + ")";
        return Text.cut(SecretMask.mask(m), 300);   // never show a bot token
    }

    /** The real Bot API over HTTPS. Not a record, so the token can never show up in a toString(). */
    private static final class HttpBotApi implements BotApi {
        private final String base;

        HttpBotApi(String token) {
            this.base = "https://api.telegram.org/bot" + token;
        }

        JsonNode updates(long offset) throws Exception {
            return Http.getJson(base + "/getUpdates?timeout=0&limit=50&offset=" + offset + "&allowed_updates=" + Http.enc(ALLOWED_UPDATES));
        }

        JsonNode me() throws Exception {
            return Http.getJson(base + "/getMe");
        }

        /** Only the newest waiting update; Telegram forgets all older ones (offset -1). */
        JsonNode newest() throws Exception {
            return Http.getJson(base + "/getUpdates?timeout=0&limit=1&offset=-1&allowed_updates=" + Http.enc(ALLOWED_UPDATES));
        }

        @Override
        public void send(String chatId, String text) {
            try {
                Http.postJson(base + "/sendMessage", "{\"chat_id\":" + Json.write(chatId) + ",\"text\":" + Json.write(text) + "}", null);
            } catch (Exception e) {
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                log.debug("Telegram reply failed: {}", SecretMask.mask(e));
            }
        }

        @Override
        public String memberStatus(String chatId, String userId) {
            try {
                return Json.str(Http.getJson(base + "/getChatMember?chat_id=" + Http.enc(chatId) + "&user_id=" + Http.enc(userId)), "result", "status");
            } catch (Exception e) {
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                log.debug("Telegram getChatMember failed: {}", SecretMask.mask(e));
                return "";
            }
        }
    }
}
