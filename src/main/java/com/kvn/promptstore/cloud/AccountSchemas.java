package com.kvn.promptstore.cloud;

import javax.sql.DataSource;
import org.flywaydb.core.Flyway;

/**
 * Cloud edition: every account's chats live in a database schema of their own, built by the same migrations as the
 * desktop database. Migrate {@code public} first: it holds the extensions and the functions the schemas' own
 * functions call.
 */
public class AccountSchemas {

    private final DataSource dataSource;

    public AccountSchemas(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    public static String name(long accountId) {
        return "acct_" + accountId;
    }

    /** Creates the account's schema, or brings it up to date; safe to call again. */
    public String create(long accountId) {
        String schema = name(accountId);
        // bound to the account while migrating, so its connections also search public (extensions, shared functions)
        Tenant.run(schema, () -> Flyway.configure()
                .dataSource(dataSource)
                .schemas(schema)
                .locations("classpath:db/migration")
                .load()
                .migrate());
        return schema;
    }
}
