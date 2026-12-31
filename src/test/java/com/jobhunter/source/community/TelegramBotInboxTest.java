package com.jobhunter.source.community;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.jobhunter.source.JobSource;
import com.jobhunter.source.RawJob;
import com.jobhunter.util.Http;
import com.jobhunter.util.Json;
import com.jobhunter.web.ChannelsController;

import tools.jackson.databind.JsonNode;

/** The bot inbox on sample getUpdates answers: forwarded posts, your own channel, and strangers (no network). */
class TelegramBotInboxTest {

    static final String OWNER = "111";

    /** Records the bot's replies and answers getChatMember from a map ("chat/user" -> status). */
    static final class FakeApi implements TelegramBotSource.BotApi {
        final List<String> sent = new ArrayList<>();
        final Map<String, String> statuses = new HashMap<>();
        int lookups;

        @Override public void send(String chatId, String text) { sent.add(chatId + ": " + text); }

        @Override public String memberStatus(String chatId, String userId) {
            lookups++;
            return statuses.getOrDefault(chatId + "/" + userId, "");
        }
    }

    private static List<JsonNode> updates(String... items) {
        return Json.list(Json.parse("{\"ok\":true,\"result\":[" + String.join(",", items) + "]}"), "result");
    }

    /** A private-chat message from user {@code from} (its chat id is the user id). */
    private static String dm(long updateId, String from, String body) {
        return "{\"update_id\":" + updateId + ",\"message\":{\"message_id\":" + updateId + ",\"date\":1766390000,"
                + "\"from\":{\"id\":" + from + ",\"is_bot\":false,\"first_name\":\"Asha\",\"username\":\"asha_dev\"},"
                + "\"chat\":{\"id\":" + from + ",\"first_name\":\"Asha\",\"type\":\"private\"}," + body + "}}";
    }

    private static String channelPost(long updateId, String chatId, String username, long messageId, String body) {
        String chat = "{\"id\":" + chatId + ",\"title\":\"My job inbox\"," + (username == null ? "" : "\"username\":\"" + username + "\",")
                + "\"type\":\"channel\"}";
        return "{\"update_id\":" + updateId + ",\"channel_post\":{\"message_id\":" + messageId + ",\"date\":1766390500,"
                + "\"sender_chat\":" + chat + ",\"chat\":" + chat + "," + body + "}}";
    }

    /** The bot's status changed in a channel, done by user {@code by}. */
    private static String botStatus(long updateId, String chatId, String by, String status) {
        String bot = "{\"id\":42424242,\"is_bot\":true,\"first_name\":\"Job inbox\",\"username\":\"my_jobhunter_bot\"}";
        return "{\"update_id\":" + updateId + ",\"my_chat_member\":{\"chat\":{\"id\":" + chatId + ",\"title\":\"Some channel\",\"type\":\"channel\"},"
                + "\"from\":{\"id\":" + by + ",\"is_bot\":false,\"first_name\":\"Someone\"},\"date\":1766390400,"
                + "\"old_chat_member\":{\"user\":" + bot + ",\"status\":\"left\"},"
                + "\"new_chat_member\":{\"user\":" + bot + ",\"status\":\"" + status + "\"}}}";
    }

    private static String text(String s) {
        return "\"text\":" + Json.write(s);
    }

    private static final String FROM_JAVA_JOBS = "\"forward_origin\":{\"type\":\"channel\",\"date\":1766300000,\"message_id\":42,"
            + "\"chat\":{\"id\":-1001111111111,\"title\":\"Java Jobs India\",\"username\":\"java_jobs_india\",\"type\":\"channel\"}}";

    private static TelegramBotSource.State linked() {
        TelegramBotSource.State s = new TelegramBotSource.State();
        s.owner = OWNER;
        return s;
    }

    @Test
    void firstPrivateChatBecomesOwnerAndStrangersAreIgnored() {
        FakeApi api = new FakeApi();
        TelegramBotSource.State state = new TelegramBotSource.State();
        List<RawJob> jobs = TelegramBotSource.read(updates(
                dm(1000, OWNER, text("/start")),
                dm(1001, "999", FROM_JAVA_JOBS + "," + text("Spam Co is hiring\nRole: Java Developer\nhttps://spam.example.com/jobs/1")),
                dm(1002, "999", text("Role: Java Developer https://spam.example.com/jobs/2"))), state, api);

        assertThat(jobs).isEmpty();
        assertThat(state.owner).isEqualTo(OWNER);
        assertThat(state.ownerName).isEqualTo("@asha_dev");
        assertThat(state.offset).isEqualTo(1003);
        assertThat(api.sent).hasSize(1);                       // only the "Linked" note, and only to the owner
        assertThat(api.sent.get(0)).startsWith(OWNER + ": Linked to your Job Hunter");
    }

