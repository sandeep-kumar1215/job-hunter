package com.jobhunter.util;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Text.plainLines: a pasted post keeps its lines; spaces and empty lines are tidied up. */
class PlainLinesTest {

    @Test
    void theLinesOfAPastedPostStayLines() {
        String pasted = "  Java Developer  \r\n\r\n\r\nLocation:   Pune\n\tApply: https://example.com/job ";

        assertThat(Text.plainLines(pasted)).isEqualTo("Java Developer\n\nLocation: Pune\nApply: https://example.com/job");
    }

    @Test
    void nothingStaysNothing() {
        assertThat(Text.plainLines(null)).isEmpty();
        assertThat(Text.plainLines(" \n \n")).isEmpty();
    }
}
