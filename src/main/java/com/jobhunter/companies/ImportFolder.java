package com.jobhunter.companies;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import com.jobhunter.research.XlsxReader;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserService;
import com.jobhunter.util.Text;

/**
 * The import folder, data/imports in the app folder (jobhunter.imports.folder chooses another one; empty turns it
 * off): every .xlsx or .csv file put there is imported ONCE, at the next start of the app, with the same import as
 * Admin → Companies → Import (CompanyImportService: new companies added, known ones completed, HR contacts SUGGESTED
 * for the first admin's review, and the rows an earlier file brought and this one has not are kept).
 * <p>
 * A file that was imported is renamed to "name.imported-2026-12-28", one that could not be to "name.failed-2026-12-28"
 * (the reason is in the log and in Earlier imports), so no file is read twice. The history names the admin "start-up
 * import". It runs at start-up after the company files are loaded and before the start-up refresh, so that refresh's
 * discovery already looks at the new companies. Nothing of the file leaves this PC.
 */
@Component
public class ImportFolder {

    private static final Logger log = LoggerFactory.getLogger(ImportFolder.class);

    /** The admin's name in the history of imports. */
    static final String ADMIN_NAME = "start-up import";
    static final String IMPORTED = ".imported-";
    static final String FAILED = ".failed-";
    /** After CompanyDiscovery's start-up step (4), before the start-up refresh (RefreshService, 10). */
    static final int STARTUP_ORDER = 5;
    private static final List<String> FILE_TYPES = List.of(".xlsx", ".csv");
    /** The lock file Excel keeps next to an open workbook: "~$India-Tech-Hiring.xlsx". */
    private static final String EXCEL_LOCK_FILE = "~$";
    /** "name.imported-2026-12-28-2" when the same name was imported earlier that day. */
    private static final int MAX_SAME_DAY = 100;

    /**
     * What happened to one file. renamedTo: its new name (null when it could not be renamed); problem: why it was not
     * imported (null when it was).
     */
    public record FileResult(String file, boolean imported, String renamedTo, String problem, int companiesAdded,
                             int companiesUpdated, int contactsAdded) {}

    /** For Admin → Companies: the folder (absolute), whether it is on, and the files waiting for the next start. */
    public record FolderView(String folder, boolean on, List<String> waiting) {}

    private final Path folder;
    private final CompanyImportService importer;
    private final AppUserService users;
    private Clock clock = Clock.systemDefaultZone();

    public ImportFolder(@Value("${jobhunter.imports.folder:data/imports}") String folder, CompanyImportService importer,
                        AppUserService users) {
        this.folder = Text.blank(folder) ? null : Path.of(folder.strip()).toAbsolutePath().normalize();
        this.importer = importer;
        this.users = users;
    }

    /** Tests set a fixed date. */
    void setClock(Clock clock) {
        this.clock = clock;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Order(STARTUP_ORDER)
    public void onStartup() {
        if (folder == null) return;
        try {
            Files.createDirectories(folder);     // so the admin finds it
        } catch (IOException e) {
            log.warn("Import folder {} could not be made: {}", folder, e.toString());
            return;
        }
        importWaitingFiles();
    }

    /**
     * Imports every waiting file, one after the other, by name. Nothing while the app has no admin account yet (the
     * HR contacts need an owner): the files then wait for the next start after the first setup.
     */
    public synchronized List<FileResult> importWaitingFiles() {
        List<Path> files = waitingFiles();
        if (files.isEmpty()) return List.of();
        AppUser admin = users.admin();
        if (admin == null) {
            log.warn("Import folder: {} file(s) wait in {}, but Job Hunter has no admin account yet: they are imported at "
                    + "the next start after the first setup", files.size(), folder);
            return List.of();
        }
        List<FileResult> results = new ArrayList<>();
        for (Path file : files) results.add(importOne(file, admin));
        return results;
    }

    /** The .xlsx and .csv files in the folder (not in its subfolders), by name; Excel's lock files are left out. */
    List<Path> waitingFiles() {
        List<Path> files = new ArrayList<>();
        if (folder == null || !Files.isDirectory(folder)) return files;
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(folder)) {
            for (Path entry : entries) {
                if (Files.isRegularFile(entry) && isCompaniesFile(entry.getFileName().toString())) files.add(entry);
            }
        } catch (IOException e) {
            log.warn("Import folder {} could not be read: {}", folder, e.toString());
        }
        files.sort((a, b) -> a.getFileName().toString().compareToIgnoreCase(b.getFileName().toString()));
        return files;
    }