    @Test
    void groupMessagesNeverClaimTheBot() {
        TelegramBotSource.State state = new TelegramBotSource.State();
        String group = "{\"update_id\":5,\"message\":{\"message_id\":5,\"date\":1766390000,\"from\":{\"id\":999,\"is_bot\":false,\"first_name\":\"X\"},"
                + "\"chat\":{\"id\":-200,\"title\":\"Some group\",\"type\":\"group\"},\"text\":\"Java Developer https://a.example.com/jobs/1\"}}";
        assertThat(TelegramBotSource.read(updates(group), state, new FakeApi())).isEmpty();
        assertThat(state.owner).isNull();
    }

    @Test
    void forwardedChannelPostKeepsItsOwnLinkAndPointsAtThePost() {
        FakeApi api = new FakeApi();
        String body = FROM_JAVA_JOBS + "," + text("Acme is hiring\nRole: Java Developer\nLocation: Pune\nApply here")
                + ",\"entities\":[{\"offset\":50,\"length\":10,\"type\":\"text_link\",\"url\":\"https://acme.example.com/careers/123\"}]";
        List<RawJob> jobs = TelegramBotSource.read(updates(dm(7, OWNER, body)), linked(), api);

        assertThat(jobs).hasSize(1);
        RawJob j = jobs.get(0);
        assertThat(j.source()).isEqualTo("telegram-bot");
        assertThat(j.sourceDetail()).isEqualTo("@java_jobs_india");
        assertThat(j.url()).isEqualTo("https://acme.example.com/careers/123");
        assertThat(j.title()).isEqualTo("Java Developer");
        assertThat(j.company()).isEqualTo("Acme");
        assertThat(j.location()).isEqualTo("Pune");
        assertThat(j.description()).contains("Post: https://t.me/java_jobs_india/42");
        assertThat(j.postedAt().getEpochSecond()).isEqualTo(1766300000L);   // when the channel posted it, not when you forwarded it
        assertThat(j.manual()).isTrue();
        assertThat(api.sent).containsExactly(OWNER + ": Saved: Java Developer (@java_jobs_india)");
    }

    @Test
    void publicChannelPostWithoutLinkGetsThePostLink() {
        String body = FROM_JAVA_JOBS + "," + text("Salesforce Developer (2-4 yrs)\nWork from office, Hyderabad\nDM the admin to apply")
                + ",\"entities\":[{\"offset\":0,\"length\":5,\"type\":\"text_link\",\"url\":\"tg://resolve?domain=java_jobs_india\"}]";
        List<RawJob> jobs = TelegramBotSource.read(updates(dm(8, OWNER, body)), linked(), new FakeApi());

        assertThat(jobs).hasSize(1);
        assertThat(jobs.get(0).url()).isEqualTo("https://t.me/java_jobs_india/42");   // never the tg:// link
        assertThat(jobs.get(0).description()).doesNotContain("Post:");
    }

    @Test
    void privateChannelPostGetsAMembersOnlyLink() {
        String body = "\"forward_origin\":{\"type\":\"channel\",\"date\":1766300000,\"message_id\":5,"
                + "\"chat\":{\"id\":-1001234567890,\"title\":\"Referrals (private)\",\"type\":\"channel\"}}," + text("Backend Engineer, Java, 3+ years");
        List<RawJob> jobs = TelegramBotSource.read(updates(dm(9, OWNER, body)), linked(), new FakeApi());

        assertThat(jobs).hasSize(1);
        assertThat(jobs.get(0).url()).isEqualTo("https://t.me/c/1234567890/5");
        assertThat(jobs.get(0).sourceDetail()).isEqualTo("Referrals (private)");
    }

