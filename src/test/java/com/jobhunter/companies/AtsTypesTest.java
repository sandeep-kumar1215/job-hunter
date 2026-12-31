package com.jobhunter.companies;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** What a stored job system type means, and its one spelling (AtsTypes). */
class AtsTypesTest {

    @Test
    void aGuessWithAQuestionMarkIsStoredAsUnknownAndKeepsTheNameItGuessed() {
        assertThat(AtsTypes.normalise("successfactors?")).isEqualTo(AtsTypes.UNKNOWN);
        assertThat(AtsTypes.normalise(" SuccessFactors ? ")).isEqualTo(AtsTypes.UNKNOWN);
        assertThat(AtsTypes.isGuess("successfactors?")).isTrue();
        assertThat(AtsTypes.guessedSystem("SuccessFactors??")).isEqualTo("successfactors");
        assertThat(AtsTypes.guessedSystem("?")).isNull();
        assertThat(AtsTypes.guessedSystem("successfactors")).isNull();
    }

    @Test
    void everyOtherTypeIsTrimmedAndInLowerCase() {
        assertThat(AtsTypes.normalise(" Greenhouse ")).isEqualTo("greenhouse");
        assertThat(AtsTypes.normalise("unknown")).isEqualTo("unknown");
        assertThat(AtsTypes.normalise("darwinbox")).isEqualTo("darwinbox");
        assertThat(AtsTypes.normalise("  ")).isNull();
        assertThat(AtsTypes.normalise(null)).isNull();
    }

    @Test
    void nothingUnknownNoneAndAGuessAreUndecidedARecognisedSystemIsNot() {
        assertThat(AtsTypes.isUndecided(null)).isTrue();
        assertThat(AtsTypes.isUndecided("unknown")).isTrue();
        assertThat(AtsTypes.isUndecided("None")).isTrue();
        assertThat(AtsTypes.isUndecided("successfactors?")).isTrue();
        assertThat(AtsTypes.isUndecided("darwinbox")).isFalse();
        assertThat(AtsTypes.isUndecided("greenhouse")).isFalse();
    }

    @Test
    void theFeedsFileNeverTakesAwayAReaderTheAppFoundButAVerifiedFeedWins() {
        assertThat(AtsTypes.keepsStoredReader("unknown", "greenhouse")).isTrue();
        assertThat(AtsTypes.keepsStoredReader("successfactors?", "lever")).isTrue();
        assertThat(AtsTypes.keepsStoredReader("custom", "smartrecruiters")).isTrue();
        assertThat(AtsTypes.keepsStoredReader("workday", "greenhouse")).as("a verified feed").isFalse();
        assertThat(AtsTypes.keepsStoredReader("unknown", "unknown")).isFalse();
        assertThat(AtsTypes.keepsStoredReader("unknown", null)).isFalse();
    }
}
