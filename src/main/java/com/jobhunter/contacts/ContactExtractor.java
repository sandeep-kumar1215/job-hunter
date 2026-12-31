package com.jobhunter.contacts;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.jobhunter.source.email.StatusClassifier;
import com.jobhunter.util.Text;

/**
 * Finds HR / recruiter contacts in a job post you pasted or sent to your own bot: e-mail addresses, Indian phone
 * numbers, WhatsApp (wa.me) links and LinkedIn profile links, plus a name and role only where the post labels them
 * ("Contact: Priya Sharma (HR)", "HR - Rahul", "(Priya, Talent Acquisition)", "Regards, Neha | HR Manager").
 * Plain rules, no AI, no network: nothing is ever looked up anywhere.
 */
public final class ContactExtractor {

    /** One person: any field may be null, but at least one of e-mail, phone and LinkedIn is set. */
    public record Found(String name, String role, String email, String phone, String linkedinUrl) {}

    static final int MAX_PER_POST = 5;
    private static final int MAX_TEXT = 20_000;

    private static final Pattern URL = Pattern.compile(
            "(?i)(?:https?://|www\\.)[^\\s<>\"']+|\\b[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.[a-z]{2,}/[^\\s<>\"']*");
    private static final Pattern EMAIL = Pattern.compile(
            "(?<![A-Za-z0-9._%+-])[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,24}\\b");
    private static final Pattern LINKEDIN = Pattern.compile(
            "(?i)(?:https?://)?(?:[a-z]{2,3}\\.)?(?:www\\.)?linkedin\\.com/in/([A-Za-z0-9_%~.-]{2,100})");
    private static final Pattern WHATSAPP = Pattern.compile(
            "(?i)(?:https?://)?(?:wa\\.me/|(?:api\\.)?whatsapp\\.com/send/?\\?(?:[^\\s]*?&)?phone=)\\+?(\\d{10,13})");
    /** Digits with single separators (space, dot, dash, brackets), not glued to words, links or ids. */
    private static final Pattern PHONE = Pattern.compile(
            "(?<![\\w+/=?&#@%])(?:\\(\\s?)?(?:\\+|00)?\\d(?:(?:\\s?\\(|\\)[\\s.-]?|[\\s.-])?\\d){8,13}(?![\\w/%@])");
    /** WhatsApp export headers: the author of the message is not a contact. */
    private static final Pattern WA_HEADER = Pattern.compile(
            "^\\[?\\d{1,2}[/.-]\\d{1,2}[/.-]\\d{2,4},? \\d{1,2}:\\d{2}(?::\\d{2})?(?:\\s?[apAP]\\.?[mM]\\.?)?\\]?\\s?(?:-\\s)?[^:\\n]{1,60}:");
    private static final Pattern NO_REPLY = Pattern.compile("(?i)^(?:.*[._+-])?(?:no-?reply|do-?not-?reply|donotreply|dont-?reply|"
            + "no_reply|do_not_reply|notifications?|notify|alerts?|mailer-daemon|mailerdaemon|bounces?|postmaster|newsletters?|"
            + "digest|unsubscribe)(?:[._+-].*)?$");
    private static final Set<String> PLACEHOLDER_DOMAINS = Set.of("example.com", "example.org", "example.in", "domain.com",
            "email.com", "company.com", "yourcompany.com", "test.com", "sample.com", "xyz.com", "abc.com");
    private static final Set<String> FILE_ENDINGS = Set.of("png", "jpg", "jpeg", "gif", "svg", "webp", "pdf", "doc", "docx");
    /** Bulk-mail services. (Applicant systems, test platforms, schedulers, e-signature, portals: StatusClassifier's lists.) */
    private static final List<String> BULK_MAIL_DOMAINS = List.of("sendgrid.net", "mailchimp.com", "mcsv.net", "amazonses.com",
            "mailgun.org", "sparkpostmail.com", "mandrillapp.com", "list-manage.com", "rsgsv.net", "hubspotemail.net",
            "exacttarget.com", "mktomail.com");
    /** "1234 5678 9012": an Aadhaar-like 4-4-4 number, never a phone. */
    private static final Pattern AADHAAR_LIKE = Pattern.compile("\\d{4}[\\s-]\\d{4}[\\s-]\\d{4}");
    /** A CV pasted by mistake (yours): its e-mail and phone are not an HR contact. */
    private static final Pattern CV_MARKER = Pattern.compile("(?im)career objective|^\\s*objective\\s*[:\\-]|i hereby declare|"
            + "^\\s*declaration\\s*[:\\-]?\\s*$|date of birth|\\bd\\.?o\\.?b\\.?\\s*[:\\-]|father'?s name|marital status|"
            + "languages known|\\bhobbies\\b|personal (?:details|profile|information)|curriculum vitae|^\\s*(?:resume|cv)\\s*$");

    /** A label before the number on its line that makes it an id, an amount or a payment, not a phone. */
    private static final Pattern NOT_PHONE_BEFORE = Pattern.compile("(?i)(?:\\b(?:id|code|req(?:uisition)?|ref(?:erence)?|jr|jd|"
            + "aadhaa?r|pan|a/c|acc(?:oun)?t|ticket|order|txn|transaction|uan|pf|gstin?|cin|ctc|salary|package|stipend|budget|"
            + "inr|rs|usd|fees?|pay|payment|upi|gpay|phonepe|paytm|deposit|invoice|inv|bill|receipt|challan|policy|pnr|booking|"
            + "awb|tracking|docket|claim|complaint|case|roll|reg(?:istration)?|enrol(?:l)?ment|application|voucher|coupon|otp|"
            + "imei|serial|folio|utr|neft|imps|rtgs|ifsc|micr|fax|helpline|customer\\s+care)\\b\\W*(?:(?:no|number|#)\\W*)?|[₹$]\\s?)$");
    private static final Pattern NOT_PHONE_AFTER = Pattern.compile(
            "(?i)^\\s*(?:/-|lpa\\b|lakhs?\\b|lacs?\\b|pa\\b|p\\.a\\.|per\\s+(?:annum|month|year)|k\\b|cr\\b|crores?\\b|inr\\b|rs\\b|₹)");
    /** Lines that promote a channel, a course or a fee, or name the channel admin: their numbers are not HR contacts. */
    private static final Pattern PROMO_LINE = Pattern.compile("(?i)\\b(?:follow|subscribe|join (?:our|the|this)|whatsapp group|"
            + "telegram (?:group|channel)|channel|for more (?:jobs|updates)|daily (?:job )?updates|resume writing|paid|course|"
            + "training|registration fee|fees?|gpay|phonepe|paytm|upi|admin|loans?|credit cards?|emi|cibil|insurance|recharge|"
            + "cashback|toll[- ]?free|customer care|helpline|demo class|enrol(?:l|ment)?|admissions?)\\b");

