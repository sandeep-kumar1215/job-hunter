package com.jobhunter.util;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A list the admin types in a box of Admin → Settings, one item per line. A line is a name, and after "=" the other
 * names of the same thing, separated by commas: "Bengaluru = Bangalore, Bengalooru", or just "Coimbatore".
 * Used for the cities of the Jobs page (userdata.CityNames) and the skills and roles offered to job seekers
 * (admin.SiteSettingsService). Every refusal names the line and says what to change, e.g.
 * "Line 3: Pune is in the list twice".
 */
public final class NameLines {

    /** Longest box the admin may send: far more than the longest allowed list, so a mistake never costs much work. */
    public static final int MAX_TEXT_LENGTH = 50_000;
    private static final Pattern CONTROL_CHARACTERS = Pattern.compile("\\p{Cntrl}");
    private static final Pattern SPACES = Pattern.compile("\\s+");
    private static final Pattern LINE_BREAK = Pattern.compile("\\R");

    /** One line: the name as typed (with single spaces) and its other names as typed, empty ones left out. */
    public record Line(String name, List<String> others) {

        /** The line as it is saved and shown again: "Bengaluru = Bangalore, Bengalooru". */
        public String text() {
            return others.isEmpty() ? name : name + " = " + String.join(", ", others);
        }
    }

    /**
     * The rules of one list.
     * @param item           what one item is called in the messages: "city", "skill", "role"
     * @param items          the same for more than one: "cities"
     * @param maxLines       the most items
     * @param maxLength      the longest name (and other name)
     * @param maxOthers      the most other names after "=" (0: the list has no "=" at all)
     * @param allowed        the characters a name may use
     * @param allowedText    the same in words, for the message: "letters, digits, spaces and . ' ( ) & / -"
     */
    public record Rules(String item, String items, int maxLines, int maxLength, int maxOthers, Pattern allowed,
                        String allowedText) {}

    private NameLines() {}

    /** The lines of the box; IllegalArgumentException, naming the line, when one breaks a rule or the box is empty. */
    public static List<Line> parse(String text, Rules rules) {
        if (text != null && text.length() > MAX_TEXT_LENGTH) {
            throw new IllegalArgumentException("The list is too long: at most " + rules.maxLines() + " " + rules.items());
        }
        List<Line> lines = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        String[] rows = text == null ? new String[0] : LINE_BREAK.split(text, -1);
        for (int i = 0; i < rows.length; i++) {
            String row = tidy(rows[i]);
            if (row.isEmpty()) continue;
            Line line = lineOf(row, "Line " + (i + 1) + ": ", rules);
            if (!seen.add(line.name().toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("Line " + (i + 1) + ": " + line.name() + " is in the list twice");
            }
            lines.add(line);
            if (lines.size() > rules.maxLines()) {
                throw new IllegalArgumentException("At most " + rules.maxLines() + " " + rules.items() + ", one per line");
            }
        }
        if (lines.isEmpty()) throw new IllegalArgumentException("Type at least one " + rules.item() + ", one per line");
        return List.copyOf(lines);
    }

    /** The lines again as one text, as it is saved: one per line, single spaces, " = " and ", " between the names. */
    public static String textOf(List<Line> lines) {
        List<String> texts = new ArrayList<>();
        for (Line line : lines) texts.add(line.text());
        return String.join("\n", texts);
    }

    /** No control characters, single spaces, nothing around it. "" for null. */
    public static String tidy(String typed) {
        if (typed == null) return "";
        String noControls = CONTROL_CHARACTERS.matcher(typed).replaceAll(" ");
        return SPACES.matcher(noControls.trim()).replaceAll(" ");
    }

    private static Line lineOf(String row, String where, Rules rules) {
        int equals = row.indexOf('=');
        if (equals >= 0 && rules.maxOthers() == 0) {
            throw new IllegalArgumentException(where + "one " + rules.item() + " per line, without =");
        }
        if (equals != row.lastIndexOf('=')) {
            throw new IllegalArgumentException(where + "use one = only, between the " + rules.item() + " and its other names");
        }
        String name = tidy(equals < 0 ? row : row.substring(0, equals));
        if (name.isEmpty()) throw new IllegalArgumentException(where + "type the " + rules.item() + " before =");
        check(name, where, rules);
        List<String> others = new ArrayList<>();
        Set<String> seen = new HashSet<>(Set.of(name.toLowerCase(Locale.ROOT)));
        String rest = equals < 0 ? "" : row.substring(equals + 1);
        for (String part : rest.split(",")) {
            String other = tidy(part);
            if (other.isEmpty() || !seen.add(other.toLowerCase(Locale.ROOT))) continue;
            check(other, where, rules);
            others.add(other);
        }
        if (others.size() > rules.maxOthers()) {
            throw new IllegalArgumentException(where + "at most " + rules.maxOthers() + " other names for one " + rules.item());
        }
        return new Line(name, List.copyOf(others));
    }

    private static void check(String name, String where, Rules rules) {
        if (name.length() > rules.maxLength()) {
            throw new IllegalArgumentException(where + "\"" + name.substring(0, rules.maxLength()) + "…\" is too long: at most "
                    + rules.maxLength() + " characters");
        }
        if (!rules.allowed().matcher(name).matches()) {
            throw new IllegalArgumentException(where + "\"" + name + "\" has a sign that is not allowed: use "
                    + rules.allowedText());
        }
    }
}