    @Test
    void forwardsFromPeopleAndHiddenUsers() {
        FakeApi api = new FakeApi();
        String fromUser = "\"forward_origin\":{\"type\":\"user\",\"date\":1766200000,"
                + "\"sender_user\":{\"id\":555,\"is_bot\":false,\"first_name\":\"Ravi\",\"username\":\"ravi_hr\"}},"
                + text("Role: SDE 2 (Java)\nhttps://globex.example.com/jobs/88");
        String fromUserNoUsername = "\"forward_origin\":{\"type\":\"user\",\"date\":1766200000,"
                + "\"sender_user\":{\"id\":556,\"is_bot\":false,\"first_name\":\"Ravi\",\"last_name\":\"Kumar\"}},"
                + text("Role: Spring Boot Developer\nhttps://initech.example.com/careers/9");
        String hidden = "\"forward_origin\":{\"type\":\"hidden_user\",\"date\":1766200000,\"sender_user_name\":\"Priya HR\"},"
                + text("Role: Apex Developer\nMail your CV to jobs@acme.example.com");
        String fromGroup = "\"forward_origin\":{\"type\":\"chat\",\"date\":1766200000,"
                + "\"sender_chat\":{\"id\":-1002222222222,\"title\":\"Pune Tech Jobs\",\"username\":\"pune_tech_jobs\",\"type\":\"supergroup\"}},"
                + text("Role: Java Developer\nhttps://umbrella.example.com/jobs/5");
        String noLink = "\"forward_origin\":{\"type\":\"user\",\"date\":1766200000,\"sender_user\":{\"id\":557,\"is_bot\":false,\"first_name\":\"Meena\"}},"
                + text("Anyone hiring Java developers in Pune?");

        List<RawJob> jobs = TelegramBotSource.read(updates(dm(10, OWNER, fromUser), dm(11, OWNER, fromUserNoUsername),
                dm(12, OWNER, hidden), dm(13, OWNER, fromGroup), dm(14, OWNER, noLink)), linked(), api);

        assertThat(jobs).extracting(RawJob::sourceDetail).containsExactly("@ravi_hr", "Ravi Kumar", "Priya HR", "@pune_tech_jobs");
        assertThat(jobs).extracting(RawJob::url).containsExactly("https://globex.example.com/jobs/88",
                "https://initech.example.com/careers/9", "mailto:jobs@acme.example.com", "https://umbrella.example.com/jobs/5");
        assertThat(jobs.get(2).title()).isEqualTo("Apex Developer");
        assertThat(api.sent).last().isEqualTo(OWNER + ": " + TelegramBotSource.NO_LINK);
    }

    @Test
    void postsCountOnlyFromChannelsYouMadeTheBotAdminOf() {
        FakeApi api = new FakeApi();
        TelegramBotSource.State state = linked();
        List<RawJob> jobs = TelegramBotSource.read(updates(
                botStatus(20, "-1005000000001", OWNER, "administrator"),            // you added the bot to your channel
                channelPost(21, "-1005000000001", "my_job_inbox", 3, text("Backend Engineer (Java) at Globex\nhttps://globex.example.com/jobs/77")),
                channelPost(22, "-1005000000001", "my_job_inbox", 4, FROM_JAVA_JOBS + "," + text("Role: Java Developer\nDM to apply")),
                botStatus(23, "-1006666666666", "999", "administrator"),              // a stranger added the bot to theirs
                channelPost(24, "-1006666666666", "spam_jobs", 9, text("Role: Java Developer\nhttps://spam.example.com/jobs/3"))), state, api);

        assertThat(jobs).hasSize(2);
        assertThat(jobs.get(0).sourceDetail()).isEqualTo("@my_job_inbox");
        assertThat(jobs.get(0).url()).isEqualTo("https://globex.example.com/jobs/77");
        assertThat(jobs.get(0).description()).contains("Post: https://t.me/my_job_inbox/3");
        assertThat(jobs.get(1).sourceDetail()).isEqualTo("@java_jobs_india");      // forwarded into your channel: the original channel counts
        assertThat(jobs.get(1).url()).isEqualTo("https://t.me/java_jobs_india/42");
        assertThat(state.channels).containsExactly("-1005000000001");
        assertThat(api.sent).isEmpty();                                            // nothing is ever posted into a channel
        assertThat(api.lookups).isEqualTo(1);                                      // the stranger's channel was checked once and refused
        assertThat(state.offset).isEqualTo(25);
    }

