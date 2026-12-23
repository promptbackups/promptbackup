package com.kvn.promptstore.support;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Transaction-scoped PostgreSQL advisory locks ({@code pg_advisory_xact_lock(hashtextextended(key, 0))}) so that
 * concurrent identical backups serialise on the same workspace / content identity. Released at commit or rollback.
 * A key is that of the schema in use ({@code current_schema()}): the cloud edition keeps every account in its own, so
 * two accounts never wait for each other (the desktop app has one, {@code public}).
 *
 * <p>Writers that put chats into a workspace (the unique {@code (workspace_id, content_hash)} is the final guard
 * against twins) take one of two kinds of locks, so that they converge on one chat instead of failing on that
 * constraint:
 * <ul>
 * <li>one chat at a time (a save, an edit): {@link #chat}, the workspace's chats key shared, then the chat's own;</li>
 * <li>many at once (a restore, a bulk import, a move, chats brought back from Recently deleted): {@link #chatsOf},
 * the workspaces' chats keys exclusive, in ascending id order, in one go; then no lock per chat. PostgreSQL's lock
 * table is shared by all connections and small (64 locks per connection by default, with what spare memory it has
 * 12,968 advisory locks in one transaction), so a lock per chat failed with "out of shared memory" for a restore of
 * some 13,000 chats.</li>
 * </ul>
 * The order every writer keeps, so that none can wait for another in a circle: a restore's own lock, then the
 * workspaces' locks (name or id, sorted when there are several, as
 * {@link com.kvn.promptstore.workspace.WorkspaceService#resolve} takes them), then the chats keys, then a chat's own
 * key, then anything else ({@code notebook:}, {@code highlights}); and nothing is written to a workspace's row or to
 * its chats before its chats key is held (a writer of many waiting for that key holds no row another one needs).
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
        requireTransaction();
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(current_schema() || ':' || ?, 0))::text").param(key)
                .query(String.class).single();
    }

    /** The key shared: held alongside others who share it, waited for by (and waiting for) one who {@link #lock}s it. */
    public void lockShared(String key) {
        requireTransaction();
        jdbc.sql("select pg_advisory_xact_lock_shared(hashtextextended(current_schema() || ':' || ?, 0))::text")
                .param(key).query(String.class).single();
    }

    /**
     * Before one chat is written into the workspace: waits for a writer of many chats there, then for a writer of the
     * same chat. Nothing more when this transaction holds the workspace's chats already ({@link #chatsOf}).
     */
    public void chat(long workspaceId, String contentHash) {
        requireTransaction();
        if (held(false).contains(workspaceId)) {
            return;
        }
        lockShared(chatsKey(workspaceId));
        lock("prompt:" + workspaceId + ":" + contentHash);
    }

    /**
     * Before many chats are written into (or taken out of) these workspaces: holds their chats until the transaction
     * ends, once every writer there is done. Taken in ascending id order; a transaction takes them in one go, before it
     * writes to those workspaces or their chats.
     */
    public void chatsOf(Collection<Long> workspaceIds) {
        requireTransaction();
        Set<Long> held = held(true);
        List<Long> ids = workspaceIds.stream().filter(Objects::nonNull).distinct().sorted()
                .filter(id -> !held.contains(id)).toList();
        for (long id : ids) {
            lock(chatsKey(id));
            held.add(id);
        }
    }

    private static String chatsKey(long workspaceId) {
        return "chats:" + workspaceId;
    }

    /** The workspaces whose chats this transaction holds ({@code bind}: made, to be added to, when there are none). */
    @SuppressWarnings("unchecked")
    private Set<Long> held(boolean bind) {
        Set<Long> held = (Set<Long>) TransactionSynchronizationManager.getResource(this);
        if (held == null && bind) {
            Set<Long> made = new HashSet<>();
            TransactionSynchronizationManager.bindResource(this, made);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    TransactionSynchronizationManager.unbindResourceIfPossible(AdvisoryLocks.this);
                }
            });
            return made;
        }
        return held == null ? Set.of() : held;
    }

    private static void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("advisory xact locks need an active transaction");
        }
    }
}
