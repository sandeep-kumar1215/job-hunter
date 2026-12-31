package com.jobhunter.config;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.stereotype.Component;

import com.jobhunter.util.SecretMask;
import com.zaxxer.hikari.HikariDataSource;

/**
 * Start-up waits for the database instead of stopping at once. When the app starts while PostgreSQL is not running
 * yet, or is still starting, the first connection is refused ("Connection to localhost:5432 refused"). The connection
 * pool then keeps trying for up to 60 seconds (spring.datasource.hikari.initialization-fail-timeout in
 * application.yml), silently; this class only writes to the log first that the app is waiting, and why.
 * Spring hands it the connection pool as soon as the pool is made, before anything uses it (that is what a
 * BeanPostProcessor is for). When the database answers at once, nothing is written.
 */
@Component
public class DatabaseStartupWait implements BeanPostProcessor {

    private static final Logger log = LoggerFactory.getLogger(DatabaseStartupWait.class);
    private static final long MILLIS_PER_SECOND = 1000;

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof HikariDataSource pool && pool.getJdbcUrl() != null) {
            String problem = connectionProblem(pool.getJdbcUrl(), pool.getUsername(), pool.getPassword());
            if (problem != null) {
                log.info("Cannot connect to the database yet ({}): waiting up to {} s for it",
                        SecretMask.mask(problem), pool.getInitializationFailTimeout() / MILLIS_PER_SECOND);
            }
        }
        return bean;
    }

    /**
     * Tries one connection, the plain JDBC way.
     *
     * @return null when it opened; otherwise the database driver's reason, e.g. "Connection to localhost:5432 refused..."
     */
    static String connectionProblem(String url, String user, String password) {
        try (Connection probe = DriverManager.getConnection(url, user, password)) {
            return null;
        } catch (SQLException e) {
            return e.getMessage();
        }
    }
}