    @Test
    void yourChannelIsFoundWhenTheBotWasAddedBeforeYouPressedStart() {
        FakeApi api = new FakeApi();
        api.statuses.put("-1007000000007/" + OWNER, "creator");
        TelegramBotSource.State state = linked();
        List<RawJob> jobs = TelegramBotSource.read(updates(
                channelPost(30, "-1007000000007", null, 11, text("Role: Java Developer\nhttps://acme.example.com/jobs/1")),
                channelPost(31, "-1007000000007", null, 12, text("Role: SDE 1\nhttps://acme.example.com/jobs/2"))), state, api);

        assertThat(jobs).hasSize(2);
        assertThat(jobs.get(0).sourceDetail()).isEqualTo("My job inbox");          // a private channel: its title
        assertThat(jobs.get(0).description()).contains("Post: https://t.me/c/7000000007/11");
        assertThat(state.channels).containsExactly("-1007000000007");
        assertThat(api.lookups).isEqualTo(1);
    }

    @Test
    void startAndAddingTheBotToYourChannelInOnePollWorkInEitherOrder() {
        TelegramBotSource.State state = new TelegramBotSource.State();
        TelegramBotSource.read(updates(botStatus(40, "-1005000000001", OWNER, "administrator"), dm(41, OWNER, text("/start"))), state, new FakeApi());
        assertThat(state.owner).isEqualTo(OWNER);
        assertThat(state.channels).containsExactly("-1005000000001");
    }

    @Test
    void removingTheBotFromYourChannelStopsReadingIt() {
        FakeApi api = new FakeApi();
        TelegramBotSource.State state = linked();
        state.channels.add("-1005000000001");
        List<RawJob> jobs = TelegramBotSource.read(updates(botStatus(50, "-1005000000001", OWNER, "left"),
                channelPost(51, "-1005000000001", "my_job_inbox", 5, text("Role: Java Developer\nhttps://acme.example.com/jobs/3"))), state, api);
        assertThat(state.channels).isEmpty();
        assertThat(jobs).isEmpty();                                               // you did not create it (no "creator" status)
    }

    @Test
    void noChannelPostIsReadBeforeTheOwnerIsLinked() {
        FakeApi api = new FakeApi();
        api.statuses.put("-1005000000001/" + OWNER, "creator");
        TelegramBotSource.State state = new TelegramBotSource.State();
        assertThat(TelegramBotSource.read(updates(channelPost(60, "-1005000000001", "my_job_inbox", 1,
                text("Role: Java Developer\nhttps://acme.example.com/jobs/4"))), state, api)).isEmpty();
        assertThat(api.lookups).isZero();
    }

    @Test
    void bestLinkPrefersJobLinksThenWebThenMailThenThePost() {
        String post = "https://t.me/java_jobs_india/42";
        assertThat(TelegramSource.bestLink(List.of("https://t.me/java_jobs_india", "https://acme.example.com/about",
                "https://acme.example.com/careers/1"), post)).isEqualTo("https://acme.example.com/careers/1");
        assertThat(TelegramSource.bestLink(List.of("mailto:hr@acme.example.com", "https://acme.example.com/about"), post))
                .isEqualTo("https://acme.example.com/about");
        assertThat(TelegramSource.bestLink(List.of("https://t.me/java_jobs_india", "mailto:hr@acme.example.com"), post))
                .isEqualTo("mailto:hr@acme.example.com");
        assertThat(TelegramSource.bestLink(List.of("https://t.me/java_jobs_india", "tg://resolve?domain=x"), post)).isEqualTo(post);
        assertThat(TelegramSource.bestLink(List.of("https://t.me/java_jobs_india"), null)).isEqualTo("https://t.me/java_jobs_india");
        assertThat(TelegramSource.bestLink(List.of("javascript:alert(1)"), null)).isNull();
    }

    @Test
    void postLinks() {
        assertThat(TelegramSource.postLink("java_jobs_india", "-1001111111111", 42L)).isEqualTo("https://t.me/java_jobs_india/42");
        assertThat(TelegramSource.postLink("", "-1001234567890", 5L)).isEqualTo("https://t.me/c/1234567890/5");
        assertThat(TelegramSource.postLink("", "123456", 5L)).isNull();
        assertThat(TelegramSource.postLink("java_jobs_india", "-1001111111111", null)).isNull();
    }

    @Test
    void publicChannelsAreNeverReadAutomatically() {
        // Telegram's terms forbid reading channels by any means other than ordinary use: no job source may do it
        assertThat(JobSource.class.isAssignableFrom(TelegramSource.class)).isFalse();
    }

