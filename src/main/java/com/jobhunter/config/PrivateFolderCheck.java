package com.jobhunter.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.Ordered;

import com.jobhunter.util.PrivateFolder;
import com.jobhunter.util.SecretKeyFile;

/**
 * Start-up work for your secrets, before anything else runs: makes your private folder (see PrivateFolder), moves the
 * secret key into it from data/ in the app folder (where older versions kept it), lets only your account open the
 * folder, the key and your local.yml, and warns when config/local.yml in the app folder still holds passwords or
 * keys. Two different keys stop the start, so that no saved password is locked away.
 * <p>
 * Only the real start adds it (JobHunterApplication.main), never a test: a test must not move your files.
 */
public class PrivateFolderCheck implements ApplicationListener<ApplicationEnvironmentPreparedEvent>, Ordered {

    private static final Logger log = LoggerFactory.getLogger(PrivateFolderCheck.class);

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;   // after Spring Boot's own listeners: the settings are read, the log file is open
    }

    @Override
    public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
        String variable = System.getenv(SecretKeyFile.KEY_VARIABLE);
        boolean keyInVariable = variable != null && !variable.isBlank();
        check(PrivateFolder.home(), PrivateFolder.oldKeyFile(), PrivateFolder.oldConfigFile(), keyInVariable);
    }

    /** All the start-up work, for the given folders (tests use temporary ones). */
    static void check(Path home, Path oldKeyFile, Path oldConfigFile, boolean keyInVariable) {
        Path keyFile = PrivateFolder.keyFile(home);
        Path configFile = PrivateFolder.configFile(home);
        try {
            if (!PrivateFolder.create(home)) log.warn("{} could not be limited to your account: the drive does not support it", home);
            if (keyInVariable) warnAboutUnusedKey(oldKeyFile);
            else moveOldKey(keyFile, oldKeyFile);
        } catch (IOException e) {
            throw new IllegalStateException("Job Hunter did not start: could not prepare your private folder " + home + " ("
                    + e.getMessage() + ")", e);
        }
        restrict(keyFile);
        restrict(configFile);
        String warning = oldConfigWarning(oldConfigFile, configFile);
        if (warning != null) log.warn(warning);
    }

    private static void moveOldKey(Path keyFile, Path oldKeyFile) throws IOException {
        SecretKeyFile.Move move = SecretKeyFile.moveOldKey(keyFile, oldKeyFile);
        if (move == SecretKeyFile.Move.MOVED) {
            log.info("Moved the secret key from {} to your private folder: {} (only your account can open it)", oldKeyFile, keyFile);
        } else if (move == SecretKeyFile.Move.OLD_COPY_DELETED) {
            log.info("Deleted {}: the same key is already in {}", oldKeyFile, keyFile);
        }
    }

    private static void warnAboutUnusedKey(Path oldKeyFile) {
        if (Files.exists(oldKeyFile)) {
            log.warn("{} is not used because JOBHUNTER_SECRET_KEY is set. Delete it, or keep it outside the app folder.", oldKeyFile);
        }
    }

    private static void restrict(Path file) {
        if (Files.exists(file) && !PrivateFolder.restrictToOwner(file)) {
            log.warn("{} could not be limited to your account: the drive does not support it", file);
        }
    }

    /**
     * The one warning about config/local.yml in the app folder, or null when it holds no password or key. It names
     * the settings, never their values.
     */
    static String oldConfigWarning(Path oldConfigFile, Path configFile) {
        if (oldConfigFile.toAbsolutePath().normalize().equals(configFile.toAbsolutePath().normalize())) return null;
        List<String> names = secretSettings(oldConfigFile);
        if (names.isEmpty()) return null;
        return oldConfigFile + " in the app folder holds passwords or keys (" + String.join(", ", names) + "). Move it to "
                + configFile + ", so that a copy or zip of the app folder never contains them; until then it is still read. "
                + "README: \"Your passwords and keys\".";
    }

    /**
     * The names of the settings in a YAML or properties file that hold a value and are called password, secret, token
     * or key (client-secret, adzuna-app-key, ...), or whose value holds "password=" (a database address with the
     * password in it). Comments, empty values and ${PLACEHOLDERS} do not count.
     */
    static List<String> secretSettings(Path file) {
        List<String> names = new ArrayList<>();
        if (!Files.isRegularFile(file)) return names;
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return names;   // unreadable: then the app cannot read it either
        }
        for (String line : lines) {
            String name = secretSettingName(line);
            if (name != null && !names.contains(name)) names.add(name);
        }
        return names;
    }

    /** "password" for a line like {@code    password: "abc"}; null for comments, other settings and empty values. */
    static String secretSettingName(String line) {
        String text = line.strip();
        if (text.isEmpty() || text.startsWith("#")) return null;
        int split = nameEnd(text);
        if (split <= 0) return null;
        String name = text.substring(0, split).replace("\"", "").replace("'", "").replaceFirst("^-\\s*", "").strip();
        String value = valueOf(text.substring(split + 1));
        if (value.isEmpty() || value.startsWith("${")) return null;
        boolean secretName = name.toLowerCase(Locale.ROOT).matches(".*(password|secret|token|key)");
        return secretName || value.toLowerCase(Locale.ROOT).contains("password=") ? name : null;
    }

    /** Where the setting's name ends: at the first ":" (YAML) or "=" (properties). */
    private static int nameEnd(String text) {
        int colon = text.indexOf(':');
        int equals = text.indexOf('=');
        if (colon < 0) return equals;
        return equals < 0 ? colon : Math.min(colon, equals);
    }

    /** The value without quotes and without a comment at its end. */
    private static String valueOf(String raw) {
        String value = raw.strip();
        if (value.startsWith("#")) return "";
        int comment = value.indexOf(" #");
        if (comment >= 0) value = value.substring(0, comment);
        return value.replace("\"", "").replace("'", "").strip();
    }
}
