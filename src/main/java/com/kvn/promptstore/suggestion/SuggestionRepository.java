package com.kvn.promptstore.suggestion;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import com.kvn.promptstore.workspace.AiHidden;

/** The suggestions waiting for their user, and what they need to know about the chats and marks they name. */
@Repository
class SuggestionRepository {

    /**
     * A suggestion as stored: its chats by id, the smallest first; a mark's kind, field, words and note; an outdated
     * one's marks by id, the smallest first (none for the other actions).
     */
    record Row(long id, String action, List<Long> chatIds, String workspace, String title, String reason,
            String source, OffsetDateTime createdAt, String kind, String field, String quote, String note,
            List<Long> markIds) {
    }

    /** A chat's conversation: none when it was saved without one; its name now (newest given) and its size. */
    record Conversation(long workspaceId, String conversationId, String title, int questions) {
    }

    /** The chats of the listed suggestions still there: the first ones of each, and how many there are. */
    record Chats(Map<Long, List<Suggestion.Chat>> shown, Map<Long, Integer> present) {
    }

    /** A mark as an outdated suggestion needs to know it: its chat, its kind (null: plain) and whether it holds. */
    record MarkState(long id, long promptId, String kind, boolean holds) {
    }

    /** A chat's question and answer, as stored. */
    record Texts(String prompt, String response) {
    }

    private static final String ROW = "select id, action, chat_ids, workspace, title, reason, source, created_at, kind,"
            + " field, quote, note, mark_ids from suggestion";

    private final JdbcClient jdbc;

    SuggestionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The ids, in the order given, that are not chats: deleted, or never there; {@code aiTools}: or not there for AI
     * tools, their workspace hidden from them.
     */
    List<Long> missing(List<Long> ids, boolean aiTools) {
        Set<Long> there = new HashSet<>(aiTools
                ? jdbc.sql("select p.id from prompt_entry p where p.id = any(?::bigint[]) and "
                        + AiHidden.readableChat("p"))
                        .param(ids.toArray(Long[]::new)).query(Long.class).list()
                : existing(ids));
        return ids.stream().filter(id -> !there.contains(id)).toList();
    }

    /** The ids, in the order given, that are chats. */
    List<Long> existing(List<Long> ids) {
        Set<Long> there = new HashSet<>(jdbc.sql("select id from prompt_entry where id = any(?::bigint[])")
                .param(ids.toArray(Long[]::new)).query(Long.class).list());
        return ids.stream().filter(there::contains).toList();
    }

    /** Whether every one of these chats is in that workspace. */
    boolean allIn(List<Long> ids, long workspaceId) {
        return jdbc.sql("select count(*) from prompt_entry where id = any(?::bigint[]) and workspace_id <> ?")
                .params(ids.toArray(Long[]::new), workspaceId).query(Long.class).single() == 0;
    }

