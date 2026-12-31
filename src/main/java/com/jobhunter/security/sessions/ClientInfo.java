package com.jobhunter.security.sessions;

import java.util.Locale;

import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Where a request comes from, as the Devices list and the sign-in history show it: the network address and
 * "Chrome on Windows" (read from the browser's User-Agent header; a rough guess is enough, it only helps a person
 * recognise his own devices).
 */
public record ClientInfo(String address, String device) {

    static final String UNKNOWN_DEVICE = "Unknown device";
    private static final int MAX_DEVICE_LENGTH = 120;
    private static final int MAX_ADDRESS_LENGTH = 64;

    /** Used when there is no request, e.g. in a background job. */
    public static final ClientInfo NONE = new ClientInfo(null, UNKNOWN_DEVICE);

    public static ClientInfo of(HttpServletRequest request) {
        if (request == null) return NONE;
        return new ClientInfo(cut(request.getRemoteAddr(), MAX_ADDRESS_LENGTH),
                cut(describe(request.getHeader("User-Agent")), MAX_DEVICE_LENGTH));
    }

    /**
     * The request being handled right now (Spring keeps it for the thread), for code that gets no request,
     * such as the listener of Spring Security's "wrong password" events.
     */
    public static ClientInfo current() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servlet) return of(servlet.getRequest());
        return NONE;
    }

    /** "Chrome on Windows", "Safari on iOS", ... or "Unknown device". */
    static String describe(String userAgent) {
        if (userAgent == null || userAgent.isBlank()) return UNKNOWN_DEVICE;
        String browser = browser(userAgent);
        String system = system(userAgent);
        if (browser == null && system == null) return UNKNOWN_DEVICE;
        if (browser == null) return "A browser on " + system;
        return system == null ? browser : browser + " on " + system;
    }

    /** Order matters: Edge and Opera also say "Chrome", and Chrome also says "Safari". */
    private static String browser(String userAgent) {
        if (userAgent.contains("Edg/") || userAgent.contains("EdgA/") || userAgent.contains("EdgiOS/")) return "Edge";
        if (userAgent.contains("OPR/") || userAgent.contains("Opera")) return "Opera";
        if (userAgent.contains("SamsungBrowser/")) return "Samsung Internet";
        if (userAgent.contains("Firefox/") || userAgent.contains("FxiOS/")) return "Firefox";
        if (userAgent.contains("Chrome/") || userAgent.contains("CriOS/")) return "Chrome";
        if (userAgent.contains("Safari/")) return "Safari";
        return null;
    }

    private static String system(String userAgent) {
        String text = userAgent.toLowerCase(Locale.ROOT);
        if (text.contains("windows")) return "Windows";
        if (text.contains("android")) return "Android";
        if (text.contains("iphone") || text.contains("ipad")) return "iOS";
        if (text.contains("mac os x") || text.contains("macintosh")) return "macOS";
        if (text.contains("cros")) return "ChromeOS";
        if (text.contains("linux")) return "Linux";
        return null;
    }

    private static String cut(String text, int maxLength) {
        if (text == null) return null;
        return text.length() <= maxLength ? text : text.substring(0, maxLength);
    }
}
