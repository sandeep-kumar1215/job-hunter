package com.jobhunter.search;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The search box's text as the search log keeps it, and as the jobs query's LIKE pattern needs it. */
class SearchTextTest {

    @Test
    void aSearchIsTrimmedLowerCasedAndSingleSpaced() {
        assertThat(SearchText.normalise("  Java   Developer ")).isEqualTo("java developer");
        assertThat(SearchText.normalise("React\tNative\r\nDev")).isEqualTo("react native dev");
        assertThat(SearchText.normalise("Sales\u00A0Force")).isEqualTo("sales force");     // a non-breaking space
    }

    @Test
    void controlCharactersNeverReachTheLog() {
        assertThat(SearchText.normalise("java\u0000\u0007dev\u001b[31m")).isEqualTo("java dev [31m");
        assertThat(SearchText.normalise("\u0085data\u009Fanalyst")).isEqualTo("data analyst");
    }

    @Test
    void invisibleCharactersNeverReachTheLog() {
        // A zero-width space, a right-to-left override, a byte-order mark: invisible, they would make two searches
        // that look the same into two backlog rows, or show the admin's table back to front
        assertThat(SearchText.normalise("java\u200Bdeveloper")).isEqualTo("javadeveloper");
        assertThat(SearchText.normalise("\u202Erepoleved avaj")).isEqualTo("repoleved avaj");
        assertThat(SearchText.normalise("\uFEFFJava")).isEqualTo("java");
    }

    @Test
    void contactDetailsAndLinksLookPersonal() {
        assertThat(SearchText.looksPersonal("asha.rao@gmail.com")).isTrue();
        assertThat(SearchText.looksPersonal("+91 98765 43210")).isTrue();
        assertThat(SearchText.looksPersonal("https://example.com/my-cv")).isTrue();
        assertThat(SearchText.looksPersonal("www.example.com")).isTrue();
        // job words with a few numbers are not
        assertThat(SearchText.looksPersonal("java developer 2025 2026 batch")).isFalse();
        assertThat(SearchText.looksPersonal("sap s/4hana 10 lpa")).isFalse();
    }

    @Test
    void controlCharactersAreTakenOutBeforeTheDatabaseSeesTheSearch() {
        // PostgreSQL refuses a NUL character in a query ("invalid byte sequence for encoding UTF8: 0x00")
        assertThat(SearchText.withoutControlCharacters("java\u0000developer")).isEqualTo("java developer");
        assertThat(SearchText.withoutControlCharacters("react\tnative")).isEqualTo("react native");
        assertThat(SearchText.withoutControlCharacters("50% off")).isEqualTo("50% off");
        assertThat(SearchText.withoutControlCharacters(null)).isNull();
    }

    @Test
    void nullAndBlankAreNoSearch() {
        assertThat(SearchText.normalise(null)).isEmpty();
        assertThat(SearchText.normalise("   \t\n ")).isEmpty();
        assertThat(SearchText.normalise("\u0000\u0001")).isEmpty();
    }

    @Test
    void aHugeSearchIsCutToOneHundredCharacters() {
        assertThat(SearchText.normalise("A".repeat(10_000))).isEqualTo("a".repeat(SearchText.MAX_QUERY_LENGTH));
        // cut between words: no space left at the end
        assertThat(SearchText.normalise("word ".repeat(40))).hasSizeLessThanOrEqualTo(100).doesNotEndWith(" ");
        // an emoji is two Java characters: it is never cut in half
        String cut = SearchText.normalise("a".repeat(99) + "\uD83D\uDE00");
        assertThat(cut).isEqualTo("a".repeat(99));
    }

    @Test
    void likeWildcardsAndTheEscapeCharacterAreMadeLiteral() {
        assertThat(SearchText.escapeLike("50%")).isEqualTo("50\\%");
        assertThat(SearchText.escapeLike("c_sharp")).isEqualTo("c\\_sharp");
        assertThat(SearchText.escapeLike("a\\b")).isEqualTo("a\\\\b");
        assertThat(SearchText.escapeLike("java developer")).isEqualTo("java developer");
        assertThat(SearchText.escapeLike(null)).isNull();
    }

    // ------------------------------------------------------------------ forBacklog: what the log and the backlog keep

