package com.jobhunter.web;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.jobhunter.security.SecurityConfig;
import com.jobhunter.util.RefusalLog;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * The first gate for every request (it runs before Spring Security):
 * 1. Host check: only requests addressed to this app's own names are answered (blocks DNS-rebinding attacks).
 *    localhost / 127.0.0.1 / [::1] with the server port always work; an online deployment adds its domain
 *    in jobhunter.allowed-hosts.
 * 2. Origin check: a request that changes something and comes from a browser must come from a page of this app.
 *    It backs up Spring Security's CSRF token (see security/SecurityConfig): cookies are shared by every port
 *    of a host, so a page of another program on this PC (say localhost:3000) could read the XSRF-TOKEN cookie,
 *    but the browser still names that page in the Origin header, and a page cannot change it.
 * 3. Safety headers on every response, including a strict Content-Security-Policy: pages may only load scripts,
 *    styles and images from this app (no inline script or style), which blunts injected HTML.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class LocalGuardFilter extends OncePerRequestFilter {

    static final String ALLOWED_HOSTS_PROPERTY = "jobhunter.allowed-hosts";
    public static final String CONTENT_SECURITY_POLICY = "default-src 'self'; img-src 'self' data:; style-src 'self'; "
            + "script-src 'self'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'";
    /**
     * No address is ever sent to other websites (as with "no-referrer"), but our own pages keep their Origin header:
     * with "no-referrer" a browser sends "Origin: null" for a form such as the login page's.
     */
    static final String REFERRER_POLICY = "same-origin";
    /** Methods that only read; every other method changes something. */
    private static final Set<String> READ_ONLY_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");
    private static final Pattern WEB_SCHEME = Pattern.compile("^https?://");

    private final int port;
    private final Set<String> allowedHosts;

    @Autowired
    public LocalGuardFilter(@Value("${server.port:8080}") int port, Environment environment) {
        // Binder reads both a YAML list and a comma-separated value
        this(port, Binder.get(environment).bind(ALLOWED_HOSTS_PROPERTY, Bindable.listOf(String.class)).orElse(List.of()));
    }

    /** @param extraHosts more host names to answer, e.g. "jobs.example.com" (add ":port" when it is not 80 / 443) */
    public LocalGuardFilter(int port, List<String> extraHosts) {
        this.port = port;
        Set<String> hosts = new HashSet<>(Set.of("localhost:" + port, "127.0.0.1:" + port, "[::1]:" + port));
        for (String host : extraHosts) {
            if (host != null && !host.isBlank()) hosts.add(host.trim().toLowerCase(Locale.ROOT));
        }
        this.allowedHosts = Set.copyOf(hosts);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        // First of all, so that the refusals below carry them too
        res.setHeader("Referrer-Policy", REFERRER_POLICY);
        res.setHeader("X-Content-Type-Options", "nosniff");
        res.setHeader("X-Frame-Options", "DENY");
        res.setHeader("Content-Security-Policy", CONTENT_SECURITY_POLICY);
        String host = req.getHeader("Host");
        if (host == null || !allowedHosts.contains(host.toLowerCase(Locale.ROOT))) {
            refuse(req, res, "Open the dashboard at http://localhost:" + port);
            return;
        }
        if (!READ_ONLY_METHODS.contains(req.getMethod()) && !isSentByThisApp(req.getHeader("Origin"))) {
            refuse(req, res, "Request refused: it was not sent by a page of this app");
            return;
        }
        chain.doFilter(req, res);
    }

    /**
     * True when the Origin header names one of this app's own addresses, e.g. "http://localhost:8080".
     * "null" (a sandboxed or hidden page) is refused. No Origin at all means the request does not come from a
     * browser page (or from a very old browser): then the CSRF token alone decides.
     */
    private boolean isSentByThisApp(String origin) {
        if (origin == null) return true;
        String originHost = WEB_SCHEME.matcher(origin.trim().toLowerCase(Locale.ROOT)).replaceFirst("");
        return allowedHosts.contains(originHost);
    }

    /**
     * 403 with the reason, also written to the log (the Host and Origin values themselves are not written).
     * A refusal never reaches Spring Security, which adds the other safety headers of a normal answer: they are set here.
     */
    private static void refuse(HttpServletRequest req, HttpServletResponse res, String reason) throws IOException {
        RefusalLog.write(req, HttpServletResponse.SC_FORBIDDEN, reason);
        res.setHeader("Permissions-Policy", SecurityConfig.PERMISSIONS_POLICY);
        res.setHeader("Cache-Control", "no-store");
        res.sendError(HttpServletResponse.SC_FORBIDDEN, reason);
    }
}