    Optional<Conversation> conversationOf(long id) {
        return jdbc.sql("""
                select p.workspace_id, p.conversation_id,
                       (select c.conversation_title from prompt_entry c
                        where c.workspace_id = p.workspace_id and c.conversation_id = p.conversation_id
                          and c.conversation_title is not null
                        order by c.created_at desc, c.id desc limit 1) as title,
                       (select count(*) from prompt_entry c
                        where c.workspace_id = p.workspace_id and c.conversation_id = p.conversation_id) as questions
                from prompt_entry p where p.id = ?""")
                .param(id)
                .query((rs, n) -> new Conversation(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4)))
                .optional();
    }

    Texts texts(long chat) {
        return jdbc.sql("select prompt, response from prompt_entry where id = ?").param(chat)
                .query((rs, n) -> new Texts(rs.getString(1), rs.getString(2))).single();
    }

    /**
     * The marks among these ids, by id: those removed, or never there, are not; {@code aiTools}: nor those in a
     * workspace hidden from AI tools.
     */
    Map<Long, MarkState> markStates(List<Long> ids, boolean aiTools) {
        Map<Long, MarkState> found = new LinkedHashMap<>();
        jdbc.sql("select h.id, h.prompt_id, h.kind, h.outdated_at is null as holds from highlight h"
                + " join prompt_entry p on p.id = h.prompt_id where h.id = any(?::bigint[])"
                + (aiTools ? " and " + AiHidden.readableChat("p") : "") + " order by h.id")
                .param(ids.toArray(Long[]::new))
                .query((ResultSet rs) -> {
                    found.put(rs.getLong(1), new MarkState(rs.getLong(1), rs.getLong(2), rs.getString(3),
                            rs.getBoolean(4)));
                });
        return found;
    }

    /**
     * A suggestion just like it that is waiting already: the same action, chats, workspace (in any case) and name; for
     * a mark the same kind and words, for an outdated one the same marks.
     */
    Optional<Long> same(String action, List<Long> chatIds, String workspace, String title, String kind, String quote,
            List<Long> markIds) {
        return jdbc.sql("""
                select id from suggestion
                where action = ? and chat_ids = ?::bigint[]
                  and lower(coalesce(workspace, '')) = lower(coalesce(?, '')) and coalesce(title, '') = coalesce(?, '')
                  and coalesce(kind, '') = coalesce(?, '') and coalesce(quote, '') = coalesce(?, '')
                  and coalesce(mark_ids, '{}') = ?::bigint[]
                order by id limit 1""")
                .params(action, chatIds.toArray(Long[]::new), workspace, title, kind, quote,
                        markIds.toArray(Long[]::new))
                .query(Long.class).optional();
    }

    long count() {
        return jdbc.sql("select count(*) from suggestion").query(Long.class).single();
    }

    long insert(String action, List<Long> chatIds, String workspace, String title, String reason, String source) {
        return insert(action, chatIds, workspace, title, reason, source, null, null, null, null, null);
    }

    /** {@code markIds}: null but for an outdated suggestion. */
    long insert(String action, List<Long> chatIds, String workspace, String title, String reason, String source,
            String kind, String field, String quote, String note, List<Long> markIds) {
        return jdbc.sql("""
                insert into suggestion (action, chat_ids, workspace, title, reason, source, kind, field, quote, note,
                                        mark_ids)
                values (?, ?::bigint[], ?, ?, ?, ?, ?, ?, ?, ?, ?::bigint[]) returning id""")
                .params(action, chatIds.toArray(Long[]::new), workspace, title, reason, source, kind, field, quote,
                        note, markIds == null ? null : markIds.toArray(Long[]::new))
                .query(Long.class).single();
    }

    /**
     * The suggestions with every term in their reason, workspace, name, or a mark's words or note (in any case), in
     * the order they came.
     */
    List<Row> list(List<String> terms) {
        StringBuilder sql = new StringBuilder(ROW);
        for (int i = 0; i < terms.size(); i++) {
            sql.append(i == 0 ? " where " : " and ")
                    .append("strpos(lower(concat_ws(' ', reason, workspace, title, quote, note)), lower(?)) > 0");
        }
        sql.append(" order by created_at, id");
        return jdbc.sql(sql.toString()).params(new ArrayList<Object>(terms)).query(SuggestionRepository::row).list();
    }

    /** The suggestion, locked until the end of the transaction, so it is applied once. */
    Optional<Row> lock(long id) {
        return jdbc.sql(ROW + " where id = ? for update").param(id).query(SuggestionRepository::row).optional();
    }

    int delete(List<Long> ids) {
        return jdbc.sql("delete from suggestion where id = any(?::bigint[])").param(ids.toArray(Long[]::new)).update();
    }

    /** For each suggestion, its chats still there, the newest first (at most {@code shown}), and how many there are. */
    Chats chats(List<Long> suggestionIds, int shown, int preview) {
        Map<Long, List<Suggestion.Chat>> chats = new LinkedHashMap<>();
        Map<Long, Integer> present = new LinkedHashMap<>();
        jdbc.sql("""
                select s.id as suggestion_id, c.*
                from suggestion s
                cross join lateral (
                    select p.id, p.workspace_id, w.name as workspace, left(p.prompt, :preview) as prompt, p.source,
                           p.model, p.created_at, p.starred_at, p.conversation_title, count(*) over () as present
                    from prompt_entry p join workspace w on w.id = p.workspace_id
                    where p.id = any(s.chat_ids)
                    order by p.created_at desc, p.id desc
                    limit :shown) c
                where s.id = any(:ids::bigint[])""")
                .param("preview", preview).param("shown", shown).param("ids", suggestionIds.toArray(Long[]::new))
                .query((ResultSet rs) -> {
                    long suggestion = rs.getLong("suggestion_id");
                    present.put(suggestion, rs.getInt("present"));
                    chats.computeIfAbsent(suggestion, k -> new ArrayList<>()).add(new Suggestion.Chat(rs.getLong("id"),
                            rs.getLong("workspace_id"), rs.getString("workspace"), rs.getString("prompt"),
                            rs.getString("source"), rs.getString("model"),
                            rs.getObject("created_at", OffsetDateTime.class), rs.getObject("starred_at") != null,
                            rs.getString("conversation_title")));
                });
        return new Chats(chats, present);
    }

    /**
     * For each outdated suggestion, its marks still there that are a decision, an open question or a dead end: in their
     * chats, the newest first, and in the order of their text; each passage cut to {@code cut} characters.
     */
    Map<Long, List<Suggestion.Mark>> marks(List<Long> suggestionIds, int preview, int cut) {
        Map<Long, List<Suggestion.Mark>> marks = new LinkedHashMap<>();
        jdbc.sql("""
                select s.id as suggestion_id, m.*
                from suggestion s
                cross join lateral (
                    select h.id, h.prompt_id, h.kind, h.field, left(h.quote, :cut) as quote,
                           greatest(char_length(h.quote) - :cut, 0) as quote_cut, h.note, h.created_at, h.outdated_at,
                           left(p.prompt, :preview) as prompt, w.name as workspace
                    from highlight h
                    join prompt_entry p on p.id = h.prompt_id
                    join workspace w on w.id = p.workspace_id
                    where h.id = any(s.mark_ids) and h.kind is not null
                    order by p.created_at desc, p.id desc, h.field = 'response', h.position, h.id) m
                where s.id = any(:ids::bigint[]) and s.action = 'outdated'""")
                .param("preview", preview).param("cut", cut).param("ids", suggestionIds.toArray(Long[]::new))
                .query((ResultSet rs) -> {
                    marks.computeIfAbsent(rs.getLong("suggestion_id"), k -> new ArrayList<>()).add(new Suggestion.Mark(
                            rs.getLong("id"), rs.getLong("prompt_id"), rs.getString("kind"), rs.getString("field"),
                            rs.getString("quote"), rs.getInt("quote_cut"), rs.getString("note"),
                            rs.getObject("created_at", OffsetDateTime.class),
                            rs.getObject("outdated_at", OffsetDateTime.class), rs.getString("prompt"),
                            rs.getString("workspace")));
                });
        return marks;
    }

    private static Row row(ResultSet rs, int n) throws SQLException {
        return new Row(rs.getLong("id"), rs.getString("action"), ids(rs.getArray("chat_ids")),
                rs.getString("workspace"), rs.getString("title"), rs.getString("reason"), rs.getString("source"),
                rs.getObject("created_at", OffsetDateTime.class), rs.getString("kind"), rs.getString("field"),
                rs.getString("quote"), rs.getString("note"), ids(rs.getArray("mark_ids")));
    }

    /** A bigint[] as a list; none for SQL null. */
    private static List<Long> ids(Array array) throws SQLException {
        return array == null ? List.of() : Arrays.stream((Long[]) array.getArray()).toList();
    }
}
