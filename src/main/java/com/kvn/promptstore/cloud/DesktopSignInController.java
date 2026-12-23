package com.kvn.promptstore.cloud;

import com.kvn.promptstore.support.Text;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * "Sign in" on a desktop (authorization code with PKCE, RFC 7636, back to a loopback address, RFC 8252; docs/adr/0007).
 * The signed-in browser asks for a code once its person has approved; the desktop trades the code and its own secret
 * for a token of its own, listed and revocable on the account page like any other.
 */
@RestController
@Profile("cloud")
class DesktopSignInController {

    static final String TOKEN = "/api/desktop/token";
    private static final Pattern CHALLENGE = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final int NAME_MAX = 50;

    record Approval(String challenge, String name) {
    }

    record Exchange(String code, String verifier) {
    }

    private record Code(long accountId, String challenge, String name) {
    }

    private final SecureRandom random = new SecureRandom();
    private final JdbcClient jdbc;
    private final TokenService tokens;
    private final Set<String> invited;

    DesktopSignInController(JdbcClient jdbc, TokenService tokens, Set<String> invitedEmails) {
        this.jdbc = jdbc;
        this.tokens = tokens;
        this.invited = invitedEmails;
    }

    /** Under {@code /api/account}: a signed-in browser only, whose cookie no other site's page can send. */
    @PostMapping("/api/account/desktop-codes")
    ResponseEntity<Object> approve(@RequestAttribute(BearerAuthFilter.ACCOUNT) Account me,
            @RequestBody Approval asked) {
        String name = asked.name() == null ? "" : asked.name().strip();
        if (asked.challenge() == null || !CHALLENGE.matcher(asked.challenge()).matches() || name.isEmpty()) {
            return refuse("Start again from Sign in on your computer.");
        }
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String code = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        jdbc.sql("delete from cloud.desktop_code where expires_at < now()").update();
        jdbc.sql("""
                insert into cloud.desktop_code(code_hash, account_id, challenge, name, expires_at)
                values (?, ?, ?, ?, now() + interval '5 minutes')""")
                .params(Text.sha256(code), me.id(), asked.challenge(),
                        name.substring(0, Math.min(NAME_MAX, name.length())))
                .update();
        return ResponseEntity.ok(Map.of("code", code));
    }

    /** No sign-in of its own: the code and the verifier are the proof. A code is gone at its first use. */
    @PostMapping(TOKEN)
    ResponseEntity<Object> exchange(@RequestBody Exchange given) {
        Optional<Code> code = given.code() == null || given.verifier() == null ? Optional.empty()
                : jdbc.sql("""
                        delete from cloud.desktop_code where code_hash = ? and expires_at > now()
                        returning account_id, challenge, name""")
                        .param(Text.sha256(given.code()))
                        .query((rs, n) -> new Code(rs.getLong(1), rs.getString(2), rs.getString(3)))
                        .optional();
        if (code.isEmpty() || !MessageDigest.isEqual(code.get().challenge().getBytes(StandardCharsets.US_ASCII),
                challenge(given.verifier()).getBytes(StandardCharsets.US_ASCII))) {
            return refuse("That sign-in has run out or was already used. Choose Sign in again.");
        }
        String email = jdbc.sql("select email from cloud.account where id = ?").param(code.get().accountId())
                .query(String.class).single();
        if (!invited.contains(email.toLowerCase(Locale.ROOT))) {
            return refuse("This beta is by invitation, and this address isn't on the list.");
        }
        String token = tokens.issue(code.get().accountId(), "Computer: " + code.get().name());
        return ResponseEntity.ok(Map.of("token", token, "email", email));
    }

    /** Signing out on the computer: the token revokes itself. */
    @DeleteMapping(TOKEN)
    ResponseEntity<Object> signOut(@RequestHeader(HttpHeaders.AUTHORIZATION) String authorization) {
        String token = authorization.startsWith("Bearer ") ? authorization.substring(7).strip() : "";
        jdbc.sql("""
                update cloud.api_token set revoked_at = now()
                where token_hash = ? and revoked_at is null and name like 'Computer: %'""")
                .param(Text.sha256(token)).update();
        return ResponseEntity.noContent().build();
    }

    private static String challenge(String verifier) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ResponseEntity<Object> refuse(String why) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("detail", why));
    }
}
