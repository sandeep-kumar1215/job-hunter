package com.jobhunter.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import com.jobhunter.model.MailAccount;
import com.jobhunter.repo.MailAccountRepository;

import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.MessagingException;
import jakarta.mail.Store;

/**
 * Review checks for the one TLS exception (Proton Mail Bridge on this computer). Real TLS handshakes against a fake
 * IMAP server bound to loopback only, with a self-signed certificate like Bridge's (CN and IP SAN 127.0.0.1).
 * No real mailbox, no internet; the fake server refuses every login.
 */
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class MailReviewTlsTest {

    private static final String USER = "someone@example.com";
    private static final String FAKE_PASSWORD = "not-a-real-password";

    @TempDir
    static Path dir;

    private static FakeImap v4;
    private static FakeImap v6;

    @BeforeAll
    static void startFakeServers() throws Exception {
        SSLContext ctx = selfSignedServerContext();
        if (ctx == null) return; // no keytool: the handshake checks are skipped (see server())
        v4 = new FakeImap(ctx, InetAddress.getByName("127.0.0.1"));
        try {
            v6 = new FakeImap(ctx, InetAddress.getByName("::1"));
        } catch (Exception e) {
            v6 = null; // no IPv6 loopback on this computer
        }
    }

    @AfterAll
    static void stopFakeServers() throws Exception {
        if (v4 != null) v4.close();
        if (v6 != null) v6.close();
    }

    @BeforeEach
    void clearEvents() {
        if (v4 != null) v4.events.clear();
        if (v6 != null) v6.events.clear();
    }

    // ------------------------------------------------------------------ host-name rule (no network)

    @Test
    void unicodeLookAlikesOfLocalhostGetTheFullChecks() {
        // The trap: String.equalsIgnoreCase folds U+017F (long s) to 's', so "localhoſt" equalsIgnoreCase "localhost".
        assertThat("localho\u017Ft".equalsIgnoreCase("localhost")).isTrue();
        assertThat(MailAccountService.isThisComputer("localho\u017Ft")).isFalse();
        Properties p = MailAccountService.session("localho\u017Ft", 993).getProperties();
        assertThat(p.getProperty("mail.imaps.ssl.trust")).isNull();
        assertThat(p.getProperty("mail.imaps.ssl.checkserveridentity")).isEqualTo("true");

        assertThat(MailAccountService.isThisComputer("localhost")).isTrue();
        assertThat(MailAccountService.isThisComputer("LOCALHOST")).isTrue();
        assertThat(MailAccountService.isThisComputer("127.0.0.1")).isTrue();
        for (String other : new String[] {null, "", " localhost", "localhost ", "localhost.", "127.0.0.1.", "[::1]", "::1",
                "::ffff:127.0.0.1", "127.1", "0x7f000001", "localhost.evil.example", "127.0.0.1.nip.io", "*"}) {
            assertThat(MailAccountService.isThisComputer(other)).as(String.valueOf(other)).isFalse();
        }

        // No non-ASCII character (BMP), in any position, turns another name into "localhost".
        String name = "localhost";
        List<String> accepted = new ArrayList<>();
        for (int i = 0; i < name.length(); i++) {
            for (char c = 0x80; c < Character.MAX_VALUE; c++) {
                if (MailAccountService.isThisComputer(name.substring(0, i) + c + name.substring(i + 1))) {
                    accepted.add("U+" + Integer.toHexString(c) + " at " + i);
                }
            }
        }
        assertThat(accepted).isEmpty();
        // Why Locale.ROOT lower-casing is exact: no non-ASCII code point at all lower-cases to a letter of "localhost".
        List<String> intoName = new ArrayList<>();
        for (int cp = 0x80; cp <= Character.MAX_CODE_POINT; cp++) {
            if (Character.toString(cp).toLowerCase(Locale.ROOT).chars().anyMatch(ch -> name.indexOf(ch) >= 0)) {
                intoName.add("U+" + Integer.toHexString(cp));
            }
        }
        assertThat(intoName).isEmpty();
    }

    // ------------------------------------------------------------------ real TLS handshakes on loopback

    @Test
    void bridgeOn127001IsAcceptedAndGetsTheLogin() {
        Throwable t = connect("127.0.0.1", "127.0.0.1", server().port());
        // The self-signed certificate was accepted: the fake server got the LOGIN and refused it.
        assertThat(t).isInstanceOf(AuthenticationFailedException.class);
        assertThat(v4.events).contains("login");
    }

    @Test
    void bridgeOnLocalhostIsAcceptedThoughTheCertificateNamesOnly127001() {
        Throwable t = connect("localhost", "localhost", server().port());
        assertThat(t).isInstanceOf(AuthenticationFailedException.class);
        assertThat(v4.events).contains("login");
    }

    @Test
    void ipv6LoopbackIsNotInTheExceptionAndRejectsTheCertificateBeforeAnyLogin() {
        server();
        assumeTrue(v6 != null, "no IPv6 loopback");
        Throwable t = connect("::1", "::1", v6.port());
        assertThat(t).isInstanceOf(MessagingException.class).isNotInstanceOf(AuthenticationFailedException.class);
        assertThat(causes(t)).hasAtLeastOneElementOfType(SSLHandshakeException.class);
        assertThat(v6.events).doesNotContain("login");
    }

    @Test
    void internetHostSettingsRejectASelfSignedCertificateEvenAfterALocalSession() {
        // A Bridge session first, then the settings an internet mailbox gets, aimed at the same self-signed server:
        // nothing from the first session may carry over.
        assertThat(connect("127.0.0.1", "127.0.0.1", server().port())).isInstanceOf(AuthenticationFailedException.class);
        v4.events.clear();
        Throwable t = connect("imap.gmail.com", "127.0.0.1", server().port());
        assertThat(t).isInstanceOf(MessagingException.class).isNotInstanceOf(AuthenticationFailedException.class);
        assertThat(causes(t)).hasAtLeastOneElementOfType(SSLHandshakeException.class);
        assertThat(v4.events).doesNotContain("login");
        // ... and the local exception still works afterwards.
        assertThat(connect("127.0.0.1", "127.0.0.1", server().port())).isInstanceOf(AuthenticationFailedException.class);
    }

    @Test
    void theTrustListHoldsOnlyTheSessionsOwnHost() {
        // Session made for 127.0.0.1, connection to "localhost": Angus refuses, and no password is sent.
        Throwable t = connect("127.0.0.1", "localhost", server().port());
        assertThat(t).isInstanceOf(MessagingException.class).isNotInstanceOf(AuthenticationFailedException.class);
        assertThat(causes(t)).anySatisfy(c -> assertThat(c.getMessage()).contains("Server is not trusted: localhost"));
        assertThat(v4.events).doesNotContain("login");
    }

    @Test
    void connectionTestUsesTheSameSessionAndGivesTheBridgeMessage() {
        MailAccount a = new MailAccount();
        a.setId(1L);
        a.setProvider("proton");
        a.setHost("127.0.0.1");
        a.setPort(server().port());
        a.setUsername(USER);
        a.setPasswordEnc(FAKE_PASSWORD); // not "v1:" => SecretBox returns it as is; no key file is touched
        MailAccountRepository repo = mock(MailAccountRepository.class);
        when(repo.findById(1L)).thenReturn(Optional.of(a));
        MailAccountService.TestResult r = new MailAccountService(repo, null, null).test(1L);
        assertThat(r.ok()).isFalse();
        assertThat(r.message()).isEqualTo(MailAccountService.signInRefused("proton")).doesNotContain(FAKE_PASSWORD);
        assertThat(v4.events).contains("login");
    }

    // ------------------------------------------------------------------ helpers

    private static FakeImap server() {
        assumeTrue(v4 != null, "keytool not available: TLS handshake checks skipped");
        return v4;
    }

    /** Builds the session the app builds for {@code sessionHost}, then connects to {@code connectHost}. */
    private static Throwable connect(String sessionHost, String connectHost, int port) {
        return catchThrowable(() -> {
            try (Store store = MailAccountService.session(sessionHost, port).getStore("imaps")) {
                store.connect(connectHost, port, USER, FAKE_PASSWORD);
            }
        });
    }

    private static List<Throwable> causes(Throwable t) {
        List<Throwable> out = new ArrayList<>();
        for (Throwable c = t; c != null && !out.contains(c); c = c.getCause()) out.add(c);
        return out;
    }

    /** A Bridge-like certificate (self-signed, CN and IP SAN 127.0.0.1), made with the JDK's keytool. */
    private static SSLContext selfSignedServerContext() throws Exception {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        Path keytool = Path.of(System.getProperty("java.home"), "bin", windows ? "keytool.exe" : "keytool");
        if (!Files.isExecutable(keytool)) return null;
        Path ks = dir.resolve("bridge-like.p12");
        Process proc = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", "bridge", "-keyalg", "RSA",
                "-keysize", "2048", "-validity", "2", "-dname", "CN=127.0.0.1, O=Fake Bridge", "-ext", "SAN=IP:127.0.0.1",
                "-keystore", ks.toString(), "-storetype", "PKCS12", "-storepass", "changeit", "-keypass", "changeit",
                "-noprompt").redirectErrorStream(true).start();
        try (InputStream in = proc.getInputStream()) {
            in.readAllBytes();
        }
        if (!proc.waitFor(60, TimeUnit.SECONDS) || proc.exitValue() != 0 || !Files.exists(ks)) return null;
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(ks)) {
            store.load(in, "changeit".toCharArray());
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(store, "changeit".toCharArray());
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        return ctx;
    }

    /** IMAP over TLS on one loopback address: greets, answers CAPABILITY, refuses every LOGIN, records what it saw. */
    static final class FakeImap implements AutoCloseable {
        final SSLServerSocket server;
        final List<String> events = new CopyOnWriteArrayList<>();

        FakeImap(SSLContext ctx, InetAddress loopback) throws Exception {
            server = (SSLServerSocket) ctx.getServerSocketFactory().createServerSocket(0, 10, loopback);
            Thread t = new Thread(this::acceptLoop, "fake-imap-" + loopback.getHostAddress());
            t.setDaemon(true);
            t.start();
        }

        int port() {
            return server.getLocalPort();
        }

        private void acceptLoop() {
            while (!server.isClosed()) {
                try {
                    SSLSocket s = (SSLSocket) server.accept();
                    Thread t = new Thread(() -> serve(s), "fake-imap-connection");
                    t.setDaemon(true);
                    t.start();
                } catch (Exception closed) {
                    return;
                }
            }
        }

        private void serve(SSLSocket s) {
            try (s) {
                s.setSoTimeout(20_000);
                try {
                    s.startHandshake();
                } catch (Exception e) {
                    events.add("handshake-failed");
                    return;
                }
                events.add("handshake-ok");
                OutputStream out = s.getOutputStream();
                BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
                send(out, "* OK [CAPABILITY IMAP4rev1] fake server ready");
                for (String line; (line = in.readLine()) != null; ) {
                    String[] parts = line.split(" ", 3);
                    String tag = parts[0];
                    String command = parts.length > 1 ? parts[1].toUpperCase(Locale.ROOT) : "";
                    switch (command) {
                        case "CAPABILITY" -> send(out, "* CAPABILITY IMAP4rev1", tag + " OK done");
                        case "LOGIN" -> {
                            events.add("login");
                            send(out, tag + " NO [AUTHENTICATIONFAILED] the fake server refuses every login");
                        }
                        case "LOGOUT" -> {
                            send(out, "* BYE", tag + " OK bye");
                            return;
                        }
                        default -> send(out, tag + " BAD unknown command");
                    }
                }
            } catch (Exception gone) {
                // the client closed the connection
            }
        }

        private static void send(OutputStream out, String... lines) throws Exception {
            for (String l : lines) out.write((l + "\r\n").getBytes(StandardCharsets.US_ASCII));
            out.flush();
        }

        @Override
        public void close() throws Exception {
            server.close();
        }
    }
}
