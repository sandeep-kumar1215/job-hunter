package com.jobhunter.util;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Text.htmlLines: a feed's HTML description keeps its paragraphs, list items and line breaks as lines. */
class HtmlLinesTest {

    @Test
    void paragraphsListItemsAndLineBreaksBecomeLines() {
        String html = "<h2>About the role</h2><p>We build   <b>payments</b>.<br>Join us!</p>"
                + "<ul><li>Java 17</li><li>Spring Boot</li></ul><div>Apply by Friday</div>";

        assertThat(Text.htmlLines(html)).isEqualTo(
                "About the role\n\nWe build payments.\nJoin us!\n\n• Java 17\n• Spring Boot\n\nApply by Friday");
    }

    @Test
    void htmlEscapedTwiceAsGreenhouseSendsItKeepsItsLinesToo() {
        String escaped = "&lt;p&gt;Java developer&lt;/p&gt;&lt;p&gt;Pune &amp;amp; Remote&lt;/p&gt;";

        assertThat(Text.htmlLines(escaped)).isEqualTo("Java developer\n\nPune & Remote");
    }

    @Test
    void manyEmptyLinesInARowBecomeOneAndPlainTextKeepsItsLines() {
        assertThat(Text.htmlLines("<p>One</p><p></p><p>&nbsp;</p><br><br><br><p>Two</p>")).isEqualTo("One\n\nTwo");
        assertThat(Text.htmlLines("Java Developer\n\n\n\nLocation:  Pune")).isEqualTo("Java Developer\n\nLocation: Pune");
        assertThat(Text.htmlLines(null)).isEmpty();
        assertThat(Text.htmlLines("  ")).isEmpty();
    }

    @Test
    void theWordsAreTheSameAsTheOneLineTextForSearchAndScoring() {
        String html = "<p>Java</p><ul><li>Spring Boot</li><li>SQL, REST</li></ul><table><tr><td>Pay</td><td>10 LPA</td></tr></table>";

        assertThat(Text.norm(Text.htmlLines(html))).isEqualTo(Text.norm(Text.strip(html)));
    }
}
