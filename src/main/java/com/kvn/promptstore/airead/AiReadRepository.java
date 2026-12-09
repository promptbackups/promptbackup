package com.kvn.promptstore.airead;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The reads of AI tools, as stored: the newest first. */
@Repository
class AiReadRepository {

    /**
     * A read as stored: what it asked as JSON text, the chats and notes it was given by id, in that order, and how many
     * marks of each kind went along (JSON text).
     */
    record Row(long id, OffsetDateTime readAt, String tool, String client, String userAgent, String asked, int found,
            List<Long> chatIds, List<Long> noteIds, String marks) {
    }

    /**
     * The reads with the words of each, in lower case, put together once per read however many terms are looked for
     * (offset 0 keeps Postgres from copying the expression into each term: 78 ms instead of 173 for two terms over
     * 50,000 reads): the tool's name, how it called itself and what it asked (the values, not their names).
     */
    private static final String READS = " from ai_read r cross join lateral (select lower(concat_ws(' ', r.client,"
            + " r.user_agent, (select string_agg(a.value, ' ') from jsonb_each_text(r.asked) a))) as words"
            + " offset 0) w";
    /** A term in those words. */
    private static final String MATCH = "strpos(w.words, lower(?)) > 0";

    private final JdbcClient jdbc;

    AiReadRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void insert(String tool, String client, String userAgent, String asked, int found, List<Long> chatIds,
            List<Long> noteIds, String marks) {
        jdbc.sql("""
                insert into ai_read (tool, client, user_agent, asked, found, chat_ids, note_ids, marks)
                values (?, ?, ?, ?::jsonb, ?, ?::bigint[], ?::bigint[], ?::jsonb)""")
                .params(tool, client, userAgent, asked, found, chatIds.toArray(Long[]::new),
                        noteIds.toArray(Long[]::new), marks)
                .update();
    }

    /** How many reads have every term (in any case) in their tool's name, how it called itself or what it asked. */
    long count(List<String> terms) {
        if (terms.isEmpty()) {
            return jdbc.sql("select count(*) from ai_read").query(Long.class).single();
        }
        return jdbc.sql("select count(*)" + READS + where(terms)).params(new ArrayList<Object>(terms))
                .query(Long.class).single();
    }

    /** One page of those reads, the newest first. */
    List<Row> page(List<String> terms, int size, long offset) {
        List<Object> params = new ArrayList<>(terms);
        params.add(size);
        params.add(offset);
        return jdbc.sql("select r.id, r.read_at, r.tool, r.client, r.user_agent, r.asked::text as asked, r.found,"
                + " r.chat_ids, r.note_ids, r.marks::text as marks"
                + (terms.isEmpty() ? " from ai_read r" : READS + where(terms))
                + " order by r.read_at desc, r.id desc limit ? offset ?")
                .params(params).query(AiReadRepository::row).list();
    }

    private static String where(List<String> terms) {
        return " where " + String.join(" and ", Collections.nCopies(terms.size(), MATCH));
    }

    /**
     * The chats of these ids still here, by id: their workspace, their conversation's name now and their question, cut
     * to {@code preview} characters.
     */
    Map<Long, AiRead.Chat> chats(Collection<Long> ids, int preview) {
        Map<Long, AiRead.Chat> chats = new HashMap<>();
        jdbc.sql("""
                select p.id, w.name as workspace, left(p.prompt, :preview) as question, p.source,
                       (select c.conversation_title from prompt_entry c
                        where c.workspace_id = p.workspace_id and c.conversation_id = p.conversation_id
                          and c.conversation_title is not null
                        order by c.created_at desc, c.id desc limit 1) as title
                from prompt_entry p join workspace w on w.id = p.workspace_id
                where p.id = any(:ids::bigint[])""")
                .param("preview", preview).param("ids", ids.toArray(Long[]::new))
                .query((ResultSet rs) -> {
                    chats.put(rs.getLong("id"), new AiRead.Chat(rs.getLong("id"), rs.getString("workspace"),
                            rs.getString("title"), rs.getString("question"), rs.getString("source")));
                });
        return chats;
    }

    /** The notes of these ids still here, by id. */
    Map<Long, AiRead.Note> notes(Collection<Long> ids) {
        Map<Long, AiRead.Note> notes = new HashMap<>();
        jdbc.sql("""
                select n.id, w.name as workspace, nb.name as notebook, n.title
                from note n join workspace w on w.id = n.workspace_id join notebook nb on nb.id = n.notebook_id
                where n.id = any(?::bigint[])""")
                .param(ids.toArray(Long[]::new))
                .query((ResultSet rs) -> {
                    notes.put(rs.getLong("id"), new AiRead.Note(rs.getLong("id"), rs.getString("workspace"),
                            rs.getString("notebook"), rs.getString("title")));
                });
        return notes;
    }

    int clear() {
        return jdbc.sql("delete from ai_read").update();
    }

    /** Drops the reads of more than {@code days} days ago; how many. */
    int dropOlderThan(int days) {
        return jdbc.sql("delete from ai_read where read_at < now() - ? * interval '1 day'").param(days).update();
    }

    /** Keeps only the newest {@code rows} reads; how many older ones went. */
    int keepNewest(int rows) {
        return jdbc.sql("delete from ai_read where id <= (select id from ai_read order by id desc offset ? limit 1)")
                .param(rows).update();
    }

    private static Row row(ResultSet rs, int n) throws SQLException {
        return new Row(rs.getLong("id"), rs.getObject("read_at", OffsetDateTime.class), rs.getString("tool"),
                rs.getString("client"), rs.getString("user_agent"), rs.getString("asked"), rs.getInt("found"),
                ids(rs, "chat_ids"), ids(rs, "note_ids"), rs.getString("marks"));
    }

    private static List<Long> ids(ResultSet rs, String column) throws SQLException {
        return Arrays.stream((Long[]) rs.getArray(column).getArray()).toList();
    }
}
