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

/** The suggestions waiting for their user, and what they need to know about the chats they name. */
@Repository
class SuggestionRepository {

    /** A suggestion as stored: its chats by id, the smallest first. */
    record Row(long id, String action, List<Long> chatIds, String workspace, String title, String reason,
            String source, OffsetDateTime createdAt) {
    }

    /** A chat's conversation: none when it was saved without one; its name now (newest given) and its size. */
    record Conversation(long workspaceId, String conversationId, String title, int questions) {
    }

    /** The chats of the listed suggestions still there: the first ones of each, and how many there are. */
    record Chats(Map<Long, List<Suggestion.Chat>> shown, Map<Long, Integer> present) {
    }

    private static final String ROW = "select id, action, chat_ids, workspace, title, reason, source, created_at"
            + " from suggestion";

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
                        + com.kvn.promptstore.workspace.AiHidden.readable("p"))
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

    /** A suggestion just like it that is waiting already: the same action, chats, workspace (in any case) and name. */
    Optional<Long> same(String action, List<Long> chatIds, String workspace, String title) {
        return jdbc.sql("""
                select id from suggestion
                where action = ? and chat_ids = ?::bigint[]
                  and lower(coalesce(workspace, '')) = lower(coalesce(?, '')) and coalesce(title, '') = coalesce(?, '')
                order by id limit 1""")
                .params(action, chatIds.toArray(Long[]::new), workspace, title).query(Long.class).optional();
    }

    long count() {
        return jdbc.sql("select count(*) from suggestion").query(Long.class).single();
    }

    long insert(String action, List<Long> chatIds, String workspace, String title, String reason, String source) {
        return jdbc.sql("""
                insert into suggestion (action, chat_ids, workspace, title, reason, source)
                values (?, ?::bigint[], ?, ?, ?, ?) returning id""")
                .params(action, chatIds.toArray(Long[]::new), workspace, title, reason, source)
                .query(Long.class).single();
    }

    /** The suggestions with every term in their reason, workspace or name (in any case), in the order they came. */
    List<Row> list(List<String> terms) {
        StringBuilder sql = new StringBuilder(ROW);
        for (int i = 0; i < terms.size(); i++) {
            sql.append(i == 0 ? " where " : " and ")
                    .append("strpos(lower(concat_ws(' ', reason, workspace, title)), lower(?)) > 0");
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

    private static Row row(ResultSet rs, int n) throws SQLException {
        Array ids = rs.getArray("chat_ids");
        List<Long> chatIds = Arrays.stream((Long[]) ids.getArray()).toList();
        return new Row(rs.getLong("id"), rs.getString("action"), chatIds, rs.getString("workspace"),
                rs.getString("title"), rs.getString("reason"), rs.getString("source"),
                rs.getObject("created_at", OffsetDateTime.class));
    }
}
