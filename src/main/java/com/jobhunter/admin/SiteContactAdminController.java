package com.jobhunter.admin;

import java.util.ArrayList;
import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin → Settings → Contact details: reads and saves the site's contact details (SiteContactService). Under
 * /api/admin/**, so SecurityConfig lets only ADMIN users in, and a save needs the CSRF token like every change.
 * The answer also describes the fields (label, hint, example, limit), so the form in admin.js never repeats them.
 * A refused value gives 400 {"error": "..."} (AdminErrorHandler).
 */
@RestController
@RequestMapping("/api/admin/site-contact")
public class SiteContactAdminController {

    /** The details as saved and the fields of the form, in the order the pages show them. */
    public record ContactForm(SiteContact contact, List<FieldInfo> fields) {}

    /** One box of the form: inputType is the HTML input type (text, email, tel or url). */
    public record FieldInfo(String key, String label, String hint, String example, int maxLength, String inputType) {}

    private final SiteContactService contacts;

    public SiteContactAdminController(SiteContactService contacts) {
        this.contacts = contacts;
    }

    @GetMapping
    public ContactForm get() {
        return formWith(contacts.current());
    }

    /** Replaces all the details (an empty field is removed); the footer of every page shows them at once. */
    @PutMapping
    public ContactForm update(@RequestBody SiteContact typed) {
        return formWith(contacts.change(typed));
    }

    private static ContactForm formWith(SiteContact contact) {
        List<FieldInfo> fields = new ArrayList<>();
        for (SiteContactField field : SiteContactField.values()) {
            fields.add(new FieldInfo(field.key(), field.label(), field.hint(), field.example(), field.maxLength(),
                    field.kind().inputType()));
        }
        return new ContactForm(contact, fields);
    }
}