    // ------------------------------------------------------------------ names and roles

    private static final String ROLE = "(?:(?:sr\\.?|senior|jr\\.?|junior|lead|associate|assistant|head|deputy)\\s+)?"
            + "(?:hr(?:\\s+(?:manager|executive|recruiter|generalist|business\\s+partner|head|lead|team|associate|coordinator|"
            + "specialist|officer|partner))?|human\\s+resources?|talent\\s+acquisition(?:\\s+(?:specialist|partner|lead|manager|"
            + "executive|team|associate|consultant))?|ta|(?:technical\\s+|it\\s+)?recruiter|recruitment(?:\\s+(?:consultant|"
            + "executive|manager|lead|specialist|team|coordinator))?|hiring\\s+manager|talent\\s+partner|people\\s+partner)";
    private static final String NAME_WORD = "(?:[A-Z][a-z]+(?:[-'][A-Z]?[a-z]+)?|[A-Z]{2,}|[A-Z]\\.?)";
    private static final String NAME = "(?-i:" + NAME_WORD + "(?:[ \\t]+" + NAME_WORD + "){0,3})";
    private static final String SEP = "\\s*[:\\-]+\\s*";
    /** "Contact: Priya Sharma", "HR - Rahul", "Talent Acquisition: Neha", "Recruiter Name: Amit Kumar". */
    private static final Pattern LABELLED = Pattern.compile("(?i)(?:^|[|/•;,]\\s*)[\\W_&&[^\\n]]*(?<label>contact(?:\\s+(?:person|name|details))?|"
            + "poc|spoc|point\\s+of\\s+contact|recruiter\\s+name|hr\\s+(?:name|contact|person|spoc|poc)|name|"
            + "(?<role>" + ROLE + "))" + SEP + "(?<name>" + NAME + ")?");
    /** "(Priya, Talent Acquisition)", "(Priya - HR)". */
    private static final Pattern PAREN_NAME_ROLE = Pattern.compile("(?i)\\(\\s*(?<name>" + NAME + ")\\s*[,\\-|/:]\\s*(?<role>" + ROLE + ")\\s*\\)");
    /** "(HR - Priya)". */
    private static final Pattern PAREN_ROLE_NAME = Pattern.compile("(?i)\\(\\s*(?<role>" + ROLE + ")\\s*[,\\-|/:]\\s*(?<name>" + NAME + ")\\s*\\)");
    /** "Priya Sharma (HR)". */
    private static final Pattern NAME_PAREN_ROLE = Pattern.compile("(?i)(?<name>" + NAME + ")\\s*\\(\\s*(?<role>" + ROLE + ")\\s*\\)");
    /** "Ms. Priya", "Mr Rahul Verma". */
    private static final Pattern HONORIFIC = Pattern.compile("(?-i:\\b(?:Mr|Ms|Mrs|Miss|Dr))\\.?\\s+(?<name>" + NAME + ")");
    /** "Regards, Neha | HR Manager", "Thanks & Regards" (the name then follows on the next line). */
    private static final Pattern SIGN_OFF = Pattern.compile("(?i)^[\\W_]*(?:(?:thanks|thank\\s+you|many\\s+thanks)(?:\\s*(?:&|and|n)\\s*regards)?|"
            + "(?:best|kind|warm|warmest|with)?\\s*regards|best(?:\\s+wishes)?|sincerely|cheers|rgds)\\s*[,.!:\\-]*\\s*(?<rest>.*)$");
    private static final Pattern NAME_THEN_ROLE = Pattern.compile("(?i)^[\\W_]*(?<name>" + NAME + ")(?:\\s*[,|\\-]\\s*(?<role>" + ROLE + ")\\b.*)?$");
    private static final Pattern ROLE_LINE = Pattern.compile("(?i)^[\\W_]*(?<role>" + ROLE + ")\\b");

    /** Words that are never part of a person's name. */
    private static final Set<String> NOT_NAME = Set.of("hr", "ta", "team", "talent", "acquisition", "recruitment", "recruiter",
            "recruiting", "hiring", "careers", "career", "contact", "details", "number", "email", "mail", "phone", "mobile", "mob",
            "whatsapp", "call", "share", "send", "resume", "cv", "apply", "interested", "candidates", "regards", "thanks",
            "department", "manager", "executive", "company", "pvt", "ltd", "limited", "technologies", "technology", "solutions",
            "services", "infotech", "software", "systems", "consulting", "consultants", "consultancy", "labs", "group", "india",
            "global", "inc", "corp", "private", "llp", "location", "immediate", "joiners", "urgent", "openings", "opening", "job",
            "jobs", "java", "developer", "engineer", "salesforce", "bangalore", "bengaluru", "hyderabad", "pune", "chennai",
            "mumbai", "noida", "gurgaon", "gurugram", "delhi", "kolkata", "remote", "hybrid", "office", "the", "and", "or", "at",
            "for", "to", "on", "via", "id", "no", "ph", "tel", "dm", "hi", "hello", "dear", "note", "only", "walk", "in", "drive",
            "people", "human", "resources", "partner", "specialist", "lead", "senior", "sr", "name", "person", "poc", "spoc");

    /** Role words that may trail a name ("Priya Sharma HR"): dropped from the name. Any other non-name word refuses it. */
    private static final Set<String> ROLE_TAIL = Set.of("hr", "ta", "recruiter", "recruitment", "talent", "acquisition", "manager",
            "executive", "team");

