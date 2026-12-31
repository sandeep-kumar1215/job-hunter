package com.jobhunter.util;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;

/**
 * One shared HTTP client with sane timeouts. Every call is a plain public request; nothing logs in anywhere.
 * <p>
 * Every request goes to the public internet only: http(s) addresses whose host resolves to public addresses (never
 * this PC, the local network or other special ranges, see {@link #refusedAddress}). Redirects are followed here, up
 * to {@value #MAX_REDIRECTS}, and every hop is checked the same way. Answers are capped in size, and every call has a
 * hard total time limit that covers all hops, the address look-ups and the body download.
 */
public final class Http {

    /** The app's own name at the end of its User-Agent; robots.txt groups are matched against it (see RobotsTxt). */
    public static final String PRODUCT_TOKEN = "JobHunterLocal";

    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/131.0 Safari/537.36 " + PRODUCT_TOKEN + "/1.0";
    private static final String LANG = "en-IN,en;q=0.9";

    /** No automatic redirects: {@link #exchange} follows them itself, so that every hop passes the address check. */
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NEVER)
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    /** Largest answer read; a longer one fails that request (whole-board job lists stay far below this). */
    public static final long MAX_BODY_BYTES = 20L * 1024 * 1024;
    /** page() reads at most this much and keeps the first 2,000,000 characters, as it always did. */
    private static final long PAGE_MAX_BYTES = 8L * 1024 * 1024;
    private static final int PAGE_MAX_CHARS = 2_000_000;
    static final int MAX_REDIRECTS = 5;

    /** Hard limit for a whole request, body download included (the request timeout only covers the headers). */
    private static final long TOTAL_TIMEOUT_SECONDS = 45;
    /** Longest address shown in a message; the rest is cut. */
    private static final int MAX_SHOWN_URL = 120;

    private Http() {}

    /** Thrown for HTTP 4xx/5xx so callers can tell "rate limited" (429) from other failures. */
    public static class HttpStatusException extends IOException {
        private final int status;
        public HttpStatusException(int status, String url) {
            super("HTTP " + status + " from " + shorten(url));
            this.status = status;
        }
        public int status() { return status; }
    }

    /** An address the app does not read: not http(s), or its host is this PC, the local network or another non-public address. */
    public static class RefusedAddressException extends IOException {
        public RefusedAddressException(String message) {
            super(message);
        }
    }

    public static String get(String url, Map<String, String> headers) throws IOException, InterruptedException {
        List<Map.Entry<String, String>> h = new ArrayList<>();
        h.add(Map.entry("User-Agent", UA));
        h.add(Map.entry("Accept-Language", LANG));
        boolean hasAccept = headers != null && headers.keySet().stream().anyMatch("Accept"::equalsIgnoreCase);
        if (!hasAccept) h.add(Map.entry("Accept", "application/json, text/html;q=0.9, */*;q=0.8"));
        if (headers != null) headers.forEach((k, v) -> h.add(Map.entry(k, v)));
        return send(new Call("GET", uri(url), h, null, Duration.ofSeconds(30)), url, TOTAL_TIMEOUT_SECONDS);
    }

    public static String get(String url) throws IOException, InterruptedException {
        return get(url, null);
    }

    /** A web page and the address it finally landed on after redirects. */
    public record Page(String finalUrl, String body) {}

    public static Page page(String url) throws IOException, InterruptedException {
        List<Map.Entry<String, String>> h = List.of(Map.entry("User-Agent", UA),
                Map.entry("Accept", "text/html,application/xhtml+xml;q=0.9,*/*;q=0.8"), Map.entry("Accept-Language", LANG));
        // A huge page is cut, not refused: its start is all that the callers use
        Answer a = exchange(new Call("GET", uri(url), h, null, Duration.ofSeconds(30)), url, TOTAL_TIMEOUT_SECONDS,
                PAGE_MAX_BYTES, true, "Timed out: " + shorten(url));
        if (a.status() >= 400) throw new HttpStatusException(a.status(), url);
        requireNoRedirect(a, url);
        String body = a.text();
        return new Page(a.uri().toString(), body.length() > PAGE_MAX_CHARS ? body.substring(0, PAGE_MAX_CHARS) : body);
    }

    public static JsonNode getJson(String url) throws IOException, InterruptedException {
        return Json.parse(get(url, Map.of("Accept", "application/json")));
    }

    /** For big whole-board lists that some sites send slowly (e.g. Lever). */
    public static JsonNode getJsonSlow(String url, long totalTimeoutSeconds) throws IOException, InterruptedException {
        List<Map.Entry<String, String>> h = List.of(Map.entry("User-Agent", UA), Map.entry("Accept", "application/json"),
                Map.entry("Accept-Language", LANG));
        return Json.parse(send(new Call("GET", uri(url), h, null, Duration.ofSeconds(totalTimeoutSeconds)), url,
                totalTimeoutSeconds));
    }

    public static JsonNode postJson(String url, String jsonBody, Map<String, String> headers) throws IOException, InterruptedException {
        List<Map.Entry<String, String>> h = new ArrayList<>(List.of(Map.entry("User-Agent", UA),
                Map.entry("Accept", "application/json"), Map.entry("Content-Type", "application/json"),
                Map.entry("Accept-Language", LANG)));
        if (headers != null) headers.forEach((k, v) -> h.add(Map.entry(k, v)));
        return Json.parse(send(new Call("POST", uri(url), h, jsonBody, Duration.ofSeconds(30)), url, TOTAL_TIMEOUT_SECONDS));
    }

    /** An answer with its status, for callers that need the status itself (robots.txt: 404 means "no rules"). */
    record Reply(int status, String finalUrl, String body) {}

    /** GET that returns any status (4xx/5xx bodies are not read) and cuts the body after maxBytes instead of failing. */
    static Reply fetch(String url, Map<String, String> headers, long maxBytes, long totalSeconds) throws IOException, InterruptedException {
        List<Map.Entry<String, String>> h = new ArrayList<>(List.of(Map.entry("User-Agent", UA), Map.entry("Accept-Language", LANG)));
        if (headers != null) headers.forEach((k, v) -> h.add(Map.entry(k, v)));
        Answer a = exchange(new Call("GET", uri(url), h, null, Duration.ofSeconds(totalSeconds)), url, totalSeconds,
                maxBytes, true, "Timed out after " + totalSeconds + " s: " + shorten(url));
        return new Reply(a.status(), a.uri().toString(), a.status() >= 400 ? "" : a.text());
    }

    // ---------------------------------------------------------------- one call: hops, checks, limits

    /** One request as the caller built it; a redirect makes the next one from it. Headers keep their order. */
    private record Call(String method, URI uri, List<Map.Entry<String, String>> headers, String body, Duration hopTimeout) {}

    /** The last hop's answer. */
    private record Answer(URI uri, int status, HttpHeaders headers, byte[] body) {
        String text() {
            return new String(body, charset(headers));
        }
    }

    private static String send(Call call, String url, long totalSeconds) throws IOException, InterruptedException {
        Answer a = exchange(call, url, totalSeconds, MAX_BODY_BYTES, false,
                "Timed out after " + totalSeconds + " s (the site is answering very slowly): " + shorten(url));
        if (a.status() >= 400) throw new HttpStatusException(a.status(), url);
        requireNoRedirect(a, url);
        return a.text();
    }

    /**
     * A redirect that ends the call (no Location, or from https down to http) is an error, as it was with the JDK's
     * own redirect handling: its empty body must not pass for an answer (a JSON feed would read as "no jobs").
     */
    private static void requireNoRedirect(Answer a, String url) throws IOException {
        int s = a.status();
        if (s == 301 || s == 302 || s == 303 || s == 307 || s == 308) {
            throw new IOException("Redirect not followed (HTTP " + s + ": no Location, or from https to http): " + shorten(url));
        }
    }

    /**
     * Sends the call and follows redirects itself: 301/302 turn a POST into a GET, 303 always does, 307/308 repeat the
     * method and body; a relative Location is resolved against the current address and, as with the JDK's NORMAL
     * policy, a redirect from https down to http is not followed. Every hop's address is checked before connecting.
     */
    private static Answer exchange(Call first, String url, long totalSeconds, long maxBytes, boolean truncate, String timeoutMessage)
            throws IOException, InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(totalSeconds);
        Call call = first;
        for (int redirects = 0; ; redirects++) {
            requirePublic(call.uri(), deadline, timeoutMessage);
            HttpRequest.Builder b = HttpRequest.newBuilder(call.uri())
                    .timeout(Duration.ofNanos(Math.min(call.hopTimeout().toNanos(), left(deadline, timeoutMessage))));
            for (Map.Entry<String, String> e : call.headers()) b.header(e.getKey(), e.getValue());
            HttpRequest req = "POST".equals(call.method())
                    ? b.POST(HttpRequest.BodyPublishers.ofString(call.body())).build() : b.GET().build();
            URI at = call.uri();
            HttpResponse.BodyHandler<byte[]> handler = info -> {
                // bodies of redirects and errors are never used
                if (info.statusCode() >= 400 || next(at, info.statusCode(), info.headers()) != Hop.FINAL) {
                    return HttpResponse.BodySubscribers.replacing(new byte[0]);
                }
                return new Capped(maxBytes, truncate, info.headers().firstValueAsLong("Content-Length").orElse(-1), url);
            };
            CompletableFuture<HttpResponse<byte[]>> f = CLIENT.sendAsync(req, handler);
            HttpResponse<byte[]> r;
            try {
                r = f.get(left(deadline, timeoutMessage), TimeUnit.NANOSECONDS);
            } catch (TimeoutException e) {
                f.cancel(true);
                throw new IOException(timeoutMessage);
            } catch (InterruptedException e) {
                f.cancel(true);
                throw e;
            } catch (ExecutionException e) {
                throw asIo(e);
            } catch (IOException e) {          // left(): no time for this hop
                f.cancel(true);
                throw e;
            }
            Hop hop = next(at, r.statusCode(), r.headers());
            if (hop == Hop.FINAL) return new Answer(at, r.statusCode(), r.headers(), r.body());
            if (hop == Hop.BAD) throw new IOException("Unreadable redirect (HTTP " + r.statusCode() + ") from " + shorten(at.toString()));
            if (redirects >= MAX_REDIRECTS) throw new IOException("Too many redirects (more than " + MAX_REDIRECTS + "): " + shorten(url));
            call = redirected(call, r.statusCode(), resolve(at, r.headers().firstValue("Location").orElse("").trim()));
        }
    }

    private static long left(long deadline, String timeoutMessage) throws IOException {
        long left = deadline - System.nanoTime();
        if (left <= 0) throw new IOException(timeoutMessage);
        return left;
    }

    private static IOException asIo(ExecutionException e) {
        Throwable c = e.getCause();
        while (c instanceof CompletionException && c.getCause() != null) c = c.getCause();
        if (c instanceof IOException io) return masked(io);
        return new IOException(SecretMask.mask(c == null ? e : c));
    }

    /** The JDK's own message, should it show a secret, is replaced; otherwise the exception stays as it is (and its type). */
    private static IOException masked(IOException io) {
        String message = io.getMessage();
        String safe = SecretMask.mask(message);
        return Objects.equals(message, safe) ? io : new IOException(safe);
    }

    /** The address as a URI. The JDK's error for a malformed one repeats the whole address, keys and tokens included. */
    private static URI uri(String url) {
        try {
            return URI.create(url);
        } catch (IllegalArgumentException e) {
            String why = e.getMessage() == null ? "malformed" : e.getMessage().split(": ", 2)[0];
            throw new IllegalArgumentException("Not a valid web address (" + why + "): " + shorten(url));
        }
    }

    // ---------------------------------------------------------------- redirects

    /** What an answer means for the call: the final answer, a redirect to follow, or a redirect without a usable address. */
    private enum Hop { FINAL, FOLLOW, BAD }

    private static Hop next(URI current, int status, HttpHeaders headers) {
        if (status != 301 && status != 302 && status != 303 && status != 307 && status != 308) return Hop.FINAL;
        String loc = headers.firstValue("Location").orElse("").trim();
        if (loc.isEmpty()) return Hop.FINAL;                  // nothing to follow: the answer is what it is
        URI t;
        try {
            t = resolve(current, loc);
        } catch (IllegalArgumentException e) {
            return Hop.BAD;
        }
        // as the JDK's NORMAL policy: never from https down to http (send() and page() then fail, see requireNoRedirect)
        if ("https".equalsIgnoreCase(current.getScheme()) && "http".equalsIgnoreCase(t.getScheme())) return Hop.FINAL;
        return Hop.FOLLOW;
    }

    /**
     * A Location header as an absolute address: a relative one is resolved against the current address; spaces and
     * other characters that are not allowed in a URI are percent-encoded first; the fragment is dropped (never sent).
     */
    static URI resolve(URI current, String location) {
        URI base = current.getRawPath() == null || current.getRawPath().isEmpty() ? current.resolve("/") : current;
        String loc = encodeLoosely(location);
        // "?page=2" alone keeps the current path, as browsers do (RFC 3986, 5.2.2); java.net.URI would drop its last
        // segment ("/p/q" -> "/p/?page=2")
        String s = loc.startsWith("?") ? base.getScheme() + "://" + base.getRawAuthority() + base.getRawPath() + loc
                : base.resolve(URI.create(loc)).toString();
        int hash = s.indexOf('#');
        return URI.create(hash >= 0 ? s.substring(0, hash) : s);
    }

    private static String encodeLoosely(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xff;
            if (c <= 0x20 || c >= 0x7f || "\"<>\\^`{|}".indexOf(c) >= 0) out.append('%').append(String.format("%02X", c));
            else out.append((char) c);
        }
        return out.toString();
    }

    /** The next call after a redirect: 303 (and 301/302 after a POST) become a GET without body; 307/308 repeat the call. */
    private static Call redirected(Call c, int status, URI next) {
        boolean toGet = status == 303 || ((status == 301 || status == 302) && "POST".equals(c.method()));
        if (!toGet) return new Call(c.method(), next, c.headers(), c.body(), c.hopTimeout());
        List<Map.Entry<String, String>> h = c.headers().stream().filter(e -> !"Content-Type".equalsIgnoreCase(e.getKey())).toList();
        return new Call("GET", next, h, null, c.hopTimeout());
    }

    // ---------------------------------------------------------------- public addresses only

    /** Host name look-up; replaceable in tests so that they never use the real DNS. */
    @FunctionalInterface
    interface Resolver {
        InetAddress[] resolve(String host) throws IOException;
    }

    private static volatile Resolver resolver = InetAddress::getAllByName;

    /** Tests only: swaps the host look-up and returns the previous one. */
    static Resolver useResolver(Resolver r) {
        Resolver old = resolver;
        resolver = r;
        return old;
    }

    private static final ExecutorService DNS = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "http-dns");
        t.setDaemon(true);
        return t;
    });

    /** The check every request makes before connecting (tests call it directly). */
    static void requirePublic(URI uri) throws IOException, InterruptedException {
        requirePublic(uri, System.nanoTime() + TimeUnit.SECONDS.toNanos(TOTAL_TIMEOUT_SECONDS), "Timed out looking up " + uri.getHost());
    }

    /**
     * http(s) only, and every address the host resolves to must be public. Note: the HttpClient looks the name up
     * again when it connects, so a DNS answer that changes in between (DNS rebinding) could still slip through. The
     * JVM caches successful look-ups for 30 s, which keeps that window small; acceptable for this local app.
     */
    private static void requirePublic(URI uri, long deadline, String timeoutMessage) throws IOException, InterruptedException {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new RefusedAddressException("Refused: only http(s) addresses are read: " + shorten(uri.toString()));
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) throw new RefusedAddressException("Refused: no host name in " + shorten(uri.toString()));
        Resolver r = resolver;
        Future<InetAddress[]> f = DNS.submit(() -> r.resolve(host));
        InetAddress[] all;
        try {
            all = f.get(left(deadline, timeoutMessage), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            f.cancel(true);
            throw new IOException(timeoutMessage);
        } catch (InterruptedException e) {
            f.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            throw asIo(e);
        }
        if (all == null || all.length == 0) throw new UnknownHostException(host);
        for (InetAddress a : all) {
            String why = refusedAddress(a);
            if (why != null) throw new RefusedAddressException("Refused: " + host + " is " + why + "; only public internet addresses are read");
        }
    }

    /** Why the app never connects to this address, or null for a public one. */
    static String refusedAddress(InetAddress a) {
        if (a == null) return "no address";
        if (a instanceof Inet6Address) {
            byte[] b = a.getAddress();
            InetAddress v4 = embeddedIpv4(b);
            if (v4 != null) {
                String why = refusedAddress(v4);
                if (why != null) return why + " (written as IPv6)";
            }
            if ((b[0] & 0xfe) == 0xfc) return "a private network address (fc00::/7)";
        }
        if (a.isAnyLocalAddress()) return "an unspecified address (this computer)";
        if (a.isLoopbackAddress()) return "this computer";
        if (a.isLinkLocalAddress()) return "a link-local address";
        if (a.isSiteLocalAddress()) return "a private network address";
        if (a.isMulticastAddress()) return "a multicast address";
        if (a instanceof Inet4Address) {
            byte[] b = a.getAddress();
            int b0 = b[0] & 0xff, b1 = b[1] & 0xff;
            if (b0 == 0) return "an unspecified address (0.0.0.0/8)";
            if (b0 == 100 && (b1 & 0xc0) == 64) return "a carrier-grade NAT address (100.64.0.0/10)";
            if (b0 >= 240) return "a reserved address (240.0.0.0/4)";
        }
        return null;
    }

    /**
     * The IPv4 address inside an IPv4-mapped (::ffff:a.b.c.d), IPv4-compatible (::a.b.c.d), NAT64 (64:ff9b::a.b.c.d)
     * or 6to4 (2002:aabb:ccdd::) address.
     */
    private static InetAddress embeddedIpv4(byte[] b) {
        if (b.length != 16) return null;
        boolean zero10 = true;
        for (int i = 0; i < 10; i++) zero10 &= b[i] == 0;
        boolean mapped = zero10 && (b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff;
        boolean compatible = zero10 && b[10] == 0 && b[11] == 0 && ((b[12] | b[13] | b[14]) != 0 || (b[15] & 0xff) > 1);
        boolean nat64 = b[0] == 0 && (b[1] & 0xff) == 0x64 && (b[2] & 0xff) == 0xff && (b[3] & 0xff) == 0x9b;
        for (int i = 4; nat64 && i < 12; i++) nat64 = b[i] == 0;
        boolean sixToFour = (b[0] & 0xff) == 0x20 && (b[1] & 0xff) == 0x02;
        if (!mapped && !compatible && !nat64 && !sixToFour) return null;
        int at = sixToFour ? 2 : 12;
        try {
            return InetAddress.getByAddress(new byte[] {b[at], b[at + 1], b[at + 2], b[at + 3]});
        } catch (UnknownHostException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- bodies

    private static final Pattern CHARSET = Pattern.compile("(?i)charset\\s*=\\s*\"?([^\";\\s]+)");

    /** The charset named in Content-Type, UTF-8 otherwise (as BodyHandlers.ofString() does). */
    private static Charset charset(HttpHeaders headers) {
        Matcher m = CHARSET.matcher(headers.firstValue("Content-Type").orElse(""));
        if (m.find()) {
            try {
                return Charset.forName(m.group(1));
            } catch (RuntimeException e) {
                // unknown or illegal name: the default
            }
        }
        return StandardCharsets.UTF_8;
    }

    /**
     * Collects a body up to a limit. Past it the download stops: the request fails with a clear message or, when
     * truncating, ends with what was read so far. A declared Content-Length over the limit fails before reading.
     */
    static final class Capped implements HttpResponse.BodySubscriber<byte[]> {
        private final long max;
        private final boolean truncate;
        private final long declared;
        private final String url;
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private Flow.Subscription subscription;
        private boolean done;

        Capped(long max, boolean truncate, long declared, String url) {
            this.max = max;
            this.truncate = truncate;
            this.declared = declared;
            this.url = url;
        }

        @Override
        public CompletionStage<byte[]> getBody() {
            return result;
        }

        @Override
        public void onSubscribe(Flow.Subscription s) {
            subscription = s;
            if (!truncate && declared > max) {
                done = true;
                s.cancel();
                result.completeExceptionally(tooLarge());
                return;
            }
            s.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(List<ByteBuffer> items) {
            if (done) return;
            for (ByteBuffer b : items) {
                int n = b.remaining();
                long room = max - out.size();
                if (n > room) {
                    done = true;
                    subscription.cancel();
                    if (truncate) {
                        byte[] part = new byte[(int) room];
                        b.get(part);
                        out.writeBytes(part);
                        result.complete(out.toByteArray());
                    } else {
                        result.completeExceptionally(tooLarge());
                    }
                    return;
                }
                byte[] chunk = new byte[n];
                b.get(chunk);
                out.writeBytes(chunk);
            }
        }

        @Override
        public void onError(Throwable t) {
            if (done) return;
            done = true;
            result.completeExceptionally(t);
        }

        @Override
        public void onComplete() {
            if (done) return;
            done = true;
            result.complete(out.toByteArray());
        }

        private IOException tooLarge() {
            String limit = max >= 1024 * 1024 ? max / (1024 * 1024) + " MB" : max + " bytes";
            return new IOException("Answer larger than " + limit + ", not read: " + shorten(url));
        }
    }

    // ---------------------------------------------------------------- small helpers

    /**
     * For messages and logs: drops the query (API keys live there) and hides the secrets in the rest with SecretMask
     * (a Telegram bot token in the path becomes bot***, Jooble's key api/***).
     */
    public static String shorten(String url) {
        if (url == null) return "";
        int q = url.indexOf('?');
        String s = SecretMask.mask(q > 0 ? url.substring(0, q) : url);
        return s.length() > MAX_SHOWN_URL ? s.substring(0, MAX_SHOWN_URL) + "…" : s;
    }

    public static String enc(String s) {
        return java.net.URLEncoder.encode(s == null ? "" : s, java.nio.charset.StandardCharsets.UTF_8);
    }

    public static void pause(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
