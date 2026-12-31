package com.jobhunter.source.community;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class PostParserTest {

    @Test
    void recruiterLabelsAreRead() {
        PostParser.Post p = PostParser.parse("Greetings from ABC Technologies!\nJob Profile: Java Developer\nLocation: Pune\n"
                + "Company: ABC Technologies\nApply: https://abc.example.com/jobs/123");
        assertThat(p.title()).isEqualTo("Java Developer");
        assertThat(p.company()).isEqualTo("ABC Technologies");
        assertThat(p.location()).isEqualTo("Pune");
        assertThat(p.links()).contains("https://abc.example.com/jobs/123");
    }

    @Test
    void greetingsAreNotTitlesAndBannersAreNotCompanies() {
        PostParser.Post p = PostParser.parse("Dear Candidates,\nWe are hiring\nSalesforce Developer (2-4 yrs)\nhttps://x.example.com/apply");
        assertThat(p.title()).startsWith("Salesforce Developer");
        assertThat(p.company()).isNotEqualTo("We are");
    }

    @Test
    void onePostWithBlankLinesStaysOnePost() {
        String paste = "ABC Technologies is hiring\n\nRole: Java Developer\nExperience: 2-4 years\n\nApply here: https://abc.example.com/jobs/1";
        List<String> parts = PostParser.splitMessages(paste);
        assertThat(parts).hasSize(1);
        assertThat(PostParser.parse(parts.get(0)).title()).isEqualTo("Java Developer");
    }

    @Test
    void whatsappTimestampsSplitMessages() {
        String paste = "[21/12/26, 10:15 am] Jobs: Java Developer https://a.example.com/1\n"
                + "[21/12/26, 11:02 am] Jobs: SDE 2 at Acme https://b.example.com/2";
        assertThat(PostParser.splitMessages(paste)).hasSize(2);
    }

    @Test
    void telegramChannelNamesInAnyForm() {
        assertThat(TelegramSource.channelName("@java_jobs_india")).isEqualTo("java_jobs_india");
        assertThat(TelegramSource.channelName("https://t.me/s/java_jobs_india")).isEqualTo("java_jobs_india");
        assertThat(TelegramSource.channelName("telegram.me/java_jobs_india?x=1")).isEqualTo("java_jobs_india");
        assertThat(TelegramSource.channelName("not a channel!")).isNull();
    }
}
