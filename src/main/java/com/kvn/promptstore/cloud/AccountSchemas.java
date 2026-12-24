package com.kvn.promptstore.cloud;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.simple.JdbcClient;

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

    /**
     * The account is being deleted: from now on {@link #prepare} leaves it alone, so a request still on its way can't
     * make the schema again. Waits for a preparation already running. Account ids are never used twice, and there is
     * one server (cloud/deploy.ps1: at most one instance).
     */
    public void retire(long accountId) {
        synchronized (ready) {
            ready.add(accountId);
        }
    }

    /** The account was not deleted after all: it is prepared again on its next request. */
    public void restore(long accountId) {
        ready.remove(accountId);
    }

    /**
     * The migrations build {@code public} too, and an account's {@code search_path} falls back to it for the shared
     * functions. A request still running when its account is deleted would then keep its chat there: this has the
     * database refuse every new row in {@code public}'s tables. Run at each start, so later tables are covered.
     */
    public static void keepPublicEmpty(DataSource dataSource) {
        JdbcClient.create(dataSource).sql("""
                do $$
                declare open_table regclass;
                begin
                    for open_table in
                        select c.oid::regclass from pg_class c
                        where c.relnamespace = 'public'::regnamespace and c.relkind in ('r', 'p')
                            and c.relname <> 'flyway_schema_history' and pg_has_role(c.relowner, 'usage')
                            and not exists (select 1 from pg_constraint k
                                where k.conrelid = c.oid and k.conname = 'cloud_keeps_no_chats')
                    loop
                        execute format('alter table %s add constraint cloud_keeps_no_chats check (false) not valid',
                                open_table);
                    end loop;
                end $$""").update();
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
