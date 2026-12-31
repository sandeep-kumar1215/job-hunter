package com.jobhunter.contacts;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Normalises what you type (or what a post / e-mail contains) for contacts: phone numbers, e-mail addresses and
 * LinkedIn profile links. Every method returns null for anything that is not a usable value; nothing is looked up.
 */
public final class ContactFormat {

    private ContactFormat() {}

    // ------------------------------------------------------------------ phone

    /** Only these characters may appear in a phone number (besides a leading "tel:"). */
    private static final Pattern PHONE_CHARS = Pattern.compile("[+0-9()\\-.\\s\\u00A0]+");

    /**
     * "+91 98765 43210", "098765-43210", "9876543210", "0091 9876543210" -> "+919876543210";
     * "+91-80-4123-4567" (landline with STD code) -> "+918041234567"; "+1 (415) 555-0100" -> "+14155550100";
     * 10-15 digits without a country code that is not an Indian number -> the digits as typed.
     * Null for anything else: letters, commas, years ("2025-2026"), dates, salaries, too few or too many digits.
     */
    public static String normalizePhone(String raw) {
        if (raw == null) return null;
        String s = raw.strip();
        if (s.regionMatches(true, 0, "tel:", 0, 4)) s = s.substring(4).strip();
        if (s.isEmpty() || s.length() > 40 || !PHONE_CHARS.matcher(s).matches()) return null;
        s = s.replace("(0)", "");                       // "+44 (0)20 ..." : the trunk 0 is not dialled from abroad
        String t = s.replaceAll("[()\\-.\\s\\u00A0]", "");
        if (t.startsWith("00")) t = "+" + t.substring(2); // 0091 ... = +91 ...
        if (!t.matches("\\+?\\d+")) return null;          // a "+" only at the start
        boolean plus = t.startsWith("+");
        String d = plus ? t.substring(1) : t;
        if (d.length() > 15 || d.chars().allMatch(c -> c == '0')) return null;
        if (plus) {
            if (d.startsWith("91")) {
                String national = d.substring(2);
                if (national.startsWith("0")) national = national.substring(1);
                return national.length() == 10 && national.charAt(0) != '0' ? "+91" + national : null;
            }
            return d.length() >= 7 && d.charAt(0) != '0' ? "+" + d : null;
        }
        // No country code: Indian forms first
        if (d.length() == 10 && d.charAt(0) >= '6') return "+91" + d;                            // 98765 43210
        if (d.length() == 11 && d.charAt(0) == '0' && d.charAt(1) != '0') return "+91" + d.substring(1); // 098765 43210, 080 4123 4567
        if (d.length() == 12 && d.startsWith("91") && d.charAt(2) >= '6') return "+" + d;        // 91 98765 43210
        // Anything else needs at least 10 digits (shorter ones are years, dates, amounts or numbers without area code)
        return d.length() >= 10 && d.charAt(0) != '0' && d.charAt(0) != '1' ? d : null;
    }

    /** "https://wa.me/919876543210", or null when the number has no country code (WhatsApp needs one). */
    public static String whatsappUrl(String phone) {
        String n = normalizePhone(phone);
        return n == null || !n.startsWith("+") ? null : "https://wa.me/" + n.substring(1);
    }

    /** "tel:+919876543210" ("tel:" + the digits when no country code is known), or null. */
    public static String telUrl(String phone) {
        String n = normalizePhone(phone);
        return n == null ? null : "tel:" + n;
    }

    // ------------------------------------------------------------------ e-mail

    private static final Pattern EMAIL = Pattern.compile(
            "[a-z0-9!#$%&'*+/=?^_`{|}~-]+(\\.[a-z0-9!#$%&'*+/=?^_`{|}~-]+)*"
            + "@([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+([a-z]{2,24}|xn--[a-z0-9-]{1,59})");

    /** File names that look like addresses in HTML mails ("logo@2x.png"). */
    private static final Set<String> FILE_ENDINGS = Set.of("png", "jpg", "jpeg", "gif", "svg", "webp", "bmp", "ico",
            "css", "js", "pdf", "doc", "docx");

    /** "Priya.S@Example.COM" -> "priya.s@example.com"; "mailto:" and surrounding brackets are dropped. Null if not an address. */
    public static String normalizeEmail(String raw) {
        if (raw == null) return null;
        String s = raw.strip();
        if (s.regionMatches(true, 0, "mailto:", 0, 7)) s = s.substring(7).strip();
        if (s.startsWith("<") && s.endsWith(">")) s = s.substring(1, s.length() - 1).strip();
        while (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        s = s.toLowerCase(Locale.ROOT);
        if (s.isEmpty() || s.length() > 254 || !EMAIL.matcher(s).matches()) return null;
        if (s.indexOf('@') > 64) return null;
        String tld = s.substring(s.lastIndexOf('.') + 1);
        return FILE_ENDINGS.contains(tld) ? null : s;
    }

    // ------------------------------------------------------------------ LinkedIn

    /**
     * linkedin.com/in/&lt;id&gt; on linkedin.com, www., mobile., m. or a country host (in., uk., ...), with or without
     * http(s), with or without trailing paths / queries. The id: letters, digits, "-", "_" or %-escapes.
     */
    private static final Pattern LINKEDIN = Pattern.compile(
            "(?:https?://)?(?:(?:www|mobile|m|[a-z]{2})\\.)?linkedin\\.com/in/([\\p{L}\\p{N}_%-]{2,100})/?(?:[/?#]\\S*)?",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** "in.linkedin.com/in/Rahul-Sharma?trk=x" -> "https://www.linkedin.com/in/rahul-sharma/". Null for company, job, post or other pages. */
    public static String canonicalLinkedin(String raw) {
        if (raw == null) return null;
        String s = raw.strip();
        if (s.startsWith("<") && s.endsWith(">")) s = s.substring(1, s.length() - 1).strip();
        if (s.isEmpty() || s.length() > 400) return null;
        Matcher m = LINKEDIN.matcher(s);
        if (!m.matches()) return null;
        String id = m.group(1).toLowerCase(Locale.ROOT);
        String url = "https://www.linkedin.com/in/" + id + "/";
        return url.length() <= 300 ? url : null;
    }
}
