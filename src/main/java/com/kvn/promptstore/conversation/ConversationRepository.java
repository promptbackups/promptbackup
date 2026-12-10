package com.kvn.promptstore.conversation;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import com.kvn.promptstore.support.Text;

@Repository
class ConversationRepository {

    /** A conversation of the list, and how many the whole list has. */
    record Row(ConversationPage.Item item, long total) {
    }

    /** The most tags a conversation shows in the list. */
    static final int TAGS = 5;

    /**
     * Every chat in its conversation: chats with a conversation id by that id; the others in sessions, the way the
     * thread bar finds a session (the same AI tool in the same workspace, each chat less than an hour after the one
     * before), numbered in their workspace and tool. The scope ({@code %s}) narrows the chats before they are grouped.
     */
    private static final String GROUPED = """
            with scoped as (
                select p.id, p.workspace_id, p.conversation_id, p.conversation_title, p.source, p.created_at,
                       p.starred_at, p.pinned_at,
                       case when p.conversation_id is null
                             and p.created_at - lag(p.created_at) over chats > interval '60 minutes'
                            then 1 else 0 end as starts
                from prompt_entry p
                where true%s
                window chats as (partition by p.workspace_id, p.conversation_id is null, coalesce(p.source, '')
                                 order by p.created_at, p.id)
            ), keyed as (
                select s.*, sum(s.starts) over (partition by s.workspace_id, s.conversation_id is null,
                                                    coalesce(s.source, '')
                                                order by s.created_at, s.id) as session
                from scoped s
            ), grouped as (
                select k.workspace_id, k.conversation_id, count(*) as questions, count(k.starred_at) as starred,
                       min(k.created_at) as started_at, max(k.created_at) as last_at,
                       (array_agg(k.id order by k.created_at, k.id))[1] as first_id,
                       (array_agg(k.id order by k.created_at desc, k.id desc))[1] as last_id,
                       (array_agg(k.conversation_title order by k.created_at desc, k.id desc)
                            filter (where k.conversation_title is not null))[1] as title,
                       (array_agg(k.source order by k.created_at, k.id))[1] as source,
                       max(k.pinned_at) as pinned_at,
                       array_agg(k.id) as ids
                from keyed k
                group by k.workspace_id, k.conversation_id,
                         case when k.conversation_id is null then coalesce(k.source, '') end,
                         case when k.conversation_id is null then k.session end
            )""";

    private final JdbcClient jdbc;

    ConversationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * One page of the conversations that have every term in their name or their first question, ignoring case
     * (nothing in a term is special: "%" is a percent), in the order asked for, those pinned to the top first.
     * {@code aiTools}: the page an AI tool reads, without the chats of the workspaces hidden from it, and in the
     * order asked for only: the pins are this app's own.
     */
    List<Row> page(Long workspaceId, List<String> terms, ConversationService.Order order, int limit, long offset,
            boolean aiTools) {
        Map<String, Object> params = new HashMap<>();
        params.put("limit", limit);
        params.put("offset", offset);
        if (workspaceId != null) {
            params.put("ws", workspaceId);
        }
        StringBuilder where = new StringBuilder("true");
        for (int i = 0; i < terms.size(); i++) {
            params.put("t" + i, terms.get(i));
            where.append(" and (strpos(lower(coalesce(g.title, '')), lower(:t").append(i).append(")) > 0")
                    .append(" or strpos(lower(f.prompt), lower(:t").append(i).append(")) > 0)");
        }
        String scope = (workspaceId == null ? "" : " and p.workspace_id = :ws")
                + (aiTools ? " and " + com.kvn.promptstore.workspace.AiHidden.readableChat("p") : "");
        String sql = select(scope, where.toString(), (aiTools ? "" : "g.pinned_at is null, ") + order.sql);
        return jdbc.sql(sql).params(params).query(ConversationRepository::row).list();
    }

    /**
     * The conversations pinned to the top, the newest pin first, at most {@code limit}. Only the chats that can be
     * in one are grouped (the partial index finds the pinned ones): those of a pinned conversation id, and the chats
     * without one of the workspace and AI tool of a pinned chat without one, all of them, so that a session reads as
     * it does in the list.
     */
    List<Row> pinned(int limit) {
        String scope = " and (p.conversation_id is not null and (p.workspace_id, p.conversation_id) in ("
                + "select h.workspace_id, h.conversation_id from prompt_entry h"
                + " where h.pinned_at is not null and h.conversation_id is not null)"
                + " or p.conversation_id is null and (p.workspace_id, coalesce(p.source, '')) in ("
                + "select h.workspace_id, coalesce(h.source, '') from prompt_entry h"
                + " where h.pinned_at is not null and h.conversation_id is null))";
        String sql = select(scope, "g.pinned_at is not null", "g.pinned_at desc, g.first_id desc");
        return jdbc.sql(sql).params(Map.of("limit", limit, "offset", 0)).query(ConversationRepository::row).list();
    }

    /** The conversations of the chats in {@code scope}, those {@code where} holds, in {@code order}, one page. */
    private static String select(String scope, String where, String order) {
        return GROUPED.formatted(scope) + """

                select g.*, w.name as workspace, left(f.prompt, %d) as question, count(*) over () as total,
                       -- its chats' tags, counted for the page shown only
                       (select coalesce(array_agg(x.tag order by x.n desc, x.tag), '{}')
                        from (select t.tag, count(*) as n from prompt_entry pe, unnest(pe.tags) as t(tag)
                              where pe.id = any(g.ids) group by t.tag order by n desc, t.tag limit %d) x) as tags
                from grouped g
                join prompt_entry f on f.id = g.first_id
                join workspace w on w.id = g.workspace_id
                where %s
                order by %s
                limit :limit offset :offset""".formatted(ConversationService.QUESTION_PREVIEW + 1, TAGS, where,
                order);
    }

    private static Row row(ResultSet rs, int n) throws SQLException {
        String conversationId = rs.getString("conversation_id");
        int questions = rs.getInt("questions");
        String kind = conversationId != null ? "conversation" : questions == 1 ? "single" : "session";
        return new Row(new ConversationPage.Item(kind, rs.getLong("workspace_id"), rs.getString("workspace"),
                conversationId, rs.getString("title"),
                Text.preview(rs.getString("question"), ConversationService.QUESTION_PREVIEW), rs.getLong("first_id"),
                rs.getLong("last_id"), questions, rs.getInt("starred"), rs.getString("source"),
                instant(rs, "started_at"), instant(rs, "last_at"), tags(rs), optionalInstant(rs, "pinned_at")),
                rs.getLong("total"));
    }

    private static List<String> tags(ResultSet rs) throws SQLException {
        java.sql.Array tags = rs.getArray("tags");
        return tags == null ? List.of() : List.of((String[]) tags.getArray());
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, OffsetDateTime.class).toInstant();
    }

    private static Instant optionalInstant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime at = rs.getObject(column, OffsetDateTime.class);
        return at == null ? null : at.toInstant();
    }
}
