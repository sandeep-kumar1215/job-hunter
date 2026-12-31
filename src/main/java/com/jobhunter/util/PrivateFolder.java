package com.jobhunter.util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.List;

/**
 * Your private folder: the place for what must never be shared, i.e. the key that unlocks your saved passwords
 * (secret.key) and your own settings with the database password and API keys (local.yml). It lies outside the app
 * folder, so copying or zipping the app folder never takes a secret along, and only your own account may open it.
 * <p>
 * The environment variable JOBHUNTER_HOME (or -Djobhunter.home=...) chooses the folder; the default is .jobhunter in
 * your user folder (C:\Users\you\.jobhunter). This class is the only place that knows these paths, also the old ones
 * inside the app folder that older versions used.
 */
public final class PrivateFolder {

    public static final String HOME_PROPERTY = "jobhunter.home";
    public static final String HOME_VARIABLE = "JOBHUNTER_HOME";
    static final String DEFAULT_FOLDER_NAME = ".jobhunter";
    static final String KEY_FILE_NAME = "secret.key";
    static final String CONFIG_FILE_NAME = "local.yml";

    /** Where older versions kept the key and the settings: inside the app folder (the folder the app runs in). */
    private static final Path OLD_KEY_FILE = Path.of("data", KEY_FILE_NAME);
    private static final Path OLD_CONFIG_FILE = Path.of("config", CONFIG_FILE_NAME);

    private static final String OWNER_ONLY_FOLDER = "rwx------";
    private static final String OWNER_ONLY_FILE = "rw-------";

    private PrivateFolder() {}

    /** The private folder: -Djobhunter.home, else JOBHUNTER_HOME, else .jobhunter in your user folder. */
    public static Path home() {
        return home(System.getProperty(HOME_PROPERTY), System.getenv(HOME_VARIABLE), System.getProperty("user.home"));
    }

    static Path home(String property, String variable, String userHome) {
        if (property != null && !property.isBlank()) return Path.of(property.trim()).toAbsolutePath().normalize();
        if (variable != null && !variable.isBlank()) return Path.of(variable.trim()).toAbsolutePath().normalize();
        return Path.of(userHome, DEFAULT_FOLDER_NAME).toAbsolutePath().normalize();
    }

    /** The key that SecretBox encrypts saved passwords with. */
    public static Path keyFile() {
        return keyFile(home());
    }

    public static Path keyFile(Path home) {
        return home.resolve(KEY_FILE_NAME);
    }

    /** Your settings with passwords and keys; Spring reads it at start-up (spring.config.import in application.yml). */
    public static Path configFile() {
        return configFile(home());
    }

    public static Path configFile(Path home) {
        return home.resolve(CONFIG_FILE_NAME);
    }

    /** The app folder: the folder the app runs in (start-job-hunter.bat starts it there). */
    public static Path appFolder() {
        return Path.of("").toAbsolutePath();
    }

    /** data/secret.key in the app folder, where older versions kept the key. */
    public static Path oldKeyFile() {
        return OLD_KEY_FILE.toAbsolutePath();
    }

    /** config/local.yml in the app folder, where older versions kept the settings. Still read, but warned about. */
    public static Path oldConfigFile() {
        return OLD_CONFIG_FILE.toAbsolutePath();
    }

    /**
     * Creates the folder when it is missing and lets only you open it.
     *
     * @return false when the drive cannot limit who may open it (the folder exists all the same)
     */
    public static boolean create(Path folder) throws IOException {
        Files.createDirectories(folder);
        return restrictToOwner(folder);
    }

    /**
     * Lets only the owner (you: the app made the file or folder) read or change it. Windows: a single access rule,
     * full control for the owner, which files made inside a folder take over. Linux / macOS: rw------- for a file,
     * rwx------ for a folder.
     *
     * @return false when the drive does not support it (e.g. a FAT32 USB stick); nothing is changed then
     */
    public static boolean restrictToOwner(Path path) {
        boolean folder = Files.isDirectory(path);
        try {
            AclFileAttributeView acl = Files.getFileAttributeView(path, AclFileAttributeView.class);
            if (acl != null) {
                acl.setAcl(List.of(ownerOnly(acl.getOwner(), folder)));
                return true;
            }
            PosixFileAttributeView posix = Files.getFileAttributeView(path, PosixFileAttributeView.class);
            if (posix == null) return false;
            posix.setPermissions(PosixFilePermissions.fromString(folder ? OWNER_ONLY_FOLDER : OWNER_ONLY_FILE));
            return true;
        } catch (IOException | UnsupportedOperationException e) {
            return false;
        }
    }

    private static AclEntry ownerOnly(UserPrincipal owner, boolean folder) {
        AclEntry.Builder entry = AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(owner)
                .setPermissions(EnumSet.allOf(AclEntryPermission.class));
        if (folder) entry.setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT);
        return entry.build();
    }
}