    private ContactExtractor() {}

    private record Item(char kind, String value, int line, int col) {}

    private record Hit(String name, String role, int line, int col, int lookAhead) {}

    // ------------------------------------------------------------------ posts

    /** The contacts a job post names: one person per Found, at most five. */
    public static List<Found> fromPost(String text) {
        if (text == null || text.isBlank() || looksLikeCv(text)) return List.of();
        String[] lines = clean(text).split("\n", -1);
        List<Item> items = new ArrayList<>();
        List<Hit> hits = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            Matcher wa = WA_HEADER.matcher(line);
            if (wa.find()) line = " ".repeat(wa.end()) + line.substring(wa.end());
            itemsOf(line, i, items);
            hitsOf(lines, line, i, hits);
        }
        if (items.isEmpty()) return List.of();

        // Each labelled name takes the nearest items on its own line, or (when it has none) on the next lines
        hits.sort((a, b) -> a.line() != b.line() ? Integer.compare(a.line(), b.line()) : Integer.compare(a.col(), b.col()));
        List<Map<Character, Item>> people = new ArrayList<>();
        List<Hit> owners = new ArrayList<>();
        Set<Item> taken = new java.util.HashSet<>();
        for (int h = 0; h < hits.size(); h++) {
            Hit hit = hits.get(h);
            int nextHitLine = h + 1 < hits.size() ? hits.get(h + 1).line() : Integer.MAX_VALUE;
            Map<Character, Item> own = new LinkedHashMap<>();
            for (Item it : nearest(items, hit.line(), hit.col())) {
                if (!taken.contains(it) && !own.containsKey(it.kind())) own.put(it.kind(), it);
            }
            if (own.isEmpty()) {
                for (int l = hit.line() + 1; l <= hit.line() + hit.lookAhead() && l < lines.length && l < nextHitLine; l++) {
                    if (lines[l].isBlank()) break;
                    for (Item it : items) {
                        if (it.line() == l && !taken.contains(it) && !own.containsKey(it.kind())) own.put(it.kind(), it);
                    }
                }
            }
            if (own.isEmpty()) continue;            // a name without a contact detail is never kept
            taken.addAll(own.values());
            people.add(own);
            owners.add(hit);
        }
        // Details nobody's name was given for: those on one line belong together
        Map<Character, Item> cur = null;
        int curLine = -1;
        for (Item it : items) {
            if (taken.contains(it)) continue;
            if (cur == null || it.line() != curLine || cur.containsKey(it.kind())) {
                cur = new LinkedHashMap<>();
                curLine = it.line();
                people.add(cur);
                owners.add(null);
            }
            cur.put(it.kind(), it);
        }

