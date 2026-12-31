package com.jobhunter.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.CharArrayWriter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.apache.catalina.Valve;
import org.apache.catalina.valves.AccessLogValve;
import org.apache.catalina.valves.RemoteIpValve;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/** The request log keeps its settings and paths, but never the value of a code, token or key in a request line. */
class MaskedRequestLogTest {

    /** A made-up Google login code, put together at run time. */
    private static final String CODE = "4/0Ab" + "Z".repeat(20);

    @TempDir Path temp;

    @Test
    void theRequestLogIsSwappedForOneThatMasksWithEverySettingKept() {
        TomcatServletWebServerFactory factory = new TomcatServletWebServerFactory();
        AccessLogValve plain = new AccessLogValve();
        plain.setPattern("%h %t \"%r\" %s %b %D");
        plain.setDirectory(temp.toString());
        plain.setPrefix("requests");
        plain.setSuffix(".log");
        plain.setFileDateFormat(".yyyy-MM-dd");
        plain.setMaxDays(3);
        plain.setBuffered(false);
        RemoteIpValve other = new RemoteIpValve();
        factory.addEngineValves(plain, other);

        new MaskedRequestLog().customize(factory);

        List<Valve> valves = List.copyOf(factory.getEngineValves());
        assertThat(valves).hasSize(2);
        assertThat(valves.get(0)).isInstanceOf(MaskedRequestLog.MaskingValve.class);
        AccessLogValve masking = (AccessLogValve) valves.get(0);
        assertThat(masking.getPattern()).isEqualTo("%h %t \"%r\" %s %b %D");
        assertThat(masking.getDirectory()).isEqualTo(temp.toString());
        assertThat(masking.getPrefix()).isEqualTo("requests");
        assertThat(masking.getSuffix()).isEqualTo(".log");
        assertThat(masking.getFileDateFormat()).isEqualTo(".yyyy-MM-dd");
        assertThat(masking.getMaxDays()).isEqualTo(3);
        assertThat(masking.isBuffered()).isFalse();
        assertThat(valves.get(1)).isSameAs(other);
    }

    @Test
    void aLoggedLineKeepsThePathButNotTheLoginCode() {
        CharArrayWriter line = new CharArrayWriter();
        line.append("127.0.0.1 [24/Dec/2026:10:04:00 +0530] \"GET /login/oauth2/code/google?state=s1&code=4/0Ab-Cd HTTP/1.1\" 302 - 9");

        String written = MaskedRequestLog.MaskingValve.masked(line).toString();

        assertThat(written).isEqualTo("127.0.0.1 [24/Dec/2026:10:04:00 +0530] \"GET /login/oauth2/code/google?state=s1&code=*** HTTP/1.1\" 302 - 9");
    }

    @Test
    void aLineWithoutSecretsIsWrittenAsItIs() {
        CharArrayWriter line = new CharArrayWriter();
        line.append("127.0.0.1 [24/Dec/2026:10:04:00 +0530] \"GET /api/jobs?page=2 HTTP/1.1\" 200 4031 12");

        assertThat(MaskedRequestLog.MaskingValve.masked(line)).isSameAs(line);
    }

    @Test
    void aRealTomcatWritesTheRequestLogWithTheCodeMasked() throws Exception {
        Path logs = temp.resolve("request logs");

        try (ConfigurableApplicationContext app = new SpringApplicationBuilder(OnlyTomcat.class).run(
                "--spring.config.name=no-application-yml", "--server.port=0", "--server.address=127.0.0.1",
                "--server.tomcat.accesslog.enabled=true", "--server.tomcat.accesslog.directory=" + logs,
                "--server.tomcat.accesslog.prefix=requests", "--server.tomcat.accesslog.buffered=false",
                "--server.tomcat.accesslog.pattern=common", "--spring.main.banner-mode=off")) {
            int port = ((WebServerApplicationContext) app).getWebServer().getPort();
            URI address = URI.create("http://127.0.0.1:" + port + "/login/oauth2/code/google?state=s1&code=" + CODE);
            try (HttpClient client = HttpClient.newHttpClient()) {
                client.send(HttpRequest.newBuilder(address).build(), HttpResponse.BodyHandlers.discarding());
            }
        }

        String written = readAll(logs);
        assertThat(written).contains("GET /login/oauth2/code/google?state=s1&code=*** HTTP/1.1").doesNotContain(CODE);
    }

    private static String readAll(Path folder) throws Exception {
        StringBuilder all = new StringBuilder();
        try (Stream<Path> files = Files.list(folder)) {
            for (Path file : files.toList()) all.append(Files.readString(file));
        }
        return all.toString();
    }

    /** Only Tomcat (no pages, no database): every request is a 404, and every request is logged. */
    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration(TomcatServletWebServerAutoConfiguration.class)
    @Import(MaskedRequestLog.class)
    static class OnlyTomcat {
    }
}
