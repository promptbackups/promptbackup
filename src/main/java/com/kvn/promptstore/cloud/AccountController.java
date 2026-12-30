package com.kvn.promptstore.cloud;

import com.kvn.promptstore.backup.BackupService;
import com.kvn.promptstore.billing.Subscriptions;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.CacheControl;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Sign-in ({@code /api/session}) and the profile page's requests ({@code /api/account...}). The filter lets the latter
 * through for a signed-in browser only, never for an API token.
 */
@RestController
@org.springframework.context.annotation.Profile("cloud")
class AccountController {

    /** Where the website asks about an account (see {@link #lookUp}). */
    static final String LOOKUP = "/api/cloud-account";

    record SignIn(String idToken) {
    }

    record NewToken(String name) {
    }

    record TokenRow(long id, String name, Instant createdAt, Instant lastUsedAt) {
    }

    private final JdbcClient jdbc;
    private final JwtDecoder decoder;
    private final AccountStore accounts;
    private final SessionService sessions;
    private final TokenService tokens;
    private final AccountSchemas schemas;
    private final BackupService backups;
    private final Set<String> blocked;
    private final int maxAccounts;
    private final AccountDeletion deletion;
    private final Subscriptions subscriptions;
    private final java.util.concurrent.Semaphore exporting = new java.util.concurrent.Semaphore(1);
    /** The website's question ({@link #lookUp}): so many a minute for a person, or failing from one address. */
    private static final int LOOKUPS_A_MINUTE = 30;
    private final ConcurrentHashMap<String, long[]> lookUps = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, long[]> failedLookUps = new ConcurrentHashMap<>();

    static final String BLOCKED = "This address can't use PromptBackup Cloud. If that is a mistake, write to us: "
            + "https://promptbackups.com/contact";

    AccountController(JdbcClient jdbc, JwtDecoder decoder, AccountStore accounts, SessionService sessions,
            TokenService tokens, AccountSchemas schemas, BackupService backups, Set<String> blockedEmails,
            AccountDeletion deletion, Subscriptions subscriptions,
            @Value("${promptstore.cloud.max-accounts:100}") int maxAccounts) {
        this.maxAccounts = maxAccounts;
        this.subscriptions = subscriptions;
        this.deletion = deletion;
        this.jdbc = jdbc;
        this.decoder = decoder;
        this.accounts = accounts;
        this.sessions = sessions;
        this.tokens = tokens;
        this.schemas = schemas;
        this.backups = backups;
        this.blocked = blockedEmails;
    }

    @PostMapping("/api/session")
    ResponseEntity<Object> signIn(@RequestBody SignIn body) {
        Jwt jwt = verified(body.idToken());
        if (jwt == null) {
            return refuse(HttpStatus.UNAUTHORIZED, "That sign-in didn't check out. Try again.");
        }
        String email = jwt.getClaimAsString("email");
        if (email == null || !Boolean.TRUE.equals(jwt.getClaimAsBoolean("email_verified"))) {
            return refuse(HttpStatus.FORBIDDEN, "Confirm your email address first: open the link we sent you.");
        }
        if (blocked.contains(email.toLowerCase(Locale.ROOT))) {
            return refuse(HttpStatus.FORBIDDEN, BLOCKED);
        }
        Optional<Account> mine = accounts.signIn(jwt.getSubject(), email, maxAccounts);
        if (mine.isEmpty()) {
            return refuse(HttpStatus.FORBIDDEN, "PromptBackup Cloud isn't taking new accounts right now. Try again "
                    + "later, or use PromptBackup on your own computer: https://promptbackups.com");
        }
        Account account = mine.get();
        schemas.prepare(account.id());
        return cookie(sessions.start(account.id()), SessionService.LIFETIME.toSeconds());
    }

    /**
     * For promptbackups.com, before it deletes a sign-in that the two share: whether the person this Firebase ID token
     * names has a cloud account, and a subscription that can still charge. It makes nothing, and answers for people
     * who are blocked too: their account is still here. Never cached: an old "no" would cost someone their sign-in.
     *
     * <p>The website's one function asks for everyone, so the limit is the person's, after their token checked out.
     * Only tokens that fail are counted by address, and that count never stops a good one.
     */
    @GetMapping(LOOKUP)
    ResponseEntity<Object> lookUp(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String header,
            HttpServletRequest request) {
        Jwt jwt = header != null && header.startsWith("Bearer ") ? verified(header.substring(7)) : null;
        if (jwt == null) {
            return BearerAuthFilter.tooManyThisMinute(failedLookUps, BearerAuthFilter.address(request),
                    LOOKUPS_A_MINUTE) ? slowDown()
                    : refuse(HttpStatus.UNAUTHORIZED, "That sign-in didn't check out. Sign in again.");
        }
        if (BearerAuthFilter.tooManyThisMinute(lookUps, jwt.getSubject(), LOOKUPS_A_MINUTE)) {
            return slowDown();
        }
        Optional<Long> account = accounts.idOf(jwt.getSubject());
        boolean paying = account.map(subscriptions::mayStillCharge).orElse(false);
        var answer = new LinkedHashMap<String, Object>();
        answer.put("account", account.isPresent());
        answer.put("paying", paying);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(answer);
    }

