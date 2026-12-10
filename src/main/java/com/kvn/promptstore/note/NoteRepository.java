package com.kvn.promptstore.note;

import com.kvn.promptstore.tagging.TagExtractor;
import com.kvn.promptstore.tagging.Tagging;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import com.kvn.promptstore.prompt.Facets;
import com.kvn.promptstore.search.SortOrder;
import com.kvn.promptstore.search.TextSearchSql;
import com.kvn.promptstore.support.Text;
import com.kvn.promptstore.workspace.AiHidden;

@Repository
class NoteRepository {

    private static final String SELECT_FULL = """
            select n.id, n.workspace_id, w.name as workspace, n.notebook_id, nb.name as notebook, n.title, n.content,
                   n.tags, n.source, n.model, n.source_prompt_id, n.source_prompt, n.created_at, n.updated_at,
                   n.ai_pinned_at
            from note n join workspace w on w.id = n.workspace_id join notebook nb on nb.id = n.notebook_id
            """;

    static final int TAG_FACET_LIMIT = 100;

    private final JdbcClient jdbc;

    NoteRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    long insert(long workspaceId, long notebookId, String title, String content, Tagging.Tags tags, String source,
            String model, Long sourcePromptId, String sourcePrompt) {
        return jdbc.sql("""
                insert into note(workspace_id, notebook_id, title, content, tags, auto_tags, tagged_version, source,
                                 model, source_prompt_id, source_prompt)
                values (?, ?, ?, ?, ?::text[], ?::text[], ?, ?, ?, ?, ?) returning id""")
                .params(workspaceId, notebookId, title, content, array(tags.all()), array(tags.auto()),
                        tags.version(), source, model, sourcePromptId, sourcePrompt)
                .query(Long.class).single();
    }

    Optional<Note> findById(long id) {
        return jdbc.sql(SELECT_FULL + " where n.id = ?").param(id).query(NoteRepository::mapNote).optional();
    }

    int update(long id, long workspaceId, long notebookId, String title, String content, Tagging.Tags tags) {
        return jdbc.sql("""
                update note set workspace_id = ?, notebook_id = ?, title = ?, content = ?, tags = ?::text[],
                                auto_tags = ?::text[], tagged_version = ?, updated_at = now()
                where id = ?""")
                .params(workspaceId, notebookId, title, content, array(tags.all()), array(tags.auto()),
                        tags.version(), id).update();
    }

    /** What the row says about its tags: all of them, the automatic part, and who set them. */
    Tagging.State tagState(long id) {
        return jdbc.sql("select tags, auto_tags, tagged_version from note where id = ?").param(id)
                .query((rs, n) -> new Tagging.State(array(rs, "tags"), array(rs, "auto_tags"),
                        rs.getShort("tagged_version")))
                .single();
    }

    /** A note still to be tagged by the current extractor (the backfill). */
    record Untagged(long id, String title, String content, List<String> tags, List<String> autoTags) {
    }

    List<Untagged> untagged(short version, int limit) {
        return jdbc.sql("""
                select id, left(title, ?) as title, left(content, ?) as content, tags, auto_tags from note
                where tagged_version < ? order by id limit ?""")
                // only what the extractor reads: rows can hold megabytes
                .params(TagExtractor.MAX_CHARS, TagExtractor.MAX_CHARS, version, limit)
                .query((rs, n) -> new Untagged(rs.getLong("id"), rs.getString("title"), rs.getString("content"),
                        array(rs, "tags"), array(rs, "auto_tags")))
                .list();
    }

    /** Stores backfilled tags unless the row was tagged meanwhile (for example by a person editing it). */
    int retag(long id, Tagging.Tags tags, short version) {
        return jdbc.sql("""
                update note set tags = ?::text[], auto_tags = ?::text[], tagged_version = ?
                where id = ? and tagged_version < ?""")
                .params(array(tags.all()), array(tags.auto()), version, id, version).update();
    }

    private static String[] array(List<String> values) {
        return values.toArray(String[]::new);
    }

    private static List<String> array(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        java.sql.Array array = rs.getArray(column);
        return array == null ? List.of() : List.of((String[]) array.getArray());
    }

    /** Pins this note for AI tools, keeping the time it was first pinned, or unpins it. Not an edit. */
    int pinForAi(long id, boolean pin) {
        return jdbc.sql("update note set ai_pinned_at = " + (pin ? "coalesce(ai_pinned_at, now())" : "null")
                + " where id = ?").param(id).update();
    }

    /** Since when this note is pinned for AI tools (empty: not pinned, or not there). */
    Optional<Instant> aiPinnedAt(long id) {
        return jdbc.sql("select ai_pinned_at from note where id = ? and ai_pinned_at is not null").param(id)
                .query((rs, n) -> instant(rs, "ai_pinned_at")).optional();
    }

    /** The notes pinned for AI tools that AI tools may read, in the order they were pinned: at most {@code most}. */
    List<NoteService.PinnedNote> pinnedForAi(int most) {
        return jdbc.sql("""
                select n.id, n.title, nb.name as notebook, w.name as workspace
                from note n join notebook nb on nb.id = n.notebook_id join workspace w on w.id = n.workspace_id
                where n.ai_pinned_at is not null and %s
                order by n.ai_pinned_at, n.id limit ?""".formatted(AiHidden.readable("n"))).param(most)
                .query((rs, row) -> new NoteService.PinnedNote(rs.getLong("id"),
                        NoteService.pinnedName(rs.getString("title"), rs.getLong("id")), rs.getString("notebook"),
                        rs.getString("workspace")))
                .list();
    }