    @Test
    void forBacklogLowerCasesCollapsesSpacesAndStripsPunctuationNoise() {
        assertThat(SearchText.forBacklog("  Python   Developer ")).isEqualTo("python developer");
        assertThat(SearchText.forBacklog("Java/Spring, Boot!")).isEqualTo("java spring boot");
        assertThat(SearchText.forBacklog("(react) & [angular]?")).isEqualTo("react angular");
        assertThat(SearchText.forBacklog("developer.")).isEqualTo("developer");
        assertThat(SearchText.forBacklog("#hiring #java -remote")).isEqualTo("hiring java remote");
        assertThat(SearchText.forBacklog("women's jobs")).isEqualTo("womens jobs");        // the apostrophe goes
    }

    @Test
    void forBacklogKeepsTheSymbolsOfTechnologyNames() {
        assertThat(SearchText.forBacklog("C++ Developer")).isEqualTo("c++ developer");
        assertThat(SearchText.forBacklog("C# .NET developer")).isEqualTo("c# .net developer");
        assertThat(SearchText.forBacklog("Node.js")).isEqualTo("node.js");
        assertThat(SearchText.forBacklog("front-end intern")).isEqualTo("front-end intern");
        assertThat(SearchText.forBacklog("sap s/4hana")).isEqualTo("sap s 4hana");
    }

    @Test
    void forBacklogLeavesOutAStrayLetterButKeepsCAndRAndDigits() {
        assertThat(SearchText.forBacklog("java i")).isEqualTo("java");
        assertThat(SearchText.forBacklog("blockchain e")).isEqualTo("blockchain");
        assertThat(SearchText.forBacklog("c developer")).isEqualTo("c developer");
        assertThat(SearchText.forBacklog("R programmer")).isEqualTo("r programmer");
        assertThat(SearchText.forBacklog("java 8")).isEqualTo("java 8");
        assertThat(SearchText.forBacklog("c++ developer")).isEqualTo("c++ developer");
        assertThat(SearchText.forBacklog("sap s/4hana")).isEqualTo("sap s 4hana");          // inside: kept
    }

    @Test
    void forBacklogRefusesScrapsOfTyping() {
        // the real backlog had a row for every keystroke: "b;", "b;o", "b;p" ...
        assertThat(SearchText.forBacklog("b;")).isEmpty();
        assertThat(SearchText.forBacklog("b;o")).isEmpty();
        assertThat(SearchText.forBacklog("b;p")).isEmpty();
        assertThat(SearchText.forBacklog("jo")).isEmpty();                        // fewer than 3 letters
        assertThat(SearchText.forBacklog("a b c")).isEmpty();                     // no word of 2 letters
        assertThat(SearchText.forBacklog("2025 2026")).isEmpty();                 // no letters at all
        assertThat(SearchText.forBacklog(";;; ---")).isEmpty();
        assertThat(SearchText.forBacklog(null)).isEmpty();
        assertThat(SearchText.forBacklog("   ")).isEmpty();
    }

    @Test
    void forBacklogRefusesOnlyStopWords() {
        assertThat(SearchText.forBacklog("jobs in")).isEmpty();
        assertThat(SearchText.forBacklog("the")).isEmpty();
        assertThat(SearchText.forBacklog("new jobs")).isEmpty();
        assertThat(SearchText.forBacklog("jobs 2025")).isEmpty();
        // one real word is enough
        assertThat(SearchText.forBacklog("jobs in pune")).isEqualTo("jobs in pune");
        assertThat(SearchText.forBacklog("ai ml")).isEqualTo("ai ml");
        assertThat(SearchText.forBacklog("sql")).isEqualTo("sql");
    }

    @Test
    void forBacklogRefusesContactDetailsBeforeThePunctuationIsGone() {
        // without the "@" the address would no longer look personal: it is checked first
        assertThat(SearchText.forBacklog("asha.rao@gmail.com")).isEmpty();
        assertThat(SearchText.forBacklog("+91 98765 43210")).isEmpty();
        assertThat(SearchText.forBacklog("https://example.com/my-cv")).isEmpty();
    }

    @Test
    void forBacklogKeepsLettersOfOtherScripts() {
        // a Hindi search keeps its vowel signs (they are marks, not letters): the words stay whole
        assertThat(SearchText.forBacklog("डेवलपर नौकरी")).isEqualTo("डेवलपर नौकरी");
        assertThat(SearchText.forBacklog("Développeur Java")).isEqualTo("développeur java");
    }
}
