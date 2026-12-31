package com.jobhunter.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.OutputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.JsonNode;

/**
 * Http's address checks, redirects and size limits, without the internet: host names go through a test resolver
 * (never the real DNS), and redirects / big answers come from a small server on this PC. That server is on
 * 127.0.0.1, which Http refuses, so the test resolver says 127.0.0.1 is a public address: the check then passes for
 * the first hop exactly as it does for a real site, and every later hop is checked for real.
 */
class HttpGuardTest {

    private static final InetAddress PUBLIC = ip("93.184.215.14");

    private static HttpServer server;
    private static ExecutorService pool;
    private static String base;
    private static Http.Resolver previous;
    private static final AtomicInteger loopHits = new AtomicInteger();

    @BeforeAll
    static void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.createContext("/", HttpGuardTest::handle);
        pool = Executors.newCachedThreadPool();
        server.setExecutor(pool);
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        previous = Http.useResolver(HttpGuardTest::resolve);
    }

    @AfterAll
    static void stop() {
        Http.useResolver(previous);
        server.stop(0);
        pool.shutdownNow();
    }

    /** The test's DNS: a few made-up names, IP literals as they are; anything else is unknown (no real look-up). */
    private static InetAddress[] resolve(String host) throws IOException {
        return switch (host.toLowerCase(java.util.Locale.ROOT)) {           // host names are case-insensitive
            case "127.0.0.1" -> new InetAddress[] {PUBLIC};                         // the test server, see above
            case "jobs.example.test" -> new InetAddress[] {PUBLIC};
            case "intranet.test" -> new InetAddress[] {ip("192.168.1.20")};
            case "mixed.test" -> new InetAddress[] {PUBLIC, ip("10.0.0.5")};        // one private answer is enough to refuse
            case "localhost" -> new InetAddress[] {ip("127.0.0.1"), ip("::1")};
            case "mapped.test" -> new InetAddress[] {Inet6Address.getByAddress("mapped.test", mapped(127, 0, 0, 1), -1)};
            default -> {
                if (host.matches("[0-9.]+") || host.startsWith("[")) yield InetAddress.getAllByName(host); // literals: no DNS
                throw new UnknownHostException("no DNS in tests: " + host);
            }
        };
    }

    // ---------------------------------------------------------------- the test server

    private static void handle(HttpExchange x) throws IOException {
        try (x) {
            String path = x.getRequestURI().getPath();
            Map<String, String> q = query(x.getRequestURI().getRawQuery());
            byte[] in = x.getRequestBody().readAllBytes();
            switch (path) {
                case "/echo" -> send(x, 200, "application/json", Json.write(Map.of(
                        "method", x.getRequestMethod(),
                        "body", new String(in, StandardCharsets.UTF_8),
                        "contentType", Objects.toString(x.getRequestHeaders().getFirst("Content-Type"), ""),
                        "userAgent", Objects.toString(x.getRequestHeaders().getFirst("User-Agent"), ""),
                        "query", Objects.toString(x.getRequestURI().getRawQuery(), ""))));
                case "/redirect" -> redirect(x, Integer.parseInt(q.get("code")), java.net.URLDecoder.decode(q.get("to"), StandardCharsets.UTF_8));
                case "/loop" -> {
                    loopHits.incrementAndGet();
                    redirect(x, 302, "/loop");
                }
                case "/chain" -> {               // n redirects (307: the method and body go along), then /echo
                    int n = Integer.parseInt(q.get("n"));
                    redirect(x, 307, n <= 1 ? "/echo?hops=done" : "/chain?n=" + (n - 1));
                }
                case "/a/b" -> redirect(x, 302, "c?x=1");
                case "/a/c" -> send(x, 200, "text/plain", "landed " + x.getRequestURI().getRawQuery());
                case "/status" -> x.sendResponseHeaders(Integer.parseInt(q.get("code")), -1);
                case "/big" -> big(x, Long.parseLong(q.get("n")), q.containsKey("declare"));
                default -> send(x, 404, "text/plain", "nothing here");
            }
        } catch (IOException e) {
            // the client may hang up early (size limit): nothing to do
        }
    }

    private static void send(HttpExchange x, int status, String type, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        x.getResponseHeaders().add("Content-Type", type + "; charset=utf-8");
        x.sendResponseHeaders(status, b.length == 0 ? -1 : b.length);
        if (b.length > 0) x.getResponseBody().write(b);
    }

    private static void redirect(HttpExchange x, int status, String location) throws IOException {
        x.getResponseHeaders().add("Location", location);
        x.sendResponseHeaders(status, -1);
    }

    /** n bytes of "a": chunked, or with a Content-Length header ("declare"). */
    private static void big(HttpExchange x, long n, boolean declare) throws IOException {
        x.getResponseHeaders().add("Content-Type", "text/plain; charset=utf-8");
        x.sendResponseHeaders(200, declare ? n : 0);
        byte[] chunk = new byte[64 * 1024];
        Arrays.fill(chunk, (byte) 'a');
        OutputStream out = x.getResponseBody();
        for (long left = n; left > 0; left -= chunk.length) out.write(chunk, 0, (int) Math.min(chunk.length, left));
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> m = new HashMap<>();
        if (raw == null) return m;
        for (String kv : raw.split("&")) {
            int i = kv.indexOf('=');
            m.put(i < 0 ? kv : kv.substring(0, i), i < 0 ? "" : kv.substring(i + 1));
        }
        return m;
    }

    private static String to(String location) {
        return java.net.URLEncoder.encode(location, StandardCharsets.UTF_8);
    }

    // ---------------------------------------------------------------- addresses

    @Test
    void localPrivateAndSpecialAddressesAreRefused() throws Exception {
        for (String a : List.of("127.0.0.1", "127.9.9.9", "::1", "::ffff:127.0.0.1", "::ffff:10.1.2.3", "10.0.0.8",
                "172.16.5.4", "172.31.255.255", "192.168.1.1", "169.254.169.254", "100.64.0.1", "100.127.255.254",
                "fe80::1", "fe80::1234:5678:9abc:def0", "fc00::1", "fd12:3456::1", "fec0::1", "0.0.0.0", "0.1.2.3", "::",
                "224.0.0.1", "239.255.255.250", "ff02::1", "255.255.255.255", "240.0.0.1", "::127.0.0.1", "64:ff9b::a00:1")) {
            assertThat(Http.refusedAddress(InetAddress.getByName(a))).as(a).isNotNull();
        }
        // an IPv4-mapped address that a resolver hands over in IPv6 form
        assertThat(Http.refusedAddress(Inet6Address.getByAddress(null, mapped(127, 0, 0, 1), -1))).contains("IPv6");
        assertThat(Http.refusedAddress(Inet6Address.getByAddress(null, mapped(192, 168, 0, 1), -1))).isNotNull();
        for (String a : List.of("8.8.8.8", "1.1.1.1", "93.184.215.14", "172.32.0.1", "172.15.255.255", "100.63.255.255",
                "100.128.0.1", "11.0.0.1", "192.169.0.1", "2606:4700:4700::1111", "2a00:1450:4001::200e", "::ffff:8.8.8.8")) {
            assertThat(Http.refusedAddress(InetAddress.getByName(a))).as(a).isNull();
        }
        assertThat(Http.refusedAddress(Inet6Address.getByAddress(null, mapped(8, 8, 4, 4), -1))).isNull();
    }

    @Test
    void requestsToLocalAddressesFailBeforeConnecting() {
        Http.Resolver test = Http.useResolver(InetAddress::getAllByName);     // the real look-up: IP literals only here
        try {
            for (String url : List.of("http://127.0.0.1:8080/api/companies", "http://[::1]:8080/", "http://[::ffff:127.0.0.1]/",
                    "http://10.1.2.3/x", "http://192.168.0.10/", "http://169.254.169.254/latest/meta-data/", "http://[fe80::1]/",
                    "http://[fd00::1]/", "http://0.0.0.0:8080/", "https://100.100.1.1/", "http://[::]:80/")) {
                assertThatThrownBy(() -> Http.get(url)).as(url).isInstanceOf(Http.RefusedAddressException.class)
                        .hasMessageContaining("only public internet addresses");
                assertThatThrownBy(() -> Http.page(url)).as(url).isInstanceOf(Http.RefusedAddressException.class);
                assertThatThrownBy(() -> Http.postJson(url, "{}", null)).as(url).isInstanceOf(Http.RefusedAddressException.class);
            }
        } finally {
            Http.useResolver(test);
        }
    }

    @Test
    void namesAreCheckedByWhatTheyResolveTo() throws Exception {
        for (String url : List.of("http://intranet.test/jobs", "https://mixed.test/", "http://localhost:8080/", "https://mapped.test/x")) {
            assertThatThrownBy(() -> Http.get(url)).as(url).isInstanceOf(Http.RefusedAddressException.class);
            assertThatThrownBy(() -> Http.getJsonSlow(url, 5)).as(url).isInstanceOf(Http.RefusedAddressException.class);
        }
        assertThatThrownBy(() -> Http.get("http://intranet.test/jobs")).hasMessageContaining("intranet.test is a private network address");
        // a public name passes (only the check runs here: nothing connects)
        Http.requirePublic(URI.create("https://jobs.example.test/careers"));
        // an unknown name fails like any unreachable site
        assertThatThrownBy(() -> Http.get("https://unknown.test/")).isInstanceOf(UnknownHostException.class);
    }

    @Test
    void onlyHttpAndHttpsAreRead() {
        for (String url : List.of("ftp://jobs.example.test/x", "file:///c:/windows/win.ini", "jar:file:/x.jar!/y", "gopher://jobs.example.test/",
                "mailto:hr@example.test", "https:///no-host")) {
            assertThatThrownBy(() -> Http.get(url)).as(url).isInstanceOf(Http.RefusedAddressException.class);
            assertThatThrownBy(() -> Http.page(url)).as(url).isInstanceOf(Http.RefusedAddressException.class);
        }
    }

    // ---------------------------------------------------------------- redirects

    @Test
    void relativeRedirectsLandWherePageSays() throws Exception {
        Http.Page p = Http.page(base + "/a/b");
        assertThat(p.finalUrl()).isEqualTo(base + "/a/c?x=1");
        assertThat(p.body()).isEqualTo("landed x=1");
        // an absolute path, and a Location with a space in it
        assertThat(Http.get(base + "/redirect?code=301&to=" + to("/a/c?x=hello world"))).isEqualTo("landed x=hello%20world");
        assertThat(Http.page(base + "/redirect?code=308&to=" + to(base + "/a/c?x=2")).finalUrl()).isEqualTo(base + "/a/c?x=2");
    }

    @Test
    void redirectsKeepOrChangeTheMethodAsBrowsersDo() throws Exception {
        for (int code : List.of(301, 302, 303)) {
            JsonNode r = Http.postJson(base + "/redirect?code=" + code + "&to=" + to("/echo?after=" + code), "{\"q\":\"java\"}", null);
            assertThat(Json.str(r, "method")).as("POST then %d", code).isEqualTo("GET");
            assertThat(Json.str(r, "body")).isEmpty();
            assertThat(Json.str(r, "contentType")).isEmpty();
            assertThat(Json.str(r, "query")).isEqualTo("after=" + code);
        }
        for (int code : List.of(307, 308)) {
            JsonNode r = Http.postJson(base + "/redirect?code=" + code + "&to=" + to("/echo"), "{\"q\":\"java\"}", Map.of("X-Test", "1"));
            assertThat(Json.str(r, "method")).as("POST then %d", code).isEqualTo("POST");
            assertThat(Json.str(r, "body")).isEqualTo("{\"q\":\"java\"}");
            assertThat(Json.str(r, "contentType")).isEqualTo("application/json");
        }
        // a GET stays a GET; the User-Agent goes along on every hop
        JsonNode g = Http.getJson(base + "/redirect?code=303&to=" + to("/echo"));
        assertThat(Json.str(g, "method")).isEqualTo("GET");
        assertThat(Json.str(g, "userAgent")).endsWith("JobHunterLocal/1.0");
    }

    @Test
    void redirectLoopsEndAfterFiveHops() {
        loopHits.set(0);
        assertThatThrownBy(() -> Http.get(base + "/loop")).isInstanceOf(IOException.class).hasMessageContaining("Too many redirects");
        assertThat(loopHits).hasValue(1 + Http.MAX_REDIRECTS);
    }

    @Test
    void otherSpellingsOfLocalAddressesAreRefusedToo() throws Exception {
        Http.Resolver test = Http.useResolver(InetAddress::getAllByName);     // the real look-up: IP literals and localhost only
        try {
            // decimal, zero-padded and short forms, IPv6 spellings of IPv4, user-info tricks, upper case, zone ids
            for (String url : List.of("http://2130706433/", "http://127.000.000.001/", "http://0/", "HTTP://LOCALHOST:8080/",
                    "http://[::ffff:7f00:1]/", "http://[0:0:0:0:0:ffff:127.0.0.1]/", "http://[::127.0.0.1]/", "http://[::ffff:a9fe:a9fe]/",
                    "http://[64:ff9b::a9fe:a9fe]/", "http://[2002:7f00:1::]/", "http://[2002:c0a8:101::1]/", "https://jobs.example.test@127.0.0.1/",
                    "http://[fe80::1%251]/", "hTTps://[::1]/", "http://127.1/", "http://0x7f.1/", "http://127.0.0.1./")) {
                assertThatThrownBy(() -> Http.get(url)).as(url).isInstanceOf(Http.RefusedAddressException.class);
            }
            // a 6to4 address of a public IPv4 address is an ordinary public address
            assertThat(Http.refusedAddress(InetAddress.getByName("2002:808:808::1"))).isNull();
            assertThat(Http.refusedAddress(InetAddress.getByName("2002:7f00:1::"))).contains("IPv6");
        } finally {
            Http.useResolver(test);
        }
    }

    @Test
    void everyRedirectHopIsCheckedLikeTheFirst() {
        for (String target : List.of("http://10.1.2.3/x", "http://[::1]:8080/", "http://intranet.test/", "http://localhost:8080/api",
                "file:///c:/windows/win.ini", "http://169.254.169.254/latest/meta-data/", "//10.1.2.3/x", "ftp://jobs.example.test/x",
                "HTTP://LOCALHOST:8080/", "http://2130706433/", "http://[::ffff:7f00:1]/", "https:///no-host")) {
            assertThatThrownBy(() -> Http.get(base + "/redirect?code=302&to=" + to(target))).as(target)
                    .isInstanceOf(Http.RefusedAddressException.class);
            assertThatThrownBy(() -> Http.postJson(base + "/redirect?code=307&to=" + to(target), "{}", null)).as(target)
                    .isInstanceOf(Http.RefusedAddressException.class);
            assertThatThrownBy(() -> Http.page(base + "/redirect?code=301&to=" + to(target))).as(target)
                    .isInstanceOf(Http.RefusedAddressException.class);
        }
    }

    @Test
    void statusesAndAnswersWithoutLocation() throws Exception {
        assertThatThrownBy(() -> Http.get(base + "/nothing")).isInstanceOfSatisfying(Http.HttpStatusException.class,
                e -> assertThat(e.status()).isEqualTo(404));
        assertThatThrownBy(() -> Http.getJson(base + "/redirect?code=302&to=" + to("/status?code=429")))
                .isInstanceOfSatisfying(Http.HttpStatusException.class, e -> assertThat(e.status()).isEqualTo(429));
    }

    @Test
    void aRedirectWithoutLocationIsAnErrorNotAnEmptyAnswer() throws Exception {
        // as with the JDK's own redirects: an empty JSON answer would read as "no jobs" instead of a failed feed
        for (int code : List.of(301, 302, 303, 307, 308)) {
            String url = base + "/status?code=" + code;
            assertThatThrownBy(() -> Http.get(url)).as("GET %d", code).isInstanceOf(IOException.class)
                    .isNotInstanceOf(Http.HttpStatusException.class).hasMessageContaining("Redirect not followed (HTTP " + code);
            assertThatThrownBy(() -> Http.getJson(url)).as("JSON %d", code).hasMessageContaining("Redirect not followed");
            assertThatThrownBy(() -> Http.postJson(url, "{}", null)).as("POST %d", code).hasMessageContaining("Redirect not followed");
            assertThatThrownBy(() -> Http.page(url)).as("page %d", code).hasMessageContaining("Redirect not followed");
        }
        // robots.txt: the status itself is the answer (no robots.txt there)
        assertThat(Http.fetch(base + "/status?code=302", null, 1000, 10).status()).isEqualTo(302);
        // statuses that are no redirect stay answers, as before
        assertThat(Http.get(base + "/status?code=204")).isEmpty();
        assertThat(Http.get(base + "/status?code=300")).isEmpty();
    }

    @Test
    void fiveRedirectsAreFollowedASixthIsNot() throws Exception {
        JsonNode r = Http.postJson(base + "/chain?n=5", "{\"q\":\"java\"}", Map.of("Origin", "https://jobs.example.test", "tz", "GMT+05:30"));
        assertThat(Json.str(r, "method")).isEqualTo("POST");
        assertThat(Json.str(r, "body")).isEqualTo("{\"q\":\"java\"}");
        assertThat(Json.str(r, "contentType")).isEqualTo("application/json");
        assertThat(Json.str(r, "query")).isEqualTo("hops=done");
        assertThatThrownBy(() -> Http.postJson(base + "/chain?n=6", "{}", null)).hasMessageContaining("Too many redirects");
        assertThatThrownBy(() -> Http.page(base + "/chain?n=6")).hasMessageContaining("Too many redirects");
    }

    @Test
    void locationHeadersAreResolvedLikeABrowserDoes() {
        assertThat(Http.resolve(URI.create("https://a.example.com"), "x")).hasToString("https://a.example.com/x");
        assertThat(Http.resolve(URI.create("https://a.example.com/p/q?z=1"), "r")).hasToString("https://a.example.com/p/r");
        assertThat(Http.resolve(URI.create("https://a.example.com/p/q"), "//b.example.com/z#top")).hasToString("https://b.example.com/z");
        assertThat(Http.resolve(URI.create("https://a.example.com/p/q"), "/jobs?q=a b&c=é")).hasToString("https://a.example.com/jobs?q=a%20b&c=%C3%A9");
        assertThat(Http.resolve(URI.create("https://a.example.com/p/q"), "../up")).hasToString("https://a.example.com/up");
        // a query alone keeps the whole path (java.net.URI alone would give https://a.example.com/p/?page=2)
        assertThat(Http.resolve(URI.create("https://a.example.com/p/q?z=1"), "?page=2")).hasToString("https://a.example.com/p/q?page=2");
        assertThat(Http.resolve(URI.create("https://a.example.com"), "?lang=en")).hasToString("https://a.example.com/?lang=en");
        assertThat(Http.resolve(URI.create("https://a.example.com:8443/jobs"), "?q=a b#top")).hasToString("https://a.example.com:8443/jobs?q=a%20b");
    }

    // ---------------------------------------------------------------- size limits

    @Test
    void answersOverTheLimitFailCleanly() throws Exception {
        assertThat(Http.get(base + "/big?n=1000")).hasSize(1000);
        long over = Http.MAX_BODY_BYTES + 1;
        assertThatThrownBy(() -> Http.get(base + "/big?n=" + over)).isInstanceOf(IOException.class)
                .hasMessageContaining("larger than 20 MB").hasMessageContaining("/big");
        assertThatThrownBy(() -> Http.getJsonSlow(base + "/big?declare&n=" + over, 30)).isInstanceOf(IOException.class)
                .hasMessageContaining("larger than 20 MB");
        assertThatThrownBy(() -> Http.postJson(base + "/redirect?code=303&to=" + to("/big?declare&n=" + over), "{}", null))
                .isInstanceOf(IOException.class).hasMessageContaining("larger than 20 MB");
    }

    @Test
    void pagesAndRobotsFilesAreCutInsteadOfRefused() throws Exception {
        Http.Page p = Http.page(base + "/big?n=9000000");
        assertThat(p.body()).hasSize(2_000_000);
        Http.Reply r = Http.fetch(base + "/big?declare&n=5000", null, 1000, 10);
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.body()).hasSize(1000);
        assertThat(Http.fetch(base + "/nothing", null, 1000, 10).status()).isEqualTo(404);
    }

    private static InetAddress ip(String literal) {
        try {
            return InetAddress.getByName(literal);
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static byte[] mapped(int a, int b, int c, int d) {
        byte[] x = new byte[16];
        x[10] = (byte) 0xff;
        x[11] = (byte) 0xff;
        x[12] = (byte) a;
        x[13] = (byte) b;
        x[14] = (byte) c;
        x[15] = (byte) d;
        return x;
    }
}
