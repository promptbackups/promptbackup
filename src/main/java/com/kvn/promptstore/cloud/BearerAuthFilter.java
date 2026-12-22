package com.kvn.promptstore.cloud;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The cloud edition's door. Deny by default: only the addresses listed here exist, so a desktop feature (server folders,
 * this PC's files, state shared by everyone) stays closed until someone opens it on purpose. {@code /mcp} and
 * {@code /api} need a live token and run in that account's schema.
 */
class BearerAuthFilter extends OncePerRequestFilter {

    private static final Pattern ACCOUNT_PATHS = Pattern.compile("/mcp|/api/(?:prompts|workspaces|notebooks|notes"
            + "|conversations|highlights|code|checklists|tags|templates|saved-searches|secrets|suggestions|trash"
            + "|recap|attachments|ai-reads)(?:/.*)?");
    /** The pages and their files: the same for everyone, no data in them. */
    private static final Pattern PUBLIC_PATHS = Pattern.compile("/|/[A-Za-z0-9_-]+\\.(?:html|js|css|svg|png|ico)"
            + "|/webjars/[A-Za-z0-9_./-]+|/actuator/health");

    private final TokenService tokens;
    private final AccountSchemas schemas;
    private final Set<Long> ready = ConcurrentHashMap.newKeySet();

    BearerAuthFilter(TokenService tokens, AccountSchemas schemas) {
        this.tokens = tokens;
        this.schemas = schemas;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // the container's decoded, normalised path: what the request is really routed by
        String path = request.getServletPath() + (request.getPathInfo() == null ? "" : request.getPathInfo());
        if (PUBLIC_PATHS.matcher(path).matches() && !path.contains("..")) {
            chain.doFilter(request, response);
            return;
        }
        if (!ACCOUNT_PATHS.matcher(path).matches()) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        Optional<Account> account = bearer(request).flatMap(tokens::verify);
        if (account.isEmpty()) {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        long id = account.get().id();
        if (!ready.contains(id)) {
            schemas.create(id); // once per start: also brings an older account up to date
            ready.add(id);
        }
        try {
            Tenant.call(AccountSchemas.name(id), () -> {
                try {
                    chain.doFilter(request, response);
                } catch (IOException | ServletException e) {
                    throw new Passed(e);
                }
                return null;
            });
        } catch (Passed e) {
            if (e.getCause() instanceof IOException io) {
                throw io;
            }
            throw (ServletException) e.getCause();
        }
    }

    private static Optional<String> bearer(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        return header != null && header.regionMatches(true, 0, "Bearer ", 0, 7)
                ? Optional.of(header.substring(7).strip())
                : Optional.empty();
    }

    /** Carries a checked exception out of the tenant block. */
    private static final class Passed extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Passed(Exception cause) {
            super(cause);
        }
    }
}
