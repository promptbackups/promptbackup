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

    /** A token for AI tools: everything of the account's chats and notes. */
    public String issue(long accountId, String name) {
        return issue(accountId, name, "full");
    }

    /** A signed-in computer's token: sync and nothing else, so it can't read the account. */
    public String issueForSync(long accountId, String name) {
        return issue(accountId, name, "sync");
    }

    private String issue(long accountId, String name, String scope) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        jdbc.sql("insert into cloud.api_token(account_id, name, token_hash, scope) values (?, ?, ?, ?)")
                .params(accountId, name, Text.sha256(token), scope).update();
        return token;
    }

    /** Whose token this is, if it is a live one; records that it was used. */
    public Optional<Account> verify(String token) {
        return verify(token, false);
    }

    /** As {@link #verify(String)}; a computer's token counts only when {@code forSync}. */
    public Optional<Account> verify(String token, boolean forSync) {
        return live(token, true, forSync);
    }

    /** As {@link #verify(String)}, for what only a signed-in computer may ask: an AI tool's token doesn't count. */
    public Optional<Account> verifyComputer(String token) {
        return live(token, false, true);
    }

    private Optional<Account> live(String token, boolean aiTools, boolean computers) {
        if (token == null || !token.startsWith(PREFIX)) {
            return Optional.empty();
        }
        return jdbc.sql("""
                update cloud.api_token t set last_used_at = now() from cloud.account a
                where t.account_id = a.id and t.token_hash = ? and t.revoked_at is null
                    and (t.scope = 'full' and ? or t.scope = 'sync' and ?)
                returning a.id, a.subject, a.email""")
                .params(Text.sha256(token), aiTools, computers)
                .query((rs, n) -> new Account(rs.getLong("id"), rs.getString("subject"), rs.getString("email")))
                .optional();
    }

    /** Signs out the account's computers, all but the one whose token is {@code asking}. AI tools' tokens stay. */
    public void revokeOtherComputers(long accountId, String asking) {
        jdbc.sql("""
                update cloud.api_token set revoked_at = now()
                where account_id = ? and scope = 'sync' and revoked_at is null and token_hash <> ?""")
                .params(accountId, Text.sha256(asking)).update();
    }

    /** False when the account has no such live token. */
    public boolean revoke(long accountId, long tokenId) {
        return jdbc.sql("""
                update cloud.api_token set revoked_at = now()
                where id = ? and account_id = ? and revoked_at is null""")
                .params(tokenId, accountId).update() == 1;
    }
}
