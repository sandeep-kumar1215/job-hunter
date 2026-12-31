package com.jobhunter.admin;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.model.AppSetting;
import com.jobhunter.repo.AppSettingRepository;
import com.jobhunter.service.SettingsStore;

/**
 * The site's contact details: how visitors reach the admin (e-mail, phone, WhatsApp, LinkedIn, Instagram, X, GitHub,
 * YouTube, a website, plus a name and a short "about" line). The admin edits them in Admin → Settings; the footer of
 * every page, the sign-in pages and /contact show the filled ones. Saved as one AppSetting per field
 * ("site.contact.email", ...); an empty field is not saved and not shown.
 * Every value is checked before it is saved, so no page ever links somewhere the admin did not mean: links are
 * https only and on the field's own website (a LinkedIn link on linkedin.com). Stored values are checked again when
 * they are read, so one edited by hand in the database cannot slip through either.
 * The footer needs the details on every page, so the visitors' view is kept for a minute (a save replaces it at once).
 */
@Service
public class SiteContactService {

    /** How long the visitors' view is reused before it is read again; a save replaces it at once. */
    static final Duration VIEW_KEPT_FOR = Duration.ofMinutes(1);
    private static final String HTTPS = "https://";
    private static final String WHATSAPP_CHAT = "https://wa.me/";
    /** A practical e-mail shape; no characters that would change a mailto: link (?, &, %, spaces, quotes). */
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._+-]+@[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,}");
    /** Digits with spaces, dashes, dots or brackets between them and an optional + in front: "+91 98765-43210". */
    private static final Pattern PHONE = Pattern.compile("\\+?[0-9 ().-]+");
    private static final Pattern NOT_A_DIGIT = Pattern.compile("[^0-9]");
    private static final Pattern CONTROL_CHARACTERS = Pattern.compile("\\p{Cntrl}");
    private static final Pattern SPACES = Pattern.compile("\\s+");
    private static final int MIN_PHONE_DIGITS = 6;
    /** The longest international phone number (ITU E.164). */
    private static final int MAX_PHONE_DIGITS = 15;

    /** The visitors' view and when it was read. */
    private record KeptView(SiteContactView view, Instant readAt) {}

    private final AppSettingRepository settingRepo;
    private final SettingsStore settings;
    private volatile KeptView keptView;

    public SiteContactService(AppSettingRepository settingRepo, SettingsStore settings) {
        this.settingRepo = settingRepo;
        this.settings = settings;
    }

    // ------------------------------------------------------------------ reading

    /** The details as saved, every field (null = empty), for the admin's form. One database query. */
    public SiteContact current() {
        Map<String, String> stored = new HashMap<>();
        for (AppSetting setting : settingRepo.findAllById(settingNames())) stored.put(setting.getName(), setting.getValue());
        Map<SiteContactField, String> values = new EnumMap<>(SiteContactField.class);
        for (SiteContactField field : SiteContactField.values()) {
            values.put(field, checkedOrNull(field, stored.get(field.settingName())));
        }
        return SiteContact.of(values);
    }

    /** What visitors see: the filled fields only, each with its link. Read again at most once a minute. */
    public SiteContactView publicView() {
        KeptView kept = keptView;
        if (kept != null && kept.readAt().plus(VIEW_KEPT_FOR).isAfter(Instant.now())) return kept.view();
        SiteContactView view = viewOf(current());
        keptView = new KeptView(view, Instant.now());
        return view;
    }

    /**
     * Like publicView, but never fails: a page must show even when the details cannot be read, above all an error
     * page that may be there because the database is down. The footer then simply has no contact part.
     */
    public SiteContactView publicViewOrNone() {
        try {
            return publicView();
        } catch (RuntimeException e) {
            return SiteContactView.NONE;
        }
    }

    // ------------------------------------------------------------------ changing

    /**
     * Replaces all the details: a field left out or empty is removed. Checks every field first and saves only when
     * all are right; the message names the field and says what to type instead.
     */
    @Transactional
    public SiteContact change(SiteContact typed) {
        SiteContact contact = typed == null ? SiteContact.NONE : typed;
        Map<SiteContactField, String> clean = new EnumMap<>(SiteContactField.class);
        for (SiteContactField field : SiteContactField.values()) clean.put(field, checked(field, contact.valueOf(field)));
        for (SiteContactField field : SiteContactField.values()) settings.set(field.settingName(), clean.get(field));
        SiteContact saved = SiteContact.of(clean);
        keptView = new KeptView(viewOf(saved), Instant.now());
        return saved;
    }

    // ------------------------------------------------------------------ the checks

    /** The value tidied up (no control characters, single spaces), null when empty; IllegalArgumentException when it breaks a rule. */
    static String checked(SiteContactField field, String typed) {
        String value = tidy(typed);
        if (value.isEmpty()) return null;
        if (value.length() > field.maxLength()) {
            throw new IllegalArgumentException(field.label() + " is too long: at most " + field.maxLength() + " characters");
        }
        switch (field.kind()) {
            case TEXT -> { }
            case EMAIL -> requireEmail(field, value);
            case PHONE -> requirePhone(field, value);
            case WHATSAPP -> requireWhatsApp(field, value);
            case LINK -> requireLink(field, value);
        }
        // "HTTPS://..." is kept as "https://...", so every page sees a link it opens in a new tab
        return field.isLink() ? HTTPS + value.substring(HTTPS.length()) : value;
    }

    private static String tidy(String typed) {
        if (typed == null) return "";
        String noControls = CONTROL_CHARACTERS.matcher(typed).replaceAll(" ");
        return SPACES.matcher(noControls.trim()).replaceAll(" ");
    }

    private static void requireEmail(SiteContactField field, String value) {
        if (!EMAIL.matcher(value).matches()) {
            throw new IllegalArgumentException(field.label() + ": type an address like " + field.example());
        }
    }

    private static void requirePhone(SiteContactField field, String value) {
        int digits = digitsOf(value).length();
        if (!PHONE.matcher(value).matches() || digits < MIN_PHONE_DIGITS || digits > MAX_PHONE_DIGITS) {
            throw new IllegalArgumentException(field.label() + ": use " + MIN_PHONE_DIGITS + " to " + MAX_PHONE_DIGITS
                    + " digits, with spaces or dashes if you like and an optional + in front, for example " + field.example());
        }
    }

    /** A WhatsApp link needs the full international number, so the + and the country code are required. */
    private static void requireWhatsApp(SiteContactField field, String value) {
        requirePhone(field, value);
        if (!value.startsWith("+")) {
            throw new IllegalArgumentException(field.label() + ": start with + and the country code, for example "
                    + field.example() + ", so the WhatsApp link opens the right chat");
        }
    }

    /** A full https:// address, without a user name in it, on one of the field's websites. */
    private static void requireLink(SiteContactField field, String value) {
        URI address = parsedOrNull(value);
        boolean isHttps = value.regionMatches(true, 0, HTTPS, 0, HTTPS.length()) && address != null
                && address.getHost() != null && address.getRawUserInfo() == null;
        if (!isHttps) {
            throw new IllegalArgumentException(field.label() + ": type the full address starting with https://, for example "
                    + field.example());
        }
        if (!field.allowsHost(address.getHost())) {
            throw new IllegalArgumentException(field.label() + ": the link must be on " + String.join(" or ", field.hosts())
                    + ", for example " + field.example());
        }
    }

    private static URI parsedOrNull(String value) {
        try {
            return new URI(value);
        } catch (URISyntaxException e) {
            return null;
        }
    }

    /** A value edited by hand in the database that breaks a rule counts as empty: it is never shown. */
    private static String checkedOrNull(SiteContactField field, String stored) {
        try {
            return checked(field, stored);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ what visitors see

    static SiteContactView viewOf(SiteContact contact) {
        List<SiteContactView.Link> links = new ArrayList<>();
        for (SiteContactField field : SiteContactField.values()) {
            String value = contact.valueOf(field);
            if (value == null || field.kind() == SiteContactField.Kind.TEXT) continue;
            links.add(new SiteContactView.Link(field.key(), field.label(), shownText(field, value), hrefOf(field, value),
                    field.isLink()));
        }
        return new SiteContactView(contact.name(), contact.about(), List.copyOf(links));
    }

    /** The address a link opens: mailto:, tel:, a WhatsApp chat or the checked https:// address itself. */
    static String hrefOf(SiteContactField field, String value) {
        return switch (field.kind()) {
            case EMAIL -> "mailto:" + value;
            case PHONE -> "tel:" + (value.startsWith("+") ? "+" : "") + digitsOf(value);
            case WHATSAPP -> WHATSAPP_CHAT + digitsOf(value);
            case LINK -> value;
            case TEXT -> throw new IllegalArgumentException(field.label() + " is not a link");
        };
    }

    /** A link without "https://", "www." and the last "/": "linkedin.com/in/priya". Other values as typed. */
    private static String shownText(SiteContactField field, String value) {
        if (!field.isLink()) return value;
        String text = value.substring(HTTPS.length());
        if (text.regionMatches(true, 0, "www.", 0, "www.".length())) text = text.substring("www.".length());
        return text.endsWith("/") ? text.substring(0, text.length() - 1) : text;
    }

    private static String digitsOf(String value) {
        return NOT_A_DIGIT.matcher(value).replaceAll("");
    }

    private static List<String> settingNames() {
        List<String> names = new ArrayList<>();
        for (SiteContactField field : SiteContactField.values()) names.add(field.settingName());
        return names;
    }
}
