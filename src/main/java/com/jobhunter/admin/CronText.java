package com.jobhunter.admin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Says a refresh schedule in plain English for the admin's Settings page. A Spring cron has six fields:
 * second, minute, hour, day of the month, month, day of the week (examples in describe below).
 * Only the usual shapes are put into words; anything else is "a custom schedule" (the page lists its next runs too).
 */
public final class CronText {

    static final String CUSTOM = "a custom schedule (see the next runs)";
    static final String OFF = "off: no scheduled refresh";

    /** Spring's shortcuts and what they mean. */
    private static final Map<String, String> MACROS = Map.of(
            "@yearly", "once a year, on 1 January at 00:00",
            "@annually", "once a year, on 1 January at 00:00",
            "@monthly", "on the 1st of every month at 00:00",
            "@weekly", "every Sunday at 00:00",
            "@daily", "every day at 00:00",
            "@midnight", "every day at 00:00",
            "@hourly", "every hour, at minute 0");

    /** Day-of-week names and numbers (0 and 7 are both Sunday in Spring). */
    private static final Map<String, String> DAYS = Map.ofEntries(
            Map.entry("MON", "Monday"), Map.entry("TUE", "Tuesday"), Map.entry("WED", "Wednesday"),
            Map.entry("THU", "Thursday"), Map.entry("FRI", "Friday"), Map.entry("SAT", "Saturday"),
            Map.entry("SUN", "Sunday"), Map.entry("1", "Monday"), Map.entry("2", "Tuesday"), Map.entry("3", "Wednesday"),
            Map.entry("4", "Thursday"), Map.entry("5", "Friday"), Map.entry("6", "Saturday"), Map.entry("0", "Sunday"),
            Map.entry("7", "Sunday"));

    private CronText() {}

    // Examples:
    //   "0 15 */4 * * *"   -> "every 4 hours, at minute 15"
    //   "0 15 8,20 * * *"  -> "every day at 08:15 and 20:15"
    //   "0 0 9 * * MON-FRI" -> "at 09:00, Monday to Friday"
    //   "-"                -> "off: no scheduled refresh"
    public static String describe(String cron) {
        if (cron == null || cron.isBlank()) return CUSTOM;
        String trimmed = cron.trim();
        if (AdminSettings.isOff(trimmed)) return OFF;
        String macro = MACROS.get(trimmed.toLowerCase(Locale.ROOT));
        if (macro != null) return macro;

        String[] fields = trimmed.split("\\s+");
        if (fields.length != 6) return CUSTOM;
        String second = fields[0], minute = fields[1], hour = fields[2], dayOfMonth = fields[3], month = fields[4];
        // Only schedules that start on the full minute, on any day of any month, are put into words
        if (!second.equals("0") || !anyValue(dayOfMonth) || !month.equals("*")) return CUSTOM;

        String days = days(fields[5]);
        if (days == null) return CUSTOM;
        String times = times(minute, hour, days.isEmpty());
        if (times == null) return CUSTOM;
        return days.isEmpty() ? times : times + ", " + days;
    }

    /** The time part: "every 4 hours, at minute 15", "every 30 minutes", or "(every day) at 08:15 and 20:15". */
    private static String times(String minute, String hour, boolean everyDay) {
        Integer everyMinutes = step(minute);
        if (everyMinutes != null && hour.equals("*")) return "every " + everyMinutes + " minutes";
        if (!isNumber(minute)) return null;
        int atMinute = Integer.parseInt(minute);
        if (hour.equals("*")) return "every hour, at minute " + atMinute;
        Integer everyHours = step(hour);
        if (everyHours != null) {
            return (everyHours == 1 ? "every hour" : "every " + everyHours + " hours") + ", at minute " + atMinute;
        }
        List<String> clockTimes = new ArrayList<>();
        for (String h : hour.split(",")) {
            if (!isNumber(h)) return null;
            clockTimes.add(String.format(Locale.ROOT, "%02d:%02d", Integer.parseInt(h), atMinute));
        }
        return (everyDay ? "every day at " : "at ") + joinWithAnd(clockTimes);
    }

    /** The day-of-week part: "" for every day, "Monday to Friday", "on Saturday and Sunday"; null when unusual. */
    private static String days(String dayOfWeek) {
        if (anyValue(dayOfWeek)) return "";
        String upper = dayOfWeek.toUpperCase(Locale.ROOT);
        String[] range = upper.split("-");
        if (range.length == 2 && DAYS.containsKey(range[0]) && DAYS.containsKey(range[1])) {
            return DAYS.get(range[0]) + " to " + DAYS.get(range[1]);
        }
        List<String> names = new ArrayList<>();
        for (String day : upper.split(",")) {
            if (!DAYS.containsKey(day)) return null;
            names.add(DAYS.get(day));
        }
        return "on " + joinWithAnd(names);
    }

    // "*/4" (every 4th) -> 4; anything else -> null
    private static Integer step(String field) {
        if (!field.startsWith("*/") || !isNumber(field.substring(2))) return null;
        int step = Integer.parseInt(field.substring(2));
        return step > 0 ? step : null;
    }

    private static boolean anyValue(String field) {
        return field.equals("*") || field.equals("?");
    }

    private static boolean isNumber(String text) {
        return text.matches("\\d{1,2}");
    }

    /** ["a"] -> "a"; ["a", "b"] -> "a and b"; ["a", "b", "c"] -> "a, b and c". */
    private static String joinWithAnd(List<String> parts) {
        if (parts.size() == 1) return parts.get(0);
        return String.join(", ", parts.subList(0, parts.size() - 1)) + " and " + parts.get(parts.size() - 1);
    }
}
