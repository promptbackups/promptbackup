package com.kvn.promptstore.cloud;

import com.kvn.promptstore.support.Text;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Personal access tokens: shown once when made, stored only as a SHA-256, revocable. */
public class TokenService {

    private static final String PREFIX = "pbk_";
    private final SecureRandom random = new SecureRandom();
    private final JdbcClient jdbc;

    public TokenService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public String issue(long accountId, String name) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        jdbc.sql("insert into cloud.api_token(account_id, name, token_hash) values (?, ?, ?)")
                .params(accountId, name, Text.sha256(token)).update();
        return token;
    }

    /** Whose token this is, if it is a live one; records that it was used. */
    public Optional<Account> verify(String token) {
        if (token == null || !token.startsWith(PREFIX)) {
            return Optional.empty();
        }
        return jdbc.sql("""
                update cloud.api_token t set last_used_at = now() from cloud.account a
                where t.account_id = a.id and t.token_hash = ? and t.revoked_at is null
                returning a.id, a.subject, a.email""")
                .param(Text.sha256(token))
                .query((rs, n) -> new Account(rs.getLong("id"), rs.getString("subject"), rs.getString("email")))
                .optional();
    }

    /** False when the account has no such live token. */
    public boolean revoke(long accountId, long tokenId) {
        return jdbc.sql("""
                update cloud.api_token set revoked_at = now()
                where id = ? and account_id = ? and revoked_at is null""")
                .params(tokenId, accountId).update() == 1;
    }
}
