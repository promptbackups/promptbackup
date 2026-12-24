package com.kvn.promptstore.secret;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import com.kvn.promptstore.support.Batches;

@Repository
class SecretRepository {

    private final JdbcClient jdbc;

    SecretRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** One finding to store (see V12__secrets.sql). */
    record Row(String field, String kind, int start, int end, String hint, String before, String after, String question,
            String fingerprint) {
    }

    /** A stored finding, as blanking out needs it. */
    record Stored(long id, long promptId, String field, String kind, int start, int end, String fingerprint) {
    }

    /** An exchange the current detector hasn't checked yet (the background job). */
    record Pending(long id, String prompt, String response, String hash) {
    }

    /** Puts these findings in place of the exchange's current ones. */
    void replace(long promptId, List<Row> rows) {
        jdbc.sql("delete from secret_finding where prompt_id = ?").param(promptId).update();
        for (Row r : rows) {
            jdbc.sql("""
                    insert into secret_finding(prompt_id, field, kind, start_at, end_at, hint, before_text, after_text,
                                               question, fingerprint)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                    .params(promptId, r.field(), r.kind(), r.start(), r.end(), r.hint(), r.before(), r.after(),
                            r.question(), r.fingerprint())
                    .update();
        }
    }

    void markChecked(long promptId, short version) {
        jdbc.sql("update prompt_entry set secret_version = ? where id = ?").params(version, promptId).update();
    }

    /**
     * Up to {@code limit} exchanges to check, as many as fit in one batch ({@link Batches}): each text read up to
     * {@link Batches#MAX_CHARS} characters.
     */
    List<Pending> pending(short version, int limit) {
        return jdbc.sql("select id, left(prompt, ?) as prompt, left(response, ?) as response, content_hash "
                + "from prompt_entry where id in ("
                + Batches.nextIds("prompt_entry", "secret_version < ?", "prompt", "response") + ") order by id")
                .params(Batches.MAX_CHARS, Batches.MAX_CHARS, version, limit)
                .query((rs, n) -> new Pending(rs.getLong("id"), rs.getString("prompt"), rs.getString("response"),
                        rs.getString("content_hash")))
                .list();
    }

    /**
     * Marks the exchange checked, unless it changed since {@code hash} was read (whoever changed it checked it again)
     * or was checked meanwhile. Locks the row until the caller's transaction ends.
     */
    boolean claim(long promptId, String hash, short version) {
        return jdbc.sql("""
                update prompt_entry set secret_version = ?
                where id = ? and content_hash = ? and secret_version < ?""")
                .params(version, promptId, hash, version).update() == 1;
    }

    long pendingCount(short version) {
        return jdbc.sql("select count(*) from prompt_entry where secret_version < ?").param(version)
                .query(Long.class).single();
    }

    /** Leaves out values someone marked "not a secret" (they stay stored, so that can be undone). */
    private static final String SHOWN =
            "not exists (select 1 from secret_ignored i where i.fingerprint = f.fingerprint)";

    /** Newest chats first; within one, the question's findings before the answer's, in text order. */
    List<SecretItem> list(Long workspaceId, int limit) {
        List<Object> params = new ArrayList<>();
        String where = "where " + SHOWN;
        if (workspaceId != null) {
            where += " and p.workspace_id = ?";
            params.add(workspaceId);
        }
        params.add(limit);
        return jdbc.sql("""
                select f.id, f.prompt_id, f.field, f.kind, f.hint, f.end_at - f.start_at as length, f.before_text,
                       f.after_text, f.question, p.workspace_id, w.name as workspace, p.created_at, p.model, p.source
                from secret_finding f
                join prompt_entry p on p.id = f.prompt_id
                join workspace w on w.id = p.workspace_id
                """ + where + """
                 order by p.created_at desc, p.id desc, f.field, f.start_at
                limit ?""")
                .params(params)
                .query((rs, n) -> new SecretItem(rs.getLong("id"), rs.getLong("prompt_id"), rs.getString("field"),
                        rs.getString("kind"), Secrets.label(rs.getString("kind")),
                        Secrets.replacement(rs.getString("kind")), rs.getString("hint"),
                        rs.getInt("length"), rs.getString("before_text"), rs.getString("after_text"),
                        rs.getString("question"), rs.getLong("workspace_id"), rs.getString("workspace"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant(), rs.getString("model"),
                        rs.getString("source")))
                .list();
    }

    /** How many findings, and in how many chats. */
    long[] count(Long workspaceId) {
        String sql = """
                select count(*) as findings, count(distinct f.prompt_id) as chats from secret_finding f
                """ + (workspaceId == null ? " where " + SHOWN
                        : " join prompt_entry p on p.id = f.prompt_id where " + SHOWN + " and p.workspace_id = ?");
        var query = jdbc.sql(sql);
        if (workspaceId != null) {
            query = query.param(workspaceId);
        }
        return query.query((rs, n) -> new long[] {rs.getLong("findings"), rs.getLong("chats")}).single();
    }

    List<Stored> find(Collection<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                select id, prompt_id, field, kind, start_at, end_at, fingerprint from secret_finding
                where id = any(?::bigint[]) order by prompt_id, start_at""")
                .param(ids.toArray(Long[]::new))
                .query((rs, n) -> new Stored(rs.getLong("id"), rs.getLong("prompt_id"), rs.getString("field"),
                        rs.getString("kind"), rs.getInt("start_at"), rs.getInt("end_at"), rs.getString("fingerprint")))
                .list();
    }

    Optional<Stored> find(long id) {
        return find(List.of(id)).stream().findFirst();
    }

    /** A chat of a conversation: its name, and whether its question or answer holds one of the values looked for. */
    record Turn(long id, String name, boolean holds) {
    }

    List<Turn> conversation(long workspaceId, String conversationId, Collection<String> values) {
        return jdbc.sql("""
                select p.id, p.conversation_title,
                       exists(select 1 from unnest(?::text[]) v
                              where strpos(p.prompt, v) > 0 or strpos(p.response, v) > 0) as holds
                from prompt_entry p
                where p.workspace_id = ? and p.conversation_id = ? order by p.id""")
                .params(values.toArray(String[]::new), workspaceId, conversationId)
                .query((rs, n) -> new Turn(rs.getLong("id"), rs.getString("conversation_title"),
                        rs.getBoolean("holds")))
                .list();
    }

    /** Puts this name on this one chat; not an edit of it. */
    void rename(long promptId, String name) {
        jdbc.sql("update prompt_entry set conversation_title = ? where id = ?").params(name, promptId).update();
    }

    void ignore(String fingerprint, String kind) {
        jdbc.sql("insert into secret_ignored(fingerprint, kind) values (?, ?) on conflict do nothing")
                .params(fingerprint, kind).update();
    }

    void unignore(String fingerprint) {
        jdbc.sql("delete from secret_ignored where fingerprint = ?").param(fingerprint).update();
    }

    /** In how many places the value was found. */
    int countByFingerprint(String fingerprint) {
        return jdbc.sql("select count(*) from secret_finding where fingerprint = ?").param(fingerprint)
                .query(Integer.class).single();
    }
}
