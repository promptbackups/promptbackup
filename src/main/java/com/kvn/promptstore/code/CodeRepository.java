package com.kvn.promptstore.code;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import com.kvn.promptstore.code.CodePage.LanguageCount;
import com.kvn.promptstore.support.Batches;

@Repository
class CodeRepository {

    private static final String FROM = """
            from code_block cb
            join prompt_entry p on p.id = cb.prompt_id
            """;

    private final JdbcClient jdbc;

    CodeRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Puts these blocks in place of the answer's current ones. */
    void replace(long promptId, List<CodeBlocks.Block> blocks) {
        jdbc.sql("delete from code_block where prompt_id = ?").param(promptId).update();
        for (CodeBlocks.Block b : blocks) {
            jdbc.sql("insert into code_block(prompt_id, position, language, code, line_count) values (?, ?, ?, ?, ?)")
                    .params(promptId, b.position(), b.language(), b.code(), b.lines()).update();
        }
    }

    void markRead(long promptId, short version) {
        jdbc.sql("update prompt_entry set code_version = ? where id = ?").params(version, promptId).update();
    }

    /** An answer the current extractor hasn't read yet (the background job). */
    record Pending(long id, String response, String hash) {
    }

    /**
     * Up to {@code limit} answers to read, as many as fit in one batch ({@link Batches}): each read up to
     * {@link Batches#MAX_CHARS} characters.
     */
    List<Pending> pending(short version, int limit) {
        return jdbc.sql("select id, left(response, ?) as response, content_hash from prompt_entry where id in ("
                + Batches.nextIds("prompt_entry", "code_version < ?", "response") + ") order by id")
                .params(Batches.MAX_CHARS, version, limit)
                .query((rs, n) -> new Pending(rs.getLong("id"), rs.getString("response"), rs.getString("content_hash")))
                .list();
    }

    /**
     * Marks the answer read, unless it changed since {@code hash} was read (whoever changed it read it again) or was
     * read meanwhile. Locks the row until the caller's transaction ends.
     */
    boolean claim(long promptId, String hash, short version) {
        return jdbc.sql("""
                update prompt_entry set code_version = ?
                where id = ? and content_hash = ? and code_version < ?""")
                .params(version, promptId, hash, version).update() == 1;
    }

    long pendingCount(short version) {
        return jdbc.sql("select count(*) from prompt_entry where code_version < ?").param(version).query(Long.class)
                .single();
    }

    List<CodeSnippet> search(CodeQuery q, int listChars) {
        Where where = where(q, true);
        List<Object> params = new ArrayList<>();
        params.add(listChars + 1);
        params.addAll(where.params());
        params.add(q.size());
        params.add(q.offset());
        return jdbc.sql("""
                select cb.id, cb.prompt_id, cb.position, cb.language, left(cb.code, ?) as code, cb.line_count,
                       p.workspace_id, w.name as workspace, left(p.prompt, 1000) as question, p.model, p.created_at,
                       p.starred_at is not null as starred
                """ + FROM + " join workspace w on w.id = p.workspace_id " + where.sql() + """
                 order by p.created_at desc, p.id desc, cb.position
                limit ? offset ?""")
                .params(params).query((rs, n) -> snippet(rs, listChars)).list();
    }

    long count(CodeQuery q) {
        Where where = where(q, true);
        return jdbc.sql("select count(*) " + FROM + where.sql()).params(where.params()).query(Long.class).single();
    }

    /** Blocks per language for everything the query matches but its language, most first. */
    List<LanguageCount> languages(CodeQuery q) {
        Where where = where(q, false);
        return jdbc.sql("select cb.language, count(*) as n " + FROM + where.sql()
                        + " group by cb.language order by n desc, cb.language limit 60")
                .params(where.params()).query((rs, n) -> new LanguageCount(rs.getString("language"), rs.getLong("n")))
                .list();
    }

    Optional<CodeBlock> findById(long id) {
        return jdbc.sql("select id, prompt_id, position, language, code, line_count from code_block where id = ?")
                .param(id)
                .query((rs, n) -> new CodeBlock(rs.getLong("id"), rs.getLong("prompt_id"), rs.getInt("position"),
                        rs.getString("language"), rs.getString("code"), rs.getInt("line_count")))
                .optional();
    }

    private record Where(String sql, List<Object> params) {
    }

    private static Where where(CodeQuery q, boolean withLanguage) {
        List<String> conditions = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        if (q.workspaceId() != null) {
            conditions.add("p.workspace_id = ?");
            params.add(q.workspaceId());
        }
        if (q.aiTools()) {
            conditions.add(com.kvn.promptstore.workspace.AiHidden.readableChat("p"));
        }
        if (q.starred()) {
            conditions.add("p.starred_at is not null");
        }
        if (q.from() != null) {
            conditions.add("p.created_at >= ?");
            params.add(utc(q.from()));
        }
        if (q.to() != null) {
            conditions.add("p.created_at < ?");
            params.add(utc(q.to()));
        }
        if (withLanguage && q.language() != null) {
            conditions.add("cb.language = ?");
            params.add(q.language());
        }
        for (String term : q.terms()) {
            conditions.add("cb.code ilike ?"); // the trigram index serves these
            params.add("%" + likeLiteral(term) + "%");
        }
        return new Where(conditions.isEmpty() ? "" : " where " + String.join(" and ", conditions), params);
    }

    /** The term as plain characters in a LIKE pattern: % and _ are code, not wildcards. */
    static String likeLiteral(String term) {
        return term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private static CodeSnippet snippet(ResultSet rs, int listChars) throws SQLException {
        String code = rs.getString("code");
        boolean truncated = code.length() > listChars;
        if (truncated) {
            String head = code.substring(0, listChars);
            int lineEnd = head.lastIndexOf('\n');
            code = lineEnd > 0 ? head.substring(0, lineEnd) : head;
        }
        return new CodeSnippet(rs.getLong("id"), rs.getLong("prompt_id"), rs.getInt("position"),
                rs.getString("language"), code, truncated, rs.getInt("line_count"), rs.getLong("workspace_id"),
                rs.getString("workspace"), question(rs.getString("question")), rs.getString("model"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(), rs.getBoolean("starred"));
    }

    /** The first line of the question with text on it, shortened. */
    static String question(String prompt) {
        for (String line : prompt.split("\r\n?|\n")) {
            String text = line.strip();
            if (!text.isEmpty()) {
                return text.length() <= CodeService.QUESTION_CHARS ? text
                        : text.substring(0, CodeService.QUESTION_CHARS - 1).stripTrailing() + "…";
            }
        }
        return "";
    }
}
