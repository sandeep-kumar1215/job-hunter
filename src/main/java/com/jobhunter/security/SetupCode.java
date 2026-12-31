package com.jobhunter.security;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.jobhunter.util.PrivateFolder;

/**
 * The one-time setup code of an app that other machines can reach (an online server). Before the first admin exists,
 * the setup page creates an admin for whoever opens it first: on a laptop that only answers itself that is the owner;
 * on a server a stranger or a scanning bot could get there first. So there, the page also asks for a random code that
 * only the server's owner can see: it is written to the server's log and to setup-code.txt in the private folder.
 * <p>
 * Required (mode "auto", the default) when server.address is not a loopback address (127.0.0.1, ::1, localhost);
 * jobhunter.setup-code=on / off decides by hand. The file is deleted once the admin exists.
 */
@Component
public class SetupCode {

    private static final Logger log = LoggerFactory.getLogger(SetupCode.class);

    /** Letters and digits that cannot be mixed up when read from a log (no 0/O, 1/I/L). */
    private static final String ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    /** 4 groups of 4: about 79 bits, far beyond guessing. */
    private static final int GROUPS = 4;
    private static final int GROUP_LENGTH = 4;
    static final String FILE_NAME = "setup-code.txt";

    private final AppUserService users;
    private final boolean required;
    private final SecureRandom random = new SecureRandom();
    private volatile String code;

    public SetupCode(AppUserService users, @Value("${jobhunter.setup-code:auto}") String mode,
                     @Value("${server.address:}") String serverAddress) {
        this.users = users;
        this.required = isRequired(mode, serverAddress);
    }

    /** "on" or "off" by hand; "auto": only when the app answers other machines (server.address not loopback). */
    static boolean isRequired(String mode, String serverAddress) {
        String chosen = mode == null ? "auto" : mode.trim().toLowerCase(Locale.ROOT);
        if (chosen.equals("on") || chosen.equals("true")) return true;
        if (chosen.equals("off") || chosen.equals("false")) return false;
        return !isLoopback(serverAddress);
    }

    private static boolean isLoopback(String address) {
        if (address == null || address.isBlank()) return false;     // no address: Tomcat answers on every interface
        try {
            return InetAddress.getByName(address.trim()).isLoopbackAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }

    /** Whether the setup page must ask for the code (GET /api/auth/options tells the page). */
    public boolean required() {
        return required && !users.isSetupDone();
    }

    /** At the start of an app without an admin: makes the code and tells the owner where to find it. */
    @EventListener(ApplicationReadyEvent.class)
    public void makeWhenNeeded() {
        if (!required()) return;
        code = newCode();
        Path file = PrivateFolder.home().resolve(FILE_NAME);
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, code + System.lineSeparator(), StandardCharsets.UTF_8);
            PrivateFolder.restrictToOwner(file);
        } catch (IOException e) {
            log.warn("Setup code: could not write {} ({}); it is only in this log", file, e.getMessage());
        }
        log.warn("FIRST START: no admin yet. Open /setup and enter the setup code {} (also in {}). Nobody can create the"
                + " admin without it.", code, file);
    }

    /** True when the typed code is the one made at the start (case and spaces ignored; compared in constant time). */
    public boolean matches(String typed) {
        String expected = code;
        if (expected == null || typed == null) return false;
        String cleaned = typed.trim().toUpperCase(Locale.ROOT).replace(" ", "").replace("-", "");
        return MessageDigest.isEqual(expected.replace("-", "").getBytes(StandardCharsets.UTF_8),
                cleaned.getBytes(StandardCharsets.UTF_8));
    }

    /** After the admin exists: the code is of no use any more, its file goes. */
    public void used() {
        code = null;
        try {
            Files.deleteIfExists(PrivateFolder.home().resolve(FILE_NAME));
        } catch (IOException e) {
            log.warn("Setup code: could not delete {} ({}); delete it by hand", FILE_NAME, e.getMessage());
        }
    }

    private String newCode() {
        StringBuilder text = new StringBuilder();
        for (int g = 0; g < GROUPS; g++) {
            if (g > 0) text.append('-');
            for (int i = 0; i < GROUP_LENGTH; i++) text.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return text.toString();
    }
}
