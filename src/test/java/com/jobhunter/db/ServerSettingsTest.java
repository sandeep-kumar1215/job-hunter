package com.jobhunter.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.SQLException;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.env.Environment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.zaxxer.hikari.HikariDataSource;

/**
 * The speed settings of application.yml: compressed answers, the connection pool, and the search backlog defaults.
 * Runs the real web server, because the compression is done by the server (Tomcat), not by the app. The app answers
 * only requests addressed to its own port (web.LocalGuardFilter reads server.port at start-up), so the test picks a
 * free port itself instead of letting Spring choose a random one after the start.
 */
@SpringBootTest(webEnvironment = WebEnvironment.DEFINED_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:db-server-tests;DB_CLOSE_DELAY=-1",
        "spring.config.import=",               // never read the real config/local.yml in tests
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "logging.file.name=",
        "jobhunter.research.downloads-file="
})
class ServerSettingsTest {

    private static final int EXPECTED_POOL_SIZE = 10;
    private static final long EXPECTED_WAIT_MS = 10_000;
    private static final int BACKLOG_DEFAULT = 5;

    @LocalServerPort int port;
    @Autowired Environment environment;
    @Autowired DataSource dataSource;

    @DynamicPropertySource
    static void freePort(DynamicPropertyRegistry registry) throws IOException {
        int free;
        try (ServerSocket probe = new ServerSocket(0)) {
            free = probe.getLocalPort();       // a port nothing listens on right now
        }
        registry.add("server.port", () -> free);
    }

    private HttpResponse<byte[]> get(String path, String acceptEncoding) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Accept-Encoding", acceptEncoding).GET().build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofByteArray());
    }

    @Test
    void stylesAndScriptsAreSentGzipCompressedToBrowsersThatAcceptIt() throws Exception {
        // Act: the login page's style sheet and script are public (and larger than the 2 KB threshold)
        HttpResponse<byte[]> css = get("/auth.css", "gzip, deflate, br");
        HttpResponse<byte[]> js = get("/auth.js", "gzip, deflate, br");
        HttpResponse<byte[]> plain = get("/auth.css", "identity");

        // Assert: compressed when asked for, and much smaller than the plain file
        assertThat(css.statusCode()).isEqualTo(200);
        assertThat(css.headers().firstValue("Content-Encoding")).contains("gzip");
        assertThat(js.headers().firstValue("Content-Encoding")).contains("gzip");
        assertThat(plain.headers().firstValue("Content-Encoding")).isEmpty();
        assertThat(css.body().length).isLessThan(plain.body().length / 2);
    }

    @Test
    void jsonAnswersAreOnTheCompressedList() {
        assertThat(environment.getProperty("server.compression.mime-types")).contains("application/json");
    }

    @Test
    void theConnectionPoolHasItsDocumentedSizeAndWait() throws SQLException {
        HikariDataSource pool = dataSource.unwrap(HikariDataSource.class);
        assertThat(pool.getMaximumPoolSize()).isEqualTo(EXPECTED_POOL_SIZE);
        assertThat(pool.getConnectionTimeout()).isEqualTo(EXPECTED_WAIT_MS);
    }

    @Test
    void theSearchBacklogDefaultsAreFiveSearchesPerRefreshAndFewerThanFiveResults() {
        assertThat(environment.getProperty("jobhunter.backlog.per-refresh", Integer.class)).isEqualTo(BACKLOG_DEFAULT);
        assertThat(environment.getProperty("jobhunter.backlog.min-results", Integer.class)).isEqualTo(BACKLOG_DEFAULT);
    }
}
