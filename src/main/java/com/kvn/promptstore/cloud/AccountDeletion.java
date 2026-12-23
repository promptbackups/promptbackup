package com.kvn.promptstore.cloud;

import com.kvn.promptstore.billing.Subscriptions;
import com.kvn.promptstore.web.ConflictException;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Deletes an account and its chats in one transaction: both go, or neither. A save still running is waited for. A
 * download still being sent is never cut off (it may be the person's only copy): nothing is deleted then, and they are
 * told to try again.
 */
@Component
@Profile("cloud")
class AccountDeletion {

    private static final String IN_USE = "Nothing was deleted: your account is in use right now, for example by a "
            + "download that is still running. Try again when it has finished.";
    private static final int ATTEMPTS = 5;
    /** Postgres ends one of two that wait for each other: trying again is enough. */
    private static final String DEADLOCK = "40P01";
    /** Waited too long: for a lock ({@code lock_timeout}), or for the statement ({@code statement_timeout}). */
    private static final Set<String> TOO_LONG = Set.of("55P03", "57014");

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final AccountSchemas schemas;
    private final Subscriptions subscriptions;

    AccountDeletion(JdbcClient jdbc, PlatformTransactionManager transactionManager, AccountSchemas schemas,
            Subscriptions subscriptions) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
        this.schemas = schemas;
        this.subscriptions = subscriptions;
    }

    /** Billing stops first; a subscription that can't be cancelled keeps the account. */
    void delete(long account) {
        String schema = AccountSchemas.name(account); // "acct_" and digits only
        // looked at before billing is touched, so no subscription is cancelled for an account that then stays
        withChatsLocked(schema, () -> { });
        subscriptions.cancelForDeletion(account, () -> {
            // a request already past the door must not make the schema again
            schemas.retire(account);
            boolean gone = false;
            try {
                withChatsLocked(schema, () -> {
                    jdbc.sql("delete from cloud.account where id = ?").param(account).update();
                    jdbc.sql("drop schema if exists " + schema + " cascade").update();
                });
                gone = true;
            } finally {
                if (!gone) {
                    schemas.restore(account);
                }
            }
        });
    }

    /** Runs {@code step} in one transaction that holds every table of the schema, so nothing else is using them. */
    private void withChatsLocked(String schema, Runnable step) {
        for (int attempt = 1;; attempt++) {
            try {
                transaction.executeWithoutResult(status -> {
                    // shorter than the statement limit, and long enough for any save to finish
                    jdbc.sql("set local lock_timeout = '2s'").update();
                    lockTables(schema);
                    step.run();
                });
                return;
            } catch (DataAccessException e) {
                String state = sqlState(e);
                if (DEADLOCK.equals(state) && attempt < ATTEMPTS) {
                    continue;
                }
                if (DEADLOCK.equals(state) || TOO_LONG.contains(state)) {
                    throw new ConflictException(IN_USE);
                }
                throw e;
            }
        }
    }

    private void lockTables(String schema) {
        List<String> tables = jdbc.sql("""
                select format('%I.%I', schemaname, tablename) from pg_tables where schemaname = ?
                order by tablename""").param(schema).query(String.class).list();
        if (!tables.isEmpty()) {
            jdbc.sql("lock table " + String.join(", ", tables) + " in access exclusive mode").update();
        }
    }

    private static String sqlState(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
        }
        return "";
    }
}
