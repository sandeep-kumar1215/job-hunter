package com.jobhunter.contacts;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.model.Job;
import com.jobhunter.model.JobStatus;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.search.PageResult;
import com.jobhunter.security.CurrentUser;

/**
 * The logged-in user's own HR contacts: list, add, change, delete, export, and "suggest for the HR directory".
 * Everything works on the current user's contacts only (another user's contact id gives 404); the admin may read
 * another user's list or export with ?userId= ("view as"). Errors: ContactsErrorHandler.
 */
@RestController
@RequestMapping("/api/contacts")
public class ContactsController {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneId.of("Asia/Kolkata"));

    public record ContactView(Long id, String name, String role, String company, String email, String phone,
                              String linkedinUrl, String notes, String status, String source, String sourceDetail,
                              Long jobId, String jobTitle, String jobUrl, String jobStatus, Instant createdAt,
                              Instant updatedAt, Instant lastContactedAt, String nextFollowUp, String mailtoUrl,
                              String telUrl, String whatsappUrl, String visibility) {}

    private final ContactService service;
    private final HrDirectoryService directory;
    private final JobRepository jobs;
    private final CurrentUser currentUser;

    public ContactsController(ContactService service, HrDirectoryService directory, JobRepository jobs,
                              CurrentUser currentUser) {
        this.service = service;
        this.directory = directory;
        this.jobs = jobs;
        this.currentUser = currentUser;
    }

    /**
     * One page of the user's contacts matching the filters, due follow-ups first, then the newest.
     * "total" counts every contact the filters find; "due" and "companies" cover all of the user's contacts.
     */
    @GetMapping
    @Transactional(readOnly = true)
    public Map<String, Object> list(@RequestParam(required = false) String q,
                                    @RequestParam(required = false) String company,
                                    @RequestParam(required = false) Long jobId,
                                    @RequestParam(required = false) String status,
                                    @RequestParam(defaultValue = "false") boolean due,
                                    @RequestParam(required = false) Long userId,
                                    @RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "" + PageResult.DEFAULT_SIZE) int size) {
        Long owner = currentUser.viewUserId(userId);
        List<Contact> found = service.search(owner, q, company, jobId, status, due);
        PageResult<Contact> shown = PageResult.ofList(found, page, size);
        // Views (job title, link, status) only for this page's contacts
        Map<String, Object> out = shown.withItems(views(owner, shown.items())).toMap();
        out.put("due", service.countDue(owner));
        out.put("companies", service.companyNames(owner));
        return out;
    }

    @PostMapping
    @Transactional
    public ContactView create(@RequestBody(required = false) Map<String, Object> body) {
        Long me = currentUser.id();
        return views(me, List.of(service.create(me, body))).get(0);
    }

    @PatchMapping("/{id}")
    @Transactional
    public ResponseEntity<ContactView> update(@PathVariable Long id, @RequestBody(required = false) Map<String, Object> body) {
        Long me = currentUser.id();
        return viewOrNotFound(me, service.update(me, id, body));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Map<String, Object>> delete(@PathVariable Long id) {
        if (!service.delete(currentUser.id(), id)) return ResponseEntity.notFound().build();
        return ResponseEntity.ok(Map.of("deleted", true));
    }

    /** "Suggest for the HR directory": the admin then approves (PUBLIC) or rejects (PRIVATE) it. */
    @PostMapping("/{id}/suggest")
    @Transactional
    public ResponseEntity<ContactView> suggest(@PathVariable Long id) {
        Long me = currentUser.id();
        return viewOrNotFound(me, directory.suggest(me, id));
    }

    /** The user's contacts as CSV (UTF-8 with BOM for Excel); cells escaped so nothing can run as a formula. */
    @GetMapping("/export.csv")
    @Transactional(readOnly = true)
    public ResponseEntity<byte[]> exportCsv(@RequestParam(required = false) Long userId) {
        Long owner = currentUser.viewUserId(userId);
        List<ContactView> all = views(owner, service.all(owner));
        StringBuilder sb = new StringBuilder("Name,Role,Company,E-mail,Phone,LinkedIn,Status,Next follow-up,Last contacted,"
                + "Job,Job link,Source,Source detail,Notes,Added\n");
        for (ContactView v : all) {
            row(sb, v.name(), v.role(), v.company(), v.email(), v.phone(), v.linkedinUrl(), v.status(), v.nextFollowUp(),
                    date(v.lastContactedAt()), v.jobTitle(), v.jobUrl(), v.source(), v.sourceDetail(), v.notes(), date(v.createdAt()));
        }
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        byte[] body = sb.toString().getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[bom.length + body.length];
        System.arraycopy(bom, 0, out, 0, bom.length);
        System.arraycopy(body, 0, out, bom.length, body.length);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"contacts.csv\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(out);
    }

    private ResponseEntity<ContactView> viewOrNotFound(Long viewerId, Optional<Contact> contact) {
        if (contact.isEmpty()) return ResponseEntity.notFound().build();
        return ResponseEntity.ok(views(viewerId, List.of(contact.get())).get(0));
    }

    /** Views with their job's title and link, and the viewer's own status of that job (one query each for all the jobs). */
    List<ContactView> views(Long viewerId, List<Contact> list) {
        Set<Long> jobIds = new HashSet<>();
        for (Contact c : list) if (c.getJobId() != null) jobIds.add(c.getJobId());
        Map<Long, Job> jobsById = new HashMap<>();
        if (!jobIds.isEmpty()) for (Job j : jobs.findAllById(jobIds)) jobsById.put(j.getId(), j);
        Map<Long, JobStatus> statuses = service.jobStatuses(viewerId, jobsById.keySet());
        return list.stream().map(c -> view(c, jobsById.get(c.getJobId()), statuses.get(c.getJobId()))).toList();
    }

    private static ContactView view(Contact c, Job job, JobStatus jobStatus) {
        return new ContactView(c.getId(), c.getName(), c.getRole(), c.getCompany(), c.getEmail(), c.getPhone(),
                c.getLinkedinUrl(), c.getNotes(), c.getStatus(), c.getSource(), c.getSourceDetail(), c.getJobId(),
                job == null ? null : job.getTitle(), job == null ? null : job.getUrl(),
                job == null || jobStatus == null ? null : jobStatus.name(),
                c.getCreatedAt(), c.getUpdatedAt(), c.getLastContactedAt(),
                c.getNextFollowUp() == null ? null : c.getNextFollowUp().toString(),
                c.getEmail() == null ? null : "mailto:" + c.getEmail(),
                ContactFormat.telUrl(c.getPhone()), ContactFormat.whatsappUrl(c.getPhone()),
                c.getVisibility() == null ? ContactVisibility.PRIVATE.name() : c.getVisibility().name());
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

    /**
     * As ExportController.cell: every cell quoted; a leading = + - @ or tab gets an apostrophe. Also when spaces or a
     * line break come first (" =1+1", "\r=1+1"): some spreadsheets trim them and would then run the formula.
     */
    static String cell(String v) {
        String s = v == null ? "" : v.replace("\r", " ").replace("\n", " ");
        String t = s.stripLeading();
        if ((!s.isEmpty() && s.charAt(0) == '\t') || (!t.isEmpty() && "=+-@".indexOf(t.charAt(0)) >= 0)) s = "'" + s;
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }
}