    // ------------------------------------------------------------------ review fixes

    @Test
    void theFallbackTrustsChannelsYouCreatedNotOnesYouOnlyHelpRun() {
        FakeApi api = new FakeApi();
        api.statuses.put("-1008000000008/" + OWNER, "administrator");      // you are an admin there, but it is not yours
        TelegramBotSource.State state = linked();
        List<RawJob> jobs = TelegramBotSource.read(updates(channelPost(70, "-1008000000008", "big_jobs_channel", 7,
                text("Role: Java Developer\nhttps://acme.example.com/jobs/8"))), state, api);

        assertThat(jobs).isEmpty();
        assertThat(state.channels).isEmpty();
        assertThat(api.sent).isEmpty();
        assertThat(api.lookups).isEqualTo(1);
    }

    @Test
    void onceLinkedStrangersGroupsAndOtherChannelsAddNothingAndGetNoReply() {
        FakeApi api = new FakeApi();
        TelegramBotSource.State state = linked();
        state.ownerName = "@asha_dev";
        String ownerInAGroup = "{\"update_id\":81,\"message\":{\"message_id\":81,\"date\":1766390000,"
                + "\"from\":{\"id\":" + OWNER + ",\"is_bot\":false,\"first_name\":\"Asha\"},"
                + "\"chat\":{\"id\":-1009000000009,\"title\":\"Job seekers\",\"type\":\"supergroup\"},"
                + "\"text\":\"Role: Java Developer https://acme.example.com/jobs/9\"}}";
        List<RawJob> jobs = TelegramBotSource.read(updates(
                dm(80, "999", text("/start")),                                     // a stranger tries to claim the bot
                ownerInAGroup,                                                     // even you, in a group: not read
                dm(82, "999", FROM_JAVA_JOBS + "," + text("Role: Java Developer\nhttps://spam.example.com/jobs/4")),
                botStatus(83, "-1006666666666", "999", "administrator"),
                channelPost(84, "-1006666666666", "spam_jobs", 2, text("Role: Java Developer\nhttps://spam.example.com/jobs/5"))), state, api);

        assertThat(jobs).isEmpty();
        assertThat(api.sent).isEmpty();
        assertThat(state.owner).isEqualTo(OWNER);
        assertThat(state.ownerName).isEqualTo("@asha_dev");
        assertThat(state.channels).isEmpty();
        assertThat(state.offset).isEqualTo(85);
    }

    @Test
    void anyMessageLinksTheBotWithOneReplyOnly() {
        // connect() skips what was sent before it, so a Start pressed earlier no longer counts: the hint says "or send
        // it any message", and that "hi" must not also get "no link found, not saved"
        FakeApi api = new FakeApi();
        TelegramBotSource.State state = new TelegramBotSource.State();
        assertThat(TelegramBotSource.read(updates(dm(1, OWNER, text("hi"))), state, api)).isEmpty();
        assertThat(state.owner).isEqualTo(OWNER);
        assertThat(api.sent).hasSize(1).allMatch(s -> s.startsWith(OWNER + ": Linked to your Job Hunter"));
        TelegramBotSource.read(updates(dm(2, OWNER, text("hello again"))), state, api);
        assertThat(api.sent).last().isEqualTo(OWNER + ": " + TelegramBotSource.NO_LINK);   // after linking: told as before
    }

    @Test
    void connectingStartsAfterEverythingSentToTheBotBeforeIt() {
        // connect() asks Telegram for the newest waiting update (offset -1) and starts after it, so a message a stranger
        // sent before you connected (Telegram keeps them 24 hours) can never make the stranger the owner
        assertThat(TelegramBotSource.nextOffset(Json.parse("{\"ok\":true,\"result\":[" + dm(500, "999", text("/start")) + "]}"))).isEqualTo(501);
        assertThat(TelegramBotSource.nextOffset(Json.parse("{\"ok\":true,\"result\":[]}"))).isZero();
        assertThat(TelegramBotSource.nextOffset(Json.parse(""))).isZero();
    }

