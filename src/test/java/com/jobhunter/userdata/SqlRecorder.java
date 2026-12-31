package com.jobhunter.userdata;

import java.util.ArrayList;
import java.util.List;

import org.hibernate.resource.jdbc.spi.StatementInspector;

/**
 * Test helper: Hibernate shows it every SQL statement before running it (property
 * hibernate.session_factory.statement_inspector). Between start() and stop() it keeps the statements of the calling
 * thread, so a test can count what one request sends to the database.
 */
public class SqlRecorder implements StatementInspector {

    private static final ThreadLocal<List<String>> RECORDED = new ThreadLocal<>();

    /** Starts keeping the statements this thread sends. */
    public static void start() {
        RECORDED.set(new ArrayList<>());
    }

    /** The statements sent since start(); recording stops. */
    public static List<String> stop() {
        List<String> statements = RECORDED.get();
        RECORDED.remove();
        return statements == null ? List.of() : statements;
    }

    @Override
    public String inspect(String sql) {
        List<String> statements = RECORDED.get();
        if (statements != null) statements.add(sql);
        return sql;   // unchanged
    }
}
