package com.jobhunter.search;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * When a search is the one before it typed on, cut back or corrected (one log row, one backlog search), and when it
 * is a different search (two).
 */
class SearchRefinementTest {

    @Test
    void typingOnIsARefinementAtEveryStep() {
        // the real chain of one user, one keystroke at a time
        List<String> chain = List.of("java i", "java in", "java int", "java inter", "java interns", "java internsh",
                "java internship");
        for (int i = 1; i < chain.size(); i++) {
            assertThat(SearchRefinement.refines(chain.get(i - 1), chain.get(i))).as(chain.get(i)).isTrue();
        }
        assertThat(SearchRefinement.refines("python dev", "python developer")).isTrue();
        assertThat(SearchRefinement.refines("blo", "blockchain de")).isTrue();
    }

    @Test
    void cuttingBackIsARefinement() {
        assertThat(SearchRefinement.refines("python developer", "python dev")).isTrue();
        assertThat(SearchRefinement.refines("java internship", "java intern")).isTrue();
    }

    @Test
    void correctingATypoIsARefinement() {
        assertThat(SearchRefinement.refines("pyhton developer", "python developer")).isTrue();     // two letters swapped
        assertThat(SearchRefinement.refines("java devloper", "java developer")).isTrue();
        assertThat(SearchRefinement.refines("jva developer", "java developer")).isTrue();
        // a typo in the word still being typed: "develp" is the start of "developer" with one letter wrong
        assertThat(SearchRefinement.refines("blockchain develp", "blockchain developer")).isTrue();
        assertThat(SearchRefinement.refines("blockchain deve", "blockchain develp")).isTrue();
    }

    @Test
    void aTypoFixedAndTheSearchTypedOnIsOneRefinement() {
        assertThat(SearchRefinement.refines("kotlin multplatform", "kotlin multiplatform developer")).isTrue();
        assertThat(SearchRefinement.refines("kotlin multiplatform developer", "kotlin multplatform")).isTrue();
        assertThat(SearchRefinement.refines("pyhton", "python developer")).isTrue();
        assertThat(SearchRefinement.refines("blockchain develp", "blockchain developer remote")).isTrue();
        // a different word before the new ones stays a different search
        assertThat(SearchRefinement.refines("java", "jira developer")).isFalse();
        assertThat(SearchRefinement.refines("sql", "sap developer")).isFalse();
        assertThat(SearchRefinement.refines("kotlin android", "kotlin multiplatform developer")).isFalse();
    }

    @Test
    void differentSearchesAreNoRefinement() {
        assertThat(SearchRefinement.refines("java developer", "python developer")).isFalse();
        assertThat(SearchRefinement.refines("java developer", "javascript developer")).isFalse();
        assertThat(SearchRefinement.refines("java developer", "jira developer")).isFalse();    // short words: 1 typo only
        assertThat(SearchRefinement.refines("sql developer", "sap developer")).isFalse();
        assertThat(SearchRefinement.refines("ui designer", "ux designer")).isFalse();          // 2 letters: exact
        assertThat(SearchRefinement.refines("data analyst", "data scientist")).isFalse();
        assertThat(SearchRefinement.refines("java developer", "senior java developer")).isFalse();
        assertThat(SearchRefinement.refines("react developer", "react native")).isFalse();
    }

    @Test
    void theSameSearchIsARepeatNotARefinement() {
        assertThat(SearchRefinement.refines("java developer", "java developer")).isFalse();
        assertThat(SearchRefinement.refines(null, "java developer")).isFalse();
    }

    @Test
    void theEditDistanceCountsChangedAddedAndLeftOutLetters() {
        assertThat(SearchRefinement.editDistance("python", "python")).isZero();
        assertThat(SearchRefinement.editDistance("pyhton", "python")).isEqualTo(2);
        assertThat(SearchRefinement.editDistance("devloper", "developer")).isEqualTo(1);
        assertThat(SearchRefinement.editDistance("", "java")).isEqualTo(4);
        assertThat(SearchRefinement.editDistance("kitten", "sitting")).isEqualTo(3);
    }
}
