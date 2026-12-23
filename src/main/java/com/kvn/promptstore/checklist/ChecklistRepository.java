package com.kvn.promptstore.checklist;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import com.kvn.promptstore.support.Batches;
import com.kvn.promptstore.workspace.AiHidden;

@Repository
class ChecklistRepository {

    private final JdbcClient jdbc;

    ChecklistRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** An answer's text and its user's ticks (JSON, or null). */
    record Answer(long id, String response, String ticks, String hash) {
    }

    Optional<Answer> answer(long id) {
        return jdbc.sql("""
                select id, response, checklist_ticks::text as ticks, content_hash from prompt_entry where id = ?""")
                .param(id).query(ChecklistRepository::answer).optional();
    }

    /** The same, and the row locked until the caller's transaction ends: two ticks at once never lose one. */
    Optional<Answer> lock(long id) {
        return jdbc.sql("""
                select id, response, checklist_ticks::text as ticks, content_hash from prompt_entry where id = ?
                for update""")
                .param(id).query(ChecklistRepository::answer).optional();
    }

    void store(long id, int items, int open, String ticks, short version) {
        jdbc.sql("""
                update prompt_entry set checklist_items = ?, checklist_open = ?, checklist_ticks = cast(? as jsonb),
                                        checklist_version = ?
                where id = ?""")
                .params(items, open, ticks, version, id).update();
    }

    /**
     * Up to {@code limit} answers the current reader hasn't counted (the background job), as many as fit in one batch
     * ({@link Batches}): each read up to one character more than {@link Batches#MAX_CHARS}, so that an answer read only
     * in part is known as such ({@link Checklists#readInPart}).
     */
    List<Answer> pending(short version, int limit) {
        return jdbc.sql("select id, left(response, ?) as response, checklist_ticks::text as ticks, content_hash "
                + "from prompt_entry where id in ("
                + Batches.nextIds("prompt_entry", "checklist_version < ?", "response") + ") order by id")
                .params(Batches.MAX_CHARS + 1, version, limit).query(ChecklistRepository::answer).list();
    }

    /**
     * Stores the counts unless the answer changed since it was read (whoever changed it counted it again) or was
     * counted meanwhile; locks the row until the caller's transaction ends.
     */
    boolean storeIfUnchanged(Answer read, int items, int open, String ticks, short version) {
        return jdbc.sql("""
                update prompt_entry set checklist_items = ?, checklist_open = ?, checklist_ticks = cast(? as jsonb),
                                        checklist_version = ?
                where id = ? and content_hash = ? and checklist_version < ?
                  and checklist_ticks is not distinct from cast(? as jsonb)""")
                .params(items, open, ticks, version, read.id(), read.hash(), version, read.ticks()).update() == 1;
    }

    long pendingCount(short version) {
        return jdbc.sql("select count(*) from prompt_entry where checklist_version < ?").param(version)
                .query(Long.class).single();
    }

    /** An answer of the list, with its text to read the items from. */
    record Row(long id, long workspaceId, String workspace, String question, String questionName,
            String conversationTitle, String model, Instant createdAt, String response, String ticks) {
    }

    /** {@code forAiTools}: without the answers hidden from AI tools (their workspace, or their conversation). */
    List<Row> list(List<String> terms, Long workspaceId, boolean open, int limit, long offset, int questionChars,
            boolean forAiTools) {
        String sql = """
                select p.id, p.workspace_id, w.name as workspace, left(p.prompt, %d) as question, p.question_name,
                       p.conversation_title, p.model, p.created_at, p.response, p.checklist_ticks::text as ticks
                from prompt_entry p join workspace w on w.id = p.workspace_id
                where %s
                order by p.created_at desc, p.id desc
                limit :limit offset :offset""".formatted(questionChars, where(terms, workspaceId, open, forAiTools));
        return bind(jdbc.sql(sql), terms, workspaceId).param("limit", limit).param("offset", offset)
                .query(ChecklistRepository::row).list();
    }

    long count(List<String> terms, Long workspaceId, boolean open, boolean forAiTools) {
        return bind(jdbc.sql("select count(*) from prompt_entry p where " + where(terms, workspaceId, open,
                forAiTools)), terms, workspaceId).query(Long.class).single();
    }

    /** One answer as the list has it, whether it has a checklist or not. */
    Optional<Row> row(long id, int questionChars) {
        return jdbc.sql("""
                select p.id, p.workspace_id, w.name as workspace, left(p.prompt, %d) as question, p.question_name,
                       p.conversation_title, p.model, p.created_at, p.response, p.checklist_ticks::text as ticks
                from prompt_entry p join workspace w on w.id = p.workspace_id
                where p.id = ?""".formatted(questionChars)).param(id).query(ChecklistRepository::row).optional();
    }

    private static Row row(ResultSet rs, int n) throws SQLException {
        return new Row(rs.getLong("id"), rs.getLong("workspace_id"), rs.getString("workspace"),
                rs.getString("question"), rs.getString("question_name"), rs.getString("conversation_title"),
                rs.getString("model"), instant(rs, "created_at"), rs.getString("response"), rs.getString("ticks"));
    }

    /** Items not done, the answers that have some, and every answer with a checklist. */
    record Counts(long open, long answers, long total) {
    }

    Counts counts() {
        return jdbc.sql("""
                select coalesce(sum(checklist_open), 0) as open, count(*) filter (where checklist_open > 0) as answers,
                       count(*) as total
                from prompt_entry where checklist_items > 0""")
                .query((rs, n) -> new Counts(rs.getLong("open"), rs.getLong("answers"), rs.getLong("total"))).single();
    }

    /** Each term must be in the question, the answer or the conversation's name, ignoring case; nothing is special. */
    private static String where(List<String> terms, Long workspaceId, boolean open, boolean forAiTools) {
        StringBuilder sql = new StringBuilder("p.checklist_items > 0");
        if (open) {
            sql.append(" and p.checklist_open > 0");
        }
        if (forAiTools) {
            sql.append(" and ").append(AiHidden.readableChat("p"));
        }
        if (workspaceId != null) {
            sql.append(" and p.workspace_id = :ws");
        }
        for (int i = 0; i < terms.size(); i++) {
            String t = "lower(:t" + i + ")";
            sql.append(" and (strpos(lower(p.prompt), ").append(t).append(") > 0")
                    .append(" or strpos(lower(p.response), ").append(t).append(") > 0")
                    .append(" or strpos(lower(coalesce(p.conversation_title, '')), ").append(t).append(") > 0)");
        }
        return sql.toString();
    }

    private static JdbcClient.StatementSpec bind(JdbcClient.StatementSpec spec, List<String> terms, Long workspaceId) {
        JdbcClient.StatementSpec bound = workspaceId == null ? spec : spec.param("ws", workspaceId);
        for (int i = 0; i < terms.size(); i++) {
            bound = bound.param("t" + i, terms.get(i));
        }
        return bound;
    }

    private static Answer answer(ResultSet rs, int row) throws SQLException {
        return new Answer(rs.getLong("id"), rs.getString("response"), rs.getString("ticks"),
                rs.getString("content_hash"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime at = rs.getObject(column, OffsetDateTime.class);
        return at == null ? null : at.toInstant();
    }
}
