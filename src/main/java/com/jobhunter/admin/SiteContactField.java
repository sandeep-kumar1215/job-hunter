package com.jobhunter.admin;

import java.util.List;
import java.util.Locale;

/**
 * The fields of the site's contact details (Admin → Settings → Contact details), in the order the footer and the
 * Contact page show them. Each one knows its AppSetting ("site.contact." + key), its label, how long it may be, an
 * example and a hint for the admin's form, how it is checked (Kind) and, for a link, the websites it may point to
 * (none listed = any https address). SiteContactService does the checking.
 */
public enum SiteContactField {

    NAME("name", "Name", Kind.TEXT, 80, "Priya Sharma",
            "Your name as visitors should see it."),
    ABOUT("about", "About", Kind.TEXT, 200, "Java developer in Bengaluru · happy to help with your job search",
            "One short line about you, shown next to your name."),
    EMAIL("email", "E-mail", Kind.EMAIL, 254, "priya@example.com",
            "Opens the visitor's e-mail app."),
    PHONE("phone", "Phone", Kind.PHONE, 25, "+91 98765 43210",
            "Digits, spaces or dashes; + and the country code for callers from abroad."),
    WHATSAPP("whatsapp", "WhatsApp", Kind.WHATSAPP, 25, "+91 98765 43210",
            "With + and the country code: the link opens a WhatsApp chat with this number."),
    LINKEDIN("linkedin", "LinkedIn", Kind.LINK, 300, "https://www.linkedin.com/in/your-name",
            "The address of your profile, on linkedin.com.", "linkedin.com"),
    INSTAGRAM("instagram", "Instagram", Kind.LINK, 300, "https://www.instagram.com/your-name",
            "The address of your profile, on instagram.com.", "instagram.com"),
    X("x", "X (Twitter)", Kind.LINK, 300, "https://x.com/your-name",
            "The address of your profile, on x.com or twitter.com.", "x.com", "twitter.com"),
    GITHUB("github", "GitHub", Kind.LINK, 300, "https://github.com/your-name",
            "The address of your profile, on github.com.", "github.com"),
    YOUTUBE("youtube", "YouTube", Kind.LINK, 300, "https://www.youtube.com/@your-channel",
            "The address of your channel, on youtube.com.", "youtube.com", "youtu.be"),
    WEBSITE("website", "Website", Kind.LINK, 300, "https://your-site.example",
            "Any https:// address of yours.");

    /** How a field is checked, and the kind of input box the admin's form shows for it. */
    public enum Kind {
        TEXT("text"), EMAIL("email"), PHONE("tel"), WHATSAPP("tel"), LINK("url");

        private final String inputType;

        Kind(String inputType) {
            this.inputType = inputType;
        }

        public String inputType() {
            return inputType;
        }
    }

    /** The AppSetting name of a field is this plus its key, e.g. "site.contact.linkedin". */
    static final String SETTING_PREFIX = "site.contact.";

    private final String key;
    private final String label;
    private final Kind kind;
    private final int maxLength;
    private final String example;
    private final String hint;
    private final List<String> hosts;

    SiteContactField(String key, String label, Kind kind, int maxLength, String example, String hint, String... hosts) {
        this.key = key;
        this.label = label;
        this.kind = kind;
        this.maxLength = maxLength;
        this.example = example;
        this.hint = hint;
        this.hosts = List.of(hosts);
    }

    public String key() { return key; }
    public String label() { return label; }
    public Kind kind() { return kind; }
    public int maxLength() { return maxLength; }
    public String example() { return example; }
    public String hint() { return hint; }
    /** The websites a link may point to, e.g. linkedin.com (its subdomains too, like www.linkedin.com); empty = any. */
    public List<String> hosts() { return hosts; }

    String settingName() {
        return SETTING_PREFIX + key;
    }

    /** True for a link to a profile or site: the footer shows it as a round icon (e-mail and phones show their text). */
    public boolean isLink() {
        return kind == Kind.LINK;
    }

    /** True when a link may point to this host: one of hosts() itself or a subdomain of it (never "linkedin.com.evil.example"). */
    boolean allowsHost(String host) {
        if (hosts.isEmpty()) return true;
        String lowerHost = host.toLowerCase(Locale.ROOT);
        for (String allowed : hosts) {
            if (lowerHost.equals(allowed) || lowerHost.endsWith("." + allowed)) return true;
        }
        return false;
    }
}
