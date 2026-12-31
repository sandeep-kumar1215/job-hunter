package com.jobhunter.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/** The admin's lists, one item per line: "Bengaluru = Bangalore, Bengalooru" (NameLines). */
class NameLinesTest {

    private static final NameLines.Rules CITIES = new NameLines.Rules("city", "cities", 3, 20, 2,
            Pattern.compile("[\\p{L} -]+"), "letters, spaces and -");

    @Test
    void aLineIsANameAndItsOtherNamesTidiedAndWithoutRepeats() {
        List<NameLines.Line> lines = NameLines.parse("  Bengaluru  =  Bangalore ,, bangalore, BENGALURU \r\n\n\tPune\t", CITIES);

        assertThat(lines).containsExactly(new NameLines.Line("Bengaluru", List.of("Bangalore")),
                new NameLines.Line("Pune", List.of()));
        assertThat(NameLines.textOf(lines)).isEqualTo("Bengaluru = Bangalore\nPune");
    }

    @Test
    void everyRuleNamesTheLine() {
        assertThatThrownBy(() -> NameLines.parse("Pune\n\nMysuru = A, B, C", CITIES))
                .hasMessage("Line 3: at most 2 other names for one city");
        assertThatThrownBy(() -> NameLines.parse("Pune\nPimpri Chinchwad Pune City", CITIES))
                .hasMessageStartingWith("Line 2: \"Pimpri Chinchwad Pun…\" is too long: at most 20 characters");
        assertThatThrownBy(() -> NameLines.parse("Pune 1", CITIES))
                .hasMessage("Line 1: \"Pune 1\" has a sign that is not allowed: use letters, spaces and -");
        assertThatThrownBy(() -> NameLines.parse("A\nB\nC\nD", CITIES)).hasMessage("At most 3 cities, one per line");
        assertThatThrownBy(() -> NameLines.parse(" \n ", CITIES)).hasMessage("Type at least one city, one per line");
        assertThatThrownBy(() -> NameLines.parse("x".repeat(NameLines.MAX_TEXT_LENGTH + 1), CITIES))
                .hasMessageStartingWith("The list is too long");
    }
}
