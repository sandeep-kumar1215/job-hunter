package com.jobhunter.admin;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The refresh schedule in plain English, as the admin's Settings page shows it. */
class CronTextTest {

    @Test
    void theDashboardsPresetsReadNaturally() {
        assertThat(CronText.describe("0 15 */4 * * *")).isEqualTo("every 4 hours, at minute 15");
        assertThat(CronText.describe("0 15 */5 * * *")).isEqualTo("every 5 hours, at minute 15");
        assertThat(CronText.describe("0 15 */6 * * *")).isEqualTo("every 6 hours, at minute 15");
        assertThat(CronText.describe("0 15 8,20 * * *")).isEqualTo("every day at 08:15 and 20:15");
        assertThat(CronText.describe("-")).isEqualTo("off: no scheduled refresh");
    }

    @Test
    void otherCommonSchedules() {
        assertThat(CronText.describe("0 0 9 * * *")).isEqualTo("every day at 09:00");
        assertThat(CronText.describe("0 30 6,12,18 * * *")).isEqualTo("every day at 06:30, 12:30 and 18:30");
        assertThat(CronText.describe("0 0 * * * *")).isEqualTo("every hour, at minute 0");
        assertThat(CronText.describe("0 5 */1 * * *")).isEqualTo("every hour, at minute 5");
        assertThat(CronText.describe("0 */30 * * * *")).isEqualTo("every 30 minutes");
        assertThat(CronText.describe("0 0 9 * * MON-FRI")).isEqualTo("at 09:00, Monday to Friday");
        assertThat(CronText.describe("0 0 10 ? * sat,sun")).isEqualTo("at 10:00, on Saturday and Sunday");
        assertThat(CronText.describe("0 15 */4 * * 1-5")).isEqualTo("every 4 hours, at minute 15, Monday to Friday");
        assertThat(CronText.describe("@daily")).isEqualTo("every day at 00:00");
        assertThat(CronText.describe("  0 15 */4 * * *  ")).isEqualTo("every 4 hours, at minute 15");
    }

    @Test
    void unusualSchedulesAreCalledCustom() {
        assertThat(CronText.describe("30 15 */4 * * *")).isEqualTo(CronText.CUSTOM);        // not on the full minute
        assertThat(CronText.describe("0 0 9 1 * *")).isEqualTo(CronText.CUSTOM);            // one day of the month
        assertThat(CronText.describe("0 0 9 * JAN *")).isEqualTo(CronText.CUSTOM);
        assertThat(CronText.describe("0 0 9-17 * * *")).isEqualTo(CronText.CUSTOM);
        assertThat(CronText.describe("0 0 9 * * MON#2")).isEqualTo(CronText.CUSTOM);
        assertThat(CronText.describe("0 */4 * * *")).isEqualTo(CronText.CUSTOM);            // five fields
        assertThat(CronText.describe("")).isEqualTo(CronText.CUSTOM);
        assertThat(CronText.describe(null)).isEqualTo(CronText.CUSTOM);
    }
}
