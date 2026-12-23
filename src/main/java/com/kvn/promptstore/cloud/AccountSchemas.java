package com.kvn.promptstore.cloud;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;

/**
 * Cloud edition: every account's chats live in a database schema of their own, built by the same migrations as the
 * cloud's {@code public} schema (the shared ones and the cloud's own, the same changes as the desktop's). Migrate
 * {@code public} first: it holds the extensions and the functions the schemas' own functions call.
 */
public class AccountSchemas {

    private final DataSource dataSource;
    private final Set<Long> ready = ConcurrentHashMap.newKeySet();

    public AccountSchemas(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    public static String name(long accountId) {
        return "acct_" + accountId;
    }

    /**
     * {@link #create} once per start of this server, one migration at a time: several migrating at once would take
     * every connection in the pool and fail together.
     */
    public void prepare(long accountId) {
        if (ready.contains(accountId)) {
            return;
        }
        synchronized (ready) {
            if (!ready.contains(accountId)) {
                create(accountId);
                ready.add(accountId);
            }
        }
    }

    /** Creates the account's schema, or brings it up to date; safe to call again. */
    public String create(long accountId) {
        String schema = name(accountId);
        // bound to the account while migrating, so its connections also search public (extensions, shared functions)
        Tenant.run(schema, () -> Flyway.configure()
                .dataSource(dataSource)
                .schemas(schema)
                .locations("classpath:db/migration", "classpath:db/edition/cloud")
                .load()
                .migrate());
        return schema;
    }
}