        // One Found per person, in the order of their first detail; the same address or number twice is one person
        List<Found> out = new ArrayList<>();
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < people.size(); i++) order.add(i);
        order.sort((a, b) -> Integer.compare(firstPos(people.get(a)), firstPos(people.get(b))));
        for (int i : order) {
            Map<Character, Item> p = people.get(i);
            Hit hit = owners.get(i);
            Found f = new Found(hit == null ? null : hit.name(), hit == null ? null : hit.role(), value(p, 'e'), value(p, 'p'), value(p, 'l'));
            mergeInto(out, f);
        }
        return out.size() > MAX_PER_POST ? List.copyOf(out.subList(0, MAX_PER_POST)) : out;
    }

    private static int firstPos(Map<Character, Item> p) {
        int best = Integer.MAX_VALUE;
        for (Item it : p.values()) best = Math.min(best, it.line() * 10_000 + it.col());
        return best;
    }

    private static String value(Map<Character, Item> p, char kind) {
        Item it = p.get(kind);
        return it == null ? null : it.value();
    }

    private static void mergeInto(List<Found> out, Found f) {
        for (int i = 0; i < out.size(); i++) {
            Found o = out.get(i);
            if (same(o.email(), f.email()) || same(o.phone(), f.phone()) || same(o.linkedinUrl(), f.linkedinUrl())) {
                out.set(i, new Found(first(o.name(), f.name()), first(o.role(), f.role()), first(o.email(), f.email()),
                        first(o.phone(), f.phone()), first(o.linkedinUrl(), f.linkedinUrl())));
                return;
            }
        }
        out.add(f);
    }

    private static boolean same(String a, String b) {
        return a != null && a.equals(b);
    }

    private static String first(String a, String b) {
        return a != null ? a : b;
    }

    /** Items of one line, nearest to the column first (a name takes the closest details, those after it first). */
    private static List<Item> nearest(List<Item> items, int line, int col) {
        List<Item> same = new ArrayList<>();
        for (Item it : items) if (it.line() == line) same.add(it);
        same.sort((a, b) -> Integer.compare(distance(a, col), distance(b, col)));
        return same;
    }

    private static int distance(Item it, int col) {
        return it.col() >= col ? it.col() - col : (col - it.col()) + 1000;
    }

    private static void itemsOf(String line, int i, List<Item> items) {
        boolean promo = PROMO_LINE.matcher(line).find();
        StringBuilder masked = new StringBuilder(line);
        Matcher u = URL.matcher(line);
        while (u.find()) {
            String url = u.group();
            Matcher li = LINKEDIN.matcher(url);
            if (li.lookingAt() && !promo) items.add(new Item('l', linkedin(li.group(1)), i, u.start()));
            Matcher wa = WHATSAPP.matcher(url);
            if (wa.lookingAt() && !promo) {
                String p = whatsappNumber(wa.group(1));
                if (p != null) items.add(new Item('p', p, i, u.start()));
            }
            blank(masked, u.start(), u.end());
        }
        Matcher e = EMAIL.matcher(masked);
        while (e.find()) {
            String email = e.group().toLowerCase(Locale.ROOT).replaceAll("^\\.+", "");
            if (usableEmail(email)) items.add(new Item('e', email, i, e.start()));
            blank(masked, e.start(), e.end());
        }
        if (promo) return;
        String m = masked.toString();
        Matcher p = PHONE.matcher(m);
        while (p.find()) {
            String phone = indianPhone(p.group());
            if (phone == null || AADHAAR_LIKE.matcher(p.group().trim()).matches()) continue;
            if (NOT_PHONE_BEFORE.matcher(m.substring(Math.max(0, p.start() - 30), p.start())).find()) continue;
            if (NOT_PHONE_AFTER.matcher(m.substring(p.end(), Math.min(m.length(), p.end() + 15))).find()) continue;
            items.add(new Item('p', phone, i, p.start()));
        }
    }

    private static void hitsOf(String[] lines, String line, int i, List<Hit> hits) {
        List<Hit> found = new ArrayList<>();
        Matcher m = PAREN_NAME_ROLE.matcher(line);
        while (m.find()) add(found, m.group("name"), m.group("role"), i, m.start(), 2);
        m = PAREN_ROLE_NAME.matcher(line);
        while (m.find()) add(found, m.group("name"), m.group("role"), i, m.start(), 2);
        m = NAME_PAREN_ROLE.matcher(line);
        while (m.find()) add(found, m.group("name"), m.group("role"), i, m.start(), 2);
        m = LABELLED.matcher(line);
        while (m.find()) {
            String role = m.group("role");
            if (m.group("label").toLowerCase(Locale.ROOT).startsWith("recruiter")) role = "Recruiter";
            add(found, m.group("name"), role, i, m.start(), 2);
        }
        m = HONORIFIC.matcher(line);
        while (m.find()) add(found, m.group("name"), null, i, m.start(), 2);
        Matcher s = SIGN_OFF.matcher(line);
        if (s.find()) {
            String rest = s.group("rest").trim();
            if (!rest.isEmpty()) {
                Matcher nr = NAME_THEN_ROLE.matcher(rest);
                if (nr.matches()) add(found, nr.group("name"), nr.group("role"), i, 0, 5);
            } else if (i + 1 < lines.length) {
                Matcher nr = NAME_THEN_ROLE.matcher(lines[i + 1].trim());
                if (nr.matches()) {
                    String role = nr.group("role");
                    if (role == null && i + 2 < lines.length) {
                        Matcher r = ROLE_LINE.matcher(lines[i + 2]);
                        if (r.find()) role = r.group("role");
                    }
                    add(found, nr.group("name"), role, i + 1, 0, 5);
                }
            }
        }
        found.sort((a, b) -> a.line() != b.line() ? Integer.compare(a.line(), b.line()) : Integer.compare(a.col(), b.col()));
        hits.addAll(found);
    }

    /** Adds a labelled person: a valid name and/or a recruiting role. Two hits for one person are joined. */
    private static void add(List<Hit> found, String rawName, String rawRole, int line, int col, int lookAhead) {
        String name = personName(rawName);
        String role = tidyRole(rawRole);
        if (name == null && role == null) return;
        for (int k = 0; k < found.size(); k++) {
            Hit h = found.get(k);
            boolean samePerson = h.line() == line && (name == null || h.name() == null || h.name().equals(name)
                    || h.name().contains(name) || name.contains(h.name()));
            if (samePerson && (Math.abs(h.col() - col) < 40 || name != null && name.equals(h.name()))) {
                String n = h.name() == null ? name : name != null && name.length() > h.name().length() ? name : h.name();
                found.set(k, new Hit(n, h.role() == null ? role : h.role(), line, Math.min(h.col(), col), Math.max(h.lookAhead(), lookAhead)));
                return;
            }
        }
        found.add(new Hit(name, role, line, col, lookAhead));
    }

    /** A person's name (1-4 words, no role, company or place words), or null. */
    static String personName(String raw) {
        if (raw == null) return null;
        List<String> words = new ArrayList<>(List.of(raw.trim().split("[ \\t]+")));
        while (!words.isEmpty() && ROLE_TAIL.contains(words.get(words.size() - 1).toLowerCase(Locale.ROOT).replace(".", ""))) {
            words.remove(words.size() - 1);           // "Priya Sharma HR": the role is not part of the name
        }
        if (words.isEmpty() || words.size() > 4) return null;
        boolean realWord = false;
        StringBuilder sb = new StringBuilder();
        for (String w : words) {
            String bare = w.replace(".", "");
            if (bare.isEmpty() || NOT_NAME.contains(bare.toLowerCase(Locale.ROOT))) return null;
            if (bare.length() >= 2 && !(bare.length() == 2 && bare.equals(bare.toUpperCase(Locale.ROOT)))) realWord = true;
            if (sb.length() > 0) sb.append(' ');
            sb.append(bare.length() > 2 && bare.equals(bare.toUpperCase(Locale.ROOT))
                    ? bare.charAt(0) + bare.substring(1).toLowerCase(Locale.ROOT) : w);
        }
        return realWord ? sb.toString() : null;
    }

    private static String tidyRole(String raw) {
        if (raw == null || raw.isBlank()) return null;
        StringBuilder sb = new StringBuilder();
        for (String w : raw.trim().split("\\s+")) {
            String l = w.toLowerCase(Locale.ROOT);
            if (sb.length() > 0) sb.append(' ');
            if (Set.of("hr", "ta", "it").contains(l)) sb.append(l.toUpperCase(Locale.ROOT));
            else sb.append(Character.toUpperCase(l.charAt(0))).append(l.substring(1));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ details

    /** "+91" and the ten digits, or null for anything that is not clearly an Indian phone number. */
    static String indianPhone(String raw) {
        boolean plus = raw.contains("+") || raw.replaceAll("[\\s(]", "").startsWith("00");
        String d = raw.replaceAll("\\D", "");
        String nsn;
        if (plus) {
            if (d.startsWith("00")) d = d.substring(2);
            if (!d.startsWith("91") || d.length() != 12) return null;
            nsn = d.substring(2);
        } else if (d.length() == 11 && d.startsWith("0")) {
            nsn = d.substring(1);                     // trunk 0: a mobile or a landline with its STD code
        } else if (d.length() == 12 && d.startsWith("91") && d.charAt(2) >= '6') {
            nsn = d.substring(2);
        } else if (d.length() == 10 && d.charAt(0) >= '6') {
            nsn = d;                                  // a mobile number
        } else {
            return null;
        }
        if (nsn.length() != 10 || nsn.charAt(0) == '0' || nsn.chars().distinct().count() == 1) return null;
        return "+91" + nsn;
    }

    private static String whatsappNumber(String digits) {
        if (digits.length() == 10 && digits.charAt(0) >= '6') return "+91" + digits;
        if (digits.length() == 12 && digits.startsWith("91")) return indianPhone("+" + digits);
        return digits.length() >= 11 && digits.charAt(0) != '0' ? "+" + digits : null;
    }

    private static String linkedin(String id) {
        String clean = id.replaceAll("[.,;:!?]+$", "").toLowerCase(Locale.ROOT);
        return "https://www.linkedin.com/in/" + clean + "/";
    }

    /** Not a no-reply / system / portal / placeholder address, not a file name. */
    static boolean usableEmail(String email) {
        int at = email.lastIndexOf('@');
        if (at <= 0) return false;
        String local = email.substring(0, at);
        String domain = email.substring(at + 1);
        String tld = domain.substring(domain.lastIndexOf('.') + 1);
        if (FILE_ENDINGS.contains(tld) || PLACEHOLDER_DOMAINS.contains(domain)) return false;
        if (NO_REPLY.matcher(local).matches()) return false;
        if (StatusClassifier.jobBoard(domain)) return false;
        StatusClassifier.Sender kind = StatusClassifier.senderOf(domain, local);
        if (kind != StatusClassifier.Sender.COMPANY && kind != StatusClassifier.Sender.FREE_MAIL) return false;
        for (String s : BULK_MAIL_DOMAINS) if (domain.equals(s) || domain.endsWith("." + s)) return false;
        return true;
    }

    /** Two CV-only headings ("Career Objective", "Date of Birth", ...), or "Curriculum Vitae" / "I hereby declare". */
    static boolean looksLikeCv(String text) {
        Matcher m = CV_MARKER.matcher(text.length() > MAX_TEXT ? text.substring(0, MAX_TEXT) : text);
        Set<String> seen = new java.util.HashSet<>();
        while (m.find()) {
            String k = m.group().toLowerCase(Locale.ROOT).replaceAll("\\W+", "");
            if (k.equals("curriculumvitae") || k.equals("iherebydeclare")) return true;
            seen.add(k);
            if (seen.size() >= 2) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ e-mails

    private static final Set<String> ICLOUD_DOMAINS = Set.of("icloud.com", "me.com", "mac.com");
    private static final Pattern FROM_ANGLE = Pattern.compile("^(?<name>.*?)\\s*<\\s*(?<addr>[^<>\\s]+@[^<>\\s]+)\\s*>\\s*$");
    /** Automated senders beyond no-reply. */
    private static final Pattern AUTOMATED_LOCAL = Pattern.compile("(?i)(?:^|[._+-])(?:no[._]reply|do[._]not[._]reply|system|"
            + "automated|auto-?reply|autoresponder|robot|bot|mailer|daemon|bounce[sd]?|surveys?|invitations?|calendar|workflow|"
            + "updates?|news)(?:$|[._+-])");
    /** Words of a team or company mailbox name ("Acme Careers", "Talent Acquisition Team", "HR Team"). */
    private static final Set<String> TEAM_WORDS = Set.of("notifications", "notification", "support", "admin", "info", "noreply",
            "recruiting", "staffing", "workforce", "onboarding", "operations", "ops", "desk", "helpdesk", "updates", "alerts",
            "news", "university", "campus", "college", "placement", "placements", "cell", "hrd", "hrm", "payroll", "office",
            "mailbox", "system", "portal", "bot", "scheduling", "calendar", "interviews", "interview", "assessment", "department",
            "dept", "division", "pvt", "ltd", "inc", "llc", "corp", "corporation");
    /** Local parts of a real company HR mailbox (hr@, careers@, recruitment@, talent@, ...). */
    private static final Set<String> HR_MAILBOX = Set.of("hr", "hrd", "hrm", "careers", "career", "jobs", "job", "recruitment",
            "recruitments", "recruiting", "recruit", "recruiter", "recruiters", "talent", "talentacquisition", "acquisition", "ta",
            "hiring", "hire", "people", "staffing", "campus", "resumes", "resume", "cv", "apply", "interviews", "interview");
    private static final Set<String> MAILBOX_QUALIFIERS = Set.of("team", "india", "in", "global", "apac", "emea", "desk", "dept",
            "ops", "group", "the", "official", "connect", "blr", "hyd", "pune", "chennai", "mumbai", "delhi", "ncr", "noida");
    /** Sign-off lines that start a signature ("Regards,", "Thanks & Regards", "Best", "Cheers", "-- "). */
    private static final Pattern SIGNATURE_START = Pattern.compile("(?i)^[\\W_&&[^\\-]]*(?:(?:thanks|thank\\s+you|many\\s+thanks|"
            + "thanks\\s+again)(?:\\s*(?:&|and|n)\\s*(?:best\\s+|warm\\s+|kind\\s+)?regards)?|(?:(?:best|kind|kindest|warm|"
            + "warmest|with(?:\\s+(?:best|warm|kind))?)\\s+)?regards|best(?:\\s+wishes)?|all\\s+the\\s+best|sincerely|"
            + "yours\\s+(?:sincerely|truly|faithfully)|cheers|rgds|warmly|--)\\s*[,.!:\\-]*\\s*(?<rest>.*)$");
    /** Where the mail stops being the sender's own words: disclaimers, unsubscribe and legal footers, listed jobs. */
    private static final Pattern FOOTER_LINE = Pattern.compile("(?i)\\b(?:unsubscribe|opt[- ]out|manage (?:your )?(?:e-?mail )?"
            + "(?:preferences|subscriptions?|notifications)|view (?:this|it)? ?(?:e-?mail )?in (?:your |a )?browser|privacy policy|"
            + "all rights reserved|copyright|disclaimer|confidentiality notice|this (?:e-?mail|message|communication)(?: and any "
            + "(?:attachments?|files)[^.]{0,40})? (?:is|are|may be|contains?) (?:strictly )?(?:confidential|privileged|intended)|"
            + "intended (?:solely |only )?for the (?:use|addressee|recipient)|registered office|regd\\.? office|sent from my "
            + "(?:iphone|ipad|android|mobile|samsung)|get outlook for|similar jobs|recommended jobs|other (?:open )?(?:roles|"
            + "positions|jobs|openings)|you may also like|jobs you may be interested in|please do not reply|do not reply to this)"
            + "|©");
    /** A forwarded mail's block: its sender and details are not this sender's. */
    private static final Pattern FORWARDED = Pattern.compile("(?im)^[ \\t>]*(?:-{2,}\\s*(?:forwarded message|original message|"
            + "forwarded by)|begin forwarded message)");
    /** A job title in a signature ("Engineering Manager", "Talent Acquisition Specialist | Acme"). */
    private static final Pattern TITLE_LINE = Pattern.compile("(?i)\\b(?:manager|lead|head|director|partner|specialist|executive|"
            + "recruiter|consultant|associate|officer|coordinator|generalist|analyst|architect|engineer|founder|co-?founder|ceo|cto|"
            + "coo|chro|vp|vice president|president|hrbp|talent acquisition|human resources|recruitment|hiring)\\b");
    private static final Pattern MOBILE_LABEL = Pattern.compile("(?i)\\b(?:m|mob|mobile|cell|whatsapp|wa)\\b\\W*$");
    /** A mobile as written: "98765 43210", "+91-98765-43210" (a landline is "80 4000 0000"). */
    private static final Pattern MOBILE_SHAPE = Pattern.compile("(?:\\+?91[\\s.-]?|0)?[6-9]\\d{4}[\\s.-]?\\d{5}");

    /** The sender's name and the details of their own signature (any may be null). */
    private record Sig(String name, String role, String phone, String linkedin) {}

    /**
     * The sender of an e-mail you received, as a contact: the display name (only when it names a person) and the address,
     * plus phone / LinkedIn profile / role from the sender's own signature block (after "Regards", "Thanks", "Best",
     * "Cheers", or a line starting with the sender's name), never from quoted earlier mails, forwarded blocks, footers or
     * listed jobs. Empty for no-reply / system / alert addresses, job portals, applicant systems, test platforms, schedulers,
     * e-signature services, bulk-mail services and your own addresses. A team or company name ("Acme Careers", "HR Team")
     * is kept as the role of a real company HR mailbox (hr@, careers@, recruitment@, talent@, ...) and skipped otherwise.
     *
     * @param ownAddresses your mailbox addresses (an entry without "@" is an iCloud user name: compared with the part
     *                     before the @ of icloud.com / me.com / mac.com addresses)
     */
    public static java.util.Optional<Found> fromEmail(String fromHeader, String bodyText, Set<String> ownAddresses) {
        if (fromHeader == null || fromHeader.isBlank()) return java.util.Optional.empty();
        String f = fromHeader.strip();
        if (f.length() > 500) f = f.substring(f.length() - 500);
        String display = "";
        String addr = f;
        Matcher m = FROM_ANGLE.matcher(f);
        if (m.matches()) {
            display = m.group("name");
            addr = m.group("addr");
        }
        String email = ContactFormat.normalizeEmail(addr);
        if (email == null || !usableEmail(email)) return java.util.Optional.empty();
        String local = email.substring(0, email.lastIndexOf('@'));
        String domain = email.substring(email.lastIndexOf('@') + 1);
        if (AUTOMATED_LOCAL.matcher(local).find() || ownAddress(email, ownAddresses)) return java.util.Optional.empty();
        display = unquote(display);
        if (display.contains("@") || display.equalsIgnoreCase(local)) display = "";
        String label = StatusClassifier.registrableLabel(domain);
        boolean hrMailbox = hrMailbox(local, label);

        // "'Priya' via Acme Careers", "Priya on behalf of Acme Careers": the address is the group's
        Matcher via = Pattern.compile("(?i)\\s(?:via|on behalf of)\\s+(.+)$").matcher(display);
        if (via.find()) return hrMailbox ? java.util.Optional.of(new Found(null, via.group(1).strip(), email, null, null))
                : java.util.Optional.empty();
        String main = display;
        String role = null;
        Matcher paren = Pattern.compile("^(.*?)\\s*\\((.*)\\)\\s*$").matcher(main);
        Matcher sep = Pattern.compile("^(.*?)\\s*(?:\\s[|/\\-]\\s|\\|)\\s*(.+)$").matcher(main);
        Matcher comma = Pattern.compile("^([^,]+),\\s*([^,]+)$").matcher(main);
        String extra = null;
        if (paren.matches()) {
            main = paren.group(1);
            extra = paren.group(2);
        } else if (sep.matches()) {
            main = sep.group(1);
            extra = sep.group(2);
        } else if (comma.matches()) {
            String right = comma.group(2).strip();
            if (ROLE_LINE.matcher(right).find() || TITLE_LINE.matcher(right).find()) {
                main = comma.group(1);
                extra = right;
            } else if (personName(comma.group(1)) != null && personName(right) != null) {
                main = right + " " + comma.group(1).strip();       // "Sharma, Priya"
            }
        }
        if (extra != null && (ROLE_LINE.matcher(extra.strip()).find() || TITLE_LINE.matcher(extra).find())) {
            role = tidyRole(extra.strip());
        }
        String name = main.isBlank() ? null : personName(main.strip());
        boolean team = !display.isBlank() && (name == null || teamLike(main, label));
        if (team) {
            if (!hrMailbox) return java.util.Optional.empty();
            String r = display.strip().replaceAll("\\s+", " ");
            return java.util.Optional.of(new Found(null, r.equalsIgnoreCase(label) ? null : Text.cut(r, 200), email, null, null));
        }
        if (name == null && hrMailbox) return java.util.Optional.of(new Found(null, null, email, null, null));
        if (name == null && !personLikeLocal(local)) return java.util.Optional.empty();   // info@, contact@, ...
        if (name != null && name.equals(name.toLowerCase(Locale.ROOT))) name = titleCase(name);
        Sig sig = signature(ownPart(bodyText), name, local, label);
        if (name == null) name = sig.name();
        return java.util.Optional.of(new Found(name, role != null ? role : sig.role(), email, sig.phone(), sig.linkedin()));
    }

    /** Your own mailbox, however written: "+tag" ignored, Gmail dots ignored, iCloud user names. */
    static boolean ownAddress(String email, Set<String> own) {
        if (own == null || own.isEmpty()) return false;
        int at = email.lastIndexOf('@');
        String local = email.substring(0, at);
        String domain = email.substring(at + 1);
        String key = mailboxKey(email);
        for (String o : own) {
            if (o == null || o.isBlank()) continue;
            String x = o.strip().toLowerCase(Locale.ROOT);
            if (x.contains("@")) {
                String n = ContactFormat.normalizeEmail(x);
                if (n != null && mailboxKey(n).equals(key)) return true;
            } else if (ICLOUD_DOMAINS.contains(domain) && mailboxKey(local + "@x").equals(mailboxKey(x + "@x"))) {
                return true;
            }
        }
        return false;
    }

    private static String mailboxKey(String email) {
        int at = email.lastIndexOf('@');
        String local = email.substring(0, at);
        String domain = email.substring(at + 1);
        int plus = local.indexOf('+');
        if (plus > 0) local = local.substring(0, plus);
        if (domain.equals("googlemail.com")) domain = "gmail.com";
        if (domain.equals("gmail.com")) local = local.replace(".", "");
        return local + "@" + domain;
    }

    /** hr@, careers@, talent.acquisition@, hr.india@, acme.careers@ (company label allowed). */
    static boolean hrMailbox(String local, String companyLabel) {
        boolean hr = false;
        for (String raw : local.toLowerCase(Locale.ROOT).split("[._+\\-]+")) {
            String t = raw.replaceAll("\\d+$", "");
            if (t.isEmpty()) continue;
            if (HR_MAILBOX.contains(t) || composed(t)) hr = true;
            else if (!MAILBOX_QUALIFIERS.contains(t) && !t.equals(companyLabel)) return false;
        }
        return hr;
    }

    private static boolean composed(String t) {
        for (String w : HR_MAILBOX) {
            if (w.length() < 2 || t.equals(w)) continue;
            if (t.startsWith(w)) {
                String rest = t.substring(w.length());
                if (HR_MAILBOX.contains(rest) || MAILBOX_QUALIFIERS.contains(rest)) return true;
            }
        }
        return false;
    }

    /** A person's address (priya.sharma@, rahul123@), not a general mailbox (info@, contact@, hello@). */
    private static boolean personLikeLocal(String local) {
        return !local.toLowerCase(Locale.ROOT).matches("(?:info|contact|contactus|hello|hi|team|admin|administrator|support|help|"
                + "helpdesk|service|services|sales|marketing|office|enquiry|enquiries|inquiry|accounts|billing|finance|feedback|"
                + "webmaster|mail|email|operations|ops|legal|privacy|security|it|events|careers|jobs)(?:[._+\\-\\d].*)?");
    }

    /** A company or team name: team words, or the company's own name (the domain's label). */
    private static boolean teamLike(String s, String label) {
        String l = s.toLowerCase(Locale.ROOT).strip();
        if (l.matches(".*\\d.*")) return true;
        String[] words = l.split("[\\s&,.]+");
        for (String w : words) if (TEAM_WORDS.contains(w) || NOT_NAME.contains(w) && !w.isEmpty()) return true;
        return !label.isEmpty() && (words[0].equals(label) || l.replace(" ", "").equals(label));
    }

    private static String unquote(String s) {
        String t = s == null ? "" : s.strip();
        if (t.contains("=?")) {
            try {
                t = jakarta.mail.internet.MimeUtility.decodeText(t);
            } catch (Exception e) {
                // kept as it is
            }
        }
        while (t.length() >= 2 && (t.startsWith("\"") && t.endsWith("\"") || t.startsWith("'") && t.endsWith("'"))) {
            t = t.substring(1, t.length() - 1).strip();
        }
        return t.replace("\\\"", "\"").replaceAll("\\s+", " ").strip();
    }

    private static String titleCase(String s) {
        StringBuilder sb = new StringBuilder();
        for (String w : s.split(" ")) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(w.isEmpty() ? w : Character.toUpperCase(w.charAt(0)) + w.substring(1));
        }
        return sb.toString();
    }

    /** The mail above a reply's quoted earlier mail and above a forwarded block. */
    static String ownPart(String body) {
        if (body == null || body.isBlank()) return "";
        String t = clean(body);
        t = StatusClassifier.withoutQuote(t, false);
        Matcher fw = FORWARDED.matcher(t);
        return fw.find() ? t.substring(0, fw.start()) : t;
    }

    /**
     * The signature block: the lines after the last sign-off (or from a line that starts with the sender's name), at most
     * eight, up to a footer. Its details count only when it is the sender's: it starts with their name (or, without a
     * display name, a name found in their address) or with a job title; a team's or company's signature gives nothing.
     */
    private static Sig signature(String own, String senderName, String local, String label) {
        Sig none = new Sig(null, null, null, null);
        String[] all = own.split("\n");
        int end = all.length;
        for (int i = 0; i < all.length; i++) {
            if (FOOTER_LINE.matcher(all[i]).find()) {
                end = i;
                break;
            }
        }
        int start = -1;
        String rest = "";
        for (int i = end - 1; i >= 0; i--) {
            Matcher s = SIGNATURE_START.matcher(all[i].strip());
            if (s.matches()) {
                String r = s.group("rest").strip();
                if (r.isEmpty() || r.split("\\s+").length <= 4 && r.length() <= 40 && !r.matches(".*[.?].*\\w.*")) {
                    start = i + 1;
                    rest = r;
                    break;
                }
            }
        }
        if (start < 0 && senderName != null) {
            String first = senderName.split(" ")[0].toLowerCase(Locale.ROOT);
            for (int i = end - 1; i >= Math.max(0, end - 12); i--) {
                String l = all[i].strip();
                if (l.length() <= 60 && first.length() >= 3 && l.toLowerCase(Locale.ROOT).startsWith(first)
                        && !l.matches(".*[.?!]\\s.*")) {
                    start = i;
                    break;
                }
            }
        }
        if (start < 0) return none;
        List<String> block = new ArrayList<>();
        if (!rest.isEmpty()) block.add(rest);
        for (int i = start; i < end && block.size() < 9; i++) {
            String l = all[i].strip();
            if (l.isEmpty()) continue;
            if (l.length() > 160) break;
            block.add(l);
        }
        if (block.isEmpty()) return none;

        // Whose signature is it?
        String head = block.get(0);
        String headName = head.split("\\s*(?:\\||,|\\s[-–]\\s)\\s*")[0].strip();
        String person = personName(headName);
        String name = null;
        String role = null;
        int roleFrom = 1;
        if (person != null && !teamLike(headName, label)) {
            if (senderName != null) {
                if (!sharesWord(person, senderName)) return none;          // someone else signed it
            } else if (!nameInAddress(person, local)) {
                person = null;                                              // a name we cannot tie to this address
            }
            name = person;
            if (!headName.equals(head)) role = titleOf(head.substring(headName.length()).replaceFirst("^\\s*(?:\\||,|[-–])\\s*", ""));
        } else if (TITLE_LINE.matcher(head).find() || ROLE_LINE.matcher(head).find()) {
            if (teamLike(head.split("\\s*(?:\\||,|\\s@\\s|\\sat\\s)\\s*")[0], label) && !TITLE_LINE.matcher(head).find()) return none;
            if (head.toLowerCase(Locale.ROOT).matches(".*\\b(?:team|department|dept|desk|cell|group)\\b.*")) return none;
            role = titleOf(head);
            roleFrom = block.size();
        } else {
            return none;                                                    // "Team Acme", "Acme Technologies"
        }
        for (int i = roleFrom; role == null && i < Math.min(block.size(), 3); i++) role = titleOf(block.get(i));

        String phone = null;
        String mobile = null;
        String labelled = null;
        String linkedin = null;
        for (String l : block) {
            String masked = l;
            Matcher u = URL.matcher(l);
            StringBuilder sb = new StringBuilder(l);
            while (u.find()) {
                Matcher li = LINKEDIN.matcher(u.group());
                if (linkedin == null && li.lookingAt()) linkedin = linkedin(li.group(1));
                blank(sb, u.start(), u.end());
            }
            Matcher e = EMAIL.matcher(sb);
            while (e.find()) blank(sb, e.start(), e.end());
            masked = sb.toString();
            Matcher p = PHONE.matcher(masked);
            while (p.find()) {
                String raw = p.group().trim();
                String ph = indianPhone(raw);
                if (ph == null && raw.startsWith("+")) {
                    String n = ContactFormat.normalizePhone(raw);
                    if (n != null && n.startsWith("+") && n.length() >= 11) ph = n;
                }
                if (ph == null || AADHAAR_LIKE.matcher(raw).matches()) continue;
                String before = masked.substring(Math.max(0, p.start() - 30), p.start());
                if (NOT_PHONE_BEFORE.matcher(before).find()) continue;
                if (NOT_PHONE_AFTER.matcher(masked.substring(p.end(), Math.min(masked.length(), p.end() + 15))).find()) continue;
                if (before.toLowerCase(Locale.ROOT).matches(".*\\btoll[- ]?free\\W*$")) continue;
                if (phone == null) phone = ph;
                if (labelled == null && MOBILE_LABEL.matcher(before).find()) labelled = ph;
                if (mobile == null && MOBILE_SHAPE.matcher(raw).matches()) mobile = ph;
            }
        }
        return new Sig(name, role, labelled != null ? labelled : mobile != null ? mobile : phone, linkedin);
    }

    /** "Talent Acquisition Specialist | Acme" -> "Talent Acquisition Specialist"; null for a line that is no title. */
    private static String titleOf(String line) {
        if (line == null) return null;
        String t = line.split("\\s*(?:\\||,|\\s@\\s|\\sat\\s)\\s*")[0].strip();
        if (t.isEmpty() || t.length() > 70 || t.matches(".*[\\d@/].*") || t.split("\\s+").length > 8) return null;
        if (t.toLowerCase(Locale.ROOT).matches("^(?:please|we|i|you|our|your|this|the)\\b.*")) return null;
        return TITLE_LINE.matcher(t).find() || ROLE_LINE.matcher(t).find() ? t : null;
    }

    private static boolean sharesWord(String a, String b) {
        Set<String> wa = new java.util.HashSet<>();
        for (String w : a.toLowerCase(Locale.ROOT).split("[\\s.]+")) if (w.length() >= 2) wa.add(w);
        for (String w : b.toLowerCase(Locale.ROOT).split("[\\s.]+")) if (w.length() >= 2 && wa.contains(w)) return true;
        return false;
    }

    private static boolean nameInAddress(String name, String local) {
        String l = local.toLowerCase(Locale.ROOT);
        for (String w : name.toLowerCase(Locale.ROOT).split("[\\s.]+")) if (w.length() >= 3 && l.contains(w)) return true;
        return false;
    }

    private static void blank(StringBuilder sb, int from, int to) {
        for (int k = from; k < to; k++) sb.setCharAt(k, ' ');
    }

    /** Plain spaces and dashes, no zero-width padding, no WhatsApp *bold* / _italic_ markers. */
    static String clean(String s) {
        String t = s.length() > MAX_TEXT ? s.substring(0, MAX_TEXT) : s;
        t = t.replace('\u00A0', ' ').replace('\u202F', ' ').replace('\u2013', '-').replace('\u2014', '-').replace('\u2011', '-')
                .replace('\u2010', '-').replace('\u2212', '-').replaceAll("[\\u200B-\\u200F\\u2060\\uFEFF\\u00AD]", "")
                .replace("\r\n", "\n").replace('\r', '\n');
        return t.replaceAll("(?<![\\w*])[*_~]+(?=\\S)|(?<=\\S)[*_~]+(?![\\w*])", "");
    }
}
