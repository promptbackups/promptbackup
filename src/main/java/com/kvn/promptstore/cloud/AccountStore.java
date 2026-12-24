package com.kvn.promptstore.cloud;

import java.util.Optional;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The accounts, in the {@code cloud} control schema. */
public class AccountStore {

    private final JdbcClient jdbc;

    public AccountStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public static void migrate(DataSource dataSource) {
        Flyway.configure().dataSource(dataSource).schemas("cloud").locations("classpath:db/cloud").load().migrate();
    }

    /** The person's account, made on their first sign-in; one statement, so sign-ins at once make one. */
    public Account signedIn(String subject, String email) {
        return jdbc.sql("""
                insert into cloud.account(subject, email) values (?, ?)
                on conflict (subject) do update set email = excluded.email
                returning id, subject, email""")
                .params(subject, email)
                .query((rs, n) -> new Account(rs.getLong("id"), rs.getString("subject"), rs.getString("email")))
                .single();
    }

    /** The person's account if they have one; asking makes none. */
    Optional<Long> idOf(String subject) {
        return jdbc.sql("select id from cloud.account where subject = ?").param(subject).query(Long.class).optional();
    }
}
