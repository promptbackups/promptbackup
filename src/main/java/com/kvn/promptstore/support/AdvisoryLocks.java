package com.kvn.promptstore.support;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Transaction-scoped PostgreSQL advisory locks ({@code pg_advisory_xact_lock(hashtextextended(key, 0))}) so that
 * concurrent identical backups serialise on the same workspace / content identity. Released at commit or rollback.
 */
@Component
public class AdvisoryLocks {

    private final JdbcClient jdbc;

    AdvisoryLocks(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** {@code prefix + lower(value)} with PostgreSQL's {@code lower()}, so keys match {@code lower(...)} indexes. */
    public String lowerKey(String prefix, String value) {
        return jdbc.sql("select ? || lower(?)").params(prefix, value).query(String.class).single();
    }

    public void lock(String key) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("advisory xact locks need an active transaction");
        }
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(current_schema() || ':' || ?, 0))::text").param(key).query(String.class).single();
    }
}