    static boolean isCompaniesFile(String name) {
        if (name.startsWith(EXCEL_LOCK_FILE)) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        for (String type : FILE_TYPES) {
            if (lower.endsWith(type)) return true;
        }
        return false;
    }

    /** Imports one file and renames it: .imported-date when it worked, .failed-date (reason in the history) when not. */
    private FileResult importOne(Path file, AppUser admin) {
        String name = file.getFileName().toString();
        CompanyImportService.Upload upload = new CompanyImportService.Upload(name, admin.getId(), ADMIN_NAME);
        try {
            byte[] bytes = read(file);
            CompanyImportService.ImportResult done = importer.importFile(bytes, upload, false,
                    CompanyImportService.Choices.KEEP_ALL);
            String renamed = rename(file, IMPORTED);
            log.info("Import folder: {} imported ({} new companies, {} updated, {} new HR contacts for your review); renamed "
                    + "to {}", name, done.companies().added(), done.companies().updated(), done.contacts().added(), renamed);
            return new FileResult(name, true, renamed, null, done.companies().added(), done.companies().updated(),
                    done.contacts().added());
        } catch (IOException | RuntimeException e) {
            String reason = reason(e);
            log.warn("Import folder: {} could not be imported: {}", name, reason);
            noteFailure(upload, reason);
            return new FileResult(name, false, rename(file, FAILED), reason, 0, 0, 0);
        }
    }

    private static byte[] read(Path file) throws IOException {
        if (Files.size(file) > XlsxReader.MAX_FILE) throw new IllegalArgumentException("The file is larger than 25 MB");
        byte[] bytes = Files.readAllBytes(file);
        if (bytes.length == 0) throw new IllegalArgumentException("The file is empty");
        return bytes;
    }

    /** The import's own message ("... no "Company" column ..."), else the kind of error; as long as the history keeps. */
    private static String reason(Exception e) {
        return Text.cut(Text.firstNonBlank(e.getMessage(), e.getClass().getSimpleName()), CompanyImportService.MAX_FAILURE);
    }

    private void noteFailure(CompanyImportService.Upload upload, String reason) {
        try {
            importer.rememberFailure(upload, reason);
        } catch (RuntimeException e) {
            log.warn("Import folder: the failure could not be noted in the history: {}", e.toString());
        }
    }

    /**
     * Renames the file to "name.imported-2026-12-28" (or .failed-), with "-2", "-3", ... when that name is taken.
     *
     * @return the new name; null when the file could not be renamed (open in Excel?): it is then read again next start
     */
    private String rename(Path file, String mark) {
        String base = file.getFileName() + mark + LocalDate.now(clock);
        for (int i = 1; i <= MAX_SAME_DAY; i++) {
            Path target = file.resolveSibling(i == 1 ? base : base + "-" + i);
            if (Files.exists(target)) continue;
            try {
                Files.move(file, target);
                return target.getFileName().toString();
            } catch (IOException e) {
                log.warn("Import folder: {} could not be renamed (is it open in Excel?): {}", file.getFileName(), e.toString());
                return null;
            }
        }
        log.warn("Import folder: {} could not be renamed: too many files of the same name today", file.getFileName());
        return null;
    }

    /** The folder for Admin → Companies, with the files waiting for the next start. */
    public FolderView view() {
        List<String> waiting = new ArrayList<>();
        for (Path file : waitingFiles()) waiting.add(file.getFileName().toString());
        return new FolderView(folder == null ? null : folder.toString(), folder != null, waiting);
    }
}
