package com.jobhunter.userdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import com.jobhunter.userdata.JobFilter.Where;

/** The India / Remote / International switch of the Jobs page, as JobFilter reads it (no database needed). */
class JobFilterWhereTest {

    private static JobFilter filter(String status, String where) {
        return JobFilter.of(status, 0, true, null, null, null, null, null, "score", where);
    }

    @Test
    void withoutTheSwitchTheListIsTheIndiaListAsBefore() {
        assertThat(JobFilter.of("ACTIVE", 0, true, null, null, null, null, null, "score").where()).isEqualTo(Where.INDIA);
        assertThat(filter("ACTIVE", null).where()).isEqualTo(Where.INDIA);
        assertThat(filter("ACTIVE", " ").where()).isEqualTo(Where.INDIA);
    }

    @Test
    void everyValueOfTheSwitchIsReadInAnyCase() {
        assertThat(filter("ACTIVE", "india").where()).isEqualTo(Where.INDIA);
        assertThat(filter("ACTIVE", "Remote").where()).isEqualTo(Where.REMOTE);
        assertThat(filter("NEW", "INTERNATIONAL").where()).isEqualTo(Where.INTERNATIONAL);
        assertThat(filter("ALL", " all ").where()).isEqualTo(Where.ALL);
    }

    @Test
    void anUnknownValueIsRefusedWithWhatToSend() {
        assertThatThrownBy(() -> filter("ACTIVE", "moon"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("where must be india, remote, international, all or a region: europe, usa, middle-east, japan");
    }

    @Test
    void theUsersOwnListsShowEveryPlaceAndTheirClosedJobs() {
        // Saved and the stages show every job the user put there, wherever it is and even when it closed
        assertThat(filter("SAVED", "india").where()).isEqualTo(Where.ALL);
        assertThat(filter("APPLIED", "remote").where()).isEqualTo(Where.ALL);
        assertThat(filter("SAVED", "india").openJobsOnly()).isFalse();
        assertThat(filter("HIDDEN", null).openJobsOnly()).isFalse();
        // the lists for finding jobs show open postings only
        assertThat(filter("ACTIVE", null).openJobsOnly()).isTrue();
        assertThat(filter("ALL", null).openJobsOnly()).isTrue();
        assertThat(filter("NEW", null).openJobsOnly()).isTrue();
    }
}
