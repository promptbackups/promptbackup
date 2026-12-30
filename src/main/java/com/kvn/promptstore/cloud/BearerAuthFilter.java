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
            + "|recap|attachments|ai-reads|sync)(?:/.*)?");
    /** The pages and their files: the same for everyone, no data in them. */
    private static final Pattern PUBLIC_PATHS = Pattern.compile("/[A-Za-z0-9_-]+\\.(?:html|js|css|svg|png|ico)"
            + "|/webjars/[A-Za-z0-9_./-]+|/actuator/(?:health|info)");

    /** Request attribute: the signed-in {@link Account}. */
    static final String ACCOUNT = "promptstore.account";
    private static final int REQUESTS_A_MINUTE = 300;
    private static final int SIGN_INS_A_MINUTE = 30;
    /** Billing requests reach Razorpay: far fewer are enough for a person. */
    private static final int BILLING_A_MINUTE = 30;
    private final ConcurrentHashMap<Long, long[]> billingRate = new ConcurrentHashMap<>();

    private final SessionService sessions;
    private final ConcurrentHashMap<Long, long[]> rate = new ConcurrentHashMap<>();
    private final TokenService tokens;
    private final AccountSchemas schemas;

    private final Set<String> blocked;
    private final ConcurrentHashMap<String, long[]> signIns = new ConcurrentHashMap<>();

    BearerAuthFilter(TokenService tokens, SessionService sessions, AccountSchemas schemas, Set<String> blocked) {
        this.blocked = blocked;
        this.sessions = sessions;
        this.tokens = tokens;
        this.schemas = schemas;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // the container's decoded, normalised path: what the request is really routed by
        String path = request.getServletPath() + (request.getPathInfo() == null ? "" : request.getPathInfo());
        secure(response);
        if (path.equals("/") || path.equals("/index.html")) {
            // the app is useless signed out: send the visitor to sign in
            if (sessionCookie(request).flatMap(sessions::verify).isEmpty()) {
                response.sendRedirect("/signin.html");
                return;
            }
            chain.doFilter(request, response);
            return;
        }
        if ((path.equals("/api/session") || path.equals(DesktopSignInController.TOKEN))
                && tooManyThisMinute(signIns, address(request), SIGN_INS_A_MINUTE)) {
            response.sendError(429, "Too many sign-in attempts; wait a minute.");
            return;
        }
        // the scheduler's own sign-in is checked there, and Razorpay's signature by the webhook
        // a desktop signing in proves itself with its one-time code, or its own token, checked there
        // the website's question carries the person's Firebase ID token, checked and limited there
        if (path.equals("/api/session") || path.equals("/internal/jobs") || path.equals(BillingController.WEBHOOK)
                || path.equals(DesktopSignInController.TOKEN) || path.equals(AccountController.LOOKUP)
                || (path.startsWith("/legal/") && !path.contains("..")) // for anyone to read
                || (PUBLIC_PATHS.matcher(path).matches() && !path.contains(".."))) {
            chain.doFilter(request, response);
            return;
        }
        boolean profile = path.equals("/api/account") || path.startsWith("/api/account/");
        if (!profile && !ACCOUNT_PATHS.matcher(path).matches()) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        // a token that is sent but wrong is refused, not replaced by the cookie; tokens never manage the account
        Optional<String> bearer = bearer(request);
        boolean sync = path.equals("/api/sync") || path.startsWith("/api/sync/");
        // removing the cloud copy signs computers out and empties a lot at once: never for an AI tool's token
        boolean removal = path.equals("/api/sync/remove-made") || path.equals("/api/sync/remove-names");
        Optional<Account> account = bearer.isPresent()
                ? (profile ? Optional.empty() : bearer.flatMap(token -> removal
                        ? tokens.verifyComputer(token) : tokens.verify(token, sync)))
                : sessionCookie(request).flatMap(sessions::verify);
        // blocking an address locks its tokens and sessions out too
        account = account.filter(a -> !blocked.contains(a.email().toLowerCase(java.util.Locale.ROOT)));
        if (account.isEmpty()) {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        if (tooMany(rate, account.get().id(), REQUESTS_A_MINUTE) || path.startsWith("/api/account/billing")
                && tooMany(billingRate, account.get().id(), BILLING_A_MINUTE)) {
            response.setHeader(HttpHeaders.RETRY_AFTER, "60");
            response.sendError(429, "Too many requests; wait a minute and try again.");
            return;
        }
        request.setAttribute(ACCOUNT, account.get());
        if (profile) {
            chain.doFilter(request, response);
            return;
        }
        long id = account.get().id();
        schemas.prepare(id); // also brings an older account up to date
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

    /** Fixed one-minute window per account. */
    private static boolean tooMany(ConcurrentHashMap<Long, long[]> rate, long account, int most) {
        long minute = System.currentTimeMillis() / 60_000;
        long[] window = rate.compute(account, (id, w) -> w == null || w[0] != minute
                ? new long[] {minute, 1} : new long[] {minute, w[1] + 1});
        return window[1] > most;
    }

    /** The caller's address: Cloud Run appends it last to X-Forwarded-For, so earlier entries don't count. */
    static String address(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        return forwarded == null ? request.getRemoteAddr()
                : forwarded.substring(forwarded.lastIndexOf(',') + 1).strip();
    }

    /** Fixed one-minute window per key; earlier minutes are dropped. */
    static boolean tooManyThisMinute(ConcurrentHashMap<String, long[]> windows, String key, int most) {
        long minute = System.currentTimeMillis() / 60_000;
        windows.values().removeIf(w -> w[0] != minute);
        return windows.compute(key,
                (k, w) -> w == null ? new long[] {minute, 1} : new long[] {minute, w[1] + 1})[1] > most;
    }

    /** The headers every answer carries; put back by whoever resets one. */
    static void secure(HttpServletResponse response) {
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Referrer-Policy", "strict-origin-when-cross-origin");
        response.setHeader("Strict-Transport-Security", "max-age=31536000");
    }

    static Optional<String> sessionCookie(HttpServletRequest request) {
        if (request.getCookies() == null) {
            return Optional.empty();
        }
        return java.util.Arrays.stream(request.getCookies())
                .filter(c -> c.getName().equals(SessionService.COOKIE))
                .map(jakarta.servlet.http.Cookie::getValue)
                .findFirst();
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
