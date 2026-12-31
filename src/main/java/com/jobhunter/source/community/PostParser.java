package com.jobhunter.source.community;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.jobhunter.util.Text;

/**
 * Pulls job facts out of free-text posts (posts forwarded to your Telegram bot, WhatsApp messages you paste):
 * links, "Company: ...", "Location: ...", "Role: ..." lines and a readable title.
 */
public final class PostParser {

    public record Post(String title, String company, String location, List<String> links, String text) {}

    private static final Pattern URL = Pattern.compile("(https?://[^\\s<>\"')\\]]+|mailto:[^\\s<>\"')\\]]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern COMPANY = Pattern.compile("(?im)^\\W*(?:company(?: name)?|organi[sz]ation|employer|client)\\s*[:\\-–]\\s*(.+)$");
    private static final Pattern LOCATION = Pattern.compile("(?im)^\\W*(?:job )?(?:location|loc|city|work location|place of work)\\s*[:\\-–]\\s*(.+)$");
    private static final Pattern ROLE = Pattern.compile("(?im)^\\W*(?:(?:job\\s+)?(?:role|position|profile|designation|title|post|opening|vacancy)"
            + "(?:\\s+name)?|hiring\\s+for|we are hiring for|requirement)\\s*[:\\-–]\\s*(.+)$");
    private static final Pattern HIRING = Pattern.compile("([A-Z][\\w&.' -]{1,40}?)\\s+(?:is\\s+)?(?:[Hh]iring|HIRING|[Rr]ecruiting)\\b");
    private static final Pattern NOT_A_COMPANY = Pattern.compile("(?i)^(we|we are|we're|urgent|urgently|now|immediate|immediately|actively|"
            + "currently|off campus|on campus|mass|bulk|walk[- ]?in|freshers?|our client|company|massive|huge|top|mnc|it company|"
            + "startup|job|jobs|alert|new|latest|update|hot|direct|exciting)\\b|^(?:\\W|\\d)");
    /** Lines that are greetings or banners, never a job title. */
    private static final Pattern NOT_A_TITLE = Pattern.compile("(?i)^(dear|greetings|hello|hi|hey|good (morning|afternoon|evening)|"
            + "urgent|hiring alert|job alert|we are hiring|we're hiring|hiring now|job opening|jobs? update|share|forward|"
            + "interested candidates|kindly|please|note)\\b");
    /** Words that make a line look like a role ("Java Developer", "SDE-2", "Salesforce Admin"). */
    private static final Pattern ROLE_WORDS = Pattern.compile("(?i)\\b(developer|engineer|sde|sdet|programmer|architect|analyst|"
            + "consultant|administrator|admin|lead|manager|intern|tester|qa|devops|designer|specialist|associate)\\b");
    /** WhatsApp export / copy headers: "[21/12/26, 10:15 am] Name:" or "21/12/2026, 10:15 - Name:". */
    private static final Pattern WA_HEADER = Pattern.compile("(?m)^\\[?\\d{1,2}[/.-]\\d{1,2}[/.-]\\d{2,4},? \\d{1,2}:\\d{2}");

    private PostParser() {}

    public static Post parse(String text) {
        String t = text == null ? "" : text.replace("\r", "");
        Set<String> links = new LinkedHashSet<>();
        Matcher m = URL.matcher(t);
        while (m.find()) links.add(trimPunct(m.group(1)));
        Matcher e = EMAIL.matcher(t);
        while (e.find()) {
            String addr = e.group();
            if (links.stream().noneMatch(l -> l.contains(addr))) links.add("mailto:" + addr);
        }
        String company = group(COMPANY, t);
        String location = group(LOCATION, t);
        String role = group(ROLE, t);
        if (company.isBlank()) {
            Matcher h = HIRING.matcher(t);
            while (h.find()) {
                String c = h.group(1).trim();
                // "We are hiring", "Urgent hiring", "Off Campus hiring" are not company names
                if (!NOT_A_COMPANY.matcher(c).find()) { company = c; break; }
            }
        }
        String title = role;
        if (title.isBlank()) {
            String firstUsable = "";
            for (String line : t.split("\n")) {
                String clean = URL.matcher(line).replaceAll("").replaceAll("[^\\p{L}\\p{N}&/()+#.,:|' -]", " ").replaceAll("\\s+", " ").trim();
                if (clean.length() < 6 || NOT_A_TITLE.matcher(clean).find()) continue;
                if (firstUsable.isEmpty()) firstUsable = clean;
                if (ROLE_WORDS.matcher(clean).find()) { title = clean; break; } // prefer a line that names a role
            }
            if (title.isBlank()) title = firstUsable;
        }
        return new Post(Text.cut(title, 200), Text.cut(company, 120), Text.cut(location, 200), new ArrayList<>(links), t);
    }

    private static String group(Pattern p, String t) {
        Matcher m = p.matcher(t);
        return m.find() ? m.group(1).replaceAll("\\s+", " ").trim() : "";
    }

    private static String trimPunct(String url) {
        String u = url;
        while (!u.isEmpty() && ".,;:!?*".indexOf(u.charAt(u.length() - 1)) >= 0) u = u.substring(0, u.length() - 1);
        return u;
    }

    /**
     * Splits a long paste into separate posts. With WhatsApp time stamps, each stamp starts a new message.
     * Otherwise blank lines separate parts, and a part without any link is joined to the next part that has one
     * (a post's blank lines must not cut it into pieces).
     */
    public static List<String> splitMessages(String text) {
        String t = text == null ? "" : text.replace("\r", "");
        List<String> chunks = new ArrayList<>();
        if (WA_HEADER.matcher(t).find()) {
            for (String c : t.split("\n(?=\\[?\\d{1,2}[/.-]\\d{1,2}[/.-]\\d{2,4},? \\d{1,2}:\\d{2})")) if (!c.isBlank()) chunks.add(c.trim());
            return chunks;
        }
        StringBuilder pending = new StringBuilder();
        for (String c : t.split("\n\\s*\n")) {
            if (c.isBlank()) continue;
            if (pending.length() > 0) pending.append("\n\n");
            pending.append(c.trim());
            if (URL.matcher(c).find() || EMAIL.matcher(c).find()) {
                chunks.add(pending.toString());
                pending.setLength(0);
            }
        }
        if (pending.length() > 0) {
            if (chunks.isEmpty()) chunks.add(pending.toString());
            else chunks.set(chunks.size() - 1, chunks.get(chunks.size() - 1) + "\n\n" + pending);
        }
        return chunks;
    }
}
