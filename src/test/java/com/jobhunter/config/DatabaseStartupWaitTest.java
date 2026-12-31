package com.jobhunter.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.jobhunter.admin.AdminTestSupport;
import com.zaxxer.hikari.HikariDataSource;

/** Start-up waits up to a minute for the database, and says in the log why it waits. */
class DatabaseStartupWaitTest extends AdminTestSupport {

    private static final long ONE_MINUTE_MS = 60_000;

    @Autowired DataSource dataSource;

    @Test
    void theConnectionPoolKeepsTryingForAMinuteAtStartUp() throws SQLException {
        HikariDataSource pool = dataSource.unwrap(HikariDataSource.class);

        assertThat(pool.getInitializationFailTimeout()).isEqualTo(ONE_MINUTE_MS);
    }

    @Test
    void aDatabaseThatAnswersIsNoProblemAndOneThatDoesNotSaysWhy() {
        assertThat(DatabaseStartupWait.connectionProblem("jdbc:h2:mem:startup-probe", "sa", "")).isNull();
        assertThat(DatabaseStartupWait.connectionProblem("jdbc:h2:mem:no-such-database;IFEXISTS=TRUE", "sa", ""))
                .contains("not found");
    }
}
