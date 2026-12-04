package com.kvn.promptstore.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The app is unauthenticated, so it only answers local callers: a browser {@code Origin} (if present) and the
 * {@code Host} header must name an allowed host (default localhost / 127.0.0.1 / ::1, any port). This stops web pages
 * from planting notes through cross-origin "simple" POSTs to {@code /mcp} (a stored prompt-injection path into
 * agents) and DNS-rebinding reads. CLI MCP clients (Claude Code, VS Code) send no Origin and a localhost Host.
 * Exact extra origins (e.g. the PromptBackup Chrome extension, {@code chrome-extension://<pinned id>}) are listed in
 * {@code promptstore.allowed-origins}.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class LocalOriginFilter extends OncePerRequestFilter {

    private final Set<String> allowedHosts;
    private final Set<String> allowedOrigins;

    public LocalOriginFilter(@Value("${promptstore.allowed-hosts:localhost,127.0.0.1,[::1],::1}") String allowedHosts,
            @Value("${promptstore.allowed-origins:}") String allowedOrigins) {
        this.allowedHosts = split(allowedHosts);
        this.allowedOrigins = split(allowedOrigins);
    }

    private static Set<String> split(String csv) {
        return Arrays.stream(csv.split(","))
                .map(h -> h.strip().toLowerCase(Locale.ROOT))
                .filter(h -> !h.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String host = request.getHeader("Host");
        String hostName = host == null || host.isBlank() ? request.getServerName() : hostName(host);
        if (!allowed(hostName)) {
            reject(response, "PromptBackup only answers requests addressed to this computer (localhost), not to \""
                    + host + "\"");
            return;
        }
        String origin = request.getHeader("Origin");
        // "Origin: null" (sandboxed iframes, data:/file: pages) is a foreign page too — no legitimate client sends it
        if (origin != null && !origin.isBlank() && !allowedOrigins.contains(origin.strip().toLowerCase(Locale.ROOT))
                && !allowed(originHost(origin))) {
            reject(response, "PromptBackup only accepts requests from its own page on this computer, not from a page on \""
                    + origin + "\"");
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean allowed(String hostName) {
        return hostName != null && allowedHosts.contains(hostName.toLowerCase(Locale.ROOT));
    }

    /** "localhost:18080" → "localhost", "[::1]:18080" → "[::1]". */
    static String hostName(String hostHeader) {
        String h = hostHeader.strip();
        if (h.startsWith("[")) {
            int end = h.indexOf(']');
            return end < 0 ? h : h.substring(0, end + 1);
        }
        int colon = h.indexOf(':');
        return colon < 0 ? h : h.substring(0, colon);
    }

    private static String originHost(String origin) {
        try {
            String host = URI.create(origin.strip()).getHost();
            return host == null ? null : host;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static void reject(HttpServletResponse response, String detail) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.getWriter().write("{\"status\":403,\"title\":\"Forbidden\",\"detail\":\""
                + detail.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}");
    }
}