    @DeleteMapping("/api/session")
    ResponseEntity<Object> signOut(HttpServletRequest request) {
        BearerAuthFilter.sessionCookie(request).ifPresent(sessions::end);
        return cookie("", 0);
    }

    @GetMapping("/api/account")
    Map<String, Object> account(@RequestAttribute(BearerAuthFilter.ACCOUNT) Account me) {
        String phone = jdbc.sql("select coalesce(phone, '') from cloud.account where id = ?").param(me.id())
                .query(String.class).single();
        List<TokenRow> list = jdbc.sql("""
                select id, name, created_at, last_used_at from cloud.api_token
                where account_id = ? and revoked_at is null order by id desc""")
                .param(me.id())
                .query((rs, n) -> {
                    OffsetDateTime used = rs.getObject("last_used_at", OffsetDateTime.class);
                    return new TokenRow(rs.getLong("id"), rs.getString("name"),
                            rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                            used == null ? null : used.toInstant());
                })
                .list();
        return Map.of("email", me.email(), "phone", phone, "tokens", list);
    }

    @PostMapping("/api/account/tokens")
    ResponseEntity<Object> newToken(@RequestAttribute(BearerAuthFilter.ACCOUNT) Account me,
            @RequestBody NewToken body) {
        String name = body.name() == null ? "" : body.name().strip();
        if (name.isEmpty() || name.length() > 60) {
            return refuse(HttpStatus.BAD_REQUEST, "Name the token, in 60 characters or fewer.");
        }
        return ResponseEntity.ok(Map.of("token", tokens.issue(me.id(), name)));
    }

    @DeleteMapping("/api/account/tokens/{id}")
    ResponseEntity<Object> revoke(@RequestAttribute(BearerAuthFilter.ACCOUNT) Account me, @PathVariable long id) {
        return tokens.revoke(me.id(), id) ? ResponseEntity.noContent().build()
                : refuse(HttpStatus.NOT_FOUND, "No such token.");
    }

    /** The number is whatever Firebase verified by SMS for this same person; the browser can't just type one in. */
    @PutMapping("/api/account/phone")
    ResponseEntity<Object> phone(@RequestAttribute(BearerAuthFilter.ACCOUNT) Account me, @RequestBody SignIn body) {
        Jwt jwt = verified(body.idToken());
        if (jwt == null || !me.subject().equals(jwt.getSubject())) {
            return refuse(HttpStatus.FORBIDDEN, "That verification isn't for this account.");
        }
        String phone = jwt.getClaimAsString("phone_number");
        if (phone == null) {
            return refuse(HttpStatus.BAD_REQUEST, "Verify the number with the code first.");
        }
        jdbc.sql("update cloud.account set phone = ? where id = ?").params(phone, me.id()).update();
        return ResponseEntity.noContent().build();
    }

    /** Whether a download can start now: the page asks first, so it can say why not. */
    @GetMapping("/api/account/export/ready")
    ResponseEntity<Object> exportReady() {
        return exporting.availablePermits() > 0 ? ResponseEntity.noContent().build() : anotherDownload();
    }

    /**
     * Everything the account holds, in the format the desktop edition restores. When it fails before any of it was
     * sent, the answer is an error; after that the connection is cut, so the browser says the download failed.
     */
    @GetMapping("/api/account/export")
    ResponseEntity<Object> export(@RequestAttribute(BearerAuthFilter.ACCOUNT) Account me,
            HttpServletResponse response) {
        // one export at a time: it reads everything the account holds into memory
        if (!exporting.tryAcquire()) {
            return anotherDownload();
        }
        // written on this thread, which is bound to the account
        try {
            schemas.prepare(me.id()); // the first request after an upgrade may be this one
            response.setContentType("application/gzip");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                    "attachment; filename=\"promptbackup-export.json.gz\"");
            Tenant.call(AccountSchemas.name(me.id()), () -> {
                try {
                    backups.writeGzip(response.getOutputStream());
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
                return null;
            });
            return null; // written already
        } catch (RuntimeException | Error e) {
            if (!response.isCommitted()) {
                response.reset(); // nothing was sent: answered as an error, not offered as a file
                BearerAuthFilter.secure(response);
            }
            throw e;
        } finally {
            exporting.release();
        }
    }

    @DeleteMapping("/api/account")
    ResponseEntity<Object> delete(@RequestAttribute(BearerAuthFilter.ACCOUNT) Account me) {
        deletion.delete(me.id());
        return cookie("", 0);
    }

    private Jwt verified(String idToken) {
        try {
            return idToken == null ? null : decoder.decode(idToken);
        } catch (JwtException e) {
            return null;
        }
    }

    private static ResponseEntity<Object> cookie(String value, long seconds) {
        ResponseCookie cookie = ResponseCookie.from(SessionService.COOKIE, value).httpOnly(true).secure(true)
                .sameSite("Strict").path("/").maxAge(seconds).build();
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie.toString()).build();
    }

    private static ResponseEntity<Object> slowDown() {
        return refuse(HttpStatus.TOO_MANY_REQUESTS, "Too many requests; wait a minute and try again.");
    }

    private static ResponseEntity<Object> anotherDownload() {
        return refuse(HttpStatus.TOO_MANY_REQUESTS, "Another download is being prepared; try again in a minute.");
    }

    private static ResponseEntity<Object> refuse(HttpStatus status, String why) {
        return ResponseEntity.status(status).body(Map.of("detail", why));
    }
}