    int delete(long id) {
        return jdbc.sql("delete from note where id = ?").param(id).update();
    }

    int deleteAll(List<Long> ids) {
        return jdbc.sql("delete from note where id = any(?::bigint[])").param(ids.toArray(Long[]::new)).update();
    }

    boolean promptExists(long promptId) {
        return jdbc.sql("select exists(select 1 from prompt_entry where id = ?)").param(promptId)
                .query(Boolean.class).single();
    }

    List<Facets.TagCount> tagCounts(Long workspaceId) {
        String where = workspaceId == null ? "" : " where n.workspace_id = ?";
        var spec = jdbc.sql("select t.tag, count(*) as c from note n cross join unnest(n.tags) as t(tag)" + where
                + " group by t.tag order by c desc, t.tag limit " + TAG_FACET_LIMIT);
        return (workspaceId == null ? spec : spec.param(workspaceId))
                .query((rs, row) -> new Facets.TagCount(rs.getString("tag"), rs.getLong("c"))).list();
    }

    /** True when the tsquery has no lexemes; errors count as empty (→ substring fallback). */
    boolean tsQueryIsEmpty(String function, String text) {
        String sql = switch (function) {
            case "websearch_to_tsquery" -> "select numnode(websearch_to_tsquery('english', ?)) = 0";
            case "to_tsquery" -> "select numnode(to_tsquery('english', ?)) = 0";
            default -> throw new IllegalArgumentException(function);
        };
        try {
            return jdbc.sql(sql).param(text).query(Boolean.class).single();
        } catch (DataAccessException e) {
            return true;
        }
    }

    void useFuzzyThreshold() {
        jdbc.sql("select set_config('pg_trgm.word_similarity_threshold', ?, true)")
                .param(TextSearchSql.FUZZY_THRESHOLD).query(String.class).single();
    }

    long count(TextSearchSql.Parts parts) {
        try {
            return jdbc.sql("select count(*) from note n join notebook nb on nb.id = n.notebook_id where " + parts.where())
                    .params(parts.params()).query(Long.class).single();
        } catch (DataAccessException e) {
            throw TextSearchSql.translate(e);
        }
    }

    /** {@code order}: an ORDER BY that holds while searching too, or null for the search's own sort. */
    List<NoteSummary> search(TextSearchSql.Parts parts, SortOrder sort, String order, int limit, long offset) {
        String sql = """
                select n.id, n.workspace_id, w.name as workspace, n.notebook_id, nb.name as notebook, n.title,
                       left(n.content, %d) as content_head, length(n.content) as content_len,
                       n.tags, n.source, n.source_prompt_id, n.created_at, n.updated_at, n.ai_pinned_at, %s as score
                from note n join workspace w on w.id = n.workspace_id join notebook nb on nb.id = n.notebook_id
                where %s
                order by %s
                limit :limit offset :offset""".formatted(NoteService.CONTENT_PREVIEW + 1, parts.scoreExpression(),
                parts.where(), order != null ? order : parts.orderBy(sort));
        Map<String, Object> params = new HashMap<>(parts.params());
        params.put("limit", limit);
        params.put("offset", offset);
        try {
            return jdbc.sql(sql).params(params).query(NoteRepository::mapSummary).list();
        } catch (DataAccessException e) {
            throw TextSearchSql.translate(e);
        }
    }

    private static NoteSummary mapSummary(ResultSet rs, int row) throws SQLException {
        double rawScore = rs.getDouble("score");
        Double score = rs.wasNull() ? null : rawScore;
        return new NoteSummary(rs.getLong("id"), rs.getLong("workspace_id"), rs.getString("workspace"),
                rs.getLong("notebook_id"), rs.getString("notebook"), rs.getString("title"),
                Text.preview(rs.getString("content_head"), NoteService.CONTENT_PREVIEW), rs.getInt("content_len"),
                tags(rs), rs.getString("source"), nullableLong(rs, "source_prompt_id"), instant(rs, "created_at"),
                instant(rs, "updated_at"), score, optionalInstant(rs, "ai_pinned_at"));
    }

    private static Note mapNote(ResultSet rs, int row) throws SQLException {
        return new Note(rs.getLong("id"), rs.getLong("workspace_id"), rs.getString("workspace"), rs.getLong("notebook_id"),
                rs.getString("notebook"), rs.getString("title"), rs.getString("content"), tags(rs), rs.getString("source"),
                rs.getString("model"), nullableLong(rs, "source_prompt_id"), rs.getString("source_prompt"),
                instant(rs, "created_at"), instant(rs, "updated_at"), optionalInstant(rs, "ai_pinned_at"));
    }

    private static Instant optionalInstant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime at = rs.getObject(column, OffsetDateTime.class);
        return at == null ? null : at.toInstant();
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static List<String> tags(ResultSet rs) throws SQLException {
        Array array = rs.getArray("tags");
        return array == null ? List.of() : List.of((String[]) array.getArray());
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, OffsetDateTime.class).toInstant();
    }
}
