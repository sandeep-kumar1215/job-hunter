package com.jobhunter.web;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.model.Job;
import com.jobhunter.security.CurrentUser;
import com.jobhunter.userdata.JobRow;
import com.jobhunter.userdata.UserJobService;

/**
 * CSV downloads (open in Excel / Google Sheets), with the current user's scores, statuses and notes.
 * Cells are escaped so a job title can never run as a formula. The full jobs list is admin-only (SecurityConfig).
 */
@RestController
@RequestMapping("/api/export")
public class ExportController {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneId.of("Asia/Kolkata"));

    private final UserJobService userJobs;
    private final CurrentUser currentUser;

    public ExportController(UserJobService userJobs, CurrentUser currentUser) {
        this.userJobs = userJobs;
        this.currentUser = currentUser;
    }

    @GetMapping("/jobs.csv")
    public ResponseEntity<byte[]> jobsCsv() {
        StringBuilder sb = new StringBuilder("Score,Title,Company,Location,Status,Matches my skills,Skills,Experience,Source,Link,Found,Applied,Notes\n");
        for (JobRow r : userJobs.allRows(currentUser.id())) {
            if (r.hidden()) continue;
            Job j = r.job();
            row(sb, String.valueOf(r.score()), j.getTitle(), j.getCompany(), j.getLocation(), r.status().name(),
                    r.relevant() ? "yes" : "no", r.matchedSkills(), exp(j), j.getSource(), j.getUrl(),
                    date(j.getFirstSeen()), date(r.appliedAt()), r.notes());
        }
        return csv("jobs.csv", sb);
    }

    @GetMapping("/applications.csv")
    public ResponseEntity<byte[]> applicationsCsv() {
        StringBuilder sb = new StringBuilder("Company,Title,Status,Applied,Last change,Location,Link,Notes\n");
        for (JobRow r : userJobs.applications(currentUser.id())) {
            Job j = r.job();
            row(sb, j.getCompany(), j.getTitle(), r.status().name(), date(r.appliedAt()), date(r.statusChangedAt()),
                    j.getLocation(), j.getUrl(), r.notes());
        }
        return csv("applications.csv", sb);
    }

    private static String exp(Job j) {
        if (j.getExpMin() == null) return "";
        return j.getExpMax() == null ? j.getExpMin() + "+ yrs" : j.getExpMin() + "-" + j.getExpMax() + " yrs";
    }

    private static String date(Instant i) {
        return i == null ? "" : DATE.format(i);
    }

    private static void row(StringBuilder sb, String... cells) {
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(cell(cells[i]));
        }
        sb.append('\n');
    }

    /** Quotes every cell; a leading = + - @ (formula) gets an apostrophe so spreadsheets show it as text. */
    static String cell(String v) {
        String s = v == null ? "" : v.replace("\r", " ").replace("\n", " ");
        // also when spaces come first (" =1+1"): some spreadsheets trim them and would then run the formula
        String t = s.stripLeading();
        if ((!s.isEmpty() && s.charAt(0) == '\t') || (!t.isEmpty() && "=+-@".indexOf(t.charAt(0)) >= 0)) s = "'" + s;
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    private static ResponseEntity<byte[]> csv(String name, StringBuilder sb) {
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF}; // so Excel reads ₹ and other characters correctly
        byte[] body = sb.toString().getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[bom.length + body.length];
        System.arraycopy(bom, 0, out, 0, bom.length);
        System.arraycopy(body, 0, out, bom.length, body.length);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(out);
    }
}