    @Test
    void errorsAreExplainedNeverBlankAndNeverShowTheToken() {
        String token = "123456789:" + "AAH4cD3f" + "x".repeat(27);   // built here, so the source holds nothing that looks like a token
        String url = "https://api.telegram.org/bot" + token + "/getUpdates?offset=7";
        assertThat(TelegramBotSource.explain(new Http.HttpStatusException(401, url))).contains("no longer accepts").doesNotContain(token);
        assertThat(TelegramBotSource.explain(new Http.HttpStatusException(409, url))).contains("Another program").doesNotContain(token);
        assertThat(TelegramBotSource.explain(new Http.HttpStatusException(502, url))).contains("HTTP 502").doesNotContain("AAH4cD3f");
        assertThat(TelegramBotSource.explain(new java.io.IOException("failed: " + url))).doesNotContain("AAH4cD3f");
        assertThat(TelegramBotSource.explain(new java.net.ConnectException())).isEqualTo("Could not reach Telegram (ConnectException)");
    }

    @Test
    void linksWithoutHttpsAndApplyButtonsCount() {
        FakeApi api = new FakeApi();
        // a WhatsApp message pasted into the bot chat: Telegram itself marks www.… and site.com/… as links ("url" entities)
        String pasted = "🔥 Role: Java Developer\nSkills: ASP.NET, Spring\nApply: www.acme.example.com/careers/55";
        String body = text(pasted) + ",\"entities\":[" + urlEntity(pasted, "ASP.NET") + "," + urlEntity(pasted, "www.acme.example.com/careers/55") + "]";
        // a forwarded post whose only application link is a button under it
        String withButton = FROM_JAVA_JOBS + "," + text("Role: SDE 1 (Java)\nTap below to apply")
                + ",\"reply_markup\":{\"inline_keyboard\":[[{\"text\":\"Join us\",\"url\":\"https://t.me/java_jobs_india\"},"
                + "{\"text\":\"Apply now\",\"url\":\"https://globex.example.com/jobs/apply/31\"}]]}";
        List<RawJob> jobs = TelegramBotSource.read(updates(dm(90, OWNER, body), dm(91, OWNER, withButton)), linked(), api);

        assertThat(jobs).extracting(RawJob::url).containsExactly("https://www.acme.example.com/careers/55", "https://globex.example.com/jobs/apply/31");
        assertThat(api.sent).noneMatch(s -> s.endsWith(TelegramBotSource.NO_LINK));
        assertThat(TelegramBotSource.linkText("see ASP.NET/MVC", 4L, 11L)).isEmpty();            // a word, not a link
        assertThat(TelegramBotSource.linkText("bit.ly/3xYz", 0L, 11L)).isEqualTo("https://bit.ly/3xYz");
        assertThat(TelegramBotSource.linkText("x", 0L, 5L)).isEmpty();                          // offsets outside the text
        assertThat(TelegramSource.bestLink(List.of("https://telegram.dog/java_jobs_india", "https://acme.example.com/about"), null))
                .isEqualTo("https://acme.example.com/about");                                  // telegram.dog is Telegram too
    }

    @Test
    void aPostLinkSentByHandBecomesTheJobLink() {
        // a channel that blocks forwarding and copying: you send the post's link (Copy Link) with a few words
        FakeApi api = new FakeApi();
        List<RawJob> jobs = TelegramBotSource.read(updates(dm(95, OWNER, text("Java Developer at Acme https://t.me/java_jobs_india/77"))), linked(), api);
        assertThat(jobs).extracting(RawJob::url).containsExactly("https://t.me/java_jobs_india/77");
        assertThat(jobs.get(0).title()).isEqualTo("Java Developer at Acme");
        assertThat(api.sent).containsExactly(OWNER + ": Saved: Java Developer at Acme");
    }

    @Test
    void telegramChannelsCannotBeAddedAsFeeds() {
        ChannelsController c = new ChannelsController(null, null);     // refused before anything is read or saved
        for (String url : List.of("https://t.me/s/java_jobs_india", "https://telegram.me/java_jobs_india",
                "https://telegram.dog/s/java_jobs_india", "https://rsshub.app/telegram/channel/java_jobs_india")) {
            assertThatThrownBy(() -> c.add(new ChannelsController.FeedInput("RSS", null, url, null)))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Telegram's terms");
        }
        assertThatThrownBy(() -> c.add(new ChannelsController.FeedInput("TELEGRAM", null, "java_jobs_india", null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Telegram's terms");
    }

    private static String urlEntity(String text, String part) {
        // Telegram counts offsets in UTF-16 units, like Java's indexOf (the emoji counts as 2)
        return "{\"type\":\"url\",\"offset\":" + text.indexOf(part) + ",\"length\":" + part.length() + "}";
    }
}
