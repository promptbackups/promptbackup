package com.kvn.promptstore.cloud;

import com.kvn.promptstore.support.Text;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Browser sessions: a random cookie value, stored only as its SHA-256, gone after {@link #LIFETIME}. */
public class SessionService {

    public static final String COOKIE = "__session";
    public static final Duration LIFETIME = Duration.ofDays(7);

    private final SecureRandom random = new SecureRandom();
    private final JdbcClient jdbc;

    public SessionService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public String start(long accountId) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String value = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        jdbc.sql("delete from cloud.session where expires_at < now()").update();
        jdbc.sql("insert into cloud.session(token_hash, account_id, expires_at) "
                + "values (?, ?, now() + make_interval(secs => ?))")
                .params(Text.sha256(value), accountId, LIFETIME.toSeconds()).update();
        return value;
    }

    public Optional<Account> verify(String value) {
        if (value == null || value.isEmpty()) {
            return Optional.empty();
        }
        return jdbc.sql("""
                select a.id, a.subject, a.email from cloud.session s join cloud.account a on a.id = s.account_id
                where s.token_hash = ? and s.expires_at > now()""")
                .param(Text.sha256(value))
                .query((rs, n) -> new Account(rs.getLong("id"), rs.getString("subject"), rs.getString("email")))
                .optional();
    }

    public void end(String value) {
        jdbc.sql("delete from cloud.session where token_hash = ?").param(Text.sha256(value)).update();
    }
}
